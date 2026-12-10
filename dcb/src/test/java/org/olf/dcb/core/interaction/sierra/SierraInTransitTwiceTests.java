package org.olf.dcb.core.interaction.sierra;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.is;
import static org.junit.jupiter.api.TestInstance.Lifecycle.PER_CLASS;
import static org.olf.dcb.test.PublisherUtils.singleValueFrom;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.mockserver.client.MockServerClient;
import org.mockserver.verify.VerificationTimes;
import org.olf.dcb.core.interaction.HostLmsClient.CanonicalItemState;
import org.olf.dcb.core.interaction.HostLmsItem;
import org.olf.dcb.test.HostLmsFixture;

import jakarta.inject.Inject;
import services.k_int.interaction.sierra.SierraTestUtils;
import services.k_int.test.mockserver.MockServerMicronautTest;

/**
 * The in-transit step run twice against Sierra sets the item's status code to "t" both times and adds
 * nothing: see RepeatableStepsArchitectureTests.
 */
@TestInstance(PER_CLASS)
@MockServerMicronautTest
class SierraInTransitTwiceTests {
	private static final String HOST_LMS_CODE = "sierra-in-transit-twice-tests";
	private static final String BASE_URL = "https://sierra-in-transit-twice-tests.com";

	@Inject
	private HostLmsFixture hostLmsFixture;
	@Inject
	private SierraApiFixtureProvider sierraApiFixtureProvider;

	private SierraItemsAPIFixture sierraItemsAPIFixture;
	private MockServerClient mockServerClient;

	@BeforeAll
	void beforeAll(MockServerClient mockServerClient) {
		this.mockServerClient = mockServerClient;

		SierraTestUtils.mockFor(mockServerClient, BASE_URL).setValidCredentials("key", "secret", "token", 3600);

		hostLmsFixture.deleteAll();
		hostLmsFixture.createSierraHostLms(HOST_LMS_CODE, "key", "secret", BASE_URL, "item");

		sierraItemsAPIFixture = sierraApiFixtureProvider.items(mockServerClient, null);
	}

	@Test
	void shouldSetTheSameStatusTwiceAndAddNothing() {
		final var itemId = "6120391";
		sierraItemsAPIFixture.mockUpdateItem(itemId);

		final var client = hostLmsFixture.createClient(HOST_LMS_CODE);
		final var item = HostLmsItem.builder().localId(itemId).build();

		assertThat(singleValueFrom(client.updateItemStatus(item, CanonicalItemState.TRANSIT)), is("OK"));
		assertThat(singleValueFrom(client.updateItemStatus(item, CanonicalItemState.TRANSIT)), is("OK"));

		mockServerClient.verify(org.mockserver.model.HttpRequest.request()
			.withMethod("PUT")
			.withPath("/iii/sierra-api/v6/items/" + itemId)
			.withBody(org.mockserver.model.JsonBody.json("{\"status\":\"t\"}",
				org.mockserver.matchers.MatchType.ONLY_MATCHING_FIELDS)), VerificationTimes.exactly(2));
	}
}
