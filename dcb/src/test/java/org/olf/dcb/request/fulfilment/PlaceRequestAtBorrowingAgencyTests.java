package org.olf.dcb.request.fulfilment;

import static java.util.UUID.randomUUID;
import static org.hamcrest.CoreMatchers.allOf;
import static org.hamcrest.CoreMatchers.is;
import static org.hamcrest.CoreMatchers.notNullValue;
import static org.hamcrest.CoreMatchers.startsWith;
import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.containsInAnyOrder;
import static org.hamcrest.Matchers.empty;
import static org.hamcrest.Matchers.hasItem;
import static org.hamcrest.Matchers.not;
import static org.hamcrest.Matchers.oneOf;
import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.TestInstance.Lifecycle.PER_CLASS;
import static org.olf.dcb.core.interaction.HostLmsRequest.HOLD_CANCELLED;
import static org.olf.dcb.core.interaction.HostLmsRequest.HOLD_MISSING;
import static org.olf.dcb.core.model.PatronRequest.Status.CONFIRMED;
import static org.olf.dcb.core.model.PatronRequest.Status.ERROR;
import static org.olf.dcb.core.model.PatronRequest.Status.REQUEST_PLACED_AT_BORROWING_AGENCY;
import static org.olf.dcb.core.model.WorkflowConstants.EXPEDITED_WORKFLOW;
import static org.olf.dcb.core.model.WorkflowConstants.LOCAL_WORKFLOW;
import static org.olf.dcb.test.IdentifierGenerator.generateBarcode;
import static org.olf.dcb.test.IdentifierGenerator.generateNumericLocalId;
import static org.olf.dcb.test.IdentifierGenerator.generateNumericLocalIdAsString;
import static org.olf.dcb.test.PublisherUtils.singleValueFrom;
import static org.mockserver.model.HttpResponse.response;
import static org.olf.dcb.test.MockServerCommonResponses.okJson;
import static org.olf.dcb.test.matchers.PatronRequestAuditMatchers.briefDescriptionContains;
import static org.olf.dcb.test.matchers.PatronRequestAuditMatchers.hasBriefDescription;
import static org.olf.dcb.test.matchers.PatronRequestAuditMatchers.hasFromStatus;
import static org.olf.dcb.test.matchers.PatronRequestAuditMatchers.hasToStatus;
import static org.olf.dcb.test.matchers.ThrowableMatchers.hasMessage;
import static org.olf.dcb.test.matchers.interaction.HttpResponseProblemMatchers.hasJsonResponseBodyProperty;
import static org.olf.dcb.test.matchers.interaction.HttpResponseProblemMatchers.hasResponseStatusCode;
import static org.olf.dcb.utils.PropertyAccessUtils.getValueOrNull;

import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.mockserver.client.MockServerClient;
import org.mockserver.matchers.Times;
import org.olf.dcb.core.interaction.HoldPlacementLookup;
import org.olf.dcb.core.interaction.folio.MockFolioFixture;
import org.olf.dcb.core.interaction.sierra.SierraApiFixtureProvider;
import org.olf.dcb.core.interaction.sierra.SierraItem;
import org.olf.dcb.core.interaction.sierra.SierraItemsAPIFixture;
import org.olf.dcb.core.interaction.sierra.SierraPatronsAPIFixture;
import org.olf.dcb.core.model.DataAgency;
import org.olf.dcb.core.model.Location;
import org.olf.dcb.core.model.Patron;
import org.olf.dcb.core.model.PatronRequest;
import org.olf.dcb.core.model.SupplierRequest;
import org.olf.dcb.request.CannotFindSelectedBibException;
import org.olf.dcb.request.resolution.CannotFindClusterRecordException;
import org.olf.dcb.request.workflow.LenderHoldOnError;
import org.olf.dcb.request.workflow.PatronRequestStateTransition;
import org.olf.dcb.request.workflow.PatronRequestWorkflowService;
import org.olf.dcb.request.workflow.PlacePatronRequestAtBorrowingAgencyStateTransition;
import org.olf.dcb.test.AgencyFixture;
import org.olf.dcb.test.BibRecordFixture;
import org.olf.dcb.test.ClusterRecordFixture;
import org.olf.dcb.test.HostLmsFixture;
import org.olf.dcb.test.LocationFixture;
import org.olf.dcb.test.PatronFixture;
import org.olf.dcb.test.PatronRequestsFixture;
import org.olf.dcb.test.ReferenceValueMappingFixture;
import org.olf.dcb.test.SupplierRequestsFixture;
import org.zalando.problem.ThrowableProblem;

import io.micronaut.context.annotation.Property;
import jakarta.inject.Inject;
import reactor.core.publisher.Mono;
import services.k_int.interaction.sierra.FixedField;
import services.k_int.interaction.sierra.SierraCodeTuple;
import services.k_int.interaction.sierra.SierraTestUtils;
import services.k_int.interaction.sierra.bibs.BibPatch;
import services.k_int.interaction.sierra.holds.SierraPatronHold;
import services.k_int.interaction.sierra.patrons.SierraPatronRecord;
import services.k_int.test.mockserver.MockServerMicronautTest;

// A short read timeout lets a delayed response stand in for a borrower system that never answered
@Property(name = "micronaut.http.client.read-timeout", value = "2s")
@MockServerMicronautTest
@TestInstance(PER_CLASS)
class PlaceRequestAtBorrowingAgencyTests {
	private static final String HOST_LMS_CODE = "borrowing-agency-service-tests";
	private static final String INVALID_HOLD_POLICY_HOST_LMS_CODE = "invalid-hold-policy";
	private static final String FOLIO_LENDER_HOST_LMS_CODE = "borrowing-agency-folio-lender";
	private static final String FOLIO_API_KEY = "eyJzIjoic2FsdCIsInQiOiJ0ZW5hbnQiLCJ1IjoidXNlciJ9";

	private static final String BORROWING_AGENCY_CODE = "borrowing-agency";
	private static final String SUPPLYING_AGENCY_CODE = "supplying-agency";
	private static final String FOLIO_LENDING_AGENCY_CODE = "folio-lending-agency";

	private static final String HOME_LIBRARY_CODE = "home-library-code";

	@Inject
	private SierraApiFixtureProvider sierraApiFixtureProvider;

	@Inject
	private HostLmsFixture hostLmsFixture;
	@Inject
	private PatronRequestsFixture patronRequestsFixture;
	@Inject
	private PatronFixture patronFixture;
	@Inject
	private ClusterRecordFixture clusterRecordFixture;
	@Inject
	private BibRecordFixture bibRecordFixture;
	@Inject
	private AgencyFixture agencyFixture;
	@Inject
	private SupplierRequestsFixture supplierRequestsFixture;
	@Inject
	private ReferenceValueMappingFixture referenceValueMappingFixture;
	@Inject
	private LocationFixture locationFixture;

	private SierraPatronsAPIFixture sierraPatronsAPIFixture;
	private SierraItemsAPIFixture sierraItemsAPIFixture;
	private MockFolioFixture mockFolioFixture;

	@Inject
	private RequestWorkflowContextHelper requestWorkflowContextHelper;
	@Inject
	private PatronRequestWorkflowService patronRequestWorkflowService;
	@Inject
	private PatronRequestService patronRequestService;

	@Inject
	private PlacePatronRequestAtBorrowingAgencyStateTransition placePatronRequestAtBorrowingAgencyStateTransition;
	@Inject
	private LenderHoldOnError lenderHoldOnError;

	private DataAgency supplyingAgency;
	private DataAgency folioLendingAgency;

	@BeforeAll
	public void beforeAll(MockServerClient mockServerClient) {
		final String TOKEN = "test-token";
		final String BASE_URL = "https://borrowing-agency-service-tests.com";
		final String KEY = "borrowing-agency-service-key";
		final String SECRET = "borrowing-agency-service-secret";

		SierraTestUtils.mockFor(mockServerClient, BASE_URL)
			.setValidCredentials(KEY, SECRET, TOKEN, 3600);

		hostLmsFixture.deleteAll();
		agencyFixture.deleteAll();

		var sierraHostLms = hostLmsFixture.createSierraHostLms(HOST_LMS_CODE, KEY,
			SECRET, BASE_URL, "title");

		hostLmsFixture.createSierraHostLms(INVALID_HOLD_POLICY_HOST_LMS_CODE, KEY,
			SECRET, BASE_URL, "invalid");

		agencyFixture.defineAgency(BORROWING_AGENCY_CODE, "Borrowing Agency", sierraHostLms);

		supplyingAgency = agencyFixture.defineAgency(SUPPLYING_AGENCY_CODE,
			"Supplying Agency", sierraHostLms);

		final var folioLenderHostLms = hostLmsFixture.createFolioHostLms(FOLIO_LENDER_HOST_LMS_CODE,
			"https://folio-lender-tests", FOLIO_API_KEY, "", "");

		folioLendingAgency = agencyFixture.defineAgency(FOLIO_LENDING_AGENCY_CODE,
			"FOLIO Lending Agency", folioLenderHostLms);

		mockFolioFixture = new MockFolioFixture(mockServerClient, "folio-lender-tests", FOLIO_API_KEY);

		sierraPatronsAPIFixture = sierraApiFixtureProvider.patrons(mockServerClient, null);
		sierraItemsAPIFixture = sierraApiFixtureProvider.items(mockServerClient, null);

		final var sierraBibsAPIFixture = sierraApiFixtureProvider.bibs(mockServerClient, null);

		final var fixedFields = Map.of(31, FixedField.builder().label("suppress").value("n").build());

		final var bibPatch = BibPatch.builder()
			.fixedFields(fixedFields)
			.authors(List.of("Stafford Beer"))
			.titles(List.of("Brain of the Firm"))
			.build();

		sierraBibsAPIFixture.createPostBibsMock(bibPatch, 7916921);

		sierraItemsAPIFixture.successResponseForCreateItem(7916921,
			SUPPLYING_AGENCY_CODE, "9849123490", "7916922");

		sierraItemsAPIFixture.successResponseForCreateItem(7916921,
			FOLIO_LENDING_AGENCY_CODE, "9849123490", "7916922");

		sierraItemsAPIFixture.mockGetItemById("7916922",
			SierraItem.builder()
				.id("7916922")
				.statusCode("-")
				.build());

		final var localPatronId = generateNumericLocalId();

		sierraPatronsAPIFixture.mockGetPatronById(localPatronId,
			SierraPatronRecord.builder()
				.id(localPatronId)
				.barcodes(List.of(generateBarcode()))
				.patronType(15)
				.homeLibraryCode(HOME_LIBRARY_CODE)
				.build());
	}

	@BeforeEach
	void beforeEach() {
		patronRequestsFixture.deleteAll();
		patronFixture.deleteAllPatrons();
		clusterRecordFixture.deleteAll();
		locationFixture.deleteAll();
		referenceValueMappingFixture.deleteAll();

		referenceValueMappingFixture.defineLocationToAgencyMapping(HOST_LMS_CODE,
			BORROWING_AGENCY_CODE, BORROWING_AGENCY_CODE);

		referenceValueMappingFixture.defineLocationToAgencyMapping(
			INVALID_HOLD_POLICY_HOST_LMS_CODE, BORROWING_AGENCY_CODE,
			BORROWING_AGENCY_CODE);
	}

	@Test
	void shouldProgressConfirmedSuccessfully() {
		// Arrange
		final var clusterRecordId = randomUUID();
		final var bibRecordId = randomUUID();

		final var clusterRecord = clusterRecordFixture.createClusterRecord(
			clusterRecordId, bibRecordId);

		final var hostLms = hostLmsFixture.findByCode(HOST_LMS_CODE);
		final var sourceSystemId = hostLms.getId();

		bibRecordFixture.createBibRecord(bibRecordId, sourceSystemId, "798472", clusterRecord);

		final var localPatronId = generateNumericLocalIdAsString();

		final var patron = patronFixture.savePatron(HOME_LIBRARY_CODE);

		final var hostLms1 = hostLmsFixture.findByCode(HOST_LMS_CODE);

		patronFixture.saveIdentity(patron, hostLms1, localPatronId, true, "-",
			localPatronId, null);

		final var agency = agencyFixture.findByCode(BORROWING_AGENCY_CODE);

		final var pickupLocation = locationFixture.createPickupLocation(agency);

		final var pickupLocationId = getValueOrNull(pickupLocation, Location::getId, UUID::toString);

		final var patronRequestId = randomUUID();

		var patronRequest = definePatronRequest(patronRequestId, clusterRecordId,
			patron, pickupLocationId, 1, null, null);

		patronRequestsFixture.savePatronRequest(patronRequest);

		createSupplierRequest(patronRequest, "76832", supplyingAgency);

		sierraPatronsAPIFixture.mockPlacePatronHoldRequest(localPatronId, "b", 7916921);

		// This one is for the borrower side hold - we now match a hold using the note instead of the itemid - so we have to fix up a hold with the
		// correct note containing the patronRequestId
		sierraPatronsAPIFixture.mockGetHoldsForPatronReturningSingleItemHold(localPatronId,
			"https://sandbox.iii.com/iii/sierra-api/v6/patrons/holds/864902",
			"Consortial Hold. tno="+patronRequest.getId(), localPatronId);

		sierraItemsAPIFixture.mockGetItemById(localPatronId,
			SierraItem.builder()
				.id(localPatronId)
				.barcode("6736255")
				.statusCode("-")
				.build());

		// Act
		final var pr = placeRequestAtBorrowingAgency(patronRequest);

		// Assert
		assertThat("Patron request should not be null", pr, is(notNullValue()));
		assertThat("Status code wasn't expected.", pr.getStatus(), is(REQUEST_PLACED_AT_BORROWING_AGENCY));
		assertThat("Local request id wasn't expected.", pr.getLocalRequestId(), is("864902"));
		assertThat("Local request status wasn't expected.", pr.getLocalRequestStatus(), is("CONFIRMED"));

		sierraPatronsAPIFixture.verifyPlaceHoldRequestMade(localPatronId, "b",
			7916921, pickupLocation.getCode(),
			"Consortial Hold. tno=%s \nFor UNKNOWN@null\n Pickup MISSING-PICKUP-LIB@null"
				.formatted(pr.getId()));
	}

	@Test
	void shouldProgressConfirmedSuccessfullyForReResolution() {
		// Arrange
		final var clusterRecordId = randomUUID();
		final var bibRecordId = randomUUID();

		final var clusterRecord = clusterRecordFixture.createClusterRecord(
			clusterRecordId, bibRecordId);

		final var hostLms = hostLmsFixture.findByCode(HOST_LMS_CODE);
		final var sourceSystemId = hostLms.getId();

		bibRecordFixture.createBibRecord(bibRecordId, sourceSystemId, "798472", clusterRecord);

		final var localPatronId = generateNumericLocalIdAsString();

		final var patron = patronFixture.savePatron(HOME_LIBRARY_CODE);

		patronFixture.saveIdentity(patron, hostLms, localPatronId, true, "-",
			localPatronId, null);

		final var pickupLocation = locationFixture.createPickupLocation(
			agencyFixture.findByCode(BORROWING_AGENCY_CODE));

		final var pickupLocationId = getValueOrNull(pickupLocation, Location::getId,
			UUID::toString);

		final var patronRequestId = randomUUID();

		var patronRequest = definePatronRequest(patronRequestId, clusterRecordId,
			patron, pickupLocationId, 2, "864902", "243252");

		patronRequestsFixture.savePatronRequest(patronRequest);

		createSupplierRequest(patronRequest, "76832", supplyingAgency);

		sierraItemsAPIFixture.mockUpdateItem("243252");

		sierraItemsAPIFixture.mockGetItemById("243252",
			SierraItem.builder()
				.id("243252")
				.barcode("9849123490")
				.statusCode("-")
				.build());

		sierraPatronsAPIFixture.mockGetHoldById("864902",
			SierraPatronHold.builder()
				.id("864902")
				.recordType("i")
				.record("http://some-record/" + "243252")
				.status(SierraCodeTuple.builder()
					.code("0")
					.build())
				.build());

		referenceValueMappingFixture.defineMapping("DCB",
			"ItemType", "ebook", HOST_LMS_CODE, "ItemType", "007");

		// Act
		final var pr = placeRequestAtBorrowingAgency(patronRequest);

		// Assert
		assertThat("Patron request should not be null", pr, is(notNullValue()));
		assertThat("Status code wasn't expected.", pr.getStatus(), is(REQUEST_PLACED_AT_BORROWING_AGENCY));
		assertThat("Local request id wasn't expected.", pr.getLocalRequestId(), is("864902"));
		assertThat("Local request status wasn't expected.", pr.getLocalRequestStatus(), is("CONFIRMED"));

		sierraItemsAPIFixture.verifyUpdateItemRequestMade("243252");
	}

	@Test
	void shouldFailWhenPlacingRequestInSierraRespondsWithServerError() {
		// Arrange
		final var clusterRecordId = randomUUID();
		final var bibRecordId = randomUUID();

		final var clusterRecord = clusterRecordFixture.createClusterRecord(
			clusterRecordId, bibRecordId);

		final var hostLms = hostLmsFixture.findByCode(HOST_LMS_CODE);
		final var sourceSystemId = hostLms.getId();

		bibRecordFixture.createBibRecord(bibRecordId, sourceSystemId, "798472", clusterRecord);

		final var localPatronId = "972321";

		final var patronRequest = createPatronRequest(localPatronId,
			"home-library", clusterRecordId);

		createSupplierRequest(patronRequest, "647245", supplyingAgency);

		sierraPatronsAPIFixture.patronHoldRequestErrorResponse("972321", "b");

		// Act
		final var problem = assertThrows(ThrowableProblem.class,
			() -> placeRequestAtBorrowingAgency(patronRequest));

		// Assert
		final var expectedMessage = "Unexpected response from: POST /iii/sierra-api/v6/patrons/972321/holds/requests";

		assertThat(problem, allOf(
			hasMessage(expectedMessage),
			hasResponseStatusCode(500),
			hasJsonResponseBodyProperty("code", 109),
			hasJsonResponseBodyProperty("description", "Invalid configuration"),
			hasJsonResponseBodyProperty("httpStatus", 500),
			hasJsonResponseBodyProperty("name", "Internal server error"),
			hasJsonResponseBodyProperty("specificCode", 0)
		));

		final var fetchedPatronRequest = patronRequestsFixture.findById(patronRequest.getId());

		assertThat("Request should have error status afterwards",
			fetchedPatronRequest.getStatus(), is(ERROR));

		assertUnsuccessfulTransitionAudit(fetchedPatronRequest, expectedMessage);
	}

	@Test
	void shouldCancelTheSupplierHoldWhenTheBorrowerHoldCannotBePlaced() {
		// Arrange
		final var supplierHoldId = "8475812";

		final var patronRequest = requestWhoseBorrowerHoldFails("972322", supplierHoldId);

		sierraPatronsAPIFixture.mockDeleteHold(supplierHoldId);
		sierraPatronsAPIFixture.mockGetHoldByIdOnceThenNotFound(supplierHoldId, supplierHold(supplierHoldId));

		// Act
		assertThrows(ThrowableProblem.class, () -> placeRequestAtBorrowingAgency(patronRequest));

		// Assert
		sierraPatronsAPIFixture.verifyDeleteHoldRequestMade(supplierHoldId);

		assertThat(patronRequestsFixture.findAuditEntries(patronRequest),
			hasItem(briefDescriptionContains("cancelled the hold at")));

		assertThat(patronRequestsFixture.findById(patronRequest.getId()).getStatus(), is(ERROR));

		assertThat("nothing is left for staff: the hold is gone",
			patronRequestsFixture.findById(patronRequest.getId()).getNeedsAttention(), is(not(true)));

		assertThat("recorded, so a rollback moves on to the next supplier instead of placing the borrower hold again",
			supplierRequestsFixture.findFor(patronRequest).getLocalStatus(), is(HOLD_MISSING));
	}

	@Test
	void shouldNotPlaceTheBorrowerHoldAgainWhenRolledBackAfterTheSupplierHoldWasCancelled() {
		// Arrange
		final var supplierHoldId = "8475815";

		final var patronRequest = requestWhoseBorrowerHoldFails("972325", supplierHoldId);

		sierraPatronsAPIFixture.mockDeleteHold(supplierHoldId);
		sierraPatronsAPIFixture.mockGetHoldByIdOnceThenNotFound(supplierHoldId, supplierHold(supplierHoldId));

		// Through the workflow, whose failure audit saves CONFIRMED as the status a rollback returns to
		assertThrows(ThrowableProblem.class, () -> singleValueFrom(patronRequestWorkflowService.progressUsing(
			patronRequest, placePatronRequestAtBorrowingAgencyStateTransition)));

		// Act
		singleValueFrom(patronRequestService.initialiseRollback(patronRequest.getId()));

		// Assert
		final var rolledBack = patronRequestsFixture.findById(patronRequest.getId());

		assertThat(rolledBack.getStatus(), is(CONFIRMED));

		final var ctx = singleValueFrom(requestWorkflowContextHelper.fromPatronRequest(rolledBack));

		assertThat("the supplier hold is gone, so there is nothing for a borrower hold to fill",
			placePatronRequestAtBorrowingAgencyStateTransition.isApplicableFor(ctx), is(false));

		assertThat("the engine must move on from the cancelled supplier hold",
			firstApplicableTransitionFor(ctx), is("HandleSupplierRequestCancelled"));
	}

	@Test
	void shouldKeepTheBorrowerErrorWhenTheSupplierHoldCannotBeCancelled() {
		// Arrange
		final var supplierHoldId = "8475813";

		final var patronRequest = requestWhoseBorrowerHoldFails("972323", supplierHoldId);

		sierraPatronsAPIFixture.mockDeleteHoldError(supplierHoldId);

		// Act
		final var problem = assertThrows(ThrowableProblem.class,
			() -> placeRequestAtBorrowingAgency(patronRequest));

		// Assert
		assertThat(problem, hasMessage(
			"Unexpected response from: POST /iii/sierra-api/v6/patrons/972323/holds/requests"));

		assertThat(patronRequestsFixture.findAuditEntries(patronRequest),
			hasItem(briefDescriptionContains("could not cancel the hold at")));

		assertThat(patronRequestsFixture.findById(patronRequest.getId()).getNeedsAttention(), is(true));

		assertThat("the hold is still at the supplier, so a rollback can wait on it",
			supplierRequestsFixture.findFor(patronRequest).getLocalStatus(),
			is(not(oneOf(HOLD_CANCELLED, HOLD_MISSING))));
	}

	@Test
	void shouldCancelTheSupplierHoldWhenNoBorrowerHoldIsFoundAfterATimeout() {
		// Arrange
		final var supplierHoldId = "8475814";
		final var localPatronId = "972324";

		final var patronRequest = requestWithSupplierHold(localPatronId, supplierHoldId);

		// Well past the read timeout this class sets; the patron's holds list stays empty
		sierraPatronsAPIFixture.patronHoldRequestDelayedResponse(localPatronId, "b", 4000);
		sierraPatronsAPIFixture.mockDeleteHold(supplierHoldId);

		// Act
		final var problem = assertThrows(ThrowableProblem.class, () -> placeRequestAtBorrowingAgency(patronRequest));

		// Assert
		assertThat(problem.getTitle(), is(HoldPlacementLookup.NOT_PLACED_TITLE));

		sierraPatronsAPIFixture.verifyDeleteHoldRequestMade(supplierHoldId);

		assertThat(patronRequestsFixture.findAuditEntries(patronRequest), hasItem(
			briefDescriptionContains("cancelled the hold at")));
	}

	@Test
	void shouldCarryOnWhenTheBorrowerHoldIsFoundAfterATimeout() {
		// Arrange
		final var supplierHoldId = "8475818";
		final var localPatronId = "972328";

		final var patronRequest = requestWithSupplierHold(localPatronId, supplierHoldId);

		sierraPatronsAPIFixture.patronHoldRequestDelayedThenHoldListed(localPatronId, "b", 4000,
			"https://sandbox.iii.com/iii/sierra-api/v6/patrons/holds/864918",
			"Consortial Hold. tno=" + patronRequest.getId(), localPatronId);

		sierraItemsAPIFixture.mockGetItemById(localPatronId, SierraItem.builder()
			.id(localPatronId)
			.barcode("6736256")
			.statusCode("-")
			.build());

		// Act
		final var placed = placeRequestAtBorrowingAgency(patronRequest);

		// Assert: the transition moves the request in memory; the engine saves it
		assertThat(placed.getStatus(), is(REQUEST_PLACED_AT_BORROWING_AGENCY));
		assertThat(placed.getLocalRequestId(), is("864918"));

		sierraPatronsAPIFixture.verifyNoDeleteHoldRequestMade(supplierHoldId);
	}

	@Test
	void shouldCarryOnWhenTheBorrowerHoldIsListedOnlyAfterSierrasDelay() {
		// Arrange
		final var supplierHoldId = "8475822";
		final var localPatronId = "972333";

		final var patronRequest = requestWithSupplierHold(localPatronId, supplierHoldId);

		// The first look comes just before the hold request, whose answer the 2s read timeout gives up
		// on: a look straight after the timeout misses the hold, and one after a 1s listing delay finds it
		sierraPatronsAPIFixture.patronHoldRequestDelayedThenHoldListedLate(localPatronId, "b", 4000,
			"https://sandbox.iii.com/iii/sierra-api/v6/patrons/holds/864922",
			"Consortial Hold. tno=" + patronRequest.getId(), localPatronId, Duration.ofMillis(2500));
		hostLmsFixture.setClientConfigValue(HOST_LMS_CODE, "get-hold-delay", 1);

		sierraItemsAPIFixture.mockGetItemById(localPatronId, SierraItem.builder()
			.id(localPatronId)
			.barcode("6736257")
			.statusCode("-")
			.build());

		// Act
		final PatronRequest placed;
		try {
			placed = assertDoesNotThrow(() -> placeRequestAtBorrowingAgency(patronRequest),
				() -> "looks at " + SierraPatronsAPIFixture.HoldListedLate.looks());
		} finally {
			hostLmsFixture.setClientConfigValue(HOST_LMS_CODE, "get-hold-delay", 0);
		}

		// Assert
		assertThat(placed.getStatus(), is(REQUEST_PLACED_AT_BORROWING_AGENCY));
		assertThat(placed.getLocalRequestId(), is("864922"));

		sierraPatronsAPIFixture.verifyNoDeleteHoldRequestMade(supplierHoldId);
	}

	@Test
	void shouldKeepTheSupplierHoldWhenTheBorrowerHoldCannotBeLookedForAfterATimeout() {
		// Arrange
		final var supplierHoldId = "8475819";
		final var localPatronId = "972329";

		final var patronRequest = requestWithSupplierHold(localPatronId, supplierHoldId);

		sierraPatronsAPIFixture.patronHoldRequestDelayedAndHoldsUnreadable(localPatronId, "b", 4000);

		// Act
		assertThrows(ThrowableProblem.class, () -> placeRequestAtBorrowingAgency(patronRequest));

		// Assert
		sierraPatronsAPIFixture.verifyNoDeleteHoldRequestMade(supplierHoldId);

		assertThat(patronRequestsFixture.findAuditEntries(patronRequest), hasItem(
			briefDescriptionContains("the step that failed may have completed")));

		assertThat("the borrower hold may exist, so the supplier hold must too",
			supplierRequestsFixture.findFor(patronRequest).getLocalStatus(),
			is(not(oneOf(HOLD_CANCELLED, HOLD_MISSING))));

		final var updated = patronRequestsFixture.findById(patronRequest.getId());

		assertThat(updated.getStatus(), is(ERROR));
		assertThat(updated.getNeedsAttention(), is(true));
	}

	@Test
	void shouldKeepTheSupplierHoldAndFlagTheRequestWhenTheItemHasAlreadyLeft() {
		// Arrange
		final var supplierHoldId = "8475816";
		final var localPatronId = "972326";

		// Sierra "t": in transit, so the copy is on its way to the borrowing library
		final var patronRequest = requestWithSupplierHold(localPatronId, supplierHoldId, "t");

		sierraPatronsAPIFixture.patronHoldRequestErrorResponse(localPatronId, "b");

		// Act
		assertThrows(ThrowableProblem.class, () -> placeRequestAtBorrowingAgency(patronRequest));

		// Assert
		sierraPatronsAPIFixture.verifyNoDeleteHoldRequestMade(supplierHoldId);

		assertThat(patronRequestsFixture.findAuditEntries(patronRequest), hasItem(
			briefDescriptionContains("the item has already left")));

		final var updated = patronRequestsFixture.findById(patronRequest.getId());

		assertThat(updated.getStatus(), is(ERROR));
		assertThat(updated.getNeedsAttention(), is(true));
	}

	@Test
	void shouldKeepTheSupplierHoldAndFlagTheRequestWhenTheLenderCannotBeRead() {
		// Arrange
		final var supplierHoldId = "8475817";
		final var localPatronId = "972327";

		// No item status: the lender's item read fails
		final var patronRequest = requestWithSupplierHold(localPatronId, supplierHoldId, null);

		sierraPatronsAPIFixture.patronHoldRequestErrorResponse(localPatronId, "b");

		// Act
		assertThrows(ThrowableProblem.class, () -> placeRequestAtBorrowingAgency(patronRequest));

		// Assert
		sierraPatronsAPIFixture.verifyNoDeleteHoldRequestMade(supplierHoldId);

		assertThat(patronRequestsFixture.findAuditEntries(patronRequest), hasItem(
			briefDescriptionContains("could not read")));

		assertThat(patronRequestsFixture.findById(patronRequest.getId()).getNeedsAttention(), is(true));
	}

	@Test
	void shouldCancelAFolioLenderTransactionWhenTheBorrowerHoldCannotBePlaced() {
		// Arrange
		final var lenderTransactionId = randomUUID().toString();
		final var localPatronId = "972330";

		final var patronRequest = createPatronRequest(localPatronId, "home-library",
			clusterRecordWithBib());

		createSupplierRequest(patronRequest, "647246", folioLendingAgency, lenderTransactionId,
			randomUUID().toString(), FOLIO_LENDER_HOST_LMS_CODE);

		sierraPatronsAPIFixture.patronHoldRequestErrorResponse(localPatronId, "b");

		// mod-dcb keeps a lender transaction CREATED until the copy is checked in to be sent:
		// both reads of the lender see CREATED, and the read after the cancel sees CANCELLED
		mockFolioFixture.mockGetTransactionStatus(lenderTransactionId, "CREATED", Times.exactly(2));
		mockFolioFixture.mockGetTransactionStatus(lenderTransactionId, "CANCELLED");
		mockFolioFixture.mockUpdateTransactionStatus(lenderTransactionId, "CANCELLED",
			okJson(Map.of("status", "CANCELLED")));

		// Act
		assertThrows(ThrowableProblem.class, () -> placeRequestAtBorrowingAgency(patronRequest));

		// Assert
		mockFolioFixture.verifyUpdateTransactionStatus(lenderTransactionId, "CANCELLED");

		assertThat(patronRequestsFixture.findAuditEntries(patronRequest),
			hasItem(briefDescriptionContains("cancelled the hold at")));

		final var updated = patronRequestsFixture.findById(patronRequest.getId());

		assertThat(updated.getStatus(), is(ERROR));
		assertThat(updated.getNeedsAttention(), is(not(true)));

		assertThat(supplierRequestsFixture.findFor(patronRequest).getLocalStatus(), is(HOLD_CANCELLED));
	}

	@Test
	void shouldLeaveThePatronsOwnHoldAloneWhenALocalRequestEntersError() {
		// Arrange
		final var supplierHoldId = "8475820";

		// A hold the item has not left for: on any other workflow it would be cancelled
		final var patronRequest = requestWithSupplierHold("972331", supplierHoldId)
			.setActiveWorkflow(LOCAL_WORKFLOW);

		sierraPatronsAPIFixture.mockDeleteHold(supplierHoldId);

		// Act
		singleValueFrom(lenderHoldOnError.settle(patronRequest, CONFIRMED, new RuntimeException("refused"))
			.thenReturn(true));

		// Assert
		sierraPatronsAPIFixture.verifyNoDeleteHoldRequestMade(supplierHoldId);

		assertThat(patronRequestsFixture.findAuditEntries(patronRequest), is(empty()));
		assertThat(patronRequestsFixture.findById(patronRequest.getId()).getNeedsAttention(), is(not(true)));
	}

	@Test
	void shouldKeepTheLendersHoldWhenAWalkUpRequestEntersError() {
		// Arrange
		final var supplierHoldId = "8475821";

		// A hold the item has not left for: on a request that is not a walk-up it would be cancelled
		final var patronRequest = requestWithSupplierHold("972332", supplierHoldId)
			.setActiveWorkflow(EXPEDITED_WORKFLOW)
			.setIsExpeditedCheckout(true);

		sierraPatronsAPIFixture.mockDeleteHold(supplierHoldId);

		// Act
		singleValueFrom(lenderHoldOnError.settle(patronRequest, CONFIRMED, new RuntimeException("checkout refused"))
			.thenReturn(true));

		// Assert
		sierraPatronsAPIFixture.verifyNoDeleteHoldRequestMade(supplierHoldId);

		assertThat(supplierRequestsFixture.findFor(patronRequest).getLocalStatus(),
			is(not(oneOf(HOLD_CANCELLED, HOLD_MISSING))));
	}

	private UUID clusterRecordWithBib() {
		final var clusterRecordId = randomUUID();
		final var bibRecordId = randomUUID();

		final var clusterRecord = clusterRecordFixture.createClusterRecord(clusterRecordId, bibRecordId);

		bibRecordFixture.createBibRecord(bibRecordId,
			hostLmsFixture.findByCode(HOST_LMS_CODE).getId(), "798473", clusterRecord);

		return clusterRecordId;
	}

	private PatronRequest requestWhoseBorrowerHoldFails(String localPatronId, String supplierHoldId) {
		final var patronRequest = requestWithSupplierHold(localPatronId, supplierHoldId);

		sierraPatronsAPIFixture.patronHoldRequestErrorResponse(localPatronId, "b");

		return patronRequest;
	}

	private PatronRequest requestWithSupplierHold(String localPatronId, String supplierHoldId) {
		return requestWithSupplierHold(localPatronId, supplierHoldId, "-");
	}

	private PatronRequest requestWithSupplierHold(String localPatronId, String supplierHoldId,
		String supplierItemStatusCode) {

		final var clusterRecordId = randomUUID();
		final var bibRecordId = randomUUID();

		final var clusterRecord = clusterRecordFixture.createClusterRecord(
			clusterRecordId, bibRecordId);

		bibRecordFixture.createBibRecord(bibRecordId,
			hostLmsFixture.findByCode(HOST_LMS_CODE).getId(), "798473", clusterRecord);

		final var patronRequest = createPatronRequest(localPatronId,
			"home-library", clusterRecordId);

		final var supplierItemId = "5" + supplierHoldId;

		createSupplierRequest(patronRequest, "647246", supplyingAgency, supplierHoldId, supplierItemId);

		sierraPatronsAPIFixture.mockGetHoldById(supplierHoldId, supplierHold(supplierHoldId));

		if (supplierItemStatusCode == null) {
			sierraItemsAPIFixture.mockGetItemById(supplierItemId, response().withStatusCode(500));
		} else {
			sierraItemsAPIFixture.mockGetItemById(supplierItemId, SierraItem.builder()
				.id(supplierItemId)
				.statusCode(supplierItemStatusCode)
				.build());
		}

		return patronRequest;
	}

	private static SierraPatronHold supplierHold(String supplierHoldId) {
		return SierraPatronHold.builder()
			.id(supplierHoldId)
			.recordType("i")
			.record("http://some-record/7916922")
			.status(SierraCodeTuple.builder().code("0").build())
			.build();
	}

	@Test
	void shouldFailWhenPlacedRequestCannotBeFoundInSierra() {
		// Arrange
		final var clusterRecordId = randomUUID();
		final var bibRecordId = randomUUID();

		final var clusterRecord = clusterRecordFixture.createClusterRecord(
			clusterRecordId, bibRecordId);

		final var hostLms = hostLmsFixture.findByCode(HOST_LMS_CODE);
		final var sourceSystemId = hostLms.getId();

		bibRecordFixture.createBibRecord(bibRecordId, sourceSystemId, "798472", clusterRecord);

		final var localPatronId = "562967";
		final var homeLibraryCode = "972321";

		final var patronRequest = createPatronRequest(localPatronId,
			homeLibraryCode, clusterRecordId);

		createSupplierRequest(patronRequest, "35365", supplyingAgency);

		sierraPatronsAPIFixture.mockPlacePatronHoldRequest(localPatronId, "b", 7916921);

		sierraPatronsAPIFixture.patronHoldNotFoundErrorResponse(localPatronId);

		// Act
		final var exception = assertThrows(RuntimeException.class,
			() -> placeRequestAtBorrowingAgency(patronRequest));

		// Assert
		String expectedNote="No holds to process for local patron id: " + localPatronId;

		assertThat(exception.getMessage(), startsWith(expectedNote));

		final var fetchedPatronRequest = patronRequestsFixture.findById(patronRequest.getId());

		assertThat("Request should have error status afterwards",
			fetchedPatronRequest.getStatus(), is(ERROR));


		assertThat("Request should have error message afterwards", fetchedPatronRequest.getErrorMessage(), is(expectedNote));

		assertUnsuccessfulTransitionAudit(fetchedPatronRequest, expectedNote);
	}

	@Test
	void shouldFailWhenSierraHostLmsHasInvalidHoldPolicyConfiguration() {
		// Arrange
		final var clusterRecordId = randomUUID();
		final var bibRecordId = randomUUID();

		final var clusterRecord = clusterRecordFixture.createClusterRecord(
			clusterRecordId, bibRecordId);

		final var invalidHoldPolicyHostLms = hostLmsFixture.findByCode(INVALID_HOLD_POLICY_HOST_LMS_CODE);

		final var sourceSystemId = invalidHoldPolicyHostLms.getId();

		bibRecordFixture.createBibRecord(bibRecordId, sourceSystemId, "798472", clusterRecord);

		final var localPatronId = generateNumericLocalIdAsString();

		final var patron = patronFixture.savePatron(HOME_LIBRARY_CODE);

		patronFixture.saveIdentity(patron, invalidHoldPolicyHostLms, localPatronId, true, "-",
			localPatronId, null);

		final var patronRequestId = randomUUID();

		final var pickupLocationId = createPickupLocation(
			agencyFixture.findByCode(BORROWING_AGENCY_CODE));

		var patronRequest = definePatronRequest(patronRequestId, clusterRecordId,
			patron, pickupLocationId, 1, "864902", "243252");

		patronRequestsFixture.savePatronRequest(patronRequest);

		createSupplierRequest(patronRequest, "76832", supplyingAgency);

		// Act
		final var exception = assertThrows(RuntimeException.class,
			() -> placeRequestAtBorrowingAgency(patronRequest));

		// Assert
		final var expectedErrorMessage = "Invalid hold policy for Host LMS \""
			+ INVALID_HOLD_POLICY_HOST_LMS_CODE + "\"";

		assertThat("Should have invalid hold policy message",
			exception.getMessage(), is(expectedErrorMessage));

		final var fetchedPatronRequest = patronRequestsFixture.findById(patronRequest.getId());

		assertThat("Request should have error status afterwards",
			fetchedPatronRequest.getStatus(), is(ERROR));

		assertThat("Request should have error message afterwards",
			fetchedPatronRequest.getErrorMessage(), is(expectedErrorMessage));

		assertUnsuccessfulTransitionAudit(fetchedPatronRequest, expectedErrorMessage);
	}

	@Test
	void shouldFailWhenSelectedBibCannotBeFound() {
		// Arrange
		final var clusterRecordId = randomUUID();
		final var bibRecordId = randomUUID();

		clusterRecordFixture.createClusterRecord(clusterRecordId, bibRecordId);

		final var localPatronId = generateNumericLocalIdAsString();

		final var patronRequest = createPatronRequest(localPatronId, HOME_LIBRARY_CODE, clusterRecordId);

		createSupplierRequest(patronRequest, "798472", supplyingAgency);

		// Act
		final var exception = assertThrows(CannotFindSelectedBibException.class,
			() -> placeRequestAtBorrowingAgency(patronRequest));

		// Assert
		final var expectedErrorMessage = "Unable to locate selected bib " + bibRecordId
			+ " for cluster " + clusterRecordId;

		assertThat(exception, hasMessage(expectedErrorMessage));

		final var fetchedPatronRequest = patronRequestsFixture.findById(patronRequest.getId());

		assertThat("Request should have error status afterwards",
			fetchedPatronRequest.getStatus(), is(ERROR));

		assertThat("Request should have error message afterwards",
			fetchedPatronRequest.getErrorMessage(), is(expectedErrorMessage));

		assertUnsuccessfulTransitionAudit(fetchedPatronRequest, expectedErrorMessage);
	}

	@Test
	void shouldFailWhenLendingAgencyIsInvalid() {
		// Arrange
		final var clusterRecordId = randomUUID();
		final var bibRecordId = randomUUID();

		final var clusterRecord = clusterRecordFixture.createClusterRecord(
			clusterRecordId, bibRecordId);

		final var hostLms = hostLmsFixture.findByCode(HOST_LMS_CODE);
		final var sourceSystemId = hostLms.getId();

		bibRecordFixture.createBibRecord(bibRecordId, sourceSystemId, "798472", clusterRecord);

		final var localPatronId = "562967";

		final var patronRequest = createPatronRequest(localPatronId,
			"home-library", clusterRecordId);

		// define an agency that does not exist
		final var invalidAgency = DataAgency.builder().id(randomUUID()).code("INVALID_AGENCY").build();

		createSupplierRequest(patronRequest, "76832", invalidAgency);

		// Act
		final var exception = assertThrows(RuntimeException.class,
			() -> placeRequestAtBorrowingAgency(patronRequest));

		// Assert
		final var expectedErrorMessage = "Failed to find valid supplying agency for resolved agency UUID: "
			+ invalidAgency.getId();

		assertThat("Should have an invalid supplying lending agency message",
			exception.getMessage(), is(expectedErrorMessage));

		final var fetchedPatronRequest = patronRequestsFixture.findById(patronRequest.getId());

		assertThat("Request should have error status afterwards",
			fetchedPatronRequest.getStatus(), is(ERROR));

		assertThat("Request should have error message afterwards",
			fetchedPatronRequest.getErrorMessage(), is(expectedErrorMessage));

		assertUnsuccessfulTransitionAudit(fetchedPatronRequest, expectedErrorMessage);
	}

	@Test
	void shouldFailWhenClusterRecordCannotBeFound() {
		// Arrange
		final var clusterRecordId = randomUUID();

		final var localPatronId = generateNumericLocalIdAsString();

		final var patronRequest = createPatronRequest(localPatronId,
			HOME_LIBRARY_CODE, clusterRecordId);

		createSupplierRequest(patronRequest, "76832", supplyingAgency);

		// Act
		final var exception = assertThrows(CannotFindClusterRecordException.class,
			() -> placeRequestAtBorrowingAgency(patronRequest));

		// Assert
		final var expectedErrorMessage = "Cannot find cluster record for: " + clusterRecordId;

		assertThat(exception, hasMessage(expectedErrorMessage));

		final var fetchedPatronRequest = patronRequestsFixture.findById(patronRequest.getId());

		assertThat("Request should have error status afterwards",
			fetchedPatronRequest.getStatus(), is(ERROR));

		assertThat("Request should have error message afterwards",
			fetchedPatronRequest.getErrorMessage(), is(expectedErrorMessage));

		assertUnsuccessfulTransitionAudit(fetchedPatronRequest, expectedErrorMessage);
	}

	private void assertUnsuccessfulTransitionAudit(PatronRequest patronRequest, String description) {
		final var fetchedAudit = patronRequestsFixture.findAuditEntries(patronRequest);

		assertThat(fetchedAudit, containsInAnyOrder(
			allOf(
				hasBriefDescription(description),
				hasFromStatus(CONFIRMED),
				hasToStatus(ERROR)
			)
		));
	}

	private String firstApplicableTransitionFor(RequestWorkflowContext ctx) {
		return patronRequestWorkflowService.getPossibleStateTransitionsFor(ctx)
			.map(PatronRequestStateTransition::getName)
			.findFirst()
			.orElse("None");
	}

	private PatronRequest placeRequestAtBorrowingAgency(PatronRequest patronRequest) {
		return singleValueFrom(requestWorkflowContextHelper.fromPatronRequest(patronRequest)
			.flatMap(ctx -> {
				if (!placePatronRequestAtBorrowingAgencyStateTransition.isApplicableFor(ctx)) {
					return Mono.error(new RuntimeException("Place request at borrowing agency is not applicable for request"));
				}

				return Mono.just(ctx.getPatronRequest())
					.flatMap(patronRequestWorkflowService.attemptTransitionWithErrorTransformer(
						placePatronRequestAtBorrowingAgencyStateTransition, ctx));
			})
			.thenReturn(patronRequest));
	}

	private String createPickupLocation(DataAgency agency) {
		final var pickupLocation = locationFixture.createPickupLocation(agency);

		return getValueOrNull(pickupLocation, Location::getId, UUID::toString);
	}

	private PatronRequest createPatronRequest(String localPatronId,
		String homeLibraryCode, UUID clusterRecordId) {

		final var patron = patronFixture.savePatron(homeLibraryCode);

		final var hostLms = hostLmsFixture.findByCode(HOST_LMS_CODE);

		patronFixture.saveIdentity(patron, hostLms, localPatronId, true, "-",
			localPatronId, null);

		final var agency = agencyFixture.findByCode(BORROWING_AGENCY_CODE);

		final var pickupLocationId = createPickupLocation(agency);

		final var patronRequestId = randomUUID();

		var patronRequest = definePatronRequest(patronRequestId, clusterRecordId,
			patron, pickupLocationId, 1, null, null);

		patronRequestsFixture.savePatronRequest(patronRequest);

		return patronRequest;
	}

	private static PatronRequest definePatronRequest(UUID patronRequestId, UUID clusterRecordId,
		Patron patron, String pickupLocationId, Integer resolutionCount,
		String localRequestId, String localItemId) {

		return PatronRequest.builder()
			.id(patronRequestId)
			.patron(patron)
			.bibClusterId(clusterRecordId)
			.status(CONFIRMED)
			.pickupLocationCode(pickupLocationId)
			.localRequestId(localRequestId)
			.localItemId(localItemId)
			.resolutionCount(resolutionCount)
			.build();
	}

	private void createSupplierRequest(PatronRequest patronRequest,
		String localBibId, DataAgency supplyingAgency) {

		createSupplierRequest(patronRequest, localBibId, supplyingAgency, null);
	}

	private void createSupplierRequest(PatronRequest patronRequest,
		String localBibId, DataAgency supplyingAgency, String supplierHoldId) {

		createSupplierRequest(patronRequest, localBibId, supplyingAgency, supplierHoldId, "localItemId");
	}

	private void createSupplierRequest(PatronRequest patronRequest,
		String localBibId, DataAgency supplyingAgency, String supplierHoldId, String supplierItemId) {

		createSupplierRequest(patronRequest, localBibId, supplyingAgency, supplierHoldId, supplierItemId,
			HOST_LMS_CODE);
	}

	private void createSupplierRequest(PatronRequest patronRequest, String localBibId,
		DataAgency supplyingAgency, String supplierHoldId, String supplierItemId, String supplierHostLmsCode) {

		supplierRequestsFixture.saveSupplierRequest(SupplierRequest
			.builder()
			.id(randomUUID())
			.patronRequest(patronRequest)
			.localId(supplierHoldId)
			.localBibId(localBibId)
			.localItemId(supplierItemId)
			.canonicalItemType("ebook")
			.localItemLocationCode(SUPPLYING_AGENCY_CODE)
			.localItemBarcode("9849123490")
			.hostLmsCode(supplierHostLmsCode)
			.resolvedAgency(supplyingAgency)
			.isActive(true)
			.build());
	}
}
