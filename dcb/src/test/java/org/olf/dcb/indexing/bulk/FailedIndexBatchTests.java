package org.olf.dcb.indexing.bulk;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.contains;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.empty;
import static org.hamcrest.Matchers.is;

import java.util.concurrent.atomic.AtomicBoolean;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.slf4j.LoggerFactory;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import io.micronaut.retry.exception.CircuitOpenException;

/** A batch the index refused is left unindexed until the nightly sweep, so it has to leave a trace. */
@TestInstance(TestInstance.Lifecycle.PER_METHOD)
class FailedIndexBatchTests {
	private final Logger logger = (Logger) LoggerFactory.getLogger(BulkSharedIndexService.class);
	private final ListAppender<ILoggingEvent> captured = new ListAppender<>();
	private final AtomicBoolean circuitOpened = new AtomicBoolean();

	@BeforeEach
	void beforeEach() {
		captured.start();
		logger.addAppender(captured);
	}

	@AfterEach
	void afterEach() {
		logger.detachAppender(captured);
	}

	@Test
	void aFailedBatchIsLoggedAsAWarning() {
		BulkSharedIndexService.afterFailedBatch(new IllegalStateException("mapping refused"), 12,
			() -> circuitOpened.set(true)).block();

		assertThat(warnings(), contains(containsString("Index batch of 12 cluster(s) failed")));
		assertThat(circuitOpened.get(), is(false));
	}

	@Test
	void anOpenCircuitIsFlaggedWithoutAWarning() {
		BulkSharedIndexService.afterFailedBatch(new CircuitOpenException("open"), 12,
			() -> circuitOpened.set(true)).block();

		assertThat(warnings(), is(empty()));
		assertThat(circuitOpened.get(), is(true));
	}

	private java.util.List<String> warnings() {
		return captured.list.stream()
			.filter(event -> event.getLevel() == Level.WARN)
			.map(ILoggingEvent::getFormattedMessage)
			.toList();
	}
}
