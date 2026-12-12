package org.olf.dcb.core.deletion;

import io.micronaut.serde.annotation.Serdeable;

/** What staff asked to delete. */
@Serdeable
public enum DeletionScope {
	LIBRARY,
	LIBRARY_AND_HOST_LMS,
	HOST_LMS,
	CUSTOM,
	/**
	 * The Host LMS's catalogue alone, so a library can move to a new library system: its bibs and
	 * the source and raw records ingest made them from. The Host LMS, its agencies, locations,
	 * mappings, patron identities and requests stay.
	 */
	HOST_LMS_CATALOGUE
}
