package org.olf.dcb.core.deletion;

import java.util.List;
import java.util.UUID;

import io.micronaut.core.annotation.Nullable;
import io.micronaut.serde.annotation.Serdeable;

/** Why a deletion cannot start or go on: counts only, never a patron's data. */
@Serdeable
public record DeletionBlocker(
	DeletionBlockerCode code,
	long count,
	List<DeletionStatusCount> byStatus,
	@Nullable String requestsQuery,
	@Nullable UUID jobId,
	@Nullable String libraryName) {

	public DeletionBlocker {
		byStatus = byStatus == null ? List.of() : List.copyOf(byStatus);
	}

	public static DeletionBlocker finished(UUID jobId) {
		return new DeletionBlocker(DeletionBlockerCode.DELETION_FINISHED, 1, List.of(), null, jobId, null);
	}

	public static DeletionBlocker running(UUID jobId) {
		return new DeletionBlocker(DeletionBlockerCode.DELETION_RUNNING, 1, List.of(), null, jobId, null);
	}

	/** This blocker, as one of the libraries a Host LMS deletion lists. */
	DeletionBlocker of(@Nullable String library) {
		return new DeletionBlocker(code, count, byStatus, requestsQuery, jobId, library);
	}
}
