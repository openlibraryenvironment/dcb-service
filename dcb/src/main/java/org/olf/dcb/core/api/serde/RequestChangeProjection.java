package org.olf.dcb.core.api.serde;

import java.time.Instant;
import java.util.UUID;

import io.micronaut.core.annotation.Introspected;
import io.micronaut.core.annotation.Nullable;
import jakarta.validation.constraints.NotNull;

/** Exactly the columns the changed-since query selects. */
@Introspected
public record RequestChangeProjection(
	@NotNull UUID id,
	@Nullable String status,
	@Nullable String errorMessage,
	@NotNull Instant dateUpdated
) {}
