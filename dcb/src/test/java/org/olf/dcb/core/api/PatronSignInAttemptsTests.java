package org.olf.dcb.core.api;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.is;

import java.time.Duration;
import java.util.concurrent.atomic.AtomicLong;

import org.junit.jupiter.api.Test;

import io.micrometer.core.instrument.simple.SimpleMeterRegistry;

class PatronSignInAttemptsTests {
	@Test
	void aPatronIsLockedOutAfterTenRefusalsUntilFifteenMinutesAfterTheLast() {
		final var now = new AtomicLong();
		final var meterRegistry = new SimpleMeterRegistry();
		final var attempts = new PatronSignInAttempts(meterRegistry, now::get);

		for (var refusal = 0; refusal < PatronSignInAttempts.MAX_REFUSALS; refusal++) {
			assertThat(attempts.isLockedOut("NORTHFIELD", "barcode-4401"), is(false));
			attempts.refused("NORTHFIELD", "barcode-4401");
			now.addAndGet(Duration.ofMinutes(1).toNanos());
		}

		assertThat(attempts.isLockedOut("NORTHFIELD", "barcode-4401"), is(true));
		assertThat("the same patron, typed differently", attempts.isLockedOut("NORTHFIELD", " BARCODE-4401 "), is(true));
		assertThat("another patron", attempts.isLockedOut("NORTHFIELD", "barcode-4402"), is(false));
		assertThat("the same barcode at another library", attempts.isLockedOut("WESTBROOK", "barcode-4401"), is(false));
		assertThat(meterRegistry.counter(PatronSignInAttempts.METRIC).count(), is(2.0));

		now.addAndGet(PatronSignInAttempts.LOCKOUT.minusMinutes(2).toNanos());
		assertThat(attempts.isLockedOut("NORTHFIELD", "barcode-4401"), is(true));

		now.addAndGet(Duration.ofMinutes(1).plusSeconds(1).toNanos());
		assertThat(attempts.isLockedOut("NORTHFIELD", "barcode-4401"), is(false));
	}
}
