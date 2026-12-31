package org.olf.dcb.core.interaction;

import static java.util.UUID.randomUUID;
import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.greaterThan;
import static org.hamcrest.Matchers.is;
import static org.junit.jupiter.api.TestInstance.Lifecycle.PER_CLASS;
import static org.mockserver.model.HttpRequest.request;
import static org.mockserver.model.HttpResponse.response;

import java.util.Arrays;
import java.util.Map;
import java.util.concurrent.ConcurrentLinkedQueue;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.mockserver.client.MockServerClient;
import org.mockserver.matchers.Times;
import org.mockserver.model.HttpRequest;
import org.reactivestreams.Publisher;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.olf.dcb.core.interaction.koha.MockKohaFixture;
import org.olf.dcb.core.interaction.polaris.MockPolarisFixture;
import org.olf.dcb.core.interaction.sierra.SierraApiFixtureProvider;
import org.olf.dcb.test.HostLmsFixture;
import org.olf.dcb.test.TestResourceLoaderProvider;

import io.micrometer.core.instrument.MeterRegistry;
import io.micronaut.context.annotation.Property;
import io.micronaut.context.annotation.Requires;
import io.micronaut.http.HttpResponse;
import io.micronaut.http.MutableHttpRequest;
import io.micronaut.http.annotation.Filter;
import io.micronaut.http.client.exceptions.ReadTimeoutException;
import io.micronaut.http.client.netty.NettyClientCustomizer;
import io.micronaut.http.filter.ClientFilterChain;
import io.micronaut.http.filter.HttpClientFilter;
import io.netty.channel.Channel;
import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.ChannelOutboundHandlerAdapter;
import io.netty.channel.ChannelPromise;
import jakarta.inject.Inject;
import jakarta.inject.Singleton;
import reactor.core.publisher.Mono;
import services.k_int.interaction.sierra.SierraTestUtils;
import services.k_int.test.mockserver.MockServerMicronautTest;

/** Every call an adapter sends that gets no answer counts once towards its library system's alarm. */
@Property(name = "spec.name", value = "UnansweredCallsAdapterTests")
@MockServerMicronautTest
@TestInstance(PER_CLASS)
class UnansweredCallsAdapterTests {
	private static final String SIMULATE_READ_TIMEOUT = "X-Dcb-Test-Read-Timeout";
	private static final String KOHA_SIGN_IN_HOST = "unanswered-koha-sign-in-tests";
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
	@Inject
	private NettyClientCustomizer.Registry clientCustomizers;
	@Inject
	private KohaRequestTrace kohaRequestTrace;

	private MockServerClient mockServerClient;

	@BeforeAll
	void beforeAll(MockServerClient mockServerClient) {
		this.mockServerClient = mockServerClient;
		clientCustomizers.register(kohaRequestTrace);

		hostLmsFixture.deleteAll();
	}

	@Test
	void shouldCountASierraReadUnansweredOnEveryAttemptOnce() {
		// Arrange
		final var code = "unanswered-sierra";
		final var host = "unanswered-sierra-tests.com";

		defineSierra(code, host);

		final var unanswered = timeOutAfterReceipt(host, "/iii/sierra-api/v6/items/.*");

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
			.respond(timeoutMarker());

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

		final var signInAttempts = mockServerClient.retrieveRecordedRequests(request()
			.withHeader("host", host)
			.withMethod("POST")
			.withPath("/iii/sierra-api/v6/token")).length;
		assertThat("token requests received", signInAttempts, is(1));
		assertThat(countedAs(code, UnansweredCalls.Kind.SIGN_IN), is(0.0));
		assertThat(unansweredCalls.inLastHour(code), is(0));
	}

	@Test
	void shouldCountASierraCallThatIsNotRetriedOnItsOwnProblem() {
		// Arrange
		final var code = "unanswered-sierra-hold";
		final var host = "unanswered-sierra-hold-tests.com";

		defineSierra(code, host);

		final var unanswered = timeOutAfterReceipt(host, "/iii/sierra-api/v6/patrons/holds/.*");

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

		final var unanswered = timeOutAfterReceipt(host, "/dcbService/transactions/.*/status");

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

		final var unanswered = timeOutAfterReceipt(host, "/api/v1/holds.*");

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
		hostLmsFixture.createKohaHostLms(code, "https://" + KOHA_SIGN_IN_HOST);

		// No token is answered, so the hold read behind the sign-in is never sent.
		final var unanswered = timeOutAfterReceipt(KOHA_SIGN_IN_HOST, "/api/v1/oauth/token");

		try {
			attempt(hostLmsFixture.createClient(code).getRequest(HostLmsRequest.builder()
				.localId("77")
				.build()));

			assertEveryCallCounted(code, unanswered);
			assertThat(countedAs(code, UnansweredCalls.Kind.SIGN_IN), is(1.0));
			assertThat("hold requests behind the failed sign-in", mockServerClient.retrieveRecordedRequests(request()
				.withHeader("host", KOHA_SIGN_IN_HOST).withPath("/api/v1/holds")).length, is(0));
		} finally {
			kohaRequestTrace.logReceipts(mockServerClient);
		}
	}

	@Test
	void shouldCountAKohaPatronPasswordCheckThatGetsNoAnswer() {
		// Arrange
		final var code = "unanswered-koha-patron-check";
		final var host = "unanswered-koha-patron-check-tests";

		hostLmsFixture.createKohaHostLms(code, "https://" + host);

		// Answers the token request, so only the password check goes unanswered
		new MockKohaFixture(mockServerClient, host);

		final var unanswered = timeOutAfterReceipt(host, "/api/v1/auth/password/validation");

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

		final var unanswered = timeOutAfterReceipt(host, "/almaws/v1/bibs/.*");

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

		final var unanswered = timeOutAfterReceipt(host, "/almaws/v1/users/.*");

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
			Map.of("token-cache-ttl-seconds", "0"));

		mockPolarisFixture.mockAppServicesStaffAuthentication();
		mockPolarisFixture.mockGetHoldRequestDefaults(5);
		mockPolarisFixture.mockPapiApiKeyAccepted();
		final var unanswered = timeOutAfterReceipt(host, ".*/PAPIService/REST/public/.*/api");

		// Act
		attempt(hostLmsFixture.createClient(code).ping());

		// The problem built for the unanswered call must be counted only once.
		assertEveryCallCounted(code, unanswered);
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
			Map.of("token-cache-ttl-seconds", "0"));

		final var unanswered = timeOutAfterReceipt(host, ".*/authentication/staffuser");
		mockPolarisFixture.mockGetHoldRequestDefaults(5);

		// Act: ping signs in afresh, then reads the hold defaults behind the sign-in
		attempt(hostLmsFixture.createClient(code).ping());

		// Assert: each sign-in sent counts once, and the call that never went out behind it not at all
		final var signIns = mockServerClient.retrieveRecordedRequests(unanswered).length;

		assertThat("sign-ins received by MockServer", signIns, is(greaterThan(0)));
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

	private HttpRequest timeOutAfterReceipt(String host, String pathPattern) {
		final var unanswered = request()
			.withHeader("host", host)
			.withPath(pathPattern);

		mockServerClient.when(unanswered).respond(timeoutMarker());
		return unanswered;
	}

	private void assertEveryCallCounted(String hostLmsCode, HttpRequest unanswered) {
		final var sent = mockServerClient.retrieveRecordedRequests(unanswered).length;

		assertThat("calls received by MockServer for " + hostLmsCode, sent, is(greaterThan(0)));
		assertThat(unansweredCalls.inLastHour(hostLmsCode), is(sent));
	}

	private static org.mockserver.model.HttpResponse timeoutMarker() {
		return response().withStatusCode(200).withHeader(SIMULATE_READ_TIMEOUT, "true");
	}

	// Some adapters recover from a timeout. Let unrelated errors fail the test.
	private static void attempt(Mono<?> call) {
		call.onErrorResume(UnexpectedHttpResponseProblem::hasUnknownOutcome, error -> Mono.empty()).block();
	}

	@Filter("/**")
	@Requires(property = "spec.name", value = "UnansweredCallsAdapterTests")
	static class ReadTimeoutAfterReceipt implements HttpClientFilter {
		private final KohaRequestTrace kohaRequestTrace;

		ReadTimeoutAfterReceipt(KohaRequestTrace kohaRequestTrace) {
			this.kohaRequestTrace = kohaRequestTrace;
		}

		@Override
		public Publisher<? extends HttpResponse<?>> doFilter(MutableHttpRequest<?> request, ClientFilterChain chain) {
			kohaRequestTrace.prepare(request);
			// MockServer's marker proves the request reached its fixture. Inject the
			// transport error at that point, independent of the runner's timing.
			return Mono.from(chain.proceed(request))
				.flatMap(answer -> answer.getHeaders().contains(SIMULATE_READ_TIMEOUT)
					? Mono.error(ReadTimeoutException.TIMEOUT_EXCEPTION)
					: Mono.just(answer));
		}
	}

	@Singleton
	@Requires(property = "spec.name", value = "UnansweredCallsAdapterTests")
	static class KohaRequestTrace implements NettyClientCustomizer {
		private static final Logger log = LoggerFactory.getLogger(KohaRequestTrace.class);
		private static final String TRACE_HEADER = "X-Dcb-Test-Request-Id";

		private final ConcurrentLinkedQueue<String> requestIds = new ConcurrentLinkedQueue<>();

		void prepare(MutableHttpRequest<?> request) {
			if (KOHA_SIGN_IN_HOST.equalsIgnoreCase(request.getUri().getHost())) {
				final var id = randomUUID().toString();
				request.getHeaders().set(TRACE_HEADER, id);
				requestIds.add(id);
				log.info("Koha request {} prepared {} {}", id, request.getMethod(), request.getPath());
			}
		}

		@Override
		public NettyClientCustomizer specializeForChannel(Channel channel, ChannelRole role) {
			return new NettyClientCustomizer() {
				@Override
				public void onStreamPipelineBuilt() {
					channel.pipeline().addLast(new ClientWriteTrace());
				}
			};
		}

		private static final class ClientWriteTrace extends ChannelOutboundHandlerAdapter {
			@Override
			public void write(ChannelHandlerContext context, Object message, ChannelPromise promise) {
				final var id = message instanceof io.netty.handler.codec.http.HttpRequest request
					? request.headers().get(TRACE_HEADER) : null;
				if (id == null) {
					context.write(message, promise);
					return;
				}

				log.info("Koha request {} client write started", id);
				final var observed = promise.unvoid();
				observed.addListener(result -> {
					final var cause = result.cause();
					log.info("Koha request {} client write finished success={} errorType={}",
						id, result.isSuccess(), cause == null ? "-" : cause.getClass().getSimpleName());
				});
				context.write(message, observed);
			}
		}

		void logReceipts(MockServerClient mockServerClient) {
			if (requestIds.isEmpty()) {
				log.info("Koha sign-in test prepared no request for {}", KOHA_SIGN_IN_HOST);
			}
			for (var id = requestIds.poll(); id != null; id = requestIds.poll()) {
				try {
					// The ID lookup also finds a request whose method or path missed the expectation.
					final var receipts = mockServerClient.retrieveRecordedRequests(request().withHeader(TRACE_HEADER, id));
					log.info("Koha request {} MockServer receipts={}", id, Arrays.stream(receipts)
						.map(receipt -> receipt.getMethod().getValue() + " " + receipt.getPath().getValue())
						.toList());
				} catch (RuntimeException failure) {
					log.warn("Koha request {} MockServer receipt lookup failed errorType={}",
						id, failure.getClass().getSimpleName());
				}
			}
		}
	}
}
