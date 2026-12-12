package org.olf.dcb.core.deletion;

import java.util.UUID;

import io.micronaut.core.annotation.Nullable;
import io.micronaut.serde.annotation.Serdeable;

/**
 * One step of a job as the checkpoint records it: what it does, to which library, agency or Host
 * LMS, and how far it has got. The job runs its steps in order, one batch at a time.
 */
@Serdeable
public record DeletionStep(
	DeletionStepKind kind,
	@Nullable UUID libraryId,
	@Nullable UUID agencyId,
	@Nullable String agencyCode,
	@Nullable UUID hostLmsId,
	@Nullable String hostLmsCode,
	@Nullable String label,
	long done,
	long total,
	String state) {

	static DeletionStep of(DeletionStepKind kind, DeletionTarget target) {
		return new DeletionStep(kind, target.libraryId(), target.agencyId(), target.agencyCode(),
			target.hostLmsId(), target.hostLmsCode(), target.label(), 0, 0, DeletionPhase.PENDING);
	}

	DeletionTarget target() {
		return new DeletionTarget(libraryId, agencyId, agencyCode, hostLmsId, hostLmsCode, label);
	}

	boolean started() {
		return !DeletionPhase.PENDING.equals(state);
	}

	/** This step to run again from the start. */
	DeletionStep again() {
		return new DeletionStep(kind, libraryId, agencyId, agencyCode, hostLmsId, hostLmsCode, label, 0, 0, DeletionPhase.PENDING);
	}

	DeletionStep starting(long total) {
		return new DeletionStep(kind, libraryId, agencyId, agencyCode, hostLmsId, hostLmsCode, label, done, total, DeletionPhase.RUNNING);
	}

	DeletionStep progressed(long rows) {
		return new DeletionStep(kind, libraryId, agencyId, agencyCode, hostLmsId, hostLmsCode, label, done + rows, total, DeletionPhase.RUNNING);
	}

	DeletionStep finished() {
		return new DeletionStep(kind, libraryId, agencyId, agencyCode, hostLmsId, hostLmsCode, label, done, Math.max(done, total),
			DeletionPhase.DONE);
	}

	DeletionPhase phase() {
		return new DeletionPhase(label == null ? kind.name() : label + ": " + kind.name(), done, total, state);
	}
}
