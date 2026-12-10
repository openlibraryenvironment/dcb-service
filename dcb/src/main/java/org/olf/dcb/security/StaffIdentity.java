package org.olf.dcb.security;

import java.util.Optional;

import io.micronaut.core.annotation.Nullable;
import io.micronaut.security.authentication.Authentication;

/**
 * Who a member of staff is, whichever identity provider signed them in. OIDC makes a subject unique
 * only within its issuer, so the pair is the identity; a username is neither unique across providers
 * nor fixed.
 */
public record StaffIdentity(String issuer, String subject) {
	private static final String ISSUER_CLAIM = "iss";
	private static final String SUBJECT_CLAIM = "sub";

	/** Empty when the sign-in names no issuer or no subject. */
	public static Optional<StaffIdentity> of(@Nullable Authentication authentication) {
		if (authentication == null) {
			return Optional.empty();
		}

		final var attributes = authentication.getAttributes();

		return text(attributes.get(ISSUER_CLAIM))
			.flatMap(issuer -> text(attributes.get(SUBJECT_CLAIM)).map(subject -> new StaffIdentity(issuer, subject)));
	}

	/** One string per identity, for keying. A newline cannot occur in an issuer URL. */
	public String canonical() {
		return issuer + "\n" + subject;
	}

	private static Optional<String> text(@Nullable Object value) {
		return value instanceof String text && !text.isBlank() ? Optional.of(text) : Optional.empty();
	}
}
