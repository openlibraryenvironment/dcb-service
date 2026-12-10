package org.olf.dcb.security;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.is;
import static org.hamcrest.Matchers.not;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;

import io.micronaut.http.exceptions.HttpStatusException;
import io.micronaut.security.authentication.Authentication;

class StaffCallerKeyTests {
	private static final String SUBJECT = "8f14e45f-ce0a-4c1e-9e0f-1a2b3c4d5e6f";

	private final StaffCallerKey callerKey = new StaffCallerKey();

	@Test
	void theSamePersonHasTheSameKeyWhateverTheirUsername() {
		assertThat(callerKey.of(signIn("alice.smith", "https://idp-one.test.invalid", SUBJECT)),
			is(callerKey.of(signIn("alice.jones", "https://idp-one.test.invalid", SUBJECT))));
	}

	@Test
	void theSameSubjectFromAnotherIssuerIsSomeoneElse() {
		assertThat(callerKey.of(signIn("alice", "https://idp-one.test.invalid", SUBJECT)),
			is(not(callerKey.of(signIn("alice", "https://idp-two.test.invalid", SUBJECT)))));
	}

	@Test
	void theKeyDoesNotCarryTheSubject() {
		assertThat(callerKey.of(signIn("alice", "https://idp-one.test.invalid", SUBJECT)), not(containsString(SUBJECT)));
	}

	@Test
	void anotherInstanceKeysTheSamePersonDifferently() {
		final var alice = signIn("alice", "https://idp-one.test.invalid", SUBJECT);

		assertThat(callerKey.of(alice), is(not(new StaffCallerKey().of(alice))));
	}

	@Test
	void aSignInWithoutASubjectIsRefusedRatherThanKeyedOnTheUsername() {
		final var noSubject = Authentication.build("alice", List.of("ADMIN"), Map.of("iss", "https://idp-one.test.invalid"));

		final var refusal = assertThrows(HttpStatusException.class, () -> callerKey.of(noSubject));

		assertThat(refusal.getStatus().getCode(), is(403));
	}

	private static Authentication signIn(String username, String issuer, String subject) {
		return Authentication.build(username, List.of("ADMIN"), Map.of("iss", issuer, "sub", subject));
	}
}
