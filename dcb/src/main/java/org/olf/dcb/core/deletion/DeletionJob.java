package org.olf.dcb.core.deletion;

import java.util.UUID;

import org.olf.dcb.core.audit.AuditContext;
import org.reactivestreams.Publisher;

import io.micronaut.core.annotation.NonNull;
import io.micronaut.json.tree.JsonNode;
import reactor.core.publisher.Mono;
import services.k_int.jobs.Job;
import services.k_int.jobs.JobChunk;

/** One run of a deletion, as the job runner sees it: its batches, built one at a time from its checkpoint. */
final class DeletionJob implements Job<UUID> {
	private final String name;
	private final DeletionChunks chunks;
	private final Mono<AuditContext> audit;
	private final long claimedSeq;

	/** @param claimedSeq the {@code seq} this runner claimed the job at, recorded if its checkpoint then cannot be read */
	DeletionJob(String name, DeletionChunks chunks, Mono<AuditContext> audit, long claimedSeq) {
		this.name = name;
		this.chunks = chunks;
		this.audit = audit.cache();
		this.claimedSeq = claimedSeq;
	}

	@NonNull
	@Override
	public String getName() {
		return name;
	}

	@NonNull
	@Override
	public Publisher<JobChunk<UUID>> resume(JsonNode lastCheckpoint) {
		return Mono.fromCallable(() -> chunks.checkpoint(lastCheckpoint))
			.onErrorMap(failure -> new DeletionStop.Failed(claimedSeq, DeletionStop.Failed.CHECKPOINT_VERSION, failure))
			.flatMap(checkpoint -> audit
				.switchIfEmpty(Mono.error(() -> new DeletionStop.Failed(checkpoint.seq(), DeletionStop.Failed.UNEXPECTED,
					new IllegalStateException("No record of who started deletion job " + getId()))))
				.flatMap(context -> chunks.next(getId(), checkpoint, context)))
			.<JobChunk<UUID>>map(chunk -> chunk);
	}

	@NonNull
	@Override
	public Publisher<JobChunk<UUID>> start() {
		return Mono.error(new IllegalStateException("A deletion job is recorded before it runs"));
	}
}
