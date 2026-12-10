package org.olf.dcb.request.fulfilment;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.is;
import static org.hamcrest.Matchers.not;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import java.util.UUID;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.olf.dcb.core.HostLmsService;
import org.olf.dcb.core.IntMessageService;
import org.olf.dcb.core.clustering.model.ClusterRecord;
import org.olf.dcb.core.interaction.HostLmsClient;
import org.olf.dcb.core.interaction.HostLmsItem;
import org.olf.dcb.core.model.BibRecord;
import org.olf.dcb.core.model.DataAgency;
import org.olf.dcb.core.model.DataHostLms;
import org.olf.dcb.core.model.Location;
import org.olf.dcb.core.model.PatronRequest;
import org.olf.dcb.core.svc.LocationService;
import org.olf.dcb.request.workflow.PatronRequestWorkflowService;
import org.olf.dcb.request.resolution.SharedIndexService;
import org.olf.dcb.storage.AgencyRepository;
import org.olf.dcb.storage.BibRepository;
import org.olf.dcb.storage.PatronRequestAuditRepository;
import org.olf.dcb.storage.PatronRequestRepository;

import io.micronaut.context.BeanProvider;
import reactor.core.publisher.Mono;

/**
 * Walk-up refusals are failed checks the desk can act on, and the ones that need no library
 * system are made before any library system is called.
 */
class WalkUpRequestTests {
	private static final String ITEM_SYSTEM = "LENDER-SYSTEM";
	private static final String PICKUP_LOCATION = UUID.randomUUID().toString();

	private final UUID itemSystemId = UUID.randomUUID();
	private final UUID borrowerSystemId = UUID.randomUUID();
	private final DataAgency lender = DataAgency.builder().id(UUID.randomUUID()).code("lender").build();
	private final DataAgency borrower = DataAgency.builder().id(UUID.randomUUID()).code("borrower").build();

	private HostLmsService hostLmsService;
	private HostLmsClient itemSystem;
	private HostLmsClient borrowerSystem;
	private AgencyRepository agencyRepository;
	private LocationService locationService;
	private BibRepository bibRepository;
	private PatronRequestRepository patronRequestRepository;
	private PatronRequestPreflightChecksService preflightChecksService;
	private PatronRequestService service;

	@BeforeEach
	@SuppressWarnings("unchecked")
	void beforeEach() {
		itemSystem = system("https://lender.example.org/");
		when(itemSystem.getHostLms()).thenReturn(DataHostLms.builder().id(itemSystemId).code(ITEM_SYSTEM).build());
		borrowerSystem = system("https://borrower.example.org/");

		hostLmsService = mock(HostLmsService.class);
		when(hostLmsService.getClientFor(ITEM_SYSTEM)).thenReturn(Mono.just(itemSystem));
		when(hostLmsService.getClientFor(borrowerSystemId)).thenReturn(Mono.just(borrowerSystem));
		// The patron's own system, which the expedited checkout compares with the item's
		when(hostLmsService.getClientFor("BORROWER-SYSTEM")).thenReturn(Mono.just(borrowerSystem));

		agencyRepository = mock(AgencyRepository.class);
		when(agencyRepository.findOneByCode("lender")).thenReturn(Mono.just(lender));
		when(agencyRepository.findHostLmsIdById(lender.getId())).thenReturn(Mono.just(itemSystemId));
		when(agencyRepository.findById(lender.getId())).thenReturn(Mono.just(lender));
		when(agencyRepository.findOneByCode("borrower")).thenReturn(Mono.just(borrower));
		when(agencyRepository.findHostLmsIdById(borrower.getId())).thenReturn(Mono.just(borrowerSystemId));

		locationService = mock(LocationService.class);
		when(locationService.findById(PICKUP_LOCATION))
			.thenReturn(Mono.just(Location.builder().agency(lender).build()));

		bibRepository = mock(BibRepository.class);

		patronRequestRepository = mock(PatronRequestRepository.class);
		when(patronRequestRepository.findActiveRequestHoldingSupplierItem(ITEM_SYSTEM, "item-1"))
			.thenReturn(Mono.empty());

		preflightChecksService = mock(PatronRequestPreflightChecksService.class);

		service = new PatronRequestService(patronRequestRepository,
			mock(PatronRequestWorkflowService.class), mock(PatronService.class),
			mock(FindOrCreatePatronService.class), preflightChecksService,
			mock(PatronRequestAuditRepository.class), mock(BeanProvider.class), hostLmsService,
			bibRepository, mock(SharedIndexService.class), agencyRepository, locationService, new IntMessageService());
	}

	@Test
	void refusesAPatronOfTheLibraryHoldingTheItemBeforeAskingAnySystem() {
		assertThat(refusalCode(command("lender", PICKUP_LOCATION)), is("WALK_UP_SAME_LIBRARY"));

		verifyNoInteractions(hostLmsService);
	}

	@Test
	void refusesAPatronOfAnotherLibraryOnTheItemsOwnSystem() {
		// Two libraries on one shared Koha: the desk lends to that patron as to any of its own
		final var itemsServer = itemSystem.getClientId();
		when(borrowerSystem.getClientId()).thenReturn(itemsServer);

		assertThat(refusalCode(command("borrower", PICKUP_LOCATION)), is("WALK_UP_SAME_SYSTEM"));

		verify(itemSystem, never()).getItemByBarcode(any());
	}

	@Test
	void aDiscoveryWalkUpRefusesAPatronOfAnotherLibraryOnTheItemsOwnSystem() {
		final var itemsServer = itemSystem.getClientId();
		when(borrowerSystem.getClientId()).thenReturn(itemsServer);

		assertThat(discoveryRefusalCode(discoveryCommand("borrower", PICKUP_LOCATION)), is("WALK_UP_SAME_SYSTEM"));

		verify(preflightChecksService, never()).check(any());
	}

	@Test
	void theExpeditedCheckoutEndpointRefusesAPatronOfAnotherLibraryOnTheItemsOwnSystem() {
		// Not refused, the request would be decided a local hold, and no checkout would follow it
		final var itemsServer = itemSystem.getClientId();
		when(borrowerSystem.getClientId()).thenReturn(itemsServer);

		final var refusal = assertThrows(PreflightCheckFailedException.class,
			() -> service.placePatronRequestExpeditedCheckout(discoveryCommand("borrower", PICKUP_LOCATION)).block());

		assertThat(refusal.getFailedChecks().get(0).getCode(), is("WALK_UP_SAME_SYSTEM"));
		verify(preflightChecksService, never()).check(any());
	}

	@Test
	void refusesAnItemLibraryThatIsNotOnTheNamedSystem() {
		when(agencyRepository.findHostLmsIdById(lender.getId())).thenReturn(Mono.just(UUID.randomUUID()));

		assertThat(refusalCode(command("borrower", PICKUP_LOCATION)), is("WALK_UP_ITEM_AGENCY_MISMATCH"));

		verify(itemSystem, never()).getItemByBarcode(any());
	}

	@Test
	void refusesAPickupAwayFromTheItemsLibrary() {
		final var elsewhere = DataAgency.builder().id(UUID.randomUUID()).code("elsewhere").build();
		when(locationService.findById(PICKUP_LOCATION))
			.thenReturn(Mono.just(Location.builder().agency(elsewhere).build()));
		when(agencyRepository.findById(elsewhere.getId())).thenReturn(Mono.just(elsewhere));

		assertThat(refusalCode(command("borrower", PICKUP_LOCATION)), is("WALK_UP_PICKUP_ELSEWHERE"));

		verify(itemSystem, never()).getItemByBarcode(any());
	}

	@Test
	void refusesABarcodeTheSystemDoesNotKnow() {
		when(itemSystem.getItemByBarcode("item-barcode")).thenReturn(Mono.empty());

		assertThat(refusalCode(command("borrower", PICKUP_LOCATION)), is("ITEM_NOT_FOUND"));
	}

	@Test
	void refusesAnItemThatIsNotAvailable() {
		when(itemSystem.getItemByBarcode("item-barcode")).thenReturn(Mono.just(item(HostLmsItem.ITEM_LOANED, "bib-1")));

		assertThat(refusalCode(command("borrower", PICKUP_LOCATION)), is("ITEM_NOT_AVAILABLE"));
	}

	@Test
	void refusesAnItemWithNoBibliographicRecord() {
		when(itemSystem.getItemByBarcode("item-barcode")).thenReturn(Mono.just(item(HostLmsItem.ITEM_AVAILABLE, null)));

		assertThat(refusalCode(command("borrower", PICKUP_LOCATION)), is("ITEM_NOT_IN_SHARED_INDEX"));
	}

	@Test
	void refusesAnItemAnotherRequestInFlightAlreadyHolds() {
		when(itemSystem.getItemByBarcode("item-barcode")).thenReturn(Mono.just(item(HostLmsItem.ITEM_AVAILABLE, "bib-1")));
		when(patronRequestRepository.findActiveRequestHoldingSupplierItem(ITEM_SYSTEM, "item-1"))
			.thenReturn(Mono.just(PatronRequest.builder().id(UUID.randomUUID())
				.status(PatronRequest.Status.REQUEST_PLACED_AT_SUPPLYING_AGENCY).build()));

		assertThat(refusalCode(command("borrower", PICKUP_LOCATION)), is("WALK_UP_ITEM_ALREADY_REQUESTED"));

		verify(preflightChecksService, never()).check(any());
	}

	@Test
	void refusesAnItemWhoseCatalogueEntryWasDeleted() {
		when(itemSystem.getItemByBarcode("item-barcode")).thenReturn(Mono.just(item(HostLmsItem.ITEM_AVAILABLE, "bib-1")));
		when(bibRepository.findBySourceSystemIdAndSourceRecordId(itemSystemId, "bib-1"))
			.thenReturn(Mono.just(BibRecord.builder().id(UUID.randomUUID())
				.contributesTo(ClusterRecord.builder().id(UUID.randomUUID()).isDeleted(true).build())
				.build()));

		assertThat(refusalCode(command("borrower", PICKUP_LOCATION)), is("CLUSTER_DELETED"));
	}

	@Test
	void placesAnExpeditedRequestWithoutTheBarcodeInItsDescription() {
		when(itemSystem.getItemByBarcode("item-barcode")).thenReturn(Mono.just(item(HostLmsItem.ITEM_AVAILABLE, "bib-1")));
		when(bibRepository.findBySourceSystemIdAndSourceRecordId(itemSystemId, "bib-1"))
			.thenReturn(Mono.just(BibRecord.builder().id(UUID.randomUUID())
				.contributesTo(ClusterRecord.builder().id(UUID.randomUUID()).build())
				.build()));
		when(preflightChecksService.check(any())).thenReturn(Mono.empty());

		service.placeWalkUpRequest(command("borrower", PICKUP_LOCATION)).block();

		final var placed = ArgumentCaptor.forClass(PlacePatronRequestCommand.class);
		verify(preflightChecksService).check(placed.capture());
		assertThat(placed.getValue().getIsExpeditedRequest(), is(true));
		assertThat(placed.getValue().getDescription(), not(containsString("item-barcode")));
	}

	@Test
	void aWalkUpIsAlwaysPlacedByStaff() {
		when(itemSystem.getItemByBarcode("item-barcode")).thenReturn(Mono.just(item(HostLmsItem.ITEM_AVAILABLE, "bib-1")));
		when(bibRepository.findBySourceSystemIdAndSourceRecordId(itemSystemId, "bib-1"))
			.thenReturn(Mono.just(BibRecord.builder().id(UUID.randomUUID())
				.contributesTo(ClusterRecord.builder().id(UUID.randomUUID()).build())
				.build()));
		when(preflightChecksService.check(any())).thenReturn(Mono.empty());

		service.placeWalkUpRequest(command("borrower", PICKUP_LOCATION)).block();

		final var placed = ArgumentCaptor.forClass(PlacePatronRequestCommand.class);
		verify(preflightChecksService).check(placed.capture());
		assertThat(placed.getValue().getIsPlacedByStaff(), is(true));
	}

	@Test
	void anOrdinaryRequestIsNeverExpeditedWhateverTheCallerSays() {
		when(preflightChecksService.check(any())).thenReturn(Mono.empty());

		service.placePatronRequest(PlacePatronRequestCommand.builder()
			.citation(PlacePatronRequestCommand.Citation.builder().bibClusterId(UUID.randomUUID()).build())
			.pickupLocation(PlacePatronRequestCommand.PickupLocation.builder().code(PICKUP_LOCATION).build())
			.requestor(PlacePatronRequestCommand.Requestor.builder().localId("p").localSystemCode("s").agencyCode("a").build())
			.isExpeditedRequest(true)
			.build()).block();

		final var checked = ArgumentCaptor.forClass(PlacePatronRequestCommand.class);
		verify(preflightChecksService).check(checked.capture());
		assertThat(checked.getValue().getIsExpeditedRequest(), is(false));
	}

	@Test
	void aDiscoveryWalkUpThatDoesNotNameThePatronsLibraryIsRefusedBeforeAskingAnySystem() {
		assertThat(discoveryRefusalCode(discoveryCommand(null, PICKUP_LOCATION)), is("WALK_UP_LIBRARY_REQUIRED"));

		verifyNoInteractions(hostLmsService);
		verify(preflightChecksService, never()).check(any());
	}

	@Test
	void aDiscoveryWalkUpRefusesThePatronsOwnLibraryBeforeAskingAnySystem() {
		assertThat(discoveryRefusalCode(discoveryCommand("lender", PICKUP_LOCATION)), is("WALK_UP_SAME_LIBRARY"));

		verifyNoInteractions(hostLmsService);
	}

	@Test
	void aDiscoveryWalkUpRefusesAPickupAwayFromTheItemsLibrary() {
		final var elsewhere = DataAgency.builder().id(UUID.randomUUID()).code("elsewhere").build();
		when(locationService.findById(PICKUP_LOCATION))
			.thenReturn(Mono.just(Location.builder().agency(elsewhere).build()));
		when(agencyRepository.findById(elsewhere.getId())).thenReturn(Mono.just(elsewhere));

		assertThat(discoveryRefusalCode(discoveryCommand("borrower", PICKUP_LOCATION)),
			is("WALK_UP_PICKUP_ELSEWHERE"));

		verify(preflightChecksService, never()).check(any());
	}

	@Test
	void aDiscoveryWalkUpRefusesAnItemLibraryThatIsNotOnTheNamedSystem() {
		when(agencyRepository.findHostLmsIdById(lender.getId())).thenReturn(Mono.just(UUID.randomUUID()));

		assertThat(discoveryRefusalCode(discoveryCommand("borrower", PICKUP_LOCATION)),
			is("WALK_UP_ITEM_AGENCY_MISMATCH"));
	}

	@Test
	void aDiscoveryWalkUpRefusesAnItemAnotherRequestAlreadyHolds() {
		when(patronRequestRepository.findActiveRequestHoldingSupplierItem(ITEM_SYSTEM, "item-1"))
			.thenReturn(Mono.just(PatronRequest.builder().id(UUID.randomUUID())
				.status(PatronRequest.Status.REQUEST_PLACED_AT_SUPPLYING_AGENCY).build()));

		assertThat(discoveryRefusalCode(discoveryCommand("borrower", PICKUP_LOCATION)),
			is("WALK_UP_ITEM_ALREADY_REQUESTED"));

		verify(preflightChecksService, never()).check(any());
	}

	@Test
	void aWalkUpRefusalDoesNotDescribeAnotherPatronsRequest() {
		final var existingId = UUID.randomUUID();

		when(patronRequestRepository.findActiveRequestHoldingSupplierItem(ITEM_SYSTEM, "item-1"))
			.thenReturn(Mono.just(PatronRequest.builder().id(existingId)
				.status(PatronRequest.Status.REQUEST_PLACED_AT_SUPPLYING_AGENCY).build()));

		final var refusal = assertThrows(PreflightCheckFailedException.class,
			() -> service.placeDiscoveryWalkUp(discoveryCommand("borrower", PICKUP_LOCATION)).block())
			.getFailedChecks().get(0);

		assertThat(refusal.getDescription(), is("Item item-1 is already part of a request in progress"));
		assertThat(refusal.getDescription(), not(containsString(existingId.toString())));
	}

	@Test
	void aDiscoveryWalkUpThatPassesEveryRefusalIsPlacedAsAnExpeditedCheckout() {
		when(preflightChecksService.check(any())).thenReturn(Mono.empty());

		service.placeDiscoveryWalkUp(discoveryCommand("borrower", PICKUP_LOCATION)).block();

		final var placed = ArgumentCaptor.forClass(PlacePatronRequestCommand.class);
		verify(preflightChecksService).check(placed.capture());
		assertThat(placed.getValue().getIsExpeditedRequest(), is(true));
	}

	private String discoveryRefusalCode(PlacePatronRequestCommand command) {
		final var refusal = assertThrows(PreflightCheckFailedException.class,
			() -> service.placeDiscoveryWalkUp(command).block());

		return refusal.getFailedChecks().get(0).getCode();
	}

	private static PlacePatronRequestCommand discoveryCommand(String patronAgency, String pickupLocation) {
		return PlacePatronRequestCommand.builder()
			.citation(PlacePatronRequestCommand.Citation.builder().bibClusterId(UUID.randomUUID()).build())
			.pickupLocation(PlacePatronRequestCommand.PickupLocation.builder().code(pickupLocation).build())
			.requestor(PlacePatronRequestCommand.Requestor.builder()
				.localId("patron-1").localSystemCode("BORROWER-SYSTEM").agencyCode(patronAgency).build())
			.item(PlacePatronRequestCommand.Item.builder()
				.localId("item-1").localSystemCode(ITEM_SYSTEM).agencyCode("lender").build())
			.isExpeditedRequest(true)
			.build();
	}

	private String refusalCode(WalkUpRequestCommand command) {
		final var refusal = assertThrows(PreflightCheckFailedException.class,
			() -> service.placeWalkUpRequest(command).block());

		return refusal.getFailedChecks().get(0).getCode();
	}

	private static HostLmsClient system(String clientId) {
		final var client = mock(HostLmsClient.class);
		when(client.getClientId()).thenReturn(clientId);
		when(client.compareTo(any())).thenCallRealMethod();
		return client;
	}

	private static HostLmsItem item(String status, String bibId) {
		return HostLmsItem.builder().localId("item-1").status(status).bibId(bibId).build();
	}

	private static WalkUpRequestCommand command(String patronAgency, String pickupLocation) {
		return WalkUpRequestCommand.builder()
			.itemHostLmsCode(ITEM_SYSTEM)
			.itemAgencyCode("lender")
			.itemBarcode("item-barcode")
			.pickupLocationCode(pickupLocation)
			.patronLocalId("patron-1")
			.patronAgencyCode(patronAgency)
			.patronHostLmsCode("BORROWER-SYSTEM")
			.build();
	}
}
