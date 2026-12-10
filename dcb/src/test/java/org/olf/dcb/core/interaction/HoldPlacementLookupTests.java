package org.olf.dcb.core.interaction;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.is;
import static org.hamcrest.Matchers.sameInstance;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.olf.dcb.core.interaction.UnexpectedHttpResponseProblem.hasUnknownOutcome;

import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.Test;
import org.zalando.problem.ThrowableProblem;

import io.micronaut.http.client.exceptions.ReadTimeoutException;
import reactor.core.publisher.Mono;

class HoldPlacementLookupTests {
	private static final LocalRequest FOUND = LocalRequest.builder().localId("4501").build();

	@Test
	void aHoldFoundAfterATimeoutIsThePlacement() {
		final var result = HoldPlacementLookup.lookAfterUnknownOutcome(timesOut(), Mono.just(FOUND), "lms").block();

		assertThat(result, sameInstance(FOUND));
	}

	@Test
	void noHoldFoundAfterATimeoutIsADefiniteFailure() {
		final var error = assertThrows(ThrowableProblem.class,
			() -> HoldPlacementLookup.lookAfterUnknownOutcome(timesOut(), Mono.empty(), "lms").block());

		assertThat(error.getTitle(), is(HoldPlacementLookup.NOT_PLACED_TITLE));
		assertThat("the lender's hold may now be cancelled", hasUnknownOutcome(error), is(false));
	}

	@Test
	void aLookThatFailsLeavesTheOutcomeUnknown() {
		final var error = assertThrows(RuntimeException.class, () -> HoldPlacementLookup.lookAfterUnknownOutcome(
			timesOut(), Mono.error(new IllegalStateException("no answer either")), "lms").block());

		assertThat(hasUnknownOutcome(error), is(true));
	}

	@Test
	void aRefusalIsNotLookedFor() {
		final var looks = new AtomicInteger();
		final var refusal = new IllegalStateException("Hold refused");

		final var error = assertThrows(IllegalStateException.class, () -> HoldPlacementLookup.lookAfterUnknownOutcome(
			Mono.error(refusal), Mono.fromSupplier(() -> { looks.incrementAndGet(); return FOUND; }), "lms").block());

		assertThat(error, sameInstance(refusal));
		assertThat(looks.get(), is(0));
	}

	private static Mono<LocalRequest> timesOut() {
		return Mono.error(ReadTimeoutException.TIMEOUT_EXCEPTION);
	}
}
