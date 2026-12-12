package org.olf.dcb.storage.postgres;

import java.time.Duration;
import java.time.OffsetDateTime;
import java.util.UUID;

import org.olf.dcb.storage.DeletionJobStore;

import io.r2dbc.spi.Connection;
import io.r2dbc.spi.R2dbcException;
import io.r2dbc.spi.Statement;
import jakarta.inject.Singleton;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

@Singleton
public class PostgresDeletionJobStore implements DeletionJobStore {
	// Advisory lock keys are (BATCH_SLOT_NAMESPACE, slot); nothing else in DCB takes advisory locks
	static final int BATCH_SLOT_NAMESPACE = 0x44454C42;

	private static final String LOCK_NOT_AVAILABLE = "55P03";

	@Override
	public Mono<String> now(Connection connection) {
		return Flux.from(connection.createStatement("select now()").execute())
			.concatMap(result -> result.map((row, metadata) -> row.get(0, OffsetDateTime.class)))
			.singleOrEmpty()
			.map(now -> now.toInstant().toString());
	}

	@Override
	public Mono<Void> limitStatements(Connection connection, Duration statementTimeout, Duration lockTimeout) {
		return setting(connection, "statement_timeout", statementTimeout)
			.then(setting(connection, "lock_timeout", lockTimeout));
	}

	@Override
	public Mono<Boolean> insertIfAbsent(Connection connection, UUID id, String json) {
		return Flux.from(connection.createStatement(
					"insert into job_checkpoint (id, value) values ($1, cast($2 as jsonb)) on conflict (id) do nothing")
				.bind("$1", id)
				.bind("$2", json)
				.execute())
			.concatMap(result -> result.getRowsUpdated())
			.reduce(0L, Long::sum)
			.map(inserted -> inserted > 0);
	}

	@Override
	public Mono<String> lockNowait(Connection connection, UUID id) {
		return text(connection.createStatement("select value::text from job_checkpoint where id = $1 for update nowait")
				.bind("$1", id))
			.singleOrEmpty()
			.onErrorMap(R2dbcException.class, failure -> LOCK_NOT_AVAILABLE.equals(failure.getSqlState())
				? new Busy() : failure);
	}

	@Override
	public Mono<String> lock(Connection connection, UUID id) {
		return text(connection.createStatement("select value::text from job_checkpoint where id = $1 for update")
				.bind("$1", id))
			.singleOrEmpty()
			.onErrorMap(R2dbcException.class, failure -> LOCK_NOT_AVAILABLE.equals(failure.getSqlState())
				? new Busy() : failure);
	}

	@Override
	public Mono<Void> write(Connection connection, UUID id, String json) {
		return Flux.from(connection.createStatement("update job_checkpoint set value = cast($2 as jsonb) where id = $1")
				.bind("$1", id)
				.bind("$2", json)
				.execute())
			.concatMap(result -> result.getRowsUpdated())
			.then();
	}

	@Override
	public Mono<Boolean> takeBatchSlot(Connection connection, int slots) {
		return trySlot(connection, 0, slots);
	}

	private static Mono<Boolean> trySlot(Connection connection, int slot, int slots) {
		if (slot >= slots) {
			return Mono.just(false);
		}

		return Flux.from(connection.createStatement("select pg_try_advisory_xact_lock($1, $2)")
				.bind("$1", BATCH_SLOT_NAMESPACE)
				.bind("$2", slot)
				.execute())
			.concatMap(result -> result.map((row, metadata) -> Boolean.TRUE.equals(row.get(0, Boolean.class))))
			.singleOrEmpty()
			.flatMap(taken -> taken ? Mono.just(true) : trySlot(connection, slot + 1, slots));
	}

	@Override
	public Mono<String> find(Connection connection, UUID id, String kind) {
		return text(connection.createStatement("select value::text from job_checkpoint where id = $1 and value->>'kind' = $2")
				.bind("$1", id)
				.bind("$2", kind))
			.singleOrEmpty();
	}

	@Override
	public Flux<String> findByTarget(Connection connection, String kind, String targetKey) {
		return text(connection.createStatement("""
				select value::text from job_checkpoint
				where value->>'kind' = $1 and value->>'targetKey' = $2
				order by cast(value->>'run' as integer) desc""")
			.bind("$1", kind)
			.bind("$2", targetKey));
	}

	@Override
	public Flux<String> page(Connection connection, String kind, int offset, int size) {
		return text(connection.createStatement("""
				select value::text from job_checkpoint where value->>'kind' = $1
				order by value->>'startedAt' desc, id offset $2 limit $3""")
			.bind("$1", kind)
			.bind("$2", offset)
			.bind("$3", size));
	}

	@Override
	public Flux<UUID> resumable(Connection connection, String kind, Duration stale) {
		return Flux.from(connection.createStatement("""
					select id from job_checkpoint
					where value->>'kind' = $1
					  and (value->>'state' = 'WAITING'
					    or (value->>'state' in ('RUNNING', 'BLOCKED')
					      and cast(value->>'heartbeatAt' as timestamptz) < now() - make_interval(secs => $2)))
					order by value->>'startedAt'""")
				.bind("$1", kind)
				.bind("$2", (double) stale.toSeconds())
				.execute())
			.concatMap(result -> result.map((row, metadata) -> row.get(0, UUID.class)));
	}

	private static Mono<Void> setting(Connection connection, String name, Duration value) {
		return Flux.from(connection.createStatement("select set_config($1, $2, true)")
				.bind("$1", name)
				.bind("$2", value.toMillis() + "ms")
				.execute())
			.concatMap(result -> result.map((row, metadata) -> row.get(0, String.class)))
			.then();
	}

	private static Flux<String> text(Statement statement) {
		return Flux.from(statement.execute())
			.concatMap(result -> result.map((row, metadata) -> row.get(0, String.class)));
	}
}
