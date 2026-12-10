package org.olf.dcb.core.api.serde;

import java.time.Instant;
import java.util.UUID;

import io.micronaut.core.annotation.Introspected;
import io.micronaut.core.annotation.Nullable;
import io.micronaut.serde.annotation.Serdeable;
import jakarta.validation.constraints.NotNull;

/** A copy out on loan through DCB while its lending library has holds waiting for it, as DCB last read. */
@Serdeable
@Introspected
public record LentWithHoldsRow(
	@NotNull UUID id,
	@Nullable String title,
	@Nullable String lenderAgency,
	@Nullable String borrowerSystem,
	@Nullable Integer holdCount,
	@Nullable String renewalStatus,
	@Nullable Instant holdCountReadAt
) {}
