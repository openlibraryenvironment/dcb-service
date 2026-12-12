package org.olf.dcb.core.deletion;

import io.micronaut.serde.annotation.Serdeable;

/** A kind of data a deletion can include; the server decides which depend on which. */
@Serdeable
public enum DeletionCategory {
	LIBRARY_PROFILE,
	STAFF_ACCOUNTS,
	AGENCY_AND_LOCATIONS,
	FINISHED_REQUESTS,
	PATRONS,
	STATISTICS,
	HOST_LMS,
	/** A Host LMS's bibs, source records and raw records, without the Host LMS. */
	CATALOGUE
}
