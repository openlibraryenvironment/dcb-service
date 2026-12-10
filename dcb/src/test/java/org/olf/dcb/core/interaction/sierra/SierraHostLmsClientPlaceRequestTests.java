package org.olf.dcb.core.interaction.sierra;

import static java.lang.Integer.parseInt;
import static org.hamcrest.CoreMatchers.allOf;
import static org.hamcrest.CoreMatchers.is;
import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.not;
import static org.hamcrest.Matchers.notNullValue;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.TestInstance.Lifecycle.PER_CLASS;
import static org.olf.dcb.test.IdentifierGenerator.generateNumericLocalIdAsString;
import static org.olf.dcb.test.PublisherUtils.singleValueFrom;
import static org.olf.dcb.test.matchers.LocalRequestMatchers.hasLocalId;
import static org.olf.dcb.test.matchers.LocalRequestMatchers.hasLocalStatus;
import static org.olf.dcb.test.matchers.LocalRequestMatchers.hasNoRequestedItemBarcode;
import static org.olf.dcb.test.matchers.LocalRequestMatchers.hasNoRequestedItemId;
import static org.olf.dcb.test.matchers.LocalRequestMatchers.hasRequestedItemBarcode;
import static org.olf.dcb.test.matchers.LocalRequestMatchers.hasRequestedItemId;
import static org.olf.dcb.test.matchers.ThrowableMatchers.messageContains;
import static org.olf.dcb.test.matchers.interaction.HttpResponseProblemMatchers.hasNoRequestBody;
import static org.olf.dcb.test.matchers.interaction.HttpResponseProblemMatchers.hasRequestMethod;
import static org.olf.dcb.test.matchers.interaction.HttpResponseProblemMatchers.hasRequestUrl;

import java.util.UUID;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.mockserver.client.MockServerClient;
import org.olf.dcb.core.interaction.PlaceHoldRequestParameters;
import org.olf.dcb.core.interaction.SupplierRefusedRequestProblem;
import org.olf.dcb.test.AgencyFixture;
import org.olf.dcb.test.HostLmsFixture;
import org.olf.dcb.test.ReferenceValueMappingFixture;
import org.zalando.problem.ThrowableProblem;

import jakarta.inject.Inject;
import lombok.extern.slf4j.Slf4j;
import services.k_int.interaction.sierra.SierraTestUtils;
import services.k_int.interaction.sierra.patrons.SierraPatronRecord;
import services.k_int.test.mockserver.MockServerMicronautTest;

@Slf4j
@MockServerMicronautTest
@TestInstance(PER_CLASS)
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
			hasLocalId("864904"),
			hasRequestedItemId("6747235"),
			hasRequestedItemBarcode("38275735"),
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
			hasLocalId("864908"),
			hasRequestedItemId(localItemId),
			hasRequestedItemBarcode("38275737"),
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
			hasLocalId("864904"),
			hasLocalStatus("PLACED"),
			hasNoRequestedItemId(),
			hasNoRequestedItemBarcode()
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
			hasLocalId("864904"),
			hasRequestedItemId(localItemId),
			hasNoRequestedItemBarcode(),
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
			hasLocalId("864907"),
			hasRequestedItemId(localItemId)));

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
			hasLocalId("864911"),
			hasRequestedItemId(localItemId)));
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
			hasLocalId("864913"),
			hasRequestedItemId(localItemId)));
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
