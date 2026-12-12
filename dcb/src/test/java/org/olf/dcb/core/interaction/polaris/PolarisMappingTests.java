package org.olf.dcb.core.interaction.polaris;

import static org.awaitility.Awaitility.await;
import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.allOf;
import static org.hamcrest.Matchers.is;
import static org.hamcrest.Matchers.notNullValue;
import static org.junit.jupiter.api.TestInstance.Lifecycle.PER_CLASS;
import static org.olf.dcb.core.model.DerivedLoanPolicy.GENERAL;
import static org.olf.dcb.core.model.DerivedLoanPolicy.LOCAL_ONLY;
import static org.olf.dcb.core.model.DerivedLoanPolicy.NO_LEND;
import static org.olf.dcb.core.model.DerivedLoanPolicy.SHORT_LOAN;
import static org.olf.dcb.core.model.ItemStatusCode.AVAILABLE;
import static org.olf.dcb.core.model.ItemStatusCode.CHECKED_OUT;
import static org.olf.dcb.core.model.ItemStatusCode.UNAVAILABLE;
import static org.olf.dcb.core.model.ItemStatusCode.UNKNOWN;
import static org.olf.dcb.test.PublisherUtils.singleValueFrom;
import static org.olf.dcb.test.matchers.ItemMatchers.hasAgencyCode;
import static org.olf.dcb.test.matchers.ItemMatchers.hasDerivedLoanPolicy;

import io.micronaut.core.annotation.Nullable;
import jakarta.inject.Inject;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import lombok.extern.slf4j.Slf4j;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.olf.dcb.core.interaction.HostLmsClient;
import org.olf.dcb.core.interaction.HostLmsItem;
import org.olf.dcb.core.interaction.HostLmsRequest;
import org.olf.dcb.core.interaction.polaris.PAPIClient.ItemGetRow;
import org.olf.dcb.core.interaction.polaris.PolarisConfig.ItemConfig;
import org.olf.dcb.core.model.DerivedLoanPolicy;
import org.olf.dcb.core.model.Item;
import org.olf.dcb.core.model.ItemStatus;
import org.olf.dcb.core.model.SupplierRequest;
import org.olf.dcb.storage.AlarmRepository;
import org.olf.dcb.test.AgencyFixture;
import org.olf.dcb.test.DcbTest;
import org.olf.dcb.test.HostLmsFixture;
import reactor.core.publisher.Mono;

/**
 * How DCB maps Polaris items, and checks a supplier's item back in. One class, so one application
 * context.
 */
@Slf4j
@DcbTest
class PolarisMappingTests {
	@TestInstance(PER_CLASS)
	@Nested
	class PolarisItemMapperTests {
		/**
		 * The codes used here come from the descriptions from
		 * <a href="https://stlouis-training.polarislibrary.com/polaris.applicationservices/help/itemstatuses/get_item_statuses">this API</a>
		 */

		private static final String HOST_LMS_CODE = "polaris-item-mapper-host-lms";
		private static final String DEFAULT_AGENCY_CODE = "default-agency";

		@Inject
		private io.micrometer.core.instrument.MeterRegistry meterRegistry;
		@Inject
		private PolarisItemMapper mapper;

		@Inject
		private HostLmsFixture hostLmsFixture;

		@Inject
		private AgencyFixture agencyFixture;
		@Inject
		private AlarmRepository alarmRepository;

		@BeforeAll
		void beforeAll() {
			agencyFixture.deleteAll();
			hostLmsFixture.deleteAll();

			final var polarisHostLms = hostLmsFixture.createPolarisHostLms(
				HOST_LMS_CODE, "", "", "", "", "",
				"", DEFAULT_AGENCY_CODE);

			agencyFixture.defineAgency(DEFAULT_AGENCY_CODE, "Default Agency", polarisHostLms);
		}

		@Test
		void statusIsAvailableWhenCodeIsIn() {
			final var mappedStatus = mapPolarisStatus("In");

			assertThat(mappedStatus, is(notNullValue()));
			assertThat(mappedStatus.getCode(), is(AVAILABLE));
		}

		@ParameterizedTest
		@ValueSource(strings = {
			"Bindery",
			"Claim Missing Parts",
			"Claim Never Had",
			"Claim Returned",
			"EContent External Loan",
			"Held",
			"In-Process",
			"In-Repair",
			"In-Transit",
			"Lost",
			"Missing",
			"Non-circulating",
			"On-Order",
			"Out-ILL",
			"Returned-ILL",
			"Routed",
			"Shelving",
			"Transferred",
			"Unavailable",
			"Withdrawn"
		})
		void statusIsUnavailableWhenCodeAnythingElse(String statusCode) {
			final var mappedStatus = mapPolarisStatus(statusCode);

			assertThat(mappedStatus, is(notNullValue()));
			assertThat(mappedStatus.getCode(), is(UNAVAILABLE));
		}

		@Test
		void statusIsUnknownWhenCodeIsNull() {
			final var mappedStatus = mapPolarisStatus(null);

			assertThat(mappedStatus, is(notNullValue()));
			assertThat(mappedStatus.getCode(), is(UNKNOWN));
		}

		@Test
		void statusIsUnknownWhenCodeIsEmptyString() {
			final var mappedStatus = mapPolarisStatus("");

			assertThat(mappedStatus, is(notNullValue()));
			assertThat(mappedStatus.getCode(), is(UNKNOWN));
		}

		@Test
		void statusIsCheckedOutWhenCodeIsOut() {
			final var mappedStatus = mapPolarisStatus("Out");

			assertThat(mappedStatus, is(notNullValue()));
			assertThat(mappedStatus.getCode(), is(CHECKED_OUT));
		}

		@Test
		void shouldMapLocationToPolicyWhenMappingDefined() {
			// Arrange
			final var locationName = "Mapped Location";

			final var expectedPolicy = SHORT_LOAN;

			final var config = locationToPolicyMapConfig(
				Map.of(locationName, expectedPolicy.name()));

			// Act
			final var polarisItem = ItemGetRow.builder()
				.ShelfLocation(locationName)
				.build();

			final var item = mapItem(polarisItem, config);

			// Assert
			assertThat(item, allOf(
				notNullValue(),
				hasDerivedLoanPolicy(expectedPolicy)
			));
		}

		@Test
		void shouldNotLendAnItemPolarisSaysIsNotHoldable() {
			// Arrange
			final var locationName = "Mapped Location";
			final var config = locationToPolicyMapConfig(Map.of(locationName, GENERAL.name()));

			// Act
			final var item = mapItem(ItemGetRow.builder()
				.ShelfLocation(locationName)
				.Holdable(false)
				.build(), config);

			// Assert
			assertThat(item, hasDerivedLoanPolicy(NO_LEND));
		}

		@ParameterizedTest
		@ValueSource(strings = {"GENERAL", "SHORT_LOAN"})
		void shouldLendAnItemPolarisSaysIsNotLoanableOutsideTheSystemOnlyWithinIt(String shelfPolicy) {
			// Arrange
			final var locationName = "Mapped Location";
			final var config = locationToPolicyMapConfig(Map.of(locationName, shelfPolicy));

			// Act
			final var item = mapItem(ItemGetRow.builder()
				.ShelfLocation(locationName)
				.Holdable(true)
				.NonCirculating(false)
				.LoanableOutsideSystem(false)
				.build(), config);

			// Assert - the library's own patrons still borrow it; other libraries do not
			assertThat(item, hasDerivedLoanPolicy(LOCAL_ONLY));
		}

		@ParameterizedTest
		@ValueSource(strings = {"NO_LEND", "REFERENCE_ONLY"})
		void shouldKeepAStricterShelfPolicyForAnItemNotLoanableOutsideTheSystem(String shelfPolicy) {
			// Arrange
			final var locationName = "Mapped Location";
			final var config = locationToPolicyMapConfig(Map.of(locationName, shelfPolicy));

			// Act
			final var item = mapItem(ItemGetRow.builder()
				.ShelfLocation(locationName)
				.Holdable(true)
				.LoanableOutsideSystem(false)
				.build(), config);

			// Assert
			assertThat(item, hasDerivedLoanPolicy(DerivedLoanPolicy.valueOf(shelfPolicy)));
		}

		@Test
		void shouldLendAnItemPolarisSaysIsLoanableOutsideTheSystem() {
			// Arrange
			final var locationName = "Mapped Location";
			final var config = locationToPolicyMapConfig(Map.of(locationName, GENERAL.name()));

			// Act
			final var item = mapItem(ItemGetRow.builder()
				.ShelfLocation(locationName)
				.Holdable(true)
				.LoanableOutsideSystem(true)
				.build(), config);

			// Assert
			assertThat(item, hasDerivedLoanPolicy(GENERAL));
		}

		@Test
		void shouldCountACopyNotLentByLibraryPolicyAndReason() {
			final var before = notLentCount("NO_LEND", "not_holdable");

			mapItem(ItemGetRow.builder()
				.ShelfLocation("Unmapped Location")
				.Holdable(false)
				.build(), locationToPolicyMapConfig(Map.of()));

			assertThat(notLentCount("NO_LEND", "not_holdable"), is(before + 1));
		}

		private double notLentCount(String policy, String reason) {
			final var counter = meterRegistry.find(PolarisItemMapper.NOT_LENT_METRIC)
				.tags("lms", HOST_LMS_CODE, "policy", policy, "reason", reason)
				.counter();

			return counter == null ? 0 : counter.count();
		}

		@Test
		void shouldNotLendAnItemPolarisSaysIsNonCirculating() {
			// Arrange
			final var config = locationToPolicyMapConfig(Map.of());

			// Act
			final var item = mapItem(ItemGetRow.builder()
				.ShelfLocation("Unmapped Location")
				.Holdable(true)
				.NonCirculating(true)
				.build(), config);

			// Assert
			assertThat(item, hasDerivedLoanPolicy(NO_LEND));
		}

		@Test
		void shouldDefaultPolicyWhenNoMappingDefined() {
			// Arrange
			final var config = locationToPolicyMapConfig(Map.of());

			// Act
			final var polarisItem = ItemGetRow.builder()
				.ShelfLocation("Unmapped Location")
				.build();

			final var item = mapItem(polarisItem, config);

			// Assert
			assertThat(item, allOf(
				notNullValue(),
				hasDerivedLoanPolicy(GENERAL)
			));
		}

		@Test
		void shouldUseUnknownPolicyAndRaiseAlarmForInvalidConfiguredPolicy() {
			final var shelfLocation = "Reference";
			final var config = locationToPolicyMapConfig(Map.of(shelfLocation, "REFERENCE"));
			final var polarisItem = ItemGetRow.builder().ShelfLocation(shelfLocation).build();

			final var item = mapItem(polarisItem, config);

			assertThat(item,
				hasDerivedLoanPolicy(org.olf.dcb.core.model.DerivedLoanPolicy.UNKNOWN));
			final var alarmCode = "ILS." + HOST_LMS_CODE + ".POLARIS_INVALID_SHELF_LOCATION_POLICY";
			await().atMost(2, TimeUnit.SECONDS).until(() -> Mono.from(alarmRepository.findByCode(alarmCode))
				.blockOptional().isPresent());
			final var alarm = Mono.from(alarmRepository.findByCode(alarmCode)).block();
			assertThat(alarm.getAlarmDetails().get("invalidShelfLocationPolicies"),
				is(java.util.List.of("Reference=REFERENCE")));
		}

		// Each used to leave the item with no agency at all: a null method matched neither strategy,
		// and a config with no item object threw before mapping
		@Test
		void shouldResolveTheAgencyTheLegacyWayWhenNoMethodIsSet() {
			final var withNullMethod = PolarisConfig.builder()
				.item(ItemConfig.builder().itemAgencyResolutionMethod(null).build())
				.build();

			assertThat(mapItem(ItemGetRow.builder().build(), withNullMethod),
				hasAgencyCode(DEFAULT_AGENCY_CODE));
		}

		@Test
		void shouldResolveTheAgencyTheLegacyWayWhenThereIsNoItemConfig() {
			final var withNoItemConfig = PolarisConfig.builder().build();

			assertThat(mapItem(ItemGetRow.builder().build(), withNoItemConfig),
				hasAgencyCode(DEFAULT_AGENCY_CODE));
		}

		@Nullable
		private ItemStatus mapPolarisStatus(String statusCode) {
			return singleValueFrom(mapper.mapStatus(statusCode, HOST_LMS_CODE));
		}

		private Item mapItem(ItemGetRow polarisItem, PolarisConfig config) {
			return singleValueFrom(mapper.mapItemGetRowToItem(polarisItem,
				HOST_LMS_CODE, "567346463", Optional.empty(), config));
		}

		private static PolarisConfig locationToPolicyMapConfig(Map<String, String> mapping) {
			return PolarisConfig.builder()
				.shelfLocationPolicyMap(mapping )
				.item(ItemConfig.builder()
					// This is duplicated here due to the builder using a constructor that overwrites the field default
					.itemAgencyResolutionMethod("Legacy")
					.build())
				.build();
		}
	}

	/**
	 * A lent Polaris copy checked in at a branch that has a hold queue for the title goes straight to that hold,
	 * reading in transit or held rather than available. These are the readings the return leg completes on.
	 */
	@TestInstance(PER_CLASS)
	@Nested
	class PolarisSupplierCheckInTests {
		private static final String HOST_LMS_CODE = "polaris-supplier-check-in";

		@Inject
		private HostLmsFixture hostLmsFixture;
		@Inject
		private AgencyFixture agencyFixture;

		private HostLmsClient client;

		@BeforeAll
		void beforeAll() {
			agencyFixture.deleteAll();
			hostLmsFixture.deleteAll();

			hostLmsFixture.createPolarisHostLms(HOST_LMS_CODE, "key", "secret",
				"https://polaris-supplier-check-in.example.org", "TEST", "key", "secret");

			client = hostLmsFixture.createClient(HOST_LMS_CODE);
		}

		@Test
		void copyRoutedToAHoldAfterTheLoanFilledDcbsHoldWasCheckedIn() {
			assertThat(client.showsCheckInAtSupplier(
				supplierRequest(HostLmsItem.ITEM_TRANSIT, HostLmsRequest.HOLD_MISSING)), is(true));
		}

		@Test
		void copyHeldForALocalHoldAfterTheLoanFilledDcbsHoldWasCheckedIn() {
			assertThat(client.showsCheckInAtSupplier(
				supplierRequest(HostLmsItem.ITEM_ON_HOLDSHELF, HostLmsRequest.HOLD_MISSING)), is(true));
		}

		@Test
		void copyInTransitWhileDcbsHoldRemainsWasNeverCheckedOut() {
			// The virtual checkout failed, so the copy is still on its outbound trip
			assertThat(client.showsCheckInAtSupplier(
				supplierRequest(HostLmsItem.ITEM_TRANSIT, HostLmsRequest.HOLD_CONFIRMED)), is(false));
		}

		@Test
		void copyStillOutToTheVirtualPatronIsNotBack() {
			assertThat(client.showsCheckInAtSupplier(
				supplierRequest(HostLmsItem.ITEM_LOANED, HostLmsRequest.HOLD_MISSING)), is(false));
		}

		@Test
		void copyBackOnTheShelfIsBackWhateverTheHoldSays() {
			assertThat(client.showsCheckInAtSupplier(
				supplierRequest(HostLmsItem.ITEM_AVAILABLE, HostLmsRequest.HOLD_CONFIRMED)), is(true));
		}

		@Test
		void copyItsLibraryWithdrewAfterTheLoanIsBack() {
			// Two production requests sat in RETURN_TRANSIT for weeks on exactly this reading
			assertThat(client.showsCheckInAtSupplier(supplierRequest("Withdrawn", HostLmsRequest.HOLD_MISSING)), is(true));
		}

		@Test
		void copySentForRepairWhicheverWayPolarisSpellsItIsBack() {
			assertThat(client.showsCheckInAtSupplier(supplierRequest("In-Repair", HostLmsRequest.HOLD_MISSING)), is(true));
			assertThat(client.showsCheckInAtSupplier(supplierRequest("In Repair", HostLmsRequest.HOLD_MISSING)), is(true));
		}

		@Test
		void copyMadeLibraryUseOnlyIsBack() {
			assertThat(client.showsCheckInAtSupplier(
				supplierRequest(HostLmsItem.LIBRARY_USE_ONLY, HostLmsRequest.HOLD_MISSING)), is(true));
		}

		@Test
		void copyWithAStatusPolarisDoesNotDocumentIsNotBack() {
			assertThat(client.showsCheckInAtSupplier(supplierRequest("Mended", HostLmsRequest.HOLD_MISSING)), is(false));
		}

		@Test
		void copyWithNoReadingIsNotBack() {
			assertThat(client.showsCheckInAtSupplier(
				supplierRequest(null, HostLmsRequest.HOLD_MISSING)), is(false));
		}

		private static SupplierRequest supplierRequest(String itemStatus, String holdStatus) {
			return SupplierRequest.builder()
				.id(UUID.randomUUID())
				.hostLmsCode(HOST_LMS_CODE)
				.localItemStatus(itemStatus)
				.localStatus(holdStatus)
				.build();
		}
	}
}
