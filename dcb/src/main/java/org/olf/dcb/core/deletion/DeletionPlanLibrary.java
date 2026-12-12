package org.olf.dcb.core.deletion;

import java.util.UUID;

import io.micronaut.core.annotation.Nullable;
import io.micronaut.serde.annotation.Serdeable;

/**
 * A library a Host LMS deletion takes with it, as staff confirm it: deleted, or only unlinked when
 * the Host LMS is its second system or its profile is kept. An agency with no library has no {@code libraryId}.
 */
@Serdeable
public record DeletionPlanLibrary(@Nullable UUID libraryId, @Nullable String agencyCode, String name,
	boolean unlinkedOnly) {

	/** What the plan token binds of it. */
	String canonical() {
		return libraryId + ":" + agencyCode + ":" + unlinkedOnly;
	}
}
