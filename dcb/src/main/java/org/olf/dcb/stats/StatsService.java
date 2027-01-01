package org.olf.dcb.stats;

import org.olf.dcb.coordination.NodePresenceRegistry;

import io.micronaut.scheduling.annotation.Scheduled;
import jakarta.inject.Singleton;
import lombok.extern.slf4j.Slf4j;

/** Periodically publishes this instance's heartbeat for the shared node roster. */
@Singleton
@Slf4j
public class StatsService implements Runnable {

	private final NodePresenceRegistry nodePresenceRegistry;

	public StatsService(NodePresenceRegistry nodePresenceRegistry) {
		this.nodePresenceRegistry = nodePresenceRegistry;
	}

	@Override
	@Scheduled(initialDelay = "2m", fixedDelay = "${dcb.stats.interval:5m}")
	public void run() {
		try {
			nodePresenceRegistry.heartbeatLocalNode();
		} catch (RuntimeException error) {
			log.error("Unable to update the node roster", error);
		}
	}
}
