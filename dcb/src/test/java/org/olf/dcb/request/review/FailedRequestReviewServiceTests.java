package org.olf.dcb.request.review;

import static java.util.UUID.randomUUID;
import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.contains;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.empty;
import static org.hamcrest.Matchers.hasItem;
import static org.hamcrest.Matchers.is;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.TestInstance.Lifecycle.PER_CLASS;
import static org.mockserver.model.HttpResponse.response;
import static org.olf.dcb.core.model.PatronRequest.Status.CONFIRMED;
import static org.olf.dcb.core.model.PatronRequest.Status.ERROR;
import static org.olf.dcb.core.model.PatronRequest.Status.PICKUP_TRANSIT;
import static org.olf.dcb.test.PublisherUtils.singleValueFrom;
import static org.olf.dcb.test.matchers.PatronRequestAuditMatchers.briefDescriptionContains;

import java.time.Instant;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.mockserver.client.MockServerClient;
import org.olf.dcb.core.interaction.sierra.SierraApiFixtureProvider;
import org.olf.dcb.core.interaction.sierra.SierraItem;
import org.olf.dcb.core.interaction.sierra.SierraItemsAPIFixture;
import org.olf.dcb.core.interaction.sierra.SierraPatronsAPIFixture;
import org.olf.dcb.core.model.PatronRequest;
import org.olf.dcb.core.model.SupplierRequest;
import org.olf.dcb.request.failure.FailureCause;
import org.olf.dcb.request.failure.FailureClassification;
import org.olf.dcb.request.failure.FailureCode;
import org.olf.dcb.request.review.FailedRequestReview.Action;
import org.olf.dcb.request.review.FailedRequestReview.PlannedCall;
import org.olf.dcb.test.HostLmsFixture;
import org.olf.dcb.test.PatronRequestsFixture;
import org.olf.dcb.test.SupplierRequestsFixture;
import org.zalando.problem.ThrowableProblem;

import jakarta.inject.Inject;
import services.k_int.interaction.sierra.SierraCodeTuple;
import services.k_int.interaction.sierra.SierraTestUtils;
import services.k_int.interaction.sierra.holds.SierraPatronHold;
import services.k_int.test.mockserver.MockServerMicronautTest;

@TestInstance(PER_CLASS)
@MockServerMicronautTest
class FailedRequestReviewServiceTests {
	private static final String HOST_LMS_CODE = "failed-request-review-tests";
	private static final FailureClassification UNCLASSIFIED = new FailureClassification(FailureCause.UNCLASSIFIED, null);

	@Inject
	private SierraApiFixtureProvider sierraApiFixtureProvider;
	@Inject
	private HostLmsFixture hostLmsFixture;
	@Inject
	private PatronRequestsFixture patronRequestsFixture;
	@Inject
	private SupplierRequestsFixture supplierRequestsFixture;
	@Inject
	private FailedRequestReviewService reviewService;

	private SierraPatronsAPIFixture sierraPatronsAPIFixture;
	private SierraItemsAPIFixture sierraItemsAPIFixture;

	@BeforeAll
	void beforeAll(MockServerClient mockServerClient) {
		final var baseUrl = "https://failed-request-review-tests.com";

		SierraTestUtils.mockFor(mockServerClient, baseUrl).setValidCredentials("key", "secret", "token", 3600);

		hostLmsFixture.deleteAll();
		hostLmsFixture.createSierraHostLms(HOST_LMS_CODE, "key", "secret", baseUrl, "title");

		sierraPatronsAPIFixture = sierraApiFixtureProvider.patrons(mockServerClient, null);
		sierraItemsAPIFixture = sierraApiFixtureProvider.items(mockServerClient, null);
	}

	@BeforeEach
	void beforeEach() {
		patronRequestsFixture.deleteAll();
	}

	@Test
	void shouldRecommendRetryingTheBorrowerStepWhenTheItemHasLeftTheLender() {
		// Arrange: the lender sent the copy; the patron's library has nothing for it
		final var patronRequest = requestInError(CONFIRMED);
		lenderHold(patronRequest, "9010683", "5010683", "t");

		// Act
		final var review = singleValueFrom(reviewService.review(patronRequest.getId(), "a.reviewer"));

		// Assert
		assertThat(review.recommendation().action(), is(Action.RETRY));
		assertThat(review.recommendation().retryFrom(), is("CONFIRMED"));
		assertThat(review.recommendation().willDo(), contains(
			new PlannedCall(HOST_LMS_CODE, "Create a temporary record and item carrying %s's barcode 1686931".formatted(HOST_LMS_CODE)),
			new PlannedCall(HOST_LMS_CODE, "Place the patron's hold on that item")));
		assertThat(review.recommendation().keeps(), hasItem(containsString("hold 9010683")));
		assertThat(review.situation(), containsString("the item has left"));

		assertThat(patronRequestsFixture.findAuditEntries(patronRequest),
			hasItem(briefDescriptionContains("Reviewed by a.reviewer: ")));
		assertThat(patronRequestsFixture.findById(patronRequest.getId()).getNeedsAttention(), is(true));
	}

	@Test
	void shouldRecommendWaitingWhenTheLenderCannotBeRead() {
		final var patronRequest = requestInError(CONFIRMED);
		lenderHold(patronRequest, "9010684", "5010684", null);

		final var review = singleValueFrom(reviewService.review(patronRequest.getId(), "a.reviewer"));

		assertThat(review.recommendation().action(), is(Action.WAIT));
		assertThat(review.recommendation().willDo(), is(empty()));
	}

	@Test
	void shouldRefuseARequestThatIsNotInError() {
		final var patronRequest = PatronRequest.builder().id(randomUUID()).status(CONFIRMED).build();
		patronRequestsFixture.savePatronRequest(patronRequest);

		final var problem = assertThrows(ThrowableProblem.class,
			() -> singleValueFrom(reviewService.review(patronRequest.getId(), "a.reviewer")));

		assertThat(problem.getStatus().getStatusCode(), is(409));
	}

	@Test
	void shouldRecommendCleanUpAtARequestLimitWhenTheItemHasNotLeft() {
		final var limit = new FailureClassification(
			new FailureCause("polaris-request-limit", "Request limit", FailureCode.LIBRARY_LIMIT_REACHED, null), Instant.now());

		final var review = reviewService.build(inError(CONFIRMED), Instant.now(), limit,
			lender("PLACED", "AVAILABLE"), borrowerWith(false, false));

		assertThat(review.recommendation().action(), is(Action.CLEANUP));
		assertThat(review.recommendation().willDo(), hasItem(new PlannedCall("LENDER", "Cancel hold 1")));
	}

	@Test
	void shouldMoveOnToAnotherLenderWhenTheLenderHoldIsGone() {
		final var review = reviewService.build(inError(CONFIRMED), Instant.now(), UNCLASSIFIED,
			lender("CANCELLED", "AVAILABLE"), borrowerWith(false, false));

		assertThat(review.recommendation().action(), is(Action.RETRY));
		assertThat(review.recommendation().willDo(), contains(
			new PlannedCall("DCB", "Look for another library to lend the item, and place a hold there")));
	}

	@Test
	void shouldPlaceNothingTwiceWhenThePatronsLibraryAlreadyHasBothRecords() {
		final var review = reviewService.build(inError(CONFIRMED), Instant.now(), UNCLASSIFIED,
			lender("CONFIRMED", "TRANSIT"), borrowerWith(true, true));

		assertThat(review.recommendation().action(), is(Action.RETRY));
		assertThat(review.recommendation().willDo(), is(empty()));
	}

	@Test
	void shouldOnlyReadAgainFromATrackingStep() {
		final var review = reviewService.build(inError(PICKUP_TRANSIT), Instant.now(), UNCLASSIFIED,
			lender("TRANSIT", "TRANSIT"), borrowerWith(true, true));

		assertThat(review.recommendation().action(), is(Action.RETRY));
		assertThat(review.recommendation().willDo().getFirst().action(), containsString("nothing is placed or created"));
	}

	private PatronRequest requestInError(PatronRequest.Status previous) {
		final var patronRequest = inError(previous);
		patronRequestsFixture.savePatronRequest(patronRequest);
		return patronRequest;
	}

	private static PatronRequest inError(PatronRequest.Status previous) {
		return PatronRequest.builder()
			.id(randomUUID())
			.status(ERROR)
			.previousStatus(previous)
			.patronHostlmsCode(HOST_LMS_CODE)
			.errorMessage("Unexpected response from: POST /iii/sierra-api/v6/patrons/1/holds/requests")
			.build();
	}

	// A null item status code makes the lender's item read fail
	private void lenderHold(PatronRequest patronRequest, String holdId, String itemId, String itemStatusCode) {
		supplierRequestsFixture.saveSupplierRequest(SupplierRequest.builder()
			.id(randomUUID())
			.patronRequest(patronRequest)
			.localId(holdId)
			.localItemId(itemId)
			.localItemBarcode("1686931")
			.localBibId("798473")
			.hostLmsCode(HOST_LMS_CODE)
			.isActive(true)
			.build());

		sierraPatronsAPIFixture.mockGetHoldById(holdId, SierraPatronHold.builder()
			.id(holdId)
			.recordType("i")
			.record("http://some-record/" + itemId)
			.status(SierraCodeTuple.builder().code("0").build())
			.build());

		if (itemStatusCode == null) {
			sierraItemsAPIFixture.mockGetItemById(itemId, response().withStatusCode(500));
		} else {
			sierraItemsAPIFixture.mockGetItemById(itemId, SierraItem.builder().id(itemId).statusCode(itemStatusCode).build());
		}
	}

	private static LenderRecords lender(String holdStatus, String itemStatus) {
		return new LenderRecords("LENDER-LMS", "LENDER", "1", holdStatus, "2", "barcode", itemStatus, null);
	}

	private static BorrowerRecords borrowerWith(boolean temporaryItem, boolean patronHold) {
		return new BorrowerRecords(HOST_LMS_CODE, temporaryItem ? "b1" : null, temporaryItem ? "i1" : null,
			temporaryItem ? "TRANSIT" : BorrowerRecords.NONE, patronHold ? "h1" : null,
			patronHold ? "CONFIRMED" : BorrowerRecords.NONE, null);
	}
}
