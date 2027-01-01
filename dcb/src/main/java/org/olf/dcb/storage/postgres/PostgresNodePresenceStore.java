package org.olf.dcb.storage.postgres;

import java.time.Duration;
import java.time.OffsetDateTime;
import java.util.Optional;
import java.util.UUID;

import org.olf.dcb.coordination.NodePresence;

import io.micronaut.context.annotation.Requires;
import io.micronaut.data.r2dbc.operations.R2dbcOperations;
import io.r2dbc.spi.Result;
import jakarta.inject.Singleton;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

@Singleton
@Requires(property = "dcb.federation.presence-provider", value = "postgres")
public class PostgresNodePresenceStore {

	private final R2dbcOperations operations;

	PostgresNodePresenceStore(R2dbcOperations operations) {
		this.operations = operations;
	}

	public Mono<Void> upsert(NodePresence node, boolean heartbeat, Duration lifetime) {
		return Flux.from(operations.withConnection(connection -> Flux.from(connection.createStatement("""
				insert into dcb_node_presence (node_id, name, node_start, scheduled_tasks, last_heartbeat_at, expires_at)
				values ($1, $2, $3, $4, case when $5 then statement_timestamp() end,
					statement_timestamp() + make_interval(secs => $6))
				on conflict (node_id) do update set
					name = excluded.name, node_start = excluded.node_start, scheduled_tasks = excluded.scheduled_tasks,
					last_heartbeat_at = excluded.last_heartbeat_at, expires_at = excluded.expires_at
				""")
			.bind(0, node.id()).bind(1, node.name()).bind(2, node.nodeStart()).bind(3, node.scheduledTasks())
			.bind(4, heartbeat).bind(5, lifetime.toMillis() / 1000.0)
			.execute()).concatMap(Result::getRowsUpdated))).then();
	}

	public Flux<NodePresence> listActive() {
		return Flux.from(operations.withConnection(connection -> Flux.from(connection.createStatement("""
				select node_id, name, node_start, scheduled_tasks, last_heartbeat_at
				from dcb_node_presence
				where expires_at > statement_timestamp()
				""").execute())
			.concatMap(result -> result.map((row, metadata) -> new NodePresence(
				row.get("node_id", UUID.class),
				row.get("name", String.class),
				row.get("node_start", String.class),
				row.get("scheduled_tasks", Boolean.class),
				Optional.ofNullable(row.get("last_heartbeat_at", OffsetDateTime.class)).map(OffsetDateTime::toInstant))))));
	}

	public Mono<Void> delete(UUID nodeId) {
		return Flux.from(operations.withConnection(connection -> Flux.from(connection
			.createStatement("delete from dcb_node_presence where node_id = $1")
			.bind(0, nodeId).execute()).concatMap(Result::getRowsUpdated))).then();
	}

	public Mono<Void> pruneExpired() {
		return Flux.from(operations.withConnection(connection -> Flux.from(connection.createStatement("""
				delete from dcb_node_presence where node_id in (
					select node_id from dcb_node_presence
					where expires_at <= statement_timestamp()
					order by expires_at
					limit 100 for update skip locked
				)
				""").execute()).concatMap(Result::getRowsUpdated))).then();
	}
}
