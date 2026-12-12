package org.olf.dcb.core.deletion;

import java.util.UUID;

import org.olf.dcb.storage.DeletionBatchRepository.Keys;

import io.micronaut.core.annotation.Nullable;

/**
 * What one step acts on. Every library step is keyed by the library, its agency id or its agency
 * code, never by a Host LMS code another library may share.
 */
public record DeletionTarget(
	@Nullable UUID libraryId,
	@Nullable UUID agencyId,
	@Nullable String agencyCode,
	@Nullable UUID hostLmsId,
	@Nullable String hostLmsCode,
	@Nullable String label) {

	Keys keys() {
		return new Keys(libraryId, agencyId, agencyCode, hostLmsId, hostLmsCode);
	}
}
