package org.olf.dcb.core.audit;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.is;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.olf.dcb.core.interaction.HostLmsSecrets;
import org.olf.dcb.test.DcbTest;
import org.olf.dcb.test.TransactionSql;

import jakarta.inject.Inject;

/**
 * The trigger's credential rule, audit_is_secret_key, says what HostLmsSecrets.isSecret says
 * for every setting name the adapters read, so the log hides what the API hides.
 */
@DcbTest
class DataChangeLogSecretRuleTests {
	@Inject
	TransactionSql sql;

	@ParameterizedTest
	@ValueSource(strings = {"key", "secret", "apikey", "access-key", "client_secret", "staff-password",
		"ncip-checkin-token", "virtual-patron-pin", "pass", "PIN", "Client_Secret", "base-url", "access-id",
		"staff-username", "client_id", "domain-id", "token-cache-ttl-seconds", "default-agency-code",
		"shared-system", "page-size", "logon-branch-id", "virtual-patron-barcode-prefix", "ingest", "login",
		"patron-search-tag", "pickup-circ-desk", "shelving-scheme-id", "item-policy", "keyword-index",
		"passage", "spin"})
	void theTriggerAndTheApiAgreeOnWhatIsACredential(String setting) {
		final var trigger = sql.column("select audit_is_secret_key($1)", Boolean.class, setting).get(0);

		assertThat(setting, trigger, is(HostLmsSecrets.isSecret(setting)));
	}
}
