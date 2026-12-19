package org.olf.dcb.core.interaction.sierra;

import static java.lang.Integer.parseInt;
import static java.time.ZoneOffset.UTC;
import static java.time.temporal.ChronoUnit.DAYS;
import static java.util.Collections.emptyList;
import static java.util.UUID.randomUUID;
import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.allOf;
import static org.hamcrest.Matchers.contains;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.equalToIgnoringCase;
import static org.hamcrest.Matchers.hasEntry;
import static org.hamcrest.Matchers.hasItem;
import static org.hamcrest.Matchers.hasProperty;
import static org.hamcrest.Matchers.hasSize;
import static org.hamcrest.Matchers.instanceOf;
import static org.hamcrest.Matchers.is;
import static org.hamcrest.Matchers.not;
import static org.hamcrest.Matchers.notNullValue;
import static org.hamcrest.Matchers.nullValue;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.TestInstance.Lifecycle.PER_CLASS;
import static org.mockserver.matchers.Times.once;
import static org.mockserver.matchers.Times.unlimited;
import static org.mockserver.model.HttpRequest.request;
import static org.mockserver.model.JsonBody.json;
import static org.mockserver.verify.VerificationTimes.exactly;
import static org.olf.dcb.core.interaction.HostLmsItem.ITEM_AVAILABLE;
import static org.olf.dcb.core.interaction.HostLmsItem.ITEM_LOANED;
import static org.olf.dcb.core.interaction.HostLmsItem.ITEM_MISSING;
import static org.olf.dcb.core.interaction.HostLmsItem.ITEM_ON_HOLDSHELF;
import static org.olf.dcb.core.interaction.HostLmsRequest.HOLD_CONFIRMED;
import static org.olf.dcb.core.interaction.HostLmsRequest.HOLD_PLACED;
import static org.olf.dcb.core.interaction.sierra.Paths.itemCheckoutPath;
import static org.olf.dcb.core.interaction.sierra.Paths.itemPath;
import static org.olf.dcb.core.interaction.sierra.Paths.patronCheckoutPath;
import static org.olf.dcb.core.interaction.sierra.Paths.patronPath;
import static org.olf.dcb.core.interaction.sierra.Paths.renewalPath;
import static org.olf.dcb.core.model.PatronRequest.Status.LOANED;
import static org.olf.dcb.core.model.PatronRequest.Status.READY_FOR_PICKUP;
import static org.olf.dcb.core.model.PatronRequest.Status.REQUEST_PLACED_AT_BORROWING_AGENCY;
import static org.olf.dcb.core.model.WorkflowConstants.EXPEDITED_WORKFLOW;
import static org.olf.dcb.core.model.WorkflowConstants.PICKUP_ANYWHERE_WORKFLOW;
import static org.olf.dcb.test.IdentifierGenerator.generateBarcode;
import static org.olf.dcb.test.IdentifierGenerator.generateNumericLocalIdAsString;
import static org.olf.dcb.test.MockServerCommonResponses.okJson;
import static org.olf.dcb.test.MockServerCommonResponses.unauthorised;
import static org.olf.dcb.test.PublisherUtils.singleValueFrom;
import static org.olf.dcb.test.matchers.HostLmsRequestMatchers.hasNoLocalId;
import static org.olf.dcb.test.matchers.HostLmsRequestMatchers.hasNoRequestedItemBarcode;
import static org.olf.dcb.test.matchers.HostLmsRequestMatchers.hasNoRequestedItemId;
import static org.olf.dcb.test.matchers.HostLmsRequestMatchers.hasNoStatus;
import static org.olf.dcb.test.matchers.HostLmsRequestMatchers.hasRequestedItemBarcode;
import static org.olf.dcb.test.matchers.HostLmsRequestMatchers.hasRequestedItemId;
import static org.olf.dcb.test.matchers.LocalRequestMatchers.hasLocalStatus;
import static org.olf.dcb.test.matchers.PatronRequestAuditMatchers.briefDescriptionContains;
import static org.olf.dcb.test.matchers.ThrowableMatchers.messageContains;
import static org.olf.dcb.test.matchers.interaction.HostLmsItemMatchers.hasBarcode;
import static org.olf.dcb.test.matchers.interaction.HostLmsItemMatchers.hasLocalId;
import static org.olf.dcb.test.matchers.interaction.HostLmsItemMatchers.hasRawStatus;
import static org.olf.dcb.test.matchers.interaction.HostLmsItemMatchers.hasRenewalCount;
import static org.olf.dcb.test.matchers.interaction.HostLmsItemMatchers.hasStatus;
import static org.olf.dcb.test.matchers.interaction.HttpResponseProblemMatchers.hasHttpVersion;
import static org.olf.dcb.test.matchers.interaction.HttpResponseProblemMatchers.hasJsonResponseBodyProperty;
import static org.olf.dcb.test.matchers.interaction.HttpResponseProblemMatchers.hasMessageForRequest;
import static org.olf.dcb.test.matchers.interaction.HttpResponseProblemMatchers.hasNoRequestBody;
import static org.olf.dcb.test.matchers.interaction.HttpResponseProblemMatchers.hasRequestMethod;
import static org.olf.dcb.test.matchers.interaction.HttpResponseProblemMatchers.hasRequestUrl;
import static org.olf.dcb.test.matchers.interaction.HttpResponseProblemMatchers.hasResponseStatusCode;
import static org.olf.dcb.test.matchers.interaction.PatronMatchers.hasCanonicalPatronType;
import static org.olf.dcb.test.matchers.interaction.PatronMatchers.hasHomeLibraryCode;
import static org.olf.dcb.test.matchers.interaction.PatronMatchers.hasLocalBarcodes;
import static org.olf.dcb.test.matchers.interaction.PatronMatchers.hasLocalIds;
import static org.olf.dcb.test.matchers.interaction.PatronMatchers.hasLocalNames;
import static org.olf.dcb.test.matchers.interaction.PatronMatchers.hasLocalPatronType;
import static org.olf.dcb.test.matchers.interaction.PatronMatchers.isBlocked;
import static org.olf.dcb.test.matchers.interaction.PatronMatchers.isNotDeleted;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.classic.spi.IThrowableProxy;
import ch.qos.logback.core.read.ListAppender;
import io.micronaut.context.BeanContext;
import io.micronaut.http.client.HttpClient;
import io.micrometer.core.instrument.MeterRegistry;
import jakarta.inject.Inject;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;
import java.util.stream.IntStream;
import lombok.SneakyThrows;
import lombok.extern.slf4j.Slf4j;
import org.hamcrest.Matcher;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockserver.client.MockServerClient;
import org.mockserver.model.HttpRequest;
import org.mockserver.model.HttpResponse;
import org.mockserver.model.MediaType;
import org.mockserver.verify.VerificationTimes;
import org.olf.dcb.core.interaction.CheckInItemCommand;
import org.olf.dcb.core.interaction.CheckoutItemCommand;
import org.olf.dcb.core.interaction.ConfigurationReport;
import org.olf.dcb.core.interaction.HostLmsClient;
import org.olf.dcb.core.interaction.HostLmsClient.CanonicalItemState;
import org.olf.dcb.core.interaction.HostLmsItem;
import org.olf.dcb.core.interaction.HostLmsRenewal;
import org.olf.dcb.core.interaction.HostLmsRequest;
import org.olf.dcb.core.interaction.MappingValueCheck;
import org.olf.dcb.core.interaction.MappingVocabulary;
import org.olf.dcb.core.interaction.PingResponse;
import org.olf.dcb.core.interaction.PlaceHoldRequestParameters;
import org.olf.dcb.core.interaction.RenewalBlockingHolds;
import org.olf.dcb.core.interaction.RenewalRefusal;
import org.olf.dcb.core.interaction.SupplierRefusedRequestProblem;
import org.olf.dcb.core.model.DataAgency;
import org.olf.dcb.core.model.DataHostLms;
import org.olf.dcb.core.model.PatronIdentity;
import org.olf.dcb.core.model.PatronRequest;
import org.olf.dcb.core.model.SupplierRequest;
import org.olf.dcb.request.fulfilment.RequestWorkflowContextHelper;
import org.olf.dcb.request.workflow.ExpeditedCheckoutTransition;
import org.olf.dcb.request.workflow.HandleBorrowerItemLoaned;
import org.olf.dcb.request.workflow.PatronRequestStateTransition;
import org.olf.dcb.storage.AlarmRepository;
import org.olf.dcb.test.AgencyFixture;
import org.olf.dcb.test.HostLmsFixture;
import org.olf.dcb.test.PatronFixture;
import org.olf.dcb.test.PatronRequestsFixture;
import org.olf.dcb.test.ReferenceValueMappingFixture;
import org.olf.dcb.test.SupplierRequestsFixture;
import org.olf.dcb.test.matchers.HostLmsRequestMatchers;
import org.olf.dcb.test.matchers.LocalRequestMatchers;
import org.slf4j.LoggerFactory;
import org.zalando.problem.ThrowableProblem;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import services.k_int.interaction.sierra.CheckoutEntry;
import services.k_int.interaction.sierra.FixedField;
import services.k_int.interaction.sierra.SierraCodeTuple;
import services.k_int.interaction.sierra.SierraTestUtils;
import services.k_int.interaction.sierra.SierraTestUtils.MockSierraV6Host;
import services.k_int.interaction.sierra.holds.SierraPatronHold;
import services.k_int.interaction.sierra.patrons.Block;
import services.k_int.interaction.sierra.patrons.ItemPatch;
import services.k_int.interaction.sierra.patrons.PatronValidation;
import services.k_int.interaction.sierra.patrons.SierraPatronRecord;
import services.k_int.test.mockserver.MockServerMicronautTest;
import services.k_int.utils.UUIDUtils;

/**
 * The Sierra adapter's calls against MockServer. One class, so one application context. Classes that
 * need settings of their own stay apart.
 */
@Slf4j
@MockServerMicronautTest
class SierraHostLmsClientTests {
	@TestInstance(PER_CLASS)
	@Nested
	class SierraConfigurationReportTests {
		private static final String HOST_LMS_CODE = "sierra-configuration";
		private static final String BASE_URL = "https://sierra-configuration-tests.com";
		private static final String HTTP_HOST_LMS_CODE = "sierra-configuration-http";
		private static final String HTTP_BASE_URL = "http://sierra-configuration-http-tests.com";
		private static final String LOAN_POLICY_HOST_LMS_CODE = "sierra-configuration-loan-policy";

		@Inject
		private HostLmsFixture hostLmsFixture;

		@BeforeAll
		void beforeAll(MockServerClient mockServerClient) {
			SierraTestUtils.mockFor(mockServerClient, BASE_URL)
				.setValidCredentials("key", "secret", "token", 3600);

			hostLmsFixture.deleteAll();
			hostLmsFixture.createSierraHostLms(HOST_LMS_CODE, "key", "secret", BASE_URL, "item");

			SierraTestUtils.mockFor(mockServerClient, HTTP_BASE_URL)
				.setValidCredentials("key", "secret", "token", 3600);

			hostLmsFixture.createSierraHostLms(HTTP_HOST_LMS_CODE, "key", "secret", HTTP_BASE_URL, "item");

			final var loanPolicyConfig = new HashMap<String, Object>(Map.of("key", "key", "secret", "secret",
				"base-url", BASE_URL, "default-agency-code", "default-agency-code"));
			loanPolicyConfig.put(SierraLocationLoanPolicy.SETTING,
				new LinkedHashMap<>(Map.of("ref", "REFERENCE_ONLY", "rare", "NOT_LENT")));
			hostLmsFixture.createSierraHostLms(LOAN_POLICY_HOST_LMS_CODE, loanPolicyConfig);

			// Two pages, so a location on the second is only found by following the paging
			mockServerClient.when(branchesPage("0"))
				.respond(okJson(Map.of("total", 2, "start", 0, "entries", List.of(Map.of(
					"id", "1", "name", "Main",
					"locations", List.of(Map.of("code", "mainf", "name", "Main fiction")))))));

			mockServerClient.when(branchesPage("1"))
				.respond(okJson(Map.of("total", 2, "start", 1, "entries", List.of(Map.of(
					"id", "2", "name", "East",
					"locations", List.of(Map.of("code", "eastj ", "name", "East juvenile")))))));

			mockServerClient.when(request().withMethod("GET").withPath("/iii/sierra-api/v6/patrons/metadata"))
				.respond(okJson(List.of(
					Map.of("field", "patronType", "values", List.of(Map.of("code", 3, "desc", "Adult"))),
					Map.of("field", "pMessage", "values", List.of(Map.of("code", "f", "desc", "Fines"))))));
		}

		@Test
		void shouldFindALocationOnALaterBranchPage() {
			assertThat(resultOf(MappingVocabulary.LOCATION, "eastj"), is(MappingValueCheck.Result.PRESENT));
			assertThat(resultOf(MappingVocabulary.LOCATION, "westa"), is(MappingValueCheck.Result.MISSING));
		}

		@Test
		void shouldReadPatronTypesAsTheNumbersDcbMapsOn() {
			assertThat(resultOf(MappingVocabulary.PATRON_TYPE, "3"), is(MappingValueCheck.Result.PRESENT));

			// A code from another metadata field is not a patron type
			assertThat(resultOf(MappingVocabulary.PATRON_TYPE, "f"), is(MappingValueCheck.Result.MISSING));
		}

		@Test
		void shouldSayItemTypesCannotBeRead() {
			assertThat(resultOf(MappingVocabulary.ITEM_TYPE, "1"), is(MappingValueCheck.Result.NOT_SUPPORTED));

			final var report = client().checkConfiguration().block();

			assertThat(report.status(), is(ConfigurationReport.Status.CHECKED));
			assertThat(report.vocabularies().stream()
				.filter(vocabulary -> "Item types".equals(vocabulary.name()))
				.findFirst().orElseThrow().entries().isEmpty(), is(true));
		}

		@Test
		void shouldReportABaseUrlThatIsNotHttps() {
			final var check = baseUrlCheck(HTTP_HOST_LMS_CODE);

			assertThat(check.result(), is(ConfigurationReport.CheckResult.MISSING));
			assertThat(check.configuredValue(), is("http"));
			assertThat(check.detail(), containsString("must use https"));
		}

		@Test
		void shouldPassAnHttpsBaseUrl() {
			final var check = baseUrlCheck(HOST_LMS_CODE);

			assertThat(check.result(), is(ConfigurationReport.CheckResult.PRESENT));
			assertThat(check.configuredValue(), is("https"));
		}

		@Test
		void shouldListAStoredLocationLoanPolicyThatIsNotALoanPolicy() {
			final var check = checkOf(LOAN_POLICY_HOST_LMS_CODE, SierraLocationLoanPolicy.SETTING);

			assertThat(check.result(), is(ConfigurationReport.CheckResult.MISSING));
			assertThat(check.configuredValue(), is("rare=NOT_LENT"));
			assertThat(check.detail(), containsString("REFERENCE_ONLY"));
		}

		@Test
		void shouldSayWhenNoLocationLoanPoliciesAreSet() {
			final var check = checkOf(HOST_LMS_CODE, SierraLocationLoanPolicy.SETTING);

			assertThat(check.result(), is(ConfigurationReport.CheckResult.NOT_CONFIGURED));
		}

		private ConfigurationReport.Check baseUrlCheck(String hostLmsCode) {
			return checkOf(hostLmsCode, "base-url");
		}

		private ConfigurationReport.Check checkOf(String hostLmsCode, String setting) {
			final var report = hostLmsFixture.createClient(hostLmsCode).checkConfiguration().block();

			assertThat(report.status(), is(ConfigurationReport.Status.CHECKED));

			return report.checks().stream()
				.filter(check -> setting.equals(check.setting()))
				.findFirst()
				.orElseThrow();
		}

		private static org.mockserver.model.HttpRequest branchesPage(String offset) {
			return request().withMethod("GET")
				.withPath("/iii/sierra-api/v6/branches")
				.withQueryStringParameter("offset", offset);
		}

		private MappingValueCheck.Result resultOf(MappingVocabulary vocabulary, String value) {
			return client().checkMappingValue(vocabulary, value).block().result();
		}

		private HostLmsClient client() {
			return hostLmsFixture.createClient(HOST_LMS_CODE);
		}
	}

	/**
	 * What a Sierra call leaves in the log, and in the problem it raises when it fails. The PIN,
	 * a patron's or an item's barcode, the name a patron signs in with and the API token appear in
	 * neither, at any level.
	 */
	@TestInstance(PER_CLASS)
	@Nested
	class SierraCredentialLoggingTests {
		private static final String HOST_LMS_CODE = "sierra-credential-logging";
		private static final String BASE_URL = "https://sierra-credential-logging-tests.com";
		private static final String KEY = "sierra-key";
		private static final String SECRET = "sierra-secret-6021";
		private static final String TOKEN = "sierra-token-9917";

		private static final String PATRON_BARCODE = "barcode-16180";
		private static final String PATRON_PIN = "pin-27182";
		private static final String PATRON_NAME = "Lovelace";
		private static final int LOCAL_PATRON_TYPE = 15;

		private static final String PIN_HOST_LMS_CODE = "sierra-credential-logging-pin";
		private static final String VIRTUAL_PATRON_PIN = "virtual-pin-14142";

		private static final String ITEM_ID = "7231498";
		private static final String ITEM_BARCODE = "item-barcode-57721";

		@Inject
		private SierraApiFixtureProvider sierraApiFixtureProvider;

		@Inject
		private HostLmsFixture hostLmsFixture;

		@Inject
		private ReferenceValueMappingFixture referenceValueMappingFixture;

		private MockServerClient mockServerClient;
		private MockSierraV6Host mockSierra;
		private SierraPatronsAPIFixture sierraPatronsAPIFixture;
		private SierraItemsAPIFixture sierraItemsAPIFixture;

		private final List<Logger> loggers = List.of(
			(Logger) LoggerFactory.getLogger("org.olf.dcb.core.interaction.sierra"),
			(Logger) LoggerFactory.getLogger("services.k_int.interaction.sierra"));
		private final List<Level> previousLevels = new ArrayList<>();
		private final ListAppender<ILoggingEvent> captured = new ListAppender<>();

		@BeforeAll
		void beforeAll(MockServerClient mockServerClient) {
			this.mockServerClient = mockServerClient;

			sierraPatronsAPIFixture = sierraApiFixtureProvider.patrons(mockServerClient, null);
			sierraItemsAPIFixture = sierraApiFixtureProvider.items(mockServerClient, null);
		}

		@BeforeEach
		void beforeEach() {
			mockServerClient.reset();

			mockSierra = SierraTestUtils.mockFor(mockServerClient, BASE_URL)
				.setValidCredentials(KEY, SECRET, TOKEN, 3600);

			hostLmsFixture.deleteAll();
			hostLmsFixture.createSierraHostLms(HOST_LMS_CODE, KEY, SECRET, BASE_URL, "item");

			referenceValueMappingFixture.deleteAll();
			referenceValueMappingFixture.defineNumericPatronTypeRangeMapping(HOST_LMS_CODE,
				LOCAL_PATRON_TYPE, LOCAL_PATRON_TYPE, "DCB", "dcb-type");

			// Every level: the rule is about what reaches any log, not only what reaches ERROR
			previousLevels.clear();
			captured.list.clear();
			captured.start();

			for (Logger logger : loggers) {
				previousLevels.add(logger.getLevel());
				logger.setLevel(Level.TRACE);
				logger.addAppender(captured);
			}
		}

		@AfterEach
		void afterEach() {
			for (int index = 0; index < loggers.size(); index++) {
				loggers.get(index).detachAppender(captured);
				loggers.get(index).setLevel(previousLevels.get(index));
			}
		}

		@Test
		void shouldNotLogThePinBarcodeOrTokenWhenAPatronSignsIn() {
			patronExists();
			validationRespondsWith(200);

			final var patron = patronAuth("BASIC/BARCODE+PIN", PATRON_PIN);

			assertThat(patron, is(notNullValue()));
			assertNothingSecretLogged(PATRON_PIN);
		}

		@Test
		void shouldNotLogThePinOrBarcodeWhenSierraRefusesThePin() {
			patronExists();
			validationRespondsWith(400);

			final var patron = patronAuth("BASIC/BARCODE+PIN", PATRON_PIN);

			assertThat(patron, is(nullValue()));
			assertNothingSecretLogged(PATRON_PIN);
		}

		@Test
		void shouldNotLogTheNameOrBarcodeWhenAPatronSignsInByName() {
			patronExists();

			final var patron = patronAuth("BASIC/BARCODE+NAME", PATRON_NAME);

			assertThat(patron, is(notNullValue()));
			assertNothingSecretLogged(PATRON_NAME);
		}

		@Test
		void shouldNotLogTheBarcodeWhenNoPatronIsFound() {
			sierraPatronsAPIFixture.patronNotFoundResponse("b", PATRON_BARCODE);

			final var patron = patronAuth("BASIC/BARCODE+NAME", PATRON_NAME);

			assertThat(patron, is(nullValue()));
			assertNothingSecretLogged(PATRON_NAME);
		}

		@Test
		void shouldNotRecordTheVirtualPatronPinOrBarcodeWhenSierraRefusesToCreateThePatron() {
			hostLmsFixture.createSierraHostLms(PIN_HOST_LMS_CODE, Map.of("key", KEY, "secret", SECRET,
				"base-url", BASE_URL, "virtual-patron-pin", VIRTUAL_PATRON_PIN));

			final var uniqueId = "unique-id-31415";
			sierraPatronsAPIFixture.postPatronErrorResponse(uniqueId);

			final var client = hostLmsFixture.createClient(PIN_HOST_LMS_CODE);

			final var problem = assertThrows(ThrowableProblem.class,
				() -> singleValueFrom(client.createPatron(org.olf.dcb.core.interaction.Patron.builder()
					.uniqueIds(List.of(uniqueId))
					.localPatronType(String.valueOf(LOCAL_PATRON_TYPE))
					.localBarcodes(List.of(PATRON_BARCODE))
					.build())));

			assertNothingSecretRecorded(problem, VIRTUAL_PATRON_PIN);
			assertNothingSecretLogged(VIRTUAL_PATRON_PIN);
		}

		@Test
		void shouldSendButNotLogTheVirtualPatronPinWhenSierraRefusesToSetIt() {
			hostLmsFixture.createSierraHostLms(PIN_HOST_LMS_CODE, Map.of("key", KEY, "secret", SECRET,
				"base-url", BASE_URL, "virtual-patron-pin", VIRTUAL_PATRON_PIN));

			referenceValueMappingFixture.defineNumericPatronTypeRangeMapping(PIN_HOST_LMS_CODE,
				LOCAL_PATRON_TYPE, LOCAL_PATRON_TYPE, "DCB", "dcb-type");

			final var localPatronId = "1000079";
			final var borrowerLocalId = "4471";

			sierraPatronsAPIFixture.patronsQueryFoundResponse(borrowerLocalId + "@credential-agency", localPatronId);
			sierraPatronsAPIFixture.mockGetPatronById(localPatronId, SierraPatronRecord.builder()
				.id(Integer.parseInt(localPatronId))
				.patronType(LOCAL_PATRON_TYPE)
				.homeLibraryCode("home-library")
				// Not near expiry, so the only update is the PIN's
				.expirationDate(LocalDate.now(ZoneOffset.UTC).plusYears(5).toString())
				.build());

			mockSierra.whenRequest(req -> req
					.withMethod("PUT")
					.withPath("/iii/sierra-api/v6/patrons/" + localPatronId))
				.respond(SierraMockServerResponses.serverError());

			final var borrower = org.olf.dcb.core.model.Patron.builder()
				.patronIdentities(List.of(PatronIdentity.builder()
					.localId(borrowerLocalId)
					.homeIdentity(true)
					.resolvedAgency(DataAgency.builder().code("credential-agency").build())
					.build()))
				.build();

			final var client = hostLmsFixture.createClient(PIN_HOST_LMS_CODE);

			// A refused PIN is logged and the virtual patron still used
			assertThat(singleValueFrom(client.findVirtualPatron(borrower)), notNullValue());

			sierraPatronsAPIFixture.verifyUpdatePatronRequestBody(localPatronId,
				"{\"pin\": \"%s\"}".formatted(VIRTUAL_PATRON_PIN));
			assertNothingSecretLogged(VIRTUAL_PATRON_PIN);
		}

		@Test
		void shouldRecordWhereAPatronLookupFailedButNotTheBarcodeItLookedFor() {
			mockSierra.whenRequest(req -> req
					.withMethod("GET")
					.withPath("/iii/sierra-api/v6/patrons/find"))
				.respond(HttpResponse.response()
					.withStatusCode(500)
					.withContentType(MediaType.APPLICATION_JSON)
					.withBody("{\"message\": \"No patron with barcode %s\"}".formatted(PATRON_BARCODE)));

			final var client = hostLmsFixture.createClient(HOST_LMS_CODE);

			final var problem = assertThrows(ThrowableProblem.class,
				() -> singleValueFrom(client.patronAuth("BASIC/BARCODE+NAME", PATRON_BARCODE, PATRON_NAME)));

			assertThat(problem, allOf(
				hasRequestMethod("GET"),
				hasRequestUrl(BASE_URL + "/iii/sierra-api/v6/patrons/find"),
				hasResponseStatusCode(500)));

			assertNothingSecretRecorded(problem, PATRON_NAME);
			assertNothingSecretLogged(PATRON_NAME);
		}

		@Test
		void shouldRecordWhereACheckInFailedButNotTheItemBarcode() {
			mockSierra.whenRequest(req -> req
					.withMethod("DELETE")
					.withPath("/iii/sierra-api/v6/items/checkouts/" + ITEM_BARCODE))
				.respond(SierraMockServerResponses.serverError());

			final var client = hostLmsFixture.createClient(HOST_LMS_CODE);

			final var problem = assertThrows(ThrowableProblem.class,
				() -> singleValueFrom(client.checkInItem(CheckInItemCommand.builder()
					.itemId(ITEM_ID)
					.itemBarcode(ITEM_BARCODE)
					.build())));

			assertThat(problem, allOf(
				hasMessageForRequest("DELETE", "/iii/sierra-api/v6/items/checkouts/barcode-withheld"),
				hasResponseStatusCode(500),
				hasJsonResponseBodyProperty("code", 109),
				hasJsonResponseBodyProperty("name", "Internal server error")));

			assertNothingSecretRecorded(problem, ITEM_BARCODE);
			assertNothingSecretLogged(ITEM_BARCODE);
		}

		@Test
		void shouldRecordWhereACheckoutFailedButNotTheBarcodesOrPinItSent() {
			hostLmsFixture.createSierraHostLms(PIN_HOST_LMS_CODE, Map.of("key", KEY, "secret", SECRET,
				"base-url", BASE_URL, "virtual-patron-pin", VIRTUAL_PATRON_PIN));

			// Already available, so the refused checkout has no status to put back
			sierraItemsAPIFixture.mockGetItemById(ITEM_ID, SierraItem.builder()
				.id(ITEM_ID)
				.barcode(ITEM_BARCODE)
				.statusCode("-")
				.build());

			sierraItemsAPIFixture.mockUpdateItem(ITEM_ID);

			mockSierra.whenRequest(req -> req
					.withMethod("POST")
					.withPath("/iii/sierra-api/v6/patrons/checkout"))
				.respond(SierraMockServerResponses.serverError());

			final var client = hostLmsFixture.createClient(PIN_HOST_LMS_CODE);

			final var problem = assertThrows(ThrowableProblem.class,
				() -> singleValueFrom(client.checkOutItemToPatron(CheckoutItemCommand.builder()
					.itemId(ITEM_ID)
					.itemBarcode(ITEM_BARCODE)
					.patronBarcode(PATRON_BARCODE)
					.localRequestId("4416")
					.virtualPatron(true)
					.build())));

			assertThat(problem, allOf(
				hasRequestMethod("POST"),
				hasRequestUrl(BASE_URL + "/iii/sierra-api/v6/patrons/checkout"),
				hasNoRequestBody(),
				hasResponseStatusCode(500)));

			assertNothingSecretRecorded(problem, VIRTUAL_PATRON_PIN);
			assertNothingSecretRecorded(problem, ITEM_BARCODE);
			assertNothingSecretLogged(VIRTUAL_PATRON_PIN);
			assertNothingSecretLogged(ITEM_BARCODE);
		}

		@Test
		void shouldRecordWhySierraRefusedAHoldButNotTheItemBarcodeOrTheHoldNote() {
			final var localPatronId = "1000077";
			final var patronRequestId = "6d1f0f0e-5d0a-4a7e-9b8c-2f7d1c3e4a5b";

			sierraPatronsAPIFixture.mockNoHoldsForPatron(localPatronId);
			sierraPatronsAPIFixture.thisRecordIsNotAvailableResponse(localPatronId, "i");

			sierraItemsAPIFixture.mockGetItemById(ITEM_ID, SierraItem.builder()
				.id(ITEM_ID)
				.barcode(ITEM_BARCODE)
				.statusCode("-")
				.build());

			final var client = hostLmsFixture.createClient(HOST_LMS_CODE);

			final var problem = assertThrows(ThrowableProblem.class,
				() -> singleValueFrom(client.placeHoldRequestAtSupplyingAgency(PlaceHoldRequestParameters.builder()
					.localItemId(ITEM_ID)
					.localPatronId(localPatronId)
					.patronRequestId(patronRequestId)
					.note("Consortial Hold. tno=%s %s".formatted(patronRequestId, PATRON_BARCODE))
					.build())));

			assertThat(problem, allOf(
				hasRequestMethod("POST"),
				hasNoRequestBody(),
				hasJsonResponseBodyProperty("code", 132),
				hasJsonResponseBodyProperty("description", "This record is not available")));

			assertNothingSecretRecorded(problem, ITEM_BARCODE);
			assertNothingSecretLogged(ITEM_BARCODE);
		}

		@Test
		void shouldNotLogTheItemBarcodeWhenAnItemIsCheckedIn() {
			mockSierra.whenRequest(req -> req
					.withMethod("DELETE")
					.withPath("/iii/sierra-api/v6/items/checkouts/" + ITEM_BARCODE))
				.respond(HttpResponse.response().withStatusCode(204));

			final var client = hostLmsFixture.createClient(HOST_LMS_CODE);

			singleValueFrom(client.checkInItem(CheckInItemCommand.builder()
				.itemId(ITEM_ID)
				.itemBarcode(ITEM_BARCODE)
				.build()));

			assertNothingSecretLogged(ITEM_BARCODE);
		}

		@Test
		void shouldNotLogTheBarcodeWhenStaffLookUpAPatronByIt() {
			hostLmsFixture.createSierraHostLms(PIN_HOST_LMS_CODE, Map.of("key", KEY, "secret", SECRET,
				"base-url", BASE_URL, "patron-search-tag", "b"));

			referenceValueMappingFixture.defineNumericPatronTypeRangeMapping(PIN_HOST_LMS_CODE,
				LOCAL_PATRON_TYPE, LOCAL_PATRON_TYPE, "DCB", "dcb-type");

			patronExists();

			final var patron = singleValueFrom(hostLmsFixture.createClient(PIN_HOST_LMS_CODE)
				.getPatronByIdentifier(PATRON_BARCODE));

			assertThat(patron, is(notNullValue()));
			assertNothingSecretLogged(PATRON_BARCODE);
		}

		@Test
		void shouldNotLogTheHoldNoteOrItemBarcodeWhenAHoldIsPlaced() {
			final var localPatronId = "1000078";
			final var patronRequestId = "0b7c4e2a-91f3-4c55-8d0e-6a2f9e1b3c47";
			final var note = "Consortial Hold. tno=%s %s".formatted(patronRequestId, PATRON_BARCODE);

			sierraPatronsAPIFixture.mockPlacePatronHoldRequest(localPatronId, "i", Integer.valueOf(ITEM_ID));

			sierraPatronsAPIFixture.mockGetHoldsForPatronReturningSingleItemHold(localPatronId,
				"https://sierra-credential-logging-tests.com/iii/sierra-api/v6/patrons/holds/864911",
				note, ITEM_ID);

			sierraItemsAPIFixture.mockGetItemById(ITEM_ID, SierraItem.builder()
				.id(ITEM_ID)
				.barcode(ITEM_BARCODE)
				.statusCode("-")
				.build());

			final var placed = singleValueFrom(hostLmsFixture.createClient(HOST_LMS_CODE)
				.placeHoldRequestAtSupplyingAgency(PlaceHoldRequestParameters.builder()
					.localItemId(ITEM_ID)
					.localItemBarcode(ITEM_BARCODE)
					.localPatronId(localPatronId)
					.patronRequestId(patronRequestId)
					.note(note)
					.build()));

			assertThat(placed, is(notNullValue()));
			assertNothingSecretLogged(ITEM_BARCODE);
		}

		@Test
		void shouldNotSignInByANameWithFewerThanTwoLetters() {
			patronExists();

			for (var name : List.of("", "   ", "L", " L ", "L.")) {
				assertThat("signed in by [" + name + "]", patronAuth("BASIC/BARCODE+NAME", name), is(nullValue()));
			}

			assertNothingSecretLogged(PATRON_NAME);
		}

		private void patronExists() {
			sierraPatronsAPIFixture.patronFoundResponse("b", PATRON_BARCODE,
				SierraPatronRecord.builder()
					.id(1000002)
					.patronType(LOCAL_PATRON_TYPE)
					.homeLibraryCode("home-library")
					.barcodes(List.of(PATRON_BARCODE))
					.names(List.of(PATRON_NAME + ", Ada"))
					.build());
		}

		private void validationRespondsWith(int statusCode) {
			mockSierra.whenRequest(req -> req
					.withMethod("POST")
					.withPath("/iii/sierra-api/v6/patrons/validate")
					.withBody(json(PatronValidation.builder()
						.barcode(PATRON_BARCODE)
						.pin(PATRON_PIN)
						.build())))
				.respond(HttpResponse.response().withStatusCode(statusCode));
		}

		private Object patronAuth(String authProfile, String secret) {
			return Mono.from(hostLmsFixture.createClient(HOST_LMS_CODE)
					.patronAuth(authProfile, PATRON_BARCODE, secret))
				.onErrorResume(error -> Mono.empty())
				.block();
		}

		private void assertNothingSecretLogged(String secret) {
			final var logged = loggedText();

			assertThat(logged, not(hasItem(containsString(secret))));
			assertThat(logged, not(hasItem(containsString(PATRON_BARCODE))));
			assertThat(logged, not(hasItem(containsString(TOKEN))));
			assertThat(logged, not(hasItem(containsString(SECRET))));
		}

		// What a request's audit and any log of the problem are built from
		private void assertNothingSecretRecorded(ThrowableProblem problem, String secret) {
			final var recorded = problem.toString() + " " + problem.getParameters();

			assertThat(recorded, not(containsString(secret)));
			assertThat(recorded, not(containsString(PATRON_BARCODE)));
			assertThat(recorded, not(containsString(TOKEN)));
			assertThat(recorded, not(containsString(SECRET)));
		}

		private List<String> loggedText() {
			final var text = new ArrayList<String>();

			for (ILoggingEvent event : captured.list) {
				text.add(event.getFormattedMessage());

				for (IThrowableProxy cause = event.getThrowableProxy(); cause != null; cause = cause.getCause()) {
					text.add(String.valueOf(cause.getMessage()));
				}
			}

			return text;
		}
	}

	@TestInstance(PER_CLASS)
	@Nested
	class SierraHostLmsClientGetItemTests {
		@Inject
		private MeterRegistry meterRegistry;

		private static final String HOST_LMS_CODE = "sierra-get-item";

		@Inject
		private SierraApiFixtureProvider sierraApiFixtureProvider;

		@Inject
		private HostLmsFixture hostLmsFixture;

		private SierraItemsAPIFixture sierraItemsAPIFixture;

		@BeforeAll
		public void beforeAll(MockServerClient mockServerClient) {
			final String TOKEN = "test-token";
			final String BASE_URL = "https://sierra-get-item.com";
			final String KEY = "key";
			final String SECRET = "secret";

			SierraTestUtils.mockFor(mockServerClient, BASE_URL)
				.setValidCredentials(KEY, SECRET, TOKEN, 3600);

			sierraItemsAPIFixture = sierraApiFixtureProvider.items(mockServerClient);

			final var sierraLoginFixture = sierraApiFixtureProvider.login(mockServerClient);

			sierraLoginFixture.failLoginsForAnyOtherCredentials(KEY, SECRET);

			hostLmsFixture.deleteAll();

			hostLmsFixture.createSierraHostLms(HOST_LMS_CODE, KEY, SECRET, BASE_URL);
		}

		@Test
		@SneakyThrows
		void shouldFindItemByLocalId() {
			// Arrange
			meterRegistry.find("http.client.requests").tag("serviceId", "sierra-get-item.com")
				.meters().forEach(meterRegistry::remove);

			// Different record IDs must share the same operation timer.
			for (var localItemId : List.of(sierraItemsAPIFixture.generateLocalItemId(), sierraItemsAPIFixture.generateLocalItemId())) {
				final var barcode = "23646535";

				sierraItemsAPIFixture.mockGetItemById(localItemId,
					SierraItem.builder()
						.id(localItemId)
						.barcode(barcode)
						.statusCode("-")
						.fixedFields(Map.of(71, FixedField.builder().value(1).build()))
						.build());

				// Act
				final var client = hostLmsFixture.createClient(HOST_LMS_CODE);

				final var hostLmsItem = HostLmsItem.builder().localId(localItemId).build();

				final var item = singleValueFrom(client.getItem(hostLmsItem));

				// Assert
				assertThat(item, allOf(
					notNullValue(),
					hasLocalId(localItemId),
					hasBarcode(barcode),
					hasStatus(ITEM_AVAILABLE),
					hasRawStatus("-"),
					hasRenewalCount(1)
				));
			}

			final var timers = meterRegistry.find("http.client.requests").tag("serviceId", "sierra-get-item.com")
				.tag("uri", "/iii/sierra-api/{version}/items/{itemId:[0-9]+}").timers();
			assertThat(timers, hasSize(1));
			assertThat(timers.iterator().next().count(), is(2L));
		}

		@Test
		@SneakyThrows
		void shouldNotReportDcbsOwnRenewalBlockAsRenewals() {
			final var localItemId = sierraItemsAPIFixture.generateLocalItemId();

			sierraItemsAPIFixture.mockGetItemById(localItemId,
				SierraItem.builder()
					.id(localItemId)
					.barcode("23646537")
					.statusCode("-")
					.dueDate(Instant.now().plus(5, DAYS))
					.fixedFields(Map.of(71, FixedField.builder().label("No. of Renewals").value("255").build()))
					.build());

			final var client = hostLmsFixture.createClient(HOST_LMS_CODE);

			final var item = singleValueFrom(client.getItem(HostLmsItem.builder().localId(localItemId).build()));

			assertThat(item, hasRenewalCount(null));
		}

		@Test
		@SneakyThrows
		void shouldReportADeletedItemAsMissingWhateverItsStatusCode() {
			final var localItemId = sierraItemsAPIFixture.generateLocalItemId();

			// Sierra keeps the status code a deleted item had, which here reads available
			sierraItemsAPIFixture.mockGetItemById(localItemId,
				SierraItem.builder()
					.id(localItemId)
					.barcode("23646536")
					.statusCode("-")
					.deleted(true)
					.build());

			final var client = hostLmsFixture.createClient(HOST_LMS_CODE);

			final var item = singleValueFrom(client.getItem(HostLmsItem.builder().localId(localItemId).build()));

			assertThat(item, hasStatus("MISSING"));
		}

		@Test
		@SneakyThrows
		void shouldDefaultRenewalCount() {
			// Arrange
			final var localItemId = sierraItemsAPIFixture.generateLocalItemId();

			sierraItemsAPIFixture.mockGetItemById(localItemId, SierraItem.builder().build());

			// Act
			final var client = hostLmsFixture.createClient(HOST_LMS_CODE);

			final var hostLmsItem = HostLmsItem.builder().localId(localItemId).build();

			final var item = singleValueFrom(client.getItem(hostLmsItem));

			// Assert
			assertThat(item, allOf(
				hasRenewalCount(0)
			));
		}

		@Test
		@SneakyThrows
		void shouldMapAvailableWithDueDateToLoaned() {
			// Arrange
			final var localItemId = sierraItemsAPIFixture.generateLocalItemId();
			final var barcode = "028476477";

			sierraItemsAPIFixture.mockGetItemById(localItemId,
				SierraItem.builder()
					.id(localItemId)
					.barcode(barcode)
					.statusCode("-")
					.dueDate(Instant.now().plus(5, DAYS))
					.build());

			// Act
			final var client = hostLmsFixture.createClient(HOST_LMS_CODE);

			final var hostLmsItem = HostLmsItem.builder().localId(localItemId).build();

			final var item = singleValueFrom(client.getItem(hostLmsItem));

			// Assert
			assertThat(item, allOf(
				notNullValue(),
				hasLocalId(localItemId),
				hasBarcode(barcode),
				hasStatus(ITEM_LOANED),
				hasRawStatus("-")
			));
		}

		@ParameterizedTest
		@SneakyThrows
		@CsvSource({"t,TRANSIT", "@,OFFSITE", "#,RECEIVED", "!,HOLDSHELF", "o,LIBRARY_USE_ONLY", "%,RETURNED", "m,MISSING", "&,REQUESTED"})
		void shouldIgnoreDueDateWhenAnyStatusOtherThanAvailable(String statusCode, String expectedStatus) {
			// Arrange
			final var localItemId = sierraItemsAPIFixture.generateLocalItemId();
			final var localItemBarcode = "0184573765";

			sierraItemsAPIFixture.mockGetItemById(localItemId,
				SierraItem.builder()
					.id(localItemId)
					.barcode(localItemBarcode)
					.statusCode(statusCode)
					.dueDate(Instant.now().plus(5, DAYS))
					.build());

			// Act
			final var client = hostLmsFixture.createClient(HOST_LMS_CODE);

			final var hostLmsItem = HostLmsItem.builder().localId(localItemId).build();

			final var item = singleValueFrom(client.getItem(hostLmsItem));

			// Assert
			assertThat(item, allOf(
				notNullValue(),
				hasLocalId(localItemId),
				hasBarcode(localItemBarcode),
				hasStatus(expectedStatus),
				hasRawStatus(statusCode)
			));
		}

		@ParameterizedTest
		@SneakyThrows
		@ValueSource(strings = {"$", "n", "z", "w", "p"})
		void anItemWhoseSierraStatusDcbDoesNotKnowIsTrackedAsUnknownWithItsCodeKept(String statusCode) {
			final var localItemId = sierraItemsAPIFixture.generateLocalItemId();

			sierraItemsAPIFixture.mockGetItemById(localItemId,
				SierraItem.builder()
					.id(localItemId)
					.barcode("0184573766")
					.statusCode(statusCode)
					.build());

			final var client = hostLmsFixture.createClient(HOST_LMS_CODE);

			final var item = singleValueFrom(client.getItem(HostLmsItem.builder().localId(localItemId).build()));

			assertThat(item, allOf(
				hasStatus("UNKNOWN"),
				hasRawStatus(statusCode)
			));
		}

		@Test
		@SneakyThrows
		void shouldTolerateNullStatusForDeletedItem() {
			// Arrange
			final var localItemId = sierraItemsAPIFixture.generateLocalItemId();
			final var barcode = "108573653";

			sierraItemsAPIFixture.mockGetItemById(localItemId,
				SierraItem.builder()
					.id(localItemId)
					.barcode(barcode)
					.deleted(true)
					.build());

			// Act
			final var client = hostLmsFixture.createClient(HOST_LMS_CODE);

			final var hostLmsItem = HostLmsItem.builder().localId(localItemId).build();

			final var item = singleValueFrom(client.getItem(hostLmsItem));

			// Assert
			assertThat(item, allOf(
				notNullValue(),
				hasLocalId(localItemId),
				hasBarcode(barcode),
				hasStatus(ITEM_MISSING),
				hasRawStatus(null)
			));
		}
	}

	@TestInstance(PER_CLASS)
	@Nested
	class SierraHostLmsClientGetRequestTests {
		private static final String HOST_LMS_CODE = "sierra-place-hold-tests";
		private static final String HOST = "get-request-tests.com";
		private static final String BASE_URL = "https://" + HOST;

		@Inject
		private HostLmsFixture hostLmsFixture;
		@Inject
		private ReferenceValueMappingFixture referenceValueMappingFixture;
		@Inject
		private AgencyFixture agencyFixture;
		@Inject
		private SierraApiFixtureProvider sierraApiFixtureProvider;

		private SierraPatronsAPIFixture sierraPatronsAPIFixture;
		private SierraItemsAPIFixture sierraItemsAPIFixture;

		@BeforeEach
		void beforeEach(MockServerClient mockServerClient) {
			final String TOKEN = "test-token";
			final String KEY = "supplying-agency-service-key";
			final String SECRET = "supplying-agency-service-secret";

			SierraTestUtils.mockFor(mockServerClient, BASE_URL)
				.setValidCredentials(KEY, SECRET, TOKEN, 3600);

			referenceValueMappingFixture.deleteAll();
			agencyFixture.deleteAll();
			hostLmsFixture.deleteAll();

			hostLmsFixture.createSierraHostLms(HOST_LMS_CODE, KEY, SECRET, BASE_URL, "title");

			sierraPatronsAPIFixture = sierraApiFixtureProvider.patrons(mockServerClient, HOST);
			sierraItemsAPIFixture = sierraApiFixtureProvider.items(mockServerClient, HOST);
		}

		@Test
		void titleLevelRequestIsConsideredPlaced() {
			// Arrange
			final var localRequestId = "62183415";

			sierraPatronsAPIFixture.mockGetHoldById(localRequestId, SierraPatronHold.builder()
				.id("%s/iii/sierra-api/v6/patrons/holds/%s".formatted(BASE_URL, localRequestId))
				.patron("%s/iii/sierra-api/v6/patrons/%s".formatted(BASE_URL, "5729178"))
				.recordType("b")
				.record("%s/iii/sierra-api/v6/items/%s".formatted(BASE_URL, "2735538"))
				.status(SierraCodeTuple.builder()
					.code("0")
					.build())
				.build());

			// Act
			final var client = hostLmsFixture.createClient(HOST_LMS_CODE);

			final var hostLmsRequest = HostLmsRequest.builder().localId(localRequestId).build();

			final var foundRequest = singleValueFrom(client.getRequest(hostLmsRequest));

			// Assert
			assertThat(foundRequest, allOf(
				notNullValue(),
				HostLmsRequestMatchers.hasLocalId(localRequestId),
				HostLmsRequestMatchers.hasStatus(HOLD_PLACED),
				hasNoRequestedItemId(),
				hasNoRequestedItemBarcode()
			));
		}

		@Test
		void itemLevelRequestIsConsideredConfirmed() {
			// Arrange
			final var localRequestId = "4653851";
			final var localItemId = "7258531";

			sierraPatronsAPIFixture.mockGetHoldById(localRequestId, SierraPatronHold.builder()
				.id("%s/iii/sierra-api/v6/patrons/holds/%s".formatted(BASE_URL, localRequestId))
				.patron("%s/iii/sierra-api/v6/patrons/%s".formatted(BASE_URL, "5729178"))
				.recordType("i")
				.record("%s/iii/sierra-api/v6/items/%s".formatted(BASE_URL, localItemId))
				.status(SierraCodeTuple.builder()
					.code("0")
					.build())
				.build());

			sierraItemsAPIFixture.mockGetItemById(localItemId,
				SierraItem.builder()
					.id(localItemId)
					.barcode("26368890")
					.statusCode("-")
					.build());

			// Act
			final var client = hostLmsFixture.createClient(HOST_LMS_CODE);

			final var hostLmsRequest = HostLmsRequest.builder().localId(localRequestId).build();

			final var foundRequest = singleValueFrom(client.getRequest(hostLmsRequest));

			// Assert
			assertThat(foundRequest, allOf(
				notNullValue(),
				HostLmsRequestMatchers.hasLocalId(localRequestId),
				HostLmsRequestMatchers.hasStatus(HOLD_CONFIRMED),
				hasRequestedItemId(localItemId),
				hasRequestedItemBarcode("26368890")
			));
		}

		@Test
		void shouldTolerateEmptyHoldResponse() {
			// Arrange
			final var localRequestId = "374762143";

			sierraPatronsAPIFixture.mockGetHoldById(localRequestId, SierraPatronHold.builder().build());

			// Act
			final var client = hostLmsFixture.createClient(HOST_LMS_CODE);

			final var hostLmsRequest = HostLmsRequest.builder().localId(localRequestId).build();

			final var foundRequest = singleValueFrom(client.getRequest(hostLmsRequest));

			// Assert
			assertThat(foundRequest, allOf(
				notNullValue(),
				hasNoLocalId(),
				hasNoStatus(),
				hasNoRequestedItemId(),
				hasNoRequestedItemBarcode()
			));
		}

		@Test
		void shouldTolerateEmptyItemResponse() {
			// Arrange
			final var localRequestId = "374762143";
			final var localItemId = "4653553";

			sierraPatronsAPIFixture.mockGetHoldById(localRequestId, SierraPatronHold.builder()
				.id("%s/iii/sierra-api/v6/patrons/holds/%s".formatted(BASE_URL, localRequestId))
				.patron("%s/iii/sierra-api/v6/patrons/%s".formatted(BASE_URL, "5729178"))
				.recordType("i")
				.record("%s/iii/sierra-api/v6/items/%s".formatted(BASE_URL, localItemId))
				.status(SierraCodeTuple.builder()
					.code("0")
					.build())
				.build());

			sierraItemsAPIFixture.mockGetItemById(localItemId, SierraItem.builder().build());

			// Act
			final var client = hostLmsFixture.createClient(HOST_LMS_CODE);

			final var hostLmsRequest = HostLmsRequest.builder().localId(localRequestId).build();

			final var foundRequest = singleValueFrom(client.getRequest(hostLmsRequest));

			// Assert
			assertThat(foundRequest, allOf(
				notNullValue(),
				HostLmsRequestMatchers.hasLocalId(localRequestId),
				HostLmsRequestMatchers.hasStatus(HOLD_CONFIRMED),
				hasRequestedItemId(localItemId),
				hasNoRequestedItemBarcode()
			));
		}

		@Test
		void shouldTolerateItemNotFoundResponse() {
			// Arrange
			final var localRequestId = "27746533";
			final var localItemId = "8472421";

			sierraPatronsAPIFixture.mockGetHoldById(localRequestId, SierraPatronHold.builder()
				.id("%s/iii/sierra-api/v6/patrons/holds/%s".formatted(BASE_URL, localRequestId))
				.patron("%s/iii/sierra-api/v6/patrons/%s".formatted(BASE_URL, "5729178"))
				.recordType("i")
				.record("%s/iii/sierra-api/v6/items/%s".formatted(BASE_URL, localItemId))
				.status(SierraCodeTuple.builder()
					.code("0")
					.build())
				.build());

			sierraItemsAPIFixture.mockGetItemByIdReturnNoRecordsFound(localItemId);

			// Act
			final var client = hostLmsFixture.createClient(HOST_LMS_CODE);

			final var hostLmsRequest = HostLmsRequest.builder().localId(localRequestId).build();

			final var foundRequest = singleValueFrom(client.getRequest(hostLmsRequest));

			// Assert
			assertThat(foundRequest, allOf(
				notNullValue(),
				HostLmsRequestMatchers.hasLocalId(localRequestId),
				HostLmsRequestMatchers.hasStatus(HOLD_CONFIRMED),
				hasRequestedItemId(localItemId),
				hasNoRequestedItemBarcode()
			));
		}
	}

	@TestInstance(PER_CLASS)
	@Nested
	class SierraHostLmsClientPatronTests {
		private static final String HOST_LMS_CODE = "sierra-patron";
		private static final String MAILBOX_HOST_LMS_CODE = "sierra-patron-mailbox";
		private static final String BORROWER_AGENCY_CODE = "sierra-patron-borrower";
		private static final String PIN_HOST_LMS_CODE = "sierra-patron-pin";
		private static final String VIRTUAL_PATRON_PIN = "virtual-pin-1618";

		private static final String BORROWING_HOST_LMS_CODE = "dcb-checkout-borrowing";
		private static final String SUPPLYING_HOST_LMS_CODE = "dcb-checkout-supplying";
		private static final String BORROWING_PIN = "borrowing-pin-2718";
		private static final String SUPPLYING_PIN = "supplying-pin-3141";
		private static final String REFUSED_CHECKOUT_ALARM_CODE =
			"SYSTEM.REQ-WORKFLOW.BORROWER-CHECKOUT-REFUSED." + BORROWING_HOST_LMS_CODE;

		@Inject
		private SierraApiFixtureProvider sierraApiFixtureProvider;

		@Inject
		private HostLmsFixture hostLmsFixture;
		@Inject
		private ReferenceValueMappingFixture referenceValueMappingFixture;
		@Inject
		private AgencyFixture agencyFixture;
		@Inject
		private PatronFixture patronFixture;
		@Inject
		private PatronRequestsFixture patronRequestsFixture;
		@Inject
		private SupplierRequestsFixture supplierRequestsFixture;
		@Inject
		private RequestWorkflowContextHelper requestWorkflowContextHelper;
		@Inject
		private HandleBorrowerItemLoaned handleBorrowerItemLoaned;
		@Inject
		private ExpeditedCheckoutTransition expeditedCheckoutTransition;
		@Inject
		private AlarmRepository alarmRepository;

		private SierraPatronsAPIFixture sierraPatronsAPIFixture;
		private SierraItemsAPIFixture sierraItemsAPIFixture;
		private MockServerClient mockServerClient;
		private DataHostLms borrowingHostLms;
		private DataHostLms supplyingHostLms;

		@BeforeAll
		public void beforeAll(MockServerClient mockServerClient) {
			final String TOKEN = "test-token";
			final String BASE_URL = "https://patron-api-tests.com";
			final String KEY = "item-key";
			final String SECRET = "item-secret";

			SierraTestUtils.mockFor(mockServerClient, BASE_URL)
				.setValidCredentials(KEY, SECRET, TOKEN, 3600);

			sierraPatronsAPIFixture = sierraApiFixtureProvider.patrons(mockServerClient, null);
			sierraItemsAPIFixture = sierraApiFixtureProvider.items(mockServerClient, null);
			this.mockServerClient = mockServerClient;

			final var sierraLoginFixture = sierraApiFixtureProvider.login(mockServerClient, null);

			sierraLoginFixture.failLoginsForAnyOtherCredentials(KEY, SECRET);

			hostLmsFixture.deleteAll();

			hostLmsFixture.createSierraHostLms(HOST_LMS_CODE, KEY, SECRET, BASE_URL, "item");

			hostLmsFixture.createHostLms(UUID.randomUUID(), MAILBOX_HOST_LMS_CODE, SierraLmsClient.class,
				Optional.empty(), Map.of("key", KEY, "secret", SECRET, "base-url", BASE_URL,
					"virtual-patron-email", "ill-notices@consortium.example.org"));

			hostLmsFixture.createSierraHostLms(PIN_HOST_LMS_CODE, Map.of("key", KEY, "secret", SECRET,
				"base-url", BASE_URL, "virtual-patron-pin", VIRTUAL_PATRON_PIN));

			final var borrowingBaseUrl = "https://dcb-checkout-borrowing.com";
			final var supplyingBaseUrl = "https://dcb-checkout-supplying.com";

			SierraTestUtils.mockFor(mockServerClient, borrowingBaseUrl)
				.setValidCredentials("key", "secret", "borrowing-token", 3600);
			SierraTestUtils.mockFor(mockServerClient, supplyingBaseUrl)
				.setValidCredentials("key", "secret", "supplying-token", 3600);

			borrowingHostLms = hostLmsFixture.createSierraHostLms(BORROWING_HOST_LMS_CODE, Map.of("key", "key",
				"secret", "secret", "base-url", borrowingBaseUrl, "virtual-patron-pin", BORROWING_PIN));
			supplyingHostLms = hostLmsFixture.createSierraHostLms(SUPPLYING_HOST_LMS_CODE, Map.of("key", "key",
				"secret", "secret", "base-url", supplyingBaseUrl, "virtual-patron-pin", SUPPLYING_PIN));
		}

		@Test
		void shouldCreateTheVirtualPatronWithTheConsortiumMailbox() {
			final var uniqueId = generateNumericLocalIdAsString();
			sierraPatronsAPIFixture.postPatronResponse(uniqueId, 4567, "https://patron-api-tests.com");

			final var client = hostLmsFixture.createClient(MAILBOX_HOST_LMS_CODE);

			singleValueFrom(client.createPatron(org.olf.dcb.core.interaction.Patron.builder()
				.uniqueIds(List.of(uniqueId))
				.localPatronType("15")
				.localBarcodes(List.of(generateBarcode()))
				.build()));

			sierraPatronsAPIFixture.verifyCreatePatronRequestMade(uniqueId, "ill-notices@consortium.example.org");
		}

		@BeforeEach
		void beforeEach() {
			referenceValueMappingFixture.deleteAll();
			agencyFixture.deleteAll();
		}

		@Test
		@SneakyThrows
		void shouldFindPatronByLocalId() {
			// Arrange
			final var localPatronId = generateNumericLocalIdAsString();
			final var localPatronType = 23;
			final var barcode = generateBarcode();

			sierraPatronsAPIFixture.mockGetPatronById(localPatronId,
				SierraPatronRecord.builder()
					.id(parseInt(localPatronId))
					.barcodes(List.of(barcode))
					.names(List.of("first name", "middle name", "last name"))
					.patronType(localPatronType)
					.homeLibraryCode("home-library")
					.blockInfo(Block.builder()
						.code("a")
						.build())
					.build());

			final var canonicalPatronType = "UNDERGRAD";

			referenceValueMappingFixture.defineNumericPatronTypeRangeMapping(HOST_LMS_CODE,
				localPatronType, localPatronType, "DCB", canonicalPatronType);

			// Act
			final var client = hostLmsFixture.createClient(HOST_LMS_CODE);

			final var patron = singleValueFrom(client.getPatronByLocalId(localPatronId));

			// Assert
			assertThat(patron, allOf(
				notNullValue(),
				hasLocalIds(localPatronId),
				hasLocalNames("first name", "middle name", "last name"),
				hasLocalBarcodes(barcode),
				hasLocalPatronType(localPatronType),
				hasCanonicalPatronType(canonicalPatronType),
				hasHomeLibraryCode("home-library"),
				isBlocked(),
				isNotDeleted()
			));

			// This is important to check that the fields parameter includes the expected fields
			sierraPatronsAPIFixture.verifyGetPatronByLocalIdRequestMade(localPatronId);
		}

		@Test
		@SneakyThrows
		void shouldOnlySendPatronTypeWhenUpdatingPatronType() {
			// Sierra applies PUT /patrons/{id} as a partial update. Any field serialized as
			// null is written to the record as null, leaving a patron that XCirc rejects on
			// every subsequent transaction.

			// Arrange
			final var localPatronId = generateNumericLocalIdAsString();
			final var newLocalPatronType = 15;

			sierraPatronsAPIFixture.updatePatron(localPatronId);

			sierraPatronsAPIFixture.mockGetPatronById(localPatronId,
				SierraPatronRecord.builder()
					.id(parseInt(localPatronId))
					.barcodes(List.of(generateBarcode()))
					.names(List.of("first name", "last name"))
					.patronType(newLocalPatronType)
					.homeLibraryCode("home-library")
					.build());

			referenceValueMappingFixture.defineNumericPatronTypeRangeMapping(HOST_LMS_CODE,
				newLocalPatronType, newLocalPatronType, "DCB", "UNDERGRAD");

			// Act
			final var client = hostLmsFixture.createClient(HOST_LMS_CODE);

			singleValueFrom(client.updatePatron(localPatronId, String.valueOf(newLocalPatronType)));

			// Assert
			sierraPatronsAPIFixture.verifyUpdatePatronRequestBody(localPatronId,
				"{\"patronType\": %d}".formatted(newLocalPatronType));
		}

		@Test
		void aVirtualPatronCloseToExpiringIsFoundWithItsExpiryExtended() {
			// Arrange
			final var borrowerLocalId = generateNumericLocalIdAsString();
			final var localPatronId = generateNumericLocalIdAsString();

			sierraPatronsAPIFixture.patronsQueryFoundResponse(borrowerLocalId + "@" + BORROWER_AGENCY_CODE,
				localPatronId);

			sierraPatronsAPIFixture.mockGetPatronById(localPatronId, SierraPatronRecord.builder()
				.id(parseInt(localPatronId))
				.patronType(15)
				.homeLibraryCode("home-library")
				.expirationDate(LocalDate.now(UTC).plusDays(10).toString())
				.build());

			sierraPatronsAPIFixture.updatePatron(localPatronId);

			referenceValueMappingFixture.defineNumericPatronTypeRangeMapping(HOST_LMS_CODE, 15, 15, "DCB", "UNDERGRAD");

			// Act
			final var client = hostLmsFixture.createClient(HOST_LMS_CODE);

			final var found = singleValueFrom(client.findVirtualPatron(borrower(borrowerLocalId)));

			// Assert
			final var extendedTo = LocalDate.now(UTC).plusDays(120);

			assertThat(found, notNullValue());
			assertThat(found.getExpiryDate().toInstant(), is(extendedTo.atStartOfDay(UTC).toInstant()));

			sierraPatronsAPIFixture.verifyUpdatePatronRequestBody(localPatronId,
				"{\"expirationDate\": \"%s\"}".formatted(extendedTo));
		}

		@Test
		void aVirtualPatronFoundAgainIsGivenTheConfiguredPin() {
			// Arrange
			final var borrowerLocalId = generateNumericLocalIdAsString();
			final var localPatronId = generateNumericLocalIdAsString();

			virtualPatronExists(borrowerLocalId, localPatronId, LocalDate.now(UTC).plusYears(5));

			// Act
			final var found = singleValueFrom(hostLmsFixture.createClient(PIN_HOST_LMS_CODE)
				.findVirtualPatron(borrower(borrowerLocalId)));

			// Assert
			assertThat(found, notNullValue());

			sierraPatronsAPIFixture.verifyUpdatePatronRequestBody(localPatronId,
				"{\"pin\": \"%s\"}".formatted(VIRTUAL_PATRON_PIN));
		}

		@Test
		void aVirtualPatronCloseToExpiringGetsItsNewExpiryAndThePinInSeparateUpdates() {
			// Arrange
			final var borrowerLocalId = generateNumericLocalIdAsString();
			final var localPatronId = generateNumericLocalIdAsString();

			virtualPatronExists(borrowerLocalId, localPatronId, LocalDate.now(UTC).plusDays(10));

			// Act
			singleValueFrom(hostLmsFixture.createClient(PIN_HOST_LMS_CODE)
				.findVirtualPatron(borrower(borrowerLocalId)));

			// Assert
			sierraPatronsAPIFixture.verifyUpdatePatronRequestBody(localPatronId,
				"{\"expirationDate\": \"%s\"}".formatted(LocalDate.now(UTC).plusDays(120)));
			sierraPatronsAPIFixture.verifyUpdatePatronRequestBody(localPatronId,
				"{\"pin\": \"%s\"}".formatted(VIRTUAL_PATRON_PIN));
		}

		@Test
		void aPinSierraRefusesDoesNotStopTheVirtualPatronsExpiryBeingExtended() {
			// Arrange
			final var borrowerLocalId = generateNumericLocalIdAsString();
			final var localPatronId = generateNumericLocalIdAsString();

			sierraPatronsAPIFixture.refusePinUpdate(localPatronId, VIRTUAL_PATRON_PIN);
			virtualPatronExists(borrowerLocalId, localPatronId, LocalDate.now(UTC).plusDays(10));

			// Act
			final var found = singleValueFrom(hostLmsFixture.createClient(PIN_HOST_LMS_CODE)
				.findVirtualPatron(borrower(borrowerLocalId)));

			// Assert
			final var extendedTo = LocalDate.now(UTC).plusDays(120);

			assertThat(found, notNullValue());
			assertThat(found.getExpiryDate().toInstant(), is(extendedTo.atStartOfDay(UTC).toInstant()));

			sierraPatronsAPIFixture.verifyUpdatePatronRequestBody(localPatronId,
				"{\"expirationDate\": \"%s\"}".formatted(extendedTo));
		}

		private void virtualPatronExists(String borrowerLocalId, String localPatronId, LocalDate expiry) {
			sierraPatronsAPIFixture.patronsQueryFoundResponse(borrowerLocalId + "@" + BORROWER_AGENCY_CODE,
				localPatronId);

			sierraPatronsAPIFixture.mockGetPatronById(localPatronId, SierraPatronRecord.builder()
				.id(parseInt(localPatronId))
				.patronType(15)
				.homeLibraryCode("home-library")
				.expirationDate(expiry.toString())
				.build());

			sierraPatronsAPIFixture.updatePatron(localPatronId);

			referenceValueMappingFixture.defineNumericPatronTypeRangeMapping(PIN_HOST_LMS_CODE, 15, 15, "DCB", "UNDERGRAD");
		}

		private static org.olf.dcb.core.model.Patron borrower(String localId) {
			return org.olf.dcb.core.model.Patron.builder()
				.patronIdentities(List.of(PatronIdentity.builder()
					.localId(localId)
					.homeIdentity(true)
					.resolvedAgency(DataAgency.builder().code(BORROWER_AGENCY_CODE).build())
					.build()))
				.build();
		}

		@Test
		@SneakyThrows
		void shouldNotPassPinWhenThereIsNoConfigValueSetUponCheckout() {
			// Arrange
			final var itemId = "46345345";
			final var patronBarcode = "5472792742";
			final var itemBarcode = "247389084";

			itemCanBeCheckedOut(itemId, itemBarcode);
			sierraPatronsAPIFixture.checkOutItemToPatron(itemBarcode, patronBarcode);

			// Act
			final var client = hostLmsFixture.createClient(HOST_LMS_CODE);

			final var command = CheckoutItemCommand.builder()
				.itemId(itemId)
				.itemBarcode(itemBarcode)
				.patronBarcode(patronBarcode)
				.build();

			final var checkout = singleValueFrom(client.checkOutItemToPatron(command));

			// Assert
			assertThat(checkout, allOf(
				notNullValue(),
				equalToIgnoringCase("ok")
			));

			sierraPatronsAPIFixture.verifyCheckoutMade(itemBarcode, patronBarcode, null);
		}

		@Test
		void aCheckoutToALibrarysOwnPatronSendsNoPinEvenWhenOneIsConfigured() {
			// Arrange
			final var itemId = generateNumericLocalIdAsString();
			final var itemBarcode = generateBarcode();
			final var patronBarcode = generateBarcode();

			itemCanBeCheckedOut(itemId, itemBarcode);
			sierraPatronsAPIFixture.mockCheckout(patronBarcode);

			// Act
			singleValueFrom(hostLmsFixture.createClient(PIN_HOST_LMS_CODE)
				.checkOutItemToPatron(CheckoutItemCommand.builder()
					.itemId(itemId)
					.itemBarcode(itemBarcode)
					.patronBarcode(patronBarcode)
					.build()));

			// Assert
			sierraPatronsAPIFixture.verifyCheckoutBody("""
				{"itemBarcode": "%s", "patronBarcode": "%s"}""".formatted(itemBarcode, patronBarcode));

			// The key is left out of the body, not sent as null
			final var sent = mockServerClient.retrieveRecordedRequests(request()
				.withMethod("POST")
				.withPath("/iii/sierra-api/v6/patrons/checkout")
				.withBody(json("{\"patronBarcode\": \"%s\"}".formatted(patronBarcode))));

			assertThat(sent.length, is(1));
			assertThat(sent[0].getBodyAsString(), not(containsString("patronPin")));
		}

		@Test
		void aRefusedCheckoutPutsTheItemsStatusBack() {
			// Arrange
			final var itemId = generateNumericLocalIdAsString();
			final var itemBarcode = generateBarcode();
			final var patronBarcode = generateBarcode();

			itemCanBeCheckedOut(itemId, itemBarcode);
			sierraPatronsAPIFixture.mockCheckoutRefused(patronBarcode);

			// Act
			final var client = hostLmsFixture.createClient(HOST_LMS_CODE);

			final var error = assertThrows(RuntimeException.class,
				() -> singleValueFrom(client.checkOutItemToPatron(CheckoutItemCommand.builder()
					.itemId(itemId)
					.itemBarcode(itemBarcode)
					.patronBarcode(patronBarcode)
					.build())));

			// Assert
			sierraItemsAPIFixture.verifyItemStatusWritten(itemId, "-");
			sierraItemsAPIFixture.verifyItemStatusWritten(itemId, "!");

			assertThat(error.getMessage(), allOf(
				containsString("POST /iii/sierra-api/v6/patrons/checkout"),
				containsString("its item message was not restored"),
				not(containsString(itemBarcode)),
				not(containsString(patronBarcode))));
		}

		@Test
		void aCheckoutSierraMadeBeforeItFailedToAnswerIsNotOverwrittenWithTheOldStatus() {
			// Arrange
			final var itemId = generateNumericLocalIdAsString();
			final var itemBarcode = generateBarcode();
			final var patronBarcode = generateBarcode();

			sierraItemsAPIFixture.mockGetItemByIdThen(itemId,
				SierraItem.builder().id(itemId).barcode(itemBarcode).statusCode("!").build(),
				// Read again after the failure: Sierra made the loan before it failed to answer
				SierraItem.builder().id(itemId).barcode(itemBarcode).statusCode("-")
					.dueDate(Instant.now().plus(14, ChronoUnit.DAYS)).build());
			sierraItemsAPIFixture.mockUpdateItem(itemId);
			sierraPatronsAPIFixture.mockCheckoutServerError(patronBarcode);

			// Act
			final var client = hostLmsFixture.createClient(HOST_LMS_CODE);

			assertThrows(RuntimeException.class,
				() -> singleValueFrom(client.checkOutItemToPatron(CheckoutItemCommand.builder()
					.itemId(itemId)
					.itemBarcode(itemBarcode)
					.patronBarcode(patronBarcode)
					.build())));

			// Assert
			sierraItemsAPIFixture.verifyItemStatusWritten(itemId, "-");
			sierraItemsAPIFixture.verifyItemStatusNeverWritten(itemId, "!");
		}

		private void itemCanBeCheckedOut(String itemId, String itemBarcode) {
			sierraItemsAPIFixture.mockGetItemById(itemId, SierraItem.builder()
				.id(itemId)
				.barcode(itemBarcode)
				.statusCode("!")
				.build());

			sierraItemsAPIFixture.mockUpdateItem(itemId);
		}

		@Test
		void pickupAnywhereSendsAPinOnlyWithTheCheckoutToTheSuppliersVirtualPatron() {
			final var loan = pickupAnywhereLoan();

			sierraPatronsAPIFixture.mockCheckout(loan.virtualBarcode());
			sierraPatronsAPIFixture.mockCheckout(loan.homeBarcode());

			attempt(handleBorrowerItemLoaned, loan.request());

			verifyCheckoutsCarryOnlyTheSuppliersPin(loan);
		}

		@Test
		void walkUpSendsAPinOnlyWithTheCheckoutToTheSuppliersVirtualPatron() {
			final var loan = walkUpLoan();

			sierraPatronsAPIFixture.mockCheckout(loan.virtualBarcode());
			sierraPatronsAPIFixture.mockCheckout(loan.homeBarcode());

			attempt(expeditedCheckoutTransition, loan.request());

			verifyCheckoutsCarryOnlyTheSuppliersPin(loan);
		}

		private void verifyCheckoutsCarryOnlyTheSuppliersPin(Loan loan) {
			sierraPatronsAPIFixture.verifyCheckoutBody("""
				{"itemBarcode": "%s", "patronBarcode": "%s", "patronPin": "%s"}"""
				.formatted(loan.itemBarcode(), loan.virtualBarcode(), SUPPLYING_PIN));

			sierraPatronsAPIFixture.verifyCheckoutBody("""
				{"itemBarcode": "%s", "patronBarcode": "%s"}"""
				.formatted(loan.itemBarcode(), loan.homeBarcode()));
		}

		@Test
		void aPickupAnywhereCheckoutThePatronsLibraryRefusesRaisesAnAlarmForThatLibrary() {
			final var loan = pickupAnywhereLoan();

			sierraPatronsAPIFixture.mockCheckout(loan.virtualBarcode());
			sierraPatronsAPIFixture.mockCheckoutRefused(loan.homeBarcode());

			attempt(handleBorrowerItemLoaned, loan.request());

			final var updated = patronRequestsFixture.findById(loan.request().getId());

			assertThat(updated.getStatus(), is(LOANED));
			assertThat(updated.getNeedsAttention(), is(true));
			assertThat(patronRequestsFixture.findAuditEntries(updated),
				hasItem(briefDescriptionContains("Patron checkout failed")));
			assertThat(refusedCheckoutAlarmRequestIds(), contains(loan.request().getId().toString()));
		}

		@Test
		void aWalkUpCheckoutThePatronsLibraryRefusesRaisesAnAlarmForThatLibrary() {
			final var loan = walkUpLoan();

			sierraPatronsAPIFixture.mockCheckout(loan.virtualBarcode());
			sierraPatronsAPIFixture.mockCheckoutRefused(loan.homeBarcode());

			attempt(expeditedCheckoutTransition, loan.request());

			final var updated = patronRequestsFixture.findById(loan.request().getId());

			assertThat(updated.getStatus(), is(LOANED));
			assertThat(updated.getNeedsAttention(), is(true));
			assertThat(patronRequestsFixture.findAuditEntries(updated),
				hasItem(briefDescriptionContains("Expedited checkout at borrower failed")));
			assertThat(refusedCheckoutAlarmRequestIds(), contains(loan.request().getId().toString()));
		}

		private List<Object> refusedCheckoutAlarmRequestIds() {
			final var alarm = singleValueFrom(alarmRepository.findByCode(REFUSED_CHECKOUT_ALARM_CODE));

			assertThat("Expected one refused-checkout alarm for the borrowing library", alarm, notNullValue());

			return alarm.getAlarmDetails().get("patronRequestIds") instanceof List<?> ids
				? List.copyOf(ids)
				: List.of();
		}

		private record Loan(PatronRequest request, String homeBarcode, String virtualBarcode, String itemBarcode) {}

		private Loan pickupAnywhereLoan() {
			return defineLoan(PatronRequest.builder()
				.status(READY_FOR_PICKUP)
				.activeWorkflow(PICKUP_ANYWHERE_WORKFLOW)
				.localItemStatus(ITEM_ON_HOLDSHELF)
				.pickupItemStatus(ITEM_LOANED));
		}

		private Loan walkUpLoan() {
			return defineLoan(PatronRequest.builder()
				.status(REQUEST_PLACED_AT_BORROWING_AGENCY)
				.activeWorkflow(EXPEDITED_WORKFLOW)
				.isExpeditedCheckout(true));
		}

		private Loan defineLoan(PatronRequest.PatronRequestBuilder builder) {
			final var homeBarcode = generateBarcode();
			final var virtualBarcode = generateBarcode();
			final var itemBarcode = generateBarcode();
			final var virtualItemId = generateNumericLocalIdAsString();
			final var supplierItemId = generateNumericLocalIdAsString();

			singleValueFrom(alarmRepository.deleteByCode(REFUSED_CHECKOUT_ALARM_CODE));

			final var borrowingAgency = agencyFixture.defineAgency("dcb-checkout-borrowing-agency",
				"Borrowing Agency", borrowingHostLms);

			final var patron = patronFixture.savePatron("home-library");

			final var home = patronFixture.saveIdentityAndReturn(PatronIdentity.builder()
				.id(randomUUID())
				.patron(patron)
				.hostLms(borrowingHostLms)
				.localId(generateNumericLocalIdAsString())
				.homeIdentity(true)
				.localPtype("15")
				.localHomeLibraryCode("home-library")
				.resolvedAgency(borrowingAgency)
				.localBarcode("[" + homeBarcode + "]")
				.build());

			final var virtual = patronFixture.saveIdentityAndReturn(PatronIdentity.builder()
				.id(randomUUID())
				.patron(patron)
				.hostLms(supplyingHostLms)
				.localId(generateNumericLocalIdAsString())
				.homeIdentity(false)
				.localPtype("15")
				.localBarcode("[" + virtualBarcode + "]")
				.build());

			final var patronRequest = patronRequestsFixture.savePatronRequest(builder
				.id(randomUUID())
				.patron(patron)
				.requestingIdentity(home)
				.patronHostlmsCode(BORROWING_HOST_LMS_CODE)
				.localRequestId(generateNumericLocalIdAsString())
				.localItemId(virtualItemId)
				.currentStatusTimestamp(Instant.now())
				.build());

			supplierRequestsFixture.saveSupplierRequest(SupplierRequest.builder()
				.id(randomUUID())
				.patronRequest(patronRequest)
				.hostLmsCode(SUPPLYING_HOST_LMS_CODE)
				.localId(generateNumericLocalIdAsString())
				.localItemId(supplierItemId)
				.localItemBarcode(itemBarcode)
				.virtualIdentity(virtual)
				.build());

			sierraItemsAPIFixture.mockGetItemById(virtualItemId, SierraItem.builder()
				.id(virtualItemId).barcode(itemBarcode).statusCode("!").build());
			sierraItemsAPIFixture.mockUpdateItem(virtualItemId);
			sierraItemsAPIFixture.mockGetItemById(supplierItemId, SierraItem.builder()
				.id(supplierItemId).barcode(itemBarcode).statusCode("t").build());
			sierraItemsAPIFixture.mockUpdateItem(supplierItemId);

			return new Loan(patronRequest, homeBarcode, virtualBarcode, itemBarcode);
		}

		private void attempt(PatronRequestStateTransition transition, PatronRequest patronRequest) {
			singleValueFrom(requestWorkflowContextHelper.fromPatronRequest(patronRequest)
				.flatMap(transition::attempt)
				.timeout(Duration.ofSeconds(30)));
		}
	}

	@TestInstance(PER_CLASS)
	@Nested
	class SierraHostLmsClientPlaceRequestTests {
		private static final String HOST_LMS_CODE = "sierra-place-hold-tests";
		private static final String ITEM_HOST_LMS_CODE = "sierra-place-item-hold-tests";

		@Inject
		private HostLmsFixture hostLmsFixture;
		@Inject
		private ReferenceValueMappingFixture referenceValueMappingFixture;
		@Inject
		private AgencyFixture agencyFixture;
		@Inject
		private SierraApiFixtureProvider sierraApiFixtureProvider;

		private SierraPatronsAPIFixture sierraPatronsAPIFixture;
		private SierraItemsAPIFixture sierraItemsAPIFixture;

		@BeforeEach
		void beforeEach(MockServerClient mockServerClient) {
			final String TOKEN = "test-token";
			final String BASE_URL = "https://supplying-agency-service-tests.com";
			final String KEY = "supplying-agency-service-key";
			final String SECRET = "supplying-agency-service-secret";

			SierraTestUtils.mockFor(mockServerClient, BASE_URL)
				.setValidCredentials(KEY, SECRET, TOKEN, 3600);

			referenceValueMappingFixture.deleteAll();
			agencyFixture.deleteAll();
			hostLmsFixture.deleteAll();

			hostLmsFixture.createSierraHostLms(HOST_LMS_CODE, KEY, SECRET, BASE_URL, "title");
			hostLmsFixture.createSierraHostLms(ITEM_HOST_LMS_CODE, KEY, SECRET, BASE_URL, "item");

			sierraPatronsAPIFixture = sierraApiFixtureProvider.patrons(mockServerClient, null);
			sierraItemsAPIFixture = sierraApiFixtureProvider.items(mockServerClient, null);
		}

		@Test
		void canPlaceATitleLevelHoldRequestAtSupplyingAgency() {
			// Arrange
			final var patronRequestId = UUID.randomUUID().toString();

			sierraPatronsAPIFixture.mockPlacePatronHoldRequest("1000002", "b", 4093753);

			sierraPatronsAPIFixture.mockGetHoldsForPatronReturningSingleItemHold("1000002",
				"https://sandbox.iii.com/iii/sierra-api/v6/patrons/holds/864904",
				"Consortial Hold. tno=" + patronRequestId, "6747235");

			sierraItemsAPIFixture.mockGetItemById("6747235",
				SierraItem.builder()
					.id("6747235")
					.barcode("38275735")
					.statusCode("-")
					.build());

			// Act
			final var client = hostLmsFixture.createClient(HOST_LMS_CODE);

			final var placedRequest = singleValueFrom(client.placeHoldRequestAtSupplyingAgency(
				PlaceHoldRequestParameters.builder()
					.localBibId("4093753")
					.localPatronId("1000002")
					.patronRequestId(patronRequestId)
					.build()));

			// Assert
			assertThat(placedRequest, allOf(
				is(notNullValue()),
				LocalRequestMatchers.hasLocalId("864904"),
				LocalRequestMatchers.hasRequestedItemId("6747235"),
				LocalRequestMatchers.hasRequestedItemBarcode("38275735"),
				hasLocalStatus("CONFIRMED")
			));
		}

		@Test
		void anItemHoldPlacedAtTheSupplierReportsTheCopyItIsOn() {
			// Arrange
			final var patronRequestId = UUID.randomUUID().toString();
			final var localPatronId = generateNumericLocalIdAsString();
			final var localItemId = generateNumericLocalIdAsString();

			sierraPatronsAPIFixture.mockPlacePatronHoldRequest(localPatronId, "i", Integer.valueOf(localItemId));

			sierraPatronsAPIFixture.mockGetHoldsForPatronReturningSingleItemHold(localPatronId,
				"https://sandbox.iii.com/iii/sierra-api/v6/patrons/holds/864908",
				"Consortial Hold. tno=" + patronRequestId, localItemId);

			sierraItemsAPIFixture.mockGetItemById(localItemId, SierraItem.builder()
				.id(localItemId)
				.barcode("38275737")
				.statusCode("-")
				.build());

			// Act
			final var client = hostLmsFixture.createClient(ITEM_HOST_LMS_CODE);

			final var placedRequest = singleValueFrom(client.placeHoldRequestAtSupplyingAgency(
				PlaceHoldRequestParameters.builder()
					.localItemId(localItemId)
					.localPatronId(localPatronId)
					.patronRequestId(patronRequestId)
					.build()));

			// Assert
			assertThat(placedRequest, allOf(
				LocalRequestMatchers.hasLocalId("864908"),
				LocalRequestMatchers.hasRequestedItemId(localItemId),
				LocalRequestMatchers.hasRequestedItemBarcode("38275737"),
				hasLocalStatus("CONFIRMED")));
		}

		@Test
		void shouldTolerateTitleRequestTakingTimeToBecomeItemLevel() {
			// Arrange
			final var patronRequestId = UUID.randomUUID().toString();
			final var localPatronId = "285374";
			final Integer localBibId = 4093753;

			sierraPatronsAPIFixture.mockPlacePatronHoldRequest(localPatronId, "b",
				localBibId);

			sierraPatronsAPIFixture.mockGetHoldsForPatronReturningSingleBibHold(localPatronId,
				"https://sandbox.iii.com/iii/sierra-api/v6/patrons/holds/864904",
				"Consortial Hold. tno=" + patronRequestId, "4573643");

			// Act
			final var client = hostLmsFixture.createClient(HOST_LMS_CODE);

			final var placedRequest = singleValueFrom(client.placeHoldRequestAtSupplyingAgency(
				PlaceHoldRequestParameters.builder()
					.localBibId(localBibId.toString())
					.localPatronId(localPatronId)
					.patronRequestId(patronRequestId)
					.build()));

			// Assert
			assertThat(placedRequest, allOf(
				is(notNullValue()),
				LocalRequestMatchers.hasLocalId("864904"),
				hasLocalStatus("PLACED"),
				LocalRequestMatchers.hasNoRequestedItemId(),
				LocalRequestMatchers.hasNoRequestedItemBarcode()
			));
		}

		@Test
		void shouldTolerateItemNotFoundAfterTitleRequestChangesToItemRequest() {
			// Arrange
			final var patronRequestId = UUID.randomUUID().toString();
			final var localPatronId = "8058274";
			final Integer localBibId = 4093753;
			final var localItemId = "6721574";

			sierraPatronsAPIFixture.mockPlacePatronHoldRequest(localPatronId, "b", localBibId);

			sierraPatronsAPIFixture.mockGetHoldsForPatronReturningSingleItemHold(localPatronId,
				"https://sandbox.iii.com/iii/sierra-api/v6/patrons/holds/864904",
				"Consortial Hold. tno=" + patronRequestId, localItemId);

			sierraItemsAPIFixture.mockGetItemByIdReturnNoRecordsFound(localItemId);

			// Act
			final var client = hostLmsFixture.createClient(HOST_LMS_CODE);

			final var placedRequest = singleValueFrom(client.placeHoldRequestAtSupplyingAgency(
				PlaceHoldRequestParameters.builder()
					.localBibId(localBibId.toString())
					.localPatronId(localPatronId)
					.patronRequestId(patronRequestId)
					.build()));

			// Assert
			assertThat(placedRequest, allOf(
				is(notNullValue()),
				LocalRequestMatchers.hasLocalId("864904"),
				LocalRequestMatchers.hasRequestedItemId(localItemId),
				LocalRequestMatchers.hasNoRequestedItemBarcode(),
				hasLocalStatus("CONFIRMED")
			));
		}

		@Test
		void shouldHandleSierraXCircThisRecordIsNotAvailableError() {
			// Arrange
			final var patronRequestId = UUID.randomUUID().toString();
			final var localPatronId = "567215";
			final var localBibId = 23423423;
			final var localItemId = "6721574";

			sierraPatronsAPIFixture.mockNoHoldsForPatron(localPatronId);
			sierraPatronsAPIFixture.thisRecordIsNotAvailableResponse(localPatronId, "b");

			sierraItemsAPIFixture.mockGetItemById("23423423",
				SierraItem.builder()
					.id(localItemId)
					.statusCode("-")
					.build());

			// Act
			final var client = hostLmsFixture.createClient(HOST_LMS_CODE);

			final var problem = assertThrows(ThrowableProblem.class,
				() -> singleValueFrom(client.placeHoldRequestAtSupplyingAgency(
					PlaceHoldRequestParameters.builder()
						.localBibId(Integer.toString(localBibId))
						.localPatronId(localPatronId)
						.patronRequestId(patronRequestId)
						.build())));

			// Assert
			assertThat(problem, allOf(
				hasRequestMethod("POST"),
				hasRequestUrl("https://supplying-agency-service-tests.com/iii/sierra-api/v6/patrons/%s/holds/requests".formatted(localPatronId)),
				hasNoRequestBody()
			));

			assertThat(problem.toString(), containsString("sierra-place-hold-tests XCirc Error: This record is not available"));
			assertThat(problem.toString(), containsString("responseBody"));
			assertThat(problem.toString(), containsString("additionalData"));
			// A bib-level hold names a bib: it is reported as one, and no item is read by its number
			assertThat(problem.toString(), containsString("bib={id=23423423}"));
			sierraItemsAPIFixture.verifyNoGetItemRequestMade("23423423");
		}

		@Test
		void aRefusedItemHoldKeepsItsReasonWhenSierraHasNoSuchItem() {
			// Arrange
			final var patronRequestId = UUID.randomUUID().toString();
			final var localPatronId = generateNumericLocalIdAsString();
			final var localItemId = generateNumericLocalIdAsString();

			sierraPatronsAPIFixture.mockNoHoldsForPatron(localPatronId);
			sierraPatronsAPIFixture.thisRecordIsNotAvailableResponse(localPatronId, "i");
			sierraItemsAPIFixture.mockGetItemByIdReturnNoRecordsFound(localItemId);

			// Act
			final var client = hostLmsFixture.createClient(ITEM_HOST_LMS_CODE);

			final var problem = assertThrows(ThrowableProblem.class,
				() -> singleValueFrom(client.placeHoldRequestAtSupplyingAgency(
					PlaceHoldRequestParameters.builder()
						.localItemId(localItemId)
						.localPatronId(localPatronId)
						.patronRequestId(patronRequestId)
						.build())));

			// Assert
			assertThat(problem.toString(), allOf(
				containsString("XCirc Error: This record is not available"),
				containsString("item={lookup=record not found}")));
		}

		@Test
		void aRefusedHoldKeepsItsReasonWhenSierraCannotReadThePatron() {
			// Arrange
			final var patronRequestId = UUID.randomUUID().toString();
			final var localPatronId = generateNumericLocalIdAsString();
			final var localBibId = generateNumericLocalIdAsString();

			sierraPatronsAPIFixture.mockNoHoldsForPatron(localPatronId);
			sierraPatronsAPIFixture.problemWithLibraryRecordResponse(localPatronId, "b");
			sierraPatronsAPIFixture.noRecordsFoundWhenGettingPatronByLocalId(localPatronId);

			// Act
			final var client = hostLmsFixture.createClient(HOST_LMS_CODE);

			final var problem = assertThrows(SupplierRefusedRequestProblem.class,
				() -> singleValueFrom(client.placeHoldRequestAtSupplyingAgency(
					PlaceHoldRequestParameters.builder()
						.localBibId(localBibId)
						.localPatronId(localPatronId)
						.localPatronType("15")
						.patronRequestId(patronRequestId)
						.build())));

			// Assert
			assertThat(problem.toString(), allOf(
				containsString("There is a problem with the patron's library record"),
				containsString("patron={lookup=record not found}")));
		}

		@Test
		void aHoldThisRequestAlreadyPlacedIsUsedInsteadOfPlacingAnother() {
			// Arrange
			final var patronRequestId = UUID.randomUUID().toString();
			final var localPatronId = generateNumericLocalIdAsString();
			final var localItemId = generateNumericLocalIdAsString();

			sierraPatronsAPIFixture.mockItemHoldAlreadyPlaced(localPatronId,
				"https://sandbox.iii.com/iii/sierra-api/v6/patrons/holds/864907",
				"Consortial Hold. tno=" + patronRequestId, localItemId);
			sierraPatronsAPIFixture.mockPlacePatronHoldRequest(localPatronId, "i", Integer.valueOf(localItemId));

			sierraItemsAPIFixture.mockGetItemById(localItemId, SierraItem.builder()
				.id(localItemId)
				.barcode("38275736")
				.statusCode("-")
				.build());

			// Act
			final var client = hostLmsFixture.createClient(ITEM_HOST_LMS_CODE);

			final var placedRequest = singleValueFrom(client.placeHoldRequestAtSupplyingAgency(
				PlaceHoldRequestParameters.builder()
					.localItemId(localItemId)
					.localPatronId(localPatronId)
					.patronRequestId(patronRequestId)
					.build()));

			// Assert
			assertThat(placedRequest, allOf(
				LocalRequestMatchers.hasLocalId("864907"),
				LocalRequestMatchers.hasRequestedItemId(localItemId)));

			sierraPatronsAPIFixture.verifyNoPlaceHoldRequestMade(localPatronId);
		}

		@Test
		void aHoldAnEarlierSupplierOnThisSierraLeftIsNotUsedForTheNewCopy() {
			// Arrange
			final var patronRequestId = UUID.randomUUID().toString();
			final var localPatronId = generateNumericLocalIdAsString();
			final var earlierItemId = generateNumericLocalIdAsString();
			final var localItemId = generateNumericLocalIdAsString();

			sierraPatronsAPIFixture.mockEarlierSupplierHoldThenNewHold(localPatronId,
				"Consortial Hold. tno=" + patronRequestId,
				"https://sandbox.iii.com/iii/sierra-api/v6/patrons/holds/864910", earlierItemId,
				"https://sandbox.iii.com/iii/sierra-api/v6/patrons/holds/864911", localItemId);
			sierraPatronsAPIFixture.mockPlacePatronHoldRequest(localPatronId, "i", Integer.valueOf(localItemId));

			sierraItemsAPIFixture.mockGetItemById(localItemId, SierraItem.builder()
				.id(localItemId)
				.barcode("38275738")
				.statusCode("-")
				.build());

			// Act
			final var client = hostLmsFixture.createClient(ITEM_HOST_LMS_CODE);

			final var placedRequest = singleValueFrom(client.placeHoldRequestAtSupplyingAgency(
				PlaceHoldRequestParameters.builder()
					.localItemId(localItemId)
					.localPatronId(localPatronId)
					.patronRequestId(patronRequestId)
					.build()));

			// Assert
			// The new hold: placed, and found among the two that carry this request's id
			assertThat(placedRequest, allOf(
				LocalRequestMatchers.hasLocalId("864911"),
				LocalRequestMatchers.hasRequestedItemId(localItemId)));
		}

		@Test
		void anEarlierSuppliersHoldIsNotTakenWhileSierraHasYetToListTheNewOne() {
			// Arrange: the request moved between two lenders on this Sierra. After placing, Sierra lists
			// only the earlier lender's hold at first; it must not be taken for the new copy
			final var patronRequestId = UUID.randomUUID().toString();
			final var localPatronId = generateNumericLocalIdAsString();
			final var earlierItemId = generateNumericLocalIdAsString();
			final var localItemId = generateNumericLocalIdAsString();

			// Two reads see only the earlier hold: the look before placing, and the first after it
			sierraPatronsAPIFixture.mockEarlierSupplierHoldThenNewHold(localPatronId,
				"Consortial Hold. tno=" + patronRequestId,
				"https://sandbox.iii.com/iii/sierra-api/v6/patrons/holds/864912", earlierItemId,
				"https://sandbox.iii.com/iii/sierra-api/v6/patrons/holds/864913", localItemId, 2);
			sierraPatronsAPIFixture.mockPlacePatronHoldRequest(localPatronId, "i", Integer.valueOf(localItemId));

			sierraItemsAPIFixture.mockGetItemById(localItemId, SierraItem.builder()
				.id(localItemId)
				.barcode("38275739")
				.statusCode("-")
				.build());

			// Act
			final var client = hostLmsFixture.createClient(ITEM_HOST_LMS_CODE);

			final var placedRequest = singleValueFrom(client.placeHoldRequestAtSupplyingAgency(
				PlaceHoldRequestParameters.builder()
					.localItemId(localItemId)
					.localPatronId(localPatronId)
					.patronRequestId(patronRequestId)
					.build()));

			// Assert: the look after placing tried again, and took the hold on the new copy
			assertThat(placedRequest, allOf(
				LocalRequestMatchers.hasLocalId("864913"),
				LocalRequestMatchers.hasRequestedItemId(localItemId)));
		}

		@Test
		void noHoldIsPlacedWhenThePatronsHoldsCannotBeRead() {
			// Placing blind would post a hold the read-back, the same read, would likely miss: the
			// request would then error with a hold in Sierra that DCB has no record of
			final var patronRequestId = UUID.randomUUID().toString();
			final var localPatronId = generateNumericLocalIdAsString();
			final var localItemId = generateNumericLocalIdAsString();

			sierraPatronsAPIFixture.mockGetHoldsForPatronServerError(localPatronId);
			sierraPatronsAPIFixture.mockPlacePatronHoldRequest(localPatronId, "i", Integer.valueOf(localItemId));

			final var client = hostLmsFixture.createClient(ITEM_HOST_LMS_CODE);

			assertThrows(RuntimeException.class, () -> singleValueFrom(client.placeHoldRequestAtSupplyingAgency(
				PlaceHoldRequestParameters.builder()
					.localItemId(localItemId)
					.localPatronId(localPatronId)
					.patronRequestId(patronRequestId)
					.build())));

			sierraPatronsAPIFixture.verifyNoPlaceHoldRequestMade(localPatronId);
		}

		@Test
		void shouldReportThePatronRecordWhenXCircRejectsTheLibraryRecord() {
			// Arrange
			final var patronRequestId = UUID.randomUUID().toString();
			// Distinct from the patron used by the record-not-available test, so that the
			// two XCirc hold request mocks cannot match each other's requests
			final var localPatronId = generateNumericLocalIdAsString();
			final var localBibId = generateNumericLocalIdAsString();

			sierraPatronsAPIFixture.problemWithLibraryRecordResponse(localPatronId, "b");

			sierraPatronsAPIFixture.mockGetPatronById(localPatronId,
				SierraPatronRecord.builder()
					.id(parseInt(localPatronId))
					.patronType(15)
					.expirationDate("2020-01-01")
					.homeLibraryCode("home-library")
					.build());

			// The most common cause is the patron being at their MAX HOLDS limit, which is
			// only visible by comparing this count against the library's Patron Blocks table
			sierraPatronsAPIFixture.mockGetHoldsForPatronReturningCount(localPatronId, 25);

			// Act
			final var client = hostLmsFixture.createClient(HOST_LMS_CODE);

			final var problem = assertThrows(SupplierRefusedRequestProblem.class,
				() -> singleValueFrom(client.placeHoldRequestAtSupplyingAgency(
					PlaceHoldRequestParameters.builder()
						.localBibId(localBibId)
						.localPatronId(localPatronId)
						.localPatronType("15")
						.patronRequestId(patronRequestId)
						.build())));

			// Assert
			// Only the lending library's staff can clear it, so it is a refusal DCB can route around
			assertThat(problem.getHostLmsCode(), is(HOST_LMS_CODE));
			assertThat(problem.getTitle(), is(("%s's Sierra refused the hold because of DCB's patron record there "
				+ "(P TYPE 15), not because of the item").formatted(HOST_LMS_CODE)));
			assertThat(problem.toString(), allOf(
				containsString("sierra-place-hold-tests XCirc Error: There is a problem with the patron's library record"),
				// The fault is with the patron, so the diagnostics must describe the patron
				containsString("expirationDate=2020-01-01"),
				containsString("patronType=15"),
				containsString("hasBarcodes=false"),
				containsString("currentHoldCount=25")
			));

			// The item is not at fault and must not be blamed for this
			assertThat(problem.toString(), not(containsString("This record is not available")));
		}

		@Test
		void cannotPlaceRequestWhenHoldPolicyIsInvalid() {
			// Arrange
			hostLmsFixture.createSierraHostLms("invalid-hold-policy",
				"key", "secret", "https://sierra-place-request-tests.com", "invalid");

			// Act
			final var client = hostLmsFixture.createClient("invalid-hold-policy");

			// Act
			final var exception = assertThrows(RuntimeException.class,
				() -> singleValueFrom(client.placeHoldRequestAtSupplyingAgency(
					PlaceHoldRequestParameters.builder().build())));

			// Assert
			assertThat(exception, messageContains("Invalid hold policy for Host LMS"));
		}
	}

	@TestInstance(PER_CLASS)
	@Nested
	class SierraHostLmsClientRenewalTests {
		private static final String CIRCULATING_HOST_LMS_CODE = "sierra-item-circulating";
		private static final String BASE_URL = "https://renewal-api-tests.com";

		private static final String RENEWAL_BLOCKING_BASE_URL = "https://sierra-renewal-blocking-holds.com";
		private static final String RENEWAL_BLOCKING_KEY = "renewal-blocking-key";
		private static final String RENEWAL_BLOCKING_SECRET = "renewal-blocking-secret";
		private static final String TITLE_HOLDS_HOST_LMS = "sierra-title-holds";
		private static final String TITLE_UNFILLED_HOST_LMS = "sierra-title-unfilled";
		private static final String TITLE_PER_COPY_HOST_LMS = "sierra-title-per-copy";
		private static final String TITLE_PER_COPY_LISTED_HOST_LMS = "sierra-title-per-copy-listed";
		private static final String ITEM_HOLDS_HOST_LMS = "sierra-item-holds";
		private static final String UNSET_HOST_LMS = "sierra-holds-unset";
		private static final String REWORDED_HOST_LMS = "sierra-reworded-messages";

		@Inject private SierraApiFixtureProvider sierraApiFixtureProvider;
		@Inject private HostLmsFixture hostLmsFixture;
		@Inject private AlarmRepository alarmRepository;

		private SierraItemsAPIFixture sierraItemsAPIFixture;
		private SierraPatronsAPIFixture sierraPatronsAPIFixture;
		private SierraBibsAPIFixture sierraBibsAPIFixture;

		@BeforeAll
		public void beforeAll(MockServerClient mockServerClient) {
			final String TOKEN = "test-token";
			final String KEY = "renewal-key";
			final String SECRET = "renewal-secret";

			SierraTestUtils.mockFor(mockServerClient, BASE_URL)
				.setValidCredentials(KEY, SECRET, TOKEN, 3600);

			sierraItemsAPIFixture = sierraApiFixtureProvider.items(mockServerClient, null);
			sierraPatronsAPIFixture = sierraApiFixtureProvider.patrons(mockServerClient, null);

			final var sierraLoginFixture = sierraApiFixtureProvider.login(mockServerClient, null);

			sierraLoginFixture.failLoginsForAnyOtherCredentials(KEY, SECRET);

			hostLmsFixture.deleteAll();

			hostLmsFixture.createSierraHostLms(CIRCULATING_HOST_LMS_CODE, KEY, SECRET, BASE_URL, "item");

			SierraTestUtils.mockFor(mockServerClient, RENEWAL_BLOCKING_BASE_URL)
				.setValidCredentials(RENEWAL_BLOCKING_KEY, RENEWAL_BLOCKING_SECRET, "renewal-blocking-token", 3600);

			sierraBibsAPIFixture = sierraApiFixtureProvider.bibs(mockServerClient);

			hostLmsFixture.createSierraHostLms(TITLE_HOLDS_HOST_LMS, renewalBlockingHoldsConfig("title"));
			hostLmsFixture.createSierraHostLms(TITLE_UNFILLED_HOST_LMS, renewalBlockingHoldsConfig("title-unfilled"));
			hostLmsFixture.createSierraHostLms(ITEM_HOLDS_HOST_LMS, renewalBlockingHoldsConfig("item"));

			final var twoPerCopy = renewalBlockingHoldsConfig("title-per-copy");
			twoPerCopy.put(RenewalBlockingHolds.PER_COPY_KEY, 2);
			hostLmsFixture.createSierraHostLms(TITLE_PER_COPY_HOST_LMS, twoPerCopy);

			final var twoPerCopyListed = renewalBlockingHoldsConfig("title-per-copy");
			twoPerCopyListed.put(RenewalBlockingHolds.PER_COPY_KEY, 2);
			twoPerCopyListed.put(RenewalBlockingHolds.COPY_STATUSES_KEY, List.of("-", "t", "!", "#"));
			hostLmsFixture.createSierraHostLms(TITLE_PER_COPY_LISTED_HOST_LMS, twoPerCopyListed);
			hostLmsFixture.createSierraHostLms(UNSET_HOST_LMS, renewalBlockingHoldsConfig(null));

			final var reworded = renewalBlockingHoldsConfig(null);
			reworded.put(SierraRecognisedMessages.SETTING, Map.of(
				SierraRecognisedMessages.TOO_SOON_TO_RENEW, List.of("wait before renewing")));
			hostLmsFixture.createSierraHostLms(REWORDED_HOST_LMS, reworded);
		}

		@Test
		void aRefusalInWordingNotSeenBeforeStillRefusesAndIsAlarmedWithItsDigitsMasked() {
			final var alarmCode = "ILS." + CIRCULATING_HOST_LMS_CODE + ".SIERRA_RENEWAL_REFUSAL_UNRECOGNISED";
			singleValueFrom(alarmRepository.delete(UUIDUtils.generateAlarmId(alarmCode)));

			final var problem = renewalDenied(CIRCULATING_HOST_LMS_CODE, "  RENEWED 3 TIMES ALREADY");

			assertThat(problem, instanceOf(RenewalRefusal.class));
			final var alarm = singleValueFrom(alarmRepository.findByCode(alarmCode));
			assertThat(alarm, notNullValue());
			assertThat(String.valueOf(alarm.getAlarmDetails()), allOf(
				containsString("RENEWED # TIMES ALREADY"),
				not(containsString("3 TIMES"))));
		}

		@Test
		void aRefusalInWordingSeenBeforeRaisesNoAlarm() {
			final var alarmCode = "ILS." + CIRCULATING_HOST_LMS_CODE + ".SIERRA_RENEWAL_REFUSAL_UNRECOGNISED";
			singleValueFrom(alarmRepository.delete(UUIDUtils.generateAlarmId(alarmCode)));

			final var problem = renewalDenied(CIRCULATING_HOST_LMS_CODE, "  RENEW NOT ALLOWED");

			assertThat(problem, instanceOf(RenewalRefusal.class));
			assertThat(singleValueFrom(alarmRepository.findByCode(alarmCode)), nullValue());
		}

		@Test
		void aTooSoonWordingTheLibraryAddedIsNotARefusal() {
			assertThat(renewalDenied(REWORDED_HOST_LMS, "  PLEASE WAIT BEFORE RENEWING"),
				not(instanceOf(RenewalRefusal.class)));
			assertThat(renewalDenied(REWORDED_HOST_LMS, "  TOO SOON TO RENEW"),
				not(instanceOf(RenewalRefusal.class)));
			assertThat(renewalDenied(CIRCULATING_HOST_LMS_CODE, "  PLEASE WAIT BEFORE RENEWING"),
				instanceOf(RenewalRefusal.class));
		}

		private ThrowableProblem renewalDenied(String hostLmsCode, String description) {
			final var itemId = generateNumericLocalIdAsString();
			final var patronId = generateNumericLocalIdAsString();
			final var checkoutId = generateNumericLocalIdAsString();

			sierraItemsAPIFixture.checkoutsForItem(itemId, CheckoutEntry.builder().id(checkoutId).patron(patronId).build());
			sierraPatronsAPIFixture.mockRenewalDenied(checkoutId, description);

			final var renewal = HostLmsRenewal.builder()
				.localItemId(itemId)
				.localPatronId(patronId)
				.localItemBarcode(generateNumericLocalIdAsString())
				.localPatronBarcode(generateNumericLocalIdAsString())
				.build();

			final var client = hostLmsFixture.createClient(hostLmsCode);

			return assertThrows(ThrowableProblem.class, () -> singleValueFrom(client.renew(renewal)));
		}

		@Test
		void shouldFetchItemCheckouts() {
			// Arrange
			final var itemId = generateNumericLocalIdAsString();
			final var patronId = generateNumericLocalIdAsString();
			final var itemBarcode = generateNumericLocalIdAsString();
			final var patronBarcode = generateNumericLocalIdAsString();

			final var hostLmsRenewal = HostLmsRenewal.builder()
				.localItemId(itemId)
				.localPatronId(patronId)
				.localItemBarcode(itemBarcode)
				.localPatronBarcode(patronBarcode)
				.build();

			final var checkoutId = generateNumericLocalIdAsString();

			final var checkout = CheckoutEntry.builder()
				.id(toSierraUrl(patronCheckoutPath(checkoutId)))
				.patron(toSierraUrl(patronPath(patronId)))
				.item(toSierraUrl(itemPath(itemId)))
				.barcode(itemBarcode)
				.build();

			sierraItemsAPIFixture.checkoutsForItem(itemId, checkout);
			sierraPatronsAPIFixture.mockRenewalSuccess(checkoutId, checkout);

			// Act
			final var client = hostLmsFixture.createClient(CIRCULATING_HOST_LMS_CODE);

			final var response = singleValueFrom(client.renew(hostLmsRenewal));

			// Assert
			assertThat(response, is(notNullValue()));
			assertThat(response, allOf(
				hasProperty("localItemId", is(itemId)),
				hasProperty("localPatronId", is(patronId)),
				hasProperty("localItemBarcode", is(itemBarcode)),
				hasProperty("localPatronBarcode", is(patronBarcode))
			));
		}

		@Test
		void aRenewalReportsTheNewDueDateAtTheLendingLibrary() {
			// Arrange
			final var itemId = generateNumericLocalIdAsString();
			final var patronId = generateNumericLocalIdAsString();
			final var checkoutId = generateNumericLocalIdAsString();

			final var checkout = CheckoutEntry.builder()
				.id(toSierraUrl(patronCheckoutPath(checkoutId)))
				.patron(toSierraUrl(patronPath(patronId)))
				.item(toSierraUrl(itemPath(itemId)))
				.dueDate("2026-12-10T08:00:00Z")
				.build();

			sierraItemsAPIFixture.checkoutsForItem(itemId, checkout);
			sierraPatronsAPIFixture.mockRenewalSuccess(checkoutId, checkout);

			// Act
			final var client = hostLmsFixture.createClient(CIRCULATING_HOST_LMS_CODE);

			final var response = singleValueFrom(client.renew(HostLmsRenewal.builder()
				.localItemId(itemId)
				.localPatronId(patronId)
				.build()));

			// Assert
			assertThat(response, hasProperty("dueDate", is(Instant.parse("2026-12-10T08:00:00Z"))));
		}

		@Test
		void shouldReturnProblemWhenNoCheckoutRecordsAreFound() {
			// Arrange
			final var itemId = generateNumericLocalIdAsString();
			final var patronId = generateNumericLocalIdAsString();
			final var itemBarcode = generateNumericLocalIdAsString();
			final var patronBarcode = generateNumericLocalIdAsString();

			final var hostLmsRenewal = HostLmsRenewal.builder()
				.localItemId(itemId)
				.localPatronId(patronId)
				.localItemBarcode(itemBarcode)
				.localPatronBarcode(patronBarcode)
				.build();

			sierraItemsAPIFixture.checkoutsForItem(itemId, emptyList());

			// Act
			final var client = hostLmsFixture.createClient(CIRCULATING_HOST_LMS_CODE);

			final var problem = assertThrows(ThrowableProblem.class,
				() -> singleValueFrom(client.renew(hostLmsRenewal)));

			// Assert
			assertThat(problem, allOf(
				hasProperty("title", is("Checkout ID not found for renewal")),
				hasProperty("detail", is("No checkout records returned"))
			));
		}

		@Test
		void shouldReturnProblemWhenNoCheckoutsMatchPatronId() {
			// Arrange
			final var itemId = generateNumericLocalIdAsString();
			final var patronId = generateNumericLocalIdAsString();
			final var itemBarcode = generateNumericLocalIdAsString();
			final var patronBarcode = generateNumericLocalIdAsString();

			final var hostLmsRenewal = HostLmsRenewal.builder()
				.localItemId(itemId)
				.localPatronId(patronId)
				.localItemBarcode(itemBarcode)
				.localPatronBarcode(patronBarcode)
				.build();

			// With different checkout and patron IDs
			sierraItemsAPIFixture.checkoutsForItem(itemId,
				CheckoutEntry.builder()
					.id(generateNumericLocalIdAsString())
					.patron(generateNumericLocalIdAsString())
					.build());

			// Act
			final var client = hostLmsFixture.createClient(CIRCULATING_HOST_LMS_CODE);

			final var problem = assertThrows(ThrowableProblem.class,
				() -> singleValueFrom(client.renew(hostLmsRenewal)));

			// Assert
			assertThat(problem, allOf(
				hasProperty("title", is("Checkout ID not found for renewal")),
				hasProperty("detail", is("No checkouts matching local patron id found"))
			));
		}

		@Test
		void shouldReturnProblemWhenMultipleCheckoutsMatchPatronId() {
			// Arrange
			final var itemId = generateNumericLocalIdAsString();
			final var patronId = generateNumericLocalIdAsString();
			final var itemBarcode = generateNumericLocalIdAsString();
			final var patronBarcode = generateNumericLocalIdAsString();

			final var hostLmsRenewal = HostLmsRenewal.builder()
				.localItemId(itemId)
				.localPatronId(patronId)
				.localItemBarcode(itemBarcode)
				.localPatronBarcode(patronBarcode)
				.build();

			// With different checkout and item IDs
			sierraItemsAPIFixture.checkoutsForItem(itemId, List.of(
				CheckoutEntry.builder()
					.id(generateNumericLocalIdAsString())
					.item(generateNumericLocalIdAsString())
					.patron(patronId)
					.build(),
				CheckoutEntry.builder()
					.id(generateNumericLocalIdAsString())
					.item(generateNumericLocalIdAsString())
					.patron(patronId)
					.build()
			));

			// Act
			final var client = hostLmsFixture.createClient(CIRCULATING_HOST_LMS_CODE);

			final var problem = assertThrows(ThrowableProblem.class,
				() -> singleValueFrom(client.renew(hostLmsRenewal)));

			// Assert
			assertThat(problem, allOf(
				hasProperty("title", is("Checkout ID not found for renewal")),
				hasProperty("detail", is("Multiple checkouts matching local patron id found"))
			));
		}

		@Test
		void shouldReturnProblemWhenGetCheckoutsFails() {
			// Arrange
			final var itemId = generateNumericLocalIdAsString();
			final var patronId = generateNumericLocalIdAsString();
			final var itemBarcode = generateNumericLocalIdAsString();
			final var patronBarcode = generateNumericLocalIdAsString();

			final var hostLmsRenewal = HostLmsRenewal.builder()
				.localItemId(itemId)
				.localPatronId(patronId)
				.localItemBarcode(itemBarcode)
				.localPatronBarcode(patronBarcode)
				.build();

			sierraItemsAPIFixture.checkoutsForItemWithNoRecordsFound(itemId);

			// Act
			final var client = hostLmsFixture.createClient(CIRCULATING_HOST_LMS_CODE);

			final var problem = assertThrows(ThrowableProblem.class,
				() -> singleValueFrom(client.renew(hostLmsRenewal)));

			// Assert
			assertThat(problem, allOf(
				hasMessageForRequest("GET", itemCheckoutPath(itemId)),
				hasResponseStatusCode(404),
				hasJsonResponseBodyProperty("code", 107),
				hasJsonResponseBodyProperty("httpStatus", 404),
				hasJsonResponseBodyProperty("name", "Record not found"),
				hasJsonResponseBodyProperty("specificCode", 0),
				hasRequestMethod("GET"),
				hasRequestUrl(toSierraUrl(itemCheckoutPath(itemId))),
				hasHttpVersion("HTTP_1_1")
			));
		}

		@Test
		void shouldReturnProblemWhenPostRenewalFails() {
			// Arrange
			final var itemId = generateNumericLocalIdAsString();
			final var patronId = generateNumericLocalIdAsString();
			final var itemBarcode = generateNumericLocalIdAsString();
			final var patronBarcode = generateNumericLocalIdAsString();

			final var hostLmsRenewal = HostLmsRenewal.builder()
				.localItemId(itemId)
				.localPatronId(patronId)
				.localItemBarcode(itemBarcode)
				.localPatronBarcode(patronBarcode)
				.build();

			final var checkoutId = generateNumericLocalIdAsString();

			sierraItemsAPIFixture.checkoutsForItem(itemId,
				CheckoutEntry.builder()
					.id(checkoutId)
					.patron(patronId)
					.build());

			sierraPatronsAPIFixture.mockRenewalNoRecordsFound(checkoutId);

			// Act
			final var client = hostLmsFixture.createClient(CIRCULATING_HOST_LMS_CODE);

			final var problem = assertThrows(ThrowableProblem.class,
				() -> singleValueFrom(client.renew(hostLmsRenewal)));

			// Assert
			assertThat(problem, allOf(
				hasMessageForRequest("POST", renewalPath(checkoutId)),
				hasResponseStatusCode(404),
				hasJsonResponseBodyProperty("code", 107),
				hasJsonResponseBodyProperty("httpStatus", 404),
				hasJsonResponseBodyProperty("name", "Record not found"),
				hasJsonResponseBodyProperty("specificCode", 0),
				hasRequestMethod("POST"),
				hasRequestUrl(toSierraUrl(renewalPath(checkoutId))),
				hasHttpVersion("HTTP_1_1")
			));
		}

		private static String toSierraUrl(String subPath) {
			return BASE_URL + subPath;
		}

		@Test
		void titleHoldsCountAgainstACheckedOutCopyThatReadsWithNoHoldCountOfItsOwn() {
			final var itemId = sierraItemsAPIFixture.generateLocalItemId();
			final var bibId = "uncounted-" + itemId;

			sierraItemsAPIFixture.mockGetItemOnLoanWithNoHoldCount(itemId, bibId);
			sierraBibsAPIFixture.mockGetBibHoldCount(bibId, 2);

			final var item = getItem(TITLE_HOLDS_HOST_LMS, itemId);

			assertThat(item, allOf(
				hasHoldCount(2),
				hasTitleHoldCount(is(2))));
		}

		@Test
		void titleHoldsCountAgainstACheckedOutCopyWhereTheLibraryChoseTitleHolds() {
			final var itemId = sierraItemsAPIFixture.generateLocalItemId();
			final var bibId = "title-" + itemId;

			sierraItemsAPIFixture.mockGetItemOnLoanWithNoItemHolds(itemId, bibId);
			sierraBibsAPIFixture.mockGetBibHoldCount(bibId, 2);

			final var item = getItem(TITLE_HOLDS_HOST_LMS, itemId);

			assertThat(item, allOf(
				hasHoldCount(2),
				hasTitleHoldCount(is(2))));
		}

		@Test
		void aTitleHoldAFreeCopyOnTheShelfWillFillIsNotCountedAgainstTheLoan() {
			final var itemId = sierraItemsAPIFixture.generateLocalItemId();
			final var bibId = "shelved-" + itemId;

			sierraItemsAPIFixture.mockGetItemOnLoanWithNoItemHolds(itemId, bibId);
			sierraBibsAPIFixture.mockGetBibHoldCount(bibId, 2);
			sierraItemsAPIFixture.itemsForBibId(bibId, List.of(
				SierraItem.builder().id(itemId).statusCode("-").dueDate(Instant.parse("2026-12-20T00:00:00Z")).build(),
				SierraItem.builder().id(itemId + "1").statusCode("-").holdCount(0).build()));

			final var item = getItem(TITLE_UNFILLED_HOST_LMS, itemId);

			assertThat(item, allOf(
				hasHoldCount(1),
				hasTitleHoldCount(is(1))));
		}

		@Test
		void anyTitleHoldBlocksWhereTheLibraryChoseTitleEvenWithAFreeCopyOnTheShelf() {
			final var itemId = sierraItemsAPIFixture.generateLocalItemId();
			final var bibId = "any-" + itemId;

			sierraItemsAPIFixture.mockGetItemOnLoanWithNoItemHolds(itemId, bibId);
			sierraBibsAPIFixture.mockGetBibHoldCount(bibId, 1);
			sierraItemsAPIFixture.itemsForBibId(bibId, List.of(
				SierraItem.builder().id(itemId + "1").statusCode("-").holdCount(0).build()));

			final var item = getItem(TITLE_HOLDS_HOST_LMS, itemId);

			assertThat(item, allOf(
				hasHoldCount(1),
				hasTitleHoldCount(is(1))));
		}

		@Test
		void noRenewalIsBlockedWhenTheShelfCanFillEveryTitleHold() {
			final var itemId = sierraItemsAPIFixture.generateLocalItemId();
			final var bibId = "covered-" + itemId;

			sierraItemsAPIFixture.mockGetItemOnLoanWithNoItemHolds(itemId, bibId);
			sierraBibsAPIFixture.mockGetBibHoldCount(bibId, 1);
			sierraItemsAPIFixture.itemsForBibId(bibId, List.of(
				SierraItem.builder().id(itemId + "1").statusCode("-").holdCount(0).build()));

			final var item = getItem(TITLE_UNFILLED_HOST_LMS, itemId);

			assertThat(item, allOf(
				hasHoldCount(0),
				hasTitleHoldCount(is(0))));
		}

		@Test
		void titleHoldsBeyondTheLibrarysNumberPerCopyBlockAndMissingOrWithdrawnCopiesDoNotCount() {
			final var itemId = sierraItemsAPIFixture.generateLocalItemId();
			final var bibId = "ratio-" + itemId;

			sierraItemsAPIFixture.mockGetItemOnLoanWithNoItemHolds(itemId, bibId);
			sierraBibsAPIFixture.mockGetBibHoldCount(bibId, 5);
			sierraItemsAPIFixture.itemsForBibId(bibId, List.of(
				SierraItem.builder().id(itemId).statusCode("-").dueDate(Instant.parse("2026-12-20T00:00:00Z")).build(),
				SierraItem.builder().id(itemId + "1").statusCode("-").holdCount(0).build(),
				SierraItem.builder().id(itemId + "2").statusCode("m").build(),
				SierraItem.builder().id(itemId + "3").statusCode("w").build()));

			final var item = getItem(TITLE_PER_COPY_HOST_LMS, itemId);

			assertThat("5 title holds, 2 copies that could fill them at 2 each: 1 beyond", item, allOf(
				hasHoldCount(1),
				hasTitleHoldCount(is(1))));
		}

		@Test
		void aCopyWithAStatusOutsideTheDefaultsCountsOnlyOnceTheLibraryListsIt() {
			final var itemId = sierraItemsAPIFixture.generateLocalItemId();
			final var bibId = "listed-" + itemId;

			sierraItemsAPIFixture.mockGetItemOnLoanWithNoItemHolds(itemId, bibId);
			sierraBibsAPIFixture.mockGetBibHoldCount(bibId, 5);
			sierraItemsAPIFixture.itemsForBibId(bibId, List.of(
				SierraItem.builder().id(itemId).statusCode("-").dueDate(Instant.parse("2026-12-20T00:00:00Z")).build(),
				SierraItem.builder().id(itemId + "1").statusCode("#").build()));

			assertThat("By default only the lent copy counts: 1 copy at 2, 3 beyond",
				getItem(TITLE_PER_COPY_HOST_LMS, itemId), hasHoldCount(3));
			assertThat("Listed, # counts too: 2 copies at 2, 1 beyond",
				getItem(TITLE_PER_COPY_LISTED_HOST_LMS, itemId), hasHoldCount(1));
		}

		@Test
		void aCopyWithAnUnknownStatusDoesNotCount() {
			final var itemId = sierraItemsAPIFixture.generateLocalItemId();
			final var bibId = "unknown-" + itemId;

			sierraItemsAPIFixture.mockGetItemOnLoanWithNoItemHolds(itemId, bibId);
			sierraBibsAPIFixture.mockGetBibHoldCount(bibId, 5);
			sierraItemsAPIFixture.itemsForBibId(bibId, List.of(
				SierraItem.builder().id(itemId).statusCode("-").dueDate(Instant.parse("2026-12-20T00:00:00Z")).build(),
				SierraItem.builder().id(itemId + "1").statusCode("q").build()));

			assertThat("1 copy that counts at 2: 3 beyond", getItem(TITLE_PER_COPY_HOST_LMS, itemId), allOf(
				hasHoldCount(3),
				hasTitleHoldCount(is(3))));
		}

		@Test
		void titleHoldsWithinTheLibrarysNumberPerCopyDoNotBlock() {
			final var itemId = sierraItemsAPIFixture.generateLocalItemId();
			final var bibId = "within-" + itemId;

			sierraItemsAPIFixture.mockGetItemOnLoanWithNoItemHolds(itemId, bibId);
			sierraBibsAPIFixture.mockGetBibHoldCount(bibId, 4);
			sierraItemsAPIFixture.itemsForBibId(bibId, List.of(
				SierraItem.builder().id(itemId).statusCode("-").dueDate(Instant.parse("2026-12-20T00:00:00Z")).build(),
				SierraItem.builder().id(itemId + "1").statusCode("t").build()));

			final var item = getItem(TITLE_PER_COPY_HOST_LMS, itemId);

			assertThat(item, allOf(
				hasHoldCount(0),
				hasTitleHoldCount(is(0))));
		}

		@Test
		void copiesOutOrAlreadyHeldDoNotFillTitleHolds() {
			final var itemId = sierraItemsAPIFixture.generateLocalItemId();
			final var bibId = "busy-" + itemId;

			sierraItemsAPIFixture.mockGetItemOnLoanWithNoItemHolds(itemId, bibId);
			sierraBibsAPIFixture.mockGetBibHoldCount(bibId, 2);
			sierraItemsAPIFixture.itemsForBibId(bibId, List.of(
				SierraItem.builder().id(itemId + "1").statusCode("-").dueDate(Instant.parse("2026-12-20T00:00:00Z")).build(),
				SierraItem.builder().id(itemId + "2").statusCode("-").holdCount(1).build(),
				SierraItem.builder().id(itemId + "3").statusCode("t").holdCount(0).build()));

			final var item = getItem(TITLE_UNFILLED_HOST_LMS, itemId);

			assertThat(item, hasHoldCount(2));
		}

		@Test
		void theCopiesOfATitleAreReadUpToFiveHundredAtATime() {
			final var itemId = sierraItemsAPIFixture.generateLocalItemId();
			final var bibId = "bounded-" + itemId;

			sierraItemsAPIFixture.mockGetItemOnLoanWithNoItemHolds(itemId, bibId);
			sierraBibsAPIFixture.mockGetBibHoldCount(bibId, 2);
			sierraItemsAPIFixture.itemsForBibId(bibId, List.of(
				SierraItem.builder().id(itemId).statusCode("-").dueDate(Instant.parse("2026-12-20T00:00:00Z")).build()));

			getItem(TITLE_PER_COPY_HOST_LMS, itemId);

			sierraItemsAPIFixture.verifyItemsForBibIdReadWithLimit(bibId, 500);
		}

		@Test
		void copiesThatCannotBeReadAreAlarmedAndEveryTitleHoldCounts() {
			final var itemId = sierraItemsAPIFixture.generateLocalItemId();
			final var bibId = "unreadable-" + itemId;
			final var alarmCode = "ILS." + TITLE_PER_COPY_HOST_LMS + ".SIERRA_TITLE_COPIES_UNREAD";
			singleValueFrom(alarmRepository.delete(UUIDUtils.generateAlarmId(alarmCode)));

			sierraItemsAPIFixture.mockGetItemOnLoanWithNoItemHolds(itemId, bibId);
			sierraBibsAPIFixture.mockGetBibHoldCount(bibId, 3);
			sierraItemsAPIFixture.itemsForBibIdFail(bibId);

			final var item = getItem(TITLE_PER_COPY_HOST_LMS, itemId);

			assertThat(item, allOf(
				hasHoldCount(3),
				hasTitleHoldCount(is(3))));
			assertThat(singleValueFrom(alarmRepository.findByCode(alarmCode)), notNullValue());
		}

		@Test
		void aBibWithNoHoldCountHasNoTitleHolds() {
			final var itemId = sierraItemsAPIFixture.generateLocalItemId();
			final var bibId = "none-" + itemId;

			sierraItemsAPIFixture.mockGetItemOnLoanWithNoItemHolds(itemId, bibId);
			sierraBibsAPIFixture.mockGetBibWithNoHoldCount(bibId);

			final var item = getItem(TITLE_HOLDS_HOST_LMS, itemId);

			assertThat(item, allOf(
				hasHoldCount(0),
				hasTitleHoldCount(is(0))));
		}

		@Test
		void aTitleCountSierraWillNotGiveIsAlarmedAndTheCopysOwnHoldsStillCount() {
			final var itemId = sierraItemsAPIFixture.generateLocalItemId();
			final var bibId = "unread-" + itemId;
			final var alarmCode = "ILS." + TITLE_HOLDS_HOST_LMS + ".SIERRA_TITLE_HOLDS_UNREAD";

			singleValueFrom(alarmRepository.delete(UUIDUtils.generateAlarmId(alarmCode)));
			sierraItemsAPIFixture.mockGetItemOnLoanWithNoItemHolds(itemId, bibId);
			sierraBibsAPIFixture.mockGetBibHoldCountServerError(bibId);

			final var item = getItem(TITLE_HOLDS_HOST_LMS, itemId);

			assertThat(item, allOf(
				hasHoldCount(0),
				hasTitleHoldCount(nullValue())));
			assertThat(singleValueFrom(alarmRepository.findByCode(alarmCode)), notNullValue());
		}

		@Test
		void titleHoldsDoNotCountWhereTheLibraryChoseItemHolds() {
			final var itemId = sierraItemsAPIFixture.generateLocalItemId();
			final var bibId = "item-" + itemId;

			sierraItemsAPIFixture.mockGetItemOnLoanWithNoItemHolds(itemId, bibId);
			sierraBibsAPIFixture.mockGetBibHoldCount(bibId, 2);

			final var item = getItem(ITEM_HOLDS_HOST_LMS, itemId);

			assertThat(item, allOf(
				hasHoldCount(0),
				hasTitleHoldCount(nullValue())));

			sierraBibsAPIFixture.verifyGetBibNeverMade(bibId);
		}

		@Test
		void titleHoldsDoNotCountWhereTheLibraryHasNotChosen() {
			final var itemId = sierraItemsAPIFixture.generateLocalItemId();
			final var bibId = "unset-" + itemId;

			sierraItemsAPIFixture.mockGetItemOnLoanWithNoItemHolds(itemId, bibId);
			sierraBibsAPIFixture.mockGetBibHoldCount(bibId, 2);

			final var item = getItem(UNSET_HOST_LMS, itemId);

			assertThat(item, hasHoldCount(0));

			sierraBibsAPIFixture.verifyGetBibNeverMade(bibId);
		}

		@Test
		void titleHoldsAreNotReadForACopyOnTheShelf() {
			final var itemId = sierraItemsAPIFixture.generateLocalItemId();
			final var bibId = "shelf-" + itemId;

			sierraItemsAPIFixture.mockGetItemById(itemId, SierraItem.builder()
				.id(itemId)
				.barcode("shelf-" + itemId)
				.statusCode("-")
				.holdCount(0)
				.bibId(bibId)
				.build());
			sierraBibsAPIFixture.mockGetBibHoldCount(bibId, 2);

			final var item = getItem(TITLE_HOLDS_HOST_LMS, itemId);

			assertThat(item, hasHoldCount(0));

			sierraBibsAPIFixture.verifyGetBibNeverMade(bibId);
		}

		private HostLmsItem getItem(String hostLmsCode, String itemId) {
			return singleValueFrom(hostLmsFixture.createClient(hostLmsCode)
				.getItem(HostLmsItem.builder().localId(itemId).build()));
		}

		private static Matcher<HostLmsItem> hasHoldCount(int expected) {
			return hasProperty("holdCount", is(expected));
		}

		private static Matcher<HostLmsItem> hasTitleHoldCount(Matcher<?> expected) {
			return hasProperty("titleHoldCount", expected);
		}

		private static Map<String, Object> renewalBlockingHoldsConfig(String renewalBlockingHolds) {
			final Map<String, Object> config = new HashMap<>();
			config.put("key", RENEWAL_BLOCKING_KEY);
			config.put("secret", RENEWAL_BLOCKING_SECRET);
			config.put("base-url", RENEWAL_BLOCKING_BASE_URL);

			if (renewalBlockingHolds != null) {
				config.put(SierraLmsClient.RENEWAL_BLOCKING_HOLDS, renewalBlockingHolds);
			}

			return config;
		}
	}

	/**
	 * The in-transit step run twice against Sierra sets the item's status code to "t" both times and adds
	 * nothing: see RepeatableStepsArchitectureTests.
	 */
	@TestInstance(PER_CLASS)
	@Nested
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

	/** By default (dcb.patron-auth.name-match unset), a Sierra patron signs in only by their whole surname. */
	@TestInstance(PER_CLASS)
	@Nested
	class SierraPatronWholeSurnameSignInTests {
		private static final String HOST_LMS_CODE = "sierra-whole-surname";
		private static final String BASE_URL = "https://sierra-whole-surname-tests.com";
		private static final String KEY = "sierra-key";
		private static final String SECRET = "sierra-secret-8812";
		private static final String TOKEN = "sierra-token-3390";
		private static final int LOCAL_PATRON_TYPE = 15;

		@Inject
		private SierraApiFixtureProvider sierraApiFixtureProvider;
		@Inject
		private HostLmsFixture hostLmsFixture;
		@Inject
		private ReferenceValueMappingFixture referenceValueMappingFixture;

		private MockServerClient mockServerClient;
		private SierraPatronsAPIFixture sierraPatronsAPIFixture;

		@BeforeAll
		void beforeAll(MockServerClient mockServerClient) {
			this.mockServerClient = mockServerClient;
			sierraPatronsAPIFixture = sierraApiFixtureProvider.patrons(mockServerClient, null);
		}

		@BeforeEach
		void beforeEach() {
			mockServerClient.reset();

			SierraTestUtils.mockFor(mockServerClient, BASE_URL)
				.setValidCredentials(KEY, SECRET, TOKEN, 3600);

			hostLmsFixture.deleteAll();
			hostLmsFixture.createSierraHostLms(HOST_LMS_CODE, KEY, SECRET, BASE_URL, "item");

			referenceValueMappingFixture.deleteAll();
			referenceValueMappingFixture.defineNumericPatronTypeRangeMapping(HOST_LMS_CODE,
				LOCAL_PATRON_TYPE, LOCAL_PATRON_TYPE, "DCB", "dcb-type");
		}

		@Test
		void shouldRefuseAPrefixOfTheSurname() {
			patronExists("barcode-3301", "Lovelace, Ada");

			assertThat(signIn("barcode-3301", "Love"), is(nullValue()));
		}

		@Test
		void shouldSignInByTheWholeSurname() {
			patronExists("barcode-3302", "Lovelace, Ada");

			assertThat(signIn("barcode-3302", "Lovelace"), is(notNullValue()));
			assertThat(signIn("barcode-3302", " lovelace "), is(notNullValue()));
		}

		@Test
		void shouldMatchTheWholeSurnameOnItsLettersAlone() {
			patronExists("barcode-3303", "O'Brien, Pat");

			assertThat(signIn("barcode-3303", "obrien"), is(notNullValue()));
			assertThat(signIn("barcode-3303", "O'Brien"), is(notNullValue()));
			assertThat(signIn("barcode-3303", "OBri"), is(nullValue()));
		}

		private void patronExists(String barcode, String name) {
			sierraPatronsAPIFixture.patronFoundResponse("b", barcode,
				SierraPatronRecord.builder()
					.id(Math.abs(barcode.hashCode()))
					.patronType(LOCAL_PATRON_TYPE)
					.homeLibraryCode("home-library")
					.barcodes(List.of(barcode))
					.names(List.of(name))
					.build());
		}

		private Object signIn(String barcode, String name) {
			return Mono.from(hostLmsFixture.createClient(HOST_LMS_CODE)
					.patronAuth("BASIC/BARCODE+NAME", barcode, name))
				.block();
		}
	}

	/**
	 * A Sierra Host LMS's token: its details prove the key and say which of the permissions DCB uses it
	 * lacks, and every client for that Host LMS shares one login.
	 */
	@TestInstance(PER_CLASS)
	@Nested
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
}
