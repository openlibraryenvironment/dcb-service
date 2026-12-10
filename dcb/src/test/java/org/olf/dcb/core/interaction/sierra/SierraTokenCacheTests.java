package org.olf.dcb.core.interaction.sierra;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.is;
import static org.hamcrest.Matchers.nullValue;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.lang.ref.WeakReference;
import java.net.URI;
import java.time.Duration;
import java.time.Instant;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Supplier;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import reactor.core.publisher.Mono;
import reactor.core.publisher.Sinks;
import services.k_int.interaction.auth.AuthToken;

/**
 * The cache on its own, with no application context: what it shares, what it never reuses, when
 * a token lapses, and that it keeps nothing alive once nothing refers to it.
 */
class SierraTokenCacheTests {
	private static final SierraTokenCache.Key KEY = key("sierra-a", "key-a");

	// Fresh for each test: this project runs one test instance per class
	private AtomicLong nanos;
	private SierraTokenCache cache;
	private AtomicInteger logins;

	@BeforeEach
	void beforeEach() {
		nanos = new AtomicLong();
		cache = new SierraTokenCache(nanos::get);
		logins = new AtomicInteger();
	}

	@Test
	void aTokenIsReusedUntilItLapses() {
		final var first = cache.get(KEY, login("first")).block();
		final var again = cache.get(KEY, login("second")).block();

		assertThat(again.value(), is(first.value()));
		assertThat(logins.get(), is(1));

		// The token says it lives an hour; it is renewed a minute early
		nanos.addAndGet(Duration.ofMinutes(59).plusSeconds(1).toNanos());

		assertThat(cache.get(KEY, login("third")).block().value(), is("third"));
		assertThat(logins.get(), is(2));
	}

	@Test
	void callersWaitingOnOneLoginShareIt() {
		final var answer = Sinks.<AuthToken>one();
		final Supplier<Mono<AuthToken>> slowLogin = () -> {
			logins.incrementAndGet();
			return answer.asMono();
		};

		final var first = cache.get(KEY, slowLogin).toFuture();
		final var second = cache.get(KEY, slowLogin).toFuture();

		answer.tryEmitValue(token("shared"));

		assertThat(first.join().value(), is("shared"));
		assertThat(second.join().value(), is("shared"));
		assertThat(logins.get(), is(1));
	}

	@Test
	void aFailedLoginIsNotReused() {
		final Supplier<Mono<AuthToken>> failing = () -> {
			logins.incrementAndGet();
			return Mono.error(new IllegalStateException("Sierra refused the key"));
		};

		final var error = assertThrows(IllegalStateException.class, () -> cache.get(KEY, failing).block());

		assertThat(error.getMessage(), is("Sierra refused the key"));
		assertThat(cache.get(KEY, login("after the failure")).block().value(), is("after the failure"));
		assertThat(logins.get(), is(2));
	}

	@Test
	void aLoginThatFailsLaterIsNotReusedByACallerTryingAgainAtOnce() {
		// The failure arrives after the login was cached, as a Sierra answer does, and the caller
		// tries again the moment it sees it, before Caffeine has dropped the entry
		final var answer = Sinks.<AuthToken>one();
		final var first = cache.get(KEY, () -> {
			logins.incrementAndGet();
			return answer.asMono();
		});

		final var retried = new java.util.concurrent.atomic.AtomicReference<AuthToken>();
		first.subscribe(token -> { }, error -> retried.set(cache.get(KEY, login("second attempt")).block()));

		answer.tryEmitError(new IllegalStateException("Sierra refused the key"));

		assertThat(retried.get().value(), is("second attempt"));
		assertThat(logins.get(), is(2));
	}

	@Test
	void aLoginThatAnswersNothingIsNotReused() {
		final Supplier<Mono<AuthToken>> empty = () -> {
			logins.incrementAndGet();
			return Mono.empty();
		};

		assertThat(cache.get(KEY, empty).block(), is(nullValue()));
		assertThat(cache.get(KEY, login("after nothing")).block().value(), is("after nothing"));
		assertThat(logins.get(), is(2));
	}

	@Test
	void aRefusedTokenIsReplacedByTheNextLogin() {
		cache.get(KEY, login("refused")).block();

		cache.invalidate(KEY);

		assertThat(cache.get(KEY, login("replacement")).block().value(), is("replacement"));
		assertThat(logins.get(), is(2));
	}

	@Test
	void changedCredentialsDoNotShareTheOldToken() {
		cache.get(KEY, login("old key")).block();

		assertThat(cache.get(key("sierra-a", "key-b"), login("new key")).block().value(), is("new key"));
		assertThat(logins.get(), is(2));
	}

	@Test
	void nothingTheLoginHoldsIsKeptAliveOnceTheCacheIsGone() throws InterruptedException {
		// Stands in for the Sierra client the login belongs to, and the HttpClient and application
		// context it holds. A shared scheduler's timer once kept it for the token's lifetime
		Object client = new byte[8 * 1024 * 1024];
		final var clientRef = new WeakReference<>(client);

		SierraTokenCache shortLived = new SierraTokenCache();
		shortLived.get(KEY, loginHolding(client)).block();

		client = null;
		shortLived = null;

		for (int attempt = 0; attempt < 50 && clientRef.get() != null; attempt++) {
			System.gc();
			Thread.sleep(50);
		}

		assertThat("the login's client is still reachable", clientRef.get(), is(nullValue()));
	}

	private Supplier<Mono<AuthToken>> login(String value) {
		return () -> {
			logins.incrementAndGet();
			return Mono.just(token(value));
		};
	}

	private static Supplier<Mono<AuthToken>> loginHolding(Object client) {
		return () -> Mono.fromCallable(() -> {
			// The login uses its client, as HostLmsSierraApiClient.acquireAccessToken does
			client.hashCode();
			return token("held");
		});
	}

	private static AuthToken token(String value) {
		return new AuthToken(value, "Bearer", Instant.now().plus(Duration.ofHours(1)));
	}

	private static SierraTokenCache.Key key(String hostLmsCode, String clientKey) {
		return SierraTokenCache.Key.of(hostLmsCode, URI.create("https://" + hostLmsCode + ".example.org"),
			clientKey, "secret");
	}
}
