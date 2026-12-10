package org.olf.dcb.core.api;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.is;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.util.List;
import java.util.Map;
import java.util.stream.IntStream;

import org.junit.jupiter.api.Test;
import org.olf.dcb.security.StaffCallerKey;

import io.micronaut.http.exceptions.HttpStatusException;
import io.micronaut.security.authentication.Authentication;
import reactor.core.publisher.Mono;

class StaffActionRateLimiterTests {
	private final StaffActionRateLimiter limiter = new StaffActionRateLimiter(new StaffCallerKey());

	@Test
	void refusesOneMemberOfStaffBeyondTheLimitButNotAnother() {
		final var busy = signIn("busy-0001");

		IntStream.range(0, StaffActionRateLimiter.PER_MINUTE)
			.forEach(i -> assertThat(limiter.limit(busy, () -> Mono.just("done")).block(), is("done")));

		final var refusal = assertThrows(HttpStatusException.class,
			() -> limiter.limit(busy, () -> Mono.just("done")).block());
		assertThat(refusal.getStatus().getCode(), is(429));

		assertThat(limiter.limit(signIn("quiet-0002"), () -> Mono.just("done")).block(), is("done"));
	}

	@Test
	void aRefusedActionIsNeverStarted() {
		final var busy = signIn("busy-0003");

		IntStream.range(0, StaffActionRateLimiter.PER_MINUTE).forEach(i -> limiter.limit(busy, Mono::empty).block());

		assertThrows(HttpStatusException.class, () -> limiter.limit(busy, () -> {
			throw new AssertionError("started an action over the limit");
		}).block());
	}

	private static Authentication signIn(String subject) {
		return Authentication.build("staff", List.of("ADMIN"), Map.of("iss", "https://idp.test.invalid", "sub", subject));
	}
}
