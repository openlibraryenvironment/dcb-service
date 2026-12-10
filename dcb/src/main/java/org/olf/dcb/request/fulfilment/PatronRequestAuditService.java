package org.olf.dcb.request.fulfilment;

import static io.micronaut.core.util.StringUtils.isNotEmpty;
import static java.util.Optional.empty;
import static org.olf.dcb.core.model.PatronRequest.Status.ERROR;
import static org.olf.dcb.utils.PropertyAccessUtils.getValueOrNull;
import static services.k_int.utils.MapUtils.putNonNullValue;
import static services.k_int.utils.StringUtils.truncate;

import java.time.Instant;
import java.util.Arrays;
import java.util.HashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Function;

import org.olf.dcb.core.model.PatronRequest;
import org.olf.dcb.core.model.PatronRequest.Status;
import org.olf.dcb.core.model.PatronRequestAudit;
import org.olf.dcb.request.workflow.PatronRequestStateTransition;
import org.olf.dcb.storage.PatronRequestAuditRepository;
import org.olf.dcb.storage.PatronRequestRepository;
import org.zalando.problem.AbstractThrowableProblem;
import org.zalando.problem.Problem;

import io.micronaut.transaction.annotation.Transactional;
import jakarta.inject.Singleton;
import lombok.extern.slf4j.Slf4j;
import reactor.core.publisher.Mono;

@Slf4j
@Singleton
public class PatronRequestAuditService {
	private static final int BRIEF_DESCRIPTION_LENGTH = 254;

	private final PatronRequestAuditRepository patronRequestAuditRepository;
	private final PatronRequestRepository patronRequestRepository;

	public PatronRequestAuditService(PatronRequestAuditRepository patronRequestAuditRepository,
		PatronRequestRepository patronRequestRepository) {

		this.patronRequestAuditRepository = patronRequestAuditRepository;
		this.patronRequestRepository = patronRequestRepository;
	}

	private void log(PatronRequestAudit auditEntry) {
		log.debug("AUDIT LOGGED: {} for request {} ({} to {})", getValueOrNull(auditEntry, PatronRequestAudit::getId),
			requestIdOf(auditEntry), getValueOrNull(auditEntry, PatronRequestAudit::getFromStatus),
			getValueOrNull(auditEntry, PatronRequestAudit::getToStatus));
	}

	// The entry's toString carries its audit data, which can hold whatever a caller put there
	private static UUID requestIdOf(PatronRequestAudit auditEntry) {
		return getValueOrNull(auditEntry, PatronRequestAudit::getPatronRequest, PatronRequest::getId);
	}

	public Mono<PatronRequestAudit> addAuditEntry(PatronRequest patronRequest,
		Status from, Status to) {

		return addAuditEntry(patronRequest, from, to, empty(), empty());
	}

	/**
	 * Adds an audit entry to the provided patron request
	 *
	 * @param patronRequest the patron request to add an audit entry for
	 * @param from the status the patron request was in
	 * @param to the status the patron request is now in. ERROR is refused unless the request is in ERROR,
	 *   see {@link PatronRequest#moveIntoError()}: the row is then written with the request's current
	 *   status as both from and to, so a defect in a caller never fails the caller's own error handling
	 * @param message the message for the audit
	 * @param auditData the initial data to include in the audit; copied, never changed
	 * @return a publisher containing the audit entry
	 */
	public Mono<PatronRequestAudit> addAuditEntry(PatronRequest patronRequest,
		Status from, Status to, Optional<String> message, Optional<Map<String, Object>> auditData) {

		final var current = getValueOrNull(patronRequest, PatronRequest::getStatus);
		final var refused = to == ERROR && current != ERROR;

		if (refused) {
			log.error("Refused an audit into ERROR for request {}, which is {}: written as a message",
				getValueOrNull(patronRequest, PatronRequest::getId), current);
		}

		var builder = PatronRequestAudit.builder()
			.id(UUID.randomUUID())
			.patronRequest(patronRequest)
			.auditDate(Instant.now())
			.fromStatus(refused ? current : from)
			.toStatus(refused ? current : to);

		// A copy: callers pass Map.of(...), which cannot take the metrics added here
		final var data = updateAuditData(new HashMap<>(auditData.orElseGet(Map::of)), patronRequest);

		// brief_description is varchar(256); past that, only the audit data keeps the whole message
		message.filter(value -> value.length() > BRIEF_DESCRIPTION_LENGTH)
			.ifPresent(value -> data.put("fullMessage", value));

		builder.auditData(data);
		message.ifPresent(value -> builder.briefDescription(truncate(value, BRIEF_DESCRIPTION_LENGTH)));

		return buildAndSaveAuditMessage(builder.build());
	}

	private Map<String, Object> updateAuditData(Map<String, Object> auditData, PatronRequest patronRequest) {
		putNonNullValue(auditData, "previousStatus", getValueOrNull(patronRequest, PatronRequest::getPreviousStatus));
		putNonNullValue(auditData, "autoPollCountForCurrentStatus", getValueOrNull(patronRequest, PatronRequest::getAutoPollCountForCurrentStatus));
		putNonNullValue(auditData, "manualPollCountForCurrentStatus", getValueOrNull(patronRequest, PatronRequest::getManualPollCountForCurrentStatus));
		putNonNullValue(auditData, "currentStatusTimestamp", getValueOrNull(patronRequest, PatronRequest::getCurrentStatusTimestamp));
		putNonNullValue(auditData, "nextExpectedStatus", getValueOrNull(patronRequest, PatronRequest::getNextExpectedStatus));
		putNonNullValue(auditData, "outOfSequenceFlag", getValueOrNull(patronRequest, PatronRequest::getOutOfSequenceFlag));
		putNonNullValue(auditData, "elapsedTimeInCurrentStatus", getValueOrNull(patronRequest, PatronRequest::getElapsedTimeInCurrentStatus));

		return auditData;
	}

	private static void putOrNullFallback(Map<String, Object> map, String key, Object value) {
		if (value != null) {
			map.put(key, value);
		} else {
			map.put(key, "Value was null");
		}
	}

	@Transactional
	public Mono<PatronRequestAudit> buildAndSaveAuditMessage(
		PatronRequestAudit pra) {

		return Mono.just(pra)
			.flatMap(auditEntry -> Mono.from(patronRequestAuditRepository.save(auditEntry))
				.cast(PatronRequestAudit.class))
			.doOnSuccess(this::log)
			.doOnError(error -> log.error("Error attempting to write audit {} for request {}", pra.getId(),
				requestIdOf(pra), error))
			// protect against audit failures
			.onErrorResume(error -> Mono.just(pra));
	}

	public Mono<PatronRequestAudit> addAuditEntry(UUID patronRequestId,
		String message, Map<String, Object> auditData) {

		return Mono.from(patronRequestRepository.findById(patronRequestId))
			.flatMap(pr -> addAuditEntry(pr, pr.getStatus(), pr.getStatus(),
				Optional.ofNullable(message), Optional.ofNullable(auditData)));
	}

	public Mono<PatronRequestAudit> addAuditEntry(PatronRequest patronRequest,
		String message, Map<String, Object> auditData) {

		return addAuditEntry(patronRequest, patronRequest.getStatus(), patronRequest.getStatus(),
				Optional.ofNullable(message), Optional.ofNullable(auditData));
	}

	public Mono<PatronRequestAudit> addAuditEntry(PatronRequest pr, String message) {
		return this.addAuditEntry(pr, pr.getStatus(), pr.getStatus(),
			Optional.ofNullable(message), empty());
	}

	public Mono<? extends PatronRequest> auditActionEmpty(
		PatronRequestStateTransition action, RequestWorkflowContext ctx,
		HashMap<String, Object> auditData) {

		auditData.put("Empty", "applyTransition caught an unhandled empty in return chain");

		return auditActionFailed(action, ctx, auditData)
			.then(Mono.empty()); // Resume the empty after auditing
	}

	public Mono<PatronRequest> auditActionError(PatronRequestStateTransition action, RequestWorkflowContext ctx,
		HashMap<String, Object> auditData, Throwable error) {

		if (error instanceof Problem problem) {
			if (isNotEmpty(problem.getDetail())) {
				auditData.put("detail", problem.getDetail());
			}

			auditData.putAll(problem.getParameters());
		} else {

			auditData.put("errorType", Objects.toString(error.getClass().getSimpleName(), "Error type not available"));
			auditData.put("errorMessage", Objects.toString(error.getMessage(), "No error message available"));
			auditData.put("stackTrace", error.getStackTrace());
		}

		return auditActionFailed(action, ctx, auditData)
			.then(Mono.error(error)); // Resume the error after auditing
	}

	public Mono<PatronRequestAudit> auditThrowableAbstractProblem(PatronRequest patronRequest, String message,
																													 AbstractThrowableProblem problem) {

		final var auditData = new HashMap<String, Object>();

		if (isNotEmpty(problem.getTitle())) {
			auditData.put("title", problem.getTitle());
		}

		if (isNotEmpty(problem.getDetail())) {
			auditData.put("detail", problem.getDetail());
		}

		auditData.putAll(problem.getParameters());

		return addAuditEntry(patronRequest, message, auditData); // Resume the error after auditing
	}

	public Mono<PatronRequest> auditTrackingError(
		String message, PatronRequest patronRequest, HashMap<String, Object> auditData) {

		return auditEntry(patronRequest, message, auditData)
			.flatMap(pr -> Mono.from(patronRequestRepository.saveOrUpdate(pr)));
	}

	public Mono<PatronRequest> auditActionAttempted(
		PatronRequestStateTransition action, RequestWorkflowContext ctx,
		HashMap<String, Object> auditData) {

		return auditEntry(ctx.getPatronRequest(), "Action attempted : " + action.getName(), auditData);
	}

	public Function<RequestWorkflowContext, Mono<? extends PatronRequest>> auditActionCompleted(
		PatronRequestStateTransition action, HashMap<String, Object> auditData) {

		final var message = "Action completed : " + action.getName();
		log.info("{}", message);

		return chainContext -> addAuditEntry(
				chainContext.getPatronRequest(),
				chainContext.getPatronRequestStateOnEntry(),
				chainContext.getPatronRequest().getStatus(),
				Optional.of(message),
				Optional.of(auditData))
			.flatMap(audit -> Mono.from(patronRequestRepository.saveOrUpdate(audit.getPatronRequest())));
	}

	private Mono<PatronRequest> auditEntry(
		PatronRequest patronRequest, String message, HashMap<String, Object> auditData) {

		log.info("{}", message);

		return addAuditEntry(
			patronRequest,
			patronRequest.getStatus(),
			patronRequest.getStatus(),
			Optional.of(message),
			Optional.of(auditData)
		).flatMap(audit -> Mono.from(patronRequestRepository.saveOrUpdate(audit.getPatronRequest())));
	}

	private Mono<PatronRequest> auditActionFailed(PatronRequestStateTransition action, RequestWorkflowContext ctx,
		HashMap<String, Object> auditData) {

		return auditEntry(ctx.getPatronRequest(), "Action failed : " + action.getName(), auditData);
	}

	public static Mono<HashMap<String, Object>> auditThrowableMonoWrap(
		HashMap<String, Object> auditData, String key, Throwable error) {

		return Mono.just(auditThrowable(auditData, key, error));
	}

	public static HashMap<String, Object> auditThrowable(HashMap<String, Object> auditData, String key, Throwable error) {
		try {
			// Extract relevant stack trace information
			final var stackTraceList = Arrays.stream(error.getStackTrace())
				.limit(3)  // Limit to the first 3 elements for brevity
				.map(PatronRequestAuditService::stackTraceToAudit)
				.toList();

			// Create the error map with the condensed stack trace
			Map<String, Object> errorMap = new HashMap<>();
			errorMap.put("message", error.getMessage());
			errorMap.put("localizedMessage", error.getLocalizedMessage());
			errorMap.put("stackTrace", stackTraceList);
			errorMap.put("cause", error.getCause() != null ? error.getCause().toString() : null);

			auditData.put(key, errorMap);
		} catch (Exception e) {
			auditData.put("Failed to convert error to map", e.toString());
			auditData.put(key, error.toString());
		}

		if (error instanceof Problem problem) {

			if (isNotEmpty(problem.getDetail())) {
				auditData.put("title", problem.getDetail());
			}

			if (isNotEmpty(problem.getDetail())) {
				auditData.put("detail", problem.getDetail());
			}

			auditData.putAll(problem.getParameters());
		}

		//log.info("Returning auditData: {}", auditData);
		return auditData;
	}

	private static Map<String, Object> stackTraceToAudit(
		StackTraceElement stackTraceElement) {

		final Map<String, Object> stackTraceElementMap = new HashMap<>();

		stackTraceElementMap.put("methodName", stackTraceElement.getMethodName());
		stackTraceElementMap.put("fileName", stackTraceElement.getFileName());
		stackTraceElementMap.put("lineNumber", stackTraceElement.getLineNumber());
		stackTraceElementMap.put("nativeMethod", stackTraceElement.isNativeMethod());
		stackTraceElementMap.put("className", stackTraceElement.getClassName());

		return stackTraceElementMap;
	}

	public static HashMap<String, Object> putAuditData(
		HashMap<String, Object> auditData, String key, Object value) {

		putOrNullFallback(auditData, key, value);

		return auditData;
	}
}
