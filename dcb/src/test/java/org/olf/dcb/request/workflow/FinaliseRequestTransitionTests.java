package org.olf.dcb.request.workflow;

import static java.util.UUID.randomUUID;
import static org.hamcrest.CoreMatchers.allOf;
import static org.hamcrest.CoreMatchers.containsString;
import static org.hamcrest.CoreMatchers.is;
import static org.hamcrest.CoreMatchers.not;
import static org.hamcrest.CoreMatchers.notNullValue;
import static org.hamcrest.MatcherAssert.assertThat;
import static org.junit.jupiter.api.TestInstance.Lifecycle.PER_CLASS;
import static org.olf.dcb.core.interaction.HostLmsItem.ITEM_TRANSIT;
import static org.olf.dcb.core.interaction.HostLmsRequest.HOLD_MISSING;
import static org.olf.dcb.core.model.PatronRequest.Status.COMPLETED;
import static org.olf.dcb.core.model.PatronRequest.Status.FINALISED;
import static org.olf.dcb.core.model.PatronRequest.Status.SUBMITTED_TO_DCB;
import static org.olf.dcb.core.model.WorkflowConstants.PICKUP_ANYWHERE_WORKFLOW;
import static org.olf.dcb.test.PublisherUtils.singleValueFrom;
import static org.olf.dcb.test.matchers.PatronRequestMatchers.hasStatus;
import static org.olf.dcb.utils.PropertyAccessUtils.getValueOrNull;

import java.util.UUID;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.mockserver.client.MockServerClient;
import org.olf.dcb.core.interaction.sierra.SierraApiFixtureProvider;
import org.olf.dcb.core.interaction.sierra.SierraBibsAPIFixture;
import org.olf.dcb.core.interaction.sierra.SierraItem;
import org.olf.dcb.core.interaction.sierra.SierraItemsAPIFixture;
import org.olf.dcb.core.interaction.sierra.SierraPatronsAPIFixture;
import org.olf.dcb.core.model.DataHostLms;
import org.olf.dcb.core.model.Location;
import org.olf.dcb.core.model.Patron;
import org.olf.dcb.core.model.PatronIdentity;
import org.olf.dcb.core.model.PatronRequest;
import org.olf.dcb.core.model.PatronRequestAudit;
import org.olf.dcb.core.model.SupplierRequest;
import org.olf.dcb.request.fulfilment.RequestWorkflowContext;
import org.olf.dcb.request.fulfilment.RequestWorkflowContextHelper;
import org.olf.dcb.request.fulfilment.SupplierRequestStatusCode;
import org.olf.dcb.test.AgencyFixture;
import org.olf.dcb.test.HostLmsFixture;
import org.olf.dcb.test.LocationFixture;
import org.olf.dcb.test.PatronFixture;
import org.olf.dcb.test.PatronRequestsFixture;
import org.olf.dcb.test.SupplierRequestsFixture;

import jakarta.inject.Inject;
import reactor.core.publisher.Mono;
import services.k_int.interaction.sierra.SierraTestUtils;
import services.k_int.test.mockserver.MockServerMicronautTest;

@MockServerMicronautTest
@TestInstance(PER_CLASS)
class FinaliseRequestTransitionTests {
	@Inject
	private SierraApiFixtureProvider sierraApiFixtureProvider;
	@Inject
	private HostLmsFixture hostLmsFixture;
	@Inject
	private AgencyFixture agencyFixture;
	@Inject
	private PatronFixture patronFixture;
	@Inject
	private PatronRequestsFixture patronRequestsFixture;
	@Inject
	private SupplierRequestsFixture supplierRequestsFixture;
	private SierraPatronsAPIFixture sierraPatronsAPIFixture;
	private SierraBibsAPIFixture sierraBibsAPIFixture;
	private SierraItemsAPIFixture sierraItemsAPIFixture;
	@Inject
	private RequestWorkflowContextHelper requestWorkflowContextHelper;
	@Inject
	private PatronRequestWorkflowService patronRequestWorkflowService;
	@Inject
	private FinaliseRequestTransition finaliseRequestTransition;
	@Inject
	private LocationFixture locationFixture;
	private DataHostLms supplierHostLMS;
	private DataHostLms pickupHostLMS;
	private static final String SUPPLYING_HOST_LMS_CODE = "finalise-request-tests";
	private static final String BORROWING_HOST_LMS_CODE = "finalise-request-tests";
	private static final String PICKUP_HOST_LMS_CODE = "pickup-finalise-request-tests";
	private static final String PICKUP_LOCATION_CODE = "ABC123";
	private static final String VALID_PICKUP_LOCATION_ID = "0f102b5a-e300-41c8-9aca-afd170e17921";
	private static final String PICKUP_AGENCY_CODE = "pickup-agency";


	@BeforeAll
	void beforeAll(MockServerClient mockServerClient) {
		final String TOKEN = "test-token";
		final String BASE_URL = "https://borrowing-agency-service-tests.com";
		final String KEY = "borrowing-agency-service-key";
		final String SECRET = "borrowing-agency-service-secret";

		hostLmsFixture.deleteAll();
		locationFixture.deleteAll();
		agencyFixture.deleteAll();

		SierraTestUtils.mockFor(mockServerClient, BASE_URL)
			.setValidCredentials(KEY, SECRET, TOKEN, 3600);

		supplierHostLMS = hostLmsFixture.createSierraHostLms(SUPPLYING_HOST_LMS_CODE, KEY,
			SECRET, BASE_URL, "title");
		pickupHostLMS = hostLmsFixture.createSierraHostLms(PICKUP_HOST_LMS_CODE, KEY,
			SECRET, BASE_URL, "title");

		agencyFixture.defineAgency(PICKUP_AGENCY_CODE, "Pickup Agency", pickupHostLMS);

		sierraPatronsAPIFixture = sierraApiFixtureProvider.patrons(mockServerClient, null);
		sierraBibsAPIFixture = sierraApiFixtureProvider.bibs(mockServerClient, null);
		sierraItemsAPIFixture = sierraApiFixtureProvider.items(mockServerClient, null);
	}

	@BeforeEach
	void beforeEach() {
		supplierRequestsFixture.deleteAll();
		patronRequestsFixture.deleteAll();
		patronFixture.deleteAllPatrons();
	}

	@Test
	void shouldNotProgressPatronRequestToCancelledWhenNotApplicable() {
		// Arrange
		final var patronRequest = PatronRequest.builder()
			.id(randomUUID())
			.status(SUBMITTED_TO_DCB)
			.build();

		final var ctx = new RequestWorkflowContext();
		ctx.setPatronRequest(patronRequest);

		// Act
		final var applicable = finaliseRequestTransition.isApplicableFor(ctx);

		// Assert
		assertThat("Should not be applicable for a submitted DCB status",
			applicable, is(false));
	}

	@Test
	void shouldProgressPatronRequestToFinalisedWhenPatronHasBeenCancelled() {
		// Arrange
		final var patron = patronFixture.savePatron(Patron.builder()
			.id(randomUUID())
			.build());

		final var virtualPatronIdentity = patronFixture.saveIdentityAndReturn(patron,
			supplierHostLMS,
			"700",
			false,
			"-",
			"LOCAL_SYSTEM_CODE",
			null);

		final var patronRequest = patronRequestsFixture.savePatronRequest(PatronRequest.builder()
			.id(randomUUID())
			.patron(patron)
			.status(COMPLETED)
			.localRequestId("43634634")
			.localRequestStatus(HOLD_MISSING)
			.localBibId("328947")
			.localItemId("75432")
			.patronHostlmsCode(BORROWING_HOST_LMS_CODE)
			.build());

		final var supplierRequest = supplierRequestsFixture.saveSupplierRequest(
			SupplierRequest.builder()
				.id(randomUUID())
				.localStatus(HOLD_MISSING)
				.localId("7357356")
				.localItemId("647375678")
				.localItemBarcode("26123553")
				.patronRequest(patronRequest)
				.statusCode(SupplierRequestStatusCode.CANCELLED)
				.hostLmsCode(SUPPLYING_HOST_LMS_CODE)
				.virtualIdentity(virtualPatronIdentity)
				.build());

		createStandardWorkflowMocksForFinalisationTransition(patronRequest, supplierRequest.getLocalId(), virtualPatronIdentity);

		// Act
		final var updatedPatronRequest = finalisePatronRequest(patronRequest);

		// Assert
		assertPatronRequestWasFinalised(updatedPatronRequest);
		assertStatusOfVirtualRecordsWithAudit(updatedPatronRequest);
	}

	@Test
	void shouldProgressPatronRequestToFinalisedWhenAPatronRequestHasCompleted() {
		// Arrange
		final var patron = patronFixture.savePatron(Patron.builder()
			.id(randomUUID())
			.build());

		final var virtualPatronIdentity = patronFixture.saveIdentityAndReturn(patron,
			supplierHostLMS,
			"700",
			false,
			"-",
			"LOCAL_SYSTEM_CODE",
			null);

		final var patronRequest = patronRequestsFixture.savePatronRequest(PatronRequest.builder()
			.id(randomUUID())
			.patron(patron)
			.status(COMPLETED)
			.localRequestId("43634634")
			.localRequestStatus(HOLD_MISSING)
			.localBibId("328947")
			.localItemId("75432")
			.patronHostlmsCode(BORROWING_HOST_LMS_CODE)
			.build());

		final var supplierRequest = supplierRequestsFixture.saveSupplierRequest(
			SupplierRequest.builder()
				.id(randomUUID())
				.localStatus(HOLD_MISSING)
				.localId("7357356")
				.localItemId("647375678")
				.localItemBarcode("26123553")
				.patronRequest(patronRequest)
				.statusCode(SupplierRequestStatusCode.CANCELLED)
				.hostLmsCode(SUPPLYING_HOST_LMS_CODE)
				.virtualIdentity(virtualPatronIdentity)
				.build());

		createStandardWorkflowMocksForFinalisationTransition(patronRequest, supplierRequest.getLocalId(), virtualPatronIdentity);

		// Act
		final var updatedPatronRequest = finalisePatronRequest(patronRequest);

		// Assert
		assertPatronRequestWasFinalised(updatedPatronRequest);
		assertStatusOfVirtualRecordsWithAudit(updatedPatronRequest);
	}

	@Test
	void shouldProgressPatronRequestToFinalisedWhenAPickupAnywhereRequestHasCompleted() {
		// Arrange
		final var patron = patronFixture.savePatron(Patron.builder()
			.id(randomUUID())
			.build());

		final var virtualPatronIdentity = patronFixture.saveIdentityAndReturn(patron,
			supplierHostLMS,
			"700",
			false,
			"-",
			"LOCAL_SYSTEM_CODE",
			null);

		final var pickupPatronIdentity = patronFixture.saveIdentityAndReturn(patron,
			pickupHostLMS,
			"800",
			false,
			"-",
			"LOCAL_SYSTEM_CODE",
			null);

		final var pickupLocation = createPickupLocation();

		final var patronRequest = patronRequestsFixture.savePatronRequest(PatronRequest.builder()
			.id(randomUUID())
			.patron(patron)
			.status(COMPLETED)
			.localRequestId("43634634")
			.localRequestStatus(HOLD_MISSING)
			.localBibId("328947")
			.localItemId("75432")
			.patronHostlmsCode(BORROWING_HOST_LMS_CODE)
			.activeWorkflow(PICKUP_ANYWHERE_WORKFLOW)
			.pickupBibId("435432")
			.pickupItemId("646345")
			.pickupPatronId(pickupPatronIdentity.getLocalId())
			.pickupLocationCode(VALID_PICKUP_LOCATION_ID)
			.build());

		final var supplierRequest = supplierRequestsFixture.saveSupplierRequest(
			SupplierRequest.builder()
				.id(randomUUID())
				.localStatus(HOLD_MISSING)
				.localId("7357356")
				.localItemId("647375678")
				.localItemBarcode("26123553")
				.patronRequest(patronRequest)
				.statusCode(SupplierRequestStatusCode.CANCELLED)
				.hostLmsCode(SUPPLYING_HOST_LMS_CODE)
				.virtualIdentity(virtualPatronIdentity)
				.build());

		createStandardWorkflowMocksForFinalisationTransition(patronRequest, supplierRequest.getLocalId(), virtualPatronIdentity);
		createPUAMocksForFinalisationTransition(patronRequest, pickupPatronIdentity);

		// Act
		final var updatedPatronRequest = finalisePatronRequest(patronRequest);

		// Assert
		assertPatronRequestWasFinalised(updatedPatronRequest);
		assertStatusOfVirtualRecordsWithAudit(updatedPatronRequest);
	}

	@Test
	void shouldDeleteVirtualRecordsEvenWhenTheBorrowerItemIsStillInTransit() {
		// REGRESSION. On the ordinary return leg the borrower's virtual item is left in TRANSIT:
		// HandleBorrowerRequestReturnTransit fires *because* it is TRANSIT, nothing at the borrower ever
		// moves it off TRANSIT, and polling stops at COMPLETED (application.yml sets COMPLETED: null).
		// So TRANSIT is the NORMAL value of localItemStatus by the time cleanup runs - it is not a
		// signal that the item is still out. Gating record deletion on it orphans a virtual item and bib
		// at the borrowing library for every completed loan, which nothing ever comes back to clean up
		// because FINALISED is terminal.
		final var patron = patronFixture.savePatron(Patron.builder()
			.id(randomUUID())
			.build());

		final var virtualPatronIdentity = patronFixture.saveIdentityAndReturn(patron,
			supplierHostLMS, "700", false, "-", "LOCAL_SYSTEM_CODE", null);

		final var patronRequest = patronRequestsFixture.savePatronRequest(PatronRequest.builder()
			.id(randomUUID())
			.patron(patron)
			.status(COMPLETED)
			.localRequestId("43634634")
			.localRequestStatus(HOLD_MISSING)
			.localBibId("328947")
			.localItemId("75432")
			// The item the patron returned, still showing as in transit back to the supplier
			.localItemStatus(ITEM_TRANSIT)
			.patronHostlmsCode(BORROWING_HOST_LMS_CODE)
			.build());

		final var supplierRequest = supplierRequestsFixture.saveSupplierRequest(
			SupplierRequest.builder()
				.id(randomUUID())
				.localStatus(HOLD_MISSING)
				.localId("7357356")
				.localItemId("647375678")
				.localItemBarcode("26123553")
				.patronRequest(patronRequest)
				.statusCode(SupplierRequestStatusCode.CANCELLED)
				.hostLmsCode(SUPPLYING_HOST_LMS_CODE)
				.virtualIdentity(virtualPatronIdentity)
				.build());

		createStandardWorkflowMocksForFinalisationTransition(patronRequest, supplierRequest.getLocalId(), virtualPatronIdentity);

		// Act
		final var updatedPatronRequest = finalisePatronRequest(patronRequest);

		// Assert
		assertPatronRequestWasFinalised(updatedPatronRequest);

		sierraItemsAPIFixture.verifyDeleteItemRequestMade(patronRequest.getLocalItemId());
		sierraBibsAPIFixture.verifyDeleteBibRequestMade(patronRequest.getLocalBibId());
	}

	@Test
	void aVirtualItemSierraWillNotDeleteBecauseOfAHoldIsExplainedInTheAudit() {
		final var patron = patronFixture.savePatron(Patron.builder()
			.id(randomUUID())
			.build());

		final var virtualPatronIdentity = patronFixture.saveIdentityAndReturn(patron,
			supplierHostLMS, "701", false, "-", "LOCAL_SYSTEM_CODE", null);

		final var localItemId = "75433";

		final var patronRequest = patronRequestsFixture.savePatronRequest(PatronRequest.builder()
			.id(randomUUID())
			.patron(patron)
			.status(COMPLETED)
			.localRequestId("43634635")
			.localRequestStatus(HOLD_MISSING)
			.localBibId("328948")
			.localItemId(localItemId)
			.localItemStatus(ITEM_TRANSIT)
			.patronHostlmsCode(BORROWING_HOST_LMS_CODE)
			.build());

		final var supplierRequest = supplierRequestsFixture.saveSupplierRequest(
			SupplierRequest.builder()
				.id(randomUUID())
				.localStatus(HOLD_MISSING)
				.localId("7357357")
				.localItemId("647375679")
				.patronRequest(patronRequest)
				.statusCode(SupplierRequestStatusCode.CANCELLED)
				.hostLmsCode(SUPPLYING_HOST_LMS_CODE)
				.virtualIdentity(virtualPatronIdentity)
				.build());

		sierraItemsAPIFixture.mockGetItemById(localItemId, SierraItem.builder()
			.id(localItemId)
			.statusCode("-")
			.holdCount(1)
			.build());
		sierraItemsAPIFixture.mockDeleteItemRefusedBecauseOnHold(localItemId);
		sierraBibsAPIFixture.mockDeleteBib(patronRequest.getLocalBibId());
		sierraPatronsAPIFixture.mockGetHoldByIdNotFound(supplierRequest.getLocalId());
		sierraPatronsAPIFixture.noRecordsFoundWhenGettingPatronByLocalId(virtualPatronIdentity.getLocalId());

		// Act
		finalisePatronRequest(patronRequest);

		// Assert
		final var refusal = patronRequestsFixture.findAuditEntries(patronRequest).stream()
			.filter(audit -> audit.getBriefDescription().startsWith("Delete virtual item : Failed"))
			.findFirst()
			.map(PatronRequestAudit::getAuditData)
			.orElseThrow();

		assertThat(String.valueOf(refusal.get("detail")), is(("In Sierra, find and cancel the hold on item %1$s, then run "
			+ "this request's cleanup again. Or delete item %1$s in Sierra by hand.").formatted(localItemId)));

		assertThat(String.valueOf(refusal.get("Throwable")), containsString(
			"The library's Sierra system (%s) refused to delete item %s because a hold is still on it (Sierra counts 1 hold on it)"
				.formatted(BORROWING_HOST_LMS_CODE, localItemId)));

		assertThat(String.valueOf(refusal.get("responseBody")), allOf(
			containsString("159"),
			containsString("Record cannot be deleted because it is on hold")));
	}

	private void createStandardWorkflowMocksForFinalisationTransition(
		PatronRequest patronRequest, String localSupplyingHoldId, PatronIdentity virtualPatronIdentity) {

		// local clean up
		sierraBibsAPIFixture.mockDeleteBib(patronRequest.getLocalBibId());
		sierraItemsAPIFixture.mockDeleteItem(patronRequest.getLocalItemId());

		// state verification
		sierraItemsAPIFixture.mockGetItemByIdReturnNoRecordsFound(patronRequest.getLocalItemId());
		sierraPatronsAPIFixture.mockGetHoldByIdNotFound(localSupplyingHoldId);
		sierraPatronsAPIFixture.noRecordsFoundWhenGettingPatronByLocalId(virtualPatronIdentity.getLocalId());
	}

	private void createPUAMocksForFinalisationTransition(
		PatronRequest patronRequest, PatronIdentity pickupPatronIdentity) {

		// pickup system cleanup
		sierraBibsAPIFixture.mockDeleteBib(patronRequest.getPickupBibId());
		sierraItemsAPIFixture.mockDeleteItem(patronRequest.getPickupItemId());

		// state verification
		sierraItemsAPIFixture.mockGetItemByIdReturnNoRecordsFound(patronRequest.getLocalItemId());
		sierraPatronsAPIFixture.mockGetHoldByIdNotFound(patronRequest.getPickupRequestId());
		sierraPatronsAPIFixture.noRecordsFoundWhenGettingPatronByLocalId(pickupPatronIdentity.getLocalId());
	}

	private static void assertPatronRequestWasFinalised(PatronRequest updatedPatronRequest) {
		assertThat(updatedPatronRequest, allOf(
			notNullValue(),
			hasStatus(FINALISED)
		));
	}

	private void assertStatusOfVirtualRecordsWithAudit(PatronRequest patronRequest) {
		final var audits = patronRequestsFixture.findAuditEntries(patronRequest).toString();

		assertThat(audits, containsString("briefDescription=Clean up result"));
		// virtual request audit check
		assertThat(audits, containsString("localId=7357356"));
		assertThat(audits, containsString("localId=75432"));
		assertThat(audits, containsString("VirtualPatron"));

		final var activeWorkflow = getValueOrNull(patronRequest, PatronRequest::getActiveWorkflow);

		if (PICKUP_ANYWHERE_WORKFLOW.equals(activeWorkflow)) {
			assertThat(audits, containsString("PickupItem"));
			assertThat(audits, containsString("PickupPatron"));
		}
		else {
			assertThat(audits, not(containsString("PickupItem")));
			assertThat(audits, not(containsString("PickupPatron")));
		}
	}

	private PatronRequest finalisePatronRequest(PatronRequest patronRequest) {
		return singleValueFrom(requestWorkflowContextHelper.fromPatronRequest(patronRequest)
			.flatMap(ctx -> {
				if (!finaliseRequestTransition.isApplicableFor(ctx)) {
					return Mono.error(new RuntimeException("finaliseRequestTransition is not applicable for request"));
				}

				return Mono.just(ctx.getPatronRequest())
					.flatMap(patronRequestWorkflowService.attemptTransitionWithErrorTransformer(finaliseRequestTransition, ctx));
			})
			.thenReturn(patronRequest));
	}

	private Location createPickupLocation() {
		return locationFixture.createPickupLocation(UUID.fromString(VALID_PICKUP_LOCATION_ID),
			PICKUP_LOCATION_CODE, PICKUP_LOCATION_CODE, agencyFixture.findByCode(PICKUP_AGENCY_CODE));
	}
}
