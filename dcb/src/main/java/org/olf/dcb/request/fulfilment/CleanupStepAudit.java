package org.olf.dcb.request.fulfilment;

import static org.olf.dcb.request.fulfilment.PatronRequestAuditService.auditThrowable;

import java.util.HashMap;
import java.util.Map;
import java.util.function.Function;
import java.util.function.Supplier;

import org.olf.dcb.core.interaction.HostLmsClient;
import org.olf.dcb.core.model.PatronRequest;

import io.micronaut.core.annotation.Nullable;
import reactor.core.publisher.Mono;

/**
 * Runs one delete of a request's cleanup and writes what it did to the request's audit as a
 * {@link CleanupStep}. Never errors: every outcome, including a failure, is a step.
 */
final class CleanupStepAudit {
	private final PatronRequestAuditService patronRequestAuditService;
	private final PatronRequest patronRequest;

	CleanupStepAudit(PatronRequestAuditService patronRequestAuditService, PatronRequest patronRequest) {
		this.patronRequestAuditService = patronRequestAuditService;
		this.patronRequest = patronRequest;
	}

	Mono<CleanupStep> record(CleanupStep step, Map<String, Object> data) {
		return patronRequestAuditService.addAuditEntry(patronRequest, step.auditDescription(), step.auditData(data))
			.thenReturn(step);
	}

	/**
	 * Runs a step that needs the library's client. A client that cannot be found, such as for a Host LMS
	 * code DCB no longer has, is recorded as a check that failed rather than ending the cleanup.
	 *
	 * @param step a step that records its own errors, such as {@link #deleteIfExists} or {@link #delete}
	 */
	Mono<CleanupStep> withClient(CleanupStep.Target target, Mono<HostLmsClient> client,
		Function<HostLmsClient, Mono<CleanupStep>> step, Map<String, Object> data) {

		return client
			.switchIfEmpty(Mono.error(() -> new IllegalStateException(
				"No client was found for Host LMS " + target.hostLmsCode())))
			.flatMap(step)
			.onErrorResume(error -> record(target.checkFailed(error), withThrowable(data, error)));
	}

	/**
	 * @param exists whether the library's system has the record; empty means it does not
	 * @param hold the hold step before this one, named if this delete fails; null for the hold itself
	 */
	Mono<CleanupStep> deleteIfExists(CleanupStep.Target target, Mono<Boolean> exists,
		Supplier<Mono<String>> deletion, Map<String, Object> data, @Nullable CleanupStep hold) {

		return exists
			.defaultIfEmpty(false)
			.flatMap(found -> found
				? delete(target, Mono.defer(deletion), data, hold)
				: record(target.notThere(), data))
			// delete() resumes its own errors, so only the existence check reaches this
			.onErrorResume(error -> record(target.checkFailed(error), withThrowable(data, error)));
	}

	/**
	 * @param hold the hold step before this one, named if this delete fails; null for the hold itself
	 */
	Mono<CleanupStep> delete(CleanupStep.Target target, Mono<String> deletion, Map<String, Object> data,
		@Nullable CleanupStep hold) {

		return deletion
			.flatMap(result -> record(target.deleted(result), withResult(data, result)))
			.switchIfEmpty(Mono.defer(() -> record(target.noAnswer(), data)))
			.onErrorResume(error -> {
				final var refused = target.refused(error);

				return record(hold != null ? refused.after(hold) : refused, withThrowable(data, error));
			});
	}

	private static Map<String, Object> withResult(Map<String, Object> data, String result) {
		final var withResult = new HashMap<>(data);
		withResult.put("deleteResult", result);
		return withResult;
	}

	private static Map<String, Object> withThrowable(Map<String, Object> data, Throwable error) {
		return auditThrowable(new HashMap<>(data), "Throwable", error);
	}
}
