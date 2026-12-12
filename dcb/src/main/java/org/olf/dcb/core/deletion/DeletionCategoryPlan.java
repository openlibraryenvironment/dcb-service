package org.olf.dcb.core.deletion;

import io.micronaut.core.annotation.Nullable;
import io.micronaut.serde.annotation.Serdeable;

/** One category in a plan: whether it is included, whether staff may leave it out, and how many rows it changes. */
@Serdeable
public record DeletionCategoryPlan(DeletionCategory category, boolean included, boolean required,
	@Nullable String requiredBecause, long rows) {
}
