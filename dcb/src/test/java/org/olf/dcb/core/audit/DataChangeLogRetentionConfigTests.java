package org.olf.dcb.core.audit;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.is;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Duration;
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
	void aRetentionShorterThanTheUndoWindowIsRaisedToIt() {
		final var context = contextWith(Map.of(DataChangeLogRetentionConfig.RETENTION, "10d"));

		try {
			context.start();

			assertThat(context.getBean(DataChangeLogRetentionJob.class).retention(), is(Duration.ofDays(30)));
		} finally {
			close(context);
		}
	}

	@Test
	void aRetentionAtLeastTheUndoWindowIsKept() {
		final var context = contextWith(Map.of(DataChangeLogRetentionConfig.RETENTION, "730d"));

		try {
			context.start();

			assertThat(context.getBean(DataChangeLogRetentionJob.class).retention(), is(Duration.ofDays(730)));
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

	private static void close(ApplicationContext context) {
		if (context.isRunning()) {
			context.close();
		}
	}
}
