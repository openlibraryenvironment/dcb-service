package org.olf.dcb.core.deletion;

import java.util.List;

import io.micronaut.core.annotation.Nullable;
import io.micronaut.serde.annotation.Serdeable;

/**
 * What restoring a stopped deletion's switch-off put back. A refusal is {@code restored} false
 * with its blockers. {@code missing} names what the job recorded that no longer exists.
 */
@Serdeable
public record DeletionRestoreResult(boolean restored, @Nullable DeletionJobView job, List<DeletionBlocker> blockers,
	boolean agencyParticipation, long pickupLocations, long staffAccounts, boolean ingest, List<String> missing) {

	public DeletionRestoreResult {
		blockers = List.copyOf(blockers);
		missing = List.copyOf(missing);
	}

	DeletionRestoreResult withJob(DeletionJobView job) {
		return new DeletionRestoreResult(restored, job, blockers, agencyParticipation, pickupLocations, staffAccounts,
			ingest, missing);
	}

	static DeletionRestoreResult refused(DeletionBlocker blocker) {
		return new DeletionRestoreResult(false, null, List.of(blocker), false, 0, 0, false, List.of());
	}
}
