package org.olf.dcb.request.bulk;

import static org.olf.dcb.utils.PropertyAccessUtils.getValue;

import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Semaphore;

import org.olf.dcb.core.model.InactiveSupplierRequest;
import org.olf.dcb.core.model.PatronRequest;
import org.olf.dcb.core.model.SupplierRequest;
import org.olf.dcb.request.fulfilment.PatronRequestAuditService;
import org.olf.dcb.request.fulfilment.RequestWorkflowContext;
import org.olf.dcb.request.fulfilment.RequestWorkflowContextHelper;
import org.olf.dcb.request.resolution.SupplierRequestService;
import org.olf.dcb.request.review.FailedRequestReview.Action;
import org.olf.dcb.request.review.FailedRequestReviewService;
import org.olf.dcb.request.workflow.ConfirmItemReturnedService;
import org.olf.dcb.request.workflow.ManualCleanupService;
import org.olf.dcb.request.workflow.RetryLenderCheckoutService;
import org.olf.dcb.request.workflow.StopRenewalsService;
import org.olf.dcb.security.CallerScope;
import org.olf.dcb.security.PatronRequestAccessGuard;
import org.olf.dcb.security.StaffCallerKey;
import org.olf.dcb.storage.InactiveSupplierRequestRepository;
import org.olf.dcb.storage.PatronRequestRepository;
import org.olf.dcb.tracking.TrackingService;
import org.zalando.problem.Problem;
import org.zalando.problem.Status;
import org.zalando.problem.ThrowableProblem;

import io.micronaut.http.exceptions.HttpStatusException;
import io.micronaut.security.authentication.Authentication;
import jakarta.inject.Singleton;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import reactor.util.retry.Retry;

/**
 * Runs one staff action over up to {@value #MAX_REQUESTS} requests and answers with every result, each
 * through the same service and ownership check as the action on one request. Nothing is stored: a larger
 * selection is sent as several calls. Bounds on each DCB instance: {@value #PER_CALL} requests at a time
 * per call, one running call per caller and {@value #MAX_RUNNING} in all, and {@value #PER_SYSTEM}
 * requests at a time touching any one library system. A request that cannot have its systems within
 * {@link #PERMIT_WAIT} is refused, without waiting on a thread.
 */
@Singleton
public class BulkActionService {
	public static final int MAX_REQUESTS = 10;
	static final int PER_CALL = 4;
	static final int PER_SYSTEM = 2;
	static final int MAX_RUNNING = 10;
	static final Duration PERMIT_RETRY = Duration.ofMillis(250);
	static final Duration PERMIT_WAIT = Duration.ofSeconds(60);

	private final PatronRequestAccessGuard accessGuard;
	private final PatronRequestRepository patronRequestRepository;
	private final SupplierRequestService supplierRequestService;
	private final FailedRequestReviewService reviewService;
	private final ManualCleanupService manualCleanupService;
	private final TrackingService trackingService;
	private final RetryLenderCheckoutService retryLenderCheckoutService;
	private final ConfirmItemReturnedService confirmItemReturnedService;
	private final StopRenewalsService stopRenewalsService;
	private final PatronRequestAuditService auditService;
	private final InactiveSupplierRequestRepository inactiveSupplierRequestRepository;
	private final RequestWorkflowContextHelper requestWorkflowContextHelper;
	private final StaffCallerKey callerKey;

	// Keys are Host LMS codes, so this holds at most one entry per configured library system
	private final ConcurrentHashMap<String, Semaphore> systemPermits = new ConcurrentHashMap<>();
	private final Set<String> runningCallers = ConcurrentHashMap.newKeySet();

	public BulkActionService(PatronRequestAccessGuard accessGuard, PatronRequestRepository patronRequestRepository,
		SupplierRequestService supplierRequestService, FailedRequestReviewService reviewService,
		ManualCleanupService manualCleanupService,
		TrackingService trackingService, RetryLenderCheckoutService retryLenderCheckoutService,
		ConfirmItemReturnedService confirmItemReturnedService, StopRenewalsService stopRenewalsService,
		PatronRequestAuditService auditService, InactiveSupplierRequestRepository inactiveSupplierRequestRepository,
		RequestWorkflowContextHelper requestWorkflowContextHelper, StaffCallerKey callerKey) {

		this.accessGuard = accessGuard;
		this.patronRequestRepository = patronRequestRepository;
		this.supplierRequestService = supplierRequestService;
		this.reviewService = reviewService;
		this.manualCleanupService = manualCleanupService;
		this.trackingService = trackingService;
		this.retryLenderCheckoutService = retryLenderCheckoutService;
		this.confirmItemReturnedService = confirmItemReturnedService;
		this.stopRenewalsService = stopRenewalsService;
		this.auditService = auditService;
		this.inactiveSupplierRequestRepository = inactiveSupplierRequestRepository;
		this.requestWorkflowContextHelper = requestWorkflowContextHelper;
		this.callerKey = callerKey;
	}

	/** Runs the action on each request and answers with one result per request, in the order given. */
	public Mono<BulkResults> run(BulkAction action, List<UUID> requestIds, Authentication caller) {
		final var ids = requestIds == null ? List.<UUID>of() : requestIds.stream().distinct().toList();

		if (action == null || ids.isEmpty() || ids.size() > MAX_REQUESTS) {
			return Mono.error(refusal(Status.BAD_REQUEST,
				"Choose an action and between 1 and %d requests; send a larger selection as several calls".formatted(MAX_REQUESTS)));
		}

		return Mono.defer(() -> {
			final var runner = callerKey.of(caller);

			if (!runningCallers.add(runner)) {
				return Mono.error(refusal(Status.TOO_MANY_REQUESTS,
					"A bulk action of yours is still running; try again when it has finished"));
			}

			if (runningCallers.size() > MAX_RUNNING) {
				runningCallers.remove(runner);
				return Mono.error(refusal(Status.TOO_MANY_REQUESTS,
					"Too many bulk actions are running; try again shortly"));
			}

			return Flux.fromIterable(ids)
				.flatMapSequential(id -> perform(action, id, caller), PER_CALL)
				.collectList()
				.map(results -> new BulkResults(action, results))
				.doFinally(signal -> runningCallers.remove(runner));
		});
	}

	Mono<BulkResults.Result> perform(BulkAction action, UUID requestId, Authentication caller) {
		return accessGuard.requireOwnership(requestId, caller)
			.flatMap(id -> systemsOf(id, action))
			.flatMap(systems -> withPermits(systems, act(action, requestId, caller)))
			.map(detail -> new BulkResults.Result(requestId, BulkResults.Outcome.DONE, detail))
			.onErrorResume(error -> Mono.just(failure(requestId, error)));
	}

	private Mono<String> act(BulkAction action, UUID id, Authentication caller) {
		final var who = caller.getName();
		final var scope = CallerScope.from(caller.getRoles(), caller.getAttributes());

		return switch (action) {
			case REVIEW -> reviewService.review(id, who).map(review -> review.recommendation().action().name());
			case RECOMMENDED -> reviewService.review(id, who).flatMap(review -> switch (review.recommendation().action()) {
				case RETRY -> Mono.just("Retry recommended: retry it from the request, where the review shows what it will do");
				case CLEANUP -> manualCleanupService.cleanup(id, false).thenReturn("Cleaned up");
				case WAIT -> Mono.just("Left to wait: " + review.recommendation().summary());
			});
			case CLEANUP -> manualCleanupService.cleanup(id, false)
				.map(result -> result.complete() ? "Cleaned up" : "Cleaned up; something may be left to delete");
			case CHECK_FOR_UPDATES -> trackingService.forceUpdate(id).thenReturn("Checked");
			case RETRY_LENDER_CHECKOUT -> retryLenderCheckoutService.retry(id, scope, who);
			case CONFIRM_RETURNED -> confirmItemReturnedService.confirm(id, scope).thenReturn("Confirmed returned");
			case STOP_RENEWALS -> stopRenewalsService.stop(id, scope, who);
			case MARK_REVIEWED -> Mono.from(patronRequestRepository.updateNeedsAttention(id, false))
				.then(auditService.addAuditEntry(id, "Marked as reviewed by " + who, new HashMap<>()))
				.thenReturn("Marked as reviewed");
		};
	}

	// Sorted, so two jobs needing the same systems always take them in the same order
	Mono<Set<String>> systemsOf(UUID requestId, BulkAction action) {
		return Mono.from(patronRequestRepository.findById(requestId))
			.flatMap(patronRequest -> Flux.concat(
					Mono.justOrEmpty(patronRequest.getPatronHostlmsCode()),
					supplierRequestService.findActiveSupplierRequestFor(patronRequest).mapNotNull(SupplierRequest::getHostLmsCode),
					mayCleanUp(action) ? cleanupOnlySystems(patronRequest) : Flux.<String>empty())
				.filter(Objects::nonNull)
				.<Set<String>>collect(TreeSet::new, Set::add));
	}

	private static boolean mayCleanUp(BulkAction action) {
		return action == BulkAction.CLEANUP || action == BulkAction.RECOMMENDED;
	}

	// Clean up also cancels at every earlier lender and at the pickup library
	private Flux<String> cleanupOnlySystems(PatronRequest patronRequest) {
		final var earlierLenders = Flux.from(inactiveSupplierRequestRepository.findAllByPatronRequest(patronRequest))
			.mapNotNull(InactiveSupplierRequest::getHostLmsCode);

		final var pickup = requestWorkflowContextHelper
			.resolvePickupLocationAgency(new RequestWorkflowContext().setPatronRequest(patronRequest))
			.mapNotNull(RequestWorkflowContext::getPickupSystemCode)
			.onErrorResume(error -> Mono.empty());

		return Flux.concat(earlierLenders, pickup);
	}

	<T> Mono<T> withPermits(Set<String> systems, Mono<T> work) {
		final var permits = systems.stream()
			.map(code -> systemPermits.computeIfAbsent(code, any -> new Semaphore(PER_SYSTEM)))
			.toList();

		// All or none, and never waiting on a thread: no job holds one system while it waits for another.
		// The permits are taken and their release attached in one subscription, so a cancel cannot drop them
		return Mono.defer(() -> {
				final var taken = new ArrayList<Semaphore>();

				for (final var permit : permits) {
					if (!permit.tryAcquire()) {
						taken.forEach(Semaphore::release);
						return Mono.<T>error(new SystemBusy());
					}
					taken.add(permit);
				}

				return work.doFinally(signal -> taken.forEach(Semaphore::release));
			})
			.retryWhen(Retry.fixedDelay(PERMIT_WAIT.toMillis() / PERMIT_RETRY.toMillis(), PERMIT_RETRY)
				.filter(SystemBusy.class::isInstance)
				.onRetryExhaustedThrow((spec, signal) -> refusal(Status.TOO_MANY_REQUESTS,
					"A library system this request uses is busy with other bulk actions; try again shortly")));
	}

	private static final class SystemBusy extends RuntimeException {
		SystemBusy() {
			super(null, null, false, false);
		}
	}

	private static BulkResults.Result failure(UUID requestId, Throwable error) {
		if (error instanceof HttpStatusException status && status.getStatus().getCode() == 403) {
			return new BulkResults.Result(requestId, BulkResults.Outcome.REFUSED, "This request does not belong to your library");
		}

		if (error instanceof ThrowableProblem problem && problem.getStatus() != null
			&& problem.getStatus().getStatusCode() >= 400 && problem.getStatus().getStatusCode() < 500) {

			return new BulkResults.Result(requestId, BulkResults.Outcome.REFUSED,
				getValue(problem.getDetail(), getValue(problem.getTitle(), "Not allowed for this request")));
		}

		return new BulkResults.Result(requestId, BulkResults.Outcome.FAILED, getValue(error.getMessage(), error.getClass().getSimpleName()));
	}

	private static ThrowableProblem refusal(Status status, String detail) {
		return Problem.builder()
			.withTitle("The bulk action was not run")
			.withStatus(status)
			.withDetail(detail)
			.build();
	}
}
