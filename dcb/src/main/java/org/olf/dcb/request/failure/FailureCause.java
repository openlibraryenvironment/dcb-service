package org.olf.dcb.request.failure;

import io.micronaut.core.annotation.Nullable;
import io.micronaut.serde.annotation.Serdeable;

/** A staff-facing cause: its stable key, its wording, and the patron-facing code it falls under. */
@Serdeable
public record FailureCause(String key, String label, FailureCode code, @Nullable String ticket) {
	public static final FailureCause UNCLASSIFIED =
		new FailureCause("unclassified", "Not yet classified", FailureCode.OTHER, null);
}
