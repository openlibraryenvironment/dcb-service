package org.olf.dcb.security.provisioning;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.is;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.olf.dcb.graphql.GraphQLSecurityContextCustomizer.AGENCY_CODES;

import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.olf.dcb.graphql.GraphQLAudit;
import org.olf.dcb.test.DcbTest;
import org.olf.dcb.test.TransactionSql;

import graphql.ExecutionInput;
import graphql.GraphQL;
import io.micronaut.test.annotation.MockBean;
import jakarta.inject.Inject;
import reactor.core.publisher.Mono;

/** A change to a library user account is recorded against the issuer and subject of whoever made it. */
@DcbTest
class LibraryUserProvisioningAuditTests {
	@Inject
	GraphQL graphQL;
	@Inject
	TransactionSql sql;

	@MockBean(IdentityProviderClient.class)
	IdentityProviderClient identityProvider() {
		final var provider = mock(IdentityProviderClient.class);
		when(provider.setEnabled(anyString(), anyBoolean())).thenReturn(Mono.empty());
		when(provider.providerName()).thenReturn("keycloak");
		return provider;
	}

	private final UUID library = UUID.randomUUID();
	private final UUID account = UUID.randomUUID();

	// Inserted directly, so no fixture removes them; a library left with an account fails every later class that clears libraries
	@AfterEach
	void removeTheAccountAndItsLibrary() {
		sql.run(Map.of(), "delete from library_user_account where id = '%s'".formatted(account));
		sql.run(Map.of(), "delete from library where id = '%s'".formatted(library));
	}

	@Test
	void disablingAnAccountRecordsWhoDidIt() {
		sql.run(Map.of(), """
			insert into library (id, agency_code, full_name, abbreviated_name, short_name)
			values ('%s', 'AUDIT', 'Westbrook University Library', 'Westbrook', 'WBU')""".formatted(library));
		sql.run(Map.of(), """
			insert into library_user_account (id, identity_provider, identity_provider_user_id, library_id,
				agency_code, email, role, status)
			values ('%s', 'keycloak', '%s', '%s', 'AUDIT', 'staff@westbrook.example.org', 'LIBRARY_ADMIN', 'ACTIVE')"""
			.formatted(account, "provider-" + account, library));

		final var result = graphQL.execute(ExecutionInput.newExecutionInput()
			.query("mutation($input: SetLibraryUserEnabledInput) { setLibraryUserEnabled(input: $input) { id status } }")
			.variables(Map.of("input", Map.of("id", account.toString(), "enabled", false, "reason", "Left the library")))
			.graphQLContext(Map.of("roles", List.of("CONSORTIUM_ADMIN"), "userName", "central-office",
				GraphQLAudit.ISSUER, "https://login.northfield.example.org/realms/staff",
				GraphQLAudit.SUBJECT, "subject-of-central-office", AGENCY_CODES, List.of()))
			.build());

		assertThat(result.getErrors().toString(), result.getErrors().isEmpty(), is(true));
		assertThat(sql.column("""
			select actor_issuer || ' / ' || actor_subject || ' / ' || last_edited_by from data_change_log
			where entity_id = $1 and action_info = 'UPDATE'""", String.class, account),
			is(List.of("https://login.northfield.example.org/realms/staff / subject-of-central-office / central-office")));
	}
}
