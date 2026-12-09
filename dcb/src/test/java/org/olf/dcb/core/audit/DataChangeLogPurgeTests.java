package org.olf.dcb.core.audit;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.empty;
import static org.hamcrest.Matchers.hasSize;
import static org.hamcrest.Matchers.is;
import static org.hamcrest.Matchers.not;
import static org.olf.dcb.graphql.GraphQLSecurityContextCustomizer.AGENCY_CODES;

import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.olf.dcb.test.DcbTest;
import org.olf.dcb.test.TransactionSql;

import graphql.ExecutionInput;
import graphql.ExecutionResult;
import graphql.GraphQL;
import jakarta.inject.Inject;

/** The manual purge: ADMIN only, a date in the past, and recorded as an entry of its own. */
@DcbTest
class DataChangeLogPurgeTests {
	@Inject
	GraphQL graphQL;
	@Inject
	TransactionSql sql;

	@Test
	void anAdministratorPurgesEntriesBeforeTheDateAndThePurgeIsRecorded() {
		final var old = oldEntryFor(UUID.randomUUID());
		final var recentEntity = UUID.randomUUID();
		sql.run(Map.of(), """
			insert into person (id, first_name, last_name, email, is_primary_contact)
			values ('%s', 'Recent', 'Person', 'recent@example.org', false)""".formatted(recentEntity));

		final var result = purge("2021-01-01", List.of("ADMIN"));

		assertThat(result.getErrors().toString(), result.getErrors().isEmpty(), is(true));
		assertThat(sql.column("select id from data_change_log where id = $1", UUID.class, old), is(empty()));
		assertThat(sql.column("select id from data_change_log where entity_id = $1", UUID.class, recentEntity), is(not(empty())));

		final var record = sql.column("""
			select last_edited_by || ' / ' || reason || ' / ' || (changes ->> 'before') from data_change_log
			where action_info = 'PURGE' and last_edited_by = 'purger' order by sequence desc limit 1""", String.class);
		assertThat(record, hasSize(1));
		assertThat(record.get(0), is("purger / Personal data request / 2021-01-01T00:00:00Z"));
	}

	@Test
	void consortiumAdministratorsMayNotPurge() {
		final var old = oldEntryFor(UUID.randomUUID());

		assertThat(purge("2021-01-01", List.of("CONSORTIUM_ADMIN")).getErrors().toString(), containsString("Access denied"));
		assertThat(sql.column("select id from data_change_log where id = $1", UUID.class, old), hasSize(1));
	}

	@Test
	void theDateMustBeInThePast() {
		assertThat(purge(LocalDate.now().plusDays(1).toString(), List.of("ADMIN")).getErrors().toString(),
			containsString("must be in the past"));
	}

	private UUID oldEntryFor(UUID entity) {
		final var entry = UUID.randomUUID();
		sql.run(Map.of(), """
			insert into data_change_log (id, entity_id, entity_type, action_info, changes, timestamp_logged)
			values ('%s', '%s', 'person', 'UPDATE', '{}', '2020-06-01T00:00:00Z')""".formatted(entry, entity));
		return entry;
	}

	private ExecutionResult purge(String before, List<String> roles) {
		return graphQL.execute(ExecutionInput.newExecutionInput()
			.query("mutation($input: PurgeDataChangeLogInput!) { purgeDataChangeLog(input: $input) { deleted more } }")
			.variables(Map.of("input", Map.of("before", before, "reason", "Personal data request")))
			.graphQLContext(Map.of("roles", roles, "userName", "purger", AGENCY_CODES, List.of()))
			.build());
	}
}
