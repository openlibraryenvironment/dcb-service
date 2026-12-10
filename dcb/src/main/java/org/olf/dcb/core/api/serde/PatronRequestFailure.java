package org.olf.dcb.core.api.serde;

import java.time.Instant;

import org.olf.dcb.request.failure.FailureCode;

import io.micronaut.core.annotation.Nullable;
import io.micronaut.serde.annotation.Serdeable;

/**
 * Why a patron's request failed, safe to show the patron: a code from a fixed set, plain words for it,
 * when it failed, and whether library staff have looked at it since. No library system detail.
 */
@Serdeable
public record PatronRequestFailure(FailureCode code, String message, @Nullable Instant failedAt,
	boolean libraryIsLooking) { }
