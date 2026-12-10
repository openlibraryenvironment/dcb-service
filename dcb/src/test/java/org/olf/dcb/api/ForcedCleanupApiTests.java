package org.olf.dcb.api;

import static java.util.UUID.randomUUID;
import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.allOf;
import static org.hamcrest.Matchers.contains;
import static org.hamcrest.Matchers.containsInAnyOrder;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.hasItem;
import static org.hamcrest.Matchers.is;
import static org.hamcrest.Matchers.not;
import static org.hamcrest.Matchers.startsWith;
import static org.junit.jupiter.api.TestInstance.Lifecycle.PER_CLASS;
import static org.olf.dcb.core.model.WorkflowConstants.STANDARD_WORKFLOW;
import static org.olf.dcb.security.RoleNames.ADMINISTRATOR;
import static org.olf.dcb.test.PublisherUtils.singleValueFrom;

import java.io.IOException;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.UnaryOperator;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.mockserver.client.MockServerClient;
import org.olf.dcb.core.interaction.sierra.SierraApiFixtureProvider;
import org.olf.dcb.core.interaction.sierra.SierraBibsAPIFixture;
import org.olf.dcb.core.interaction.sierra.SierraItem;
import org.olf.dcb.core.interaction.sierra.SierraItemsAPIFixture;
import org.olf.dcb.core.interaction.sierra.SierraPatronsAPIFixture;
import org.olf.dcb.core.model.DataHostLms;
import org.olf.dcb.core.model.InactiveSupplierRequest;
import org.olf.dcb.core.model.PatronIdentity;
import org.olf.dcb.core.model.PatronRequest;
import org.olf.dcb.core.model.PatronRequest.Status;
import org.olf.dcb.core.model.PatronRequestAudit;
import org.olf.dcb.core.model.SupplierRequest;
import org.olf.dcb.request.workflow.PatronRequestWorkflowService;
import org.olf.dcb.security.TestStaticTokenValidator;
import org.olf.dcb.test.AgencyFixture;
import org.olf.dcb.test.HostLmsFixture;
import org.olf.dcb.test.InactiveSupplierRequestsFixture;
import org.olf.dcb.test.LocationFixture;
import org.olf.dcb.test.PatronFixture;
import org.olf.dcb.test.PatronRequestsFixture;
import org.olf.dcb.test.SupplierRequestsFixture;

import io.micronaut.core.annotation.Nullable;
import io.micronaut.http.HttpRequest;
import io.micronaut.http.HttpStatus;
import io.micronaut.http.client.HttpClient;
import io.micronaut.http.client.annotation.Client;
import io.micronaut.json.JsonMapper;
import io.micronaut.serde.annotation.Serdeable;
import jakarta.inject.Inject;
import services.k_int.interaction.sierra.SierraTestUtils;
import services.k_int.interaction.sierra.holds.SierraPatronHold;
import services.k_int.test.mockserver.MockServerMicronautTest;

@MockServerMicronautTest
@TestInstance(PER_CLASS)
class ForcedCleanupApiTests {
	private static final String TOKEN = "forced-cleanup-staff-token";
	private static final String BORROWING_HOST_LMS_CODE = "forced-cleanup-borrowing";
	private static final String SUPPLYING_HOST_LMS_CODE = "forced-cleanup-supplying";
	private static final String BASE_URL = "https://forced-cleanup-tests.com";
	private static final String UNKNOWN_HOST_LMS_CODE = "forced-cleanup-no-such-system";
	private static final UUID PICKUP_LOCATION_ID = UUID.fromString("0c5f0d61-3b7e-4f0a-9d55-6a1f3e0c2b17");

	@Inject
	@Client("/")
	private HttpClient client;
	@Inject
	private JsonMapper jsonMapper;
	@Inject
	private SierraApiFixtureProvider sierraApiFixtureProvider;
	@Inject
	private HostLmsFixture hostLmsFixture;
	@Inject
	private PatronFixture patronFixture;
	@Inject
	private PatronRequestsFixture patronRequestsFixture;
	@Inject
	private SupplierRequestsFixture supplierRequestsFixture;
	@Inject
	private PatronRequestWorkflowService patronRequestWorkflowService;
	@Inject
	private InactiveSupplierRequestsFixture inactiveSupplierRequestsFixture;
	@Inject
	private AgencyFixture agencyFixture;
	@Inject
	private LocationFixture locationFixture;

	private SierraPatronsAPIFixture sierraPatronsAPIFixture;
	private SierraItemsAPIFixture sierraItemsAPIFixture;
	private SierraBibsAPIFixture sierraBibsAPIFixture;
	private DataHostLms borrowingHostLms;

	@BeforeAll
	void beforeAll(MockServerClient mockServerClient) {
		SierraTestUtils.mockFor(mockServerClient, BASE_URL)
			.setValidCredentials("forced-cleanup-key", "forced-cleanup-secret", "forced-cleanup-sierra-token", 3600);

		locationFixture.deleteAll();
		agencyFixture.deleteAll();
		hostLmsFixture.deleteAll();
		borrowingHostLms = hostLmsFixture.createSierraHostLms(BORROWING_HOST_LMS_CODE, "forced-cleanup-key",
			"forced-cleanup-secret", BASE_URL, "title");
		final var pickupHostLms = hostLmsFixture.createSierraHostLms(SUPPLYING_HOST_LMS_CODE, "forced-cleanup-key",
			"forced-cleanup-secret", BASE_URL, "title");

		locationFixture.createPickupLocation(PICKUP_LOCATION_ID, "Forced Cleanup Pickup", "FCPU",
			agencyFixture.defineAgency("forced-cleanup-pickup", "Forced Cleanup Pickup Agency", pickupHostLms));

		sierraPatronsAPIFixture = sierraApiFixtureProvider.patrons(mockServerClient, null);
		sierraItemsAPIFixture = sierraApiFixtureProvider.items(mockServerClient, null);
		sierraBibsAPIFixture = sierraApiFixtureProvider.bibs(mockServerClient, null);

		TestStaticTokenValidator.add(TOKEN, "consortium-staff", List.of(ADMINISTRATOR));
	}

	@BeforeEach
	void beforeEach() {
		inactiveSupplierRequestsFixture.deleteAll();
		supplierRequestsFixture.deleteAll();
		patronRequestsFixture.deleteAll();
		patronFixture.deleteAllPatrons();
	}

	@AfterAll
	void afterAll() {
		TestStaticTokenValidator.invalidateToken(TOKEN);
		inactiveSupplierRequestsFixture.deleteAll();
		supplierRequestsFixture.deleteAll();
		patronRequestsFixture.deleteAll();
		patronFixture.deleteAllPatrons();
		locationFixture.deleteAll();
		agencyFixture.deleteAll();
		hostLmsFixture.deleteAll();
	}

	@Test
	void staffSeeWhyTheItemWasNotDeletedNextToWhyTheHoldWasNot() {
		final var request = erroredRequest("4001", "CONFIRMED", "5001", "6001");

		sierraPatronsAPIFixture.mockGetHoldById("4001", SierraPatronHold.builder().id("4001").build());
		sierraPatronsAPIFixture.mockDeleteHoldError("4001");
		sierraItemsAPIFixture.mockGetItemById("5001", itemWithAHold("5001"));
		sierraItemsAPIFixture.mockDeleteItemRefusedBecauseOnHold("5001");
		sierraBibsAPIFixture.mockDeleteBib("6001");

		forceCleanup(request);

		final var holdEntry = auditEntryStartingWith(request, "Delete borrower hold : Failed");
		assertThat(holdEntry, allOf(
			containsString("%s did not delete hold 4001".formatted(BORROWING_HOST_LMS_CODE)),
			containsString("The system's error is recorded in the request's audit."),
			// Sierra's own response stays in the entry's data, not in the words staff read
			not(containsString("Unexpected response from: DELETE"))));

		final var itemEntry = auditEntryStartingWith(request, "Delete virtual item : Failed");
		assertThat(itemEntry, allOf(
			containsString("did not delete item 5001 because a hold is still on it"),
			containsString("Earlier in this cleanup the hold delete failed: %s did not delete hold 4001"
				.formatted(BORROWING_HOST_LMS_CODE))));

		sierraBibsAPIFixture.verifyDeleteBibRequestMade("6001");
	}

	@Test
	void staffSeeThatTheHoldWasNotDeletedBecauseDcbDidNotKnowItsStatus() {
		final var request = erroredRequest("4002", null, "5002", "6002");

		sierraItemsAPIFixture.mockGetItemById("5002", itemWithAHold("5002"));
		sierraItemsAPIFixture.mockDeleteItemRefusedBecauseOnHold("5002");
		sierraBibsAPIFixture.mockDeleteBib("6002");

		forceCleanup(request);

		assertThat(auditEntryStartingWith(request, "Delete borrower hold : Skipped"),
			is(("Delete borrower hold : Skipped - DCB did not know the status of hold 4002 at %s, "
				+ "so did not try to delete it").formatted(BORROWING_HOST_LMS_CODE)));

		assertThat(auditEntryStartingWith(request, "Delete virtual item : Failed"),
			containsString("Earlier in this cleanup the hold delete was skipped: DCB did not know the status of hold 4002"));

		sierraPatronsAPIFixture.verifyNoDeleteHoldRequestMade("4002");
	}

	@Test
	void forceCleanupAnswersWithWhatEachDeleteDid() {
		final var request = erroredRequest("4003", "CONFIRMED", "5003", "6003");

		sierraPatronsAPIFixture.mockGetHoldById("4003", SierraPatronHold.builder().id("4003").build());
		sierraPatronsAPIFixture.mockDeleteHoldError("4003");
		sierraItemsAPIFixture.mockGetItemById("5003", itemWithAHold("5003"));
		sierraItemsAPIFixture.mockDeleteItemRefusedBecauseOnHold("5003");
		sierraBibsAPIFixture.mockDeleteBib("6003");

		final var steps = cleanupResponse(forceCleanup(request)).steps();

		assertThat(steps.stream().map(step -> List.of(step.agency(), step.step(), step.outcome(),
				step.hostLmsCode(), step.localId())).toList(),
			contains(
				List.of("BORROWING", "HOLD", "FAILED", BORROWING_HOST_LMS_CODE, "4003"),
				List.of("BORROWING", "ITEM", "FAILED", BORROWING_HOST_LMS_CODE, "5003"),
				List.of("BORROWING", "BIB", "SUCCEEDED", BORROWING_HOST_LMS_CODE, "6003")));

		assertThat(steps.get(0).message(),
			startsWith("%s did not delete hold 4003".formatted(BORROWING_HOST_LMS_CODE)));
		assertThat(steps.get(1).message(),
			containsString("Earlier in this cleanup the hold delete failed"));
		assertThat(steps.get(2).message(), is("Deleted bib 6003 at %s".formatted(BORROWING_HOST_LMS_CODE)));
	}

	@Test
	void forceCleanupStillAnswersWithTheRequestsId() {
		final var request = erroredRequest("4004", null, null, null);

		assertThat(cleanupResponse(forceCleanup(request)).id(), is(request.getId().toString()));
		assertThat(patronRequestsFixture.findById(request.getId()).getStatus(), is(Status.FINALISED));
	}

	@Test
	void cleanupOfARequestThatNeverPlacedAnythingIsCompleteAndSaysTheRequestIsFinalised() {
		final var request = erroredRequest(null, null, null, null);

		final var response = cleanupResponse(forceCleanup(request));

		assertThat(response.status(), is("FINALISED"));
		assertThat(response.complete(), is(true));
		assertThat(reasons(response), contains(
			List.of("BORROWING", "HOLD", "SKIPPED", "NO_RECORD"),
			List.of("BORROWING", "ITEM", "SKIPPED", "NO_RECORD"),
			List.of("BORROWING", "BIB", "SKIPPED", "NO_RECORD")));
	}

	@Test
	void anItemSierraKeepsBecauseAHoldIsOnItIsReportedAsOnHold() {
		final var request = erroredRequest("4005", "CONFIRMED", "5005", "6005");

		sierraPatronsAPIFixture.mockGetHoldById("4005", SierraPatronHold.builder().id("4005").build());
		sierraPatronsAPIFixture.mockDeleteHold("4005");
		sierraItemsAPIFixture.mockGetItemById("5005", itemWithAHold("5005"));
		sierraItemsAPIFixture.mockDeleteItemRefusedBecauseOnHold("5005");
		sierraBibsAPIFixture.mockDeleteBib("6005");

		final var response = cleanupResponse(forceCleanup(request));

		assertThat(reasons(response), contains(
			List.of("BORROWING", "HOLD", "SUCCEEDED", "DELETED"),
			List.of("BORROWING", "ITEM", "FAILED", "ON_HOLD"),
			List.of("BORROWING", "BIB", "SUCCEEDED", "DELETED")));
		assertThat(response.complete(), is(false));
	}

	@Test
	void aBibSierraFailsToDeleteWithAServerErrorIsReportedAsRefused() {
		final var request = erroredRequest("4006", "CONFIRMED", "5006", "6006");

		sierraPatronsAPIFixture.mockGetHoldById("4006", SierraPatronHold.builder().id("4006").build());
		sierraPatronsAPIFixture.mockDeleteHold("4006");
		sierraItemsAPIFixture.mockGetItemById("5006", itemWithAHold("5006"));
		sierraItemsAPIFixture.mockDeleteItem("5006");
		sierraBibsAPIFixture.mockDeleteBibServerError("6006");

		final var response = cleanupResponse(forceCleanup(request));

		assertThat(reasons(response), contains(
			List.of("BORROWING", "HOLD", "SUCCEEDED", "DELETED"),
			List.of("BORROWING", "ITEM", "SUCCEEDED", "DELETED"),
			List.of("BORROWING", "BIB", "FAILED", "REFUSED")));
		assertThat(response.complete(), is(false));
		assertThat(response.status(), is("FINALISED"));
	}

	@Test
	void aHoldSkippedBecauseDcbDidNotKnowItsStatusLeavesCleanupIncomplete() {
		final var request = erroredRequest("4007", null, "5007", "6007");

		sierraItemsAPIFixture.mockGetItemById("5007", itemWithAHold("5007"));
		sierraItemsAPIFixture.mockDeleteItem("5007");
		sierraBibsAPIFixture.mockDeleteBib("6007");

		final var response = cleanupResponse(forceCleanup(request));

		assertThat(reasons(response), contains(
			List.of("BORROWING", "HOLD", "SKIPPED", "STATUS_UNKNOWN"),
			List.of("BORROWING", "ITEM", "SUCCEEDED", "DELETED"),
			List.of("BORROWING", "BIB", "SUCCEEDED", "DELETED")));
		assertThat(response.complete(), is(false));
	}

	@Test
	void cleanupIsCompleteWhenTheLendersHoldAndEveryVirtualRecordAreDeleted() {
		final var request = erroredRequest("4008", "CONFIRMED", "5008", "6008");
		supplierRequest(request, "7008");

		sierraPatronsAPIFixture.mockGetHoldById("7008", SierraPatronHold.builder().id("7008").build());
		sierraPatronsAPIFixture.mockDeleteHold("7008");
		sierraPatronsAPIFixture.mockGetHoldById("4008", SierraPatronHold.builder().id("4008").build());
		sierraPatronsAPIFixture.mockDeleteHold("4008");
		sierraItemsAPIFixture.mockGetItemById("5008", itemWithAHold("5008"));
		sierraItemsAPIFixture.mockDeleteItem("5008");
		sierraBibsAPIFixture.mockDeleteBib("6008");

		final var response = cleanupResponse(forceCleanup(request));

		assertThat(reasons(response), contains(
			List.of("SUPPLYING", "HOLD", "SUCCEEDED", "DELETED"),
			List.of("BORROWING", "HOLD", "SUCCEEDED", "DELETED"),
			List.of("BORROWING", "ITEM", "SUCCEEDED", "DELETED"),
			List.of("BORROWING", "BIB", "SUCCEEDED", "DELETED")));
		assertThat(response.steps().get(0).hostLmsCode(), is(SUPPLYING_HOST_LMS_CODE));
		assertThat(response.steps().get(0).localId(), is("7008"));
		assertThat(response.complete(), is(true));
		assertThat(response.status(), is("FINALISED"));

		sierraPatronsAPIFixture.verifyDeleteHoldRequestMade("7008");
	}

	@Test
	void aLendersHoldItsSystemWouldNotDeleteIsReportedAndCleanupCarriesOn() {
		final var request = erroredRequest("4009", "CONFIRMED", "5009", "6009");
		supplierRequest(request, "7009");

		sierraPatronsAPIFixture.mockGetHoldById("7009", SierraPatronHold.builder().id("7009").build());
		sierraPatronsAPIFixture.mockDeleteHoldError("7009");
		sierraPatronsAPIFixture.mockGetHoldById("4009", SierraPatronHold.builder().id("4009").build());
		sierraPatronsAPIFixture.mockDeleteHold("4009");
		sierraItemsAPIFixture.mockGetItemById("5009", itemWithAHold("5009"));
		sierraItemsAPIFixture.mockDeleteItem("5009");
		sierraBibsAPIFixture.mockDeleteBib("6009");

		final var response = cleanupResponse(forceCleanup(request));

		assertThat(reasons(response), contains(
			List.of("SUPPLYING", "HOLD", "FAILED", "REFUSED"),
			List.of("BORROWING", "HOLD", "SUCCEEDED", "DELETED"),
			List.of("BORROWING", "ITEM", "SUCCEEDED", "DELETED"),
			List.of("BORROWING", "BIB", "SUCCEEDED", "DELETED")));
		// Borrowing library staff read this step: the lender's own error text, which names its
		// server, stays in the audit and out of the message
		assertThat(response.steps().get(0).message(),
			is("%s did not delete hold 7009. The system's error is recorded in the request's audit."
				.formatted(SUPPLYING_HOST_LMS_CODE)));
		assertThat(response.complete(), is(false));
	}

	@Test
	void staffCleanupFinalisesARequestWhoseBorrowingLibraryDcbHasNoClientFor() {
		final var request = savedRequest(Status.ERROR, UNKNOWN_HOST_LMS_CODE, "4010", "CONFIRMED", "5010", "6010");

		final var response = cleanupResponse(forceCleanup(request));

		assertThat(response.status(), is("FINALISED"));
		assertThat(response.complete(), is(false));
		assertThat(reasons(response), contains(
			List.of("BORROWING", "HOLD", "SKIPPED", "CHECK_FAILED"),
			List.of("BORROWING", "ITEM", "SKIPPED", "CHECK_FAILED"),
			List.of("BORROWING", "BIB", "SKIPPED", "CHECK_FAILED")));
		assertThat(auditEntryStartingWith(request, "Delete virtual bib : Skipped"),
			containsString("No Host LMS found for code: " + UNKNOWN_HOST_LMS_CODE));
	}

	@Test
	void automaticCleanupFinalisesARequestWhoseBorrowingLibraryDcbHasNoClientFor() {
		final var request = savedRequest(Status.COMPLETED, UNKNOWN_HOST_LMS_CODE, "4011", "CONFIRMED", "5011", "6011");

		automaticCleanup(request);

		assertThat(patronRequestsFixture.findById(request.getId()).getStatus(), is(Status.FINALISED));
		assertThat(auditEntryStartingWith(request, "Delete borrower hold : Skipped"),
			containsString("No Host LMS found for code: " + UNKNOWN_HOST_LMS_CODE));
	}

	@Test
	void cleanupCancelsTheHoldAtALenderTheRequestMovedAwayFromAsWellAsTheCurrentOne() {
		final var request = erroredRequest(null, null, null, null);
		supplierRequest(request, "7013");
		earlierLenderHold(request, SUPPLYING_HOST_LMS_CODE, "7012", "PLACED");

		sierraPatronsAPIFixture.mockGetHoldById("7012", SierraPatronHold.builder().id("7012").build());
		sierraPatronsAPIFixture.mockDeleteHold("7012");
		sierraPatronsAPIFixture.mockGetHoldById("7013", SierraPatronHold.builder().id("7013").build());
		sierraPatronsAPIFixture.mockDeleteHold("7013");

		final var response = cleanupResponse(forceCleanup(request));

		assertThat(response.lenderHolds().count(), is(2));
		assertThat(lenderHolds(response), contains(
			List.of(SUPPLYING_HOST_LMS_CODE, "7013", "SUCCEEDED", "DELETED"),
			List.of(SUPPLYING_HOST_LMS_CODE, "7012", "SUCCEEDED", "DELETED")));
		assertThat(response.complete(), is(true));

		sierraPatronsAPIFixture.verifyDeleteHoldRequestMade("7012");
		sierraPatronsAPIFixture.verifyDeleteHoldRequestMade("7013");
	}

	@Test
	void oneLenderRefusingDoesNotStopCleanupAtTheOtherLenderOrTheBorrowingLibrary() {
		final var request = erroredRequest("4014", "CONFIRMED", null, "6014");
		supplierRequest(request, "7014");
		earlierLenderHold(request, SUPPLYING_HOST_LMS_CODE, "7015", "PLACED");

		sierraPatronsAPIFixture.mockGetHoldById("7014", SierraPatronHold.builder().id("7014").build());
		sierraPatronsAPIFixture.mockDeleteHoldServerError("7014");
		sierraPatronsAPIFixture.mockGetHoldById("7015", SierraPatronHold.builder().id("7015").build());
		sierraPatronsAPIFixture.mockDeleteHold("7015");
		sierraPatronsAPIFixture.mockGetHoldById("4014", SierraPatronHold.builder().id("4014").build());
		sierraPatronsAPIFixture.mockDeleteHold("4014");
		sierraBibsAPIFixture.mockDeleteBib("6014");

		final var response = cleanupResponse(forceCleanup(request));

		assertThat(reasons(response), contains(
			List.of("SUPPLYING", "HOLD", "FAILED", "REFUSED"),
			List.of("SUPPLYING", "HOLD", "SUCCEEDED", "DELETED"),
			List.of("BORROWING", "HOLD", "SUCCEEDED", "DELETED"),
			List.of("BORROWING", "ITEM", "SKIPPED", "NO_RECORD"),
			List.of("BORROWING", "BIB", "SUCCEEDED", "DELETED")));
		assertThat(lenderHolds(response), contains(
			List.of(SUPPLYING_HOST_LMS_CODE, "7014", "FAILED", "REFUSED"),
			List.of(SUPPLYING_HOST_LMS_CODE, "7015", "SUCCEEDED", "DELETED")));
		assertThat(response.complete(), is(false));
		assertThat(response.status(), is("FINALISED"));
		assertThat(auditEntryStartingWith(request, "Delete supplier hold : Failed"),
			startsWith("Delete supplier hold : Failed - %s did not delete hold 7014".formatted(SUPPLYING_HOST_LMS_CODE)));
	}

	@Test
	void aLendersHoldDcbLastFoundCancelledIsSkippedButOneLastFoundMissingIsDeletedAgain() {
		final var request = erroredRequest(null, null, null, null);
		pausedSupplierRequest(request, "7016", "CANCELLED");
		earlierLenderHold(request, SUPPLYING_HOST_LMS_CODE, "7017", "MISSING");
		sierraPatronsAPIFixture.mockGetHoldByIdNotFound("7017");
		sierraPatronsAPIFixture.mockDeleteHoldAlreadyDeleted("7017");

		final var response = cleanupResponse(forceCleanup(request));

		assertThat(response.lenderHolds().count(), is(2));
		assertThat(lenderHolds(response), containsInAnyOrder(
			List.of(SUPPLYING_HOST_LMS_CODE, "7016", "SKIPPED", "NOT_THERE"),
			List.of(SUPPLYING_HOST_LMS_CODE, "7017", "SUCCEEDED", "DELETED")));
		assertThat(response.complete(), is(true));
		assertThat(auditEntryStartingWith(request, "Delete supplier hold : Skipped - DCB last found hold 7016"),
			is("Delete supplier hold : Skipped - DCB last found hold 7016 cancelled at %s, so did not try to delete it"
				.formatted(SUPPLYING_HOST_LMS_CODE)));

		sierraPatronsAPIFixture.verifyNoGetHoldRequestMade("7016");
		sierraPatronsAPIFixture.verifyNoDeleteHoldRequestMade("7016");
		sierraPatronsAPIFixture.verifyDeleteHoldRequestMade("7017");
	}

	@Test
	void aPickupHoldDcbHasNoIdForIsSkippedWithoutAskingThePickupLibrary() {
		final var request = savedRequest(Status.ERROR, BORROWING_HOST_LMS_CODE, null, null, null, null,
			pickup -> pickup
				.pickupLocationCode(PICKUP_LOCATION_ID.toString())
				.pickupItemId("8018")
				.pickupBibId("8019"));

		sierraItemsAPIFixture.mockGetItemById("8018", itemWithAHold("8018"));
		sierraItemsAPIFixture.mockDeleteItem("8018");
		sierraBibsAPIFixture.mockDeleteBib("8019");

		final var response = cleanupResponse(forceCleanup(request));

		assertThat(reasons(response), hasItem(List.of("PICKUP", "HOLD", "SKIPPED", "NO_RECORD")));
		assertThat(reasons(response), hasItem(List.of("PICKUP", "ITEM", "SUCCEEDED", "DELETED")));
		assertThat(reasons(response), hasItem(List.of("PICKUP", "BIB", "SUCCEEDED", "DELETED")));

		sierraPatronsAPIFixture.verifyNoGetHoldRequestMade("null");
		sierraPatronsAPIFixture.verifyNoDeleteHoldRequestMade("null");
	}

	@ParameterizedTest
	@EnumSource(LenderFailure.class)
	void staffCleanupFinalisesTheRequestAndAuditsALenderHoldItCouldNotDelete(LenderFailure failure) {
		final var request = erroredRequest(null, null, null, null);
		failingLenderHold(request, failure, 1);

		final var response = cleanupResponse(forceCleanup(request));

		assertThat(response.status(), is("FINALISED"));
		assertThat(response.complete(), is(false));
		assertThat(lenderHolds(response), contains(
			List.of(failure.hostLmsCode, failure.failingHold(1), failure.outcome, failure.reason),
			List.of(SUPPLYING_HOST_LMS_CODE, failure.earlierHold(1), "SUCCEEDED", "DELETED")));
		assertThat(auditEntryStartingWith(request, failure.auditPrefix), containsString(failure.detail));
	}

	@ParameterizedTest
	@EnumSource(LenderFailure.class)
	void automaticCleanupFinalisesTheRequestAndAuditsALenderHoldItCouldNotDelete(LenderFailure failure) {
		final var request = savedRequest(Status.COMPLETED, BORROWING_HOST_LMS_CODE, null, null, null, null);
		failingLenderHold(request, failure, 2);

		automaticCleanup(request);

		assertThat(patronRequestsFixture.findById(request.getId()).getStatus(), is(Status.FINALISED));
		assertThat(auditEntryStartingWith(request, failure.auditPrefix), containsString(failure.detail));
		sierraPatronsAPIFixture.verifyDeleteHoldRequestMade(failure.earlierHold(2));
	}

	// The active lender's hold fails; an earlier lender's hold is deleted after it
	private void failingLenderHold(PatronRequest request, LenderFailure failure, int run) {
		final var failingHold = failure.failingHold(run);
		final var earlierHold = failure.earlierHold(run);

		supplierRequest(request, failure.hostLmsCode, failingHold, "PLACED", true);
		earlierLenderHold(request, SUPPLYING_HOST_LMS_CODE, earlierHold, "PLACED");

		sierraPatronsAPIFixture.mockGetHoldById(earlierHold, SierraPatronHold.builder().id(earlierHold).build());
		sierraPatronsAPIFixture.mockDeleteHold(earlierHold);

		if (failure == LenderFailure.LIBRARY_SYSTEM_ERROR) {
			sierraPatronsAPIFixture.mockGetHoldById(failingHold, SierraPatronHold.builder().id(failingHold).build());
			sierraPatronsAPIFixture.mockDeleteHoldServerError(failingHold);
		}
	}

	enum LenderFailure {
		// Sierra hold ids are numbers, so the adapter fails before it asks Sierra anything
		ADAPTER_ERROR("adapter-", SUPPLYING_HOST_LMS_CODE, "SKIPPED", "CHECK_FAILED",
			"Delete supplier hold : Skipped", "Cannot convert localRequestId"),
		LIBRARY_SYSTEM_ERROR("702", SUPPLYING_HOST_LMS_CODE, "FAILED", "REFUSED",
			"Delete supplier hold : Failed", "did not delete hold 702"),
		NO_CLIENT("703", UNKNOWN_HOST_LMS_CODE, "SKIPPED", "CHECK_FAILED",
			"Delete supplier hold : Skipped", "No Host LMS found for code: " + UNKNOWN_HOST_LMS_CODE);

		private final String failingHoldPrefix;
		private final String hostLmsCode;
		private final String outcome;
		private final String reason;
		private final String auditPrefix;
		private final String detail;

		LenderFailure(String failingHoldPrefix, String hostLmsCode, String outcome, String reason,
			String auditPrefix, String detail) {

			this.failingHoldPrefix = failingHoldPrefix;
			this.hostLmsCode = hostLmsCode;
			this.outcome = outcome;
			this.reason = reason;
			this.auditPrefix = auditPrefix;
			this.detail = detail;
		}

		String failingHold(int run) {
			return failingHoldPrefix + run;
		}

		String earlierHold(int run) {
			return "79" + ordinal() + run;
		}
	}

	private static List<List<String>> lenderHolds(CleanupResponse response) {
		return response.lenderHolds().holds().stream()
			.map(hold -> List.of(String.valueOf(hold.hostLmsCode()), hold.localId(), hold.outcome(),
				String.valueOf(hold.reason())))
			.toList();
	}

	private static List<List<String>> reasons(CleanupResponse response) {
		return response.steps().stream()
			.map(step -> List.of(step.agency(), step.step(), step.outcome(), String.valueOf(step.reason())))
			.toList();
	}

	private void supplierRequest(PatronRequest request, String holdId) {
		supplierRequest(request, SUPPLYING_HOST_LMS_CODE, holdId, "PLACED", true);
	}

	// Staff paused it, so it stays in the supplier request table but is not the active one
	private void pausedSupplierRequest(PatronRequest request, String holdId, String holdStatus) {
		supplierRequest(request, SUPPLYING_HOST_LMS_CODE, holdId, holdStatus, false);
	}

	private void supplierRequest(PatronRequest request, String hostLmsCode, String holdId, String holdStatus,
		boolean active) {

		supplierRequestsFixture.saveSupplierRequest(SupplierRequest.builder()
			.id(randomUUID())
			.patronRequest(request)
			.hostLmsCode(hostLmsCode)
			.localItemId("lender-item-" + holdId)
			.localId(holdId)
			.localStatus(holdStatus)
			.isActive(active)
			.build());
	}

	// Where re-resolution moves the supplier request of a lender the request moved away from
	private void earlierLenderHold(PatronRequest request, String hostLmsCode, String holdId, String holdStatus) {
		inactiveSupplierRequestsFixture.save(InactiveSupplierRequest.builder()
			.id(randomUUID())
			.patronRequest(request)
			.hostLmsCode(hostLmsCode)
			.localItemId("earlier-lender-item-" + holdId)
			.localId(holdId)
			.localStatus(holdStatus)
			.build());
	}

	private PatronRequest erroredRequest(String holdId, String holdStatus, String itemId, String bibId) {
		return savedRequest(Status.ERROR, BORROWING_HOST_LMS_CODE, holdId, holdStatus, itemId, bibId);
	}

	private PatronRequest savedRequest(Status status, String borrowingHostLmsCode, String holdId, String holdStatus,
		String itemId, String bibId) {

		return savedRequest(status, borrowingHostLmsCode, holdId, holdStatus, itemId, bibId, UnaryOperator.identity());
	}

	private PatronRequest savedRequest(Status status, String borrowingHostLmsCode, String holdId, String holdStatus,
		String itemId, String bibId, UnaryOperator<PatronRequest.PatronRequestBuilder> pickup) {

		final var patron = patronFixture.savePatron("home");
		final PatronIdentity identity = patronFixture.saveIdentityAndReturn(patron, borrowingHostLms,
			"patron-" + holdId, true, "-", "home", null);

		return patronRequestsFixture.savePatronRequest(pickup.apply(PatronRequest.builder()
			.id(randomUUID())
			.patron(patron)
			.requestingIdentity(identity)
			.patronHostlmsCode(borrowingHostLmsCode)
			.activeWorkflow(STANDARD_WORKFLOW)
			.status(status)
			.previousStatus(Status.REQUEST_PLACED_AT_BORROWING_AGENCY)
			.localRequestId(holdId)
			.localRequestStatus(holdStatus)
			.localItemId(itemId)
			.localItemStatus(itemId != null ? "AVAILABLE" : null)
			.localBibId(bibId))
			.build());
	}

	private static SierraItem itemWithAHold(String itemId) {
		return SierraItem.builder()
			.id(itemId)
			.statusCode("-")
			.holdCount(1)
			.build();
	}

	// A completed request is finalised by the workflow, which runs the same cleanup
	private void automaticCleanup(PatronRequest request) {
		singleValueFrom(patronRequestWorkflowService.progressAll(patronRequestsFixture.findById(request.getId())));
	}

	private String forceCleanup(PatronRequest request) {
		final var response = client.toBlocking().exchange(
			HttpRequest.POST("/patrons/requests/%s/transition/cleanup?force=true".formatted(request.getId()), Map.of())
				.bearerAuth(TOKEN),
			String.class);

		assertThat(response.getStatus(), is(HttpStatus.OK));

		return response.body();
	}

	private CleanupResponse cleanupResponse(String body) {
		try {
			return jsonMapper.readValue(body, CleanupResponse.class);
		}
		catch (IOException notAnObject) {
			throw new AssertionError("Cleanup answered with something other than an object: " + body, notAnObject);
		}
	}

	// The brief description is cut at 254 characters; the audit data keeps the whole message
	private String auditEntryStartingWith(PatronRequest request, String prefix) {
		final var messages = patronRequestsFixture.findAuditEntries(request).stream()
			.map(ForcedCleanupApiTests::wholeMessage)
			.toList();

		assertThat(messages, hasItem(startsWith(prefix)));

		return messages.stream().filter(message -> message.startsWith(prefix)).findFirst().orElseThrow();
	}

	private static String wholeMessage(PatronRequestAudit audit) {
		final var data = audit.getAuditData();

		return data != null && data.get("fullMessage") instanceof String fullMessage
			? fullMessage
			: String.valueOf(audit.getBriefDescription());
	}

	@Serdeable
	record CleanupResponse(@Nullable String id, @Nullable String status, @Nullable Boolean complete,
		@Nullable List<Step> steps, @Nullable LenderHolds lenderHolds) {
		@Serdeable
		record LenderHolds(int count, List<LenderHold> holds) {
		}

		@Serdeable
		record LenderHold(@Nullable String hostLmsCode, String localId, String outcome, @Nullable String reason) {
		}

		@Serdeable
		record Step(String agency, String step, String outcome, @Nullable String reason, @Nullable String hostLmsCode,
			@Nullable String localId, String message) {
		}
	}
}
