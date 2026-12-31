package org.olf.dcb.core.interaction;

import static java.util.UUID.randomUUID;
import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.greaterThan;
import static org.hamcrest.Matchers.is;
import static org.junit.jupiter.api.TestInstance.Lifecycle.PER_CLASS;
import static org.mockserver.model.Delay.milliseconds;
import static org.mockserver.model.HttpRequest.request;
import static org.mockserver.model.HttpResponse.response;

import java.util.Map;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.mockserver.client.MockServerClient;
import org.mockserver.matchers.Times;
import org.mockserver.model.HttpRequest;
import org.olf.dcb.core.interaction.koha.MockKohaFixture;
import org.olf.dcb.core.interaction.polaris.MockPolarisFixture;
import org.olf.dcb.core.interaction.sierra.SierraApiFixtureProvider;
import org.olf.dcb.test.HostLmsFixture;
import org.olf.dcb.test.TestResourceLoaderProvider;

import io.micrometer.core.instrument.MeterRegistry;
import io.micronaut.context.annotation.Property;
import jakarta.inject.Inject;
import reactor.core.publisher.Mono;
import services.k_int.interaction.sierra.SierraTestUtils;
import services.k_int.test.mockserver.MockServerMicronautTest;

/** Every call an adapter sends that gets no answer counts once towards its library system's alarm. */
@Property(name = "micronaut.http.client.read-timeout", value = "1s")
@MockServerMicronautTest
@TestInstance(PER_CLASS)
class UnansweredCallsAdapterTests {
	private static final int WELL_PAST_THE_READ_TIMEOUT = 3000;
	private static final String FOLIO_API_KEY = "eyJzIjoic2FsdCIsInQiOiJ0ZW5hbnQiLCJ1IjoidXNlciJ9";

	@Inject
	private HostLmsFixture hostLmsFixture;
	@Inject
	private TestResourceLoaderProvider testResourceLoaderProvider;
	// Injected so the counter the adapters report to is this context's
	@Inject
	private UnansweredCalls unansweredCalls;
	@Inject
	private MeterRegistry meterRegistry;
	@Inject
	private SierraApiFixtureProvider sierraApiFixtureProvider;

	private MockServerClient mockServerClient;

	@BeforeAll
	void beforeAll(MockServerClient mockServerClient) {
		this.mockServerClient = mockServerClient;

		hostLmsFixture.deleteAll();
	}

	@Test
	void shouldCountASierraReadUnansweredOnEveryAttemptOnce() {
		// Arrange
		final var code = "unanswered-sierra";
		final var host = "unanswered-sierra-tests.com";

		defineSierra(code, host);

		final var unanswered = answerTooLate(host, "/iii/sierra-api/v6/items/.*");

		// Act
		attempt(hostLmsFixture.createClient(code).getItem(HostLmsItem.builder()
			.localId("1047261")
			.build()));

		// Assert: the Sierra client retries a read timeout, but it is one call that went unanswered
		assertThat("attempts sent", mockServerClient.retrieveRecordedRequests(unanswered).length,
			is(greaterThan(1)));
		assertThat(unansweredCalls.inLastHour(code), is(1));
		assertThat(countedAs(code, UnansweredCalls.Kind.ITEM), is(1.0));
	}

	@Test
	void shouldNotCountASierraReadAnsweredOnARetry() {
		// Arrange
		final var code = "unanswered-sierra-then-answered";
		final var host = "unanswered-sierra-then-answered-tests.com";

		defineSierra(code, host);

		// Registered first so it wins for the first attempt only
		final var unanswered = request()
			.withHeader("host", host)
			.withPath("/iii/sierra-api/v6/items/1047262");

		mockServerClient.when(unanswered, Times.once())
			.respond(response()
				.withStatusCode(200)
				.withDelay(milliseconds(WELL_PAST_THE_READ_TIMEOUT)));

		sierraApiFixtureProvider.items(mockServerClient, host)
			.mockGetItemOnLoanWithNoItemHolds("1047262", "2210345");

		// Act
		final var item = hostLmsFixture.createClient(code).getItem(HostLmsItem.builder()
			.localId("1047262")
			.build()).block();

		// Assert
		assertThat(item.getLocalId(), is("1047262"));
		assertThat("attempts sent", mockServerClient.retrieveRecordedRequests(unanswered).length, is(2));
		assertThat(countedAs(code, UnansweredCalls.Kind.ITEM), is(0.0));

		// The final sign-in supplied the token. Any preceding sign-in timeout counts
		// independently of the item read that was eventually answered.
		final var signInAttempts = mockServerClient.retrieveRecordedRequests(request()
			.withHeader("host", host)
			.withMethod("POST")
			.withPath("/iii/sierra-api/v6/token")).length;
		final var unansweredSignIns = signInAttempts - 1;
		assertThat(countedAs(code, UnansweredCalls.Kind.SIGN_IN), is((double) unansweredSignIns));
		assertThat(unansweredCalls.inLastHour(code), is(unansweredSignIns));
	}

	@Test
	void shouldCountASierraCallThatIsNotRetriedOnItsOwnProblem() {
		// Arrange
		final var code = "unanswered-sierra-hold";
		final var host = "unanswered-sierra-hold-tests.com";

		defineSierra(code, host);

		final var unanswered = answerTooLate(host, "/iii/sierra-api/v6/patrons/holds/.*");

		// Act
		attempt(hostLmsFixture.createClient(code).getRequest(HostLmsRequest.builder()
			.localId("5512")
			.build()));

		// Assert
		assertEveryCallCounted(code, unanswered);
	}

	private void defineSierra(String code, String host) {
		SierraTestUtils.mockFor(mockServerClient, "https://" + host)
			.setValidCredentials("sierra-key", "sierra-secret", "sierra-token", 3600);

		hostLmsFixture.createSierraHostLms(code, "sierra-key", "sierra-secret", "https://" + host);
	}

	@Test
	void shouldCountAFolioReadTimeout() {
		// Arrange
		final var code = "unanswered-folio";
		final var host = "unanswered-folio-tests";

		hostLmsFixture.createFolioHostLms(code, "https://" + host, FOLIO_API_KEY, "", "");

		final var unanswered = answerTooLate(host, "/dcbService/transactions/.*/status");

		// Act
		attempt(hostLmsFixture.createClient(code).getItem(HostLmsItem.builder()
			.localId(randomUUID().toString())
			.localRequestId(randomUUID().toString())
			.build()));

		// Assert
		assertEveryCallCounted(code, unanswered);
	}

	@Test
	void shouldCountAKohaReadTimeout() {
		// Arrange
		final var code = "unanswered-koha";
		final var host = "unanswered-koha-tests";

		hostLmsFixture.createKohaHostLms(code, "https://" + host);

		// Answers the token request, so only the hold read goes unanswered
		new MockKohaFixture(mockServerClient, host);

		final var unanswered = answerTooLate(host, "/api/v1/holds.*");

		// Act
		attempt(hostLmsFixture.createClient(code).getRequest(HostLmsRequest.builder()
			.localId("77")
			.build()));

		// Assert
		assertEveryCallCounted(code, unanswered);
	}

	@Test
	void shouldCountAKohaSignInThatGetsNoAnswer() {
		// Arrange
		final var code = "unanswered-koha-sign-in";
		final var host = "unanswered-koha-sign-in-tests";

		hostLmsFixture.createKohaHostLms(code, "https://" + host);

		// No token is answered, so the hold read behind the sign-in is never sent
		final var unanswered = answerTooLate(host, "/api/v1/oauth/token");

		// Act
		attempt(hostLmsFixture.createClient(code).getRequest(HostLmsRequest.builder()
			.localId("77")
			.build()));

		// Assert
		assertEveryCallCounted(code, unanswered);
		assertThat(countedAs(code, UnansweredCalls.Kind.SIGN_IN), is(1.0));
	}

	@Test
	void shouldCountAKohaPatronPasswordCheckThatGetsNoAnswer() {
		// Arrange
		final var code = "unanswered-koha-patron-check";
		final var host = "unanswered-koha-patron-check-tests";

		hostLmsFixture.createKohaHostLms(code, "https://" + host);

		// Answers the token request, so only the password check goes unanswered
		new MockKohaFixture(mockServerClient, host);

		final var unanswered = answerTooLate(host, "/api/v1/auth/password/validation");

		// Act
		attempt(hostLmsFixture.createClient(code).patronAuth("BASIC/BARCODE+PASSWORD", "21000999", "not-a-real-pin"));

		// Assert
		assertEveryCallCounted(code, unanswered);
		assertThat(countedAs(code, UnansweredCalls.Kind.SIGN_IN), is(1.0));
	}

	@Test
	void shouldCountAnAlmaItemReadThatGetsNoAnswerOnceAsAnItemRead() {
		// Arrange
		final var code = "unanswered-alma-item";
		final var host = "unanswered-alma-item-tests";

		hostLmsFixture.createAlmaHostLms(code, "https://" + host);

		final var unanswered = answerTooLate(host, "/almaws/v1/bibs/.*");

		// Act
		attempt(hostLmsFixture.createClient(code).getItem(HostLmsItem.builder()
			.bibId("991234")
			.holdingId("224455")
			.localId("238899")
			.build()));

		// Assert
		assertEveryCallCounted(code, unanswered);
		assertThat(countedAs(code, UnansweredCalls.Kind.ITEM), is(1.0));
	}

	@Test
	void shouldCountAnAlmaSignInThatGetsNoAnswerOnceAsASignIn() {
		// Arrange
		final var code = "unanswered-alma-sign-in";
		final var host = "unanswered-alma-sign-in-tests";

		hostLmsFixture.createAlmaHostLms(code, "https://" + host);

		final var unanswered = answerTooLate(host, "/almaws/v1/users/.*");

		// Act
		attempt(hostLmsFixture.createClient(code).patronAuth("BASIC/BARCODE+PASSWORD", "21000999", "not-a-real-pin"));

		// Assert
		assertEveryCallCounted(code, unanswered);
		assertThat(countedAs(code, UnansweredCalls.Kind.SIGN_IN), is(1.0));
	}

	@Test
	void shouldCountAPolarisResponseTimeoutOnce() {
		// Arrange
		final var code = "unanswered-polaris";
		final var host = "unanswered-polaris-tests.com";

		final var mockPolarisFixture = new MockPolarisFixture(host, mockServerClient, testResourceLoaderProvider);

		hostLmsFixture.createPolarisHostLms(code, "staff-user", "staff-password",
			"https://" + host, "TEST", "access-id", "access-key", null, 73,
			Map.of("token-cache-ttl-seconds", "0", "response-timeout-seconds", 1));

		mockPolarisFixture.mockAppServicesStaffAuthentication();
		mockPolarisFixture.mockGetHoldRequestDefaults(5);
		mockPolarisFixture.mockPapiApiKeyAccepted();
		mockPolarisFixture.mockPapiApiVersionAnsweringAfter("7.6.1234", WELL_PAST_THE_READ_TIMEOUT);

		// Act
		attempt(hostLmsFixture.createClient(code).ping());

		// Assert: one call went unanswered, and the problem built for it is counted only once
		assertThat(unansweredCalls.inLastHour(code), is(1));
	}

	@Test
	void shouldCountAPolarisSignInThatGetsNoAnswerOnlyAsASignIn() {
		// Arrange
		final var code = "unanswered-polaris-sign-in";
		final var host = "unanswered-polaris-sign-in-tests.com";

		final var mockPolarisFixture = new MockPolarisFixture(host, mockServerClient, testResourceLoaderProvider);

		hostLmsFixture.createPolarisHostLms(code, "staff-user", "staff-password",
			"https://" + host, "TEST", "access-id", "access-key", null, 73,
			Map.of("token-cache-ttl-seconds", "0", "response-timeout-seconds", 1));

		mockPolarisFixture.mockAppServicesStaffAuthenticationAlwaysAnsweringAfter(WELL_PAST_THE_READ_TIMEOUT);
		mockPolarisFixture.mockGetHoldRequestDefaults(5);

		// Act: ping signs in afresh, then reads the hold defaults behind the sign-in
		attempt(hostLmsFixture.createClient(code).ping());

		// Assert: each sign-in sent counts once, and the call that never went out behind it not at all
		final var signIns = mockServerClient.retrieveRecordedRequests(request()
			.withHeader("host", host)
			.withPath(".*/authentication/staffuser")).length;

		assertThat("sign-ins sent", signIns, is(greaterThan(0)));
		assertThat(unansweredCalls.inLastHour(code), is(signIns));
		assertThat(countedAs(code, UnansweredCalls.Kind.SIGN_IN), is((double) signIns));
		assertThat(countedAs(code, UnansweredCalls.Kind.OTHER), is(0.0));
	}

	private double countedAs(String hostLmsCode, UnansweredCalls.Kind kind) {
		final var counter = meterRegistry.find(UnansweredCalls.METRIC)
			.tags("lms", hostLmsCode, "kind", kind.name())
			.counter();

		return counter == null ? 0.0 : counter.count();
	}

	private HttpRequest answerTooLate(String host, String pathPattern) {
		final var unanswered = request()
			.withHeader("host", host)
			.withPath(pathPattern);

		mockServerClient.when(unanswered)
			.respond(response()
				.withStatusCode(200)
				.withDelay(milliseconds(WELL_PAST_THE_READ_TIMEOUT)));

		return unanswered;
	}

	private void assertEveryCallCounted(String hostLmsCode, HttpRequest unanswered) {
		final var sent = mockServerClient.retrieveRecordedRequests(unanswered).length;

		assertThat("calls sent", sent, is(greaterThan(0)));
		assertThat(unansweredCalls.inLastHour(hostLmsCode), is(sent));
	}

	// Whether the adapter raises the timeout or recovers from it, the call went unanswered
	private static void attempt(Mono<?> call) {
		call.onErrorResume(error -> Mono.empty()).block();
	}
}
