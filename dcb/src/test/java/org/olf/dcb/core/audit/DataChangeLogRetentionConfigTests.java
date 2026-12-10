package org.olf.dcb.core.audit;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Map;

import org.junit.jupiter.api.Test;
import org.olf.dcb.test.DcbTestContainerContextBuilder;

import io.micronaut.context.ApplicationContext;
import io.micronaut.context.env.Environment;

/** Retention is the consortium's choice: no default, and never shorter than the undo window. */
class DataChangeLogRetentionConfigTests {
	@Test
	void withNoRetentionNothingIsPurgedAutomatically() {
		final var context = contextWith(Map.of());

		try {
			context.start();

			assertFalse(context.containsBean(DataChangeLogRetentionConfig.class));
			assertFalse(context.containsBean(DataChangeLogRetentionJob.class));
		} finally {
			close(context);
		}
	}

	@Test
	void aRetentionSetsUpTheDailyPurge() {
		final var context = contextWith(Map.of(DataChangeLogRetentionConfig.RETENTION, "730d"));

		try {
			context.start();

			assertTrue(context.containsBean(DataChangeLogRetentionJob.class));
			context.getBean(DataChangeLogRetentionJob.class);
		} finally {
			close(context);
		}
	}

	@Test
	void aRetentionShorterThanTheUndoWindowStopsStartup() {
		final var context = contextWith(Map.of(DataChangeLogRetentionConfig.RETENTION, "10d"));

		try {
			final var failure = assertThrows(Throwable.class, context::start);

			assertThat(messages(failure), containsString("shorter than the 30 days"));
		} finally {
			close(context);
		}
	}

	private static ApplicationContext contextWith(Map<String, Object> settings) {
		return new DcbTestContainerContextBuilder()
			.environments(Environment.TEST)
			.properties(settings)
			.build();
	}

	private static String messages(Throwable failure) {
		final var messages = new StringBuilder();
		for (var cause = failure; cause != null; cause = cause.getCause()) {
			messages.append(cause.getMessage()).append(' ');
		}
		return messages.toString();
	}

	private static void close(ApplicationContext context) {
		if (context.isRunning()) {
			context.close();
		}
	}
}
