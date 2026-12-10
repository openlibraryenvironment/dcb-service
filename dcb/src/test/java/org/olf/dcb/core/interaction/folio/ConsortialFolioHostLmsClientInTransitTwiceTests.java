package org.olf.dcb.core.interaction.folio;

import static java.util.UUID.randomUUID;
import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.is;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockserver.model.HttpResponse.response;
import static org.olf.dcb.test.PublisherUtils.singleValueFrom;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockserver.client.MockServerClient;
import org.mockserver.model.MediaType;
import org.olf.dcb.core.interaction.HostLmsClient.CanonicalItemState;
import org.olf.dcb.core.interaction.HostLmsItem;
import org.olf.dcb.test.HostLmsFixture;

import jakarta.inject.Inject;
import services.k_int.test.mockserver.MockServerMicronautTest;

/** The second run of the in-transit step against mod-dcb: see RepeatableStepsArchitectureTests. */
@MockServerMicronautTest
class ConsortialFolioHostLmsClientInTransitTwiceTests {
	private static final String HOST_LMS_CODE = "folio-in-transit-twice-tests";
	private static final String API_KEY = "eyJzIjoic2FsdCIsInQiOiJ0ZW5hbnQiLCJ1IjoidXNlciJ9";

	@Inject
	private HostLmsFixture hostLmsFixture;

	private MockFolioFixture mockFolioFixture;

	@BeforeEach
	void beforeEach(MockServerClient mockServerClient) {
		hostLmsFixture.deleteAll();
		hostLmsFixture.createFolioHostLms(HOST_LMS_CODE, "https://fake-folio", API_KEY, "", "");

		mockFolioFixture = new MockFolioFixture(mockServerClient, "fake-folio", API_KEY);
	}

	@Test
	void shouldTreatATransactionAlreadyOpenAsMarkedInTransit() {
		final var transactionId = randomUUID().toString();

		mockFolioFixture.mockUpdateTransactionStatus(transactionId, "OPEN", refusal(
			"Current transaction status equal to new transaction status: dcbTransactionId: %s, status: OPEN"
				.formatted(transactionId)));

		final var result = singleValueFrom(hostLmsFixture.createClient(HOST_LMS_CODE)
			.updateItemStatus(item(transactionId), CanonicalItemState.TRANSIT));

		assertThat(result, is("OK"));
	}

	@Test
	void shouldStillFailOnAnyOtherRefusal() {
		final var transactionId = randomUUID().toString();

		mockFolioFixture.mockUpdateTransactionStatus(transactionId, "OPEN",
			refusal("Status transition will not be possible from CLOSED to OPEN"));

		assertThrows(RuntimeException.class, () -> singleValueFrom(hostLmsFixture.createClient(HOST_LMS_CODE)
			.updateItemStatus(item(transactionId), CanonicalItemState.TRANSIT)));
	}

	private static org.mockserver.model.HttpResponse refusal(String message) {
		return response()
			.withStatusCode(400)
			.withContentType(MediaType.APPLICATION_JSON)
			.withBody("{\"errors\":[{\"message\":\"%s\",\"type\":\"-1\",\"code\":\"VALIDATION_ERROR\"}]}".formatted(message));
	}

	private static HostLmsItem item(String transactionId) {
		return HostLmsItem.builder()
			.localId(randomUUID().toString())
			.localRequestId(transactionId)
			.build();
	}
}
