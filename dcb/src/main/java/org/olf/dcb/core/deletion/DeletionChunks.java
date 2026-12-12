package org.olf.dcb.core.deletion;

import org.olf.dcb.core.HostLmsService;
import org.olf.dcb.core.svc.AgencyService;
import org.olf.dcb.core.model.DataHostLms;
import static org.olf.dcb.core.deletion.DeletionJobState.BLOCKED;
import static org.olf.dcb.core.deletion.DeletionJobState.FAILED;
import static org.olf.dcb.core.deletion.DeletionJobState.FINISHED;

import java.io.IOException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import org.olf.dcb.core.audit.AuditContext;
import org.olf.dcb.core.model.DataAgency;
import org.olf.dcb.core.svc.BibRecordService;
import org.olf.dcb.storage.DeletionBatchRepository;
import org.olf.dcb.storage.DeletionBatchRepository.Batch;
import org.olf.dcb.storage.DeletionBatchRepository.Keys;
import org.olf.dcb.storage.DeletionJobStore;

import io.micronaut.data.r2dbc.operations.R2dbcOperations;
import io.micronaut.json.tree.JsonNode;
import io.micronaut.serde.ObjectMapper;
import io.r2dbc.spi.Connection;
import jakarta.inject.Singleton;
import reactor.core.publisher.Mono;

/**
 * Builds a deletion job's next batch from its checkpoint: reads what the batch will change, and
 * the checkpoint that records it done. Reads only; the batch itself is
 * {@link DeletionChunkProcessor}'s.
 */
@Singleton
class DeletionChunks {
	static final int BATCH_SIZE = 1_000;
	// A bib batch locks a cluster per bib until it commits, and the indexer locks clusters in batches of its
	// own: at 1,000 the two deadlocked every two or three batches against a live harvest
	static final int BIB_BATCH_SIZE = 250;
	static final Duration STATEMENT_TIMEOUT = Duration.ofSeconds(30);
	static final Duration LOCK_TIMEOUT = Duration.ofSeconds(5);

	private static final UUID FIRST = new UUID(0, 0);

	private final R2dbcOperations operations;
	private final DeletionJobStore store;
	private final DeletionBatchRepository batches;
	private final DeletionBlockers blockers;
	private final ObjectMapper mapper;
	private final DeletionInstance instance;
	private final BibRecordService bibRecordService;
	private final AgencyService agencyService;
	private final HostLmsService hostLmsService;

	DeletionChunks(R2dbcOperations operations, DeletionJobStore store, DeletionBatchRepository batches,
		DeletionBlockers blockers, ObjectMapper mapper,
		DeletionInstance instance, BibRecordService bibRecordService, AgencyService agencyService,
		HostLmsService hostLmsService) {

		this.agencyService = agencyService;
		this.hostLmsService = hostLmsService;

		this.bibRecordService = bibRecordService;
		this.operations = operations;
		this.store = store;
		this.batches = batches;
		this.blockers = blockers;
		this.mapper = mapper;
		this.instance = instance;
	}

	Mono<DeletionJobChunk> next(UUID jobId, DeletionCheckpoint checkpoint, AuditContext audit) {
		if (checkpoint.version() != DeletionCheckpoint.VERSION) {
			return Mono.error(new DeletionStop.Failed(checkpoint.seq(), DeletionStop.Failed.CHECKPOINT_VERSION, null));
		}

		return Mono.from(operations.withTransaction(status -> {
				final var connection = status.getConnection();

				return store.limitStatements(connection, STATEMENT_TIMEOUT, LOCK_TIMEOUT)
					.then(store.now(connection))
					.flatMap(now -> advance(connection, jobId, checkpoint, checkpoint, now, audit));
			}))
			.onErrorMap(failure -> DeletionStop.of(checkpoint.seq(), failure, DeletionStop.Failed.UNEXPECTED));
	}

	/**
	 * @param resumed the checkpoint this runner holds, whose {@code seq} the batch must still find
	 * @param position where the job has got to, past any steps found to have nothing left
	 */
	private Mono<DeletionJobChunk> advance(Connection connection, UUID jobId, DeletionCheckpoint resumed,
		DeletionCheckpoint position, String now, AuditContext audit) {

		if (position.stepIndex() >= position.steps().size()) {
			return chunk(jobId, resumed, null, null, List.of(), position.toBuilder()
				.state(FINISHED).finishedAt(now).cursor(null).blockers(List.of()), now, audit, true);
		}

		final var step = position.steps().get(position.stepIndex());
		final var target = step.target();
		final var batch = step.kind().batch();

		if (step.kind() == DeletionStepKind.RECHECK) {
			return recheck(target)
				.flatMap(found -> found.isEmpty()
					? chunk(jobId, resumed, null, null, List.of(),
						finishing(position, step).blockers(List.of()), now, audit, false)
					: chunk(jobId, resumed, null, null, List.of(),
						position.toBuilder().state(BLOCKED).blockers(found), now, audit, true));
		}

		if (step.kind() == DeletionStepKind.HOST_BIBS) {
			return (step.started() ? Mono.just(step) : bibRecordService.countHostLmsBibs(target.hostLmsId()).map(step::starting))
				.flatMap(counted -> bibRecordService.findHostLmsBibs(target.hostLmsId(), BIB_BATCH_SIZE).count()
					.flatMap(rows -> rows == 0
						? advance(connection, jobId, resumed, finishing(position, counted).build(), now, audit)
						: chunk(jobId, resumed, counted.kind(), target, List.of(), position.toBuilder()
							.steps(replace(position.steps(), position.stepIndex(), counted.progressed(rows))), now, audit, false)));
		}

		if (step.kind() == DeletionStepKind.HOST_LMS) {
			return leftBehind(connection, target)
				.flatMap(left -> left
					? chunk(jobId, resumed, null, null, List.of(), ingestAgain(position, target)
						.state(FAILED).errorCode(DeletionStop.Failed.STILL_REFERENCED), now, audit, true)
					: chunk(jobId, resumed, step.kind(), target, List.of(),
						finishing(position, step.starting(1).progressed(1)), now, audit, false));
		}

		if (batch == null) {
			return recorded(position.previous(), step, List.of())
				.flatMap(previous -> chunk(jobId, resumed, step.kind(), target, List.of(),
					finishing(position, step.starting(1).progressed(1)).previous(previous), now, audit, false));
		}

		final var keys = target.keys();

		return (step.started() ? Mono.just(step) : batches.count(connection, batch, keys).map(step::starting))
			.flatMap(counted -> batch.keyset()
				? keysetBatch(connection, jobId, resumed, position, counted, keys, now, audit)
				: drainBatch(connection, jobId, resumed, position, counted, keys, now, audit));
	}

	private Mono<DeletionJobChunk> keysetBatch(Connection connection, UUID jobId, DeletionCheckpoint resumed,
		DeletionCheckpoint position, DeletionStep step, Keys keys, String now, AuditContext audit) {

		final var after = position.cursor() == null ? FIRST : UUID.fromString(position.cursor());

		return batches.nextIds(connection, step.kind().batch(), keys, after, BATCH_SIZE)
			.flatMap(ids -> {
				if (ids.isEmpty()) {
					return advance(connection, jobId, resumed, finishing(position, step).build(), now, audit);
				}

				return recorded(position.previous(), step, ids)
					.flatMap(previous -> chunk(jobId, resumed, step.kind(), step.target(), ids, position.toBuilder()
						.steps(replace(position.steps(), position.stepIndex(), step.progressed(ids.size())))
						.cursor(ids.get(ids.size() - 1).toString())
						.previous(previous), now, audit, false));
			});
	}

	private Mono<DeletionJobChunk> drainBatch(Connection connection, UUID jobId, DeletionCheckpoint resumed,
		DeletionCheckpoint position, DeletionStep step, Keys keys, String now, AuditContext audit) {

		return batches.remaining(connection, step.kind().batch(), keys, BATCH_SIZE)
			.flatMap(rows -> rows == 0
				? advance(connection, jobId, resumed, finishing(position, step).build(), now, audit)
				: chunk(jobId, resumed, step.kind(), step.target(), List.of(), position.toBuilder()
					.steps(replace(position.steps(), position.stepIndex(), step.progressed(rows))), now, audit, false));
	}

	/**
	 * Whether ingest has added records for the Host LMS since its steps ran, as a harvest still
	 * running on another instance can: each read is one row at most, by the index its step reads by.
	 */
	private Mono<Boolean> leftBehind(Connection connection, DeletionTarget host) {
		final var keys = host.keys();

		return batches.remaining(connection, Batch.HOST_RAW_SOURCE, keys, 1)
			.zipWith(batches.remaining(connection, Batch.HOST_SOURCE_RECORDS, keys, 1), Long::sum)
			.zipWith(bibRecordService.findHostLmsBibs(host.hostLmsId(), 1).count(), Long::sum)
			.map(found -> found > 0);
	}

	/**
	 * The job back at the Host LMS's first step, stopped for a person to restart: never restarted
	 * automatically, because what added the records may still be running.
	 */
	private static DeletionCheckpoint.DeletionCheckpointBuilder ingestAgain(DeletionCheckpoint position,
		DeletionTarget host) {

		final var steps = new ArrayList<>(position.steps());
		var first = position.stepIndex();
		while (first > 0 && steps.get(first).kind() != DeletionStepKind.HOST_INGEST_OFF) {
			first--;
		}
		for (var index = first; index <= position.stepIndex(); index++) {
			steps.set(index, steps.get(index).again());
		}

		return position.toBuilder().steps(steps).stepIndex(first).cursor(null);
	}

	/**
	 * What the batch is about to switch off, as it is now, added to what the job has recorded. The
	 * checkpoint the batch commits holds it, so it is recorded exactly when the switch-off happens.
	 */
	private Mono<DeletionPreviousState> recorded(DeletionPreviousState previous, DeletionStep step, List<UUID> ids) {
		final var target = step.target();

		return switch (step.kind()) {
			case SWITCH_OFF_AGENCY -> target.agencyId().equals(previous.agencyId())
				? Mono.just(previous)
				: agencyService.findById(target.agencyId())
					.map(agency -> previous.agency(agency.getId(), target.libraryId(), agency.getIsSupplyingAgency(),
						agency.getIsBorrowingAgency()))
					.defaultIfEmpty(previous);
			case PICKUP_OFF -> Mono.just(previous.pickup(ids));
			case SIGN_IN_OFF -> Mono.just(previous.accounts(target.libraryId(), ids));
			case HOST_INGEST_OFF -> target.hostLmsId().equals(previous.hostLmsId())
				? Mono.just(previous)
				: hostLmsService.findById(target.hostLmsId())
					.map(host -> previous.toBuilder().hostLmsId(host.getId()).ingest(ingestOf(host)).build())
					.defaultIfEmpty(previous);
			default -> Mono.just(previous);
		};
	}

	private static Boolean ingestOf(DataHostLms host) {
		final var setting = host.getClientConfig() == null ? null : host.getClientConfig().get("ingest");
		return setting == null ? null : Boolean.valueOf(setting.toString());
	}

	private Mono<List<DeletionBlocker>> recheck(DeletionTarget target) {
		if (target.agencyId() == null) {
			return Mono.just(List.of());
		}

		return blockers.unsettledRequests(DataAgency.builder()
				.id(target.agencyId())
				.code(target.agencyCode())
				.build())
			.map(found -> found.stream().map(blocker -> blocker.of(target.label())).toList());
	}

	private Mono<DeletionJobChunk> chunk(UUID jobId, DeletionCheckpoint resumed, DeletionStepKind step,
		DeletionTarget target, List<UUID> ids, DeletionCheckpoint.DeletionCheckpointBuilder next, String now,
		AuditContext audit, boolean last) {

		final var written = next.seq(resumed.seq() + 1).heartbeatAt(now).instance(instance.name()).contended(0).build();

		return Mono.just(new DeletionJobChunk(jobId, resumed.seq(), step, target, ids,
			step == DeletionStepKind.HOST_BIBS ? BIB_BATCH_SIZE : BATCH_SIZE, audit,
			json(written), last));
	}

	private static DeletionCheckpoint.DeletionCheckpointBuilder finishing(DeletionCheckpoint position, DeletionStep step) {
		return position.toBuilder()
			.steps(replace(position.steps(), position.stepIndex(), step.finished()))
			.stepIndex(position.stepIndex() + 1)
			.cursor(null);
	}

	private static List<DeletionStep> replace(List<DeletionStep> steps, int index, DeletionStep step) {
		final var replaced = new ArrayList<>(steps);
		replaced.set(index, step);

		return replaced;
	}

	JsonNode json(DeletionCheckpoint checkpoint) {
		try {
			return mapper.writeValueToTree(checkpoint);
		}
		catch (IOException e) {
			throw new IllegalStateException("Cannot write a deletion checkpoint", e);
		}
	}

	DeletionCheckpoint checkpoint(JsonNode json) {
		try {
			return mapper.readValueFromTree(json, DeletionCheckpoint.class);
		}
		catch (IOException e) {
			throw new IllegalStateException("Cannot read a deletion checkpoint", e);
		}
	}
}
