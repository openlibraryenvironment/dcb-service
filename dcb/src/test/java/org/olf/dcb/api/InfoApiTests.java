package org.olf.dcb.api;

import static java.util.UUID.randomUUID;
import static java.util.concurrent.TimeUnit.SECONDS;
import static org.awaitility.Awaitility.await;
import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.greaterThanOrEqualTo;
import static org.hamcrest.Matchers.instanceOf;
import static org.hamcrest.Matchers.is;
import static org.hamcrest.Matchers.notNullValue;
import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.TestInstance.Lifecycle.PER_CLASS;

import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.olf.dcb.coordination.FederatedLockService;
import org.olf.dcb.core.interaction.koha.KohaHostLmsClient;
import org.olf.dcb.core.interaction.koha.KohaOaiPmhIngestSource;
import org.olf.dcb.stats.StatsService;
import org.olf.dcb.test.DcbTest;
import org.olf.dcb.test.HostLmsFixture;
import org.olf.dcb.test.PatronRequestsFixture;
import org.olf.dcb.tracking.TrackingService;

import io.micrometer.core.instrument.MeterRegistry;
import io.micronaut.core.type.Argument;
import io.micronaut.http.HttpRequest;
import io.micronaut.http.client.HttpClient;
import io.micronaut.http.client.annotation.Client;
import jakarta.inject.Inject;
import jakarta.inject.Named;

/**
 * The keys DCB adds to {@code /info}, which DCB Admin and operators read. The endpoint itself, and
 * that it is anonymous, are Micronaut's and DCB's configuration, not tested here.
 */
@DcbTest
@TestInstance(PER_CLASS)
class InfoApiTests {
	@Inject
	@Client("/")
	private HttpClient client;
	@Inject
	private HostLmsFixture hostLmsFixture;
	@Inject
	private TrackingService trackingService;
	@Inject
	private MeterRegistry meterRegistry;
	@Inject
	private PatronRequestsFixture patronRequestsFixture;
	@Inject
	private StatsService statsService;
	@Inject
	private FederatedLockService lockService;
	@Inject
	@Named("hazelcast")
	private FederatedLockService hazelcastLockService;

	@AfterEach
	void afterEach() {
		hostLmsFixture.deleteAll();
	}

	/**
	 * DCB Admin's brand image field reads this to decide whether to offer an upload control: with
	 * {@code dcb.branding.assets.store=none} the upload routes are absent, and an upload would only
	 * ever fail with a 404 that carries no message. A key nobody asserts is a key somebody renames.
	 */
	@Test
	void infoReportsTheBrandAssetStoreAndTheCurrentNodeRoster() {
		assertSame(hazelcastLockService, lockService);
		statsService.run();
		var response = info();

		assertThat(dcbSection(response, "branding", "assets", "store"), is("database"));
		assertThat(response.get("dcbNodes"), instanceOf(Map.class));
		var nodes = (Map<?, ?>) response.get("dcbNodes");
		assertThat(nodes.size(), is(1));
		var node = nodes.entrySet().iterator().next();
		assertDoesNotThrow(() -> UUID.fromString((String) node.getKey()));
		assertThat(node.getValue(), instanceOf(Map.class));
		var fields = (Map<?, ?>) node.getValue();
		assertThat(fields.get("name"), instanceOf(String.class));
		assertThat(fields.get("nodeStart"), instanceOf(String.class));
		assertThat(fields.get("scheduledTasks"), instanceOf(String.class));
		assertDoesNotThrow(() -> Long.parseLong((String) fields.get("lastHeartbeat")));
	}

	/** A Host LMS that cannot produce an ingest source is skipped, not allowed to cut the response short. */
	@Test
	void infoStillCarriesItsOwnKeysAlongsideABrokenHostLms() {
		// Declares an OAI ingest source but omits its base-url, so constructing the source throws
		hostLmsFixture.createHostLms(randomUUID(), "BROKEN_KOHA_INFO_TESTS",
			KohaHostLmsClient.class, Optional.of(KohaOaiPmhIngestSource.class),
			Map.of(
				"api-url", "https://broken-koha.example.com",
				"client_id", "info-tests-client-id",
				"client_secret", "info-tests-client-secret",
				"sharing-library-code", "DCB-SHARING",
				"virtual-item-library-code", "DCB-VIRTUAL"));

		assertThat("dcb section is absent, so the info sources did not complete", info().containsKey("dcb"), is(true));
	}

	/** When tracking last ran, so a stalled tracker no longer looks like a healthy one. */
	@Test
	@SuppressWarnings("unchecked")
	void aFinishedTrackingRunIsReportedWithItsTimeAndTimed() {
		// Nothing to track, so the run touches no other class's requests
		patronRequestsFixture.deleteAll();

		trackingService.run();

		await().atMost(30, SECONDS).until(() -> ((Map<String, Object>) info().get("trackingStatus")).get("lastRunAt"),
			notNullValue());
		assertThat(meterRegistry.timer("tracking.run").count(), greaterThanOrEqualTo(1L));
	}

	private Map<String, Object> info() {
		return client.toBlocking().retrieve(HttpRequest.GET("/info"), Argument.mapOf(String.class, Object.class));
	}

	@SuppressWarnings("unchecked")
	private Object dcbSection(Map<String, Object> response, String... path) {
		Object value = response.get("dcb");
		for (var key : path) {
			value = ((Map<String, Object>) value).get(key);
		}
		return value;
	}
}
