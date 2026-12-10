package org.olf.dcb.request.bulk;

import java.util.List;
import java.util.UUID;

import io.micronaut.serde.annotation.Serdeable;

/** One result per request, in the order the requests were given. */
@Serdeable
public record BulkResults(BulkAction action, List<Result> results) {
	@Serdeable
	public record Result(UUID requestId, Outcome outcome, String detail) { }

	public enum Outcome {
		DONE,
		/** Not allowed for this request or this caller, and nothing was changed. */
		REFUSED,
		FAILED
	}
}
