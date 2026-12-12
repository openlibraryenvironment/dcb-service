package org.olf.dcb.core.deletion;

import org.olf.dcb.core.HostLmsService;
import org.olf.dcb.core.svc.AgencyService;
import org.olf.dcb.core.svc.LocationService;
import org.olf.dcb.security.provisioning.LibraryUserProvisioningService;
import java.util.ArrayList;
import static org.olf.dcb.core.deletion.DeletionChunks.STATEMENT_TIMEOUT;
import static org.olf.dcb.core.deletion.DeletionJobState.CANCELLED;
import static org.olf.dcb.core.deletion.DeletionJobState.FAILED;
import static org.olf.dcb.core.deletion.DeletionJobState.IN_PROGRESS;
import static org.olf.dcb.core.deletion.DeletionJobState.RUNNING;
import static org.olf.dcb.core.deletion.DeletionJobState.WAITING;

import java.io.IOException;
import java.time.Duration;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;

import org.olf.dcb.core.audit.AuditContext;
import org.olf.dcb.core.audit.AuditedWrites;
import org.olf.dcb.core.audit.AuditedWrites.RecordedAction;
import org.olf.dcb.security.StaffIdentity;
import org.olf.dcb.storage.DeletionJobStore;
import org.reactivestreams.Publisher;

import io.micronaut.core.annotation.Nullable;
import io.micronaut.data.r2dbc.operations.R2dbcOperations;
import io.micronaut.http.HttpStatus;
import io.micronaut.http.exceptions.HttpStatusException;
import io.micronaut.scheduling.annotation.Scheduled;
import io.micronaut.serde.ObjectMapper;
import io.r2dbc.spi.Connection;
import jakarta.inject.Singleton;
import lombok.extern.slf4j.Slf4j;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import services.k_int.jobs.Job;
import services.k_int.jobs.ReactiveJobRunnerService;
import services.k_int.micronaut.scheduling.processor.AppTask;
import services.k_int.utils.UUIDUtils;

/**
 * Starts, runs, resumes, cancels and reads deletion jobs. A job is a {@code job_checkpoint} row;
 * any instance may run it, and the fence in {@link DeletionChunkProcessor} lets one runner at a
 * time write it. Every minute each instance resumes the jobs that wait, or whose runner has not
 * written for {@link #STALE}.
 */
@Slf4j
@Singleton
public class DeletionJobService {
	static final String STARTED = "DELETION_STARTED";
	static final String CANCELLED_ACTION = "DELETION_CANCELLED";
	static final String RESUMED = "DELETION_RESUMED";
	static final String RESTORED = "DELETION_RESTORED";
	static final String ENTITY = "deletion_job";
	static final String SYSTEM = "deletion job";
	static final String REST_REASON = "Deleted with DELETE /hostlmss/{id}";
	static final String REST_CATEGORY = "Host LMS deletion";
	// How long a silent runner is waited for. A batch still running holds the job's row, which a
	// claim takes without waiting, so however long the batch takes it is never taken for a lost one
	static final Duration STALE = Duration.ofMinutes(2);
	// How long a cancel waits for the batch in flight to commit. A batch of many statements, as a
	// bib batch is, can take longer; the cancel then fails and is tried again
	static final Duration CANCEL_WAIT = STATEMENT_TIMEOUT.plusSeconds(5);
	// About ten minutes at the one-minute resume. Counted in a row, not in total: against a live
	// harvest a catalogue deletion is rolled back every few batches and still finishes
	static final int MAX_CONTENDED = 10;
	public static final int MAX_PAGE_SIZE = 100;
	// Jobs one instance resumes at once; the batch slots bound what they do in the database
	private static final int RESUME_CONCURRENCY = 16;

	/** Who acts, from their verified token. */
	public record Actor(StaffIdentity identity, @Nullable String name) {
	}

	private final R2dbcOperations operations;
	private final AuditedWrites auditedWrites;
	private final DeletionJobStore store;
	private final DeletionChunks chunks;
	private final ReactiveJobRunnerService runner;
	private final DeletionPlanner planner;
	private final ObjectMapper mapper;
	private final DeletionInstance instance;
	private final AgencyService agencyService;
	private final LocationService locationService;
	private final LibraryUserProvisioningService provisioning;
	private final HostLmsService hostLmsService;

	DeletionJobService(R2dbcOperations operations, AuditedWrites auditedWrites, DeletionJobStore store,
		DeletionChunks chunks, ReactiveJobRunnerService runner, DeletionPlanner planner, ObjectMapper mapper,
		DeletionInstance instance, AgencyService agencyService, LocationService locationService,
		LibraryUserProvisioningService provisioning, HostLmsService hostLmsService) {

		this.agencyService = agencyService;
		this.locationService = locationService;
		this.provisioning = provisioning;
		this.hostLmsService = hostLmsService;

		this.operations = operations;
		this.auditedWrites = auditedWrites;
		this.store = store;
		this.chunks = chunks;
		this.runner = runner;
		this.planner = planner;
		this.mapper = mapper;
		this.instance = instance;
	}

	/** What a deletion would do, and what stops it, as staff see it before confirming. */
	public Mono<DeletionPlan> preview(DeletionRequest request) {
		return planner.plan(request).map(DeletionPlanner.Planned::plan);
	}

	/**
	 * Records the job and starts running it here, or says why not: a refusal is a result with its
	 * blockers. Refuses with an error a start whose plan has changed since staff previewed it, or
	 * whose confirmation does not name the target. The first check for unsettled requests is here;
	 * the job checks again once it has switched the library off.
	 */
	public Mono<DeletionStartResult> start(DeletionRequest request, String planToken, String confirmName,
		String reason, String changeCategory, Actor actor) {

		return planner.plan(request)
			.flatMap(planned -> {
				if (confirmName == null || !planned.confirmName().equals(confirmName.strip())) {
					return Mono.error(new HttpStatusException(HttpStatus.BAD_REQUEST,
						"The confirmation does not match the name of what is being deleted"));
				}
				if (!planned.plan().planToken().equals(planToken)) {
					return Mono.error(new HttpStatusException(HttpStatus.CONFLICT,
						"What would be deleted has changed since the preview; preview it again"));
				}

				return create(planned, reason, changeCategory, actor);
			})
			.doOnNext(this::launchIfStarted);
	}

	/** The REST route's start: the Host LMS alone, with no preview to confirm. */
	public Mono<DeletionStartResult> startHostLmsAlone(UUID hostLmsId, Actor actor) {
		return planner.plan(new DeletionRequest(DeletionScope.HOST_LMS, null, hostLmsId, null, null, null, null))
			.flatMap(planned -> create(planned, REST_REASON, REST_CATEGORY, actor))
			.doOnNext(this::launchIfStarted);
	}

	/** As the public start, for a caller that has already confirmed. */
	Mono<DeletionStartResult> start(DeletionSettings settings, Actor actor) {
		return create(settings, actor).doOnNext(this::launchIfStarted);
	}

	/** Records the job without running it: a resume or {@link #run} picks it up. */
	Mono<DeletionStartResult> create(DeletionSettings settings, Actor actor) {
		return planner.plan(settings.request())
			.flatMap(planned -> create(planned, settings.reason(), settings.changeCategory(), actor));
	}

	private void launchIfStarted(DeletionStartResult result) {
		if (result.started() && result.job().state() == WAITING) {
			launch(result.job().id());
		}
	}

	private Mono<DeletionStartResult> create(DeletionPlanner.Planned planned, String reason, String changeCategory,
		Actor actor) {

		if (reason == null || reason.isBlank() || changeCategory == null || changeCategory.isBlank()) {
			return Mono.error(new HttpStatusException(HttpStatus.BAD_REQUEST, "A deletion needs a reason and a change category"));
		}

		final var found = planned.latest();

		if (found.isPresent() && IN_PROGRESS.contains(found.get().checkpoint().state())) {
			return refusedAsRunning(found.get().id());
		}
		if (found.isPresent() && found.get().checkpoint().state() == FAILED) {
			// A failed job is resumed only by a start that confirms the same plan: the REST route's
			// HOST_LMS start must not carry on deleting a failed LIBRARY_AND_HOST_LMS job's libraries
			return samePlan(found.get().checkpoint(), planned)
				? resumeFailed(found.get().id(), actor)
				: refusedAsRunning(found.get().id());
		}
		if (!planned.plan().blockers().isEmpty()) {
			return Mono.just(new DeletionStartResult(false, null, planned.plan().blockers()));
		}

		final int run = found.map(job -> job.checkpoint().run() + 1).orElse(1);

		return record(planned, reason.strip(), changeCategory.strip(), actor, run);
	}

	private Mono<DeletionStartResult> record(DeletionPlanner.Planned planned, String reason, String changeCategory,
		Actor actor, int run) {

		final var targetKey = planned.targetKey();
		final var id = idOf("decommission:" + targetKey + ":run:" + run);
		final var operation = UUID.randomUUID();
		final var audit = new AuditContext(actor.identity().issuer(), actor.identity().subject(), actor.name(), SYSTEM,
			reason, changeCategory, null, operation);
		final var plan = planned.plan();

		return auditedWrites.inTransaction(audit, status -> {
				final var connection = status.getConnection();

				return store.now(connection)
					.flatMap(now -> {
						final var checkpoint = DeletionCheckpoint.builder()
							.version(DeletionCheckpoint.VERSION)
							.kind(DeletionCheckpoint.KIND)
							.targetKey(targetKey)
							.run(run)
							.scope(plan.scope())
							.libraryId(planned.libraryId())
							.hostLmsId(planned.hostLmsId())
							.targetName(plan.targetName())
							.categories(planned.included().stream().sorted().toList())
							.finishedRequests(planned.finishedRequests())
							.disableSignIn(planned.disableSignIn())
							.state(WAITING)
							.seq(0)
							.steps(planned.steps())
							.stepIndex(0)
							.operationId(operation)
							.startedAt(now)
							.heartbeatAt(now)
							.instance(instance.name())
							.build();

						return store.insertIfAbsent(connection, id, text(checkpoint))
							.flatMap(inserted -> inserted
								? auditedWrites.recordAction(connection, ENTITY, id, STARTED, text(started(checkpoint)))
									.thenReturn(Optional.of(checkpoint))
								: Mono.just(Optional.<DeletionCheckpoint>empty()));
					});
			})
			.reduce((earlier, later) -> later)
			.flatMap(inserted -> inserted
				.map(checkpoint -> Mono.just(new DeletionStartResult(true, DeletionJobView.of(id, checkpoint, actor.name()),
					List.of())))
				// Another start of the same run got there first
				.orElseGet(() -> refusedAsRunning(id)));
	}

	// What the change log keeps of the start: the plan, never patron data
	private static Map<String, Object> started(DeletionCheckpoint checkpoint) {
		final var plan = new LinkedHashMap<String, Object>();
		plan.put("scope", checkpoint.scope().name());
		plan.put("target", checkpoint.targetKey());
		plan.put("run", checkpoint.run());
		plan.put("categories", checkpoint.categories().stream().map(Enum::name).toList());
		plan.put("finishedRequests", checkpoint.finishedRequests().name());
		plan.put("disableSignIn", checkpoint.disableSignIn());
		return plan;
	}

	private Mono<DeletionStartResult> refusedAsRunning(UUID id) {
		return find(id)
			.map(job -> new DeletionStartResult(false, job, List.of(DeletionBlocker.running(id))));
	}

	private static boolean samePlan(DeletionCheckpoint failed, DeletionPlanner.Planned planned) {
		return failed.scope() == planned.plan().scope()
			&& Set.copyOf(failed.categories()).equals(planned.included())
			&& failed.finishedRequests() == planned.finishedRequests()
			&& failed.disableSignIn() == planned.disableSignIn();
	}

	private Mono<DeletionStartResult> resumeFailed(UUID id, Actor actor) {
		return claim(id, true)
			.flatMap(claimed -> recordResumed(id, claimed, actor).thenReturn(claimed))
			.flatMap(claimed -> {
				launch(id, Mono.just(claimed));
				return find(id).map(job -> new DeletionStartResult(true, job, List.of()));
			})
			.switchIfEmpty(Mono.defer(() -> refusedAsRunning(id)));
	}

	// Who resumed it, and from where: the start's own entry names only who began the job
	private Mono<Void> recordResumed(UUID id, DeletionCheckpoint claimed, Actor actor) {
		final var audit = new AuditContext(actor.identity().issuer(), actor.identity().subject(), actor.name(), SYSTEM,
			null, null, null, claimed.operationId());

		return auditedWrites.inTransaction(audit, status -> auditedWrites.recordAction(status.getConnection(), ENTITY, id,
				RESUMED, text(Map.of("seq", claimed.seq()))))
			.then();
	}

	/** Stops the job after the batch in flight, which this waits for. */
	public Mono<DeletionJobView> cancel(UUID id, Actor actor) {
		return stored(id)
			.switchIfEmpty(Mono.error(() -> new HttpStatusException(HttpStatus.NOT_FOUND, "No deletion job with that id")))
			.flatMap(found -> {
				final var audit = new AuditContext(actor.identity().issuer(), actor.identity().subject(), actor.name(),
					SYSTEM, null, null, null, found.operationId());

				return auditedWrites.inTransaction(audit, status -> {
						final var connection = status.getConnection();

						return store.limitStatements(connection, CANCEL_WAIT, CANCEL_WAIT)
							.then(store.lock(connection, id))
							.map(this::read)
							.flatMap(locked -> {
								if (!IN_PROGRESS.contains(locked.state()) && locked.state() != FAILED) {
									return Mono.just(locked);
								}

								return store.now(connection)
									.flatMap(now -> {
										final var cancelled = locked.toBuilder()
											.state(CANCELLED)
											.seq(locked.seq() + 1)
											.heartbeatAt(now)
											.finishedAt(now)
											.instance(instance.name())
											.build();

										return store.write(connection, id, text(cancelled))
											.then(auditedWrites.recordAction(connection, ENTITY, id, CANCELLED_ACTION,
												text(Map.of("state", locked.state().name(), "seq", locked.seq()))))
											.thenReturn(cancelled);
									});
							});
					})
					.reduce((earlier, later) -> later)
					.onErrorMap(DeletionJobStore.Busy.class, busy -> new HttpStatusException(HttpStatus.CONFLICT,
						"The job is in the middle of a batch; try again"));
			})
			.flatMap(checkpoint -> view(id, checkpoint));
	}

	/**
	 * Switches back on what a stopped deletion switched off, as its checkpoint recorded it: the
	 * agency's participation, its pickup locations, the staff accounts that were enabled, where there
	 * is an identity provider, and the Host LMS's ingest setting. A running or waiting job is refused
	 * as DELETION_RUNNING, and a finished one, which has deleted what it switched off, as
	 * DELETION_FINISHED. A CANCELLED, FAILED or BLOCKED job is left CANCELLED, so it cannot carry on
	 * with the library back on.
	 */
	public Mono<DeletionRestoreResult> restoreParticipation(UUID id, Actor actor) {
		return stored(id)
			.switchIfEmpty(Mono.error(() -> new HttpStatusException(HttpStatus.NOT_FOUND, "No deletion job with that id")))
			.flatMap(found -> {
				final var audit = new AuditContext(actor.identity().issuer(), actor.identity().subject(), actor.name(),
					SYSTEM, null, null, null, found.operationId());

				return auditedWrites.inTransaction(audit, status -> {
						final var connection = status.getConnection();

						return store.limitStatements(connection, CANCEL_WAIT, CANCEL_WAIT)
							.then(store.lock(connection, id))
							.map(this::read)
							.flatMap(locked -> switch (locked.state()) {
								case RUNNING, WAITING -> Mono.just(new Restored(locked,
									DeletionRestoreResult.refused(DeletionBlocker.running(id))));
								case FINISHED -> Mono.just(new Restored(locked,
									DeletionRestoreResult.refused(DeletionBlocker.finished(id))));
								default -> restore(connection, id, locked, audit);
							});
					})
					.reduce((earlier, later) -> later)
					.onErrorMap(DeletionJobStore.Busy.class, busy -> new HttpStatusException(HttpStatus.CONFLICT,
						"The job is in the middle of a batch; try again"));
			})
			.flatMap(done -> done.result().restored()
				? view(id, done.checkpoint()).map(job -> done.result().withJob(job))
				: Mono.just(done.result()));
	}

	private record Restored(DeletionCheckpoint checkpoint, DeletionRestoreResult result) {
	}

	// Each part answers the rows it changed; the agency and ingest parts answer -1 when the job recorded nothing for them
	private Mono<Restored> restore(Connection connection, UUID id, DeletionCheckpoint locked, AuditContext audit) {
		final var previous = locked.previous();
		final var agency = previous.agencyId() == null
			? Mono.just(-1L)
			: agencyService.setParticipation(previous.agencyId(), Boolean.TRUE.equals(previous.supplying()),
				Boolean.TRUE.equals(previous.borrowing()), audit);
		final var pickup = previous.pickupLocations().isEmpty()
			? Mono.just(0L)
			: locationService.setPickup(previous.agencyId(), previous.pickupLocations(), true);
		final var accounts = previous.enabledAccounts().isEmpty()
			? Mono.just(0L)
			: provisioning.enableAfterDeletion(previous.libraryId(), previous.enabledAccounts());
		final var ingest = previous.hostLmsId() == null
			? Mono.just(-1L)
			: hostLmsService.setIngest(previous.hostLmsId(), previous.ingest());

		// One after another: they share the transaction's connection
		return agency.flatMap(agencyRows -> pickup.flatMap(pickupRows -> accounts.flatMap(accountRows -> ingest
			.map(ingestRows -> {
				final var missing = new ArrayList<String>();
				if (agencyRows == 0) {
					missing.add("The agency");
				}
				if (pickupRows < previous.pickupLocations().size()) {
					missing.add((previous.pickupLocations().size() - pickupRows) + " pickup locations");
				}
				if (provisioning.hasIdentityProvider() && accountRows < previous.enabledAccounts().size()) {
					missing.add((previous.enabledAccounts().size() - accountRows) + " staff accounts");
				}
				if (ingestRows == 0) {
					missing.add("The Host LMS");
				}

				return new DeletionRestoreResult(true, null, List.of(), agencyRows > 0, pickupRows, accountRows,
					ingestRows > 0, missing);
			}))))
			.flatMap(result -> store.now(connection)
				.flatMap(now -> {
					final var after = locked.toBuilder()
						.state(CANCELLED)
						.seq(locked.seq() + 1)
						.heartbeatAt(now)
						.finishedAt(locked.finishedAt() == null ? now : locked.finishedAt())
						.instance(instance.name())
						.previous(DeletionPreviousState.NONE)
						.build();

					return store.write(connection, id, text(after))
						.then(auditedWrites.recordAction(connection, ENTITY, id, RESTORED, text(Map.of(
							"state", locked.state().name(),
							"agencyParticipation", result.agencyParticipation(),
							"pickupLocations", result.pickupLocations(),
							"staffAccounts", result.staffAccounts(),
							"ingest", result.ingest(),
							"missing", result.missing()))))
						.thenReturn(new Restored(after, result));
				}));
	}

	public Mono<DeletionJobView> find(UUID id) {
		return stored(id).flatMap(checkpoint -> view(id, checkpoint));
	}

	/** Newest first, at most {@value #MAX_PAGE_SIZE} a page. */
	public Flux<DeletionJobView> page(int page, int size) {
		final var bounded = Math.max(1, Math.min(size, MAX_PAGE_SIZE));

		return transaction(
				connection -> store.page(connection, DeletionCheckpoint.KIND, Math.max(0, page) * bounded, bounded))
			.flatMap(json -> Mono.justOrEmpty(readable(null, json)))
			.collectList()
			.flatMapMany(checkpoints -> startedBy(checkpoints.stream().map(DeletionCheckpoint::operationId).toList())
				.flatMapMany(names -> Flux.fromIterable(checkpoints)
					.map(checkpoint -> DeletionJobView.of(idOf(checkpoint), checkpoint, names.get(checkpoint.operationId())))));
	}

	/** Resumes, on this instance, every job that waits or whose runner has stopped writing. */
	@AppTask
	@Scheduled(initialDelay = "60s", fixedDelay = "60s")
	public void resumeOnSchedule() {
		resumeAll().subscribe(null, failure -> log.error("Resuming deletion jobs failed", failure));
	}

	/** Completes when every job it resumed has stopped. */
	Mono<Void> resumeAll() {
		return transaction(
				connection -> store.resumable(connection, DeletionCheckpoint.KIND, STALE))
			.collectList()
			.flatMapMany(Flux::fromIterable)
			.flatMap(id -> run(id, false)
				.onErrorResume(failure -> {
					log.error("Deletion job {} could not be resumed on this instance", id, failure);
					return Mono.empty();
				}), RESUME_CONCURRENCY)
			.then();
	}

	/** Runs the job here until it stops, if this instance can claim it. */
	Mono<Void> run(UUID id) {
		return run(id, false);
	}

	private void launch(UUID id) {
		run(id, false).subscribe(null, failure -> log.error("Deletion job {} stopped unexpectedly", id, failure));
	}

	private void launch(UUID id, Mono<DeletionCheckpoint> claimed) {
		process(id, claimed).subscribe(null, failure -> log.error("Deletion job {} stopped unexpectedly", id, failure));
	}

	private Mono<Void> run(UUID id, boolean resumeFailed) {
		return process(id, claim(id, resumeFailed));
	}

	private Mono<Void> process(UUID id, Mono<DeletionCheckpoint> claimed) {
		return claimed
			.flatMapMany(checkpoint -> runner.processJobInstance(new DeletionJob(nameOf(checkpoint), chunks,
				actorOf(checkpoint.operationId()), checkpoint.seq())))
			.then()
			.onErrorResume(DeletionStop.FenceLost.class, lost -> {
				log.debug("Deletion job {}: another runner holds it", id);
				return Mono.empty();
			})
			.onErrorResume(DeletionStop.NoBatchSlot.class, waiting -> {
				log.debug("Deletion job {}: no batch slot free; waiting for the next resume", id);
				return settle(id, waiting.seq(), WAITING, null);
			})
			.onErrorResume(DeletionStop.Contended.class, contended -> settleContended(id, contended))
			.onErrorResume(DeletionStop.Failed.class, failed -> {
				log.warn("Deletion job {} failed: {}", id, failed.code(), failed.getCause());
				return settle(id, failed.seq(), FAILED, failed.code());
			});
	}

	private Mono<AuditContext> actorOf(UUID operation) {
		return auditedWrites.recorded(List.of(operation), STARTED)
			.next()
			.map(recorded -> recorded.context(SYSTEM));
	}

	/**
	 * Takes the job for this runner: one that waits, one whose runner has not written for
	 * {@link #STALE}, or, when a start asks, one that failed. Empty when another runner holds it.
	 */
	private Mono<DeletionCheckpoint> claim(UUID id, boolean resumeFailed) {
		return locked(id, (connection, checkpoint, now) -> {
			final var stale = checkpoint.heartbeatAt() == null
				|| Instant.parse(checkpoint.heartbeatAt()).plus(STALE).isBefore(Instant.parse(now));
			final var claimable = checkpoint.state() == WAITING
				|| (IN_PROGRESS.contains(checkpoint.state()) && stale)
				|| (resumeFailed && checkpoint.state() == FAILED);

			if (!claimable) {
				return Mono.empty();
			}

			final var claimed = checkpoint.toBuilder()
				.state(RUNNING)
				.errorCode(null)
				.contended(checkpoint.state() == FAILED ? 0 : checkpoint.contended())
				.build()
				.next(now, instance.name());

			return store.write(connection, id, text(claimed)).thenReturn(claimed);
		});
	}

	/** Records how a runner stopped, if the job is still where that runner left it. */
	private Mono<Void> settle(UUID id, long seq, DeletionJobState state, @Nullable String errorCode) {
		return settle(id, seq, checkpoint -> checkpoint.toBuilder().state(state).errorCode(errorCode)).then();
	}

	/** WAITING for the next resume, or FAILED once the same batch has been rolled back {@link #MAX_CONTENDED} times. */
	private Mono<Void> settleContended(UUID id, DeletionStop.Contended contended) {
		return settle(id, contended.seq(), checkpoint -> {
				final var times = checkpoint.contended() + 1;

				return times >= MAX_CONTENDED
					? checkpoint.toBuilder().state(FAILED).errorCode(DeletionStop.Failed.CONTENDED).contended(times)
					: checkpoint.toBuilder().state(WAITING).contended(times);
			})
			.doOnNext(settled -> {
				if (settled.state() == FAILED) {
					log.warn("Deletion job {} failed: {} batches in a row were rolled back by another writer; the last: {}",
						id, settled.contended(), contended.getCause().getMessage());
				}
				else {
					log.info("Deletion job {}: a batch waited on another writer and was rolled back ({} of {} in a row);"
						+ " retried at the next resume: {}", id, settled.contended(), MAX_CONTENDED, contended.getCause().getMessage());
				}
			})
			.then();
	}

	private Mono<DeletionCheckpoint> settle(UUID id, long seq,
		Function<DeletionCheckpoint, DeletionCheckpoint.DeletionCheckpointBuilder> stopped) {

		return locked(id, (connection, checkpoint, now) -> {
			if (checkpoint.seq() != seq || checkpoint.state() != RUNNING) {
				return Mono.<DeletionCheckpoint>empty();
			}

			final var settled = stopped.apply(checkpoint).build().next(now, instance.name());

			return store.write(connection, id, text(settled)).thenReturn(settled);
		});
	}

	private interface LockedWork {
		Mono<DeletionCheckpoint> apply(Connection connection, DeletionCheckpoint checkpoint, String now);
	}

	/** Empty when another runner holds the job, or when this instance cannot read its checkpoint. */
	private Mono<DeletionCheckpoint> locked(UUID id, LockedWork work) {
		return transaction(connection ->
				store.limitStatements(connection, STATEMENT_TIMEOUT, DeletionChunks.LOCK_TIMEOUT)
					.then(store.lockNowait(connection, id))
					.flatMap(json -> Mono.justOrEmpty(readable(id, json)))
					.flatMap(checkpoint -> store.now(connection)
						.flatMap(now -> work.apply(connection, checkpoint, now))))
			.onErrorResume(DeletionJobStore.Busy.class, busy -> Flux.empty())
			// Not next(): cancelling before the commit would roll the write back
			.singleOrEmpty();
	}

	private Mono<DeletionCheckpoint> stored(UUID id) {
		return transaction(connection -> store.find(connection, id, DeletionCheckpoint.KIND))
			.singleOrEmpty()
			.map(this::read);
	}


	private Mono<DeletionJobView> view(UUID id, DeletionCheckpoint checkpoint) {
		return startedBy(List.of(checkpoint.operationId()))
			.map(names -> DeletionJobView.of(id, checkpoint, names.get(checkpoint.operationId())));
	}

	private Mono<Map<UUID, String>> startedBy(List<UUID> operationIds) {
		return auditedWrites.recorded(operationIds, STARTED)
			.filter(recorded -> recorded.name() != null)
			.collectMap(RecordedAction::operation, RecordedAction::name);
	}

	private <T> Flux<T> transaction(Function<Connection, ? extends Publisher<T>> work) {
		return Flux.from(operations.withTransaction(status -> work.apply(status.getConnection())));
	}

	static String nameOf(DeletionCheckpoint checkpoint) {
		return "decommission:" + checkpoint.targetKey() + ":run:" + checkpoint.run();
	}

	static UUID idOf(DeletionCheckpoint checkpoint) {
		return idOf(nameOf(checkpoint));
	}

	static UUID idOf(String name) {
		return UUIDUtils.nameUUIDFromNamespaceAndString(Job.NS, name);
	}

	private DeletionCheckpoint read(String json) {
		try {
			return mapper.readValue(json, DeletionCheckpoint.class);
		}
		catch (IOException e) {
			throw new IllegalStateException("Cannot read a deletion checkpoint", e);
		}
	}

	/**
	 * Empty for a checkpoint this instance cannot read, such as one a newer release wrote with a
	 * step this one does not know: it is left for an instance that can, and stops no other job.
	 */
	private Optional<DeletionCheckpoint> readable(@Nullable UUID id, String json) {
		try {
			return Optional.of(mapper.readValue(json, DeletionCheckpoint.class));
		}
		catch (IOException | RuntimeException unreadable) {
			log.warn("Deletion job {}: this instance cannot read its checkpoint; leaving it", id, unreadable);
			return Optional.empty();
		}
	}

	private String text(Object value) {
		try {
			return mapper.writeValueAsString(value);
		}
		catch (IOException e) {
			throw new IllegalStateException("Cannot write deletion job JSON", e);
		}
	}
}
