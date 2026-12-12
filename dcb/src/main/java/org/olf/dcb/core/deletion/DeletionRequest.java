package org.olf.dcb.core.deletion;

import java.util.Set;
import java.util.UUID;

import io.micronaut.core.annotation.Nullable;

/**
 * What staff ask to delete. The server decides what that includes: see {@link DeletionPlanner}.
 * {@code categories} is read for {@link DeletionScope#CUSTOM} only, and {@code keepLibraryProfiles}
 * for {@link DeletionScope#LIBRARY_AND_HOST_LMS} only.
 */
public record DeletionRequest(
	DeletionScope scope,
	@Nullable UUID libraryId,
	@Nullable UUID hostLmsId,
	@Nullable Set<DeletionCategory> categories,
	@Nullable FinishedRequestHandling finishedRequests,
	@Nullable Boolean disableSignIn,
	@Nullable Boolean keepLibraryProfiles) {

	public DeletionRequest {
		categories = categories == null ? null : Set.copyOf(categories);
	}
}
