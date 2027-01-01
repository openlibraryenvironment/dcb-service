package org.olf.dcb.storage.postgres;

import java.time.Duration;
import java.util.Set;
import java.util.stream.Collectors;

import io.micronaut.context.annotation.Requires;
import io.r2dbc.spi.Connection;
import io.r2dbc.spi.ConnectionFactory;
import io.r2dbc.spi.Statement;
import io.r2dbc.spi.Wrapped;
import jakarta.inject.Named;
import jakarta.inject.Singleton;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

@Singleton
@Requires(property = "dcb.federation.lock-provider", value = "postgres")
public class PostgresJobLockStore {

	// Reserved for whole-job session locks. Deletion batch slots use a different namespace.
	private static final int JOB_LOCK_NAMESPACE = 0x4443424A;
	private static final Duration DATABASE_TIMEOUT = Duration.ofSeconds(5);

	private final ConnectionFactory sessions;

	PostgresJobLockStore(@Named("default") ConnectionFactory factory) {
		// Use the configured driver directly. Closing a pooled connection can leave session locks
		// behind. The shared lock session also needs to stay outside the job's query pool.
		while (factory instanceof Wrapped<?> wrapper && wrapper.unwrap() instanceof ConnectionFactory underlying) {
			if (factory == underlying) {
				throw new IllegalArgumentException("Cannot unwrap the PostgreSQL job lock connection factory");
			}
			factory = underlying;
		}
		sessions = factory;
	}

	public Mono<Connection> openSession() {
		return Mono.defer(() -> Mono.<Connection>from(sessions.create()))
			.switchIfEmpty(Mono.error(() -> new IllegalStateException("PostgreSQL did not open a job lock session")))
			.timeout(DATABASE_TIMEOUT);
	}

	public Mono<Boolean> tryAcquire(Connection connection, int jobKey) {
		return result(connection, """
			select pg_try_advisory_lock($1, $2)
			where not pg_is_in_recovery()
			""", jobKey)
			.switchIfEmpty(Mono.error(() -> new IllegalStateException("Job locks require the writable PostgreSQL primary")));
	}

	public Mono<Boolean> release(Connection connection, int jobKey) {
		return result(connection, "select pg_advisory_unlock($1, $2)", jobKey).defaultIfEmpty(false);
	}

	public Mono<Set<Integer>> heldKeys(Connection connection) {
		return Mono.defer(() -> Flux.from(connection.createStatement("""
				select objid::integer from pg_locks
				where not pg_is_in_recovery() and locktype = 'advisory' and pid = pg_backend_pid()
				  and granted and classid = cast($1 as oid) and objsubid = 2 and mode = 'ExclusiveLock'
				""").bind(0, JOB_LOCK_NAMESPACE).execute())
			.concatMap(rows -> rows.map((row, metadata) -> row.get(0, Integer.class)))
			.collect(Collectors.toSet())).timeout(DATABASE_TIMEOUT);
	}

	public Mono<Void> closeSession(Connection connection) {
		return Mono.defer(() -> Mono.from(connection.close())).timeout(DATABASE_TIMEOUT);
	}

	private Mono<Boolean> result(Connection connection, String sql, int key) {
		return Mono.defer(() -> {
			Statement statement = connection.createStatement(sql).bind(0, JOB_LOCK_NAMESPACE).bind(1, key);
			return Flux.from(statement.execute())
				.concatMap(rows -> rows.map((row, metadata) -> row.get(0, Boolean.class)))
				.singleOrEmpty();
		}).timeout(DATABASE_TIMEOUT);
	}
}
