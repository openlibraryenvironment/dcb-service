package org.olf.dcb.request.review;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

import org.olf.dcb.request.failure.FailureCode;

import io.micronaut.core.annotation.Nullable;
import io.micronaut.serde.annotation.Serdeable;

/**
 * A request in Error explained for staff: what failed, where things stand at each library now, and one
 * recommended action with exactly what it would do. Reading it changes nothing at any library.
 */
@Serdeable
public record FailedRequestReview(UUID requestId, Instant readAt, Failure failure, @Nullable LenderRecords lender,
	BorrowerRecords borrower, String situation, Recommendation recommendation) {

	@Serdeable
	public record Failure(@Nullable String step, String causeKey, String cause, FailureCode code,
		@Nullable Instant failedAt, @Nullable String errorMessage) { }

	@Serdeable
	public record Recommendation(Action action, @Nullable String retryFrom, String summary,
		List<PlannedCall> willDo, List<String> keeps, @Nullable String ifItFailsAgain) { }

	/** One call DCB would make at one library if the recommendation is carried out. */
	@Serdeable
	public record PlannedCall(String library, String action) { }

	public enum Action {
		RETRY,
		CLEANUP,
		WAIT
	}
}
