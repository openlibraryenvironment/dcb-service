package org.olf.dcb.request.failure;

import java.time.Instant;

import io.micronaut.core.annotation.Nullable;
import io.micronaut.serde.annotation.Serdeable;

@Serdeable
public record FailureClassification(FailureCause cause, @Nullable Instant failedAt, boolean reviewed) {
	public FailureClassification(FailureCause cause, @Nullable Instant failedAt) {
		this(cause, failedAt, false);
	}

	public FailureCode code() {
		return cause.code();
	}

	public boolean isClassified() {
		return cause != FailureCause.UNCLASSIFIED;
	}
}
