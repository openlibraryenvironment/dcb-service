package org.olf.dcb.core.interaction.sierra;

import static java.util.Collections.emptyList;
import static org.hamcrest.CoreMatchers.allOf;
import static org.hamcrest.CoreMatchers.is;
import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.containsInAnyOrder;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.empty;
import static org.hamcrest.Matchers.hasSize;
import static org.hamcrest.Matchers.not;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.TestInstance.Lifecycle.PER_CLASS;
import static org.mockserver.model.HttpRequest.request;
import static org.mockserver.model.JsonBody.json;
import static org.olf.dcb.core.interaction.HostLmsItem.ITEM_AVAILABLE;
import static org.olf.dcb.core.model.ItemStatusCode.AVAILABLE;
import static org.olf.dcb.core.model.ItemStatusCode.CHECKED_OUT;
import static org.olf.dcb.test.PublisherUtils.singleValueFrom;
import static org.olf.dcb.test.matchers.ItemMatchers.hasAgencyCode;
import static org.olf.dcb.test.matchers.ItemMatchers.hasAgencyName;
import static org.olf.dcb.test.matchers.ItemMatchers.hasBarcode;
import static org.olf.dcb.test.matchers.ItemMatchers.hasCallNumber;
import static org.olf.dcb.test.matchers.ItemMatchers.hasCanonicalItemType;
import static org.olf.dcb.test.matchers.ItemMatchers.hasDueDate;
import static org.olf.dcb.test.matchers.ItemMatchers.hasHoldCount;
import static org.olf.dcb.test.matchers.ItemMatchers.hasHostLmsCode;
import static org.olf.dcb.test.matchers.ItemMatchers.hasLocalBibId;
import static org.olf.dcb.test.matchers.ItemMatchers.hasLocalId;
import static org.olf.dcb.test.matchers.ItemMatchers.hasLocalItemType;
import static org.olf.dcb.test.matchers.ItemMatchers.hasLocalItemTypeCode;
import static org.olf.dcb.test.matchers.ItemMatchers.hasLocation;
import static org.olf.dcb.test.matchers.ItemMatchers.hasNoAgency;
import static org.olf.dcb.test.matchers.ItemMatchers.hasNoDueDate;
import static org.olf.dcb.test.matchers.ItemMatchers.hasNoHostLmsCode;
import static org.olf.dcb.test.matchers.ItemMatchers.hasNoParsedVolumeStatement;
import static org.olf.dcb.test.matchers.ItemMatchers.hasNoRawVolumeStatement;
import static org.olf.dcb.test.matchers.ItemMatchers.hasSourceHostLmsCode;
import static org.olf.dcb.test.matchers.ItemMatchers.hasStatus;
import static org.olf.dcb.test.matchers.ItemMatchers.isNotDeleted;
import static org.olf.dcb.test.matchers.ItemMatchers.isNotSuppressed;
import static org.olf.dcb.test.matchers.ItemMatchers.isSuppressed;
import static org.olf.dcb.test.matchers.interaction.HttpResponseProblemMatchers.hasMessageForRequest;
import static org.olf.dcb.test.matchers.interaction.HttpResponseProblemMatchers.hasNoResponseBody;
import static org.olf.dcb.test.matchers.interaction.HttpResponseProblemMatchers.hasRequestMethod;
import static org.olf.dcb.test.matchers.interaction.HttpResponseProblemMatchers.hasResponseStatusCode;

import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.mockserver.client.MockServerClient;
import org.mockserver.model.HttpRequest;
import org.mockserver.verify.VerificationTimes;
import org.olf.dcb.core.interaction.CreateItemCommand;
import org.olf.dcb.core.interaction.DeleteCommand;
import org.olf.dcb.core.interaction.HostLmsClient;
import org.olf.dcb.core.model.BibRecord;
import org.olf.dcb.core.model.DataHostLms;
import org.olf.dcb.core.model.Item;
import org.olf.dcb.ingest.model.IngestRecord;
import org.olf.dcb.test.AgencyFixture;
import org.olf.dcb.test.DcbTestContainerContextBuilder;
import org.olf.dcb.test.HostLmsFixture;
import org.olf.dcb.test.NumericRangeMappingFixture;
import org.olf.dcb.test.ReferenceValueMappingFixture;
import org.slf4j.LoggerFactory;
import org.zalando.problem.ThrowableProblem;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import io.micronaut.test.extensions.junit5.annotation.MicronautTest;
import jakarta.inject.Inject;
import lombok.SneakyThrows;
import lombok.extern.slf4j.Slf4j;
import services.k_int.interaction.sierra.FixedField;
import services.k_int.interaction.sierra.SierraTestUtils;
import services.k_int.interaction.sierra.bibs.BibResult;
import services.k_int.test.mockserver.MockServerMicronautTest;

@Slf4j
@MockServerMicronautTest
@MicronautTest(transactional = false, propertySources = "classpath:sierra-suppression-rulesets.yml",
	contextBuilder = DcbTestContainerContextBuilder.class)
@TestInstance(PER_CLASS)
class SierraHostLmsClientItemTests {
	private static final String CATALOGUING_HOST_LMS_CODE = "sierra-item-cataloguing";
	private static final String CIRCULATING_HOST_LMS_CODE = "sierra-item-circulating";

	private static final String VIRTUAL_RECORDS_BASE_URL = "https://sierra-virtual-records.com";
	private static final String VIRTUAL_RECORDS_KEY = "virtual-records-key";
	private static final String VIRTUAL_RECORDS_SECRET = "virtual-records-secret";
	private static final String VIRTUAL_RECORDS_HOST_LMS_CODE = "sierra-virtual-records";
	private static final String SUPPRESSING_HOST_LMS_CODE = "sierra-virtual-items-suppressed";
	private static final int VIRTUAL_BIB_ID = 7_300_001;

	private static final String RULESET_HOST_LMS_CODE = "sierra-item-ruleset";
	private static final String SUPPRESSION_CODES_HOST_LMS_CODE = "sierra-item-codes";
	private static final String RULESET_BASE_URL = "https://sierra-item-ruleset-tests.com";
	private static final String RULESET_KEY = "item-ruleset-key";
	private static final String RULESET_SECRET = "item-ruleset-secret";

	@Inject
	private SierraApiFixtureProvider sierraApiFixtureProvider;

	@Inject
	private HostLmsFixture hostLmsFixture;
	@Inject
	private ReferenceValueMappingFixture referenceValueMappingFixture;
	@Inject
	private AgencyFixture agencyFixture;
	@Inject
	private NumericRangeMappingFixture numericRangeMappingFixture;

	private SierraItemsAPIFixture sierraItemsAPIFixture;
	private SierraPatronsAPIFixture sierraPatronsAPIFixture;
	private MockServerClient mockServerClient;

	private final Logger queryLog = (Logger) LoggerFactory.getLogger("io.micronaut.data.query");
	private final ListAppender<ILoggingEvent> queries = new ListAppender<>();
	private Level previousQueryLogLevel;

	@BeforeAll
	public void beforeAll(MockServerClient mockServerClient) {
		final String TOKEN = "test-token";
		final String BASE_URL = "https://item-api-tests.com";
		final String KEY = "item-key";
		final String SECRET = "item-secret";

		SierraTestUtils.mockFor(mockServerClient, BASE_URL)
			.setValidCredentials(KEY, SECRET, TOKEN, 3600);

		sierraItemsAPIFixture = sierraApiFixtureProvider.items(mockServerClient, null);

		final var sierraLoginFixture = sierraApiFixtureProvider.login(mockServerClient, null);

		sierraLoginFixture.failLoginsForAnyOtherCredentials(KEY, SECRET);

		hostLmsFixture.deleteAll();

		hostLmsFixture.createSierraHostLms(CATALOGUING_HOST_LMS_CODE, KEY, SECRET, BASE_URL, "item");
		hostLmsFixture.createSierraHostLms(CIRCULATING_HOST_LMS_CODE, KEY, SECRET, BASE_URL, "item");

		this.mockServerClient = mockServerClient;
		sierraPatronsAPIFixture = sierraApiFixtureProvider.patrons(mockServerClient, null);

		SierraTestUtils.mockFor(mockServerClient, VIRTUAL_RECORDS_BASE_URL)
			.setValidCredentials(VIRTUAL_RECORDS_KEY, VIRTUAL_RECORDS_SECRET, "virtual-records-token", 3600);

		hostLmsFixture.createSierraHostLms(VIRTUAL_RECORDS_HOST_LMS_CODE, virtualRecordsConfig());

		final var suppressing = virtualRecordsConfig();
		suppressing.put("virtual-item-icode2", "n");
		hostLmsFixture.createSierraHostLms(SUPPRESSING_HOST_LMS_CODE, suppressing);

		SierraTestUtils.mockFor(mockServerClient, RULESET_BASE_URL)
			.setValidCredentials(RULESET_KEY, RULESET_SECRET, "item-ruleset-token", 3600);

		saveRulesetSierra(RULESET_HOST_LMS_CODE, "sierra-item-shared-unless-reference");
		saveRulesetSierra(SUPPRESSION_CODES_HOST_LMS_CODE, "sierra-item-suppression-codes");
	}

	@BeforeEach
	void beforeEach() {
		referenceValueMappingFixture.deleteAll();
		agencyFixture.deleteAll();
	}

	@Test
	@SneakyThrows
	void sierraCanRespondWithMultipleItems() {
		// Arrange
		sierraItemsAPIFixture.itemsForBibId("65423515", List.of(
			SierraItem.builder()
				.id("f2010365-e1b1-4a5d-b431-a3c65b5f23fb")
				.barcode("9849123490")
				.callNumber("BL221 .C48")
				.statusCode("-")
				.dueDate(Instant.parse("2023-04-22T15:55:13Z"))
				.locationName("King 5th Floor")
				.locationCode("ab5")
				.itemType("999")
				.holdCount(0)
				.deleted(false)
				.build(),
			SierraItem.builder()
				.id("c5bc9cd0-fc23-48be-9d52-647cea8c63ca")
				.barcode("30800005315459")
				.callNumber("HX157 .H8")
				.statusCode("-")
				.locationName("King 7th Floor")
				.locationCode("ab7")
				.itemType("999")
				.holdCount(1)
				.deleted(false)
				.build(),
			SierraItem.builder()
				.id("69415d0a-ace5-49e4-96fd-f63855235bf0")
				.barcode("30800005208449")
				.callNumber("HC336.2 .S74 1969")
				.statusCode("-")
				.locationName("King 7th Floor")
				.locationCode("ab7")
				.itemType("999")
				.holdCount(2)
				.deleted(false)
				.build()
		));

		numericRangeMappingFixture.createMapping(CIRCULATING_HOST_LMS_CODE,
			"ItemType", 999L, 999L, "DCB", "BKM");

		agencyFixture.defineAgency("sierra-agency", "Sierra Agency",
			hostLmsFixture.findByCode(CIRCULATING_HOST_LMS_CODE));

		referenceValueMappingFixture.defineLocationToAgencyMapping(
			CATALOGUING_HOST_LMS_CODE, "ab5", "sierra-agency");

		// Act
		final var client = hostLmsFixture.createClient(CATALOGUING_HOST_LMS_CODE);

		final var items = getItems(client, "65423515");

		assertThat(items, containsInAnyOrder(
			allOf(
				hasLocalId("f2010365-e1b1-4a5d-b431-a3c65b5f23fb"),
				hasSourceHostLmsCode(CATALOGUING_HOST_LMS_CODE),
				hasBarcode("9849123490"),
				hasCallNumber("BL221 .C48"),
				hasStatus(CHECKED_OUT),
				hasDueDate("2023-04-22T15:55:13Z"),
				hasLocation("King 5th Floor", "ab5"),
				hasLocalBibId("65423515"),
				hasLocalItemType("999"),
				hasLocalItemTypeCode("999"),
				hasCanonicalItemType("BKM"),
				hasHoldCount(0),
				hasAgencyCode("sierra-agency"),
				hasAgencyName("Sierra Agency"),
				hasHostLmsCode(CIRCULATING_HOST_LMS_CODE),
				hasNoRawVolumeStatement(),
				hasNoParsedVolumeStatement(),
				isNotSuppressed(),
				isNotDeleted()
			),
			allOf(
				hasLocalId("c5bc9cd0-fc23-48be-9d52-647cea8c63ca"),
				hasSourceHostLmsCode(CATALOGUING_HOST_LMS_CODE),
				hasBarcode("30800005315459"),
				hasCallNumber("HX157 .H8"),
				hasStatus(AVAILABLE),
				hasNoDueDate(),
				hasLocation("King 7th Floor", "ab7"),
				hasLocalBibId("65423515"),
				hasLocalItemType("999"),
				hasLocalItemTypeCode("999"),
				hasCanonicalItemType("UNKNOWN - Item has no owning context"),
				hasHoldCount(1),
				hasNoAgency(),
				hasNoHostLmsCode(),
				hasNoRawVolumeStatement(),
				hasNoParsedVolumeStatement(),
				isNotSuppressed(),
				isNotDeleted()
			),
			allOf(
				hasLocalId("69415d0a-ace5-49e4-96fd-f63855235bf0"),
				hasSourceHostLmsCode(CATALOGUING_HOST_LMS_CODE),
				hasBarcode("30800005208449"),
				hasCallNumber("HC336.2 .S74 1969"),
				hasStatus(AVAILABLE),
				hasNoDueDate(),
				hasLocation("King 7th Floor", "ab7"),
				hasLocalBibId("65423515"),
				hasLocalItemType("999"),
				hasLocalItemTypeCode("999"),
				hasCanonicalItemType("UNKNOWN - Item has no owning context"),
				hasHoldCount(2),
				hasNoAgency(),
				hasNoHostLmsCode(),
				hasNoRawVolumeStatement(),
				hasNoParsedVolumeStatement(),
				isNotSuppressed(),
				isNotDeleted()
			)
		));
	}

	@Test
	void shouldProvideNoItemsWhenSierraRespondsWithNoRecordsFoundError() {
		sierraItemsAPIFixture.zeroItemsResponseForBibId("87878325");

		final var client = hostLmsFixture.createClient(CATALOGUING_HOST_LMS_CODE);

		final var items = getItems(client,"87878325");

		assertThat("Should have no items", items, is(empty()));
	}

	@Test
	void shouldProvideNoItemsWhenSierraRespondsWithNoItems() {
		final var sourceRecordId = "1274376";

		sierraItemsAPIFixture.itemsForBibId(sourceRecordId, emptyList());

		final var client = hostLmsFixture.createClient(CATALOGUING_HOST_LMS_CODE);

		final var items = getItems(client, sourceRecordId);

		assertThat("Should have no items", items, is(empty()));
	}

	@Test
	void shouldFailWhenCannotAuthenticateWithSierra() {
		// Arrange
		final var invalidAuthBaseUrl = "http://invalid-auth-sierra-test";

		hostLmsFixture.createSierraHostLms("bad-config-sierra-host-lms",
			"invalid-key", "invalid-secret", invalidAuthBaseUrl, "item");

		sierraItemsAPIFixture.zeroItemsResponseForBibId("7225825");

		// Act
		final var client = hostLmsFixture.createClient("bad-config-sierra-host-lms");

		final var problem = assertThrows(ThrowableProblem.class,
			() -> getItems(client, "7225825"));

		// Assert
		assertThat(problem, allOf(
			hasMessageForRequest("POST", "/iii/sierra-api/v6/token"),
			hasResponseStatusCode(401),
			hasNoResponseBody(),
			hasRequestMethod("POST")
		));
	}

	private static List<Item> getItems(HostLmsClient client, String sourceRecordId) {
		return singleValueFrom(client.getItems(BibRecord.builder()
			.sourceRecordId(sourceRecordId)
			.build()));
	}

	@Test
	void aVirtualItemSierraIsSlowToShowIsTrackedOnceItCanBeRead() {
		final var itemId = sierraItemsAPIFixture.generateLocalItemId();
		final var barcode = "slow-" + itemId;

		sierraItemsAPIFixture.successResponseForCreateItem(VIRTUAL_BIB_ID, "virtual-loc", barcode, itemId);
		sierraItemsAPIFixture.mockGetItemByIdNotFoundAtFirst(itemId, 2, SierraItem.builder()
			.id(itemId)
			.barcode(barcode)
			.statusCode("-")
			.build());

		final var item = singleValueFrom(virtualRecordsClient().createItem(createItemCommand(barcode)));

		assertThat(item.getLocalId(), is(itemId));
		assertThat(item.getStatus(), is(ITEM_AVAILABLE));
		sierraItemsAPIFixture.verifyGetItemRequestsMade(itemId, 3);
	}

	@Test
	void aVirtualItemSierraNeverShowsFailsTheStepInsteadOfBeingRecordedAsMissing() {
		final var itemId = sierraItemsAPIFixture.generateLocalItemId();
		final var barcode = "never-" + itemId;

		sierraItemsAPIFixture.successResponseForCreateItem(VIRTUAL_BIB_ID, "virtual-loc", barcode, itemId);
		sierraItemsAPIFixture.mockGetItemByIdReturnNoRecordsFound(itemId);

		final var error = assertThrows(RuntimeException.class,
			() -> singleValueFrom(virtualRecordsClient().createItem(createItemCommand(barcode))));

		assertThat(error.getMessage(), containsString("created item " + itemId + " but it could not be read back"));
		sierraItemsAPIFixture.verifyGetItemRequestsMade(itemId, 6);
	}

	@Test
	void aLibraryThatChoseAnIcode2GetsItOnEveryVirtualItem() {
		final var barcode = createReadableItem(SUPPRESSING_HOST_LMS_CODE, "icode2-");

		mockServerClient.verify(createItemRequest(barcode, "\"itemCode2\": \"n\""), VerificationTimes.once());
	}

	@Test
	void aLibraryThatChoseNoIcode2GetsVirtualItemsWithoutOne() {
		final var barcode = createReadableItem(VIRTUAL_RECORDS_HOST_LMS_CODE, "no-icode2-");

		assertThat(createItemRequestBody(barcode), not(containsString("itemCode2")));
	}

	@Test
	void cleanupSucceedsForAVirtualItemSierraNoLongerHas() {
		final var itemId = sierraItemsAPIFixture.generateLocalItemId();

		sierraItemsAPIFixture.mockDeleteItemAlreadyDeleted(itemId);

		final var result = singleValueFrom(virtualRecordsClient().deleteItem(DeleteCommand.builder().itemId(itemId).build()));

		assertThat(result, is("OK"));
	}

	@Test
	void cleanupSucceedsForAHoldSierraNoLongerHas() {
		sierraPatronsAPIFixture.mockDeleteHoldAlreadyDeleted("7300301");

		final var result = singleValueFrom(virtualRecordsClient().deleteHold(DeleteCommand.builder().requestId("7300301").build()));

		assertThat(result, is("OK"));
	}

	@Test
	void aHoldDeleteSierraRefusesStillFails() {
		sierraPatronsAPIFixture.mockDeleteHoldError("7300302");

		assertThrows(RuntimeException.class,
			() -> singleValueFrom(virtualRecordsClient().deleteHold(DeleteCommand.builder().requestId("7300302").build())));
	}

	@Test
	void aTitlesCopiesAreCheckedAgainstTheItemRulesetReadOnce() {
		sierraItemsAPIFixture.itemsForBibId("4401", List.of(
			copy("4401-1", "ab5"), copy("4401-2", "ref"), copy("4401-3", "ab5")));

		startCapturingQueries();

		final List<Item> items;

		try {
			items = getItems(hostLmsFixture.createClient(RULESET_HOST_LMS_CODE), "4401");
		}
		finally {
			stopCapturingQueries();
		}

		assertThat(items, containsInAnyOrder(
			allOf(hasLocalId("4401-1"), isNotSuppressed()),
			allOf(hasLocalId("4401-2"), isSuppressed()),
			allOf(hasLocalId("4401-3"), isNotSuppressed())));

		assertThat(rulesetReads(), hasSize(1));
	}

	@Test
	void copiesAreListedByAClientThatHasAlreadyIngestedABib() {
		sierraItemsAPIFixture.itemsForBibId("4402", List.of(
			copy("4402-1", "ab5"), copy("4402-2", "ref")));

		final var client = (SierraLmsClient) hostLmsFixture.createClient(RULESET_HOST_LMS_CODE);

		final var ingested = singleValueFrom(client.reactiveIngestRecordBuilderChanges(
			BibResult.builder().id("4402").suppressed(false).build(), IngestRecord.builder()));

		assertThat(ingested.build().getSuppressFromDiscovery(), is(false));

		assertThat(getItems(client, "4402"), containsInAnyOrder(
			allOf(hasLocalId("4402-1"), isNotSuppressed()),
			allOf(hasLocalId("4402-2"), isSuppressed())));
	}

	@Test
	void aCopyIsNotOfferedWhenItsIcode2IsASuppressionCodeOrSierraSuppressesIt() {
		sierraItemsAPIFixture.itemsForBibId("4403", List.of(
			copyWithIcode2("4403-1", "n", false),
			copyWithIcode2("4403-2", "-", true),
			copyWithIcode2("4403-3", "-", false)));

		final var items = getItems(hostLmsFixture.createClient(SUPPRESSION_CODES_HOST_LMS_CODE), "4403");

		assertThat(items, containsInAnyOrder(
			allOf(hasLocalId("4403-1"), isSuppressed()),
			allOf(hasLocalId("4403-2"), isSuppressed()),
			allOf(hasLocalId("4403-3"), isNotSuppressed())));
	}

	private String createReadableItem(String hostLmsCode, String barcodePrefix) {
		final var itemId = sierraItemsAPIFixture.generateLocalItemId();
		final var barcode = barcodePrefix + itemId;

		sierraItemsAPIFixture.successResponseForCreateItem(VIRTUAL_BIB_ID, "virtual-loc", barcode, itemId);
		sierraItemsAPIFixture.mockGetItemById(itemId, SierraItem.builder()
			.id(itemId)
			.barcode(barcode)
			.statusCode("-")
			.build());

		singleValueFrom(hostLmsFixture.createClient(hostLmsCode).createItem(createItemCommand(barcode)));

		return barcode;
	}

	private String createItemRequestBody(String barcode) {
		final var received = mockServerClient.retrieveRecordedRequests(createItemRequest(barcode, null));

		assertThat(received.length, is(1));

		return received[0].getBodyAsString();
	}

	private static HttpRequest createItemRequest(String barcode, String extraJsonField) {
		final var barcodes = "\"barcodes\": [\"" + barcode + "\"]";

		return request()
			.withMethod("POST")
			.withPath("/iii/sierra-api/v6/items")
			.withBody(json("{" + barcodes + (extraJsonField == null ? "" : ", " + extraJsonField) + "}"));
	}

	private HostLmsClient virtualRecordsClient() {
		return hostLmsFixture.createClient(VIRTUAL_RECORDS_HOST_LMS_CODE);
	}

	private static CreateItemCommand createItemCommand(String barcode) {
		return CreateItemCommand.builder()
			.bibId(String.valueOf(VIRTUAL_BIB_ID))
			.locationCode("virtual-loc")
			.barcode(barcode)
			.canonicalItemType("BKM")
			.build();
	}

	private static Map<String, Object> virtualRecordsConfig() {
		final Map<String, Object> config = new HashMap<>();

		config.put("key", VIRTUAL_RECORDS_KEY);
		config.put("secret", VIRTUAL_RECORDS_SECRET);
		config.put("base-url", VIRTUAL_RECORDS_BASE_URL);

		return config;
	}

	private void saveRulesetSierra(String code, String itemSuppressionRulesetName) {
		hostLmsFixture.saveHostLms(DataHostLms.builder()
			.id(UUID.randomUUID())
			.code(code)
			.name(code)
			.lmsClientClass(SierraLmsClient.class.getCanonicalName())
			.itemSuppressionRulesetName(itemSuppressionRulesetName)
			.clientConfig(new HashMap<>(Map.of("key", RULESET_KEY, "secret", RULESET_SECRET, "base-url", RULESET_BASE_URL)))
			.build());
	}

	private void startCapturingQueries() {
		previousQueryLogLevel = queryLog.getLevel();
		queryLog.setLevel(Level.DEBUG);
		queries.list.clear();
		queries.start();
		queryLog.addAppender(queries);
	}

	private void stopCapturingQueries() {
		queryLog.detachAppender(queries);
		queries.stop();
		queryLog.setLevel(previousQueryLogLevel);
	}

	private List<String> rulesetReads() {
		return queries.list.stream()
			.map(ILoggingEvent::getFormattedMessage)
			.filter(sql -> sql.contains("object_ruleset"))
			.toList();
	}

	private static SierraItem copyWithIcode2(String id, String icode2, boolean suppressed) {
		return SierraItem.builder()
			.id(id)
			.barcode("barcode-" + id)
			.statusCode("-")
			.locationCode("ab5")
			.locationName("Location ab5")
			.itemType("999")
			.holdCount(0)
			.deleted(false)
			.suppressed(suppressed)
			.fixedFields(Map.of(60, FixedField.builder().label("ICODE2").value(icode2).build()))
			.build();
	}

	private static SierraItem copy(String id, String locationCode) {
		return SierraItem.builder()
			.id(id)
			.barcode("barcode-" + id)
			.statusCode("-")
			.locationCode(locationCode)
			.locationName("Location " + locationCode)
			.itemType("999")
			.holdCount(0)
			.deleted(false)
			.build();
	}
}
