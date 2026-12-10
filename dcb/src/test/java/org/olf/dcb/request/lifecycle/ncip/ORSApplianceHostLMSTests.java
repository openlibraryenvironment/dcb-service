package org.olf.dcb.request.lifecycle.ncip;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.hasItem;
import static org.hamcrest.Matchers.is;
import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.olf.dcb.test.PublisherUtils.singleValueFrom;
import static org.olf.dcb.test.ShippingTestData.shippingContext;

import com.k_int.peerauth.service.PeerTokenSigner;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import io.micronaut.core.type.Argument;
import io.micronaut.http.HttpRequest;
import io.micronaut.http.HttpResponse;
import io.micronaut.http.client.HttpClient;
import org.junit.jupiter.api.Test;
import org.olf.dcb.core.interaction.PatronNotFoundInHostLmsException;
import org.olf.dcb.core.interaction.ncip.NcipProtocol;
import org.olf.dcb.core.interaction.ncip.NcipSchemaPath;
import org.olf.dcb.core.interaction.ncip.NcipSchemaValidator;
import org.olf.dcb.core.HostLmsService;
import org.olf.dcb.core.interaction.AbstractHostLmsClient;
import org.olf.dcb.core.interaction.CanPlaceBorrowingAgencyRequest;
import org.olf.dcb.core.interaction.CanPlaceSupplyingAgencyRequest;
import org.olf.dcb.core.interaction.HostLmsPropertyDefinition;
import org.olf.dcb.core.interaction.PlaceHoldRequestParameters;
import org.olf.dcb.core.model.BibRecord;
import org.olf.dcb.core.model.DataAgency;
import org.olf.dcb.core.model.DataHostLms;
import org.olf.dcb.core.model.HostLms;
import org.olf.dcb.core.model.ItemStatusCode;
import org.olf.dcb.core.model.Location;
import org.olf.dcb.core.model.ReferenceValueMapping;
import org.olf.dcb.core.svc.ReferenceValueMappingService;
import org.olf.dcb.request.lifecycle.DeclarativeRequestTransport;
import org.olf.dcb.request.lifecycle.DeclarativeTransportRequest;
import org.olf.dcb.request.lifecycle.DeclarativeTransportResponse;
import org.olf.dcb.request.lifecycle.LifecycleRole;
import org.olf.dcb.request.lifecycle.ncip.peerauth.DcbPeerAuthProperties;
import org.olf.dcb.request.lifecycle.ncip.peerauth.NcipPeerAuthorizationService;
import org.olf.dcb.storage.AgencyRepository;
import org.olf.dcb.storage.LocationRepository;
import reactor.core.publisher.Mono;

class ORSApplianceHostLMSTests {
	private final NcipSchemaValidator validator = new NcipSchemaValidator(
		NcipSchemaPath.schemaPath());

	@Test
	void exposesPlacementCapabilitiesAndNcipEndpointSetting() {
		final var client = clientWith(new CapturingTransport(
			response("remote-request")));

		assertThat(client instanceof CanPlaceSupplyingAgencyRequest, is(true));
		assertThat(client instanceof CanPlaceBorrowingAgencyRequest, is(true));
		assertThat(client.getSettings().stream()
			.map(HostLmsPropertyDefinition::getName)
			.toList(), hasItem(ORSApplianceHostLMS.NCIP_ENDPOINT_URL_KEY));
	}

	@Test
	void placesSupplyingAgencyRequestUsingNcipRequestItem() {
		final var transport = new CapturingTransport(response("supplier-remote"));
		final var client = clientWith(transport);

		final var localRequest = singleValueFrom(
			client.placeHoldRequestAtSupplyingAgency(
				PlaceHoldRequestParameters.builder()
					.patronRequestId("request-1")
					.localPatronBarcode("patron-1")
					.localBibId("bib-1")
					.localItemId("item-1")
					.localItemBarcode("barcode-1")
					.requestingAgencyCode("borrower-agency")
					.supplyingAgencyCode("supplier-agency")
					.shippingContext(shippingContext())
					.build()));
		final var request = transport.onlyRequest();

		assertThat(request.protocol(), is(NcipProtocol.PROTOCOL));
		assertThat(request.role(), is(LifecycleRole.SUPPLIER));
		assertThat(request.hostLmsCode(), is("ors-host"));
		assertThat(request.correlationId(), is("request-1:SUPPLIER"));
		assertThat(request.messageKind(), is(NcipProtocol.REQUEST_ITEM));
		assertThat(request.payload(), containsString("<RequestItem"));
		assertThat(request.payload(),
			containsString("<FromAgencyId><AgencyId>borrower-agency</AgencyId></FromAgencyId>"));
		assertThat(request.payload(),
			containsString("<UserIdentifierValue>patron-1</UserIdentifierValue>"));
		assertThat(request.payload(),
			containsString("<BibliographicRecordIdentifier>bib-1</BibliographicRecordIdentifier>"));
		assertThat(request.payload(),
			containsString("<ItemIdentifierValue>barcode-1</ItemIdentifierValue>"));
		assertDoesNotThrow(() -> validator.validate(request.payload()));
		assertThat(localRequest.getLocalId(), is("supplier-remote"));
		assertThat(localRequest.getLocalStatus(), is("CONFIRMED"));
		assertThat(localRequest.getRawLocalStatus(),
			is(NcipProtocol.REQUEST_ITEM_RESPONSE));
	}

	@Test
	void placesBorrowingAgencyRequestUsingNcipAcceptItem() {
		final var transport = new CapturingTransport(response("borrower-remote"));
		final var client = clientWith(transport);

		final var localRequest = singleValueFrom(
			client.placeHoldRequestAtBorrowingAgency(
				PlaceHoldRequestParameters.builder()
					.patronRequestId("request-1")
					.localPatronBarcode("patron-1")
					.requestingAgencyCode("borrower-agency")
					.supplyingLocalItemId("item-1")
					.supplyingLocalItemBarcode("barcode-1")
					.title("A Philosophy of Software Design, 2nd Edition")
					.build()));
		final var request = transport.onlyRequest();

		assertThat(request.protocol(), is(NcipProtocol.PROTOCOL));
		assertThat(request.role(), is(LifecycleRole.BORROWER));
		assertThat(request.hostLmsCode(), is("ors-host"));
		assertThat(request.correlationId(), is("request-1:BORROWER"));
		assertThat(request.messageKind(), is(NcipProtocol.ACCEPT_ITEM));
		assertThat(request.payload(), containsString("<AcceptItem"));
		assertThat(request.payload(),
			containsString("<AgencyId>borrower-agency</AgencyId>"));
		assertThat(request.payload(),
			containsString("<RequestIdentifierValue>request-1:BORROWER</RequestIdentifierValue>"));
		assertThat(request.payload(),
			containsString("<ItemIdentifierValue>barcode-1</ItemIdentifierValue>"));
		assertThat(request.payload(), containsString("<ItemIdentifierType"));
		assertThat(request.payload(), containsString(">barcode</"));
		assertThat(request.payload(),
			containsString("<Title>A Philosophy of Software Design, 2nd Edition</Title>"));
		assertDoesNotThrow(() -> validator.validate(request.payload()));
		assertThat(localRequest.getLocalId(), is("borrower-remote"));
		assertThat(localRequest.getLocalStatus(), is("CONFIRMED"));
		assertThat(localRequest.getRawLocalStatus(),
			is(NcipProtocol.ACCEPT_ITEM_RESPONSE));
	}

	@Test
	void authenticatesPatronUsingNcipLookupUserAuthenticationInput() {
		final var httpClient = mock(HttpClient.class);
		final var client = clientWith(
			new CapturingTransport(response("remote-request")),
			httpClient);
		when(httpClient.exchange(any(HttpRequest.class), eq(Argument.of(String.class))))
			.thenReturn(Mono.just(HttpResponse.ok(validLookupUserResponse())));

		final var patron = singleValueFrom(client.patronAuth(
			"BASIC/BARCODE+PIN",
			"rincewind",
			"RW"));

		final var requestCaptor = org.mockito.ArgumentCaptor.forClass(HttpRequest.class);
		verify(httpClient).exchange(requestCaptor.capture(), eq(Argument.of(String.class)));
		final var body = (String) requestCaptor.getValue().getBody(String.class).orElseThrow();

		assertThat(body, containsString("<LookupUser"));
		assertThat(body, containsString("<AuthenticationInputType>Username</AuthenticationInputType>"));
		assertThat(body, containsString("<AuthenticationInputData>rincewind</AuthenticationInputData>"));
		assertThat(body, containsString("<AuthenticationInputType>Password</AuthenticationInputType>"));
		assertThat(body, containsString("<AuthenticationInputData>RW</AuthenticationInputData>"));
		assertDoesNotThrow(() -> validator.validate(body));
		assertThat(patron.getFirstLocalId(), is("rincewind-user-0001"));
		assertThat(patron.getLocalNames(), is(List.of("Rincewind")));
		assertThat(patron.getLocalHomeLibraryCode(), is("unseen-main"));
		assertThat(patron.getLocalPatronType(), is("Patron"));
	}

	@Test
	void aSignInTheApplianceAnswersWithUnknownUserFindsNoPatron() {
		final var httpClient = mock(HttpClient.class);
		final var client = clientWith(
			new CapturingTransport(response("remote-request")),
			httpClient);
		when(httpClient.exchange(any(HttpRequest.class), eq(Argument.of(String.class))))
			.thenReturn(Mono.just(HttpResponse.ok(unknownUserLookupUserResponse())));

		final var patron = client.patronAuth("BASIC/BARCODE+PIN", "rincewind", "wrong-pin").blockOptional();

		assertThat(patron.isPresent(), is(false));
	}

	@Test
	void mapsTheAppliancePatronTypeToTheCanonicalOne() {
		final var mappings = mock(ReferenceValueMappingService.class);
		when(mappings.findMapping("patronType", "ors-host", "Patron", "patronType", "DCB"))
			.thenReturn(Mono.just(ReferenceValueMapping.builder().toValue("ADULT").build()));
		final var client = clientWith(mappings);

		assertThat(singleValueFrom(client.findCanonicalPatronType("Patron", "rincewind-user-0001")),
			is("ADULT"));
	}

	@Test
	void mapsTheCanonicalPatronTypeToTheApplianceOne() {
		final var mappings = mock(ReferenceValueMappingService.class);
		when(mappings.findMapping("patronType", "DCB", "ADULT", "patronType", "ors-host"))
			.thenReturn(Mono.just(ReferenceValueMapping.builder().toValue("Patron").build()));
		final var client = clientWith(mappings);

		assertThat(singleValueFrom(client.findLocalPatronType("ADULT")), is("Patron"));
	}

	@Test
	void looksUpPatronByUsernameUsingNcipLookupUserUserId() {
		final var httpClient = mock(HttpClient.class);
		final var client = clientWith(
			new CapturingTransport(response("remote-request")),
			httpClient);
		when(httpClient.exchange(any(HttpRequest.class), eq(Argument.of(String.class))))
			.thenReturn(Mono.just(HttpResponse.ok(validLookupUserResponse())));

		final var patron = singleValueFrom(client.getPatronByUsername("rincewind"));

		final var requestCaptor = org.mockito.ArgumentCaptor.forClass(HttpRequest.class);
		verify(httpClient).exchange(requestCaptor.capture(), eq(Argument.of(String.class)));
		final var body = (String) requestCaptor.getValue().getBody(String.class).orElseThrow();

		assertThat(body, containsString("<LookupUser"));
		assertThat(body, containsString("<UserIdentifierValue>rincewind</UserIdentifierValue>"));
		assertDoesNotThrow(() -> validator.validate(body));
		assertThat(patron.getFirstLocalId(), is("rincewind-user-0001"));
	}

	@Test
	void looksUpPatronByIdentifierUsingNcipLookupUserUserId() {
		final var httpClient = mock(HttpClient.class);
		final var client = clientWith(
			new CapturingTransport(response("remote-request")),
			httpClient);
		when(httpClient.exchange(any(HttpRequest.class), eq(Argument.of(String.class))))
			.thenReturn(Mono.just(HttpResponse.ok(validLookupUserResponse())));

		final var patron = singleValueFrom(client.getPatronByIdentifier("rincewind-user-0001"));

		final var requestCaptor = org.mockito.ArgumentCaptor.forClass(HttpRequest.class);
		verify(httpClient).exchange(requestCaptor.capture(), eq(Argument.of(String.class)));
		final var body = (String) requestCaptor.getValue().getBody(String.class).orElseThrow();

		assertThat(body, containsString("<LookupUser"));
		assertThat(body, containsString("<UserIdentifierValue>rincewind-user-0001</UserIdentifierValue>"));
		assertDoesNotThrow(() -> validator.validate(body));
		assertThat(patron.getFirstLocalId(), is("rincewind-user-0001"));
	}

	@Test
	void getsItemsUsingNcipLookupItemSet() {
		final var httpClient = mock(HttpClient.class);
		final var agencyRepository = mock(AgencyRepository.class);
		final var locationRepository = mock(LocationRepository.class);
		final var client = clientWith(
			new CapturingTransport(response("remote-request")),
			httpClient,
			agencyRepository,
			locationRepository);
		when(httpClient.exchange(any(HttpRequest.class), eq(Argument.of(String.class))))
			.thenReturn(Mono.just(HttpResponse.ok(validLookupItemSetResponse())));
		DataHostLms hostLms = hostLms();
		DataAgency agency = DataAgency.builder()
			.id(UUID.randomUUID())
			.code("ors-unseen")
			.name("The Unseen University")
			.hostLms(DataHostLms.builder().id(UUID.randomUUID()).build())
			.isSupplyingAgency(true)
			.build();
		Location location = Location.builder()
			.id(UUID.randomUUID())
			.code("UNSEEN-MAIN-1")
			.name("Unseen Main Library")
			.type("PICKUP")
			.hostSystem(hostLms)
			.agency(agency)
			.isPickup(true)
			.build();
		when(agencyRepository.findOneByCode("ors-unseen"))
			.thenReturn(Mono.just(agency));
		when(locationRepository.findOneByCode("UNSEEN-MAIN-1"))
			.thenReturn(Mono.just(location));

		final var items = singleValueFrom(client.getItems(BibRecord.builder()
			.sourceRecordId("uu-fhs-0001")
			.build()));

		final var requestCaptor = org.mockito.ArgumentCaptor.forClass(HttpRequest.class);
		verify(httpClient).exchange(requestCaptor.capture(), eq(Argument.of(String.class)));
		final var body = (String) requestCaptor.getValue().getBody(String.class).orElseThrow();

		assertThat(body, containsString("<LookupItemSet"));
		assertThat(body, containsString("<BibliographicRecordIdentifier>uu-fhs-0001</BibliographicRecordIdentifier>"));
		assertDoesNotThrow(() -> validator.validate(body));
		assertThat(items.size(), is(1));
		assertThat(items.getFirst().getLocalId(), is("UU-FHS-0001"));
		assertThat(items.getFirst().getLocalBibId(), is("uu-fhs-0001"));
		assertThat(items.getFirst().getBarcode(), is("UU-FHS-0001"));
		assertThat(items.getFirst().getLocation().getCode(), is("UNSEEN-MAIN-1"));
		assertThat(items.getFirst().getAgencyCode(), is("ors-unseen"));
		assertThat(items.getFirst().getHostLmsCode(), is("ors-host"));
		assertThat(items.getFirst().getStatus().getCode(), is(ItemStatusCode.AVAILABLE));
		assertThat(items.getFirst().getCanonicalItemType(), is("CIRC"));
		assertThat(items.getFirst().getItemAccessType(), is("E"));
		assertThat(items.getFirst().getElectronicResourceUrl(), is("https://catalogue.example/colour-of-magic"));
		assertThat(items.getFirst().getAvailabilityReason().code(), is("LICENCE_RESTRICTED"));
		assertThat(items.getFirst().getAvailabilityReason().label(), is("Available to library members"));
	}

	@Test
	void getsItemsUsingNcipLookupItemSetWhenLocationIsNotConfiguredInDcb() {
		final var httpClient = mock(HttpClient.class);
		final var agencyRepository = mock(AgencyRepository.class);
		final var locationRepository = mock(LocationRepository.class);
		final var client = clientWith(
			new CapturingTransport(response("remote-request")),
			httpClient,
			agencyRepository,
			locationRepository);
		when(httpClient.exchange(any(HttpRequest.class), eq(Argument.of(String.class))))
			.thenReturn(Mono.just(HttpResponse.ok(validLookupItemSetResponse())));
		DataAgency agency = DataAgency.builder()
			.id(UUID.randomUUID())
			.code("ors-unseen")
			.name("The Unseen University")
			.hostLms(DataHostLms.builder().id(UUID.randomUUID()).code("ors-host").build())
			.isSupplyingAgency(true)
			.build();
		when(agencyRepository.findOneByCode("ors-unseen"))
			.thenReturn(Mono.just(agency));
		when(locationRepository.findOneByCode("UNSEEN-MAIN-1"))
			.thenReturn(Mono.empty());

		final var items = singleValueFrom(client.getItems(BibRecord.builder()
			.sourceRecordId("uu-fhs-0001")
			.build()));

		assertThat(items.size(), is(1));
		assertThat(items.getFirst().getLocalId(), is("UU-FHS-0001"));
		assertThat(items.getFirst().getLocation().getCode(), is("UNSEEN-MAIN-1"));
		assertThat(items.getFirst().getLocation().getName(), is("UNSEEN-MAIN-1"));
		assertThat(items.getFirst().getAgencyCode(), is("ors-unseen"));
	}

	@Test
	void limitsConcurrentLocationLookupsForLargeNcipItemSets() {
		final var httpClient = mock(HttpClient.class);
		final var agencyRepository = mock(AgencyRepository.class);
		final var locationRepository = mock(LocationRepository.class);
		final var client = clientWith(
			new CapturingTransport(response("remote-request")),
			httpClient,
			agencyRepository,
			locationRepository);
		when(httpClient.exchange(any(HttpRequest.class), eq(Argument.of(String.class))))
			.thenReturn(Mono.just(HttpResponse.ok(lookupItemSetResponseWithItems(12))));
		DataHostLms hostLms = hostLms();
		DataAgency agency = DataAgency.builder()
			.id(UUID.randomUUID())
			.code("ors-unseen")
			.name("The Unseen University")
			.hostLms(hostLms)
			.isSupplyingAgency(true)
			.build();
		Location location = Location.builder()
			.id(UUID.randomUUID())
			.code("UNSEEN-MAIN-1")
			.name("Unseen Main Library")
			.type("PICKUP")
			.hostSystem(hostLms)
			.agency(agency)
			.isPickup(true)
			.build();
		when(agencyRepository.findOneByCode("ors-unseen"))
			.thenReturn(Mono.just(agency));

		AtomicInteger inFlight = new AtomicInteger();
		AtomicInteger peakInFlight = new AtomicInteger();
		when(locationRepository.findOneByCode(any())).thenAnswer(ignored -> Mono.defer(() -> {
			int current = inFlight.incrementAndGet();
			peakInFlight.accumulateAndGet(current, Math::max);
			return Mono.delay(Duration.ofMillis(25))
				.thenReturn(location)
				.doOnSuccess(ignoredLocation -> inFlight.decrementAndGet());
		}));

		final var items = singleValueFrom(client.getItems(BibRecord.builder()
			.sourceRecordId("uu-fhs-0001")
			.build()));

		assertThat(items.size(), is(12));
		assertThat(peakInFlight.get(), is(4));
		assertThat(inFlight.get(), is(0));
	}

	@Test
	void baseHostLmsClientReturnsEmptyForUnsupportedMethods() {
		final var client = new BaseOnlyClient(hostLms());

		assertThat(client.getItemByBarcode("barcode").blockOptional().isEmpty(),
			is(true));
	}

	@Test
	void reportsAnUnknownUserAsPatronNotFound() {
		final var httpClient = mock(HttpClient.class);
		final var client = clientWith(
			new CapturingTransport(response("remote-request")),
			httpClient);
		when(httpClient.exchange(any(HttpRequest.class), eq(Argument.of(String.class))))
			.thenReturn(Mono.just(HttpResponse.ok(unknownUserLookupUserResponse())));

		final var error = assertThrows(PatronNotFoundInHostLmsException.class,
			() -> singleValueFrom(client.getPatronByIdentifier("nobody-0002")));

		assertThat(error.getMessage(), containsString("nobody-0002"));
	}

	private static ORSApplianceHostLMS clientWith(
		DeclarativeRequestTransport transport) {

		return clientWith(transport, mock(HttpClient.class));
	}

	private static ORSApplianceHostLMS clientWith(
		DeclarativeRequestTransport transport,
		HttpClient httpClient) {

		return clientWith(
			transport,
			httpClient,
			mock(AgencyRepository.class),
			mock(LocationRepository.class));
	}

	private static ORSApplianceHostLMS clientWith(
		DeclarativeRequestTransport transport,
		HttpClient httpClient,
		AgencyRepository agencyRepository,
		LocationRepository locationRepository) {

		return clientWith(transport, httpClient, agencyRepository, locationRepository,
			mock(ReferenceValueMappingService.class));
	}

	private static ORSApplianceHostLMS clientWith(ReferenceValueMappingService mappings) {
		final var agencyRepository = mock(AgencyRepository.class);

		return clientWith(new CapturingTransport(response("remote-request")),
			mock(HttpClient.class), agencyRepository, mock(LocationRepository.class), mappings);
	}

	private static ORSApplianceHostLMS clientWith(
		DeclarativeRequestTransport transport,
		HttpClient httpClient,
		AgencyRepository agencyRepository,
		LocationRepository locationRepository,
		ReferenceValueMappingService mappings) {

		return new ORSApplianceHostLMS(
			hostLms(),
			transport,
			new NcipPayloadBuilder(),
			httpClient,
			ncipIdentityConfiguration(),
			new NcipAddressResolver(agencyRepository, mock(HostLmsService.class)),
			agencyRepository,
			locationRepository,
			disabledPeerAuthorizationService(),
			mappings);
	}

	private static NcipPeerAuthorizationService disabledPeerAuthorizationService() {
		return new NcipPeerAuthorizationService(
			new DcbPeerAuthProperties(),
			mock(PeerTokenSigner.class),
			ncipIdentityConfiguration());
	}

	private static DataHostLms hostLms() {
		return DataHostLms.builder()
			.code("ors-host")
			.name("ORS Host")
			.clientConfig(Map.of(
				ORSApplianceHostLMS.NCIP_ENDPOINT_URL_KEY,
				"https://ors.example.org/ncip/v2_02",
				NcipHostLmsConfiguration.NCIP_SYSTEM_ID_KEY,
				"ors-host-system",
				"default-agency-code",
				"ors-unseen"))
			.build();
	}

	private static NcipIdentityConfiguration ncipIdentityConfiguration() {
		final var configuration = new NcipIdentityConfiguration();
		configuration.setSystemId("dcb-system");
		configuration.setAgencyId("dcb-agency");
		return configuration;
	}

	private static String validLookupUserResponse() {
		return """
			<NCIPMessage xmlns="http://www.niso.org/2008/ncip" xmlns:ncip="http://www.niso.org/2008/ncip" xmlns:openrs="https://openrs.org/ncip/fallback-host" ncip:version="2.02">
			  <LookupUserResponse>
			    <ResponseHeader>
			      <FromAgencyId>
			        <AgencyId>ors-unseen</AgencyId>
			      </FromAgencyId>
			    </ResponseHeader>
			    <UserId>
			      <AgencyId>ors-unseen</AgencyId>
			      <UserIdentifierValue>rincewind-user-0001</UserIdentifierValue>
			    </UserId>
			    <UserOptionalFields>
			      <NameInformation>
			        <PersonalNameInformation>
			          <UnstructuredPersonalUserName>Rincewind</UnstructuredPersonalUserName>
			        </PersonalNameInformation>
			      </NameInformation>
			      <UserPrivilege>
			        <AgencyId>unseen-main</AgencyId>
			        <AgencyUserPrivilegeType>Patron</AgencyUserPrivilegeType>
			      </UserPrivilege>
			    </UserOptionalFields>
			  </LookupUserResponse>
			</NCIPMessage>
			""";
	}

	private static String unknownUserLookupUserResponse() {
		return """
			<NCIPMessage xmlns="http://www.niso.org/2008/ncip" xmlns:ncip="http://www.niso.org/2008/ncip" ncip:version="2.02">
			  <LookupUserResponse>
			    <ResponseHeader>
			      <FromAgencyId>
			        <AgencyId>ors-unseen</AgencyId>
			      </FromAgencyId>
			    </ResponseHeader>
			    <Problem>
			      <ProblemType>Unknown User</ProblemType>
			      <ProblemDetail>No patron has this identifier</ProblemDetail>
			      <ProblemElement>UserIdentifierValue</ProblemElement>
			      <ProblemValue>nobody-0002</ProblemValue>
			    </Problem>
			  </LookupUserResponse>
			</NCIPMessage>
			""";
	}

	private static String validLookupItemSetResponse() {
		return """
			<NCIPMessage xmlns="http://www.niso.org/2008/ncip" xmlns:ncip="http://www.niso.org/2008/ncip" xmlns:openrs="https://openrs.org/ncip/fallback-host" ncip:version="2.02">
			  <LookupItemSetResponse>
			    <ResponseHeader>
			      <FromAgencyId>
			        <AgencyId>ors-unseen</AgencyId>
			      </FromAgencyId>
			    </ResponseHeader>
			    <BibInformation>
			      <BibliographicId>
			        <BibliographicRecordId>
			          <BibliographicRecordIdentifier>uu-fhs-0001</BibliographicRecordIdentifier>
			          <AgencyId>ors-unseen</AgencyId>
			        </BibliographicRecordId>
			      </BibliographicId>
			      <HoldingsSet>
			        <ItemInformation>
			          <ItemId>
			            <ItemIdentifierValue>UU-FHS-0001</ItemIdentifierValue>
			          </ItemId>
			          <ItemOptionalFields>
			            <CirculationStatus>Available</CirculationStatus>
			            <ItemDescription>
			              <CallNumber>PRATCHETT COLOUR</CallNumber>
			            </ItemDescription>
			            <Location>
			              <LocationType>Permanent Location</LocationType>
			              <LocationName>
			                <LocationNameInstance>
			                  <LocationNameLevel>1</LocationNameLevel>
			                  <LocationNameValue>UNSEEN-MAIN-1</LocationNameValue>
			                </LocationNameInstance>
			              </LocationName>
			            </Location>
			            <ElectronicResource>
			              <ReferenceToResource>https://catalogue.example/colour-of-magic</ReferenceToResource>
			            </ElectronicResource>
			            <Ext>
			              <openrs:ItemAccessType>E</openrs:ItemAccessType>
			              <openrs:AvailabilityReason code="LICENCE_RESTRICTED">Available to library members</openrs:AvailabilityReason>
			            </Ext>
			          </ItemOptionalFields>
			        </ItemInformation>
			      </HoldingsSet>
			    </BibInformation>
			  </LookupItemSetResponse>
			</NCIPMessage>
			""";
	}

	private static String lookupItemSetResponseWithItems(int itemCount) {
		StringBuilder items = new StringBuilder();
		for (int index = 0; index < itemCount; index++) {
			items.append("""
				<ItemInformation>
				  <ItemId><ItemIdentifierValue>UU-FHS-%1$d</ItemIdentifierValue></ItemId>
				  <ItemOptionalFields>
				    <CirculationStatus>Available</CirculationStatus>
				    <Location><LocationName><LocationNameInstance>
				      <LocationNameValue>UNSEEN-MAIN-%1$d</LocationNameValue>
				    </LocationNameInstance></LocationName></Location>
				  </ItemOptionalFields>
				</ItemInformation>
				""".formatted(index));
		}

		return """
			<NCIPMessage xmlns="http://www.niso.org/2008/ncip" ncip:version="2.02" xmlns:ncip="http://www.niso.org/2008/ncip">
			  <LookupItemSetResponse>
			    <ResponseHeader><FromAgencyId><AgencyId>ors-unseen</AgencyId></FromAgencyId></ResponseHeader>
			    <BibInformation><HoldingsSet>%s</HoldingsSet></BibInformation>
			  </LookupItemSetResponse>
			</NCIPMessage>
			""".formatted(items);
	}

	private static DeclarativeTransportResponse response(String remoteRequestId) {
		final var responseKind = remoteRequestId.startsWith("borrower")
			? NcipProtocol.ACCEPT_ITEM_RESPONSE
			: NcipProtocol.REQUEST_ITEM_RESPONSE;

		return new DeclarativeTransportResponse(
			remoteRequestId,
			"CONFIRMED",
			responseKind,
			"raw-message");
	}

	private static class CapturingTransport implements DeclarativeRequestTransport {
		private final DeclarativeTransportResponse response;
		private final List<DeclarativeTransportRequest> requests = new ArrayList<>();

		CapturingTransport(DeclarativeTransportResponse response) {
			this.response = response;
		}

		@Override
		public Mono<DeclarativeTransportResponse> send(
			DeclarativeTransportRequest request) {

			requests.add(request);
			return Mono.just(response);
		}

		DeclarativeTransportRequest onlyRequest() {
			assertThat(requests.size(), is(1));
			return requests.getFirst();
		}
	}

	private static class BaseOnlyClient extends AbstractHostLmsClient {
		BaseOnlyClient(HostLms hostLms) {
			super(hostLms);
		}
	}
}
