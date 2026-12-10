package org.olf.dcb.core.api.serde;

import java.util.UUID;

import io.micronaut.core.annotation.Introspected;
import io.micronaut.core.annotation.Nullable;
import jakarta.validation.constraints.NotNull;

/** Exactly the columns the failed-requests query selects. */
@Introspected
public record FailedRequestRow(
	@NotNull UUID id,
	@Nullable String errorMessage,
	@Nullable String borrowerSystem,
	@Nullable String lenderSystem
) {}
