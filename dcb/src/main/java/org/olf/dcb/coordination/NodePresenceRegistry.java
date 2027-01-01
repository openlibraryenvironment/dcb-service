package org.olf.dcb.coordination;

import reactor.core.publisher.Flux;

public interface NodePresenceRegistry {

	void registerLocalNode(boolean scheduledTasks);

	void heartbeatLocalNode();

	void deregisterLocalNode();

	/** Read the roster without blocking the subscriber's thread. */
	Flux<NodePresence> listNodes();
}
