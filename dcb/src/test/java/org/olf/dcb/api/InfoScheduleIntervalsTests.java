package org.olf.dcb.api;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.is;

import java.util.Map;

import org.junit.jupiter.api.Test;
import org.olf.dcb.test.DcbTest;

import io.micronaut.core.type.Argument;
import io.micronaut.http.HttpRequest;
import io.micronaut.http.client.HttpClient;
import io.micronaut.http.client.annotation.Client;
import jakarta.inject.Inject;

/** {@code /info} reports how often the harvest and ingest jobs actually run. */
@DcbTest
class InfoScheduleIntervalsTests {
	@Inject
	@Client("/")
	private HttpClient client;

	@Test
	void reportsTheIntervalsTheJobsAreScheduledWith() {
		final var info = client.toBlocking().retrieve(HttpRequest.GET("/info"),
			Argument.mapOf(String.class, Object.class));

		assertThat(info.get("harvest"), is((Object) Map.of("interval", "2m")));
		assertThat(info.get("ingest"), is((Object) Map.of("interval", "2m")));
	}
}
