package org.olf.dcb.core.interaction.sierra;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import static java.lang.Integer.parseInt;
import static java.time.ZoneOffset.UTC;
import static java.util.UUID.randomUUID;
import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.allOf;
import static org.hamcrest.Matchers.contains;
import static org.hamcrest.Matchers.equalToIgnoringCase;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.hasItem;
import static org.hamcrest.Matchers.is;
import static org.hamcrest.Matchers.not;
import static org.hamcrest.Matchers.notNullValue;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.TestInstance.Lifecycle.PER_CLASS;
import static org.mockserver.model.HttpRequest.request;
import static org.mockserver.model.JsonBody.json;
import static org.olf.dcb.core.interaction.HostLmsItem.ITEM_LOANED;
import static org.olf.dcb.core.interaction.HostLmsItem.ITEM_ON_HOLDSHELF;
import static org.olf.dcb.core.model.PatronRequest.Status.LOANED;
import static org.olf.dcb.core.model.PatronRequest.Status.READY_FOR_PICKUP;
import static org.olf.dcb.core.model.PatronRequest.Status.REQUEST_PLACED_AT_BORROWING_AGENCY;
import static org.olf.dcb.core.model.WorkflowConstants.EXPEDITED_WORKFLOW;
import static org.olf.dcb.core.model.WorkflowConstants.PICKUP_ANYWHERE_WORKFLOW;
import static org.olf.dcb.test.IdentifierGenerator.generateBarcode;
import static org.olf.dcb.test.IdentifierGenerator.generateNumericLocalIdAsString;
import static org.olf.dcb.test.PublisherUtils.singleValueFrom;
import static org.olf.dcb.test.matchers.PatronRequestAuditMatchers.briefDescriptionContains;
import static org.olf.dcb.test.matchers.interaction.PatronMatchers.hasCanonicalPatronType;
import static org.olf.dcb.test.matchers.interaction.PatronMatchers.hasHomeLibraryCode;
import static org.olf.dcb.test.matchers.interaction.PatronMatchers.hasLocalBarcodes;
import static org.olf.dcb.test.matchers.interaction.PatronMatchers.hasLocalIds;
import static org.olf.dcb.test.matchers.interaction.PatronMatchers.hasLocalNames;
import static org.olf.dcb.test.matchers.interaction.PatronMatchers.hasLocalPatronType;
import static org.olf.dcb.test.matchers.interaction.PatronMatchers.isBlocked;
import static org.olf.dcb.test.matchers.interaction.PatronMatchers.isNotDeleted;

import java.util.List;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.mockserver.client.MockServerClient;
import org.olf.dcb.core.interaction.CheckoutItemCommand;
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

import jakarta.inject.Inject;
import lombok.SneakyThrows;
import lombok.extern.slf4j.Slf4j;
import services.k_int.interaction.sierra.SierraTestUtils;
import services.k_int.interaction.sierra.patrons.Block;
import services.k_int.interaction.sierra.patrons.SierraPatronRecord;
import services.k_int.test.mockserver.MockServerMicronautTest;

@Slf4j
@MockServerMicronautTest
@TestInstance(PER_CLASS)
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
