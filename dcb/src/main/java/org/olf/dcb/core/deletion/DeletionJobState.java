package org.olf.dcb.core.deletion;

import java.util.EnumSet;
import java.util.Set;

import io.micronaut.serde.annotation.Serdeable;

@Serdeable
public enum DeletionJobState {
	RUNNING,
	BLOCKED,
	/** Ready to run, or waiting for a free batch slot; the next resume picks it up. */
	WAITING,
	CANCELLED,
	FAILED,
	FINISHED;

	/** A job in one of these still owns its target: a second start is refused. */
	public static final Set<DeletionJobState> IN_PROGRESS = EnumSet.of(RUNNING, BLOCKED, WAITING);
}
