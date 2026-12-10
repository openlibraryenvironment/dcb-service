package services.k_int.interaction.sierra.bibs;

import io.micronaut.core.annotation.Nullable;
import io.micronaut.serde.annotation.Serdeable;
import lombok.Builder;

/** A bib read with {@code fields=holdCount}: the only fields Sierra returns for it. */
@Builder
@Serdeable
public record BibHoldCount(
	@Nullable String id,
	@Nullable Integer holdCount) {
}
