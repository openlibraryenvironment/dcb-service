package org.olf.dcb.core.audit;

import static java.util.concurrent.TimeUnit.SECONDS;
import static org.awaitility.Awaitility.await;
import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.hasSize;
import static org.hamcrest.Matchers.is;
import static org.olf.dcb.graphql.GraphQLSecurityContextCustomizer.AGENCY_CODES;
import static org.olf.dcb.test.PublisherUtils.singleValueFrom;

import java.time.Clock;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

import org.junit.jupiter.api.Test;
import org.olf.dcb.graphql.GraphQLAudit;
import org.olf.dcb.test.DcbTest;
import org.olf.dcb.test.TransactionSql;

import graphql.ExecutionInput;
import graphql.ExecutionResult;
import graphql.GraphQL;
import io.micronaut.data.r2dbc.operations.R2dbcOperations;
import io.micronaut.test.support.TestPropertyProvider;
import jakarta.inject.Inject;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import reactor.core.publisher.Sinks;

/**
 * Undo, through the real schema: one action is reversed whole, a field changed since stops it,
 * only the allowed record types and actions are offered, and it is itself recorded.
 */
@DcbTest
class DataChangeUndoTests implements TestPropertyProvider {
	private static final Map<String, String> EDITOR = Map.of(
		"dcb.actor_name", "the-editor", "dcb.actor_subject", "editor-subject");

	@Inject
	GraphQL graphQL;
	@Inject
	TransactionSql sql;
	@Inject
	R2dbcOperations operations;
	@Inject
	AuditedWrites auditedWrites;
	@Inject
	DataChangeUndoService undoService;

	// A test of two transactions meeting holds one connection for each, and one more to watch them
	@Override
	public Map<String, String> getProperties() {
		return Map.of("r2dbc.datasources.default.options.maxSize", "4");
	}

	@Test
	void anEditIsUndoneAndTheUndoIsRecorded() {
		final var person = newPerson();
		sql.run(EDITOR, "update person set first_name = 'Mistaken' where id = '%s'".formatted(person));

		final var result = undo(entry(person, "UPDATE"), List.of("CONSORTIUM_ADMIN"));

		assertThat(result.getErrors().toString(), result.getErrors().isEmpty(), is(true));
		assertThat(firstName(person), is("First"));

		final var undoEntry = sql.column("""
			select last_edited_by || ' / ' || change_category || ' / ' || reason from data_change_log
			where entity_id = $1 and undoes_operation_id is not null""", String.class, person);
		assertThat(undoEntry, is(List.of("undoer / Undo / Typed the wrong name")));
	}

	@Test
	@SuppressWarnings("unchecked")
	void theLogSaysWhichOperationAnUndoUndid() {
		final var person = newPerson();
		sql.run(EDITOR, "update person set first_name = 'Mistaken' where id = '%s'".formatted(person));
		final var change = entry(person, "UPDATE");
		final var undone = sql.column("select operation_id::text from data_change_log where id = $1", String.class, change);

		undo(change, List.of("ADMIN"));

		final var undoEntry = sql.column("select id::text from data_change_log where entity_id = $1 and undoes_operation_id is not null",
			String.class, person).get(0);
		final var result = graphQL.execute(ExecutionInput.newExecutionInput()
			.query("query($query: String) { dataChangeLog(query: $query) { content { undoesOperationId } } }")
			.variables(Map.of("query", "id:" + undoEntry))
			.graphQLContext(Map.of("roles", List.of("ADMIN"), "userName", "reader", AGENCY_CODES, List.of()))
			.build());

		assertThat(result.getErrors().toString(), result.getErrors().isEmpty(), is(true));
		final var content = (List<Map<String, Object>>) ((Map<String, Object>) ((Map<String, Object>) result.getData())
			.get("dataChangeLog")).get("content");
		assertThat(content.get(0).get("undoesOperationId"), is(undone.get(0)));
	}

	@Test
	void anActionIsUndoneOnlyOnce() {
		final var person = newPerson();
		sql.run(EDITOR, "update person set first_name = 'Mistaken' where id = '%s'".formatted(person));
		final var change = entry(person, "UPDATE");

		undo(change, List.of("ADMIN"));

		final var again = undo(change, List.of("ADMIN"));
		assertThat(again.getErrors().toString(), containsString("already been undone"));
		assertThat(refusalCode(again), is("ALREADY_UNDONE"));
	}

	@Test
	void aFieldChangedSinceStopsTheUndo() {
		final var person = newPerson();
		sql.run(EDITOR, "update person set first_name = 'Mistaken' where id = '%s'".formatted(person));
		final var change = entry(person, "UPDATE");
		sql.run(EDITOR, "update person set first_name = 'Later' where id = '%s'".formatted(person));

		final var result = undo(change, List.of("ADMIN"));
		assertThat(result.getErrors().toString(), containsString("The first name has changed since"));
		assertThat(refusalCode(result), is("FIELD_CHANGED"));
		assertThat(firstName(person), is("Later"));
	}

	@Test
	void anEditLandingDuringTheUndoStopsItRatherThanBeingOverwritten() throws Exception {
		final var person = newPerson();
		sql.run(EDITOR, "update person set first_name = 'Mistaken' where id = '%s'".formatted(person));
		final var change = entry(person, "UPDATE");

		final var release = Sinks.<Boolean>one();
		final var editor = holdingRow("update person set first_name = 'Later' where id = $1", person, release);

		final CompletableFuture<ExecutionResult> undone;
		try {
			undone = CompletableFuture.supplyAsync(() -> undo(change, List.of("ADMIN")));
			await().atMost(20, SECONDS).until(this::undoIsWaitingForALock);
		} finally {
			release.tryEmitValue(true);
		}
		editor.get(20, SECONDS);

		assertThat(undone.get(20, SECONDS).getErrors().toString(), containsString("The first name has changed since"));
		assertThat(firstName(person), is("Later"));
	}

	@Test
	void aDeletedRecordIsRecreated() {
		final var person = newPerson();
		sql.run(EDITOR, "delete from person where id = '%s'".formatted(person));

		undo(entry(person, "DELETE"), List.of("ADMIN"));

		assertThat(firstName(person), is("First"));
	}

	@Test
	void aWholeImportIsUndoneTogether() {
		final var previous = UUID.randomUUID();
		final var imported = UUID.randomUUID();
		sql.run(Map.of(), mapping(previous, "OLD"));

		sql.run(EDITOR,
			"update reference_value_mapping set deleted = true where id = '%s'".formatted(previous),
			mapping(imported, "NEW"));

		final var check = check(entry(imported, "INSERT"));
		assertThat(check.toString(), check.get("possible"), is(true));
		assertThat(check.get("entries"), is(2));

		undo(entry(imported, "INSERT"), List.of("ADMIN"));

		assertThat(deleted(previous), is(false));
		assertThat(deleted(imported), is(true));
	}

	@Test
	void aCheckChangesNothing() {
		final var person = newPerson();
		sql.run(EDITOR, "update person set first_name = 'Mistaken' where id = '%s'".formatted(person));

		assertThat(check(entry(person, "UPDATE")).get("possible"), is(true));
		assertThat(firstName(person), is("Mistaken"));
	}

	@Test
	void aCheckCancelledPartWayChangesNothing() throws Exception {
		final var previous = UUID.randomUUID();
		final var imported = UUID.randomUUID();
		sql.run(Map.of(), mapping(previous, "OLD"));
		sql.run(EDITOR,
			"update reference_value_mapping set deleted = true where id = '%s'".formatted(previous),
			mapping(imported, "NEW"));

		// Undone newest first: the new mapping is removed, then the trial waits on the previous one
		final var release = Sinks.<Boolean>one();
		final var holder = holdingRow("select id from reference_value_mapping where id = $1 for update", previous, release);

		try {
			final var trial = undoService.check(entry(imported, "INSERT"), AuditContext.system("test")).subscribe();
			await().atMost(20, SECONDS).until(this::undoIsWaitingForALock);
			trial.dispose();
		} finally {
			release.tryEmitValue(true);
		}
		holder.get(20, SECONDS);

		await().atMost(20, SECONDS).until(() -> !undoIsInATransaction());
		assertThat(deleted(imported), is(false));
	}

	@Test
	void aLibrarySystemChangeIsNotOffered() {
		final var hostLms = UUID.randomUUID();
		sql.run(EDITOR, """
			insert into host_lms (id, code, name, lms_client_class, client_config)
			values ('%s', '%s', 'Undoable?', 'org.olf.dcb.core.interaction.sierra.SierraLmsClient', '{}')
			""".formatted(hostLms, "U" + hostLms.toString().substring(0, 8)));
		sql.run(EDITOR, "update host_lms set name = 'Renamed' where id = '%s'".formatted(hostLms));

		final var check = check(entry(hostLms, "UPDATE"));

		assertThat(check.get("possible"), is(false));
		assertThat((String) check.get("reason"), containsString("host lms cannot be undone"));
		assertThat(check.get("reasonCode"), is("TYPE_NOT_UNDOABLE"));
	}

	@Test
	void aLocationCreationIsNotOffered() {
		final var location = UUID.randomUUID();
		sql.run(EDITOR, "insert into location (id, code, name) values ('%s', 'UNDO-%s', 'New')"
			.formatted(location, location.toString().substring(0, 8)));

		final var check = check(entry(location, "INSERT"));
		assertThat((String) check.get("reason"), containsString("location creation cannot be undone"));
		assertThat(check.get("reasonCode"), is("ACTION_NOT_UNDOABLE"));
	}

	@Test
	void aParticipationChangeIsNotOffered() {
		final var agency = UUID.randomUUID();
		sql.run(Map.of(), "insert into agency (id, code, name, is_supplying_agency) values ('%s', 'UNDO-%s', 'Agency', true)"
			.formatted(agency, agency.toString().substring(0, 8)));
		sql.run(EDITOR, "update agency set is_supplying_agency = false where id = '%s'".formatted(agency));

		final var check = check(entry(agency, "UPDATE"));
		assertThat((String) check.get("reason"), containsString("is supplying agency"));
		assertThat(check.get("reasonCode"), is("PROTECTED_FIELD"));
	}

	@Test
	void anOperationWithAnyChangeNotOfferedIsRefusedWhole() {
		final var agency = UUID.randomUUID();
		final var location = UUID.randomUUID();
		sql.run(Map.of(),
			"insert into agency (id, code, name) values ('%s', 'UNDO-%s', 'Leaving')".formatted(agency, agency.toString().substring(0, 8)),
			"insert into location (id, code, name, agency_fk) values ('%s', 'UNDO-%s', 'Branch', '%s')"
				.formatted(location, location.toString().substring(0, 8), agency));

		sql.run(EDITOR,
			"delete from location where id = '%s'".formatted(location),
			"delete from agency where id = '%s'".formatted(agency));

		final var check = check(entry(location, "DELETE"));

		assertThat(check.get("possible"), is(false));
		assertThat(check.get("reason"), is("An agency deletion cannot be undone here."));
		assertThat(check.get("reasonCode"), is("ACTION_NOT_UNDOABLE"));
		assertThat(undo(entry(location, "DELETE"), List.of("ADMIN")).getErrors().toString(),
			containsString("An agency deletion cannot be undone here."));
		assertThat(sql.column("select count(*) from location where id = $1", Long.class, location), is(List.of(0L)));
	}

	@Test
	void aLocationWhoseAgencyIsGoneIsNotRestored() {
		final var agency = newAgency();
		final var location = UUID.randomUUID();
		sql.run(Map.of(), "insert into location (id, code, name, agency_fk) values ('%s', 'UNDO-%s', 'Branch', '%s')"
			.formatted(location, location.toString().substring(0, 8), agency));
		sql.run(EDITOR, "delete from location where id = '%s'".formatted(location));
		sql.run(EDITOR, "delete from agency where id = '%s'".formatted(agency));

		final var check = check(entry(location, "DELETE"));

		assertThat(check.get("possible"), is(false));
		assertThat((String) check.get("reason"), containsString("agency no longer exists"));
		assertThat(check.get("reasonCode"), is("AGENCY_DELETED"));
	}

	@Test
	void aLocationWhoseLibrarySystemIsGoneIsNotRestored() {
		final var hostLms = newHostLms();
		final var location = UUID.randomUUID();
		sql.run(Map.of(), "insert into location (id, code, name, host_system_id) values ('%s', 'UNDO-%s', 'Branch', '%s')"
			.formatted(location, location.toString().substring(0, 8), hostLms));
		sql.run(EDITOR, "update location set host_system_id = null where id = '%s'".formatted(location));
		sql.run(EDITOR, "delete from host_lms where id = '%s'".formatted(hostLms));

		final var check = check(entry(location, "UPDATE"));

		assertThat(check.get("possible"), is(false));
		assertThat((String) check.get("reason"), containsString("library system no longer exists"));
		assertThat(check.get("reasonCode"), is("HOST_LMS_DELETED"));
	}

	@Test
	void aMappingWhoseLibrarySystemIsGoneIsNotRestored() {
		final var hostLms = newHostLms();
		final var code = sql.column("select code from host_lms where id = $1", String.class, hostLms).get(0);
		final var mapping = UUID.randomUUID();
		sql.run(Map.of(), mapping(mapping, "GONE").replace("'UNDO'", "'%s'".formatted(code)));
		sql.run(EDITOR, "delete from reference_value_mapping where id = '%s'".formatted(mapping));
		sql.run(EDITOR, "delete from host_lms where id = '%s'".formatted(hostLms));

		final var check = check(entry(mapping, "DELETE"));

		assertThat(check.get("possible"), is(false));
		assertThat((String) check.get("reason"), containsString("library system no longer exists"));
		assertThat(check.get("reasonCode"), is("HOST_LMS_DELETED"));
	}

	@Test
	void aMappingInAContextThatIsNoLibrarySystemIsStillRestored() {
		final var mapping = UUID.randomUUID();
		sql.run(Map.of(), mapping(mapping, "KEPT"));
		sql.run(EDITOR, "delete from reference_value_mapping where id = '%s'".formatted(mapping));

		assertThat(check(entry(mapping, "DELETE")).get("possible"), is(true));
	}

	@Test
	void aMappingToAnAgencyThatIsGoneIsNotRestored() {
		final var agency = newAgency();
		final var agencyCode = sql.column("select code from agency where id = $1", String.class, agency).get(0);
		final var mapping = UUID.randomUUID();
		sql.run(Map.of(), """
			insert into reference_value_mapping (id, from_context, from_category, from_value, to_context, to_category, to_value, deleted)
			values ('%s', 'UNDO', 'Location', 'BR1', 'DCB', 'AGENCY', '%s', false)""".formatted(mapping, agencyCode));
		sql.run(EDITOR, "update reference_value_mapping set deleted = true where id = '%s'".formatted(mapping));
		sql.run(EDITOR, "delete from agency where id = '%s'".formatted(agency));

		final var check = check(entry(mapping, "UPDATE"));

		assertThat(check.get("possible"), is(false));
		assertThat((String) check.get("reason"), containsString("agency no longer exists"));
		assertThat(check.get("reasonCode"), is("AGENCY_DELETED"));
	}

	@Test
	void anAnnouncementWhoseLibraryIsGoneIsNotRestored() {
		final var library = UUID.randomUUID();
		final var announcement = UUID.randomUUID();
		sql.run(Map.of(), """
			insert into library (id, agency_code, full_name, abbreviated_name, short_name)
			values ('%s', 'UNDO', 'Westbrook University Library', 'Westbrook', 'WBU')""".formatted(library));
		sql.run(Map.of(), """
			insert into announcement (id, scope_type, scope_id, headline, body, starts_at, expires_at)
			values ('%s', 'LIBRARY', '%s', 'Closed', 'Closed for the holiday', now(), now() + interval '1 day')"""
			.formatted(announcement, library));
		sql.run(EDITOR, "delete from announcement where id = '%s'".formatted(announcement));
		sql.run(EDITOR, "delete from library where id = '%s'".formatted(library));

		final var check = check(entry(announcement, "DELETE"));

		assertThat(check.get("possible"), is(false));
		assertThat((String) check.get("reason"), containsString("library no longer exists"));
		assertThat(check.get("reasonCode"), is("LIBRARY_DELETED"));
	}

	@Test
	void aChangeOlderThanTheWindowIsNotOffered() {
		final var person = newPerson();
		sql.run(EDITOR, "update person set first_name = 'Mistaken' where id = '%s'".formatted(person));

		final var later = new DataChangeUndoService(operations, auditedWrites,
			Clock.offset(Clock.systemUTC(), DataChangeUndoService.WINDOW.plus(Duration.ofDays(1))));

		final var check = singleValueFrom(later.check(entry(person, "UPDATE"), AuditContext.system("test")));

		assertThat(check.possible(), is(false));
		assertThat(check.reason(), containsString("30 days"));
		assertThat(check.refusal(), is(DataChangeUndoService.Refusal.OUTSIDE_WINDOW));
	}

	@Test
	void aChangeRecordedBeforeUndoExistedIsNotOffered() {
		final var entry = UUID.randomUUID();
		sql.run(Map.of(), """
			insert into data_change_log (id, entity_id, entity_type, action_info, changes, timestamp_logged)
			values ('%s', '%s', 'person', 'UPDATE', '{}', current_timestamp)""".formatted(entry, UUID.randomUUID()));

		final var check = check(entry);
		assertThat((String) check.get("reason"), containsString("before changes could be undone"));
		assertThat(check.get("reasonCode"), is("RECORDED_BEFORE_UNDO"));
	}

	@Test
	void aPurgeIsNotOffered() {
		final var entry = UUID.randomUUID();
		sql.run(Map.of(), """
			insert into data_change_log (id, entity_type, action_info, changes, timestamp_logged, operation_id)
			values ('%s', 'data_change_log', 'PURGE', '{}', current_timestamp, gen_random_uuid())""".formatted(entry));

		final var check = check(entry);
		assertThat(check.get("possible"), is(false));
		assertThat(check.get("reasonCode"), is("ACTION_NOT_UNDOABLE"));
	}

	@Test
	void libraryStaffMayNotUndo() {
		final var person = newPerson();
		sql.run(EDITOR, "update person set first_name = 'Mistaken' where id = '%s'".formatted(person));

		assertThat(undo(entry(person, "UPDATE"), List.of("LIBRARY_ADMIN")).getErrors().toString(), containsString("Access denied"));
		assertThat(firstName(person), is("Mistaken"));
	}

	private ExecutionResult undo(UUID entry, List<String> roles) {
		return graphQL.execute(ExecutionInput.newExecutionInput()
			.query("mutation($input: UndoDataChangeInput!) { undoDataChange(input: $input) { undone } }")
			.variables(Map.of("input", Map.of("id", entry.toString(), "reason", "Typed the wrong name")))
			.graphQLContext(Map.of("roles", roles, "userName", "undoer", GraphQLAudit.SUBJECT, "undoer-subject",
				AGENCY_CODES, List.of()))
			.build());
	}

	private static Object refusalCode(ExecutionResult result) {
		assertThat(result.getErrors().toString(), result.getErrors(), hasSize(1));
		return result.getErrors().get(0).getExtensions().get("code");
	}

	@SuppressWarnings("unchecked")
	private Map<String, Object> check(UUID entry) {
		final var result = graphQL.execute(ExecutionInput.newExecutionInput()
			.query("query($id: ID!) { dataChangeUndoCheck(id: $id) { possible reason reasonCode entries availableUntil } }")
			.variables(Map.of("id", entry.toString()))
			.graphQLContext(Map.of("roles", List.of("CONSORTIUM_ADMIN"), "userName", "checker", AGENCY_CODES, List.of()))
			.build());

		assertThat(result.getErrors().toString(), result.getErrors().isEmpty(), is(true));
		return (Map<String, Object>) ((Map<String, Object>) result.getData()).get("dataChangeUndoCheck");
	}

	private UUID newPerson() {
		final var person = UUID.randomUUID();
		sql.run(Map.of(), """
			insert into person (id, first_name, last_name, email, is_primary_contact)
			values ('%s', 'First', 'Last', 'person@example.org', false)""".formatted(person));
		return person;
	}

	/**
	 * Runs the statement in a transaction of its own and holds that transaction open, with the
	 * row it locked, until released. Returns once the statement has run.
	 */
	private CompletableFuture<Void> holdingRow(String statement, UUID id, Sinks.One<Boolean> release) {
		final var ran = Sinks.<Boolean>one();

		final var transaction = Flux.from(operations.withTransaction(status ->
				Mono.from(status.getConnection().createStatement(statement).bind("$1", id).execute())
					.flatMap(result -> Mono.from(result.getRowsUpdated()))
					.doOnSuccess(rows -> ran.tryEmitValue(true))
					.then(release.asMono())))
			.then()
			.toFuture();

		ran.asMono().block(Duration.ofSeconds(20));
		return transaction;
	}

	private boolean undoIsWaitingForALock() {
		return sql.column("""
			select count(*) from pg_stat_activity
			where wait_event_type = 'Lock' and query like '%data_change_undo_apply%'""", Long.class).get(0) > 0;
	}

	private boolean undoIsInATransaction() {
		return sql.column("""
			select count(*) from pg_stat_activity
			where state <> 'idle' and query like '%data_change_undo_apply%' and pid <> pg_backend_pid()""", Long.class)
			.get(0) > 0;
	}

	private UUID newAgency() {
		final var agency = UUID.randomUUID();
		sql.run(Map.of(), "insert into agency (id, code, name) values ('%s', 'UNDO-%s', 'Agency')"
			.formatted(agency, agency.toString().substring(0, 8)));
		return agency;
	}

	private UUID newHostLms() {
		final var hostLms = UUID.randomUUID();
		sql.run(Map.of(), """
			insert into host_lms (id, code, name, lms_client_class, client_config)
			values ('%s', '%s', 'Northfield Sierra', 'org.olf.dcb.core.interaction.sierra.SierraLmsClient', '{}')
			""".formatted(hostLms, "U" + hostLms.toString().substring(0, 8)));
		return hostLms;
	}

	private static String mapping(UUID id, String value) {
		return """
			insert into reference_value_mapping (id, from_context, from_category, from_value, to_context, to_category, to_value, deleted)
			values ('%s', 'UNDO', 'ItemType', '%s', 'DCB', 'ItemType', 'BKM', false)""".formatted(id, value);
	}

	private UUID entry(UUID entity, String action) {
		final var entries = sql.column("""
			select id from data_change_log where entity_id = $1 and action_info = $2
			order by sequence desc limit 1""", UUID.class, entity, action);
		assertThat(entries, hasSize(1));
		return entries.get(0);
	}

	private String firstName(UUID person) {
		return sql.column("select first_name from person where id = $1", String.class, person).get(0);
	}

	private boolean deleted(UUID mapping) {
		return sql.column("select deleted from reference_value_mapping where id = $1", Boolean.class, mapping).get(0);
	}
}
