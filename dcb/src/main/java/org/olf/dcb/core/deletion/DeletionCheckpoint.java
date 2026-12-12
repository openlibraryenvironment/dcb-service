package org.olf.dcb.core.deletion;

import java.util.List;
import java.util.UUID;

import io.micronaut.core.annotation.Nullable;
import io.micronaut.serde.annotation.Serdeable;
import lombok.Builder;

/**
 * A deletion job as {@code job_checkpoint.value} holds it: the job record and its cursor in one.
 * {@code seq} goes up by one with every write, and a runner only writes when the stored
 * {@code seq} is the one it resumed from. Times are ISO-8601 instants from the database clock.
 * <p>
 * It names no person: who started the job, and why, is the data change log's entry for
 * {@code operationId}, because the job runner logs every checkpoint it saves. {@code previous} is
 * what the job switched off, as it was before. {@code contended} is how many times in a row the
 * next batch was rolled back by another writer; every batch that commits sets it back to 0.
 */
@Serdeable
@Builder(toBuilder = true)
public record DeletionCheckpoint(
	int version,
	String kind,
	String targetKey,
	int run,
	DeletionScope scope,
	@Nullable UUID libraryId,
	@Nullable UUID hostLmsId,
	String targetName,
	List<DeletionCategory> categories,
	FinishedRequestHandling finishedRequests,
	boolean disableSignIn,
	DeletionJobState state,
	long seq,
	List<DeletionStep> steps,
	int stepIndex,
	@Nullable String cursor,
	UUID operationId,
	String startedAt,
	@Nullable String heartbeatAt,
	@Nullable String finishedAt,
	@Nullable String instance,
	@Nullable String errorCode,
	int contended,
	List<DeletionBlocker> blockers,
	DeletionPreviousState previous) {

	public static final int VERSION = 1;
	public static final String KIND = "deletion";

	public DeletionCheckpoint {
		categories = categories == null ? List.of() : List.copyOf(categories);
		steps = steps == null ? List.of() : List.copyOf(steps);
		blockers = blockers == null ? List.of() : List.copyOf(blockers);
		previous = previous == null ? DeletionPreviousState.NONE : previous;
	}

	/** This checkpoint as the next write, by this instance, at {@code now}. */
	DeletionCheckpoint next(String now, String instance) {
		return toBuilder().seq(seq + 1).heartbeatAt(now).instance(instance).build();
	}

	List<DeletionPhase> phases() {
		return steps.stream().map(DeletionStep::phase).toList();
	}
}
