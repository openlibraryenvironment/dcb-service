package org.olf.dcb.core.deletion;

import org.olf.dcb.storage.DeletionBatchRepository.Batch;

import io.micronaut.core.annotation.Nullable;
import io.micronaut.serde.annotation.Serdeable;

/** What one step of a deletion job does. A step with a {@link Batch} runs as many batches as it needs. */
@Serdeable
public enum DeletionStepKind {
	SWITCH_OFF_AGENCY(null),
	PICKUP_OFF(Batch.PICKUP_OFF),
	SIGN_IN_OFF(Batch.SIGN_IN_OFF),
	/** The second check for unsettled requests, once nothing new can involve the library. */
	RECHECK(null),
	STAFF_ACCOUNTS(Batch.STAFF_ACCOUNTS),
	REQUESTS_ANONYMISED(Batch.REQUESTS_ANONYMISED),
	PATRONS_ANONYMISED(Batch.PATRONS_ANONYMISED),
	STATISTICS(Batch.STATISTICS),
	LOCATION_MAPPINGS(Batch.LOCATION_MAPPINGS),
	AVAILABILITY_COUNTS(Batch.AVAILABILITY_COUNTS),
	SHELVING_LOCATIONS(Batch.SHELVING_LOCATIONS),
	LOCATION_SYMBOLS(Batch.LOCATION_SYMBOLS),
	DELIVERY_EDGES(Batch.DELIVERY_EDGES),
	LOCATIONS(Batch.LOCATIONS),
	AGENCY_GROUP_MEMBERS(Batch.AGENCY_GROUP_MEMBERS),
	LIBRARY_CONTACTS(null),
	LIBRARY_GROUP_MEMBERS(Batch.LIBRARY_GROUP_MEMBERS),
	LIBRARY(null),
	AGENCY(null),
	/** A library kept while its agency is deleted: it loses the agency's id, and the Host LMS if it is its second system. */
	LIBRARY_UNLINK(null),
	/** A library that has the Host LMS as its second system keeps its first. */
	SECOND_HOST_UNLINK(null),
	HOST_INGEST_OFF(null),
	/** Through the bib record service, so each bib leaves its cluster and an emptied cluster is retired. */
	HOST_BIBS(null),
	HOST_RAW_SOURCE(Batch.HOST_RAW_SOURCE),
	HOST_SOURCE_RECORDS(Batch.HOST_SOURCE_RECORDS),
	HOST_PATRON_IDENTITIES(Batch.HOST_PATRON_IDENTITIES),
	HOST_SHELVING_LOCATIONS(Batch.HOST_SHELVING_LOCATIONS),
	HOST_LOCATION_SYMBOLS(Batch.HOST_LOCATION_SYMBOLS),
	HOST_DELIVERY_EDGES(Batch.HOST_DELIVERY_EDGES),
	/** The locations with no agency that availability recorded for the Host LMS. */
	HOST_LOCATIONS(Batch.HOST_LOCATIONS),
	HOST_MAPPINGS(Batch.HOST_MAPPINGS),
	HOST_RANGE_MAPPINGS(Batch.HOST_RANGE_MAPPINGS),
	HOST_PROCESS_STATE(Batch.HOST_PROCESS_STATE),
	HOST_ALARMS(Batch.HOST_ALARMS),
	/** The source record import's checkpoint, so a Host LMS made again with the same name harvests from the start. */
	HOST_IMPORT_CHECKPOINT(null),
	HOST_PROFILE_MEMBERSHIP(null),
	HOST_LMS(null);

	private final Batch batch;

	DeletionStepKind(@Nullable Batch batch) {
		this.batch = batch;
	}

	@Nullable
	Batch batch() {
		return batch;
	}
}
