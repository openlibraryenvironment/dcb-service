package org.olf.dcb.core.audit;

import java.time.Duration;
import java.util.List;
import java.util.Map;

import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import com.github.benmanes.caffeine.cache.Ticker;

import io.micronaut.context.annotation.Context;
import io.micronaut.context.annotation.Property;
import io.micronaut.core.annotation.Nullable;
import io.micronaut.security.authentication.Authentication;
import jakarta.inject.Inject;
import lombok.extern.slf4j.Slf4j;

/**
 * What the data change log calls the person who made a change, whichever identity provider
 * signed them in. Who they are is always the verified token's issuer and subject; this decides
 * only the display name, from the first of {@value #CLAIMS} that is a non-blank string, and
 * otherwise the subject. It plays no part in authentication, roles or access.
 * <p>
 * Micronaut's own name ({@code micronaut.security.token.name-key}) falls back to the opaque
 * subject on any provider whose access token lacks that one claim, which is why it is not used.
 */
@Slf4j
@Context
public class ActorNameResolver {
	public static final String CLAIMS = "dcb.audit.actor-name-claims";
	static final List<String> DEFAULT_CLAIMS = List.of("preferred_username");

	private static final String ISSUER = "iss";
	private static final String SUBJECT = "sub";
	private static final String NO_ISSUER = "(no issuer)";
	private static final Duration WARN_INTERVAL = Duration.ofHours(1);
	// Keyed by issuer, which comes only from a verified token: a handful per deployment
	private static final int MAX_ISSUERS = 100;

	private final List<String> claims;
	private final Cache<String, Boolean> warned;

	@Inject
	public ActorNameResolver(@Property(name = CLAIMS) @Nullable List<String> claims) {
		this(claims, Ticker.systemTicker());
	}

	ActorNameResolver(@Nullable List<String> claims, Ticker ticker) {
		final var listed = claims == null
			? List.<String>of()
			: claims.stream().filter(claim -> claim != null && !claim.isBlank()).toList();

		if (claims != null && listed.size() != claims.size()) {
			log.warn("{} has blank entries, which are ignored", CLAIMS);
		}

		this.claims = listed.isEmpty() ? DEFAULT_CLAIMS : listed;

		log.info("The data change log names a person from the first present of {}, otherwise the subject", this.claims);
		this.warned = Caffeine.newBuilder()
			.maximumSize(MAX_ISSUERS)
			.expireAfterWrite(WARN_INTERVAL)
			.ticker(ticker)
			.build();
	}

	/** The person a request was authenticated as, or the named process when there is none. */
	public AuditContext contextOf(@Nullable Authentication authentication, String otherwise) {
		if (authentication == null) {
			return AuditContext.system(otherwise);
		}

		final var attributes = authentication.getAttributes();

		return AuditContext.person(text(attributes.get(ISSUER)), text(attributes.get(SUBJECT)), nameOf(authentication));
	}

	/** Null only when there is no authentication. */
	public @Nullable String nameOf(@Nullable Authentication authentication) {
		if (authentication == null) {
			return null;
		}

		final var attributes = authentication.getAttributes();

		for (var claim : claims) {
			final var value = text(attributes.get(claim));

			if (value != null) {
				return value;
			}
		}

		warnOncePerIssuer(attributes);

		final var subject = text(attributes.get(SUBJECT));

		// No subject means the name-key claim carried this authentication, so it is never null
		return subject != null ? subject : authentication.getName();
	}

	private void warnOncePerIssuer(Map<String, Object> attributes) {
		final var issuer = text(attributes.get(ISSUER));
		final var key = issuer != null ? issuer : NO_ISSUER;

		if (warned.asMap().putIfAbsent(key, Boolean.TRUE) == null) {
			log.warn("A token from issuer {} carries none of {} ({}), so the data change log names its subject; "
				+ "repeated at most once an hour for this issuer", key, claims, CLAIMS);
		}
	}

	private static @Nullable String text(@Nullable Object value) {
		return value instanceof String text && !text.isBlank() ? text : null;
	}
}
