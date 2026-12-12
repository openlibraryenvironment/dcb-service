package org.olf.dcb.storage.postgres;

import static org.olf.dcb.storage.DeletionBatchRepository.Batch.AGENCY_GROUP_MEMBERS;
import static org.olf.dcb.storage.DeletionBatchRepository.Batch.AVAILABILITY_COUNTS;
import static org.olf.dcb.storage.DeletionBatchRepository.Batch.DELIVERY_EDGES;
import static org.olf.dcb.storage.DeletionBatchRepository.Batch.LIBRARY_GROUP_MEMBERS;
import static org.olf.dcb.storage.DeletionBatchRepository.Batch.HOST_PROCESS_STATE;
import static org.olf.dcb.storage.DeletionBatchRepository.Batch.HOST_ALARMS;
import static org.olf.dcb.storage.DeletionBatchRepository.Batch.HOST_LOCATIONS;
import static org.olf.dcb.storage.DeletionBatchRepository.Batch.HOST_DELIVERY_EDGES;
import static org.olf.dcb.storage.DeletionBatchRepository.Batch.HOST_LOCATION_SYMBOLS;
import static org.olf.dcb.storage.DeletionBatchRepository.Batch.HOST_RANGE_MAPPINGS;
import static org.olf.dcb.storage.DeletionBatchRepository.Batch.HOST_MAPPINGS;
import static org.olf.dcb.storage.DeletionBatchRepository.Batch.HOST_SHELVING_LOCATIONS;
import static org.olf.dcb.storage.DeletionBatchRepository.Batch.HOST_PATRON_IDENTITIES;
import static org.olf.dcb.storage.DeletionBatchRepository.Batch.HOST_SOURCE_RECORDS;
import static org.olf.dcb.storage.DeletionBatchRepository.Batch.HOST_RAW_SOURCE;
import static org.olf.dcb.storage.DeletionBatchRepository.Batch.LOCATIONS;
import static org.olf.dcb.storage.DeletionBatchRepository.Batch.LOCATION_MAPPINGS;
import static org.olf.dcb.storage.DeletionBatchRepository.Batch.LOCATION_SYMBOLS;
import static org.olf.dcb.storage.DeletionBatchRepository.Batch.PATRONS_ANONYMISED;
import static org.olf.dcb.storage.DeletionBatchRepository.Batch.PICKUP_OFF;
import static org.olf.dcb.storage.DeletionBatchRepository.Batch.REQUESTS_ANONYMISED;
import static org.olf.dcb.storage.DeletionBatchRepository.Batch.SHELVING_LOCATIONS;
import static org.olf.dcb.storage.DeletionBatchRepository.Batch.SIGN_IN_OFF;
import static org.olf.dcb.storage.DeletionBatchRepository.Batch.STAFF_ACCOUNTS;
import static org.olf.dcb.storage.DeletionBatchRepository.Batch.STATISTICS;

import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Function;

import org.olf.dcb.storage.DeletionBatchRepository;

import io.micronaut.core.annotation.Nullable;
import io.r2dbc.spi.Connection;
import io.r2dbc.spi.Statement;
import jakarta.inject.Singleton;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

/**
 * The deletion job's SQL. Each batch names the index it reads by. Where a column has no index, a
 * keyset batch walks the primary key from a cursor, so a job reads the table once in all; a drain
 * batch reads it once a batch, and is used only where the table holds tens of rows per library or
 * Host LMS.
 */
@Singleton
public class PostgresDeletionBatchRepository implements DeletionBatchRepository {
	/**
	 * One batched step: the rows it acts on ({@code from} aliased {@code t}, filtered by
	 * {@code where}), the keys bound as $1 (and $2), and the statement that changes them.
	 */
	private record Definition(String from, String where, Function<Keys, List<Object>> keys, String change,
		List<String> before) {

		Definition(String from, String where, Function<Keys, List<Object>> keys, String change) {
			this(from, where, keys, change, List.of());
		}
	}

	private static final Map<Batch, Definition> BATCHES = new EnumMap<>(Batch.class);

	private static final String HOST_ONLY_LOCATIONS = "select l.id from location l where l.host_system_id = $1 and l.agency_fk is null";

	static {
		// location_pkey from the cursor; location.agency_fk has no index
		BATCHES.put(PICKUP_OFF, new Definition("location t", "t.agency_fk = $1 and t.is_pickup is true",
			keys -> List.of(keys.agencyId()), null));
		// idx_library_user_account_library
		BATCHES.put(SIGN_IN_OFF, new Definition("library_user_account t", "t.library_id = $1 and t.status <> 'DISABLED'",
			keys -> List.of(keys.libraryId()), null));
		BATCHES.put(STAFF_ACCOUNTS, new Definition("library_user_account t", "t.library_id = $1",
			keys -> List.of(keys.libraryId()), null));
		// patron_request_pkey from the cursor, joined on patron_identity_pkey
		BATCHES.put(REQUESTS_ANONYMISED, new Definition(
			"patron_request t join patron_identity pi on pi.id = t.requesting_identity_id",
			"pi.resolved_agency_id = $1 and (" + stillSet(REQUESTS_ANONYMISED) + ")",
			keys -> List.of(keys.agencyId()), null));
		// patron_identity_pkey from the cursor; resolved_agency_id has no index
		BATCHES.put(PATRONS_ANONYMISED, new Definition("patron_identity t",
			"(t.resolved_agency_id = $1 or t.patron_id in (select h.patron_id from patron_identity h"
				+ " where h.resolved_agency_id = $1 and h.home_identity is true))"
				+ " and (" + stillSet(PATRONS_ANONYMISED) + ")",
			keys -> List.of(keys.agencyId()),
			"update patron_identity set " + nulls(PATRONS_ANONYMISED) + " where id = any($1)"));
		// library_weekly_measure_pkey, whose first column is agency_code
		BATCHES.put(STATISTICS, new Definition("library_weekly_measure t", "t.agency_code = $1",
			keys -> List.of(keys.agencyCode()),
			"delete from library_weekly_measure where ctid in (select t.ctid from library_weekly_measure t where t.agency_code = $1 limit $2)"));
		// reference_value_mapping_pkey from the cursor; idx_rvm_mapping does not lead with to_value
		BATCHES.put(LOCATION_MAPPINGS, new Definition("reference_value_mapping t",
			"t.from_category = 'Location' and t.to_category = 'AGENCY' and t.to_value = $1",
			keys -> List.of(keys.agencyCode()), null));
		// bib_availability_count_internal_location_code_idx
		BATCHES.put(AVAILABILITY_COUNTS, new Definition("bib_availability_count t",
			"t.host_lms = $2 and t.internal_location_code in (select l.code from location l where l.agency_fk = $1)",
			keys -> List.of(keys.agencyId(), keys.hostLmsId()),
			"delete from bib_availability_count where (id, bib_id) in (select t.id, t.bib_id from bib_availability_count t"
				+ " where t.host_lms = $2 and t.internal_location_code in (select l.code from location l where l.agency_fk = $1) limit $3)"));
		// idx_sl_agency serves the first arm only; shelving_location has no index on location_id, so each
		// batch reads the table, which holds tens of rows per library
		BATCHES.put(SHELVING_LOCATIONS, new Definition("shelving_location t",
			"t.agency_id = $1 or t.location_id in (select l.id from location l where l.agency_fk = $1)",
			keys -> List.of(keys.agencyId()),
			"delete from shelving_location where id in (select t.id from shelving_location t"
				+ " where t.agency_id = $1 or t.location_id in (select l.id from location l where l.agency_fk = $1) limit $2)"));
		// location_symbol has no index on owning_location_fk; a library has tens of symbols
		BATCHES.put(LOCATION_SYMBOLS, new Definition("location_symbol t",
			"t.owning_location_fk in (select l.id from location l where l.agency_fk = $1)",
			keys -> List.of(keys.agencyId()),
			"delete from location_symbol where id in (select t.id from location_symbol t"
				+ " where t.owning_location_fk in (select l.id from location l where l.agency_fk = $1) limit $2)"));
		// delivery_network_edge has no index on either end; no code writes the table today
		BATCHES.put(DELIVERY_EDGES, new Definition("delivery_network_edge t",
			"t.from_location_fk in (select l.id from location l where l.agency_fk = $1)"
				+ " or t.to_location_fk in (select l.id from location l where l.agency_fk = $1)",
			keys -> List.of(keys.agencyId()),
			"delete from delivery_network_edge where id in (select t.id from delivery_network_edge t"
				+ " where t.from_location_fk in (select l.id from location l where l.agency_fk = $1)"
				+ " or t.to_location_fk in (select l.id from location l where l.agency_fk = $1) limit $2)"));
		BATCHES.put(LOCATIONS, new Definition("location t", "t.agency_fk = $1",
			keys -> List.of(keys.agencyId()), null));
		// agency_group_member and library_group_member have no index on the member; a member is in a few groups
		BATCHES.put(AGENCY_GROUP_MEMBERS, new Definition("agency_group_member t", "t.agency_id = $1",
			keys -> List.of(keys.agencyId()),
			"delete from agency_group_member where id in (select t.id from agency_group_member t where t.agency_id = $1 limit $2)"));
		BATCHES.put(LIBRARY_GROUP_MEMBERS, new Definition("library_group_member t", "t.library_id = $1",
			keys -> List.of(keys.libraryId()),
			"delete from library_group_member where id in (select t.id from library_group_member t where t.library_id = $1 limit $2)"));
	}

	static {
		// raw_source by idx_rs_host_lms, in each of its partitions
		BATCHES.put(HOST_RAW_SOURCE, new Definition("raw_source t", "t.host_lms_id = $1",
			keys -> List.of(keys.hostLmsId()),
			"delete from raw_source where id in (select t.id from raw_source t where t.host_lms_id = $1 limit $2)"));
		// The Host LMS's own child table of source_record. A drain, so a record a harvest adds while
		// the step runs is counted too
		BATCHES.put(HOST_SOURCE_RECORDS, new Definition("source_record t", "t.host_lms_id = $1",
			keys -> List.of(keys.hostLmsId()), null));
		// idx_hli_patron. The requests that named an identity are unlinked first, by their services
		BATCHES.put(HOST_PATRON_IDENTITIES, new Definition("patron_identity t", "t.host_lms_id = $1",
			keys -> List.of(keys.hostLmsId()),
			"delete from patron_identity where id = any($1) and host_lms_id = $2"));
		// idx_sl_host_system
		BATCHES.put(HOST_SHELVING_LOCATIONS, new Definition("shelving_location t", "t.host_system_id = $1",
			keys -> List.of(keys.hostLmsId()),
			"delete from shelving_location where id in (select t.id from shelving_location t where t.host_system_id = $1 limit $2)"));
		// reference_value_mapping_pkey from the cursor; idx_rvm_mapping serves from_context only
		BATCHES.put(HOST_MAPPINGS, new Definition("reference_value_mapping t", "t.from_context = $1 or t.to_context = $1",
			keys -> List.of(keys.hostLmsCode()), null));
		// idx_numeric_range_mapping, which leads with context
		BATCHES.put(HOST_RANGE_MAPPINGS, new Definition("numeric_range_mapping t", "t.context = $1",
			keys -> List.of(keys.hostLmsCode()),
			"delete from numeric_range_mapping where id in (select t.id from numeric_range_mapping t where t.context = $1 limit $2)"));
		// The locations only the Host LMS has, as availability records an unmapped branch, and what
		// refers to them; location has no index on host_system_id, so they are walked by location_pkey
		BATCHES.put(HOST_LOCATION_SYMBOLS, new Definition("location_symbol t",
			"t.owning_location_fk in (" + HOST_ONLY_LOCATIONS + ")",
			keys -> List.of(keys.hostLmsId()),
			"delete from location_symbol where id in (select t.id from location_symbol t"
				+ " where t.owning_location_fk in (" + HOST_ONLY_LOCATIONS + ") limit $2)"));
		BATCHES.put(HOST_DELIVERY_EDGES, new Definition("delivery_network_edge t",
			"t.from_location_fk in (" + HOST_ONLY_LOCATIONS + ") or t.to_location_fk in (" + HOST_ONLY_LOCATIONS + ")",
			keys -> List.of(keys.hostLmsId()),
			"delete from delivery_network_edge where id in (select t.id from delivery_network_edge t"
				+ " where t.from_location_fk in (" + HOST_ONLY_LOCATIONS + ")"
				+ " or t.to_location_fk in (" + HOST_ONLY_LOCATIONS + ") limit $2)"));
		BATCHES.put(HOST_LOCATIONS, new Definition("location t", "t.host_system_id = $1 and t.agency_fk is null",
			keys -> List.of(keys.hostLmsId()), null));
		// alarm_idx leads with code but cannot serve starts_with; a few rows per Host LMS
		BATCHES.put(HOST_ALARMS, new Definition("alarm t", "starts_with(t.code, 'ILS.' || $1 || '.')",
			keys -> List.of(keys.hostLmsCode()), null));
		// process_state has no index on context; it holds a row or two per Host LMS
		BATCHES.put(HOST_PROCESS_STATE, new Definition("process_state t", "t.context = $1",
			keys -> List.of(keys.hostLmsId()), null));
	}

	private static String nulls(Batch batch) {
		return String.join(", ", batch.cleared().stream()
			.map(cleared -> cleared.homeIdentityOnly()
				? cleared.column() + " = case when home_identity is true then null else " + cleared.column() + " end"
				: cleared.column() + " = null")
			.toList());
	}

	// What still has something to clear, so an anonymising batch drains to nothing
	private static String stillSet(Batch batch) {
		return String.join(" or ", batch.cleared().stream()
			.map(cleared -> cleared.homeIdentityOnly()
				? "(t.home_identity is true and t." + cleared.column() + " is not null)"
				: "t." + cleared.column() + " is not null")
			.toList());
	}

	@Override
	public Mono<Long> count(Connection connection, Batch batch, Keys keys) {
		final var definition = BATCHES.get(batch);

		return single(bind(connection.createStatement(
			"select count(*) from " + definition.from() + " where " + definition.where()), definition.keys().apply(keys)));
	}

	@Override
	public Mono<List<UUID>> nextIds(Connection connection, Batch batch, Keys keys, UUID after, int limit) {
		final var definition = BATCHES.get(batch);
		final var bound = new ArrayList<>(definition.keys().apply(keys));
		final var cursor = "$" + (bound.size() + 1);
		final var size = "$" + (bound.size() + 2);
		bound.add(after);
		bound.add(limit);

		return Flux.from(bind(connection.createStatement("select t.id from " + definition.from()
					+ " where (" + definition.where() + ") and t.id > " + cursor + " order by t.id limit " + size), bound)
				.execute())
			.concatMap(result -> result.map((row, metadata) -> row.get(0, UUID.class)))
			.collectList();
	}

	@Override
	public Mono<Long> remaining(Connection connection, Batch batch, Keys keys, int limit) {
		final var definition = BATCHES.get(batch);
		final var bound = new ArrayList<>(definition.keys().apply(keys));
		bound.add(limit);

		return single(bind(connection.createStatement("select count(*) from (select 1 from " + definition.from()
			+ " where " + definition.where() + " limit $" + bound.size() + ") limited"), bound));
	}

	@Override
	public Mono<Long> apply(Connection connection, Batch batch, Keys keys, List<UUID> ids, int limit) {
		final var definition = BATCHES.get(batch);
		if (definition.change() == null) {
			return Mono.error(new IllegalArgumentException(batch + " is changed by the service that owns its table"));
		}
		final var bound = new ArrayList<Object>();

		if (batch.keyset()) {
			bound.add(ids.toArray(new UUID[0]));
			// The keyset changes re-check only the key they are scoped by, bound after the ids
			if (definition.change().contains("$2")) {
				bound.add(definition.keys().apply(keys).get(0));
			}
		}
		else {
			bound.addAll(definition.keys().apply(keys));
			bound.add(limit);
		}

		return Flux.fromIterable(definition.before())
			.concatMap(sql -> updated(connection.createStatement(sql).bind("$1", ids.toArray(new UUID[0]))))
			.then(updated(bind(connection.createStatement(definition.change()), bound)));
	}

	@Override
	public Mono<Long> deleteAvailabilityCounts(Connection connection, List<UUID> bibIds) {
		if (bibIds.isEmpty()) {
			return Mono.just(0L);
		}

		// bib_id is the partition key and is indexed in every partition
		return updated(connection.createStatement("delete from bib_availability_count where bib_id = any($1)")
			.bind("$1", bibIds.toArray(new UUID[0])));
	}

	@Override
	public Mono<Long> countContacts(Connection connection, UUID libraryId) {
		return single(connection.createStatement("select count(*) from library_contact where library_id = $1")
			.bind("$1", libraryId));
	}

	@Override
	public Mono<Long> deleteLibraryContacts(Connection connection, UUID libraryId) {
		return Flux.from(connection.createStatement("delete from library_contact where library_id = $1 returning person_id")
				.bind("$1", libraryId)
				.execute())
			.concatMap(result -> result.map((row, metadata) -> row.get(0, UUID.class)))
			.collectList()
			.flatMap(people -> people.isEmpty()
				? Mono.just(0L)
				: updated(connection.createStatement("""
						delete from person p where p.id = any($1)
						and not exists (select 1 from library_contact lc where lc.person_id = p.id)
						and not exists (select 1 from consortium_contact cc where cc.person_id = p.id)""")
					.bind("$1", people.toArray(new UUID[0])))
				.thenReturn((long) people.size()));
	}

	@Override
	public Mono<Long> deleteLibrary(Connection connection, UUID libraryId) {
		return updated(connection.createStatement("delete from library where id = $1").bind("$1", libraryId));
	}

	@Override
	public Mono<Long> unlinkAgency(Connection connection, UUID libraryId, @Nullable UUID hostLmsId) {
		final var statement = connection.createStatement(
				"update library set agency_id = null, second_host_lms_id = nullif(second_host_lms_id, $2) where id = $1")
			.bind("$1", libraryId);

		return updated(hostLmsId == null ? statement.bindNull("$2", UUID.class) : statement.bind("$2", hostLmsId));
	}

	@Override
	public Mono<Long> unlinkSecondHostLms(Connection connection, UUID libraryId) {
		return updated(connection.createStatement("update library set second_host_lms_id = null where id = $1")
			.bind("$1", libraryId));
	}

	private static Statement bind(Statement statement, List<?> values) {
		for (int index = 0; index < values.size(); index++) {
			statement.bind("$" + (index + 1), values.get(index));
		}

		return statement;
	}

	private static Mono<Long> single(Statement statement) {
		return Flux.from(statement.execute())
			.concatMap(result -> result.map((row, metadata) -> row.get(0, Long.class)))
			.singleOrEmpty()
			.defaultIfEmpty(0L);
	}

	private static Mono<Long> updated(Statement statement) {
		return Flux.from(statement.execute())
			.concatMap(result -> result.getRowsUpdated())
			.reduce(0L, Long::sum);
	}
}
