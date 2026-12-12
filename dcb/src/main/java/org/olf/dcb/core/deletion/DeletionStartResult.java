package org.olf.dcb.core.deletion;

import java.util.List;

import io.micronaut.core.annotation.Nullable;
import io.micronaut.serde.annotation.Serdeable;

/** A refused start is a result, not an error: {@code started} false, with what blocks it. */
@Serdeable
public record DeletionStartResult(boolean started, @Nullable DeletionJobView job, List<DeletionBlocker> blockers) {
	public DeletionStartResult {
		blockers = blockers == null ? List.of() : List.copyOf(blockers);
	}
}
