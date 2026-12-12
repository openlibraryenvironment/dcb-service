package org.olf.dcb.core.deletion;

import static java.util.UUID.randomUUID;

import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.olf.dcb.core.model.DataAgency;
import org.olf.dcb.core.model.DataHostLms;
import org.olf.dcb.core.model.Library;
import org.olf.dcb.core.model.Location;
import org.olf.dcb.core.model.Patron;
import org.olf.dcb.core.model.PatronIdentity;
import org.olf.dcb.test.AgencyFixture;
import org.olf.dcb.test.BibRecordFixture;
import org.olf.dcb.test.ClusterRecordFixture;
import org.olf.dcb.test.HostLmsFixture;
import org.olf.dcb.test.LibraryFixture;
import org.olf.dcb.test.LocationFixture;
import org.olf.dcb.test.PatronFixture;
import org.olf.dcb.test.PatronRequestsFixture;
import org.olf.dcb.test.ReferenceValueMappingFixture;
import org.olf.dcb.test.TransactionSql;

import jakarta.inject.Singleton;

/**
 * Two fictional libraries on one shared Host LMS, Westbrook and its neighbour Northfield, each
 * linked to its agency by code only, with what a library owns. Everything Westbrook owns is
 * what a library deletion must remove; everything Northfield owns it must leave alone.
 */
@Singleton
class DeletionScenario {
	static final String HOST_LMS = "SHARED_LMS";
	static final String WESTBROOK = "WESTBROOK";
	static final String NORTHFIELD = "NORTHFIELD";
	static final String NOTE = "Please hold at the front desk";
	static final String NAMES = "Example, Pat";

	private final HostLmsFixture hostLmsFixture;
	private final AgencyFixture agencyFixture;
	private final LibraryFixture libraryFixture;
	private final LocationFixture locationFixture;
	private final PatronFixture patronFixture;
	private final PatronRequestsFixture patronRequestsFixture;
	private final ReferenceValueMappingFixture mappingFixture;
	private final TransactionSql sql;
	private final BibRecordFixture bibRecordFixture;
	private final ClusterRecordFixture clusterRecordFixture;

	DeletionScenario(HostLmsFixture hostLmsFixture, AgencyFixture agencyFixture, LibraryFixture libraryFixture,
		LocationFixture locationFixture, PatronFixture patronFixture, PatronRequestsFixture patronRequestsFixture,
		ReferenceValueMappingFixture mappingFixture, TransactionSql sql, BibRecordFixture bibRecordFixture,
		ClusterRecordFixture clusterRecordFixture) {

		this.bibRecordFixture = bibRecordFixture;
		this.clusterRecordFixture = clusterRecordFixture;

		this.hostLmsFixture = hostLmsFixture;
		this.agencyFixture = agencyFixture;
		this.libraryFixture = libraryFixture;
		this.locationFixture = locationFixture;
		this.patronFixture = patronFixture;
		this.patronRequestsFixture = patronRequestsFixture;
		this.mappingFixture = mappingFixture;
		this.sql = sql;
	}

	record Member(Library library, DataAgency agency, List<Location> locations, PatronIdentity identity) {
	}

	DataHostLms hostLms;

	void reset() {
		clear();
		hostLms = hostLmsFixture.createDummyHostLms(HOST_LMS);
	}

	/** Removes what the scenario made, which the other classes' fixtures cannot: they know nothing of contacts or shelving locations. */
	void clear() {
		sql.run(Map.of(),
			"delete from job_checkpoint where value->>'kind' = 'deletion'",
			"delete from library_user_account",
			"delete from library_contact",
			"delete from library_group_member",
			"delete from library_group where code like 'TEST_%'",
			"delete from agency_group_member",
			"delete from agency_group where code like 'TEST_%'",
			"delete from library_weekly_measure",
			"delete from shelving_location",
			"delete from location_symbol",
			"delete from bib_availability_count where internal_location_code like '%-0'",
			"delete from person where email like '%.example'",
			"delete from dcb_profile_membership",
			"delete from process_state where process_name = 'deletion test'",
			"delete from numeric_range_mapping where domain = 'deletion test'");
		clusterRecordFixture.deleteAll();
		patronRequestsFixture.deleteAll();
		patronFixture.deleteAllPatrons();
		locationFixture.deleteAll();
		mappingFixture.deleteAll();
		sql.run(Map.of(), "update library set agency_id = null");
		libraryFixture.deleteAll();
		hostLmsFixture.deleteAll();
	}

	/** A library with its agency, locations, a patron, staff, contacts, groups, mappings and statistics. */
	Member member(String code, int locations) {
		final var agency = agencyFixture.defineAgency(code, code + " Library", hostLms);
		final var library = libraryFixture.saveLibrary(Library.builder()
			.id(randomUUID())
			.agencyCode(code)
			.fullName(code + " Library")
			.shortName(code)
			.abbreviatedName(code.substring(0, 3))
			.build());

		final var places = java.util.stream.IntStream.range(0, locations)
			.mapToObj(index -> locationFixture.createPickupLocation(randomUUID(), code + " branch " + index,
				code + "-" + index, agency))
			.toList();

		final Patron patron = patronFixture.savePatron(code);
		final var identity = patronFixture.saveIdentityAndReturn(patron, hostLms, code + "-patron", true, "-", code, agency);

		final var person = randomUUID();
		final var group = randomUUID();
		final var agencyGroup = randomUUID();
		sql.run(Map.of(),
			"update patron_identity set local_names = '%s' where id = '%s'".formatted(NAMES, identity.getId()),
			"""
				insert into library_user_account (id, identity_provider, identity_provider_user_id, library_id, agency_code,
					email, role, status) values ('%s', 'keycloak', '%s', '%s', '%s', 'staff@%s.example', 'LIBRARY_ADMIN', 'ACTIVE')"""
				.formatted(randomUUID(), randomUUID(), library.getId(), code, code.toLowerCase()),
			"""
				insert into person (id, first_name, last_name, email, is_primary_contact)
				values ('%s', 'Sam', 'Contact', 'sam@%s.example', true)""".formatted(person, code.toLowerCase()),
			"insert into library_contact (library_id, person_id) values ('%s', '%s')".formatted(library.getId(), person),
			"insert into library_group (id, code, name, type) values ('%s', 'TEST_%s', 'Group', 'CONSORTIUM')"
				.formatted(group, code),
			"insert into library_group_member (id, library_id, library_group_id) values ('%s', '%s', '%s')"
				.formatted(randomUUID(), library.getId(), group),
			"insert into agency_group (id, code, name) values ('%s', 'TEST_%s', 'Group')".formatted(agencyGroup, code),
			"insert into agency_group_member (id, agency_id, group_id) values ('%s', '%s', '%s')"
				.formatted(randomUUID(), agency.getId(), agencyGroup),
			"""
				insert into library_weekly_measure (agency_code, measure, week_start, value, samples, recorded_at)
				values ('%s', 'AWAITING_PICKUP', date '2026-11-30', 3, 3, now())""".formatted(code),
			"""
				insert into shelving_location (id, code, name, agency_id, location_id)
				values ('%s', '%s-SHELF', 'Shelf', '%s', '%s')""".formatted(randomUUID(), code, agency.getId(),
				places.isEmpty() ? null : places.get(0).getId()),
			"""
				insert into bib_availability_count (id, bib_id, host_lms, internal_location_code, count, status, last_updated)
				values ('%s', '%s', '%s', '%s', 1, 'AVAILABLE', now())""".formatted(randomUUID(), randomUUID(),
				hostLms.getId(), code + "-0"));

		mappingFixture.defineLocationToAgencyMapping(hostLms.getCode(), code + "-0", code);

		return new Member(library, agency, places, identity);
	}

	/** Requests the member's patron borrowed, each with a free-text note. */
	void requests(Member member, int count, String status) {
		sql.run(Map.of(), """
			insert into patron_request (id, patron_id, requesting_identity_id, status_code, requester_note, date_created, date_updated)
			select gen_random_uuid(), '%s', '%s', '%s', '%s', now(), now() from generate_series(1, %d)"""
			.formatted(member.identity().getPatron().getId(), member.identity().getId(), status, NOTE, count));
	}

	/** One request the member supplied to the other library's patron. */
	UUID suppliedTo(Member supplier, Member borrower, String status) {
		final var id = randomUUID();
		sql.run(Map.of(), """
			insert into patron_request (id, patron_id, requesting_identity_id, status_code, local_item_agency_code,
				date_created, date_updated)
			values ('%s', '%s', '%s', '%s', '%s', now() - interval '120 days', now() - interval '120 days')"""
			.formatted(id, borrower.identity().getPatron().getId(), borrower.identity().getId(), status,
				supplier.agency().getCode()));
		return id;
	}

	/** One request the other library's patron borrowed, to be picked up at the member's first location. */
	UUID pickupAt(Member pickup, Member borrower, String status) {
		final var id = randomUUID();
		sql.run(Map.of(), """
			insert into patron_request (id, patron_id, requesting_identity_id, status_code, pickup_location_code,
				date_created, date_updated)
			values ('%s', '%s', '%s', '%s', '%s', now(), now())"""
			.formatted(id, borrower.identity().getPatron().getId(), borrower.identity().getId(), status,
				pickup.locations().get(0).getId()));
		return id;
	}

	/** What a Host LMS holds beyond its libraries, and a bib on another system sharing a cluster with one of its own. */
	record Catalogue(UUID sharedCluster, UUID ownCluster, UUID otherBib, String sourceTable) {
	}

	Catalogue catalogue(DataHostLms host, DataHostLms other, int sourceRecords) {
		final var sharedCluster = randomUUID();
		final var ownCluster = randomUUID();
		final var hostBib = randomUUID();
		final var otherBib = randomUUID();
		final var ownBib = randomUUID();

		final var shared = clusterRecordFixture.createClusterRecord(sharedCluster, hostBib);
		final var own = clusterRecordFixture.createClusterRecord(ownCluster, ownBib);
		bibRecordFixture.createBibRecord(hostBib, host.getId(), "host-1", shared);
		bibRecordFixture.createBibRecord(otherBib, other.getId(), "other-1", shared);
		bibRecordFixture.createBibRecord(ownBib, host.getId(), "host-2", own);
		sql.run(Map.of(),
			"update bib_record set metadata_score = 10 where id = '%s'".formatted(hostBib),
			"update bib_record set metadata_score = 5 where id = '%s'".formatted(otherBib),
			"update cluster_record set date_updated = now() - interval '1 day', last_indexed = now() - interval '1 hour'"
				+ " where id in ('%s', '%s')".formatted(sharedCluster, ownCluster),
			"""
				insert into source_record (id, host_lms_id, remote_id, last_fetched)
				select gen_random_uuid(), '%s', 'deletion-test-' || gen_random_uuid(), now() from generate_series(1, %d)"""
				.formatted(host.getId(), sourceRecords),
			"""
				insert into raw_source (id, host_lms_id, remote_id, json)
				values (gen_random_uuid(), '%s', 'deletion-test-raw', '{}'::jsonb)""".formatted(host.getId()),
			"""
				insert into bib_availability_count (id, bib_id, host_lms, internal_location_code, count, status, last_updated)
				values ('%s', '%s', '%s', 'ELSEWHERE', 1, 'AVAILABLE', now())""".formatted(randomUUID(), hostBib, host.getId()),
			"""
				insert into reference_value_mapping (id, from_context, from_category, from_value, to_context, to_category, to_value, deleted)
				values ('%s', '%s', 'ItemType', 'BK', 'DCB', 'ItemType', 'BOOK', false)""".formatted(randomUUID(), host.getCode()),
			"""
				insert into numeric_range_mapping (id, context, domain, lower_bound, upper_bound, target_context, mapped_value)
				values ('%s', '%s', 'deletion test', 1, 10, 'DCB', 'ADULT')""".formatted(randomUUID(), host.getCode()),
			"""
				insert into shelving_location (id, code, name, host_system_id)
				values ('%s', 'STACKS', 'Stacks', '%s')""".formatted(randomUUID(), host.getId()),
			"""
				insert into process_state (id, context, process_name, process_state)
				values ('%s', '%s', 'deletion test', '{}'::jsonb)""".formatted(randomUUID(), host.getId()),
			"""
				insert into dcb_profile_membership (id, profile_id, profile_version, state, token_hash, expires_at, policy,
					host_lms_id, issued_at)
				values ('%s', 'test-profile', 1, 'ACTIVE', '%s', now() + interval '1 day', '{}'::jsonb, '%s', now())"""
				.formatted(randomUUID(), randomUUID(), host.getId()));

		final var table = column("""
			select c.relname::text from pg_inherits i join pg_class c on c.oid = i.inhrelid
			where i.inhparent = 'source_record'::regclass and c.relname like $1""", String.class,
			"%" + host.getId().toString().replace('-', '_')).get(0);

		return new Catalogue(sharedCluster, ownCluster, otherBib, table);
	}

	/** {@code count} bibs on the Host LMS, each the only bib of its own cluster. */
	void bibs(DataHostLms host, int count) {
		sql.run(Map.of(), """
			with clusters as (
				insert into cluster_record (id, title, date_created, date_updated)
				select gen_random_uuid(), 'Bulk', now(), now() from generate_series(1, %d) returning id)
			insert into bib_record (id, source_system_id, source_record_id, title, contributes_to, date_created, date_updated)
			select gen_random_uuid(), '%s', 'bulk-' || gen_random_uuid(), 'Bulk', id, now(), now() from clusters"""
			.formatted(count, host.getId()));
	}

	DataHostLms otherHostLms(String code) {
		return hostLmsFixture.createDummyHostLms(code);
	}

	void settle(UUID request) {
		sql.run(Map.of(), "update patron_request set status_code = 'FINALISED' where id = '%s'".formatted(request));
	}

	long count(String sqlText, Object... binds) {
		return sql.column(sqlText, Long.class, binds).get(0);
	}

	<T> List<T> column(String sqlText, Class<T> type, Object... binds) {
		return sql.column(sqlText, type, binds);
	}

	void run(String... statements) {
		sql.run(Map.of(), statements);
	}
}
