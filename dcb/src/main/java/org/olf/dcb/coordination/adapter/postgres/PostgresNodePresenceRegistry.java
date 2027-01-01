package org.olf.dcb.coordination.adapter.postgres;

import java.time.Duration;
import java.util.Date;
import java.util.Optional;
import java.util.UUID;

import org.olf.dcb.coordination.NodePresence;
import org.olf.dcb.coordination.NodePresenceRegistry;
import org.olf.dcb.storage.postgres.PostgresNodePresenceStore;

import io.micronaut.context.annotation.Requires;
import io.micronaut.context.env.Environment;
import jakarta.inject.Named;
import jakarta.inject.Singleton;
import reactor.core.publisher.Flux;

@Singleton
@Named("postgres")
@Requires(property = "dcb.federation.presence-provider", value = "postgres")
class PostgresNodePresenceRegistry implements NodePresenceRegistry {

	private static final Duration WRITE_TIMEOUT = Duration.ofSeconds(20);

	private final PostgresNodePresenceStore store;
	private final Environment environment;
	private final UUID nodeId = UUID.randomUUID();
	private final String nodeStart = new Date().toString();

	private NodePresence localNode;

	PostgresNodePresenceRegistry(PostgresNodePresenceStore store, Environment environment) {
		this.store = store;
		this.environment = environment;
	}

	@Override
	public synchronized void registerLocalNode(boolean scheduledTasks) {
		var name = environment.getProperty("hostname", String.class)
			.filter(hostname -> !hostname.isBlank())
			.orElse("dcb-" + nodeId);
		// Retain the registration data so a heartbeat can recover from a failed startup write.
		localNode = new NodePresence(nodeId, name, nodeStart, scheduledTasks, Optional.empty());
		store.upsert(localNode, false, lifetime()).block(WRITE_TIMEOUT);
	}

	@Override
	public synchronized void heartbeatLocalNode() {
		if (localNode != null) {
			store.upsert(localNode, true, lifetime()).then(store.pruneExpired()).block(WRITE_TIMEOUT);
		}
	}

	@Override
	public synchronized void deregisterLocalNode() {
		localNode = null;
		store.delete(nodeId).block(WRITE_TIMEOUT);
	}

	@Override
	public Flux<NodePresence> listNodes() {
		return store.listActive();
	}

	private Duration lifetime() {
		return environment.getProperty("dcb.stats.interval", Duration.class)
			.orElse(Duration.ofMinutes(5)).multipliedBy(3);
	}
}
