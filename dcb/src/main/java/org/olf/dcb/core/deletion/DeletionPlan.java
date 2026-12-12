package org.olf.dcb.core.deletion;

import java.util.List;

import io.micronaut.serde.annotation.Serdeable;

/**
 * What a deletion would do, what stops it, and the token a start must present to run exactly this.
 * {@code libraries} lists what a Host LMS deletion takes with it; a library deletion lists none.
 */
@Serdeable
public record DeletionPlan(DeletionScope scope, String targetName, List<DeletionCategoryPlan> categories,
	List<DeletionPlanLibrary> libraries, List<DeletionBlocker> blockers, boolean canStart, String planToken) {

	public DeletionPlan {
		categories = List.copyOf(categories);
		libraries = List.copyOf(libraries);
		blockers = List.copyOf(blockers);
	}
}
