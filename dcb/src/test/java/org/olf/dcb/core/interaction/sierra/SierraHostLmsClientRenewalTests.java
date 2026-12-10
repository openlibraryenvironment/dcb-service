package org.olf.dcb.core.interaction.sierra;

import static java.util.Collections.emptyList;
import static org.hamcrest.CoreMatchers.allOf;
import static org.hamcrest.CoreMatchers.is;
import static org.hamcrest.CoreMatchers.notNullValue;
import static org.hamcrest.CoreMatchers.nullValue;
import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.hasProperty;
import static org.hamcrest.Matchers.instanceOf;
import static org.hamcrest.Matchers.not;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.TestInstance.Lifecycle.PER_CLASS;
import static org.olf.dcb.core.interaction.sierra.Paths.itemCheckoutPath;
import static org.olf.dcb.core.interaction.sierra.Paths.itemPath;
import static org.olf.dcb.core.interaction.sierra.Paths.patronCheckoutPath;
import static org.olf.dcb.core.interaction.sierra.Paths.patronPath;
import static org.olf.dcb.core.interaction.sierra.Paths.renewalPath;
import static org.olf.dcb.test.IdentifierGenerator.generateNumericLocalIdAsString;
import static org.olf.dcb.test.PublisherUtils.singleValueFrom;
import static org.olf.dcb.test.matchers.interaction.HttpResponseProblemMatchers.hasHttpVersion;
import static org.olf.dcb.test.matchers.interaction.HttpResponseProblemMatchers.hasJsonResponseBodyProperty;
import static org.olf.dcb.test.matchers.interaction.HttpResponseProblemMatchers.hasMessageForRequest;
import static org.olf.dcb.test.matchers.interaction.HttpResponseProblemMatchers.hasRequestMethod;
import static org.olf.dcb.test.matchers.interaction.HttpResponseProblemMatchers.hasRequestUrl;
import static org.olf.dcb.test.matchers.interaction.HttpResponseProblemMatchers.hasResponseStatusCode;

import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import org.hamcrest.Matcher;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.mockserver.client.MockServerClient;
import org.olf.dcb.core.interaction.HostLmsItem;
import org.olf.dcb.core.interaction.HostLmsRenewal;
import org.olf.dcb.core.interaction.RenewalBlockingHolds;
import org.olf.dcb.core.interaction.RenewalRefusal;
import org.olf.dcb.storage.AlarmRepository;
import org.olf.dcb.test.HostLmsFixture;
import services.k_int.utils.UUIDUtils;
import org.zalando.problem.ThrowableProblem;

import jakarta.inject.Inject;
import lombok.extern.slf4j.Slf4j;
import services.k_int.interaction.sierra.CheckoutEntry;
import services.k_int.interaction.sierra.SierraTestUtils;
import services.k_int.test.mockserver.MockServerMicronautTest;

@Slf4j
@MockServerMicronautTest
@TestInstance(PER_CLASS)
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
