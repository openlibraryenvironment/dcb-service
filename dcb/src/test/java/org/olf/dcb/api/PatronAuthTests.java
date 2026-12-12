package org.olf.dcb.api;

import static io.micronaut.http.HttpStatus.BAD_REQUEST;
import static io.micronaut.http.HttpStatus.INTERNAL_SERVER_ERROR;
import static io.micronaut.http.HttpStatus.OK;
import static io.micronaut.http.HttpStatus.UNAUTHORIZED;
import static java.util.UUID.randomUUID;
import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.hasSize;
import static org.hamcrest.Matchers.is;
import static org.hamcrest.Matchers.nullValue;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.TestInstance.Lifecycle.PER_CLASS;
import static org.mockserver.model.HttpRequest.request;
import static org.mockserver.model.JsonBody.json;
import static org.olf.dcb.security.RoleNames.ADMINISTRATOR;
import static org.olf.dcb.security.RoleNames.INTERNAL_API;
import static org.olf.dcb.test.IdentifierGenerator.generateBarcode;
import static org.olf.dcb.test.IdentifierGenerator.generateNumericLocalId;
import static org.olf.dcb.test.PublisherUtils.singleValueFrom;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import io.micronaut.core.annotation.Nullable;
import io.micronaut.core.type.Argument;
import io.micronaut.http.HttpRequest;
import io.micronaut.http.client.HttpClient;
import io.micronaut.http.client.annotation.Client;
import io.micronaut.http.client.exceptions.HttpClientResponseException;
import io.micronaut.serde.annotation.Serdeable;
import jakarta.inject.Inject;
import java.util.List;
import lombok.Builder;
import lombok.Data;
import org.jspecify.annotations.NonNull;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.mockserver.client.MockServerClient;
import org.mockserver.model.HttpResponse;
import org.olf.dcb.core.interaction.sierra.SierraApiFixtureProvider;
import org.olf.dcb.core.interaction.sierra.SierraPatronsAPIFixture;
import org.olf.dcb.core.model.DataAgency;
import org.olf.dcb.security.RoleNames;
import org.olf.dcb.security.TestStaticTokenValidator;
import org.olf.dcb.test.AgencyFixture;
import org.olf.dcb.test.HostLmsFixture;
import org.olf.dcb.test.ReferenceValueMappingFixture;
import org.slf4j.LoggerFactory;
import services.k_int.interaction.sierra.SierraTestUtils;
import services.k_int.interaction.sierra.patrons.PatronValidation;
import services.k_int.interaction.sierra.patrons.SierraPatronRecord;
import services.k_int.test.mockserver.MockServerMicronautTest;

/**
 * Checking a patron's credentials through /patron/auth and /v2/patron/auth. The two routes are
 * separate controllers, so each is tested. One class, so one application context.
 */
@MockServerMicronautTest
class PatronAuthTests {
	@TestInstance(PER_CLASS)
	@Nested
	class PatronAuthApiTests {
		private static final String HOST_LMS_CODE = "patron-auth-api-tests";
		private static final Integer LOCAL_PATRON_TYPE = 22;
		private static final int REFUSALS_BEFORE_LOCKOUT = 10;

		@Inject
		private SierraApiFixtureProvider sierraApiFixtureProvider;

		@Inject
		@Client("/")
		private HttpClient client;

		@Inject
		private HostLmsFixture hostLmsFixture;
		@Inject
		private ReferenceValueMappingFixture referenceValueMappingFixture;
		@Inject
		private AgencyFixture agencyFixture;

		private SierraPatronsAPIFixture sierraPatronsAPIFixture;
		private SierraTestUtils.MockSierraV6Host mockSierra;
		private MockServerClient mockServerClient;

		private String accessToken;


		@BeforeAll
		public void beforeAll(MockServerClient mockServerClient) {
			this.mockServerClient = mockServerClient;
			final String TOKEN = "test-token";
			final String BASE_URL = "https://patron-auth-tests.com";
			final String KEY = "patron-auth-key";
			final String SECRET = "patron-auth-secret";

			hostLmsFixture.deleteAll();

			hostLmsFixture.createSierraHostLms(HOST_LMS_CODE, KEY, SECRET, BASE_URL, "item");

			mockSierra = SierraTestUtils.mockFor(mockServerClient, BASE_URL)
				.setValidCredentials(KEY, SECRET, TOKEN, 3600);

			this.sierraPatronsAPIFixture = sierraApiFixtureProvider.patrons(mockServerClient);

			this.accessToken = "patron-auth-tests-token";

			TestStaticTokenValidator.add(accessToken, "test-admin", List.of(ADMINISTRATOR));
		}

		@BeforeEach
		public void beforeEach() {
			referenceValueMappingFixture.deleteAll();
			agencyFixture.deleteAll();
		}

		@Test
		void shouldAuthenticateWhenBarcodeAndPinMatches() {
			// Arrange
			final var agencyCode = defineAgency("BASIC/BARCODE+PIN");

			final var barcode = generateBarcode();
			final var pin = "76trombones";

			final var patronId = generateNumericLocalId();
			final var homeLibraryCode = "home-location-code";

			sierraPatronsAPIFixture.patronFoundResponse("b", barcode,
				SierraPatronRecord.builder()
					.id(patronId)
					.patronType(LOCAL_PATRON_TYPE)
					.homeLibraryCode(homeLibraryCode)
					.build());

			mockSierra.whenRequest(req -> req
					.withMethod("POST")
					.withPath("/iii/sierra-api/v6/patrons/validate")
					.withBody(json(PatronValidation.builder()
						.barcode(barcode)
						.pin(pin)
						.build())))
				.respond(HttpResponse.response().withStatusCode(200));

			savePatronTypeMappings();

			// Act
			final var response = authenticatePatron(agencyCode, barcode, pin);

			// Assert
			assertThat(response.getStatus(), is(OK));
			assertThat(response.getBody().isPresent(), is(true));

			final var verificationResponse = response.getBody().get();

			assertThat(verificationResponse.status, is("VALID"));
			assertThat(verificationResponse.localPatronId.get(0), is(patronId.toString()));
			assertThat(verificationResponse.agencyCode, is(agencyCode));
			assertThat(verificationResponse.systemCode, is(HOST_LMS_CODE));
			assertThat(verificationResponse.homeLocationCode, is(homeLibraryCode));
		}

		@Test
		void shouldAuthenticateWhenBarcodeAndNameMatches() {
			// Arrange
			final var agencyCode = defineAgency("BASIC/BARCODE+NAME");

			savePatronTypeMappings();

			final var id = generateNumericLocalId();
			final var barcode = generateBarcode();
			final var name = "Joe Bloggs";
			final var homeLocationCode = "home-location-code";

			sierraPatronsAPIFixture.patronFoundResponse("b", barcode,
				SierraPatronRecord.builder()
					.id(id)
					.patronType(LOCAL_PATRON_TYPE)
					.names(List.of(name))
					.homeLibraryCode(homeLocationCode)
					.build());

			// Act
			final var response = authenticatePatron(agencyCode, barcode, name);

			// Assert
			assertThat(response.getStatus(), is(OK));
			assertThat(response.getBody().isPresent(), is(true));

			final var verificationResponse = response.getBody().get();

			assertThat(verificationResponse.status, is("VALID"));
			assertThat(verificationResponse.localPatronId.get(0), is(id.toString()));
			assertThat(verificationResponse.agencyCode, is(agencyCode));
			assertThat(verificationResponse.systemCode, is(HOST_LMS_CODE));
			assertThat(verificationResponse.homeLocationCode, is(homeLocationCode));
		}

		@Test
		void shouldReportAnUnknownAuthMethodAsAServerErrorNotAWrongPin() {
			// Arrange
			final var agencyCode = defineAgency("UNKNOWN");

			savePatronTypeMappings();

			// Act
			final var error = assertThrows(HttpClientResponseException.class,
				() -> authenticatePatron(agencyCode, generateBarcode(), "382655gskg"));

			// Assert
			assertThat(error.getStatus(), is(INTERNAL_SERVER_ERROR));
		}

		@Test
		void shouldRefuseACredentialCheckForALibraryWhosePatronsSignInAtTheirInstitution() {
			final var agencyCode = defineAgency("saml");

			final var errors = errorsLoggedWhile(() -> {
				final var refused = assertThrows(HttpClientResponseException.class,
					() -> authenticatePatron(agencyCode, generateBarcode(), "382655gskg"));

				assertThat(refused.getStatus(), is(BAD_REQUEST));
			});

			assertThat("not a configuration error", errors, hasSize(0));
		}

		@Test
		void shouldLogAnUnknownAuthMethodOnceWithoutAStackTrace() {
			final var agencyCode = defineAgency("UNKNOWN");

			final var errors = errorsLoggedWhile(() -> assertThrows(HttpClientResponseException.class,
				() -> authenticatePatron(agencyCode, generateBarcode(), "382655gskg")));

			assertThat(errors, hasSize(1));
			assertThat("no stack trace per anonymous attempt", errors.get(0).getThrowableProxy(), nullValue());
			assertThat(errors.get(0).getFormattedMessage(), containsString("does not support auth profile \"UNKNOWN\""));
		}

		@Test
		void shouldAnswerABlankPrincipalAsAWrongPinWithoutAskingTheLibrarySystem() {
			final var agencyCode = defineAgency("BASIC/BARCODE+PIN");
			savePatronTypeMappings();

			final var barcode = generateBarcode();
			pinIsAnswered(barcode, "wrong-pin", 400);

			final var wrongPin = authenticatePatron(agencyCode, barcode, "wrong-pin");
			assertThat(wrongPin.getStatus(), is(OK));
			assertThat(wrongPin.getBody().map(VerificationResponse::getStatus).orElse(null), is("INVALID"));

			final var blanks = new java.util.ArrayList<String[]>();
			blanks.add(new String[] { "", "76trombones" });
			blanks.add(new String[] { "   ", "76trombones" });
			blanks.add(new String[] { null, "76trombones" });

			for (var blank : blanks) {
				final var asked = sierraRequests();

				final var response = authenticatePatron(agencyCode, blank[0], blank[1]);

				assertThat(response.getStatus(), is(wrongPin.getStatus()));
				assertThat(response.getBody().map(VerificationResponse::getStatus).orElse(null), is("INVALID"));
				assertThat("the library system was asked", sierraRequests(), is(asked));
			}
		}

		@Test
		void shouldRefuseABlankPinWithoutAskingTheLibrarySystem() {
			final var agencyCode = defineAgency("BASIC/BARCODE+PIN");
			savePatronTypeMappings();

			final var barcode = generateBarcode();
			sierraPatronsAPIFixture.patronFoundResponse("b", barcode,
				SierraPatronRecord.builder()
					.id(generateNumericLocalId())
					.patronType(LOCAL_PATRON_TYPE)
					.homeLibraryCode("home-location-code")
					.build());
			pinIsAnswered(barcode, "", 200);
			pinIsAnswered(barcode, "   ", 200);

			for (var pin : java.util.Arrays.asList("", "   ", null)) {
				final var asked = sierraRequests();

				final var response = authenticatePatron(agencyCode, barcode, pin);

				assertThat(response.getStatus(), is(OK));
				assertThat(response.getBody().map(VerificationResponse::getStatus).orElse(null), is("INVALID"));
				assertThat("the library system was asked", sierraRequests(), is(asked));
			}
		}

		@Test
		void shouldRefuseABlankNameForANameProfile() {
			final var agencyCode = defineAgency("BASIC/BARCODE+NAME");
			savePatronTypeMappings();

			final var barcode = generateBarcode();
			sierraPatronsAPIFixture.patronFoundResponse("b", barcode,
				SierraPatronRecord.builder()
					.id(generateNumericLocalId())
					.patronType(LOCAL_PATRON_TYPE)
					.names(List.of("Bloggs, Joe"))
					.homeLibraryCode("home-location-code")
					.build());

			for (var name : java.util.Arrays.asList("", "   ", null)) {
				final var response = authenticatePatron(agencyCode, barcode, name);

				assertThat(response.getStatus(), is(OK));
				assertThat(response.getBody().map(VerificationResponse::getStatus).orElse(null), is("INVALID"));
			}
		}

		@Test
		void shouldStopAskingTheLibrarySystemAfterTenWrongPinsForOnePatron() {
			final var agencyCode = defineAgency("BASIC/BARCODE+PIN");
			savePatronTypeMappings();

			final var barcode = generateBarcode();
			pinIsAnswered(barcode, "wrong-pin", 400);

			for (var attempt = 0; attempt < REFUSALS_BEFORE_LOCKOUT; attempt++) {
				assertThat(statusOf(authenticatePatron(agencyCode, barcode, "wrong-pin")), is("INVALID"));
			}

			final var validations = validateRequests();

			final var lockedOut = authenticatePatron(agencyCode, barcode, "wrong-pin");

			assertThat(lockedOut.getStatus(), is(OK));
			assertThat(statusOf(lockedOut), is("INVALID"));
			assertThat("the library system was asked", validateRequests(), is(validations));

			final var anotherBarcode = generateBarcode();
			pinIsAnswered(anotherBarcode, "wrong-pin", 400);

			assertThat(statusOf(authenticatePatron(agencyCode, anotherBarcode, "wrong-pin")), is("INVALID"));
			assertThat("another patron is not locked out", validateRequests(), is(validations + 1));
		}

		private static String statusOf(io.micronaut.http.HttpResponse<VerificationResponse> response) {
			return response.getBody().map(VerificationResponse::getStatus).orElse(null);
		}

		private int validateRequests() {
			return mockServerClient.retrieveRecordedRequests(request()
				.withPath("/iii/sierra-api/v6/patrons/validate")).length;
		}

		private void pinIsAnswered(String barcode, String pin, int status) {
			mockSierra.whenRequest(req -> req
					.withMethod("POST")
					.withPath("/iii/sierra-api/v6/patrons/validate")
					.withBody(json(PatronValidation.builder()
						.barcode(barcode)
						.pin(pin)
						.build())))
				.respond(HttpResponse.response().withStatusCode(status));
		}

		private int sierraRequests() {
			return mockServerClient.retrieveRecordedRequests(request().withPath("/iii/sierra-api/.*")).length;
		}

		private List<ILoggingEvent> errorsLoggedWhile(Runnable action) {
			final var rootLogger = (Logger) LoggerFactory.getLogger(org.slf4j.Logger.ROOT_LOGGER_NAME);
			final var captured = new ListAppender<ILoggingEvent>();
			captured.start();
			rootLogger.addAppender(captured);
			try {
				action.run();
			}
			finally {
				rootLogger.detachAppender(captured);
			}
			return captured.list.stream().filter(event -> event.getLevel() == Level.ERROR).toList();
		}

		private io.micronaut.http.HttpResponse<VerificationResponse> authenticatePatron(String agencyCode,
			String principle, String secret) {

			final var patronCredentials = PatronCredentials.builder()
				.agencyCode(agencyCode)
				.patronPrinciple(principle)
				.secret(secret)
				.build();

			final var postPatronAuthRequest = HttpRequest.POST("/patron/auth", patronCredentials).bearerAuth(accessToken);

			return singleValueFrom(client.exchange(postPatronAuthRequest, Argument.of(VerificationResponse.class)));
		}

		private @NonNull String defineAgency(String authProfile) {
			final var agencyCode = "agency-code";

			agencyFixture.defineAgency(DataAgency.builder()
				.id(randomUUID())
				.code(agencyCode)
				.name("Agency")
				.authProfile(authProfile)
				.hostLms(hostLmsFixture.findByCode(HOST_LMS_CODE))
				.build());

			return agencyCode;
		}

		private void savePatronTypeMappings() {
			// Without mappings finding the patron fails
			referenceValueMappingFixture.defineNumericPatronTypeRangeMapping("patron-auth-api-tests",
				LOCAL_PATRON_TYPE, LOCAL_PATRON_TYPE, "DCB", "dcb-type");
		}

		@Builder
		@Data
		@Serdeable
		public static class PatronCredentials {
			String agencyCode;
			String patronPrinciple;
			String secret;
		}

		@Data
		@Serdeable
		@Builder
		public static class VerificationResponse {
			String status;
			@Nullable List<String> localPatronId;
			@Nullable String agencyCode;
			@Nullable String systemCode;
			@Nullable String homeLocationCode;
		}
	}

	@TestInstance(PER_CLASS)
	@Nested
	class PatronAuthApiV2Tests {
		private static final String HOST_LMS_CODE = "patron-auth-api-tests";
		private static final Integer LOCAL_PATRON_TYPE = 22;
		private static final int REFUSALS_BEFORE_LOCKOUT = 10;

		@Inject
		private SierraApiFixtureProvider sierraApiFixtureProvider;
		@Inject
		@Client("/")
		private HttpClient client;
		@Inject
		private HostLmsFixture hostLmsFixture;
		@Inject
		private ReferenceValueMappingFixture referenceValueMappingFixture;
		@Inject
		private AgencyFixture agencyFixture;

		private SierraPatronsAPIFixture sierraPatronsAPIFixture;
		private SierraTestUtils.MockSierraV6Host mockSierra;
		private MockServerClient mockServerClient;

		@BeforeAll
		public void addFakeSierraApis(MockServerClient mockServerClient) {
			this.mockServerClient = mockServerClient;
			final String TOKEN = "test-token";
			final String BASE_URL = "https://patron-auth-tests.com";
			final String KEY = "patron-auth-key";
			final String SECRET = "patron-auth-secret";

			hostLmsFixture.deleteAll();

			hostLmsFixture.createSierraHostLms(HOST_LMS_CODE, KEY, SECRET, BASE_URL, "item");

			mockSierra = SierraTestUtils.mockFor(mockServerClient, BASE_URL)
				.setValidCredentials(KEY, SECRET, TOKEN, 3600);

			this.sierraPatronsAPIFixture = sierraApiFixtureProvider.patrons(mockServerClient);
		}

		@BeforeEach
		public void beforeEach() {
			referenceValueMappingFixture.deleteAll();
			agencyFixture.deleteAll();
		}

		@Test
		void shouldValidateWhenBarcodeBarcodeAndPinMatches() {
			// Arrange
			final var agencyCode = defineAgency("BASIC/BARCODE+PIN");

			final var barcode = generateBarcode();
			final var pin = "76trombones";

			mockSierra.whenRequest(req -> req
	      .withMethod("POST")
	      .withPath("/iii/sierra-api/v6/patrons/validate")
	      .withBody(json(PatronValidation.builder()
	      	.barcode(barcode)
					.pin(pin)
					.build())))
	      .respond(HttpResponse.response().withStatusCode(200));

			final var id = generateNumericLocalId();
			final var homeLibraryCode = "home-library-code";

			sierraPatronsAPIFixture.patronFoundResponse("b", barcode,
				SierraPatronRecord.builder()
					.id(id)
					.patronType(LOCAL_PATRON_TYPE)
					.names(List.of("Joe Bloggs"))
					.homeLibraryCode(homeLibraryCode)
					.build());

			savePatronTypeMappings();

			// Act
			final var username = agencyCode + "/" + barcode;

			final var response = authenticatePatron(username, pin);

			// Assert
			assertThat(response.getStatus(), is(OK));
			assertThat(response.getBody().isPresent(), is(true));

			final var verificationResponse = response.getBody().get();

			assertThat(verificationResponse.status, is("VALID"));
			assertThat(verificationResponse.username, is(username));
			assertThat(verificationResponse.uniqueIds.get(0), is(id.toString()));
			assertThat(verificationResponse.agencyCode, is(agencyCode));
			assertThat(verificationResponse.systemCode, is(HOST_LMS_CODE));
			assertThat(verificationResponse.homeLocationCode, is(homeLibraryCode));
		}

		@Test
		void shouldRefuseACredentialCheckForALibraryWhosePatronsSignInAtTheirInstitution() {
			final var agencyCode = defineAgency("saml");

			final var errors = errorsLoggedWhile(() -> {
				final var refused = assertThrows(HttpClientResponseException.class,
					() -> authenticatePatron(agencyCode + "/" + generateBarcode(), "76trombones"));

				assertThat(refused.getStatus(), is(BAD_REQUEST));
			});

			assertThat("not a configuration error", errors, hasSize(0));
		}

		@Test
		void shouldLogAnUnknownAuthMethodOnceWithoutAStackTrace() {
			final var agencyCode = defineAgency("UNKNOWN");

			final var errors = errorsLoggedWhile(() -> assertThrows(HttpClientResponseException.class,
				() -> authenticatePatron(agencyCode + "/" + generateBarcode(), "76trombones")));

			assertThat(errors, hasSize(1));
			assertThat("no stack trace per anonymous attempt", errors.get(0).getThrowableProxy(), nullValue());
			assertThat(errors.get(0).getFormattedMessage(), containsString("does not support auth profile \"UNKNOWN\""));
		}

		@Test
		void shouldAnswerABlankPrincipalAsAWrongPinWithoutAskingTheLibrarySystem() {
			final var agencyCode = defineAgency("BASIC/BARCODE+PIN");
			savePatronTypeMappings();

			final var barcode = generateBarcode();
			pinIsAnswered(barcode, "wrong-pin", 400);

			final var wrongPin = authenticatePatron(agencyCode + "/" + barcode, "wrong-pin");
			assertThat(wrongPin.getStatus(), is(OK));
			assertThat(wrongPin.getBody().map(VerificationResponse::getStatus).orElse(null), is("INVALID"));

			final var blanks = new java.util.ArrayList<String[]>();
			blanks.add(new String[] { agencyCode + "/", "76trombones" });
			blanks.add(new String[] { agencyCode + "/   ", "76trombones" });

			for (var blank : blanks) {
				final var asked = sierraRequests();

				final var response = authenticatePatron(blank[0], blank[1]);

				assertThat(response.getStatus(), is(wrongPin.getStatus()));
				assertThat(response.getBody().map(VerificationResponse::getStatus).orElse(null), is("INVALID"));
				assertThat("the library system was asked", sierraRequests(), is(asked));
			}
		}

		@Test
		void shouldRefuseABlankPinWithoutAskingTheLibrarySystem() {
			final var agencyCode = defineAgency("BASIC/BARCODE+PIN");
			savePatronTypeMappings();

			final var barcode = generateBarcode();
			sierraPatronsAPIFixture.patronFoundResponse("b", barcode,
				SierraPatronRecord.builder()
					.id(generateNumericLocalId())
					.patronType(LOCAL_PATRON_TYPE)
					.homeLibraryCode("home-location-code")
					.build());
			pinIsAnswered(barcode, "", 200);
			pinIsAnswered(barcode, "   ", 200);

			for (var pin : java.util.Arrays.asList("", "   ", null)) {
				final var asked = sierraRequests();

				final var response = authenticatePatron(agencyCode + "/" + barcode, pin);

				assertThat(response.getStatus(), is(OK));
				assertThat(response.getBody().map(VerificationResponse::getStatus).orElse(null), is("INVALID"));
				assertThat("the library system was asked", sierraRequests(), is(asked));
			}
		}

		@Test
		void shouldRefuseABlankNameForANameProfile() {
			final var agencyCode = defineAgency("BASIC/BARCODE+NAME");
			savePatronTypeMappings();

			final var barcode = generateBarcode();
			sierraPatronsAPIFixture.patronFoundResponse("b", barcode,
				SierraPatronRecord.builder()
					.id(generateNumericLocalId())
					.patronType(LOCAL_PATRON_TYPE)
					.names(List.of("Bloggs, Joe"))
					.homeLibraryCode("home-location-code")
					.build());

			for (var name : java.util.Arrays.asList("", "   ", null)) {
				final var response = authenticatePatron(agencyCode + "/" + barcode, name);

				assertThat(response.getStatus(), is(OK));
				assertThat(response.getBody().map(VerificationResponse::getStatus).orElse(null), is("INVALID"));
			}
		}

		@Test
		void shouldStopAskingTheLibrarySystemAfterTenWrongPinsForOnePatron() {
			final var agencyCode = defineAgency("BASIC/BARCODE+PIN");
			savePatronTypeMappings();

			final var barcode = generateBarcode();
			pinIsAnswered(barcode, "wrong-pin", 400);

			for (var attempt = 0; attempt < REFUSALS_BEFORE_LOCKOUT; attempt++) {
				assertThat(statusOf(authenticatePatron(agencyCode + "/" + barcode, "wrong-pin")), is("INVALID"));
			}

			final var validations = validateRequests();

			final var lockedOut = authenticatePatron(agencyCode + "/" + barcode, "wrong-pin");

			assertThat(lockedOut.getStatus(), is(OK));
			assertThat(statusOf(lockedOut), is("INVALID"));
			assertThat("the library system was asked", validateRequests(), is(validations));

			final var anotherBarcode = generateBarcode();
			pinIsAnswered(anotherBarcode, "wrong-pin", 400);

			assertThat(statusOf(authenticatePatron(agencyCode + "/" + anotherBarcode, "wrong-pin")), is("INVALID"));
			assertThat("another patron is not locked out", validateRequests(), is(validations + 1));
		}

		private static String statusOf(io.micronaut.http.HttpResponse<VerificationResponse> response) {
			return response.getBody().map(VerificationResponse::getStatus).orElse(null);
		}

		private int validateRequests() {
			return mockServerClient.retrieveRecordedRequests(request()
				.withPath("/iii/sierra-api/v6/patrons/validate")).length;
		}

		private void pinIsAnswered(String barcode, String pin, int status) {
			mockSierra.whenRequest(req -> req
					.withMethod("POST")
					.withPath("/iii/sierra-api/v6/patrons/validate")
					.withBody(json(PatronValidation.builder()
						.barcode(barcode)
						.pin(pin)
						.build())))
				.respond(HttpResponse.response().withStatusCode(status));
		}

		private int sierraRequests() {
			return mockServerClient.retrieveRecordedRequests(request().withPath("/iii/sierra-api/.*")).length;
		}

		private List<ILoggingEvent> errorsLoggedWhile(Runnable action) {
			final var rootLogger = (Logger) LoggerFactory.getLogger(org.slf4j.Logger.ROOT_LOGGER_NAME);
			final var captured = new ListAppender<ILoggingEvent>();
			captured.start();
			rootLogger.addAppender(captured);
			try {
				action.run();
			}
			finally {
				rootLogger.detachAppender(captured);
			}
			return captured.list.stream().filter(event -> event.getLevel() == Level.ERROR).toList();
		}

		@Test
		void shouldRefuseAnAnonymousLookup() {
			final var agencyCode = defineAgency("BASIC/BARCODE+PIN");

			final var lookupRequest = HttpRequest.POST("/v2/patron/auth/lookup",
				V2PatronCredentials.builder().principal(agencyCode + "/" + generateBarcode()).build());

			final var exception = assertThrows(HttpClientResponseException.class,
				() -> singleValueFrom(client.exchange(lookupRequest, Argument.of(VerificationResponse.class))));

			// DcbAuthorizationExceptionHandler answers a request with no Authorization header with 400
			assertThat(exception.getStatus(), is(BAD_REQUEST));
		}

		@Test
		void shouldRefuseALookupWithADiscoveryCredential() {
			final var agencyCode = defineAgency("BASIC/BARCODE+PIN");

			final var accessToken = "patron-auth2-lookup-discovery-token";

			TestStaticTokenValidator.add(accessToken, "patron-auth2-lookup-discovery",
				List.of(RoleNames.DISCOVERY_SERVICE));

			final var lookupRequest = HttpRequest.POST("/v2/patron/auth/lookup",
					V2PatronCredentials.builder().principal(agencyCode + "/" + generateBarcode()).build())
				.bearerAuth(accessToken);

			final var exception = assertThrows(HttpClientResponseException.class,
				() -> singleValueFrom(client.exchange(lookupRequest, Argument.of(VerificationResponse.class))));

			assertThat(exception.getStatus(), is(UNAUTHORIZED));
		}

		@Test
		void shouldLookUpAPatronForAnInternalApiCaller() {
			// Arrange
			final var agencyCode = defineAgency("BASIC/BARCODE+PIN");
			final var barcode = generateBarcode();
			final var id = generateNumericLocalId();

			sierraPatronsAPIFixture.patronFoundResponse("u", barcode,
				SierraPatronRecord.builder()
					.id(id)
					.patronType(LOCAL_PATRON_TYPE)
					.barcodes(List.of(barcode))
					.names(List.of("Joe Bloggs"))
					.homeLibraryCode("home-library-code")
					.build());

			savePatronTypeMappings();

			final var accessToken = "patron-auth2-lookup-internal-token";

			TestStaticTokenValidator.add(accessToken, "patron-auth2-lookup-internal", List.of(INTERNAL_API));

			// Act
			final var response = singleValueFrom(client.exchange(
				HttpRequest.POST("/v2/patron/auth/lookup",
						V2PatronCredentials.builder().principal(agencyCode + "/" + barcode).build())
					.bearerAuth(accessToken),
				Argument.of(VerificationResponse.class)));

			// Assert
			assertThat(response.getStatus(), is(OK));
			assertThat(response.getBody().map(VerificationResponse::getStatus).orElse(null), is("VALID"));
		}

		private io.micronaut.http.@NonNull HttpResponse<VerificationResponse> authenticatePatron(String username, String pin) {
			final var accessToken = "patron-auth2-test-internal-token";

			// The validator refuses a token added twice, and more than one test signs in
			TestStaticTokenValidator.invalidateToken(accessToken);
			TestStaticTokenValidator.add(accessToken, "patron-auth2-test-internal", List.of(INTERNAL_API));

			final var patronCredentials = V2PatronCredentials.builder()
				.principal(username)
				.credentials(pin)
				.build();

			final var postPatronAuthRequest = HttpRequest.POST("/v2/patron/auth", patronCredentials)
				.bearerAuth(accessToken);

			return singleValueFrom(client.exchange(postPatronAuthRequest, Argument.of(VerificationResponse.class)));
		}

		private String defineAgency(String authProfile) {
			final var agencyCode = "agency-code";

			agencyFixture.defineAgency(DataAgency.builder()
				.id(randomUUID())
				.code(agencyCode)
				.name("Agency")
				.authProfile(authProfile)
				.hostLms(hostLmsFixture.findByCode(HOST_LMS_CODE))
				.build());

			return agencyCode;
		}

		private void savePatronTypeMappings() {
			// Without mappings finding the patron fails
			referenceValueMappingFixture.defineNumericPatronTypeRangeMapping("patron-auth-api-tests",
				LOCAL_PATRON_TYPE, LOCAL_PATRON_TYPE, "DCB", "dcb-type");
		}

		@Builder
		@Data
		@Serdeable
		public static class V2PatronCredentials {
			String principal;
			String credentials;
		}

		@Data
		@Serdeable
		@Builder
		public static class VerificationResponse {
			String status;
			String username;
			@Nullable List<String> uniqueIds;
			@Nullable String agencyCode;
			@Nullable String systemCode;
			@Nullable String homeLocationCode;
		}
	}
}
