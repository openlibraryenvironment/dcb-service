package org.olf.dcb.core.deletion;

import io.micronaut.serde.annotation.Serdeable;

/** One step of a deletion job, with its progress. {@code state} is PENDING, RUNNING or DONE. */
@Serdeable
public record DeletionPhase(String name, long done, long total, String state) {
	static final String PENDING = "PENDING";
	static final String RUNNING = "RUNNING";
	static final String DONE = "DONE";

	static DeletionPhase pending(String name) {
		return new DeletionPhase(name, 0, 0, PENDING);
	}

	DeletionPhase started(long total) {
		return new DeletionPhase(name, done, total, RUNNING);
	}

	DeletionPhase progressed(long rows) {
		return new DeletionPhase(name, done + rows, total, RUNNING);
	}

	DeletionPhase finished() {
		return new DeletionPhase(name, done, Math.max(total, done), DONE);
	}
}
