package org.olf.dcb.request.bulk;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.contains;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.is;
import static org.awaitility.Awaitility.await;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.IntStream;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.olf.dcb.core.model.InactiveSupplierRequest;
import org.olf.dcb.core.model.PatronRequest;
import org.olf.dcb.core.model.SupplierRequest;
import org.olf.dcb.request.fulfilment.PatronRequestAuditService;
import org.olf.dcb.request.fulfilment.RequestWorkflowContext;
import org.olf.dcb.request.fulfilment.RequestWorkflowContextHelper;
import org.olf.dcb.request.resolution.SupplierRequestService;
import org.olf.dcb.request.review.FailedRequestReview;
import org.olf.dcb.request.review.FailedRequestReviewService;
import org.olf.dcb.request.workflow.ConfirmItemReturnedService;
import org.olf.dcb.request.workflow.ManualCleanupService;
import org.olf.dcb.request.workflow.RetryLenderCheckoutService;
import org.olf.dcb.request.workflow.StopRenewalsService;
import org.olf.dcb.security.PatronRequestAccessGuard;
import org.olf.dcb.security.RoleNames;
import org.olf.dcb.storage.InactiveSupplierRequestRepository;
import org.olf.dcb.storage.PatronRequestRepository;
import org.olf.dcb.tracking.TrackingService;
import org.olf.dcb.security.StaffCallerKey;
import org.zalando.problem.ThrowableProblem;

import io.micronaut.security.authentication.ServerAuthentication;
import reactor.core.Disposable;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import reactor.core.publisher.Sinks;
import reactor.test.StepVerifier;

class BulkActionServiceUnitTests {
	private static final UUID REQUEST_ID = UUID.randomUUID();

	private PatronRequestRepository patronRequestRepository;
	private SupplierRequestService supplierRequestService;
	private InactiveSupplierRequestRepository inactiveSupplierRequestRepository;
	private RequestWorkflowContextHelper requestWorkflowContextHelper;
	private PatronRequestAccessGuard accessGuard;
	private FailedRequestReviewService reviewService;
	private BulkActionService service;

	@BeforeEach
	void beforeEach() {
		patronRequestRepository = mock(PatronRequestRepository.class);
		supplierRequestService = mock(SupplierRequestService.class);
		inactiveSupplierRequestRepository = mock(InactiveSupplierRequestRepository.class);
		requestWorkflowContextHelper = mock(RequestWorkflowContextHelper.class);
		accessGuard = mock(PatronRequestAccessGuard.class);
		reviewService = mock(FailedRequestReviewService.class);

		service = new BulkActionService(accessGuard, patronRequestRepository,
			supplierRequestService, reviewService,
			mock(ManualCleanupService.class), mock(TrackingService.class), mock(RetryLenderCheckoutService.class),
			mock(ConfirmItemReturnedService.class), mock(StopRenewalsService.class), mock(PatronRequestAuditService.class),
			inactiveSupplierRequestRepository, requestWorkflowContextHelper, new StaffCallerKey());
	}

	@Test
	void aCallerWithACallStillRunningIsRefusedAnotherUntilItEnds() {
		final Sinks.One<UUID> ownershipAnswer = Sinks.one();
		when(accessGuard.requireOwnership(any(), any())).thenReturn(ownershipAnswer.asMono());

		final var staff = new ServerAuthentication("staff.member", List.of(RoleNames.CONSORTIUM_ADMIN),
			Map.of("iss", "https://idp.test.invalid", "sub", "staff-member-0001"));
		final var ids = List.of(REQUEST_ID);

		final var first = service.run(BulkAction.MARK_REVIEWED, ids, staff).subscribe();

		final var refusal = assertThrows(ThrowableProblem.class,
			() -> service.run(BulkAction.MARK_REVIEWED, ids, staff).block());
		assertThat(refusal.getStatus().getStatusCode(), is(429));

		first.dispose();

		when(accessGuard.requireOwnership(any(), any())).thenReturn(Mono.empty());
		assertThat(service.run(BulkAction.MARK_REVIEWED, ids, staff).block().results().size(), is(0));
	}

	@Test
	void cleanUpHoldsASlotAtThePickupLibraryAndEveryEarlierLender() {
		requestAcrossFourSystems();

		assertThat(service.systemsOf(REQUEST_ID, BulkAction.CLEANUP).block(),
			contains("BORROWER-LMS", "EARLIER-LENDER-LMS", "LENDER-LMS", "PICKUP-LMS"));
	}

	@Test
	void anActionThatCannotCleanUpHoldsSlotsOnlyWhereItCalls() {
		requestAcrossFourSystems();

		assertThat(service.systemsOf(REQUEST_ID, BulkAction.MARK_REVIEWED).block(),
			contains("BORROWER-LMS", "LENDER-LMS"));
	}

	@Test
	void recommendedDoesNotRetryButSaysToRetryFromTheRequest() {
		final var staff = consortiumStaff();

		when(accessGuard.requireOwnership(REQUEST_ID, staff)).thenReturn(Mono.just(REQUEST_ID));
		requestAcrossFourSystems();
		when(reviewService.review(REQUEST_ID, staff.getName())).thenReturn(Mono.just(reviewRecommending(
			new FailedRequestReview.Recommendation(FailedRequestReview.Action.RETRY, "CONFIRMED",
				"Retry from Confirmed", List.of(), List.of(), null))));

		final var result = service.run(BulkAction.RECOMMENDED, List.of(REQUEST_ID), staff).block().results().getFirst();

		assertThat(result.outcome(), is(BulkResults.Outcome.DONE));
		assertThat(result.detail(), containsString("retry it from the request"));
	}

	@Test
	void aJobWaitingForABusySystemIsRefusedRatherThanLeftWaiting() {
		final var holders = holdEverySlotAt("NORTHFIELD-LMS", new AtomicInteger());

		try {
			assertTimeoutPreemptively(Duration.ofSeconds(30), () ->
				StepVerifier.withVirtualTime(() -> service.withPermits(Set.of("NORTHFIELD-LMS"), Mono.just("ran")))
					.thenAwait(Duration.ofMinutes(2))
					.expectErrorSatisfies(error ->
						assertThat(((ThrowableProblem) error).getStatus().getStatusCode(), is(429)))
					.verify());
		} finally {
			holders.forEach(Disposable::dispose);
		}
	}

	@Test
	void aJobCancelledWhileWaitingLeavesEverySlotFree() {
		final var holders = holdEverySlotAt("NORTHFIELD-LMS", new AtomicInteger());

		service.withPermits(Set.of("NORTHFIELD-LMS"), Mono.just("ran")).subscribe().dispose();
		holders.forEach(Disposable::dispose);

		final var started = new AtomicInteger();
		final var next = holdEverySlotAt("NORTHFIELD-LMS", started);

		try {
			await().atMost(Duration.ofSeconds(5)).until(() -> started.get() == BulkActionService.PER_SYSTEM);
		} finally {
			next.forEach(Disposable::dispose);
		}
	}

	private List<Disposable> holdEverySlotAt(String system, AtomicInteger started) {
		return IntStream.range(0, BulkActionService.PER_SYSTEM)
			.mapToObj(any -> service.withPermits(Set.of(system),
				Mono.fromRunnable(started::incrementAndGet).then(Mono.never())).subscribe())
			.toList();
	}

	private static FailedRequestReview reviewRecommending(FailedRequestReview.Recommendation recommendation) {
		return new FailedRequestReview(REQUEST_ID, Instant.now(), null, null, null, "In Error", recommendation);
	}

	private static ServerAuthentication consortiumStaff() {
		return new ServerAuthentication("staff.member", List.of(RoleNames.CONSORTIUM_ADMIN),
			Map.of("iss", "https://idp.test.invalid", "sub", "staff-member-0001"));
	}

	private void requestAcrossFourSystems() {
		final var patronRequest = PatronRequest.builder().id(REQUEST_ID).patronHostlmsCode("BORROWER-LMS").build();

		when(patronRequestRepository.findById(REQUEST_ID)).thenReturn(Mono.just(patronRequest));
		when(supplierRequestService.findActiveSupplierRequestFor(patronRequest))
			.thenReturn(Mono.just(SupplierRequest.builder().hostLmsCode("LENDER-LMS").build()));
		when(inactiveSupplierRequestRepository.findAllByPatronRequest(patronRequest))
			.thenReturn(Flux.just(InactiveSupplierRequest.builder().hostLmsCode("EARLIER-LENDER-LMS").build()));
		when(requestWorkflowContextHelper.resolvePickupLocationAgency(any()))
			.thenReturn(Mono.just(new RequestWorkflowContext().setPickupSystemCode("PICKUP-LMS")));
	}
}
