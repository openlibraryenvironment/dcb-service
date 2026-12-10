package org.olf.dcb.core.interaction.sierra;

import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.time.Instant;
import java.util.HexFormat;
import java.util.Objects;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Supplier;

import com.github.benmanes.caffeine.cache.AsyncCache;
import com.github.benmanes.caffeine.cache.Caffeine;
import com.github.benmanes.caffeine.cache.Expiry;
import com.github.benmanes.caffeine.cache.Ticker;

import jakarta.inject.Inject;
import jakarta.inject.Singleton;
import reactor.core.publisher.Mono;
import services.k_int.interaction.auth.AuthToken;

/**
 * One Sierra API token per Host LMS, shared by every client built for it.
 * <p>
 * A Sierra client is built per HostLmsService.getClientFor call, so a token held on the client
 * meant a login for nearly every call. Concurrent callers share one login in flight, and a
 * failed or empty login is never reused.
 * <p>
 * A token is held for the server and the credentials that obtained it, not just the Host LMS code.
 * A changed key, secret or base-url takes effect on the next client built for the Host LMS: the
 * old token is never sent to a new server, and a renewal never logs in with a revoked key.
 * <p>
 * Only the token is held, and only here. A token's expiry is worked out when the cache is used,
 * never by a timer on a shared scheduler: such a timer kept the login, and with it the client and
 * whatever that client holds, reachable for the token's lifetime after everything else had let
 * go of them. Across a test suite's application contexts that pinned every context that logged
 * in to Sierra until the suite ended.
 */
@Singleton
class SierraTokenCache {
	// Renewing a minute early keeps a request in flight from carrying a token that lapses on the way
	private static final Duration RENEW_BEFORE_EXPIRY = Duration.ofSeconds(60);

	// A token Sierra says lives for less than the renewal margin is still reused this long,
	// though never past its stated expiry, rather than costing a login per call
	private static final Duration MIN_REUSE = Duration.ofSeconds(10);

	// Bounds how long a credential is held, whatever lifetime Sierra states
	private static final Duration MAX_REUSE = Duration.ofHours(1);

	// One entry per Host LMS: the scale constant is 500 member libraries
	private static final int MAX_HOST_LMS = 500;

	private final AsyncCache<Key, AuthToken> tokens;

	@Inject
	SierraTokenCache() {
		this(Ticker.systemTicker());
	}

	// A test passes a ticker it moves on, to expire a token without waiting for it
	SierraTokenCache(Ticker ticker) {
		this.tokens = Caffeine.newBuilder()
			.maximumSize(MAX_HOST_LMS)
			.expireAfter(new TokenExpiry())
			.ticker(ticker)
			// Housekeeping runs on the caller's thread: nothing shared outside this cache holds an entry
			.executor(Runnable::run)
			.buildAsync();
	}

	/**
	 * Which token a client may use: the Host LMS, the server it talks to, and a digest of the
	 * credentials, so a secret is not kept here after it is changed.
	 */
	record Key(String hostLmsCode, URI rootUri, String credentialsDigest) {
		static Key of(String hostLmsCode, URI rootUri, String clientKey, String clientSecret) {
			return new Key(hostLmsCode, rootUri, digest(clientKey, clientSecret));
		}

		private static String digest(String clientKey, String clientSecret) {
			try {
				final var sha256 = MessageDigest.getInstance("SHA-256");
				sha256.update(Objects.toString(clientKey, "").getBytes(StandardCharsets.UTF_8));
				// A separator, so key "ab" + secret "c" differs from key "a" + secret "bc"
				sha256.update((byte) 0);
				sha256.update(Objects.toString(clientSecret, "").getBytes(StandardCharsets.UTF_8));

				return HexFormat.of().formatHex(sha256.digest());
			}
			catch (NoSuchAlgorithmException e) {
				throw new IllegalStateException("Every Java runtime provides SHA-256", e);
			}
		}
	}

	/**
	 * @param login the token request, made only when no unexpired token is held for the key
	 */
	Mono<AuthToken> get(Key key, Supplier<Mono<AuthToken>> login) {
		// Concurrent callers share the login in flight; one caller cancelling does not cancel it for
		// the others
		return Mono.defer(() -> Mono.fromFuture(tokenFor(key, login), true));
	}

	/**
	 * Caffeine drops an entry whose login failed or answered nothing, but in a callback that can run
	 * after the caller has seen the failure: a caller trying again at once would be handed the same
	 * failed login. An earlier caller's entry found like that is removed here, only if it is still
	 * that entry, and the login made again, so neither a failed nor an empty login is ever reused.
	 */
	private CompletableFuture<AuthToken> tokenFor(Key key, Supplier<Mono<AuthToken>> login) {
		final var loggedInNow = new AtomicBoolean();
		final var held = tokens.get(key, (k, executor) -> {
			loggedInNow.set(true);
			return login.get().toFuture();
		});

		// This caller's own login is its answer, failed or not: only an earlier caller's is retried
		if (loggedInNow.get() || !answeredWithoutAToken(held)) {
			return held;
		}

		tokens.asMap().remove(key, held);

		return tokens.get(key, (k, executor) -> login.get().toFuture());
	}

	private static boolean answeredWithoutAToken(CompletableFuture<AuthToken> login) {
		return login.isDone() && (login.isCompletedExceptionally() || login.getNow(null) == null);
	}

	/** Called when Sierra refuses a token, so the next caller logs in again. */
	void invalidate(Key key) {
		tokens.synchronous().invalidate(key);
	}

	// A login in flight does not expire; once answered, the token is kept as reuseFor says
	private static final class TokenExpiry implements Expiry<Key, AuthToken> {
		@Override
		public long expireAfterCreate(Key key, AuthToken token, long currentTime) {
			return reuseFor(token, Instant.now()).toNanos();
		}

		@Override
		public long expireAfterUpdate(Key key, AuthToken token, long currentTime, long currentDuration) {
			return reuseFor(token, Instant.now()).toNanos();
		}

		@Override
		public long expireAfterRead(Key key, AuthToken token, long currentTime, long currentDuration) {
			return currentDuration;
		}
	}

	static Duration reuseFor(AuthToken token, Instant now) {
		final var remaining = Duration.between(now, token.expires());

		if (!remaining.isPositive()) {
			return Duration.ZERO;
		}

		final var renewEarly = remaining.minus(RENEW_BEFORE_EXPIRY);
		final var clamped = max(MIN_REUSE, min(renewEarly, MAX_REUSE));

		return min(clamped, remaining);
	}

	private static Duration min(Duration a, Duration b) {
		return a.compareTo(b) <= 0 ? a : b;
	}

	private static Duration max(Duration a, Duration b) {
		return a.compareTo(b) >= 0 ? a : b;
	}
}
