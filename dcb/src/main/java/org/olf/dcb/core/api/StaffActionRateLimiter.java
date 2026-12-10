package org.olf.dcb.core.api;

import java.time.Duration;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Supplier;

import org.olf.dcb.security.StaffCallerKey;

import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;

import io.micronaut.http.HttpStatus;
import io.micronaut.http.exceptions.HttpStatusException;
import io.micronaut.security.authentication.Authentication;
import jakarta.inject.Singleton;
import reactor.core.publisher.Mono;

/**
 * Staff actions on requests that call member libraries' systems, counted per member of staff in
 * one-minute windows that open at their first action, on each DCB instance.
 */
@Singleton
public class StaffActionRateLimiter {
	public static final int PER_MINUTE = 30;
	static final Duration WINDOW = Duration.ofMinutes(1);

	private final StaffCallerKey callerKey;

	// Keyed by an opaque per-instance key per member of staff; at most one entry per person acting this minute
	private final Cache<String, AtomicInteger> windows = Caffeine.newBuilder()
		.maximumSize(10_000)
		.expireAfterWrite(WINDOW)
		.build();

	public StaffActionRateLimiter(StaffCallerKey callerKey) {
		this.callerKey = callerKey;
	}

	public <T> Mono<T> limit(Authentication caller, Supplier<Mono<T>> action) {
		return Mono.defer(() -> windows.get(callerKey.of(caller), key -> new AtomicInteger()).incrementAndGet() <= PER_MINUTE
			? action.get()
			: Mono.error(new HttpStatusException(HttpStatus.TOO_MANY_REQUESTS,
				"Too many actions in a minute; try again shortly")));
	}
}
