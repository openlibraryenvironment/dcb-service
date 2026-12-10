package org.olf.dcb.api;

import static io.micronaut.http.HttpStatus.BAD_REQUEST;
import static io.micronaut.http.HttpStatus.INTERNAL_SERVER_ERROR;
import static java.util.UUID.randomUUID;
import static org.hamcrest.CoreMatchers.allOf;
import static org.hamcrest.CoreMatchers.is;
import static org.hamcrest.CoreMatchers.notNullValue;
import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.containsInAnyOrder;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.TestInstance.Lifecycle.PER_CLASS;
import static org.olf.dcb.core.model.DerivedLoanPolicy.GENERAL;
import static org.olf.dcb.core.model.DerivedLoanPolicy.UNKNOWN;
import static org.olf.dcb.test.PublisherUtils.singleValueFrom;
import static org.olf.dcb.test.matchers.AvailabilityResponseMatchers.hasAgency;
import static org.olf.dcb.test.matchers.AvailabilityResponseMatchers.hasAvailabilityDate;
import static org.olf.dcb.test.matchers.AvailabilityResponseMatchers.hasBarcode;
import static org.olf.dcb.test.matchers.AvailabilityResponseMatchers.hasCallNumber;
import static org.olf.dcb.test.matchers.AvailabilityResponseMatchers.hasCanonicalItemType;
import static org.olf.dcb.test.matchers.AvailabilityResponseMatchers.hasClusterRecordId;
import static org.olf.dcb.test.matchers.AvailabilityResponseMatchers.hasDecisionLogEntry;
import static org.olf.dcb.test.matchers.AvailabilityResponseMatchers.hasDueDate;
import static org.olf.dcb.test.matchers.AvailabilityResponseMatchers.hasHostLms;
import static org.olf.dcb.test.matchers.AvailabilityResponseMatchers.hasId;
import static org.olf.dcb.test.matchers.AvailabilityResponseMatchers.hasItems;
import static org.olf.dcb.test.matchers.AvailabilityResponseMatchers.hasLocalItemType;
import static org.olf.dcb.test.matchers.AvailabilityResponseMatchers.hasLocation;
import static org.olf.dcb.test.matchers.AvailabilityResponseMatchers.hasNoDueDate;
import static org.olf.dcb.test.matchers.AvailabilityResponseMatchers.hasNoErrors;
import static org.olf.dcb.test.matchers.AvailabilityResponseMatchers.hasNoHolds;
import static org.olf.dcb.test.matchers.AvailabilityResponseMatchers.hasNoItems;
import static org.olf.dcb.test.matchers.AvailabilityResponseMatchers.hasSourceHostLms;
import static org.olf.dcb.test.matchers.AvailabilityResponseMatchers.hasStatus;
import static org.olf.dcb.test.matchers.AvailabilityResponseMatchers.isNotRequestable;
import static org.olf.dcb.test.matchers.AvailabilityResponseMatchers.isRequestable;
import static org.olf.dcb.test.matchers.ItemMatchers.hasDerivedLoanPolicy;
import static org.olf.dcb.test.matchers.ItemMatchers.hasLocalId;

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
import org.olf.dcb.core.interaction.sierra.SierraApiFixtureProvider;
import org.olf.dcb.core.interaction.sierra.SierraItem;
import org.olf.dcb.core.interaction.sierra.SierraItemsAPIFixture;
import org.olf.dcb.core.interaction.sierra.SierraLocationLoanPolicy;
import org.olf.dcb.core.model.BibRecord;
import org.olf.dcb.storage.AlarmRepository;
import org.olf.dcb.test.AgencyFixture;
import org.olf.dcb.test.BibRecordFixture;
import org.olf.dcb.test.ClusterRecordFixture;
import org.olf.dcb.test.ConsortiumFixture;
import org.olf.dcb.test.HostLmsFixture;
import org.olf.dcb.test.ReferenceValueMappingFixture;

import io.micronaut.http.client.exceptions.HttpClientResponseException;
import jakarta.inject.Inject;
import lombok.SneakyThrows;
import services.k_int.interaction.sierra.SierraTestUtils;
import services.k_int.test.mockserver.MockServerMicronautTest;
import services.k_int.utils.UUIDUtils;

@MockServerMicronautTest
@TestInstance(PER_CLASS)
class LiveAvailabilityApiTests {
	private static final String CATALOGUING_HOST_LMS_CODE = "live-availability-cataloguing";
	private static final String CIRCULATING_HOST_LMS_CODE = "live-availability-circulating";

	private static final String SUPPLYING_AGENCY_CODE = "345test";
	private static final String SUPPLYING_AGENCY_NAME = "Test College";

	private static final String LOAN_POLICY_HOST_LMS_CODE = "sierra-loan-policy";
	private static final String MISCONFIGURED_HOST_LMS_CODE = "sierra-loan-policy-invalid";
	private static final String LOAN_POLICY_HOST = "sierra-loan-policy-tests.com";
	private static final String MISCONFIGURED_HOST = "sierra-loan-policy-invalid-tests.com";
	private static final String LOAN_POLICY_AGENCY_CODE = "westbrook";
	private static final String LOAN_POLICY_ALARM_CODE = "ILS." + MISCONFIGURED_HOST_LMS_CODE
		+ ".SIERRA_INVALID_LOCATION_LOAN_POLICY";

	@Inject
	private SierraApiFixtureProvider sierraApiFixtureProvider;

	@Inject
	private ClusterRecordFixture clusterRecordFixture;
	@Inject
	private BibRecordFixture bibRecordFixture;
	@Inject
	private HostLmsFixture hostLmsFixture;
	@Inject
	private ReferenceValueMappingFixture referenceValueMappingFixture;
	@Inject
	private AgencyFixture agencyFixture;
	@Inject
	private ConsortiumFixture consortiumFixture;

	@Inject
	private AlarmRepository alarmRepository;

	@Inject
	private LiveAvailabilityApiClient liveAvailabilityApiClient;

	private SierraItemsAPIFixture sierraItemsAPIFixture;
	private MockServerClient mockServerClient;

	@BeforeAll
	@SneakyThrows
	public void beforeAll(MockServerClient mockServerClient) {
		final var token = "test-token";
		final var host = "live-availability-api-tests.com";
		final var baseUrl = "https://" + host;
		final var key = "live-availability-key";
		final var secret = "live-availability-secret";

		SierraTestUtils.mockFor(mockServerClient, baseUrl)
			.setValidCredentials(key, secret, token, 3600);

		this.mockServerClient = mockServerClient;
		sierraItemsAPIFixture = sierraApiFixtureProvider.items(mockServerClient, host);

		hostLmsFixture.deleteAll();

		hostLmsFixture.createSierraHostLms(CATALOGUING_HOST_LMS_CODE, key, secret, baseUrl, "item");
		hostLmsFixture.createSierraHostLms(CIRCULATING_HOST_LMS_CODE, key, secret, baseUrl, "item");
		hostLmsFixture.clearRulesetNamesAsTheAdminUiDoes(CATALOGUING_HOST_LMS_CODE);
		hostLmsFixture.clearRulesetNamesAsTheAdminUiDoes(CIRCULATING_HOST_LMS_CODE);
	}

	@BeforeEach
	void beforeEach() {
		clusterRecordFixture.deleteAll();
		agencyFixture.deleteAll();
		referenceValueMappingFixture.deleteAll();
		consortiumFixture.deleteAll();

		consortiumFixture.createConsortium();
	}

	@Test
	void canProvideAListOfAvailableItems() {
		// Arrange
		final var clusterRecordId = randomUUID();
		final var sourceRecordId = "798472";

		defineClusterRecordWithSingleBib(clusterRecordId, sourceRecordId);

		final var locationCode = "ab6";

		sierraItemsAPIFixture.itemsForBibId("798472", List.of(
			SierraItem.builder()
				.id("1000002")
				.barcode("6565750674")
				.callNumber("BL221 .C48")
				.statusCode("-")
				.itemType("999")
				.locationCode(locationCode)
				.locationName("King 6th Floor")
				.suppressed(false)
				.deleted(false)
				.build(),
			SierraItem.builder()
				.id("1000001")
				.barcode("30800005238487")
				.callNumber("HD9787.U5 M43 1969")
				.statusCode("-")
				.dueDate(Instant.parse("2021-02-25T12:00:00Z"))
				.itemType("999")
				.locationCode(locationCode)
				.locationName("King 6th Floor")
				.build()
		));

		referenceValueMappingFixture.defineLocationToAgencyMapping(
			CATALOGUING_HOST_LMS_CODE, locationCode, SUPPLYING_AGENCY_CODE);

		agencyFixture.defineAgency(SUPPLYING_AGENCY_CODE, SUPPLYING_AGENCY_NAME,
			hostLmsFixture.findByCode(CIRCULATING_HOST_LMS_CODE));

		referenceValueMappingFixture.defineLocalToCanonicalItemTypeRangeMapping(
			CIRCULATING_HOST_LMS_CODE, 999, 999, "BKM");

		// Act
		final var report = liveAvailabilityApiClient.getAvailabilityReport(clusterRecordId);

		// Assert
		assertThat(report, allOf(
			notNullValue(),
			hasClusterRecordId(clusterRecordId),
			hasNoErrors(),
			hasItems(
				allOf(
					notNullValue(),
					hasId("1000002"),
					hasBarcode("6565750674"),
					hasCallNumber("BL221 .C48"),
					hasNoDueDate(),
					isRequestable(),
					hasStatus("AVAILABLE"),
					hasNoHolds(),
					hasAvailabilityDate(),
					hasLocalItemType("999"),
					hasCanonicalItemType("BKM"),
					hasLocation(locationCode, "King 6th Floor"),
					hasAgency(SUPPLYING_AGENCY_CODE, SUPPLYING_AGENCY_NAME),
					hasHostLms(CIRCULATING_HOST_LMS_CODE),
					hasSourceHostLms(CATALOGUING_HOST_LMS_CODE)
				),
				allOf(
					notNullValue(),
					hasId("1000001"),
					hasBarcode("30800005238487"),
					hasCallNumber("HD9787.U5 M43 1969"),
					hasDueDate("2021-02-25T12:00:00Z"),
					isNotRequestable(),
					hasStatus("CHECKED_OUT"),
					hasNoHolds(),
					hasAvailabilityDate(),
					hasLocalItemType("999"),
					hasCanonicalItemType("BKM"),
					hasLocation(locationCode, "King 6th Floor"),
					hasAgency(SUPPLYING_AGENCY_CODE, SUPPLYING_AGENCY_NAME),
					hasHostLms(CIRCULATING_HOST_LMS_CODE),
					hasSourceHostLms(CATALOGUING_HOST_LMS_CODE)
				)
			)
		));
	}

	@Test
	void shouldExcludeSuppressedItems() {
		// Arrange
		final var clusterRecordId = randomUUID();
		final var sourceRecordId = "364255";

		defineClusterRecordWithSingleBib(clusterRecordId, sourceRecordId);

		final var locationCode = "example-location";

		sierraItemsAPIFixture.itemsForBibId(sourceRecordId, List.of(
			SierraItem.builder()
				.id("3642679")
				.locationCode(locationCode)
				.locationName("Example Location")
				.suppressed(true)
				.deleted(false)
				.itemType("999")
				.build()));

		referenceValueMappingFixture.defineLocationToAgencyMapping(
			CATALOGUING_HOST_LMS_CODE, locationCode, SUPPLYING_AGENCY_CODE);

		agencyFixture.defineAgency(SUPPLYING_AGENCY_CODE, SUPPLYING_AGENCY_NAME,
			hostLmsFixture.findByCode(CIRCULATING_HOST_LMS_CODE));

		referenceValueMappingFixture.defineLocalToCanonicalItemTypeRangeMapping(
			CATALOGUING_HOST_LMS_CODE, 999, 999, "loanable-item");

		// Act
		final var report = liveAvailabilityApiClient.getAvailabilityReport(clusterRecordId);

		// Assert
		assertThat(report, allOf(
			notNullValue(),
			hasClusterRecordId(clusterRecordId),
			hasNoItems(),
			hasNoErrors()
		));
	}

	@Test
	void shouldExcludeDeletedItems() {
		// Arrange
		final var clusterRecordId = randomUUID();
		final var sourceRecordId = "728951";

		defineClusterRecordWithSingleBib(clusterRecordId, sourceRecordId);

		final var locationCode = "example-location";

		sierraItemsAPIFixture.itemsForBibId(sourceRecordId, List.of(
			SierraItem.builder()
				.id("98725178")
				.locationCode(locationCode)
				.locationName("Example Location")
				.suppressed(false)
				.deleted(true)
				.itemType("999")
				.build()));

		referenceValueMappingFixture.defineLocationToAgencyMapping(
			CATALOGUING_HOST_LMS_CODE, locationCode, SUPPLYING_AGENCY_CODE);

		agencyFixture.defineAgency(SUPPLYING_AGENCY_CODE, SUPPLYING_AGENCY_NAME,
			hostLmsFixture.findByCode(CIRCULATING_HOST_LMS_CODE));

		referenceValueMappingFixture.defineLocalToCanonicalItemTypeRangeMapping(
			CATALOGUING_HOST_LMS_CODE, 999, 999, "loanable-item");

		// Act
		final var report = liveAvailabilityApiClient.getAvailabilityReport(clusterRecordId);

		// Assert
		assertThat(report, allOf(
			notNullValue(),
			hasClusterRecordId(clusterRecordId),
			hasNoItems(),
			hasNoErrors()
		));
	}

	@Test
	void shouldFailWhenClusterRecordCannotBeFound() {
		// Arrange
		final var clusterRecordId = randomUUID();

		// Act
		final var exception = assertThrows(HttpClientResponseException.class,
			() -> liveAvailabilityApiClient.getAvailabilityReport(clusterRecordId));

		// Assert
		final var response = exception.getResponse();

		assertThat("Should return a bad request status", response.getStatus(), is(BAD_REQUEST));

		final var optionalBody = response.getBody(String.class);

		assertThat("Response should have body", optionalBody.isPresent(), is(true));
		assertThat("Body should contain error", optionalBody.get(),
			is("Cannot find cluster record for: " + clusterRecordId));
	}

	@Test
	void shouldFailWhenHostLmsCannotBeFoundForBib() {
		// Arrange
		final var clusterRecordId = randomUUID();
		final var bibRecordId = randomUUID();
		final var unknownHostId = randomUUID();

		final var clusterRecord = clusterRecordFixture.createClusterRecord(clusterRecordId, clusterRecordId);

		bibRecordFixture.createBibRecord(bibRecordId, unknownHostId,
			"7657673", clusterRecord);

		// Act
		final var exception = assertThrows(HttpClientResponseException.class,
			() -> liveAvailabilityApiClient.getAvailabilityReport(clusterRecordId));

		// Assert
		final var response = exception.getResponse();

		assertThat("Should return a server error status", response.getStatus(), is(INTERNAL_SERVER_ERROR));

		final var optionalBody = response.getBody(String.class);

		assertThat("Response should have body", optionalBody.isPresent(), is(true));
		assertThat("Body should contain error", optionalBody.get(),
			is("No Host LMS found for ID: " + unknownHostId));
	}

	@Test
	void shouldProvideEmptyReportWhenClusterRecordHasNoContributingBibs() {
		// Arrange
		final var clusterRecordId = randomUUID();

		clusterRecordFixture.createClusterRecord(clusterRecordId, clusterRecordId);

		// Act
		final var report = liveAvailabilityApiClient.getAvailabilityReport(clusterRecordId);

		// Assert
		assertThat(report, allOf(
			notNullValue(),
			hasClusterRecordId(clusterRecordId),
			hasNoItems(),
			hasNoErrors()
		));
	}

	private void defineClusterRecordWithSingleBib(UUID clusterRecordId, String sourceRecordId) {
		defineClusterRecordWithSingleBib(clusterRecordId, sourceRecordId, CATALOGUING_HOST_LMS_CODE);
	}

	private void defineClusterRecordWithSingleBib(UUID clusterRecordId, String sourceRecordId,
		String hostLmsCode) {

		final var clusterRecord = clusterRecordFixture.createClusterRecord(
			clusterRecordId, clusterRecordId);

		final var hostLms = hostLmsFixture.findByCode(hostLmsCode);

		final var sourceSystemId = hostLms.getId();

		bibRecordFixture.createBibRecord(randomUUID(), sourceSystemId,
			sourceRecordId, clusterRecord);
	}

	@Test
	void aCopyAtAReferenceOnlyLocationIsShownButNotOfferedAndSaysWhy() {
		final var sierraItemsAPIFixture = loanPolicySierra(LOAN_POLICY_HOST_LMS_CODE, LOAN_POLICY_HOST,
			Map.of("ref", "REFERENCE_ONLY"));

		final var clusterRecordId = randomUUID();
		defineClusterRecordWithSingleBib(clusterRecordId, "5501", LOAN_POLICY_HOST_LMS_CODE);

		sierraItemsAPIFixture.itemsForBibId("5501", List.of(
			copy("5501-1", "ref  "), copy("5501-2", "mainf")));

		referenceValueMappingFixture.defineLocationToAgencyMapping(
			LOAN_POLICY_HOST_LMS_CODE, "ref", LOAN_POLICY_AGENCY_CODE);
		referenceValueMappingFixture.defineLocationToAgencyMapping(
			LOAN_POLICY_HOST_LMS_CODE, "mainf", LOAN_POLICY_AGENCY_CODE);
		agencyFixture.defineAgency(LOAN_POLICY_AGENCY_CODE, "Westbrook University",
			hostLmsFixture.findByCode(LOAN_POLICY_HOST_LMS_CODE));
		referenceValueMappingFixture.defineLocalToCanonicalItemTypeRangeMapping(
			LOAN_POLICY_HOST_LMS_CODE, 999, 999, "BKM");

		final var report = liveAvailabilityApiClient.getAvailabilityReport(clusterRecordId);

		assertThat(report, allOf(
			hasNoErrors(),
			hasItems(
				allOf(hasId("5501-1"), isNotRequestable(), hasDecisionLogEntry(
					"LoanPolicy REFERENCE_ONLY because location ref is mapped to it in location-loan-policies")),
				allOf(hasId("5501-2"), isRequestable()))));
	}

	@Test
	void aLocationMappedToSomethingThatIsNotALoanPolicyGivesUnknownAndRaisesOneAlarm() {
		final var sierraItemsAPIFixture = loanPolicySierra(MISCONFIGURED_HOST_LMS_CODE, MISCONFIGURED_HOST,
			Map.of("ref", "REFERENCE"));
		singleValueFrom(alarmRepository.delete(UUIDUtils.generateAlarmId(LOAN_POLICY_ALARM_CODE)));

		sierraItemsAPIFixture.itemsForBibId("5502", List.of(
			copy("5502-1", "ref"), copy("5502-2", "ref"), copy("5502-3", "mainf")));

		final var items = singleValueFrom(hostLmsFixture.createClient(MISCONFIGURED_HOST_LMS_CODE)
			.getItems(BibRecord.builder().sourceRecordId("5502").build()));

		assertThat(items, containsInAnyOrder(
			allOf(hasLocalId("5502-1"), hasDerivedLoanPolicy(UNKNOWN)),
			allOf(hasLocalId("5502-2"), hasDerivedLoanPolicy(UNKNOWN)),
			allOf(hasLocalId("5502-3"), hasDerivedLoanPolicy(GENERAL))));

		// Raised as part of reading the copies, so it is there as soon as they are
		final var alarm = singleValueFrom(alarmRepository.findByCode(LOAN_POLICY_ALARM_CODE));

		assertThat(alarm, is(notNullValue()));
		assertThat(alarm.getAlarmDetails().get("invalidLocationLoanPolicies"), is(List.of("ref=REFERENCE")));
	}

	private SierraItemsAPIFixture loanPolicySierra(String hostLmsCode, String host,
		Map<String, Object> locationLoanPolicies) {

		final var baseUrl = "https://" + host;

		SierraTestUtils.mockFor(mockServerClient, baseUrl)
			.setValidCredentials("loan-policy-key", "loan-policy-secret", "loan-policy-token", 3600);

		final var config = new HashMap<String, Object>();
		config.put("key", "loan-policy-key");
		config.put("secret", "loan-policy-secret");
		config.put("base-url", baseUrl);
		config.put("default-agency-code", LOAN_POLICY_AGENCY_CODE);
		config.put(SierraLocationLoanPolicy.SETTING, locationLoanPolicies);
		hostLmsFixture.createSierraHostLms(hostLmsCode, config);

		return sierraApiFixtureProvider.items(mockServerClient, host);
	}

	private static SierraItem copy(String id, String locationCode) {
		return SierraItem.builder()
			.id(id)
			.barcode("barcode-" + id)
			.statusCode("-")
			.locationCode(locationCode)
			.locationName("Location " + locationCode.strip())
			.itemType("999")
			.holdCount(0)
			.suppressed(false)
			.deleted(false)
			.build();
	}
}
