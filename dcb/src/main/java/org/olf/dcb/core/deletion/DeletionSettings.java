package org.olf.dcb.core.deletion;

import java.util.Set;
import java.util.UUID;

import io.micronaut.core.annotation.Nullable;

/** What staff confirmed: the request, and the reason the change log records. */
public record DeletionSettings(
	DeletionScope scope,
	@Nullable UUID libraryId,
	@Nullable UUID hostLmsId,
	Set<DeletionCategory> categories,
	FinishedRequestHandling finishedRequests,
	boolean disableSignIn,
	String reason,
	String changeCategory) {

	public DeletionSettings {
		categories = Set.copyOf(categories);
	}

	DeletionRequest request() {
		return new DeletionRequest(scope, libraryId, hostLmsId, categories, finishedRequests, disableSignIn, null);
	}
}
