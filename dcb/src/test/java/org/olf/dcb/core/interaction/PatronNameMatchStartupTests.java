package org.olf.dcb.core.interaction;

import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Map;

import org.junit.jupiter.api.Test;
import org.olf.dcb.test.DcbTestContainerContextBuilder;

import io.micronaut.context.ApplicationContext;
import io.micronaut.context.env.Environment;

/** A name-match setting DCB does not know stops the application starting, rather than leaving the default on. */
class PatronNameMatchStartupTests {
	@Test
	void anUnknownNameMatchStopsTheApplicationStarting() {
		final var context = new DcbTestContainerContextBuilder()
			.environments(Environment.TEST)
			.properties(Map.of("dcb.patron-auth.name-match", "SOMETIMES"))
			.build();

		try {
			final var failure = assertThrows(Throwable.class, context::start,
				"the application started with an unknown name-match setting");

			assertTrue(causeChainMentions(failure, "dcb.patron-auth.name-match"),
				"startup failed, but not because of the name-match setting: " + failure);
		} finally {
			close(context);
		}
	}

	private static void close(ApplicationContext context) {
		if (context.isRunning()) {
			context.close();
		}
	}

	private static boolean causeChainMentions(Throwable failure, String text) {
		for (var cause = failure; cause != null; cause = cause.getCause()) {
			if (cause.getMessage() != null && cause.getMessage().contains(text)) {
				return true;
			}
		}

		return false;
	}
}
