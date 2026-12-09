package org.olf.dcb.core.audit;

import java.time.Instant;

import io.r2dbc.spi.Connection;
import jakarta.inject.Singleton;
import lombok.extern.slf4j.Slf4j;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

/**
 * Deletes data change log entries older than a cutoff, in batches, and records the purge itself
 * as an entry naming who purged, the cutoff and how many went. The log refuses deletion except in
 * a transaction that sets dcb.data_change_log_purge, which only this does.
 */
@Slf4j
@Singleton
public class DataChangeLogPurgeService {
	static final int BATCH = 10_000;
	// One call is bounded; a caller with more to purge calls again
	static final int MAX_PER_CALL = 100_000;

	public record Result(long deleted, boolean more) {
	}

	private final AuditedWrites auditedWrites;

	public DataChangeLogPurgeService(AuditedWrites auditedWrites) {
		this.auditedWrites = auditedWrites;
	}

	public Mono<Result> purgeBefore(Instant cutoff, AuditContext context) {
		return auditedWrites.inTransaction(context, status -> {
				final var connection = status.getConnection();

				return execute(connection, "select set_config('dcb.data_change_log_purge', 'on', true)")
					.then(deleteBatches(connection, cutoff, 0L))
					.flatMap(deleted -> record(connection, cutoff, deleted).thenReturn(deleted));
			})
			.reduce((earlier, later) -> later)
			.map(deleted -> new Result(deleted, deleted >= MAX_PER_CALL))
			.doOnSuccess(result -> log.info("Data change log purged before {}: {} entries by {}{}", cutoff,
				result.deleted(), context.loggableActor(),
				result.more() ? ", more remain" : ""));
	}

	private static Mono<Long> deleteBatches(Connection connection, Instant cutoff, long deletedSoFar) {
		if (deletedSoFar >= MAX_PER_CALL) {
			return Mono.just(deletedSoFar);
		}

		return Flux.from(connection.createStatement("""
				delete from data_change_log where id in (
					select id from data_change_log where timestamp_logged < $1 limit %d)""".formatted(BATCH))
				.bind("$1", cutoff)
				.execute())
			.concatMap(result -> result.getRowsUpdated())
			.reduce(0L, Long::sum)
			.flatMap(deleted -> deleted == 0
				? Mono.just(deletedSoFar)
				: deleteBatches(connection, cutoff, deletedSoFar + deleted));
	}

	private static Mono<Void> record(Connection connection, Instant cutoff, long deleted) {
		return Flux.from(connection.createStatement("""
				insert into data_change_log (id, entity_type, action_info, changes, timestamp_logged,
					last_edited_by, actor_issuer, actor_subject, actor_system, reason, operation_id)
				values (gen_random_uuid(), 'data_change_log', 'PURGE',
					jsonb_build_object('before', $1::text, 'deleted', $2::bigint), current_timestamp,
					nullif(current_setting('dcb.actor_name', true), ''),
					nullif(current_setting('dcb.actor_issuer', true), ''),
					nullif(current_setting('dcb.actor_subject', true), ''),
					nullif(current_setting('dcb.actor_system', true), ''),
					nullif(current_setting('dcb.change_reason', true), ''),
					nullif(current_setting('dcb.operation_id', true), '')::uuid)""")
				.bind("$1", cutoff.toString())
				.bind("$2", deleted)
				.execute())
			.concatMap(result -> result.getRowsUpdated())
			.then();
	}

	private static Mono<Void> execute(Connection connection, String sql) {
		return Flux.from(connection.createStatement(sql).execute())
			.concatMap(result -> result.map((row, metadata) -> 1))
			.then();
	}
}
