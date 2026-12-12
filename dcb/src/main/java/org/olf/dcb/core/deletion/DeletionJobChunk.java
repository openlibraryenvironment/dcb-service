package org.olf.dcb.core.deletion;

import java.util.Collection;
import java.util.List;
import java.util.UUID;

import org.olf.dcb.core.audit.AuditContext;

import io.micronaut.core.annotation.NonNull;
import io.micronaut.core.annotation.Nullable;
import io.micronaut.json.tree.JsonNode;
import services.k_int.jobs.JobChunk;

/**
 * One batch of a deletion job: what to change, the checkpoint that records it done, and the
 * {@code seq} the stored checkpoint must still have for this runner to write it.
 *
 * @param step what the batch does; null for a batch that only moves the checkpoint on
 * @param ids the rows a keyset batch changes; empty otherwise
 * @param limit the most rows a drain batch changes
 */
record DeletionJobChunk(
	UUID jobId,
	long expectedSeq,
	@Nullable DeletionStepKind step,
	@Nullable DeletionTarget target,
	List<UUID> ids,
	int limit,
	AuditContext audit,
	JsonNode checkpoint,
	boolean lastChunk) implements JobChunk<UUID> {

	DeletionJobChunk {
		ids = List.copyOf(ids);
	}

	@NonNull
	@Override
	public UUID getJobId() {
		return jobId;
	}

	@NonNull
	@Override
	public Collection<UUID> getData() {
		return ids;
	}

	@NonNull
	@Override
	public JsonNode getCheckpoint() {
		return checkpoint;
	}

	@Override
	public boolean isLastChunk() {
		return lastChunk;
	}
}
