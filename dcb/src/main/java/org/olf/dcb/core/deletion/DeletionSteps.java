package org.olf.dcb.core.deletion;

import static org.olf.dcb.core.deletion.DeletionCategory.AGENCY_AND_LOCATIONS;
import static org.olf.dcb.core.deletion.DeletionCategory.FINISHED_REQUESTS;
import static org.olf.dcb.core.deletion.DeletionCategory.LIBRARY_PROFILE;
import static org.olf.dcb.core.deletion.DeletionCategory.PATRONS;
import static org.olf.dcb.core.deletion.DeletionCategory.STATISTICS;
import static org.olf.dcb.core.deletion.DeletionStepKind.AGENCY;
import static org.olf.dcb.core.deletion.DeletionStepKind.AGENCY_GROUP_MEMBERS;
import static org.olf.dcb.core.deletion.DeletionStepKind.AVAILABILITY_COUNTS;
import static org.olf.dcb.core.deletion.DeletionStepKind.DELIVERY_EDGES;
import static org.olf.dcb.core.deletion.DeletionStepKind.HOST_BIBS;
import static org.olf.dcb.core.deletion.DeletionStepKind.HOST_INGEST_OFF;
import static org.olf.dcb.core.deletion.DeletionStepKind.HOST_LMS;
import static org.olf.dcb.core.deletion.DeletionStepKind.HOST_MAPPINGS;
import static org.olf.dcb.core.deletion.DeletionStepKind.HOST_PATRON_IDENTITIES;
import static org.olf.dcb.core.deletion.DeletionStepKind.HOST_PROCESS_STATE;
import static org.olf.dcb.core.deletion.DeletionStepKind.HOST_IMPORT_CHECKPOINT;
import static org.olf.dcb.core.deletion.DeletionStepKind.HOST_ALARMS;
import static org.olf.dcb.core.deletion.DeletionStepKind.HOST_LOCATIONS;
import static org.olf.dcb.core.deletion.DeletionStepKind.HOST_DELIVERY_EDGES;
import static org.olf.dcb.core.deletion.DeletionStepKind.HOST_LOCATION_SYMBOLS;
import static org.olf.dcb.core.deletion.DeletionStepKind.HOST_PROFILE_MEMBERSHIP;
import static org.olf.dcb.core.deletion.DeletionStepKind.HOST_RANGE_MAPPINGS;
import static org.olf.dcb.core.deletion.DeletionStepKind.HOST_RAW_SOURCE;
import static org.olf.dcb.core.deletion.DeletionStepKind.HOST_SHELVING_LOCATIONS;
import static org.olf.dcb.core.deletion.DeletionStepKind.HOST_SOURCE_RECORDS;
import static org.olf.dcb.core.deletion.DeletionStepKind.LIBRARY;
import static org.olf.dcb.core.deletion.DeletionStepKind.LIBRARY_CONTACTS;
import static org.olf.dcb.core.deletion.DeletionStepKind.LIBRARY_GROUP_MEMBERS;
import static org.olf.dcb.core.deletion.DeletionStepKind.LIBRARY_UNLINK;
import static org.olf.dcb.core.deletion.DeletionStepKind.LOCATIONS;
import static org.olf.dcb.core.deletion.DeletionStepKind.LOCATION_MAPPINGS;
import static org.olf.dcb.core.deletion.DeletionStepKind.LOCATION_SYMBOLS;
import static org.olf.dcb.core.deletion.DeletionStepKind.PATRONS_ANONYMISED;
import static org.olf.dcb.core.deletion.DeletionStepKind.PICKUP_OFF;
import static org.olf.dcb.core.deletion.DeletionStepKind.RECHECK;
import static org.olf.dcb.core.deletion.DeletionStepKind.REQUESTS_ANONYMISED;
import static org.olf.dcb.core.deletion.DeletionStepKind.SECOND_HOST_UNLINK;
import static org.olf.dcb.core.deletion.DeletionStepKind.SHELVING_LOCATIONS;
import static org.olf.dcb.core.deletion.DeletionStepKind.SIGN_IN_OFF;
import static org.olf.dcb.core.deletion.DeletionStepKind.STAFF_ACCOUNTS;
import static org.olf.dcb.core.deletion.DeletionStepKind.SWITCH_OFF_AGENCY;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;

/** The steps of a deletion, in the order its foreign keys and the settled-request rule need. */
final class DeletionSteps {
	private DeletionSteps() {
	}

	/**
	 * Switch the library off, check again that every request involving it is settled, then remove
	 * what the categories include. A library with no agency has nothing to switch off; an agency
	 * with no library has no library steps. A library whose profile is kept loses only its link to
	 * the agency, keeping the agency code that links it to an agency made again with that code.
	 */
	static List<DeletionStep> forLibrary(DeletionTarget target, Set<DeletionCategory> categories,
		FinishedRequestHandling finishedRequests) {

		final var hasAgency = target.agencyId() != null;
		final var hasLibrary = target.libraryId() != null;
		final var libraryGoes = hasLibrary && categories.contains(LIBRARY_PROFILE);
		final var kinds = new ArrayList<DeletionStepKind>();

		if (hasAgency) {
			kinds.add(SWITCH_OFF_AGENCY);
			kinds.add(PICKUP_OFF);
		}
		if (libraryGoes) {
			kinds.add(SIGN_IN_OFF);
		}
		if (hasAgency) {
			kinds.add(RECHECK);
		}
		if (libraryGoes) {
			kinds.add(STAFF_ACCOUNTS);
		}
		if (hasAgency && categories.contains(FINISHED_REQUESTS) && finishedRequests == FinishedRequestHandling.ANONYMISE) {
			kinds.add(REQUESTS_ANONYMISED);
		}
		if (hasAgency && categories.contains(PATRONS)) {
			kinds.add(PATRONS_ANONYMISED);
		}
		if (target.agencyCode() != null && categories.contains(STATISTICS)) {
			kinds.add(DeletionStepKind.STATISTICS);
		}
		final var agencyGoes = hasAgency && categories.contains(AGENCY_AND_LOCATIONS);
		if (agencyGoes) {
			kinds.add(LOCATION_MAPPINGS);
			if (target.hostLmsId() != null) {
				kinds.add(AVAILABILITY_COUNTS);
			}
			kinds.add(SHELVING_LOCATIONS);
			kinds.add(LOCATION_SYMBOLS);
			kinds.add(DELIVERY_EDGES);
			kinds.add(LOCATIONS);
			kinds.add(AGENCY_GROUP_MEMBERS);
		}
		if (libraryGoes) {
			kinds.add(LIBRARY_CONTACTS);
			kinds.add(LIBRARY_GROUP_MEMBERS);
			kinds.add(LIBRARY);
		}
		else if (hasLibrary && agencyGoes) {
			kinds.add(LIBRARY_UNLINK);
		}
		if (agencyGoes) {
			kinds.add(AGENCY);
		}

		return of(kinds, target);
	}

	/** A library that keeps its first system and loses this one as its second. */
	static List<DeletionStep> unlinkSecondHostLms(DeletionTarget library) {
		return of(List.of(SECOND_HOST_UNLINK), library);
	}

	/**
	 * Stop ingest; remove the raw and source records, leaving the Host LMS's empty child table, so
	 * ingest has nothing left to make bibs from; then the catalogue, each bib leaving its cluster;
	 * then the patron identities, mappings and the rest that name it; then the Host LMS.
	 */
	static List<DeletionStep> forHostLms(DeletionTarget host) {
		return of(List.of(HOST_INGEST_OFF, HOST_RAW_SOURCE, HOST_SOURCE_RECORDS, HOST_BIBS, HOST_PATRON_IDENTITIES,
			HOST_SHELVING_LOCATIONS, HOST_LOCATION_SYMBOLS, HOST_DELIVERY_EDGES, HOST_LOCATIONS, HOST_MAPPINGS,
			HOST_RANGE_MAPPINGS, HOST_PROCESS_STATE, HOST_ALARMS, HOST_IMPORT_CHECKPOINT, HOST_PROFILE_MEMBERSHIP, HOST_LMS),
			host);
	}

	/** The first four steps of {@link #forHostLms}: the catalogue goes, and the Host LMS stays with ingest off. */
	static List<DeletionStep> forHostLmsCatalogue(DeletionTarget host) {
		return of(List.of(HOST_INGEST_OFF, HOST_RAW_SOURCE, HOST_SOURCE_RECORDS, HOST_BIBS), host);
	}

	private static List<DeletionStep> of(List<DeletionStepKind> kinds, DeletionTarget target) {
		return kinds.stream().map(kind -> DeletionStep.of(kind, target)).toList();
	}
}
