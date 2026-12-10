package org.olf.dcb.request.workflow;

import static org.olf.dcb.utils.PropertyAccessUtils.getValueOrNull;
import static io.micronaut.core.util.StringUtils.isNotEmpty;
import static org.olf.dcb.core.interaction.UnexpectedHttpResponseProblem.hasUnknownOutcome;
import static org.olf.dcb.core.model.PatronRequest.Status.ERROR;

import java.time.Duration;
import java.time.Instant;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.function.Function;
import java.util.stream.Stream;

import org.olf.dcb.core.svc.AlarmsService;
import org.olf.dcb.core.model.PatronRequest;
import org.olf.dcb.core.model.PatronRequest.Status;
import org.olf.dcb.core.model.Alarm;
import org.olf.dcb.request.fulfilment.PatronRequestAuditService;
import org.olf.dcb.request.fulfilment.RequestWorkflowContext;
import org.olf.dcb.request.fulfilment.RequestWorkflowContextHelper;
import org.olf.dcb.request.lifecycle.tracking.RequestTrackingPolicy;
import org.olf.dcb.storage.PatronRequestRepository;
import org.olf.dcb.tracking.SupplierHoldReadFailures;
import org.olf.dcb.tracking.TrackingHelpers;
import org.reactivestreams.Publisher;
import org.slf4j.MDC;
import org.zalando.problem.Problem;
import org.zalando.problem.ThrowableProblem;

import io.micrometer.core.instrument.MeterRegistry;
import io.micronaut.context.annotation.Value;
import io.micronaut.scheduling.TaskExecutors;
import io.micronaut.scheduling.annotation.ExecuteOn;
import jakarta.inject.Singleton;
import lombok.extern.slf4j.Slf4j;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import services.k_int.utils.UUIDUtils;

@Slf4j
@Singleton
@ExecuteOn(value = TaskExecutors.IO)
public class PatronRequestWorkflowService {

	private final PatronRequestRepository patronRequestRepository;
	private final PatronRequestAuditService patronRequestAuditService;
	private final List<PatronRequestStateTransition> allTransitions;
	private final RequestWorkflowContextHelper requestWorkflowContextHelper;
	private final TrackingHelpers trackingHelpers;
	private final RequestTrackingPolicy requestTrackingPolicy;
	private final AlarmsService alarmsService;
	private final LenderHoldOnError lenderHoldOnError;
	private final RepeatableSteps repeatableSteps;
	private final MeterRegistry meterRegistry;

	static final String ERROR_METRIC = "dcb.requests.error";

	public PatronRequestWorkflowService(List<PatronRequestStateTransition> allTransitions,
		PatronRequestRepository patronRequestRepository,
		PatronRequestAuditService patronRequestAuditService,
		RequestWorkflowContextHelper requestWorkflowContextHelper,
		TrackingHelpers trackingHelpers,
		RequestTrackingPolicy requestTrackingPolicy,
		AlarmsService alarmsService,
		LenderHoldOnError lenderHoldOnError,
		RepeatableSteps repeatableSteps,
		MeterRegistry meterRegistry) {

		this.patronRequestAuditService = patronRequestAuditService;
		// By loading the list of all transitions, we can declare new transitions
		// without having to modify the
		// workflow engine constructor every time.
		this.allTransitions = allTransitions;
		this.patronRequestRepository = patronRequestRepository;
		this.requestWorkflowContextHelper = requestWorkflowContextHelper;
		this.trackingHelpers = trackingHelpers;
		this.requestTrackingPolicy = requestTrackingPolicy;
		this.alarmsService = alarmsService;
		this.lenderHoldOnError = lenderHoldOnError;
		this.repeatableSteps = repeatableSteps;
		this.meterRegistry = meterRegistry;

		log.info("Initialising workflow engine with available transitions");
		for (PatronRequestStateTransition t : allTransitions) {
			log.debug(t.getClass().getName());
		}

		log.info("Tracking durations : ",trackingHelpers.getDurations());
	}

	/**
	 * Initiate a new request workflow
	 */
	public void initiate(PatronRequest patronRequest) {
		log.info("WORKFLOW initiate({})", getValueOrNull(patronRequest, PatronRequest::getId));

		// Inspired by https://blogs.ashrithgn.com/adding-transaction-trace-id-correlation-id-for-each-request-in-micronaut-for-tracing-the-log-easily/
		MDC.put("prID", patronRequest.getId().toString());

		this.progressAll(patronRequest)
			.doFinally(signalType -> log.info("WORKFLOW Completed processing for {}", patronRequest.getId()))
			.subscribe();
	}

	/**
	 * Try to progress the identified patron request. This is the main entry point for trying to progress a patron request.
	 */
	public Mono<PatronRequest> progressAll(PatronRequest patronRequest) {
		log.debug("WORKFLOW progressAll({})", getValueOrNull(patronRequest, PatronRequest::getId));

		return requestWorkflowContextHelper.fromPatronRequest(patronRequest)
			.flatMap( ctx -> this.progressUsing(ctx, getApplicableTransitionFor(ctx) ));
	}

	/**
	 * For when we already have a request workflow context in our hand
	 * @param ctx context to use when progressing workflow
	 * @return provided context
	 */
	public Mono<RequestWorkflowContext> progressUsing(RequestWorkflowContext ctx) {
		return Mono.just(ctx)
			.flatMap( ctx2 -> this.progressUsing(ctx2, getApplicableTransitionFor(ctx2) ))
			.thenReturn(ctx);
	}

	public Mono<PatronRequest> progressUsing(PatronRequest patronRequest,
		PatronRequestStateTransition action) {

		return requestWorkflowContextHelper.fromPatronRequest(patronRequest)
			.flatMap(ctx -> this.progressUsing(ctx, Optional.ofNullable(action)));
	}
	
	public Mono<PatronRequest> progressUsing(RequestWorkflowContext ctx,
		Optional<PatronRequestStateTransition> action) {

		// We don't schedule the next check until we have exhausted all our possible expansions/progressions
		// apply Transition will call recursively until we run out of possible actions, then we pass through this leg
		// and set the next check.
		// II: Dsabled this for now far too verbose
		if ((action.isEmpty())) {
			log.debug("WORKFLOW Unable to progress {} - no transformations available from state {}",
				ctx.getPatronRequest().getId(), ctx.getPatronRequest().getStatus());

				String alarmCode = "SYSTEM.REQ-WORKFLOW.NOACTION."+ctx.getPatronRequest().getStatus();

				Alarm alarm = Alarm.builder()
					.id(UUIDUtils.generateAlarmId(alarmCode))
					.code(alarmCode)
					// .alarmDetail()
					.build();

			return incrementStateTransitionMetrics(ctx, Boolean.FALSE)
				// note: increments will only be saved by scheduleNextCheck
				.flatMap(this::scheduleNextCheck)
				.flatMap(ctx2 -> Mono.empty());
		}
		
		return Mono.justOrEmpty(action)
			.flatMap(transition -> {
				log.debug("WORKFLOW found action {} applying transition", transition.getClass().getName());

				final var pr = applyTransition(transition, ctx);

				log.debug("WORKFLOW start applying actions, there may be subsequent transitions possible");

				// Resolve as incomplete.
				return pr;
			});
	}

	private Mono<RequestWorkflowContext> incrementStateTransitionMetrics(
		RequestWorkflowContext ctx, Boolean isStateChange) {

		return Mono.just( resetPollCountsOnStateChange(ctx, isStateChange) )
			.map(requestWorkflowContext -> updateCurrentStatusTimeStamp(ctx, isStateChange))
			.map(requestWorkflowContext -> incrementElapsedTimeInStatus(requestWorkflowContext));
	}

	public Stream<PatronRequestStateTransition> getPossibleStateTransitionsFor(
		RequestWorkflowContext ctx) {

		final var sortedTransitions = allTransitions.stream()
			.sorted(Comparator.comparing(PatronRequestStateTransition::getName).reversed())
			.toList();

		return sortedTransitions.stream()
			.filter(transition -> (transition.isApplicableFor(ctx) && transition.attemptAutomatically()));
	}

	private Mono<PatronRequest> applyTransition(PatronRequestStateTransition action,
		RequestWorkflowContext ctx) {

		log.debug("WORKFLOW applyTransition({}, {})", action.getName(), ctx.getPatronRequest().getId());

		final var auditData = new HashMap<String, Object>();

		auditData.put("workflowMessages", ctx.getWorkflowMessages());

		return executeStateTransitionWithAuditing(action, ctx, auditData)
			.flatMap(request -> {
				// Recursively call progress all in case there are subsequent steps we can apply
				return this.progressAll(ctx.getPatronRequest());
			})
			// Not progressed again now: the same step would be tried at once. It waits for the next check
			.onErrorResume(RepeatableStepDeferred.class, deferred -> scheduleNextCheck(ctx)
				.map(RequestWorkflowContext::getPatronRequest));
	}

	private Mono<PatronRequest> executeStateTransitionWithAuditing(PatronRequestStateTransition action,
		RequestWorkflowContext ctx, HashMap<String, Object> auditData) {

		return patronRequestAuditService.auditActionAttempted(action, ctx, auditData)
			.flatMap(attemptTransitionWithErrorTransformer(action, ctx))
			.flatMap(incrementStateTransitionMetrics(ctx))
			.flatMap(patronRequestAuditService.auditActionCompleted(action, auditData))
			.onErrorResume(error -> error instanceof RepeatableStepDeferred
				? Mono.error(error)
				: patronRequestAuditService.auditActionError(action, ctx, auditData, error))
			.switchIfEmpty(Mono.defer(() -> patronRequestAuditService.auditActionEmpty(action, ctx, auditData)));
	}

	public Function<PatronRequest, Mono<RequestWorkflowContext>> attemptTransitionWithErrorTransformer(
		PatronRequestStateTransition action, RequestWorkflowContext ctx) {

		return pr -> {
			final var fromStatus = ctx.getPatronRequest().getStatus();

			return action.attempt(ctx)
				.onErrorResume(error -> action.isRepeatable() && hasUnknownOutcome(error),
					error -> repeatableSteps.<RequestWorkflowContext>deferOrGiveUp(action, ctx, fromStatus, error))
				.transform(getErrorTransformerFor(ctx));
		};
	}

	private Function<RequestWorkflowContext, Mono<RequestWorkflowContext>> incrementStateTransitionMetrics(
		RequestWorkflowContext ctx) {
		return audit -> {
			if (ctx.getPatronRequestStateOnEntry() != ctx.getPatronRequest().getStatus()) {
				return incrementStateTransitionMetrics(ctx, Boolean.TRUE);
			} else {
				return incrementStateTransitionMetrics(ctx, Boolean.FALSE);
			}
		};
	}

	Function<Publisher<RequestWorkflowContext>, Publisher<RequestWorkflowContext>> getErrorTransformerFor(
		RequestWorkflowContext context) {

		final var patronRequest = context.getPatronRequest();

		// Not the status now: a step can move the request on in memory before the call that fails
		final var stateOnEntry = Objects.requireNonNullElse(context.getPatronRequestStateOnEntry(),
			patronRequest.getStatus());

		return publisher -> Mono.from(publisher)
			.map(RequestWorkflowContext::getPatronRequest)
			.transform(errorTransformerFrom(patronRequest, stateOnEntry))
			.thenReturn(context);
	}

	public Function<Publisher<PatronRequest>, Flux<PatronRequest>> getErrorTransformerFor(
		PatronRequest patronRequest) {

		return errorTransformerFrom(patronRequest, patronRequest.getStatus());
	}

	private Function<Publisher<PatronRequest>, Flux<PatronRequest>> errorTransformerFrom(
		PatronRequest patronRequest, Status fromState) {

		return pub -> Flux.from(pub)
			.onErrorResume(throwable -> Mono.defer(() -> {
				if (throwable instanceof RepeatableStepDeferred) {
					return Mono.error(throwable);
				}

				// If we don't do this, then a subsequent save of the patron request can overwrite the status we explicitly set.
				// From fromState, not the status a failed step left in memory: rollback returns to the previous status
				patronRequest.setStatus(fromState).moveIntoError();

				final var prId = patronRequest.getId();

				if (prId == null) {
					return Mono.error(throwable);
				}

				final var message = determineMessage(throwable);
				patronRequest.setErrorMessage(message); // keep pr ref aligned

				final var auditData = new HashMap<String, Object>();

				if (throwable instanceof Problem problem) {
					if (isNotEmpty(problem.getDetail())) {
						auditData.put("detail", problem.getDetail());
					}

					auditData.putAll(problem.getParameters());
				}

				// When we encounter an error we should set the status in the DB only to avoid,
				// partial state saves.
				log.error("WORKFLOW update patron request {} to error state from {} ({}) - {}",
					prId, fromState, message, throwable.getClass().getName());

				// The status is the only tag: a fixed vocabulary, never an id or a message
				meterRegistry.counter(ERROR_METRIC, "from", String.valueOf(fromState)).increment();

				return Mono.from(patronRequestRepository.updateStatusWithError(prId, message))
					.then(patronRequestAuditService.addAuditEntry(
						patronRequest, fromState, ERROR, Optional.of(message), Optional.of(auditData)))
					.then(lenderHoldOnError.settle(patronRequest, fromState, throwable))
					.onErrorResume(saveError -> {
						log.error("WORKFLOW Could not update PatronRequest with error state", saveError);
						return Mono.empty();
					})
					.then(Mono.error(throwable));
			}));
	}

	private static String determineMessage(Throwable throwable) {
		if (throwable instanceof ThrowableProblem problem) {
			return isNotEmpty(problem.getTitle())
				? problem.getTitle()
				: isNotEmpty(problem.getMessage())
				? problem.getMessage()
				: "Fallback(1): no error message was determined";
		}

		return isNotEmpty(throwable.getMessage())
			? throwable.getMessage()
			: "Fallback(0): no error message was determined";
	}

	private Optional<PatronRequestStateTransition> getApplicableTransitionFor(
		RequestWorkflowContext ctx) {

		log.debug("getApplicableTransitionFor...");

		log.debug("WORKFLOW Possible transitions: {}", getPossibleStateTransitionsFor(ctx)
			.map(PatronRequestStateTransition::getName)
			.toList());

		final var firstApplicable = getPossibleStateTransitionsFor(ctx).findFirst();

		log.debug("WORKFLOW First applicable transition: {}", firstApplicable
			.map(PatronRequestStateTransition::getName)
			.orElse("None"));

		return firstApplicable;
	}

	private Mono<RequestWorkflowContext> scheduleNextCheck(RequestWorkflowContext ctx) {
		final var patronRequest = ctx.getPatronRequest();

		if (!requestTrackingPolicy.schedulesAutomaticPolls(ctx)) {
			log.debug("Automatic polling suppressed for {}", patronRequest.getId());
			patronRequest.setNextScheduledPoll(null);
			return Mono.from(patronRequestRepository.saveOrUpdate(patronRequest))
				.map(ctx::setPatronRequest);
		}

		final var duration = trackingHelpers.getDurationFor(patronRequest.getStatus())
			.map(normal -> SupplierHoldReadFailures.pollInterval(normal, patronRequest.getStatus(),
				ctx.getSupplierRequest(), Instant.now()));

		Instant next_poll = null;

		if (duration.isEmpty()) {
			log.debug("No scheduled check due");
		}
		else {
			next_poll = Instant.now().plus(duration.get());
			log.debug("scheduleNextCheck Extracted duration {} next check is {}",duration,next_poll);
		}

		patronRequest.setNextScheduledPoll(next_poll);

		return Mono.from(patronRequestRepository.saveOrUpdate(patronRequest))
			.map(ctx::setPatronRequest);
	}

	// this should just reset poll if state change
	private RequestWorkflowContext resetPollCountsOnStateChange(
		RequestWorkflowContext ctx, Boolean isStateChange) {

		if (!isStateChange) return ctx;

		var patronRequest = ctx.getPatronRequest();
		patronRequest = patronRequest.setAutoPollCountForCurrentStatus(0);
		patronRequest = patronRequest.setManualPollCountForCurrentStatus(0);
		patronRequest = patronRequest.setPollCountForCurrentStatus(0);
		
		return ctx.setPatronRequest(patronRequest);
	}

	private RequestWorkflowContext updateCurrentStatusTimeStamp(
		RequestWorkflowContext requestWorkflowContext, Boolean isStateChange) {

		var patronRequest = requestWorkflowContext.getPatronRequest();
		patronRequest = isStateChange ? patronRequest.setCurrentStatusTimestamp(Instant.now()) : patronRequest;

		return requestWorkflowContext.setPatronRequest(patronRequest);
	}

	private RequestWorkflowContext incrementElapsedTimeInStatus(RequestWorkflowContext requestWorkflowContext) {

		var patronRequest = requestWorkflowContext.getPatronRequest();
		var elapsedTime = Duration.between(patronRequest.getCurrentStatusTimestamp(), Instant.now()).getSeconds();
		patronRequest = patronRequest.setElapsedTimeInCurrentStatus(elapsedTime);
		
		return requestWorkflowContext.setPatronRequest(patronRequest);
	}
}
