package org.olf.dcb.storage;

import java.util.List;
import java.util.UUID;

import io.micronaut.core.annotation.Nullable;
import io.r2dbc.spi.Connection;
import reactor.core.publisher.Mono;

/**
 * What a deletion job reads, and what it writes to the tables no service owns: patron identity,
 * shelving location, location symbol, delivery network edge, agency and library group members, raw
 * source, bib availability count, numeric range mapping, library contacts and their people, library
 * weekly measures, and library. A batch whose table has an owning service is counted and walked
 * here and changed through that service. All of it runs one bounded batch at a time, in the
 * transaction the batch commits in. Every library batch is keyed by the library, its agency id or
 * its agency code, never by a Host LMS code another library may share.
 */
public interface DeletionBatchRepository {
	/** What a deletion batch is keyed by. */
	record Keys(@Nullable UUID libraryId, @Nullable UUID agencyId, @Nullable String agencyCode,
		@Nullable UUID hostLmsId, @Nullable String hostLmsCode) {
	}

	/**
	 * A column an anonymising batch sets to null: on every row it changes, or on a patron's home
	 * identity only, because a virtual identity's local id is the one key to the patron record DCB
	 * made at the supplying library.
	 */
	record Cleared(String column, boolean homeIdentityOnly) {
		static Cleared always(String column) {
			return new Cleared(column, false);
		}

		static Cleared onHomeIdentity(String column) {
			return new Cleared(column, true);
		}
	}

	/**
	 * A batched step. A {@code KEYSET} batch reads the next ids after a cursor, in id order, and
	 * then changes exactly those. A {@code DRAIN} batch changes up to a limit of whatever still
	 * matches, so it needs no cursor. {@code PostgresDeletionBatchRepository} names the index each reads by.
	 */
	enum Batch {
		PICKUP_OFF(true),
		SIGN_IN_OFF(true),
		STAFF_ACCOUNTS(false),
		REQUESTS_ANONYMISED(true, Cleared.always("requester_note")),
		PATRONS_ANONYMISED(true, Cleared.always("local_barcode"), Cleared.always("local_names"),
			Cleared.onHomeIdentity("local_id")),
		STATISTICS(false),
		LOCATION_MAPPINGS(true),
		AVAILABILITY_COUNTS(false),
		SHELVING_LOCATIONS(false),
		LOCATION_SYMBOLS(false),
		DELIVERY_EDGES(false),
		LOCATIONS(true),
		AGENCY_GROUP_MEMBERS(false),
		LIBRARY_GROUP_MEMBERS(false),
		HOST_RAW_SOURCE(false),
		HOST_SOURCE_RECORDS(false),
		HOST_PATRON_IDENTITIES(true),
		HOST_SHELVING_LOCATIONS(false),
		HOST_LOCATION_SYMBOLS(false),
		HOST_DELIVERY_EDGES(false),
		HOST_LOCATIONS(true),
		HOST_MAPPINGS(true),
		HOST_RANGE_MAPPINGS(false),
		HOST_PROCESS_STATE(false),
		HOST_ALARMS(false);

		private final boolean keyset;
		private final List<Cleared> cleared;

		Batch(boolean keyset, Cleared... cleared) {
			this.keyset = keyset;
			this.cleared = List.of(cleared);
		}

		public boolean keyset() {
			return keyset;
		}

		/** Everything an anonymising batch clears, and the one list of it; empty for every other batch. */
		public List<Cleared> cleared() {
			return cleared;
		}

		/** The names of the columns {@link #cleared()} lists, as the data change log records them. */
		public List<String> fieldsCleared() {
			return cleared.stream().map(Cleared::column).toList();
		}
	}

	/** Every row the batch would change, for progress. */
	Mono<Long> count(Connection connection, Batch batch, Keys keys);

	/** A keyset batch's next ids after {@code after}, in id order. */
	Mono<List<UUID>> nextIds(Connection connection, Batch batch, Keys keys, UUID after, int limit);

	/** How many rows a drain batch would change now, at most {@code limit}. */
	Mono<Long> remaining(Connection connection, Batch batch, Keys keys, int limit);

	/** Changes the batch: the given ids for a keyset batch, up to {@code limit} rows for a drain batch. */
	Mono<Long> apply(Connection connection, Batch batch, Keys keys, List<UUID> ids, int limit);

	/** The availability counts of these bibs, which the bib batch has just deleted. */
	Mono<Long> deleteAvailabilityCounts(Connection connection, List<UUID> bibIds);

	/** The library's contacts, by library_contact's primary key. */
	Mono<Long> countContacts(Connection connection, UUID libraryId);

	/** The library's contacts, then each of their people that no other library or consortium names. */
	Mono<Long> deleteLibraryContacts(Connection connection, UUID libraryId);

	Mono<Long> deleteLibrary(Connection connection, UUID libraryId);

	/** Clears the library's agency id, keeping its agency code, and its second Host LMS if it is this one. */
	Mono<Long> unlinkAgency(Connection connection, UUID libraryId, @Nullable UUID hostLmsId);

	/** Clears the library's second Host LMS. */
	Mono<Long> unlinkSecondHostLms(Connection connection, UUID libraryId);

}
