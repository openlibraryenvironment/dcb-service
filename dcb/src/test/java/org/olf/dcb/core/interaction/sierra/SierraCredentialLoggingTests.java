package org.olf.dcb.core.interaction.sierra;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.allOf;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.hasItem;
import static org.hamcrest.Matchers.is;
import static org.hamcrest.Matchers.not;
import static org.hamcrest.Matchers.notNullValue;
import static org.hamcrest.Matchers.nullValue;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.TestInstance.Lifecycle.PER_CLASS;
import static org.mockserver.model.JsonBody.json;
import static org.olf.dcb.test.PublisherUtils.singleValueFrom;
import static org.olf.dcb.test.matchers.interaction.HttpResponseProblemMatchers.hasJsonResponseBodyProperty;
import static org.olf.dcb.test.matchers.interaction.HttpResponseProblemMatchers.hasMessageForRequest;
import static org.olf.dcb.test.matchers.interaction.HttpResponseProblemMatchers.hasNoRequestBody;
import static org.olf.dcb.test.matchers.interaction.HttpResponseProblemMatchers.hasRequestMethod;
import static org.olf.dcb.test.matchers.interaction.HttpResponseProblemMatchers.hasRequestUrl;
import static org.olf.dcb.test.matchers.interaction.HttpResponseProblemMatchers.hasResponseStatusCode;

import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.mockserver.client.MockServerClient;
import org.mockserver.model.HttpResponse;
import org.mockserver.model.MediaType;
import org.olf.dcb.core.interaction.CheckInItemCommand;
import org.olf.dcb.core.interaction.CheckoutItemCommand;
import org.olf.dcb.core.interaction.PlaceHoldRequestParameters;
import org.olf.dcb.core.model.DataAgency;
import org.olf.dcb.core.model.PatronIdentity;
import org.olf.dcb.test.HostLmsFixture;
import org.olf.dcb.test.ReferenceValueMappingFixture;
import org.slf4j.LoggerFactory;
import org.zalando.problem.ThrowableProblem;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.classic.spi.IThrowableProxy;
import ch.qos.logback.core.read.ListAppender;
import jakarta.inject.Inject;
import reactor.core.publisher.Mono;
import services.k_int.interaction.sierra.SierraTestUtils;
import services.k_int.interaction.sierra.SierraTestUtils.MockSierraV6Host;
import services.k_int.interaction.sierra.patrons.PatronValidation;
import services.k_int.interaction.sierra.patrons.SierraPatronRecord;
import services.k_int.test.mockserver.MockServerMicronautTest;

/**
 * What a Sierra call leaves in the log, and in the problem it raises when it fails. The PIN,
 * a patron's or an item's barcode, the name a patron signs in with and the API token appear in
 * neither, at any level.
 */
@MockServerMicronautTest
@TestInstance(PER_CLASS)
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
