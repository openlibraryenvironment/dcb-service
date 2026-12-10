package org.olf.dcb.core.audit;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.empty;
import static org.hamcrest.Matchers.hasSize;
import static org.hamcrest.Matchers.is;
import static org.hamcrest.Matchers.not;
import static org.hamcrest.Matchers.nullValue;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.olf.dcb.test.DcbTest;
import org.olf.dcb.test.TransactionSql;

import jakarta.inject.Inject;

/**
 * What audit_trigger() writes, through plain SQL so nothing in Java stands in for it: who acted
 * comes from the transaction, values keep their types, bookkeeping is not a change, credentials
 * are never logged, and the log cannot be edited.
 */
@DcbTest
class DataChangeLogTriggerTests {
	private static final Map<String, String> ACTOR = Map.of(
		"dcb.actor_issuer", "https://keycloak.example.org/realms/consortium",
		"dcb.actor_subject", "subject-of-the-actor",
		"dcb.actor_name", "the-actor",
		"dcb.change_reason", "Because the test said so",
		"dcb.change_category", "Test change");

	@Inject
	TransactionSql sql;

	@Test
	void whoActedComesFromTheTransaction() {
		final var person = newPerson("last-editor");

		sql.run(ACTOR, "update person set first_name = 'Changed' where id = '%s'".formatted(person));

		final var entry = latest(person);
		assertThat(entry.get("action_info"), is("UPDATE"));
		assertThat(entry.get("last_edited_by"), is("the-actor"));
		assertThat(entry.get("actor_issuer"), is("https://keycloak.example.org/realms/consortium"));
		assertThat(entry.get("actor_subject"), is("subject-of-the-actor"));
		assertThat(entry.get("reason"), is("Because the test said so"));
		assertThat(entry.get("change_category"), is("Test change"));
	}

	@Test
	void aDeleteIsAttributedToWhoDeletedNotWhoLastEdited() {
		final var person = newPerson("last-editor");

		sql.run(ACTOR, "delete from person where id = '%s'".formatted(person));

		final var entry = latest(person);
		assertThat(entry.get("action_info"), is("DELETE"));
		assertThat(entry.get("last_edited_by"), is("the-actor"));
	}

	@Test
	void withoutAnActorTheRowsEditorStandsIn() {
		final var person = newPerson("last-editor");

		sql.run(Map.of(), "update person set first_name = 'Changed' where id = '%s'".formatted(person));

		final var entry = latest(person);
		assertThat(entry.get("last_edited_by"), is("last-editor"));
		assertThat(entry.get("actor_subject"), is(nullValue()));
	}

	@Test
	void aProcessIsRecordedAsItselfNotAsTheRowsLastEditor() {
		final var person = newPerson("last-editor");

		sql.run(Map.of("dcb.actor_system", "the-import"),
			"update person set first_name = 'Imported' where id = '%s'".formatted(person));

		assertThat(latest(person).get("last_edited_by"), is("the-import"));
	}

	@Test
	void valuesKeepTheirTypes() {
		final var person = newPerson("last-editor");

		sql.run(ACTOR, "update person set is_primary_contact = true where id = '%s'".formatted(person));

		assertThat(changes(person, "UPDATE", "changes -> 'new_values' ->> 'is_primary_contact'"), is(List.of("true")));
		assertThat(changes(person, "UPDATE", "jsonb_typeof(changes -> 'new_values' -> 'is_primary_contact')"), is(List.of("boolean")));
	}

	@Test
	void bookkeepingAloneIsNotAChange() {
		final var person = newPerson("last-editor");

		sql.run(ACTOR, "update person set last_edited_by = 'someone-else', reason = 'stamped' where id = '%s'".formatted(person));

		assertThat(entries(person, "UPDATE"), is(empty()));
	}

	@Test
	void everyEntryOneTransactionWritesSharesAnOperation() {
		final var first = newPerson("last-editor");
		final var second = newPerson("last-editor");

		sql.run(Map.of(),
			"update person set first_name = 'One' where id = '%s'".formatted(first),
			"update person set first_name = 'Two' where id = '%s'".formatted(second));

		assertThat(operationOf(first), is(operationOf(second)));
		assertThat(operationOf(first), is(not(nullValue())));
	}

	@Test
	void aLibrarySystemsCredentialsAreNeverLogged() {
		final var hostLms = UUID.randomUUID();

		sql.run(ACTOR, """
			insert into host_lms (id, code, name, lms_client_class, client_config)
			values ('%s', '%s', 'Audited', 'org.olf.dcb.core.interaction.sierra.SierraLmsClient',
				'{"base-url": "https://ils.example.org", "key": "the-key", "secret": "the-secret",
				  "sip2": {"login": "sip-user", "pass": "the-pass"}}')
			""".formatted(hostLms, code()));

		sql.run(ACTOR, """
			update host_lms set client_config = jsonb_set(client_config, '{secret}', '"a-new-secret"')
			where id = '%s'""".formatted(hostLms));

		final var logged = String.join(" ", sql.column(
			"select changes::text from data_change_log where entity_id = $1", String.class, hostLms));

		assertThat(logged, not(containsString("the-key")));
		assertThat(logged, not(containsString("the-secret")));
		assertThat(logged, not(containsString("the-pass")));
		assertThat(logged, not(containsString("a-new-secret")));
		assertThat(logged, containsString("sip-user"));

		assertThat(changes(hostLms, "UPDATE", "changes #>> '{new_values,client_config,secret,changed}'"), is(List.of("true")));
		assertThat(changes(hostLms, "UPDATE", "changes #>> '{new_values,client_config,key,changed}'"), is(Collections.singletonList(null)));
	}

	@Test
	void aConnectionCheckIsNotAChangeToTheLibrarySystem() {
		final var hostLms = UUID.randomUUID();

		sql.run(ACTOR, """
			insert into host_lms (id, code, name, lms_client_class, client_config)
			values ('%s', '%s', 'Pinged', 'org.olf.dcb.core.interaction.sierra.SierraLmsClient', '{}')
			""".formatted(hostLms, code()));
		sql.run(Map.of(), "update host_lms set last_ping = '{\"status\": \"OK\"}' where id = '%s'".formatted(hostLms));

		assertThat(entries(hostLms, "UPDATE"), is(empty()));
	}

	@Test
	void theLogCannotBeEditedOrDeleted() {
		final var person = newPerson("last-editor");
		final var entry = latest(person).get("id");

		final var update = assertThrows(RuntimeException.class,
			() -> sql.run(Map.of(), "update data_change_log set reason = 'rewritten' where id = '%s'".formatted(entry)));
		final var delete = assertThrows(RuntimeException.class,
			() -> sql.run(Map.of(), "delete from data_change_log where id = '%s'".formatted(entry)));

		assertThat(update.toString(), containsString("append-only"));
		assertThat(delete.toString(), containsString("append-only"));
		assertThat(entries(person, "INSERT"), hasSize(1));
	}

	@Test
	void aPurgeMayDeleteFromTheLog() {
		final var person = newPerson("last-editor");
		final var entry = latest(person).get("id");

		sql.run(Map.of("dcb.data_change_log_purge", "on"), "delete from data_change_log where id = '%s'".formatted(entry));

		assertThat(entries(person, "INSERT"), is(empty()));
	}

	private UUID newPerson(String lastEditedBy) {
		final var person = UUID.randomUUID();

		sql.run(Map.of(), """
			insert into person (id, first_name, last_name, email, is_primary_contact, last_edited_by)
			values ('%s', 'First', 'Last', 'person@example.org', false, '%s')""".formatted(person, lastEditedBy));

		return person;
	}

	private Map<String, String> latest(UUID entity) {
		final var columns = List.of("id", "action_info", "last_edited_by", "actor_issuer", "actor_subject",
			"reason", "change_category");

		final var values = new HashMap<String, String>();
		for (var column : columns) {
			final var found = sql.column("select %s::text from data_change_log where entity_id = $1 order by timestamp_logged desc, action_info limit 1"
				.formatted(column), String.class, entity);
			values.put(column, found.isEmpty() ? null : found.get(0));
		}
		return values;
	}

	private List<String> entries(UUID entity, String action) {
		return sql.column("select id::text from data_change_log where entity_id = $1 and action_info = $2",
			String.class, entity, action);
	}

	private List<String> changes(UUID entity, String action, String expression) {
		return sql.column("select (%s)::text from data_change_log where entity_id = $1 and action_info = $2"
			.formatted(expression), String.class, entity, action);
	}

	private String operationOf(UUID entity) {
		return sql.column("select operation_id::text from data_change_log where entity_id = $1 and action_info = 'UPDATE'",
			String.class, entity).get(0);
	}

	private static String code() {
		return "T" + UUID.randomUUID().toString().substring(0, 8);
	}
}
