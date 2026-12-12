package org.olf.dcb.request.fulfilment;

import static java.util.UUID.randomUUID;
import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.containsInAnyOrder;
import static org.junit.jupiter.api.TestInstance.Lifecycle.PER_CLASS;
import static org.olf.dcb.test.IdentifierGenerator.generateBarcode;
import static org.olf.dcb.test.IdentifierGenerator.generateNumericLocalId;
import static org.olf.dcb.test.IdentifierGenerator.generateNumericLocalIdAsString;
import static org.olf.dcb.test.PublisherUtils.singleValueFrom;
import static org.olf.dcb.utils.PropertyAccessUtils.getValueOrNull;

import static org.olf.dcb.core.model.FunctionalSettingType.SELECT_UNAVAILABLE_ITEMS;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.hamcrest.Matcher;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.mockserver.client.MockServerClient;
import org.olf.dcb.core.clustering.model.ClusterRecord;
import org.olf.dcb.core.interaction.sierra.SierraApiFixtureProvider;
import org.olf.dcb.core.interaction.sierra.SierraItem;
import org.olf.dcb.core.interaction.sierra.SierraItemsAPIFixture;
import org.olf.dcb.core.interaction.sierra.SierraPatronsAPIFixture;
import org.olf.dcb.core.model.DataAgency;
import org.olf.dcb.core.model.DataHostLms;
import org.olf.dcb.core.model.Location;
import org.olf.dcb.request.fulfilment.PlacePatronRequestCommand.Citation;
import org.olf.dcb.request.fulfilment.PlacePatronRequestCommand.PickupLocation;
import org.olf.dcb.request.fulfilment.PlacePatronRequestCommand.Requestor;
import org.olf.dcb.test.ConsortiumFixture;
import org.olf.dcb.test.AgencyFixture;
import org.olf.dcb.test.BibRecordFixture;
import org.olf.dcb.test.ClusterRecordFixture;
import org.olf.dcb.test.HostLmsFixture;
import org.olf.dcb.test.LocationFixture;
import org.olf.dcb.test.ReferenceValueMappingFixture;

import io.micronaut.context.annotation.Property;
import jakarta.inject.Inject;
import lombok.SneakyThrows;
import lombok.extern.slf4j.Slf4j;
import services.k_int.interaction.sierra.FixedField;
import services.k_int.interaction.sierra.SierraTestUtils;
import services.k_int.interaction.sierra.patrons.SierraPatronRecord;
import services.k_int.test.mockserver.MockServerMicronautTest;

@Slf4j
@MockServerMicronautTest
@TestInstance(PER_CLASS)
@Property(name = "dcb.requests.preflight-checks.resolve-patron-request.enabled", value = "true")
class ResolvePatronRequestPreflightCheckTests extends AbstractPreflightCheckTests {
	private final String CATALOGUING_HOST_LMS_CODE = "resolution-cataloguing";
	private final String CIRCULATING_HOST_LMS_CODE = "resolution-circulating";
	private final String BORROWING_HOST_LMS_CODE = "resolution-borrowing";

	private final String BORROWING_AGENCY_CODE = "borrowing-agency";
	private final String SUPPLYING_AGENCY_CODE = "supplying-agency";

	private final String ITEM_LOCATION_CODE = "item-location";

	@Inject
	private ResolvePatronRequestPreflightCheck check;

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
	private LocationFixture locationFixture;

	@Inject
	private ConsortiumFixture consortiumFixture;

	private SierraItemsAPIFixture sierraItemsAPIFixture;
	private SierraPatronsAPIFixture sierraPatronsAPIFixture;

	private DataHostLms cataloguingHostLms;
	private Location pickupLocation;

	@BeforeAll
	@SneakyThrows
	public void beforeAll(MockServerClient mockServerClient) {
		final String HOST_LMS_BASE_URL = "https://resolution-service-tests.com";
		final String HOST_LMS_TOKEN = "resolution-system-token";
		final String HOST_LMS_KEY = "resolution-system-key";
		final String HOST_LMS_SECRET = "resolution-system-secret";

		SierraTestUtils.mockFor(mockServerClient, HOST_LMS_BASE_URL)
			.setValidCredentials(HOST_LMS_KEY, HOST_LMS_SECRET, HOST_LMS_TOKEN, 3600);

		sierraItemsAPIFixture = sierraApiFixtureProvider.items(mockServerClient, null);
		sierraPatronsAPIFixture = sierraApiFixtureProvider.patrons(mockServerClient, null);

		hostLmsFixture.deleteAll();

		hostLmsFixture.createSierraHostLms(CATALOGUING_HOST_LMS_CODE, HOST_LMS_KEY,
			HOST_LMS_SECRET, HOST_LMS_BASE_URL, "item");

		cataloguingHostLms = hostLmsFixture.findByCode(CATALOGUING_HOST_LMS_CODE);

		hostLmsFixture.createSierraHostLms(CIRCULATING_HOST_LMS_CODE, "",
			"", "http://some-system", "item");

		hostLmsFixture.createSierraHostLms(BORROWING_HOST_LMS_CODE,
			HOST_LMS_KEY, HOST_LMS_SECRET, HOST_LMS_BASE_URL, "item");
	}

	@BeforeEach
	void beforeEach() {
		consortiumFixture.deleteAll();
		clusterRecordFixture.deleteAll();
		referenceValueMappingFixture.deleteAll();
		locationFixture.deleteAll();
		agencyFixture.deleteAll();

		referenceValueMappingFixture.defineLocationToAgencyMapping(
			CATALOGUING_HOST_LMS_CODE, ITEM_LOCATION_CODE, SUPPLYING_AGENCY_CODE);

		final var borrowingAgency = agencyFixture.defineAgency(BORROWING_AGENCY_CODE,
			BORROWING_AGENCY_CODE, hostLmsFixture.findByCode(BORROWING_HOST_LMS_CODE));

		agencyFixture.defineAgency(SUPPLYING_AGENCY_CODE, SUPPLYING_AGENCY_CODE,
			hostLmsFixture.findByCode(CIRCULATING_HOST_LMS_CODE));

		pickupLocation = locationFixture.createPickupLocation(borrowingAgency);
	}

	@Test
	void shouldPassWhenAnItemCanBeSelected() {
		// Arrange
		final var bibRecordId = randomUUID();

		final var clusterRecord = clusterRecordFixture.createClusterRecord(randomUUID(), bibRecordId);

		final var sourceRecordId = generateNumericLocalIdAsString();

		bibRecordFixture.createBibRecord(bibRecordId, cataloguingHostLms.getId(),
				sourceRecordId, clusterRecord);

		final var onlyAvailableItemId = generateNumericLocalIdAsString();
		final var onlyAvailableItemBarcode = generateBarcode();

		referenceValueMappingFixture.defineLocalToCanonicalItemTypeRangeMapping(
			"resolution-cataloguing", 1, 1, "loanable-item");

		sierraItemsAPIFixture.itemsForBibId(sourceRecordId, List.of(
			availableItem(onlyAvailableItemId, onlyAvailableItemBarcode, ITEM_LOCATION_CODE)
		));

		final var localPatronId = definePatron(generateNumericLocalIdAsString());

		// Act
		final var command = PlacePatronRequestCommand.builder()
			.requestor(Requestor.builder()
				.localSystemCode(BORROWING_HOST_LMS_CODE)
				.localId(localPatronId)
				.build())
			.citation(Citation.builder()
				.bibClusterId(clusterRecord.getId())
				.build())
			.pickupLocation(PickupLocation.builder()
				.code(getValueOrNull(pickupLocation, Location::getId, UUID::toString))
				.build())
			.build();

		final var results = check(command);

		// Assert
		assertThat(results, containsInAnyOrder(passedCheck()));
	}

	@Test
	void shouldFailWhenNoItemCanBeSelected() {
		// Arrange
		final var bibRecordId = randomUUID();

		final var clusterRecord = clusterRecordFixture.createClusterRecord(randomUUID(), bibRecordId);

		final var clusterRecordId = clusterRecord.getId();

		final var sourceRecordId = generateNumericLocalIdAsString();

		bibRecordFixture.createBibRecord(bibRecordId, cataloguingHostLms.getId(),
			sourceRecordId, clusterRecord);

		sierraItemsAPIFixture.zeroItemsResponseForBibId(sourceRecordId);

		final var localPatronId = generateNumericLocalIdAsString();

		definePatron(localPatronId);

		// Act
		final var command = PlacePatronRequestCommand.builder()
			.requestor(Requestor.builder()
				.localSystemCode(BORROWING_HOST_LMS_CODE)
				.localId(localPatronId)
				.build())
			.citation(Citation.builder()
				.bibClusterId(clusterRecordId)
				.build())
			.pickupLocation(PickupLocation.builder()
				.code(getValueOrNull(pickupLocation, Location::getId, UUID::toString))
				.build())
			.build();

		final var results = check(command);

		// Assert
		assertThat(results, containsInAnyOrder(
			failedCheck("NO_ITEM_SELECTABLE_FOR_REQUEST",
				"Patron request for cluster record \"%s\" could not be resolved to an item"
					.formatted(clusterRecordId))
		));
	}

	@Test
	void shouldPassWhenACopyStatesTheRequestedVolume() {
		final var clusterRecord = clusterWithItems(volumeItem("v.2", ITEM_LOCATION_CODE));

		assertThat(check(volumeRequest(clusterRecord.getId(), "Vol. 2")), containsInAnyOrder(passedCheck()));
	}

	@Test
	void shouldSayTheVolumeCannotBeFoundWhenNoCopyStatesIt() {
		final var clusterRecord = clusterWithItems(volumeItem("v.1", ITEM_LOCATION_CODE));

		assertThat(check(volumeRequest(clusterRecord.getId(), "v.2")), containsInAnyOrder(
			failedCheck("REQUESTED_VOLUME_NOT_FOUND", "No copy states volume \"v2\" (1 copies checked)")));
	}

	@Test
	void shouldGiveTheOrdinaryRefusalWhenTheCopyStatingTheVolumeCannotBeSupplied() {
		final var itemLocationCode = "borrowing-location";
		final var clusterRecord = clusterWithItems(volumeItem("v.2", itemLocationCode));

		referenceValueMappingFixture.defineLocationToAgencyMapping(BORROWING_HOST_LMS_CODE,
			itemLocationCode, BORROWING_AGENCY_CODE);

		assertThat(check(volumeRequest(clusterRecord.getId(), "v.2")), containsInAnyOrder(
			failedCheck("NO_ITEM_SELECTABLE_FOR_REQUEST",
				"Patron request for cluster record \"%s\" could not be resolved to an item"
					.formatted(clusterRecord.getId()))));
	}

	@Test
	void shouldFailWhenOnlyItemIsFromSameAgencyAsBorrower() {
		// Arrange
		final var bibRecordId = randomUUID();

		final var clusterRecord = clusterRecordFixture.createClusterRecord(randomUUID(), bibRecordId);

		final var clusterRecordId = clusterRecord.getId();

		final var sourceRecordId = generateNumericLocalIdAsString();

		bibRecordFixture.createBibRecord(bibRecordId, cataloguingHostLms.getId(),
			sourceRecordId, clusterRecord);

		final var onlyAvailableItemId = generateNumericLocalIdAsString();
		final var onlyAvailableItemBarcode = generateBarcode();
		final var itemLocationCode = "borrowing-location";

		sierraItemsAPIFixture.itemsForBibId(sourceRecordId, List.of(
			availableItem(onlyAvailableItemId, onlyAvailableItemBarcode, itemLocationCode)
		));

		referenceValueMappingFixture.defineLocationToAgencyMapping(BORROWING_HOST_LMS_CODE,
			itemLocationCode, BORROWING_AGENCY_CODE);

		final var localPatronId = generateNumericLocalIdAsString();

		definePatron(localPatronId);

		// Act
		final var command = PlacePatronRequestCommand.builder()
			.requestor(Requestor.builder()
				.localSystemCode(BORROWING_HOST_LMS_CODE)
				.localId(localPatronId)
				.build())
			.citation(Citation.builder()
				.bibClusterId(clusterRecordId)
				.build())
			.pickupLocation(PickupLocation.builder()
				.code(getValueOrNull(pickupLocation, Location::getId, UUID::toString))
				.build())
			.build();

		final var results = check(command);

		// Assert
		assertThat(results, containsInAnyOrder(
			failedCheck("NO_ITEM_SELECTABLE_FOR_REQUEST",
				"Patron request for cluster record \"%s\" could not be resolved to an item"
					.formatted(clusterRecordId))
		));
	}

	@Test
	void shouldFailAnExpeditedCheckoutOfACopyThatIsNotAvailable() {
		// Arrange: with unavailable items selectable, resolution would choose the copy on loan
		consortiumFixture.enableSetting(SELECT_UNAVAILABLE_ITEMS);

		final var bibRecordId = randomUUID();

		final var clusterRecord = clusterRecordFixture.createClusterRecord(randomUUID(), bibRecordId);

		final var sourceRecordId = generateNumericLocalIdAsString();

		bibRecordFixture.createBibRecord(bibRecordId, cataloguingHostLms.getId(),
			sourceRecordId, clusterRecord);

		final var onLoanItemId = generateNumericLocalIdAsString();

		referenceValueMappingFixture.defineLocalToCanonicalItemTypeRangeMapping(
			"resolution-cataloguing", 1, 1, "loanable-item");

		sierraItemsAPIFixture.itemsForBibId(sourceRecordId, List.of(
			SierraItem.builder()
				.id(onLoanItemId)
				.barcode(generateBarcode())
				.locationCode(ITEM_LOCATION_CODE)
				.statusCode("-")
				// A Sierra item with a due date is on loan
				.dueDate(Instant.now().plus(3, ChronoUnit.HOURS))
				.itemType("1")
				.fixedFields(Map.of(61, FixedField.builder().value("1").build()))
				.build()));

		final var localPatronId = definePatron(generateNumericLocalIdAsString());

		// Act
		final var command = PlacePatronRequestCommand.builder()
			.requestor(Requestor.builder()
				.localSystemCode(BORROWING_HOST_LMS_CODE)
				.localId(localPatronId)
				.build())
			.citation(Citation.builder()
				.bibClusterId(clusterRecord.getId())
				.build())
			.item(PlacePatronRequestCommand.Item.builder()
				.localId(onLoanItemId)
				.agencyCode(SUPPLYING_AGENCY_CODE)
				.localSystemCode(CIRCULATING_HOST_LMS_CODE)
				.build())
			.isExpeditedRequest(true)
			.pickupLocation(PickupLocation.builder()
				.code(getValueOrNull(pickupLocation, Location::getId, UUID::toString))
				.build())
			.build();

		final var results = check(command);

		// Assert
		assertThat(results, containsInAnyOrder(
			failedCheck("ITEM_NOT_AVAILABLE",
				"Item %s is not available to check out".formatted(onLoanItemId))));
	}

	@Test
	void shouldFailAnExpeditedCheckoutOfAnAvailableCopyHeldForSomeoneElse() {
		// Arrange: FOLIO reports "Awaiting pickup" and "Paged" copies as available, with their holds,
		// and with unavailable items selectable, resolution would choose one
		consortiumFixture.enableSetting(SELECT_UNAVAILABLE_ITEMS);

		final var bibRecordId = randomUUID();

		final var clusterRecord = clusterRecordFixture.createClusterRecord(randomUUID(), bibRecordId);

		final var sourceRecordId = generateNumericLocalIdAsString();

		bibRecordFixture.createBibRecord(bibRecordId, cataloguingHostLms.getId(),
			sourceRecordId, clusterRecord);

		final var heldItemId = generateNumericLocalIdAsString();

		referenceValueMappingFixture.defineLocalToCanonicalItemTypeRangeMapping(
			"resolution-cataloguing", 1, 1, "loanable-item");

		sierraItemsAPIFixture.itemsForBibId(sourceRecordId, List.of(
			SierraItem.builder()
				.id(heldItemId)
				.barcode(generateBarcode())
				.locationCode(ITEM_LOCATION_CODE)
				.statusCode("-")
				.holdCount(1)
				.itemType("1")
				.fixedFields(Map.of(61, FixedField.builder().value("1").build()))
				.build()));

		final var localPatronId = definePatron(generateNumericLocalIdAsString());

		// Act
		final var command = PlacePatronRequestCommand.builder()
			.requestor(Requestor.builder()
				.localSystemCode(BORROWING_HOST_LMS_CODE)
				.localId(localPatronId)
				.build())
			.citation(Citation.builder()
				.bibClusterId(clusterRecord.getId())
				.build())
			.item(PlacePatronRequestCommand.Item.builder()
				.localId(heldItemId)
				.agencyCode(SUPPLYING_AGENCY_CODE)
				.localSystemCode(CIRCULATING_HOST_LMS_CODE)
				.build())
			.isExpeditedRequest(true)
			.pickupLocation(PickupLocation.builder()
				.code(getValueOrNull(pickupLocation, Location::getId, UUID::toString))
				.build())
			.build();

		final var results = check(command);

		// Assert
		assertThat(results, containsInAnyOrder(
			failedCheck("ITEM_NOT_AVAILABLE",
				"Item %s is held for another patron".formatted(heldItemId))));
	}

	@Test
	void shouldFailWhenOnlyItemIsNotManuallySelected() {
		// Arrange
		final var bibRecordId = randomUUID();

		final var clusterRecord = clusterRecordFixture.createClusterRecord(randomUUID(), bibRecordId);

		final var clusterRecordId = clusterRecord.getId();

		final var sourceRecordId = generateNumericLocalIdAsString();

		bibRecordFixture.createBibRecord(bibRecordId, cataloguingHostLms.getId(),
			sourceRecordId, clusterRecord);

		final var onlyAvailableItemId = generateNumericLocalIdAsString();
		final var onlyAvailableItemBarcode = generateBarcode();

		referenceValueMappingFixture.defineLocalToCanonicalItemTypeRangeMapping(
			"resolution-cataloguing", 1, 1, "loanable-item");

		sierraItemsAPIFixture.itemsForBibId(sourceRecordId, List.of(
			availableItem(onlyAvailableItemId, onlyAvailableItemBarcode, ITEM_LOCATION_CODE)
		));

		final var localPatronId = generateNumericLocalIdAsString();

		definePatron(localPatronId);

		// Act
		final var command = PlacePatronRequestCommand.builder()
			.requestor(Requestor.builder()
				.localSystemCode(BORROWING_HOST_LMS_CODE)
				.localId(localPatronId)
				.build())
			.citation(Citation.builder()
				.bibClusterId(clusterRecordId)
				.build())
			.item(PlacePatronRequestCommand.Item.builder()
				.localId(generateNumericLocalIdAsString())
				.agencyCode(SUPPLYING_AGENCY_CODE)
				.localSystemCode(CIRCULATING_HOST_LMS_CODE)
				.build())
			.pickupLocation(PickupLocation.builder()
				.code(getValueOrNull(pickupLocation, Location::getId, UUID::toString))
				.build())
			.build();

		final var results = check(command);

		// Assert
		assertThat(results, containsInAnyOrder(
			failedCheck("NO_ITEM_SELECTABLE_FOR_REQUEST",
				"Patron request for cluster record \"%s\" could not be resolved to an item"
					.formatted(clusterRecordId))
		));
	}

	@Test
	void shouldFailWhenClusterRecordCannotBeFound() {
		// Arrange
		final var clusterRecordId = randomUUID();

		final var localPatronId = generateNumericLocalIdAsString();

		definePatron(localPatronId);

		// Act
		final var command = PlacePatronRequestCommand.builder()
			.requestor(Requestor.builder()
				.localSystemCode(BORROWING_HOST_LMS_CODE)
				.localId(localPatronId)
				.build())
			.citation(Citation.builder()
				.bibClusterId(clusterRecordId)
				.build())
			.pickupLocation(PickupLocation.builder()
				.code(getValueOrNull(pickupLocation, Location::getId, UUID::toString))
				.build())
			.build();

		final var results = check(command);

		// Assert
		assertThat(results, containsInAnyOrder(
			failedClusterRecordNotFoundCheck(clusterRecordId)
		));
	}

	@Test
	void shouldFailWhenClusterRecordIsDeleted() {
		// Arrange
		final var clusterRecordId = randomUUID();

		final var clusterRecord = ClusterRecord.builder()
			.id(clusterRecordId)
			.title("Brain of the Firm")
			.isDeleted(true)
			.build();

		clusterRecordFixture.createClusterRecord(clusterRecord);

		final var localPatronId = generateNumericLocalIdAsString();

		definePatron(localPatronId);

		// Act
		final var command = PlacePatronRequestCommand.builder()
			.requestor(Requestor.builder()
				.localSystemCode(BORROWING_HOST_LMS_CODE)
				.localId(localPatronId)
				.build())
			.citation(Citation.builder()
				.bibClusterId(clusterRecordId)
				.build())
			.pickupLocation(PickupLocation.builder()
				.code(getValueOrNull(pickupLocation, Location::getId, UUID::toString))
				.build())
			.build();

		final var results = check(command);

		// Assert
		assertThat(results, containsInAnyOrder(
			failedClusterRecordNotFoundCheck(clusterRecordId)
		));
	}

	@Test
	void shouldFailWhenPatronCannotBeFoundInHostLms() {
		// Arrange
		final var bibRecordId = randomUUID();

		final var clusterRecord = clusterRecordFixture.createClusterRecord(randomUUID(), bibRecordId);

		final var clusterRecordId = clusterRecord.getId();

		final var sourceRecordId = generateNumericLocalIdAsString();

		bibRecordFixture.createBibRecord(bibRecordId, cataloguingHostLms.getId(),
			sourceRecordId, clusterRecord);

		final var localPatronId = generateNumericLocalIdAsString();

		sierraPatronsAPIFixture.noRecordsFoundWhenGettingPatronByLocalId(localPatronId);
		sierraPatronsAPIFixture.patronNotFoundResponse("u", localPatronId);

		// Act
		final var command = PlacePatronRequestCommand.builder()
			.requestor(Requestor.builder()
				.localSystemCode(BORROWING_HOST_LMS_CODE)
				.localId(localPatronId)
				.build())
			.citation(Citation.builder()
				.bibClusterId(clusterRecordId)
				.build())
			.pickupLocation(PickupLocation.builder()
				.code(getValueOrNull(pickupLocation, Location::getId, UUID::toString))
				.build())
			.build();

		final var results = check(command);

		// Assert
		assertThat(results, containsInAnyOrder(
			failedCheck("PATRON_NOT_FOUND",
				"Patron is not recognised in \"%s\"".formatted(BORROWING_HOST_LMS_CODE))
		));
	}

	@Test
	void shouldFailWhenPatronIsNotAssociatedWithAgency() {
		// Arrange
		final var bibRecordId = randomUUID();

		final var clusterRecord = clusterRecordFixture.createClusterRecord(randomUUID(), bibRecordId);

		final var clusterRecordId = clusterRecord.getId();

		final var sourceRecordId = generateNumericLocalIdAsString();

		bibRecordFixture.createBibRecord(bibRecordId, cataloguingHostLms.getId(),
			sourceRecordId, clusterRecord);

		final var localPatronId = generateNumericLocalIdAsString();
		final var localPatronType = 15;

		sierraPatronsAPIFixture.mockGetPatronById(localPatronId,
			SierraPatronRecord.builder()
				.id(Integer.parseInt(localPatronId))
				.patronType(localPatronType)
				.homeLibraryCode("home-library")
				.barcodes(List.of(generateBarcode()))
				.names(List.of("Bob"))
				.build());

		referenceValueMappingFixture.defineNumericPatronTypeRangeMapping(
			BORROWING_HOST_LMS_CODE, localPatronType, localPatronType, "DCB", "UNDERGRAD");

		// Act
		final var command = PlacePatronRequestCommand.builder()
			.requestor(Requestor.builder()
				.localSystemCode(BORROWING_HOST_LMS_CODE)
				.localId(localPatronId)
				.build())
			.citation(Citation.builder()
				.bibClusterId(clusterRecordId)
				.build())
			.pickupLocation(PickupLocation.builder()
				.code(getValueOrNull(pickupLocation, Location::getId, UUID::toString))
				.build())
			.build();

		final var results = check(command);

		// Assert
		assertThat(results, containsInAnyOrder(
			failedCheck("PATRON_NOT_ASSOCIATED_WITH_AGENCY",
				"Patron with home library code \"%s\" from \"%s\" is not associated with an agency"
					.formatted("home-library", BORROWING_HOST_LMS_CODE))
		));
	}

	@Test
	void shouldFailWhenLocalPatronTypeIsNotMappedToCanonicalPatronType() {
		// Arrange
		final var bibRecordId = randomUUID();

		final var clusterRecord = clusterRecordFixture.createClusterRecord(randomUUID(), bibRecordId);

		final var clusterRecordId = clusterRecord.getId();

		final var sourceRecordId = generateNumericLocalIdAsString();

		bibRecordFixture.createBibRecord(bibRecordId, cataloguingHostLms.getId(),
			sourceRecordId, clusterRecord);

		final var localPatronId = generateNumericLocalIdAsString();
		final var unmappedLocalPatronType = 35;
		final var homeLibraryCode = "home-library";

		sierraPatronsAPIFixture.mockGetPatronById(localPatronId,
			SierraPatronRecord.builder()
				.id(Integer.parseInt(localPatronId))
				.patronType(unmappedLocalPatronType)
				.homeLibraryCode(homeLibraryCode)
				.barcodes(List.of(generateBarcode()))
				.names(List.of("Bob"))
				.build());

		referenceValueMappingFixture.defineLocationToAgencyMapping(BORROWING_HOST_LMS_CODE,
			homeLibraryCode, BORROWING_AGENCY_CODE);

		// Act
		final var command = PlacePatronRequestCommand.builder()
			.requestor(Requestor.builder()
				.localSystemCode(BORROWING_HOST_LMS_CODE)
				.localId(localPatronId)
				.build())
			.citation(Citation.builder()
				.bibClusterId(clusterRecordId)
				.build())
			.pickupLocation(PickupLocation.builder()
				.code(getValueOrNull(pickupLocation, Location::getId, UUID::toString))
				.build())
			.build();

		final var results = check(command);

		// Assert
		assertThat(results, containsInAnyOrder(
			failedCheck("PATRON_TYPE_NOT_MAPPED",
				"Local patron type \"%d\" from \"%s\" is not mapped to a DCB canonical patron type"
					.formatted(unmappedLocalPatronType, BORROWING_HOST_LMS_CODE))
		));
	}

	@Test
	void shouldFailWhenNoLocalPatronTypeIsDefined() {
		// Arrange
		final var bibRecordId = randomUUID();

		final var clusterRecord = clusterRecordFixture.createClusterRecord(randomUUID(), bibRecordId);

		final var clusterRecordId = clusterRecord.getId();

		final var sourceRecordId = generateNumericLocalIdAsString();

		bibRecordFixture.createBibRecord(bibRecordId, cataloguingHostLms.getId(),
			sourceRecordId, clusterRecord);

		final var localPatronId = generateNumericLocalIdAsString();
		final var homeLibraryCode = "home-library";

		sierraPatronsAPIFixture.mockGetPatronById(localPatronId,
			SierraPatronRecord.builder()
				.id(Integer.parseInt(localPatronId))
				.homeLibraryCode(homeLibraryCode)
				.barcodes(List.of(generateBarcode()))
				.names(List.of("Bob"))
				.build());

		referenceValueMappingFixture.defineLocationToAgencyMapping(BORROWING_HOST_LMS_CODE,
			homeLibraryCode, BORROWING_AGENCY_CODE);

		// Act
		final var command = PlacePatronRequestCommand.builder()
			.requestor(Requestor.builder()
				.localSystemCode(BORROWING_HOST_LMS_CODE)
				.localId(localPatronId)
				.build())
			.citation(Citation.builder()
				.bibClusterId(clusterRecordId)
				.build())
			.pickupLocation(PickupLocation.builder()
				.code(getValueOrNull(pickupLocation, Location::getId, UUID::toString))
				.build())
			.build();

		final var results = check(command);

		// Assert
		assertThat(results, containsInAnyOrder(
			failedCheck("LOCAL_PATRON_TYPE_IS_NON_NUMERIC",
				"Local patron from \"%s\" has non-numeric patron type \"null\""
					.formatted(BORROWING_HOST_LMS_CODE))
		));
	}

	@Test
	void shouldFailWhenHostLmsIsNotRecognised() {
		// Arrange
		final var unknownHostLmsCode = "unknown-host-lms";

		// Act
		final var command = PlacePatronRequestCommand.builder()
			.requestor(Requestor.builder()
				.localSystemCode(unknownHostLmsCode)
				.localId(generateNumericLocalIdAsString())
				.build())
			.citation(Citation.builder()
				.bibClusterId(randomUUID())
				.build())
			.pickupLocation(PickupLocation.builder()
				.code(getValueOrNull(pickupLocation, Location::getId, UUID::toString))
				.build())
			.build();

		final var results = check(command);

		// Assert
		assertThat(results, containsInAnyOrder(
			failedCheck("UNKNOWN_BORROWING_HOST_LMS",
				"\"%s\" is not a recognised Host LMS".formatted(unknownHostLmsCode))
		));
	}

	@Test
	void shouldFailWhenPickupLocationIsUnknown() {
		// Arrange
		final var localPatronId = definePatron(generateNumericLocalIdAsString());

		// Act
		final var unknownPickupLocationId = randomUUID().toString();

		final var command = PlacePatronRequestCommand.builder()
			.requestor(Requestor.builder()
				.localSystemCode(BORROWING_HOST_LMS_CODE)
				.localId(localPatronId)
				.build())
			.citation(Citation.builder()
				.bibClusterId(randomUUID())
				.build())
			.pickupLocation(PickupLocation.builder()
				.code(unknownPickupLocationId)
				.build())
			.build();

		final var results = check(command);

		// Assert
		assertThat(results, containsInAnyOrder(
			failedCheck("UNKNOWN_PICKUP_LOCATION_CODE",
				"\"%s\" is not a recognised pickup location code".formatted(unknownPickupLocationId))
		));
	}

	@Test
	void shouldFailWhenPickupLocationIsNotAssociatedWithAnAgency() {
		// Arrange
		final var localPatronId = definePatron(generateNumericLocalIdAsString());

		// Act
		final var pickupLocation = locationFixture.createPickupLocation(randomUUID(), "", "", null);

		final var command = PlacePatronRequestCommand.builder()
			.requestor(Requestor.builder()
				.localSystemCode(BORROWING_HOST_LMS_CODE)
				.localId(localPatronId)
				.build())
			.citation(Citation.builder()
				.bibClusterId(randomUUID())
				.build())
			.pickupLocation(PickupLocation.builder()
				.code(getValueOrNull(pickupLocation, Location::getId, UUID::toString))
				.build())
			.build();

		final var results = check(command);

		// Assert
		assertThat(results, containsInAnyOrder(
			failedCheck("UNKNOWN_PICKUP_LOCATION_AGENCY",
				"Pickup location \"%s\" is not associated with a known agency"
					.formatted(pickupLocation.getId()))
		));
	}

	@Test
	void shouldFailWhenPickupLocationIsAssociatedWithAnUnknownAgency() {
		// Arrange
		final var localPatronId = definePatron(generateNumericLocalIdAsString());

		// Act
		final var pickupLocation = locationFixture.createPickupLocation(randomUUID(), "", "",
			DataAgency.builder()
				.id(randomUUID())
				.build());

		final var command = PlacePatronRequestCommand.builder()
			.requestor(Requestor.builder()
				.localSystemCode(BORROWING_HOST_LMS_CODE)
				.localId(localPatronId)
				.build())
			.citation(Citation.builder()
				.bibClusterId(randomUUID())
				.build())
			.pickupLocation(PickupLocation.builder()
				.code(getValueOrNull(pickupLocation, Location::getId, UUID::toString))
				.build())
			.build();

		final var results = check(command);

		// Assert
		assertThat(results, containsInAnyOrder(
			failedCheck("UNKNOWN_PICKUP_LOCATION_AGENCY",
				"Pickup location \"%s\" is not associated with a known agency"
					.formatted(pickupLocation.getId()))
		));
	}

	@Test
	void shouldFailWhenPickupLocationIsAtAnAgencyThatNeitherSuppliesNorBorrows() {
		// Arrange
		final var localPatronId = definePatron(generateNumericLocalIdAsString());

		final var switchedOff = agencyFixture.defineAgency(DataAgency.builder()
			.id(randomUUID())
			.code("switched-off-agency")
			.name("Switched off agency")
			.isSupplyingAgency(false)
			.isBorrowingAgency(false)
			.hostLms(hostLmsFixture.findByCode(BORROWING_HOST_LMS_CODE))
			.build());

		final var pickupLocation = locationFixture.createPickupLocation(switchedOff);

		// Act
		final var command = PlacePatronRequestCommand.builder()
			.requestor(Requestor.builder()
				.localSystemCode(BORROWING_HOST_LMS_CODE)
				.localId(localPatronId)
				.build())
			.citation(Citation.builder()
				.bibClusterId(randomUUID())
				.build())
			.pickupLocation(PickupLocation.builder()
				.code(getValueOrNull(pickupLocation, Location::getId, UUID::toString))
				.build())
			.build();

		final var results = check(command);

		// Assert
		assertThat(results, containsInAnyOrder(
			failedCheck("PICKUP_LOCATION_AGENCY_NOT_PARTICIPATING",
				"Pickup location \"%s\" is at an agency that neither supplies nor borrows"
					.formatted(pickupLocation.getId()))
		));
	}

	private List<CheckResult> check(PlacePatronRequestCommand command) {
		return singleValueFrom(check.check(command));
	}

	private ClusterRecord clusterWithItems(SierraItem... items) {
		final var bibRecordId = randomUUID();
		final var clusterRecord = clusterRecordFixture.createClusterRecord(randomUUID(), bibRecordId);
		final var sourceRecordId = generateNumericLocalIdAsString();

		bibRecordFixture.createBibRecord(bibRecordId, cataloguingHostLms.getId(), sourceRecordId, clusterRecord);

		referenceValueMappingFixture.defineLocalToCanonicalItemTypeRangeMapping(
			"resolution-cataloguing", 1, 1, "loanable-item");

		sierraItemsAPIFixture.itemsForBibId(sourceRecordId, List.of(items));

		return clusterRecord;
	}

	private SierraItem volumeItem(String volume, String locationCode) {
		return SierraItem.builder()
			.id(generateNumericLocalIdAsString())
			.barcode(generateBarcode())
			.locationCode(locationCode)
			.statusCode("-")
			.itemType("1")
			.fixedFields(Map.of(61, FixedField.builder().value("1").build()))
			.volume(volume)
			.build();
	}

	private PlacePatronRequestCommand volumeRequest(UUID clusterRecordId, String volume) {
		final var localPatronId = definePatron(generateNumericLocalIdAsString());

		return PlacePatronRequestCommand.builder()
			.requestor(Requestor.builder()
				.localSystemCode(BORROWING_HOST_LMS_CODE)
				.localId(localPatronId)
				.build())
			.citation(Citation.builder()
				.bibClusterId(clusterRecordId)
				.volumeDesignator(volume)
				.build())
			.pickupLocation(PickupLocation.builder()
				.code(getValueOrNull(pickupLocation, Location::getId, UUID::toString))
				.build())
			.build();
	}

	private SierraItem availableItem(String id, String barcode,
		String locationCode) {

		return SierraItem.builder()
			.id(id)
			.barcode(barcode)
			.locationCode(locationCode)
			.statusCode("-")
			.itemType("1")
			.fixedFields(Map.of(61, FixedField.builder().value("1").build()))
			.build();
	}

	private String definePatron(String localPatronId) {
		final var homeLibraryCode = "home-library";
		final var localPatronType = 15;

		sierraPatronsAPIFixture.mockGetPatronById(localPatronId,
			SierraPatronRecord.builder()
				.id(Integer.parseInt(localPatronId))
				.patronType(localPatronType)
				.homeLibraryCode(homeLibraryCode)
				.barcodes(List.of(generateBarcode()))
				.names(List.of("Bob"))
				.build());

		referenceValueMappingFixture.defineNumericPatronTypeRangeMapping(
			BORROWING_HOST_LMS_CODE, localPatronType, localPatronType, "DCB", "UNDERGRAD");

		referenceValueMappingFixture.defineLocationToAgencyMapping(
			BORROWING_HOST_LMS_CODE, homeLibraryCode, BORROWING_AGENCY_CODE);

		return localPatronId;
	}

	private static Matcher<CheckResult> failedClusterRecordNotFoundCheck(UUID clusterRecordId) {
		return failedCheck("CLUSTER_RECORD_NOT_FOUND",
			"Cluster record \"%s\" cannot be found".formatted(clusterRecordId));
	}
}
