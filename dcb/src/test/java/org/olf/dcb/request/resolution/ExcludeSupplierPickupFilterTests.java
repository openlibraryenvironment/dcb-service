package org.olf.dcb.request.resolution;

import static java.util.UUID.randomUUID;
import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.is;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.olf.dcb.core.model.FunctionalSettingType.OWN_LIBRARY_BORROWING;

import java.util.List;
import java.util.UUID;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.olf.dcb.core.ConsortiumService;
import org.olf.dcb.core.model.DataAgency;
import org.olf.dcb.core.model.DataHostLms;
import org.olf.dcb.core.model.Item;
import org.olf.dcb.storage.AgencyRepository;

import lombok.Builder;
import reactor.core.publisher.Mono;

/**
 * A copy collected where it is held is a walk-up or a local hold, never a loan to be shipped:
 * on a shared system, "where it is held" is the whole system, not only the owning library.
 */
class ExcludeSupplierPickupFilterTests {
	private static final DataHostLms SHARED = DataHostLms.builder().id(randomUUID()).code("SHARED-KOHA").build();
	private static final DataHostLms OTHER = DataHostLms.builder().id(randomUUID()).code("OTHER-SYSTEM").build();
	private static final DataHostLms THIRD = DataHostLms.builder().id(randomUUID()).code("THIRD-SYSTEM").build();
	private static final DataHostLms MULTI_AGENCY_SIERRA = DataHostLms.builder().id(randomUUID()).code("MULTI-SIERRA").build();

	private final ConsortiumService consortiumService = mock(ConsortiumService.class);
	private final AgencyRepository agencyRepository = mock(AgencyRepository.class);
	private final ExcludeSupplierPickupFilter filter = new ExcludeSupplierPickupFilter(consortiumService,
		agencyRepository);

	@BeforeEach
	void beforeEach() {
		agency("koha-x", SHARED);
		agency("koha-y", SHARED);
		agency("koha-z", SHARED);
		agency("polaris-q", OTHER);
		agency("sierra-r", THIRD);
		agency("sierra-a", MULTI_AGENCY_SIERRA);
		agency("sierra-b", MULTI_AGENCY_SIERRA);
		when(consortiumService.isEnabled(OWN_LIBRARY_BORROWING)).thenReturn(Mono.just(false));
	}

	@Test
	void shouldOfferACoTenantsCopyCollectedAtTheLibraryThatOwnsIt() {
		// A patron of X collecting Y's copy at Y, all on one Koha: a local hold there
		assertThat(included(copyAt("koha-y", SHARED), "koha-x", SHARED, "koha-y"), is(true));
	}

	@Test
	void shouldNotOfferACopyCollectedOnItsOwnSystemByAPatronFromAnotherSystem() {
		// Y's copy collected at Z for a patron outside the Koha would be a second item with Y's
		// barcode in the catalogue that holds Y's copy
		assertThat(included(copyAt("koha-y", SHARED), "polaris-q", OTHER, "koha-z"), is(false));
	}

	@Test
	void shouldStillNotOfferACopyCollectedAtItsLibraryByAPatronFromAnotherSystem() {
		assertThat(included(copyAt("koha-y", SHARED), "polaris-q", OTHER, "koha-y"), is(false));
	}

	@Test
	void shouldOfferACopyCollectedOnTheBorrowersSystem() {
		assertThat(included(copyAt("koha-y", SHARED), "polaris-q", OTHER, "polaris-q"), is(true));
	}

	@Test
	void shouldOfferACopyCollectedOnAThirdSystem() {
		assertThat(included(copyAt("koha-y", SHARED), "polaris-q", OTHER, "sierra-r"), is(true));
	}

	@Test
	void shouldNotOfferACopyFromTheBorrowersOwnSystemCollectedOnAnother() {
		// X's patron collecting Y's copy at Q: the Koha would be both borrower and supplier, with
		// a virtual item in the catalogue that holds Y's copy
		assertThat(included(copyAt("koha-y", SHARED), "koha-x", SHARED, "polaris-q"), is(false));
	}

	@Test
	void shouldNotOfferACopyCollectedAtAnotherLibraryOfItsOwnSystemWhateverTheSystem() {
		// A's copy collected at B, both on one Sierra, for a patron outside it: B's virtual item
		// would be a second item with A's barcode in the catalogue that holds A's copy
		assertThat(included(copyAt("sierra-a", MULTI_AGENCY_SIERRA), "polaris-q", OTHER, "sierra-b"), is(false));
	}

	@Test
	void shouldStillNotOfferACopyCollectedAtItsOwnLibraryOnAMultiAgencySystem() {
		assertThat(included(copyAt("sierra-a", MULTI_AGENCY_SIERRA), "polaris-q", OTHER, "sierra-a"), is(false));
	}

	@Test
	void shouldLeaveTheOwnLibraryCaseToTheConsortiumSetting() {
		assertThat(included(copyAt("koha-x", SHARED), "koha-x", SHARED, "koha-x"), is(false));

		when(consortiumService.isEnabled(OWN_LIBRARY_BORROWING)).thenReturn(Mono.just(true));
		assertThat(included(copyAt("koha-x", SHARED), "koha-x", SHARED, "koha-x"), is(true));
	}

	@Test
	void shouldOfferEveryCopyToAWalkUp() {
		assertThat(Mono.from(filter.filterItem(Parameters.builder()
				.borrowingAgencyCode("polaris-q")
				.borrowingHostLmsCode(OTHER.getCode())
				.pickupAgencyCode("koha-y")
				.isExpeditedCheckout(true)
				.build())
			.apply(copyAt("koha-y", SHARED))).block(), is(true));
	}

	private boolean included(Item item, String borrowingAgency, DataHostLms borrowingSystem, String pickupAgency) {
		return Mono.from(filter.filterItem(Parameters.builder()
				.borrowingAgencyCode(borrowingAgency)
				.borrowingHostLmsCode(borrowingSystem.getCode())
				.pickupAgencyCode(pickupAgency)
				.build())
			.apply(item)).block();
	}

	private void agency(String code, DataHostLms hostLms) {
		final var agency = DataAgency.builder().id(UUID.nameUUIDFromBytes(code.getBytes())).code(code).hostLms(hostLms).build();
		when(agencyRepository.findOneByCode(code)).thenReturn(Mono.just(agency));
		when(agencyRepository.findHostLmsIdById(agency.getId())).thenReturn(Mono.just(hostLms.getId()));
	}

	private static Item copyAt(String agencyCode, DataHostLms hostLms) {
		return Item.builder()
			.localId("copy-1")
			.agency(DataAgency.builder().code(agencyCode).hostLms(hostLms).build())
			.build();
	}

	@Builder
	record Parameters(List<String> excludedSupplyingAgencyCodes,
		String borrowingAgencyCode, String borrowingHostLmsCode, Boolean isExpeditedCheckout,
		String pickupAgencyCode, String requestedVolumeDesignation) implements ItemFilterParameters { }
}
