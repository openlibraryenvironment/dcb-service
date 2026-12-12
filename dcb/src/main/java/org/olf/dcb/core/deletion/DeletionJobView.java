package org.olf.dcb.core.deletion;

import java.util.List;
import java.util.UUID;

import io.micronaut.core.annotation.Nullable;
import io.micronaut.serde.annotation.Serdeable;

/**
 * A deletion job as staff see it. {@code startedBy} is the name the data change log records;
 * {@code errorMessage} says, for a failed job, why it stopped and that a person restarts it.
 */
@Serdeable
public record DeletionJobView(
	UUID id,
	String targetName,
	DeletionScope scope,
	DeletionJobState state,
	List<DeletionPhase> phases,
	@Nullable String startedBy,
	String startedAt,
	@Nullable String heartbeatAt,
	@Nullable String finishedAt,
	@Nullable String errorCode,
	@Nullable String errorMessage,
	List<DeletionBlocker> blockers) {

	static DeletionJobView of(UUID id, DeletionCheckpoint checkpoint, @Nullable String startedBy) {
		return new DeletionJobView(id, checkpoint.targetName(), checkpoint.scope(), checkpoint.state(),
			checkpoint.phases(), startedBy, checkpoint.startedAt(), checkpoint.heartbeatAt(), checkpoint.finishedAt(),
			checkpoint.errorCode(),
			checkpoint.state() == DeletionJobState.FAILED ? DeletionStop.Failed.describe(checkpoint.errorCode()) : null,
			checkpoint.blockers());
	}
}
