package org.olf.dcb.core.api;

import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.SecureRandom;
import java.time.Duration;
import java.util.Base64;
import java.util.Locale;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import com.github.benmanes.caffeine.cache.Ticker;

import io.micrometer.core.instrument.MeterRegistry;
import jakarta.inject.Inject;
import jakarta.inject.Singleton;

/**
 * Refused sign-ins for one patron at one agency, counted on each DCB instance. Once a patron has
 * {@value #MAX_REFUSALS} refusals, each within {@link #LOCKOUT} of the one before, they are answered as
 * a wrong credential without asking the library system until {@link #LOCKOUT} has passed since the
 * last refusal. Counted by an HMAC of the agency and the principal, never the principal itself.
 */
@Singleton
public class PatronSignInAttempts {
	static final int MAX_REFUSALS = 10;
	static final Duration LOCKOUT = Duration.ofMinutes(15);
	static final long MAX_PATRONS = 100_000;
	static final String METRIC = "dcb.patron.auth.locked_out";
	private static final String ALGORITHM = "HmacSHA256";

	// Never stored or compared across instances, so a key made at startup is enough
	private final SecretKeySpec key = new SecretKeySpec(randomBytes(), ALGORITHM);

	// Each refusal is a write, so a count lapses LOCKOUT after its last refusal.
	// A spray of more than MAX_PATRONS principals can evict a count, which then starts again
	private final Cache<String, Integer> refusals;

	private final MeterRegistry meterRegistry;

	@Inject
	public PatronSignInAttempts(MeterRegistry meterRegistry) {
		this(meterRegistry, Ticker.systemTicker());
	}

	PatronSignInAttempts(MeterRegistry meterRegistry, Ticker ticker) {
		this.meterRegistry = meterRegistry;
		this.refusals = Caffeine.newBuilder()
			.maximumSize(MAX_PATRONS)
			.expireAfterWrite(LOCKOUT)
			.ticker(ticker)
			.build();
	}

	public boolean isLockedOut(String agencyCode, String principal) {
		final var count = refusals.getIfPresent(keyOf(agencyCode, principal));
		final var lockedOut = count != null && count >= MAX_REFUSALS;

		if (lockedOut) {
			meterRegistry.counter(METRIC).increment();
		}

		return lockedOut;
	}

	public void refused(String agencyCode, String principal) {
		refusals.asMap().merge(keyOf(agencyCode, principal), 1, Integer::sum);
	}

	private String keyOf(String agencyCode, String principal) {
		try {
			final var mac = Mac.getInstance(ALGORITHM);
			mac.init(key);

			return Base64.getUrlEncoder().withoutPadding().encodeToString(mac.doFinal(
				(agencyCode + "\n" + principal.trim().toLowerCase(Locale.ROOT)).getBytes(StandardCharsets.UTF_8)));
		} catch (GeneralSecurityException e) {
			throw new IllegalStateException(ALGORITHM + " is unavailable", e);
		}
	}

	private static byte[] randomBytes() {
		final var bytes = new byte[32];
		new SecureRandom().nextBytes(bytes);
		return bytes;
	}
}
