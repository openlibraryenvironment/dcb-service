package org.olf.dcb.security;

import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.SecureRandom;
import java.util.Base64;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

import io.micronaut.http.HttpStatus;
import io.micronaut.http.exceptions.HttpStatusException;
import io.micronaut.security.authentication.Authentication;
import jakarta.inject.Singleton;

/**
 * An opaque key per member of staff, for limits this instance keeps in its own memory:
 * {@code base64url(HMAC-SHA256(k, iss + "\n" + sub))}. {@code k} is random, made at startup and never
 * stored or shared, so a key means nothing to another instance or after a restart.
 */
@Singleton
public class StaffCallerKey {
	private static final String ALGORITHM = "HmacSHA256";

	private final SecretKeySpec key;

	public StaffCallerKey() {
		final var bytes = new byte[32];
		new SecureRandom().nextBytes(bytes);

		this.key = new SecretKeySpec(bytes, ALGORITHM);
	}

	/** Refuses a sign-in that names no issuer or no subject. */
	public String of(Authentication caller) {
		final var identity = StaffIdentity.of(caller)
			.orElseThrow(() -> new HttpStatusException(HttpStatus.FORBIDDEN,
				"This sign-in names no issuer or subject, so it cannot act on requests"));

		try {
			final var mac = Mac.getInstance(ALGORITHM);
			mac.init(key);

			return Base64.getUrlEncoder().withoutPadding()
				.encodeToString(mac.doFinal(identity.canonical().getBytes(StandardCharsets.UTF_8)));
		}
		catch (GeneralSecurityException e) {
			throw new IllegalStateException("Cannot derive a staff caller key", e);
		}
	}
}
