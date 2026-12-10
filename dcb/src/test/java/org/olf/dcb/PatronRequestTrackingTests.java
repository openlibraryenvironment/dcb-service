package org.olf.dcb;

import static java.time.temporal.ChronoUnit.DAYS;
import static java.util.UUID.randomUUID;
import static java.util.concurrent.TimeUnit.SECONDS;
import static org.awaitility.Awaitility.await;
import static org.hamcrest.CoreMatchers.is;
import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.allOf;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.hasEntry;
import static org.hamcrest.Matchers.hasItem;
import static org.hamcrest.Matchers.hasToString;
import static org.hamcrest.Matchers.hasProperty;
import static org.hamcrest.Matchers.notNullValue;
import static org.hamcrest.Matchers.nullValue;
import static org.mockserver.model.HttpResponse.response;
import static org.junit.jupiter.api.TestInstance.Lifecycle.PER_CLASS;
import static org.olf.dcb.core.model.PatronRequest.RenewalStatus.ALLOWED;
import static org.olf.dcb.core.model.PatronRequest.RenewalStatus.DISALLOWED;
import static org.olf.dcb.core.model.PatronRequest.Status.CONFIRMED;
import static org.olf.dcb.core.model.PatronRequest.Status.LOANED;
import static org.olf.dcb.core.model.PatronRequest.Status.PICKUP_TRANSIT;
import static org.olf.dcb.core.model.PatronRequest.Status.REQUEST_PLACED_AT_BORROWING_AGENCY;
import static org.olf.dcb.core.model.PatronRequest.Status.REQUEST_PLACED_AT_SUPPLYING_AGENCY;
import static org.olf.dcb.request.fulfilment.SupplierRequestStatusCode.PLACED;
import static org.olf.dcb.test.MockServerCommonResponses.okJson;
import static org.olf.dcb.test.IdentifierGenerator.generateNumericLocalIdAsString;
import static org.olf.dcb.test.PublisherUtils.singleValueFrom;
import static org.olf.dcb.test.matchers.PatronRequestAuditMatchers.briefDescriptionContains;
import static org.olf.dcb.test.matchers.PatronRequestAuditMatchers.hasAuditDataProperty;
import static org.olf.dcb.test.matchers.PatronRequestAuditMatchers.hasToStatus;
import static org.olf.dcb.test.matchers.SupplierRequestMatchers.hasLocalStatus;

import java.time.Duration;
import java.time.Instant;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import java.util.function.Consumer;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.mockserver.client.MockServerClient;
import org.olf.dcb.core.interaction.sierra.SierraApiFixtureProvider;
import org.olf.dcb.core.interaction.sierra.SierraBibsAPIFixture;
import org.olf.dcb.core.interaction.sierra.SierraItem;
import org.olf.dcb.core.interaction.sierra.SierraItemsAPIFixture;
import org.olf.dcb.core.interaction.sierra.SierraLmsClient;
import org.olf.dcb.core.interaction.sierra.SierraPatronsAPIFixture;
import org.olf.dcb.core.model.DataAgency;
import org.olf.dcb.core.model.DataHostLms;
import org.olf.dcb.core.model.PatronRequest;
import org.olf.dcb.core.model.SupplierRequest;
import org.olf.dcb.request.workflow.PatronRequestWorkflowService;
import org.olf.dcb.test.AgencyFixture;
import org.olf.dcb.test.HostLmsFixture;
import org.olf.dcb.test.PatronFixture;
import org.olf.dcb.test.PatronRequestsFixture;
import org.olf.dcb.test.ReferenceValueMappingFixture;
import org.olf.dcb.test.SupplierRequestsFixture;
import org.olf.dcb.test.TrackingFixture;

import jakarta.inject.Inject;
import lombok.extern.slf4j.Slf4j;
import services.k_int.interaction.sierra.SierraCodeTuple;
import services.k_int.interaction.sierra.SierraTestUtils;
import services.k_int.interaction.sierra.holds.SierraPatronHold;
import services.k_int.test.mockserver.MockServerMicronautTest;

@Slf4j
@MockServerMicronautTest
@TestInstance(PER_CLASS)
public class PatronRequestTrackingTests {
	private static final String BORROWING_HOST_LMS_CODE = "borrowing-agency-tracking-tests";
	private static final String SUPPLYING_HOST_LMS_CODE = "supplying-agency-tracking-tests";

	private static final String TITLE_HOLDS_BASE_URL = "https://sierra-title-holds-lender.com";
	private static final String TITLE_HOLDS_KEY = "title-holds-key";
	private static final String TITLE_HOLDS_SECRET = "title-holds-secret";
	private static final String TITLE_HOLDS_LENDER = "title-holds-lender";
	private static final String ITEM_HOLDS_LENDER = "item-holds-lender";
	
	@Inject
	private SierraApiFixtureProvider sierraApiFixtureProvider;

	@Inject
	private HostLmsFixture hostLmsFixture;
	@Inject
	private PatronFixture patronFixture;
	@Inject
	private ReferenceValueMappingFixture referenceValueMappingFixture;
	@Inject
	private PatronRequestsFixture patronRequestsFixture;
	@Inject
	private SupplierRequestsFixture supplierRequestsFixture;
	@Inject
	private TrackingFixture trackingFixture;
	@Inject
	private AgencyFixture agencyFixture;
	@Inject
	private PatronRequestWorkflowService patronRequestWorkflowService;

	private SierraPatronsAPIFixture sierraPatronsAPIFixture;
	private SierraItemsAPIFixture sierraItemsAPIFixture;
	private SierraBibsAPIFixture sierraBibsAPIFixture;

	private DataHostLms borrowingHostLms;
	private DataAgency borrowingAgency;

	@BeforeAll
	void beforeAll(MockServerClient mockServerClient) {
		referenceValueMappingFixture.deleteAll();
		hostLmsFixture.deleteAll();

		defineHostLms(BORROWING_HOST_LMS_CODE, "https://borrowing-agency-tracking-tests.com", mockServerClient);
		defineHostLms(SUPPLYING_HOST_LMS_CODE, "https://supplying-agency-tracking-tests.com", mockServerClient);

		this.sierraPatronsAPIFixture = sierraApiFixtureProvider.patrons(mockServerClient);
		this.sierraItemsAPIFixture = sierraApiFixtureProvider.items(mockServerClient);

		SierraTestUtils.mockFor(mockServerClient, TITLE_HOLDS_BASE_URL)
			.setValidCredentials(TITLE_HOLDS_KEY, TITLE_HOLDS_SECRET, "title-holds-token", 3600);

		this.sierraBibsAPIFixture = sierraApiFixtureProvider.bibs(mockServerClient);

		hostLmsFixture.createSierraHostLms(TITLE_HOLDS_LENDER, lenderConfig("title"));
		hostLmsFixture.createSierraHostLms(ITEM_HOLDS_LENDER, lenderConfig("item"));

		borrowingHostLms = hostLmsFixture.createDummyHostLms("title-holds-borrower");
		borrowingAgency = agencyFixture.defineAgency("title-holds-borrowing-agency",
			"Borrowing Agency", borrowingHostLms);
	}

	@BeforeEach
	void beforeEach() {
		patronRequestsFixture.deleteAll();
	}

	@Test
	void shouldDetectWhenRequestIsPlacedAtSupplyingAgency() {
		// Arrange
		final var patronRequest = createPatronRequest(
			request -> request
				.status(REQUEST_PLACED_AT_SUPPLYING_AGENCY));

		final var supplyingAgencyLocalRequestId = "11567";
		final var supplyingAgencyLocalItemId = "84356375";

		final var supplierRequest = createSupplierRequest(patronRequest,
			request -> request
				.localId(supplyingAgencyLocalRequestId)
				.localItemId(supplyingAgencyLocalItemId)
				.statusCode(PLACED)
				// This may be somewhat artificial in order to be able to check for a change
				.localStatus(""));

		// Not needed for the use case, only to remove errors in the logs from tracking
		sierraItemsAPIFixture.mockGetItemById(supplyingAgencyLocalItemId,
			exampleSierraItem(supplyingAgencyLocalItemId));

		sierraPatronsAPIFixture.mockGetHoldById(supplyingAgencyLocalRequestId,
			SierraPatronHold.builder()
				.id("https://sandbox.iii.com/iii/sierra-api/v6/patrons/holds/" + supplyingAgencyLocalRequestId)
				.patron("https://sandbox.iii.com/iii/sierra-api/v6/patrons/6747241")
				.recordType("b")
				.record("https://sandbox.iii.com/iii/sierra-api/v6/items/4735431")
				.status(SierraCodeTuple.builder()
					.code("0")
					.build())
				.build());

		// Act
		trackingFixture.trackRequest(patronRequest);

		// Assert
		await().atMost(5, SECONDS)
			.until(() -> supplierRequestsFixture.findById(supplierRequest.getId()),
				hasLocalStatus("PLACED"));
	}

	@Test
	void aSupplierHoldAlreadyOnTheHoldShelfAtTheFirstPollConfirmsTheRequest() {
		// Arrange
		final var patronRequest = createPatronRequest(
			request -> request
				.status(REQUEST_PLACED_AT_SUPPLYING_AGENCY));

		final var supplyingAgencyLocalRequestId = generateNumericLocalIdAsString();
		final var supplyingAgencyLocalItemId = generateNumericLocalIdAsString();

		createSupplierRequest(patronRequest,
			request -> request
				.localId(supplyingAgencyLocalRequestId)
				.localItemId(supplyingAgencyLocalItemId)
				.statusCode(PLACED)
				.localStatus(""));

		sierraItemsAPIFixture.mockGetItemById(supplyingAgencyLocalItemId,
			exampleSierraItem(supplyingAgencyLocalItemId));

		// Trapped for the hold before DCB first looked: Sierra reports it ready for pickup
		sierraPatronsAPIFixture.mockGetHoldById(supplyingAgencyLocalRequestId,
			SierraPatronHold.builder()
				.id("https://sandbox.iii.com/iii/sierra-api/v6/patrons/holds/" + supplyingAgencyLocalRequestId)
				.patron("https://sandbox.iii.com/iii/sierra-api/v6/patrons/6747241")
				.recordType("i")
				.record("https://sandbox.iii.com/iii/sierra-api/v6/items/" + supplyingAgencyLocalItemId)
				.status(SierraCodeTuple.builder()
					.code("i")
					.build())
				.build());

		// Act
		trackingFixture.trackRequest(patronRequest);

		// Assert
		await().atMost(5, SECONDS)
			.until(() -> patronRequestsFixture.findAuditEntries(patronRequest),
				hasItem(hasToStatus(CONFIRMED)));
	}

	@Test
	void aFrozenSupplierHoldIsNotReportedAsConfirmed() {
		// Arrange
		final var patronRequest = createPatronRequest(
			request -> request
				.status(REQUEST_PLACED_AT_SUPPLYING_AGENCY));

		final var supplyingAgencyLocalRequestId = generateNumericLocalIdAsString();
		final var supplyingAgencyLocalItemId = generateNumericLocalIdAsString();

		final var supplierRequest = createSupplierRequest(patronRequest,
			request -> request
				.localId(supplyingAgencyLocalRequestId)
				.localItemId(supplyingAgencyLocalItemId)
				.statusCode(PLACED)
				.localStatus(""));

		sierraItemsAPIFixture.mockGetItemById(supplyingAgencyLocalItemId,
			exampleSierraItem(supplyingAgencyLocalItemId));

		// As Sierra sends it: frozen is a JSON boolean
		sierraPatronsAPIFixture.mockGetHoldById(supplyingAgencyLocalRequestId, okJson(Map.of(
			"id", "https://sandbox.iii.com/iii/sierra-api/v6/patrons/holds/" + supplyingAgencyLocalRequestId,
			"patron", "https://sandbox.iii.com/iii/sierra-api/v6/patrons/6747241",
			"recordType", "i",
			"record", "https://sandbox.iii.com/iii/sierra-api/v6/items/" + supplyingAgencyLocalItemId,
			"frozen", true,
			"status", Map.of("code", "0", "name", "on hold."))));

		// Act
		trackingFixture.trackRequest(patronRequest);

		// Assert
		assertThat(supplierRequestsFixture.findById(supplierRequest.getId()), hasLocalStatus("PLACED"));
		assertThat(getPatronRequest(patronRequest.getId()).getStatus(), is(REQUEST_PLACED_AT_SUPPLYING_AGENCY));
		assertThat("Staff can see why the hold is not confirmed",
			patronRequestsFixture.findAuditEntries(patronRequest), hasItem(hasProperty("auditData",
				hasEntry(is("toRawStatus"), hasToString(containsString("frozen"))))));
	}

	@Test
	void aHoldPlacedAtTheLenderOnACopyWhoseStatusIsUnchangedIsRecorded() {
		// Arrange
		final var patronRequest = createPatronRequest(
			request -> request.status(PICKUP_TRANSIT));

		final var supplyingAgencyLocalItemId = generateNumericLocalIdAsString();

		final var supplierRequest = createSupplierRequest(patronRequest,
			request -> request
				.localItemId(supplyingAgencyLocalItemId)
				.localItemStatus("TRANSIT")
				.localHoldCount(0));

		sierraItemsAPIFixture.mockGetItemById(supplyingAgencyLocalItemId,
			SierraItem.builder()
				.id(supplyingAgencyLocalItemId)
				.statusCode("t")
				.holdCount(1)
				.build());

		// Act
		trackingFixture.trackRequest(patronRequest);

		// Assert
		assertThat(supplierRequestsFixture.findById(supplierRequest.getId()).getLocalHoldCount(), is(1));
		assertThat(patronRequestsFixture.findAuditEntries(patronRequest), hasItem(hasProperty("auditData",
			hasEntry(is("toLocalHoldCount"), is(1)))));
	}

	@Test
	void aFailedReadOfTheSupplierHoldKeepsItsStatusAndIsAuditedOncePerRun() {
		// Arrange
		final var patronRequest = createPatronRequest(
			request -> request.status(REQUEST_PLACED_AT_SUPPLYING_AGENCY));

		final var localRequestId = "11601";
		final var localItemId = "84356401";

		final var supplierRequest = createSupplierRequest(patronRequest,
			request -> request
				.localId(localRequestId)
				.localItemId(localItemId)
				.statusCode(PLACED)
				.localStatus("PLACED"));

		sierraItemsAPIFixture.mockGetItemById(localItemId, exampleSierraItem(localItemId));
		sierraPatronsAPIFixture.mockGetHoldById(localRequestId, response().withStatusCode(500));

		// Act - the lender fails twice
		trackingFixture.trackRequest(patronRequest);
		trackingFixture.trackRequest(patronRequest);

		// Assert
		final var failing = supplierRequestsFixture.findById(supplierRequest.getId());
		assertThat("A failed read is not a status", failing, hasLocalStatus("PLACED"));
		assertThat(failing.getLocalReadFailingSince(), is(notNullValue()));
		assertThat("One audit entry for the run, not one per poll",
			auditEntriesStartingWith(patronRequest, "Tracking : Supplier hold could not be read"), is(1L));

		// Act - the lender answers again
		sierraPatronsAPIFixture.mockGetHoldById(localRequestId, placedHold(localRequestId));
		trackingFixture.trackRequest(patronRequest);

		// Assert
		final var recovered = supplierRequestsFixture.findById(supplierRequest.getId());
		assertThat(recovered, hasLocalStatus("PLACED"));
		assertThat(recovered.getLocalReadFailingSince(), is(nullValue()));
		assertThat(auditEntriesStartingWith(patronRequest, "Tracking : Supplier hold read again"), is(1L));
	}

	@Test
	void aRequestWhoseSupplierHoldCannotBeReadIsPolledLessOften() {
		// Without a status timestamp the workflow fails before it schedules the next poll
		final var patronRequest = createPatronRequest(
			request -> request.status(REQUEST_PLACED_AT_SUPPLYING_AGENCY).currentStatusTimestamp(Instant.now()));

		final var localRequestId = "11602";
		final var localItemId = "84356402";

		createSupplierRequest(patronRequest,
			request -> request
				.localId(localRequestId)
				.localItemId(localItemId)
				.statusCode(PLACED)
				.localStatus("PLACED"));

		sierraItemsAPIFixture.mockGetItemById(localItemId, exampleSierraItem(localItemId));
		sierraPatronsAPIFixture.mockGetHoldById(localRequestId, response().withStatusCode(500));

		final var trackedAt = Instant.now();
		trackingFixture.trackRequest(patronRequest);

		// This status is normally polled again after a second
		assertThat(patronRequestsFixture.findById(patronRequest.getId()).getNextScheduledPoll()
			.isAfter(trackedAt.plus(Duration.ofMinutes(4))), is(true));
	}

	private long auditEntriesStartingWith(PatronRequest patronRequest, String message) {
		return patronRequestsFixture.findAuditEntries(patronRequest).stream()
			.filter(audit -> audit.getBriefDescription() != null
				&& audit.getBriefDescription().startsWith(message))
			.count();
	}

	private static SierraPatronHold placedHold(String localRequestId) {
		return SierraPatronHold.builder()
			.id("https://sandbox.iii.com/iii/sierra-api/v6/patrons/holds/" + localRequestId)
			.patron("https://sandbox.iii.com/iii/sierra-api/v6/patrons/6747241")
			.recordType("b")
			.record("https://sandbox.iii.com/iii/sierra-api/v6/items/4735431")
			.status(SierraCodeTuple.builder().code("0").build())
			.build();
	}

	@Test
	void trackingServiceShouldTrackMissingStateForMissingRequests() {
		log.debug("RUNNING trackingServiceShouldTrackMissingStateForMissingRequests"); // So we can find this test in the logs

		// Arrange
		final var borrowingAgencyLocalRequestId = "11463";
		final var borrowingAgencyLocalItemId = "1088431";

		final var patronRequest = createPatronRequest(
			request -> request
				.localRequestId(borrowingAgencyLocalRequestId)
				.localItemId(borrowingAgencyLocalItemId)
				// host LMS item status can not be on hold shelf
				.localItemStatus("")
				.localRequestStatus("PLACED")
				.status(REQUEST_PLACED_AT_BORROWING_AGENCY));

		final var supplyingAgencyLocalItemId = "1088432";

		createSupplierRequest(patronRequest,
			request -> request
				.localId("11987")
				.localItemId(supplyingAgencyLocalItemId)
				.localStatus(""));

		sierraPatronsAPIFixture.mockGetHoldByIdNotFound(borrowingAgencyLocalRequestId);
		sierraItemsAPIFixture.mockGetItemById(borrowingAgencyLocalItemId,
			exampleSierraItem(borrowingAgencyLocalItemId));

		// Not needed for the use case, only to remove errors in the logs from tracking
		sierraItemsAPIFixture.mockGetItemById(supplyingAgencyLocalItemId,
			exampleSierraItem(supplyingAgencyLocalItemId));

		// Act
		trackingFixture.trackRequest(patronRequest);

		// Assert

		// Workflow will propagate the request to an ultimate state of isFinalised, via isCanceled());
		patronRequestsFixture.awaitRequest(patronRequest.getId(), "localRequestStatus MISSING",
			request -> "MISSING".equals(request.getLocalRequestStatus()), Duration.ofSeconds(5));
	}

	@Test
	void manualUpdateResumesTrackingOfARequestParkedForTakingTooLong() {
		// Arrange
		final var borrowingAgencyLocalRequestId = "11464";
		final var borrowingAgencyLocalItemId = "1088531";

		final var patronRequest = createPatronRequest(
			request -> request
				.localRequestId(borrowingAgencyLocalRequestId)
				.localItemId(borrowingAgencyLocalItemId)
				.localItemStatus("")
				.localRequestStatus("PLACED")
				.status(REQUEST_PLACED_AT_BORROWING_AGENCY)
				// Comfortably past the 56 day default. A literal, not the configured threshold:
				// this test is about resuming a parked request, not about where the line sits.
				.currentStatusTimestamp(Instant.now().minus(Duration.ofDays(60)))
				.isTooLong(true));

		sierraPatronsAPIFixture.mockGetHoldByIdNotFound(borrowingAgencyLocalRequestId);
		sierraItemsAPIFixture.mockGetItemById(borrowingAgencyLocalItemId,
			exampleSierraItem(borrowingAgencyLocalItemId));

		// Act
		trackingFixture.trackRequest(patronRequest);

		// Assert: the poll reached the host LMS, which a parked request never did
		patronRequestsFixture.awaitRequest(patronRequest.getId(), "localRequestStatus MISSING",
			request -> "MISSING".equals(request.getLocalRequestStatus()), Duration.ofSeconds(5));

		final var tracked = getPatronRequest(patronRequest.getId());

		assertThat("Should no longer be parked", tracked.getIsTooLong(), is(false));
		assertThat("Should record when tracking resumed", tracked.getTrackingResumedAt(),
			is(notNullValue()));
	}

	@Test
	void shouldKeepTheTrackingRecordedWhenTheVirtualItemStatusIsUnchanged() {
		// Arrange
		final var borrowingAgencyLocalItemId = "1088631";

		final var patronRequest = createPatronRequest(
			request -> request
				.localItemId(borrowingAgencyLocalItemId)
				.localItemStatus("")
				.status(REQUEST_PLACED_AT_BORROWING_AGENCY));

		sierraItemsAPIFixture.mockGetItemById(borrowingAgencyLocalItemId,
			exampleSierraItem(borrowingAgencyLocalItemId));

		trackingFixture.trackRequest(patronRequest);

		final var afterStatusChange = getPatronRequest(patronRequest.getId());

		// Act
		trackingFixture.trackRequest(patronRequest);

		// Assert
		final var afterUnchangedRead = getPatronRequest(patronRequest.getId());

		assertThat("Status should be unchanged by the second poll",
			afterUnchangedRead.getLocalItemStatus(), is(afterStatusChange.getLocalItemStatus()));
		assertThat("Unchanged read should count as a repeat",
			afterUnchangedRead.getLocalItemStatusRepeat(), is(1L));
		assertThat("Unchanged read should advance the last check",
			afterUnchangedRead.getLocalItemLastCheckTimestamp().isAfter(
				afterStatusChange.getLocalItemLastCheckTimestamp()), is(true));
	}

	private void defineHostLms(String hostLmsCode, String baseUrl, MockServerClient mockServerClient) {
		final String TOKEN = "test-token";
		final String KEY = "patron-request-tracking-tests-key";
		final String SECRET = "patron-request-tracking-tests-secret";

		SierraTestUtils.mockFor(mockServerClient, baseUrl)
			.setValidCredentials(KEY, SECRET, TOKEN, 3600);

		hostLmsFixture.createSierraHostLms(hostLmsCode, KEY, SECRET, baseUrl, "item");
	}

	private PatronRequest createPatronRequest(
		Consumer<PatronRequest.PatronRequestBuilder> additionalAttributes) {

		// Arrange
		final var patron = patronFixture.savePatron("homeLibraryCode");

		final var builder = PatronRequest.builder()
			.id(randomUUID())
			.patronHostlmsCode(BORROWING_HOST_LMS_CODE)
			.patron(patron);

		additionalAttributes.accept(builder);

		return patronRequestsFixture.savePatronRequest(builder.build());
	}

	private SupplierRequest createSupplierRequest(
		PatronRequest patronRequest,
		Consumer<SupplierRequest.SupplierRequestBuilder> additionalAttributes) {

		final var builder = SupplierRequest.builder()
			.id(randomUUID())
			.patronRequest(patronRequest)
			.hostLmsCode(SUPPLYING_HOST_LMS_CODE);

		additionalAttributes.accept(builder);

		return supplierRequestsFixture.saveSupplierRequest(builder.build());
	}

	private PatronRequest getPatronRequest(UUID patronRequestId) {
		return patronRequestsFixture.findById(patronRequestId);
	}

	private static SierraItem exampleSierraItem(String id) {
		return SierraItem.builder()
			.id(id)
			.statusCode("-")
			.build();
	}

	@Test
	void aTitleHoldAtALenderThatCountsTitleHoldsStopsTheBorrowerRenewing() {
		final var itemId = sierraItemsAPIFixture.generateLocalItemId();
		final var bibId = "title-bib-" + itemId;

		sierraItemsAPIFixture.mockGetItemOnLoanWithNoItemHolds(itemId, bibId);
		sierraBibsAPIFixture.mockGetBibHoldCount(bibId, 1);

		final var patronRequest = loanWithAHoldLastSeenAt(TITLE_HOLDS_LENDER, itemId);

		singleValueFrom(patronRequestWorkflowService.progressAll(patronRequest));

		assertThat(patronRequestsFixture.findById(patronRequest.getId()).getRenewalStatus(), is(DISALLOWED));

		assertThat(patronRequestsFixture.findAuditEntries(patronRequest), hasItem(allOf(
			briefDescriptionContains("Hold confirmed at owning Library"),
			hasAuditDataProperty("holdCount", 1),
			hasAuditDataProperty("titleHoldCount", 1),
			hasAuditDataProperty("renewal-blocking-holds", "title"))));
	}

	@Test
	void aTitleHoldAtALenderThatCountsItemHoldsOnlyLetsTheBorrowerRenew() {
		final var itemId = sierraItemsAPIFixture.generateLocalItemId();
		final var bibId = "item-bib-" + itemId;

		sierraItemsAPIFixture.mockGetItemOnLoanWithNoItemHolds(itemId, bibId);
		sierraBibsAPIFixture.mockGetBibHoldCount(bibId, 1);

		final var patronRequest = loanWithAHoldLastSeenAt(ITEM_HOLDS_LENDER, itemId);

		singleValueFrom(patronRequestWorkflowService.progressAll(patronRequest));

		assertThat(patronRequestsFixture.findById(patronRequest.getId()).getRenewalStatus(), is(ALLOWED));

		sierraBibsAPIFixture.verifyGetBibNeverMade(bibId);
	}

	@Test
	void aTitleCountSierraCannotReadDoesNotStopTrackingOfTheLoan() {
		final var itemId = sierraItemsAPIFixture.generateLocalItemId();
		final var bibId = "unread-bib-" + itemId;

		sierraItemsAPIFixture.mockGetItemById(itemId, SierraItem.builder()
			.id(itemId)
			.barcode("lent-" + itemId)
			.statusCode("-")
			.dueDate(Instant.now().plus(14, DAYS))
			.holdCount(1)
			.bibId(bibId)
			.build());
		sierraBibsAPIFixture.mockGetBibHoldCountServerError(bibId);

		final var patronRequest = loanTrackedAt(TITLE_HOLDS_LENDER, itemId);

		trackingFixture.trackRequest(patronRequest);

		assertThat("Tracking records the hold on the lent copy",
			supplierRequestsFixture.findFor(patronRequest).getLocalHoldCount(), is(1));

		patronRequestsFixture.awaitRequest(patronRequest.getId(), "renewals blocked by the hold on the copy",
			request -> DISALLOWED.equals(request.getRenewalStatus()), Duration.ofSeconds(5));
	}

	// The count tracking last recorded: a hold it saw, which the transition checks again before blocking
	private PatronRequest loanWithAHoldLastSeenAt(String lenderCode, String itemId) {
		final var patron = patronFixture.definePatron(randomUUID().toString(),
			"home-library", borrowingHostLms, borrowingAgency);

		final var patronRequest = patronRequestsFixture.savePatronRequest(PatronRequest.builder()
			.id(randomUUID())
			.patron(patron)
			.requestingIdentity(patron.getPatronIdentities().get(0))
			.status(LOANED)
			.currentStatusTimestamp(Instant.now())
			.renewalStatus(ALLOWED)
			.patronHostlmsCode(borrowingHostLms.getCode())
			.localItemId("virtual-" + itemId)
			.build());

		supplierRequestsFixture.saveSupplierRequest(SupplierRequest.builder()
			.id(randomUUID())
			.patronRequest(patronRequest)
			.localId(randomUUID().toString())
			.localItemId(itemId)
			.localHoldCount(1)
			.hostLmsCode(lenderCode)
			.build());

		return patronRequest;
	}

	// Tracking last saw the copy on loan with no holds; no supplier hold is left to read
	private PatronRequest loanTrackedAt(String lenderCode, String itemId) {
		final var patron = patronFixture.definePatron(randomUUID().toString(),
			"home-library", borrowingHostLms, borrowingAgency);

		final var patronRequest = patronRequestsFixture.savePatronRequest(PatronRequest.builder()
			.id(randomUUID())
			.patron(patron)
			.requestingIdentity(patron.getPatronIdentities().get(0))
			.status(LOANED)
			.currentStatusTimestamp(Instant.now())
			.renewalStatus(ALLOWED)
			.patronHostlmsCode(borrowingHostLms.getCode())
			.localItemId("virtual-" + itemId)
			.build());

		supplierRequestsFixture.saveSupplierRequest(SupplierRequest.builder()
			.id(randomUUID())
			.patronRequest(patronRequest)
			.localItemId(itemId)
			.localItemStatus("LOANED")
			.localHoldCount(0)
			.hostLmsCode(lenderCode)
			.build());

		return patronRequest;
	}

	private static Map<String, Object> lenderConfig(String renewalBlockingHolds) {
		final Map<String, Object> config = new HashMap<>();
		config.put("key", TITLE_HOLDS_KEY);
		config.put("secret", TITLE_HOLDS_SECRET);
		config.put("base-url", TITLE_HOLDS_BASE_URL);
		config.put(SierraLmsClient.RENEWAL_BLOCKING_HOLDS, renewalBlockingHolds);

		return config;
	}
}
