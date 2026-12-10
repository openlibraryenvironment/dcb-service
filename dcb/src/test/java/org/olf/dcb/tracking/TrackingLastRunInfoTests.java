package org.olf.dcb.tracking;

import static java.util.concurrent.TimeUnit.SECONDS;
import static org.awaitility.Awaitility.await;
import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.greaterThanOrEqualTo;

import java.util.Map;

import org.junit.jupiter.api.Test;
import org.olf.dcb.test.DcbTest;
import org.olf.dcb.test.PatronRequestsFixture;

import io.micrometer.core.instrument.MeterRegistry;
import io.micronaut.core.type.Argument;
import io.micronaut.http.HttpRequest;
import io.micronaut.http.client.HttpClient;
import io.micronaut.http.client.annotation.Client;
import jakarta.inject.Inject;

/** {@code /info} says when tracking last ran, so a stalled tracker no longer looks like a healthy one. */
@DcbTest
class TrackingLastRunInfoTests {
	@Inject
	@Client("/")
	private HttpClient client;
	@Inject
	private TrackingService trackingService;
	@Inject
	private MeterRegistry meterRegistry;
	@Inject
	private PatronRequestsFixture patronRequestsFixture;

	@Test
	void aFinishedRunIsReportedWithItsTimeAndTimed() {
		// Nothing to track, so the run touches no other class's requests
		patronRequestsFixture.deleteAll();

		trackingService.run();

		await().atMost(30, SECONDS).until(() -> trackingStatus().get("lastRunAt") != null);

		assertThat(meterRegistry.timer("tracking.run").count(), greaterThanOrEqualTo(1L));
	}

	@SuppressWarnings("unchecked")
	private Map<String, Object> trackingStatus() {
		final var info = client.toBlocking().retrieve(HttpRequest.GET("/info"),
			Argument.mapOf(String.class, Object.class));

		return (Map<String, Object>) info.get("trackingStatus");
	}
}
