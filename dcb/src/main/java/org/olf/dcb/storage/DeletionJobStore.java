package org.olf.dcb.storage;

import java.time.Duration;
import java.util.UUID;

import io.r2dbc.spi.Connection;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

/**
 * Deletion jobs in {@code job_checkpoint}, whose {@code value} holds each job's JSON, and the
 * fence that lets exactly one runner write a job: its row lock, taken for one transaction.
 * {@code job_checkpoint} holds a row per job of every kind, tens in all, so reading it whole is cheap.
 */
public interface DeletionJobStore {
	/** The row is locked by another transaction. */
	final class Busy extends RuntimeException {
		public Busy() {
			super("The job is held by another runner", null, false, false);
		}
	}

	/** The database clock, as an ISO-8601 instant. */
	Mono<String> now(Connection connection);

	/** Bounds every later statement of this transaction. */
	Mono<Void> limitStatements(Connection connection, Duration statementTimeout, Duration lockTimeout);

	/** @return whether this call inserted the row; false when the id already had one */
	Mono<Boolean> insertIfAbsent(Connection connection, UUID id, String json);

	/** The job's JSON, its row locked until the transaction ends; {@link Busy} at once if another holds it. */
	Mono<String> lockNowait(Connection connection, UUID id);

	/** The job's JSON, its row locked until the transaction ends, waiting for the lock up to the lock timeout. */
	Mono<String> lock(Connection connection, UUID id);

	Mono<Void> write(Connection connection, UUID id, String json);

	/** @return whether this transaction took one of {@code slots} batch slots, held until it ends */
	Mono<Boolean> takeBatchSlot(Connection connection, int slots);

	Mono<String> find(Connection connection, UUID id, String kind);

	/** Every deletion job of one target, newest run first. */
	Flux<String> findByTarget(Connection connection, String kind, String targetKey);

	/** Deletion jobs by start, newest first. */
	Flux<String> page(Connection connection, String kind, int offset, int size);

	/** Jobs to resume: waiting, or running or blocked with a heartbeat older than {@code stale}. */
	Flux<UUID> resumable(Connection connection, String kind, Duration stale);
}
