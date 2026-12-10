package org.olf.dcb.core.interaction;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.is;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class HostLmsSecretsTests {
	@ParameterizedTest
	@ValueSource(strings = {"key", "secret", "apikey", "access-key", "client_secret",
		"staff-password", "ncip-checkin-token", "virtual-patron-pin", "pass"})
	void everyCredentialTheAdaptersReadIsASecret(String setting) {
		assertThat(HostLmsSecrets.isSecret(setting), is(true));
	}

	@ParameterizedTest
	@ValueSource(strings = {"base-url", "access-id", "staff-username", "client_id", "domain-id",
		"token-cache-ttl-seconds", "default-agency-code", "shared-system", "page-size",
		"logon-branch-id", "virtual-patron-barcode-prefix", "ingest", "login", "patron-search-tag",
		"pickup-circ-desk", "shelving-scheme-id", "item-policy"})
	void noOtherSettingTheAdaptersReadIsASecret(String setting) {
		assertThat(HostLmsSecrets.isSecret(setting), is(false));
	}

	@Test
	void noNameIsNotASecret() {
		assertThat(HostLmsSecrets.isSecret(null), is(false));
	}
}
