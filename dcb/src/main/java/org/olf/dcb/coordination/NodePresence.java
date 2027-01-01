package org.olf.dcb.coordination;

import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

public record NodePresence(UUID id, String name, String nodeStart, boolean scheduledTasks,
	Optional<Instant> lastHeartbeat) {
}
