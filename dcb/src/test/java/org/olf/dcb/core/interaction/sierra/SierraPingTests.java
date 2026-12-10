package org.olf.dcb.core.interaction.sierra;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.allOf;
import static org.hamcrest.Matchers.hasEntry;
import static org.hamcrest.Matchers.hasItem;
import static org.hamcrest.Matchers.hasSize;
import static org.hamcrest.Matchers.is;
import static org.hamcrest.Matchers.not;
import static org.hamcrest.Matchers.notNullValue;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.TestInstance.Lifecycle.PER_CLASS;
import static org.mockserver.matchers.Times.once;
import static org.mockserver.matchers.Times.unlimited;
import static org.mockserver.model.HttpRequest.request;
import static org.mockserver.verify.VerificationTimes.exactly;
import static org.olf.dcb.test.MockServerCommonResponses.okJson;
import static org.olf.dcb.test.MockServerCommonResponses.unauthorised;
import static org.olf.dcb.test.PublisherUtils.singleValueFrom;
import static org.olf.dcb.test.matchers.interaction.HttpResponseProblemMatchers.hasMessageForRequest;
import static org.olf.dcb.test.matchers.interaction.HttpResponseProblemMatchers.hasResponseStatusCode;

import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;
import java.util.stream.IntStream;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.mockserver.client.MockServerClient;
import org.mockserver.model.HttpRequest;
import org.olf.dcb.core.interaction.HostLmsItem;
import org.olf.dcb.core.interaction.PingResponse;
import org.olf.dcb.core.model.DataHostLms;
import org.olf.dcb.test.HostLmsFixture;
import org.zalando.problem.ThrowableProblem;

import io.micronaut.context.BeanContext;
import io.micronaut.http.client.HttpClient;
import jakarta.inject.Inject;
import reactor.core.publisher.Flux;
import services.k_int.interaction.sierra.SierraTestUtils;
import services.k_int.interaction.sierra.patrons.ItemPatch;
import services.k_int.test.mockserver.MockServerMicronautTest;

/**
 * A Sierra Host LMS's token: its details prove the key and say which of the permissions DCB uses it
 * lacks, and every client for that Host LMS shares one login.
 */
@MockServerMicronautTest
@TestInstance(PER_CLASS)
class SierraPingTests {
	private static final String HOST_LMS_CODE = "sierra-ping";
	private static final String BASE_URL = "https://sierra-ping-tests.com";

	private static final String TOKEN_KEY = "token-key";
	private static final String TOKEN_SECRET = "token-secret";
	private static final String ITEMS_PATH = "/iii/sierra-api/v6/items";

	@Inject
	private HostLmsFixture hostLmsFixture;
	@Inject
	private SierraApiFixtureProvider sierraApiFixtureProvider;
	@Inject
	private BeanContext beanContext;
	@Inject
	private HttpClient httpClient;

	private MockServerClient mockServerClient;
	private SierraItemsAPIFixture itemsFixture;

	@BeforeAll
	void beforeAll(MockServerClient mockServerClient) {
		this.mockServerClient = mockServerClient;
		this.itemsFixture = sierraApiFixtureProvider.items(mockServerClient);

		hostLmsFixture.deleteAll();
		hostLmsFixture.createSierraHostLms(HOST_LMS_CODE, "key", "secret", BASE_URL, "item");
	}

	@BeforeEach
	void beforeEach() {
		mockServerClient.reset();

		SierraTestUtils.mockFor(mockServerClient, BASE_URL)
			.setValidCredentials("key", "secret", "token", 3600);
	}

	@Test
	void shouldReportTheTokenLifetimeAndThePermissionsItLacks() {
		final var allButHolds = new ArrayList<>(SierraLmsClient.PERMISSIONS_DCB_USES);
		allButHolds.remove("Patrons_Hold_Request_Create");

		tokenInfoGrants(allButHolds);

		final var response = ping();

		assertThat(response.getStatus(), is(PingResponse.OK));
		assertThat(response.getFacts(), hasEntry("tokenExpiresInSeconds", (Object) 3599));
		assertThat(missingPermissions(response), is(List.of("Patrons_Hold_Request_Create")));
	}

	@Test
	void shouldReportNothingMissingWhenTheKeyHasEveryPermissionDcbUses() {
		tokenInfoGrants(new ArrayList<>(SierraLmsClient.PERMISSIONS_DCB_USES));

		final var response = ping();

		assertThat(missingPermissions(response), is(List.of()));
		assertThat(grantedPermissions(response), hasItem("Patrons_Hold_Request_Create"));
		assertThat(grantedPermissions(response), not(hasItem("Fines_List")));
	}

	@Test
	void twoClientsForOneHostLmsLogInOnce() {
		final var login = sierraFor("token-one-host-lms", "token-one-host-lms.com");
		login.successfulLoginFor(TOKEN_KEY, TOKEN_SECRET, "shared-token", unlimited());

		final var itemId = itemExists();

		getItemThroughNewClient("token-one-host-lms", itemId);
		getItemThroughNewClient("token-one-host-lms", itemId);

		login.verifyLogins(exactly(1));
	}

	@Test
	void twoHostLmsOnOneSierraLogInSeparately() {
		final var host = "token-two-host-lms.com";
		final var login = sierraFor("token-first-host-lms", host);
		hostLmsFixture.createSierraHostLms("token-second-host-lms", TOKEN_KEY, TOKEN_SECRET, "https://" + host);
		login.successfulLoginFor(TOKEN_KEY, TOKEN_SECRET, "either-token", unlimited());

		final var itemId = itemExists();

		getItemThroughNewClient("token-first-host-lms", itemId);
		getItemThroughNewClient("token-second-host-lms", itemId);

		login.verifyLogins(exactly(2));
	}

	@Test
	void concurrentCallsForOneHostLmsShareOneLogin() {
		final var login = sierraFor("token-concurrent", "token-concurrent.com");
		login.slowSuccessfulLoginFor(TOKEN_KEY, TOKEN_SECRET, "shared-token", Duration.ofMillis(500));

		final var itemId = itemExists();

		final var clients = IntStream.range(0, 5)
			.mapToObj(i -> hostLmsFixture.createLowLevelSierraClient("token-concurrent"))
			.toList();

		final var items = singleValueFrom(Flux.fromIterable(clients)
			.flatMap(client -> client.getItem(itemId), clients.size())
			.collectList());

		assertThat(items, hasSize(5));
		login.verifyLogins(exactly(1));
	}

	@Test
	void anExpiredTokenIsReplacedByAFreshLogin() {
		final var login = sierraFor("token-expiry", "token-expiry.com");
		login.successfulLoginFor(TOKEN_KEY, TOKEN_SECRET, "expiring-token", once());
		login.successfulLoginFor(TOKEN_KEY, TOKEN_SECRET, "replacement-token", once());

		final var itemId = itemExists();
		final var nanos = new AtomicLong();
		final var client = beanContext.createBean(HostLmsSierraApiClient.class,
			hostLmsFixture.findByCode("token-expiry"), httpClient, new SierraTokenCache(nanos::get));

		singleValueFrom(client.getItem(itemId));

		// Sierra's token lasts the hour the login response states
		nanos.addAndGet(Duration.ofHours(1).toNanos());

		singleValueFrom(client.getItem(itemId));

		login.verifyLogins(exactly(2));
		mockServerClient.verify(itemRequest(itemId, "replacement-token"), exactly(1));
	}

	@Test
	void aRefusedTokenIsReplacedOnceAndTheCallSucceeds() {
		final var login = sierraFor("token-refused", "token-refused.com");
		login.successfulLoginFor(TOKEN_KEY, TOKEN_SECRET, "refused-token", once());
		login.successfulLoginFor(TOKEN_KEY, TOKEN_SECRET, "fresh-token", once());

		refuseCreateItemWith("refused-token");
		itemsFixture.successResponseForCreateItem(4001, "token-refused", "40010001", "4001001");

		final var link = singleValueFrom(hostLmsFixture.createLowLevelSierraClient("token-refused")
			.createItem(itemPatch(4001, "token-refused", "40010001")));

		assertThat(link, notNullValue());
		login.verifyLogins(exactly(2));
		mockServerClient.verify(createItemRequest("fresh-token"), exactly(1));
	}

	@Test
	void aSecondRefusalIsAnErrorAndMakesNoThirdLogin() {
		final var login = sierraFor("token-refused-twice", "token-refused-twice.com");
		login.successfulLoginFor(TOKEN_KEY, TOKEN_SECRET, "never-accepted-token", unlimited());

		refuseCreateItemWith("never-accepted-token");

		final var client = hostLmsFixture.createLowLevelSierraClient("token-refused-twice");

		final var problem = assertThrows(ThrowableProblem.class,
			() -> singleValueFrom(client.createItem(itemPatch(4002, "token-refused-twice", "40020001"))));

		assertThat(problem, allOf(
			hasMessageForRequest("POST", ITEMS_PATH),
			hasResponseStatusCode(401)
		));
		login.verifyLogins(exactly(2));
		mockServerClient.verify(createItemRequest("never-accepted-token"), exactly(2));
	}

	@Test
	void aFailedLoginIsNotReusedByTheNextCall() {
		final var login = sierraFor("token-failed-login", "token-failed-login.com");
		login.failedLoginFor(TOKEN_KEY, TOKEN_SECRET, once());
		login.successfulLoginFor(TOKEN_KEY, TOKEN_SECRET, "second-attempt-token", once());

		itemsFixture.successResponseForCreateItem(4003, "token-failed-login", "40030001", "4003001");

		final var client = hostLmsFixture.createLowLevelSierraClient("token-failed-login");
		final var item = itemPatch(4003, "token-failed-login", "40030001");

		assertThrows(ThrowableProblem.class, () -> singleValueFrom(client.createItem(item)));

		final var link = singleValueFrom(client.createItem(item));

		assertThat(link, notNullValue());
		login.verifyLogins(exactly(2));
	}

	@Test
	void aChangedKeyLogsInWithTheNewKeyWhileTheOldTokenIsStillHeld() {
		final var login = sierraFor("token-rotated", "token-rotated.com");
		login.successfulLoginFor(TOKEN_KEY, TOKEN_SECRET, "old-key-token", once());
		login.successfulLoginFor("rotated-key", "rotated-secret", "new-key-token", once());

		final var itemId = itemExists();
		final var tokenCache = new SierraTokenCache();
		final var hostLms = hostLmsFixture.findByCode("token-rotated");

		singleValueFrom(clientFor(hostLms, tokenCache).getItem(itemId));

		// Staff rotate the key: the next client is built from the saved record
		final var rotated = new HashMap<>(hostLms.getClientConfig());
		rotated.put("key", "rotated-key");
		rotated.put("secret", "rotated-secret");
		hostLms.setClientConfig(rotated);

		singleValueFrom(clientFor(hostLms, tokenCache).getItem(itemId));

		login.verifyLogins(exactly(2));
		mockServerClient.verify(itemRequest(itemId, "new-key-token"), exactly(1));
	}

	@Test
	void aMovedServerIsNeverSentTheOldServersToken() {
		final var oldServer = sierraFor("token-moved", "token-moved-old.com");
		oldServer.successfulLoginFor(TOKEN_KEY, TOKEN_SECRET, "old-server-token", once());
		final var newServer = sierraApiFixtureProvider.login(mockServerClient, "token-moved-new.com");
		newServer.successfulLoginFor(TOKEN_KEY, TOKEN_SECRET, "new-server-token", once());

		final var itemId = itemExists();
		final var tokenCache = new SierraTokenCache();
		final var hostLms = hostLmsFixture.findByCode("token-moved");

		singleValueFrom(clientFor(hostLms, tokenCache).getItem(itemId));

		final var moved = new HashMap<>(hostLms.getClientConfig());
		moved.put("base-url", "https://token-moved-new.com");
		hostLms.setClientConfig(moved);

		singleValueFrom(clientFor(hostLms, tokenCache).getItem(itemId));

		mockServerClient.verify(itemRequest(itemId, "old-server-token"), exactly(1));
		mockServerClient.verify(itemRequest(itemId, "new-server-token"), exactly(1));
	}

	private HostLmsSierraApiClient clientFor(DataHostLms hostLms, SierraTokenCache tokenCache) {
		return beanContext.createBean(HostLmsSierraApiClient.class, hostLms, httpClient, tokenCache);
	}

	private SierraLoginAPIFixture sierraFor(String hostLmsCode, String host) {
		hostLmsFixture.createSierraHostLms(hostLmsCode, TOKEN_KEY, TOKEN_SECRET, "https://" + host);

		return sierraApiFixtureProvider.login(mockServerClient, host);
	}

	private String itemExists() {
		final var itemId = itemsFixture.generateLocalItemId();

		itemsFixture.mockGetItemById(itemId, SierraItem.builder()
			.id(itemId)
			.barcode("barcode-" + itemId)
			.statusCode("-")
			.build());

		return itemId;
	}

	private void getItemThroughNewClient(String hostLmsCode, String itemId) {
		final var item = singleValueFrom(hostLmsFixture.createClient(hostLmsCode)
			.getItem(HostLmsItem.builder().localId(itemId).build()));

		assertThat(item, notNullValue());
	}

	private void refuseCreateItemWith(String token) {
		mockServerClient.when(createItemRequest(token), unlimited()).respond(unauthorised());
	}

	private static HttpRequest createItemRequest(String token) {
		return request().withMethod("POST").withPath(ITEMS_PATH)
			.withHeader("Authorization", "Bearer " + token);
	}

	private static HttpRequest itemRequest(String itemId, String token) {
		return request().withMethod("GET").withPath(ITEMS_PATH + "/" + itemId)
			.withHeader("Authorization", "Bearer " + token);
	}

	private static ItemPatch itemPatch(Integer bibId, String location, String barcode) {
		return ItemPatch.builder()
			.bibIds(List.of(bibId))
			.location(location)
			.barcodes(List.of(barcode))
			.build();
	}

	private void tokenInfoGrants(List<String> permissions) {
		mockServerClient.when(request().withMethod("GET").withPath("/iii/sierra-api/v6/info/token"))
			.respond(okJson(Map.of(
				"keyId", "key",
				"grantType", "client_credentials",
				"authorizationScheme", "client",
				"expiresIn", 3599,
				"roles", List.of(Map.of("name", "dcb", "tokenLifetime", 3600, "permissions", permissions)))));
	}

	@SuppressWarnings("unchecked")
	private static List<String> missingPermissions(PingResponse response) {
		return (List<String>) response.getFacts().get("missingPermissions");
	}

	@SuppressWarnings("unchecked")
	private static List<String> grantedPermissions(PingResponse response) {
		return (List<String>) response.getFacts().get("grantedPermissions");
	}

	private PingResponse ping() {
		return hostLmsFixture.createClient(HOST_LMS_CODE).ping().block();
	}
}
