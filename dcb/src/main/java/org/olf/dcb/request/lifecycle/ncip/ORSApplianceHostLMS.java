package org.olf.dcb.request.lifecycle.ncip;

import io.micronaut.context.annotation.Parameter;
import io.micronaut.context.annotation.Prototype;
import io.micronaut.core.annotation.Creator;
import io.micronaut.core.annotation.NonNull;
import io.micronaut.core.type.Argument;
import io.micronaut.core.util.StringUtils;
import static services.k_int.utils.MapUtils.getAsOptionalString;
import lombok.extern.slf4j.Slf4j;
import io.micronaut.http.HttpRequest;
import io.micronaut.http.MediaType;
import io.micronaut.http.client.HttpClient;
import io.micronaut.http.client.annotation.Client;
import java.io.ByteArrayInputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import javax.xml.parsers.DocumentBuilderFactory;
import org.olf.dcb.core.interaction.PatronNotFoundInHostLmsException;
import org.olf.dcb.core.interaction.ncip.NcipProtocol;
import org.olf.dcb.core.interaction.AbstractHostLmsClient;
import org.olf.dcb.core.interaction.ConfigurationReport;
import org.olf.dcb.core.interaction.HostLmsPropertyDefinition;
import org.olf.dcb.core.interaction.LocalRequest;
import org.olf.dcb.core.interaction.PingResponse;
import org.olf.dcb.core.interaction.Patron;
import org.olf.dcb.core.interaction.PlaceHoldRequestParameters;
import org.olf.dcb.core.model.BibRecord;
import org.olf.dcb.core.model.DataAgency;
import org.olf.dcb.core.model.DataHostLms;
import org.olf.dcb.core.model.HostLms;
import org.olf.dcb.core.model.Item;
import org.olf.dcb.core.model.AvailabilityReason;
import org.olf.dcb.core.model.ItemStatus;
import org.olf.dcb.core.model.ItemStatusCode;
import org.olf.dcb.core.model.Location;
import org.olf.dcb.core.model.ReferenceValueMapping;
import org.olf.dcb.core.svc.ReferenceValueMappingService;
import org.olf.dcb.core.interaction.shared.NoPatronTypeMappingFoundException;
import org.olf.dcb.request.lifecycle.DeclarativeRequestTransport;
import org.olf.dcb.request.lifecycle.DeclarativeTransportRequest;
import org.olf.dcb.request.lifecycle.DeclarativeTransportResponse;
import org.olf.dcb.request.lifecycle.LifecycleOperation;
import org.olf.dcb.request.lifecycle.LifecycleRole;
import org.olf.dcb.request.lifecycle.ncip.peerauth.NcipPeerAuthorizationService;
import org.olf.dcb.request.lifecycle.ncip.peerauth.NcipPeerAuthProfile;
import org.olf.dcb.storage.AgencyRepository;
import org.olf.dcb.storage.LocationRepository;
import reactor.core.publisher.Mono;
import reactor.core.publisher.Flux;

@Slf4j
@Prototype
public class ORSApplianceHostLMS extends AbstractHostLmsClient {
	private static final String UNKNOWN_USER_PROBLEM_TYPE = "Unknown User";
	public static final String NCIP_ENDPOINT_URL_KEY
		= NcipHostLmsConfiguration.ENDPOINT_URL_KEY;

	private static final String REQUEST_TYPE = "Hold";
	private static final String REQUEST_SCOPE_TYPE = "Bibliographic Item";
	private static final String REQUESTED_ACTION_TYPE = "Accept For Loan";
	private static final int ITEM_LOCATION_LOOKUP_CONCURRENCY = 4;

	private final DeclarativeRequestTransport transport;
	private final NcipPayloadBuilder payloadBuilder;
	private final HttpClient httpClient;
	private final NcipHostLmsConfiguration hostLmsConfiguration;
	private final NcipIdentityConfiguration ncipIdentityConfiguration;
	private final NcipAddressResolver addressResolver;
	private final AgencyRepository agencyRepository;
	private final LocationRepository locationRepository;
	private final NcipPeerAuthorizationService peerAuthorizationService;
	private final ReferenceValueMappingService referenceValueMappingService;

	@Creator
	public ORSApplianceHostLMS(
		@Parameter HostLms hostLms,
		DeclarativeRequestTransport transport,
		NcipPayloadBuilder payloadBuilder,
		@Client("/") HttpClient httpClient,
		NcipIdentityConfiguration ncipIdentityConfiguration,
		NcipAddressResolver addressResolver,
		AgencyRepository agencyRepository,
		LocationRepository locationRepository,
		NcipPeerAuthorizationService peerAuthorizationService,
		ReferenceValueMappingService referenceValueMappingService) {

		super(hostLms);
		this.transport = transport;
		this.payloadBuilder = payloadBuilder;
		this.httpClient = httpClient;
		this.hostLmsConfiguration = new NcipHostLmsConfiguration();
		this.ncipIdentityConfiguration = ncipIdentityConfiguration;
		this.addressResolver = addressResolver;
		this.agencyRepository = agencyRepository;
		this.locationRepository = locationRepository;
		this.peerAuthorizationService = peerAuthorizationService;
		this.referenceValueMappingService = referenceValueMappingService;
	}

	@Override
	public List<HostLmsPropertyDefinition> getSettings() {
		return java.util.stream.Stream.concat(
			List.of(
				NcipHostLmsConfiguration.ENDPOINT_URL,
				NcipHostLmsConfiguration.NCIP_SYSTEM_ID,
				NcipHostLmsConfiguration.NCIP_AGENCY_ID).stream(),
			NcipPeerAuthProfile.settings().stream()).toList();
	}

	// The NCIP SystemId is read under three spellings (NcipHostLmsConfiguration.findNcipSystemId);
	// the by-name check HostLmsClient makes knows only one
	@Override
	public List<String> missingConfiguration() {
		final var systemIdFound = hostLmsConfiguration.findNcipSystemId(getConfig()).isPresent();

		return getSettings().stream()
			.filter(setting -> Boolean.TRUE.equals(setting.getMandatory()))
			.map(HostLmsPropertyDefinition::getName)
			.filter(name -> !(systemIdFound && NcipHostLmsConfiguration.NCIP_SYSTEM_ID_KEY.equals(name)))
			.filter(name -> getAsOptionalString(getConfig(), name).filter(StringUtils::hasText).isEmpty())
			.toList();
	}

	/**
	 * One appliance can front several libraries on a single NCIP endpoint. The
	 * NCIP SystemId is what names the logical circulation system behind that shared
	 * endpoint, so it qualifies the endpoint URL unless an explicit
	 * base-url-qualifier has been configured (registration sets one to the peer's
	 * self slug).
	 */
	@Override
	public @NonNull String getClientId() {
		try {
			return qualifySystemIdentity(
				hostLmsConfiguration.endpointUriFor(getHostLms()).resolve("/").toString(),
				hostLmsConfiguration.ncipSystemIdFor(getHostLms()));
		}
		catch (RuntimeException configurationProblem) {
			// getClientId feeds equality comparisons in workflow routing and item
			// resolution. Throwing from there would abort a patron request over a
			// configuration gap, so degrade to the per-record fallback instead.
			log.warn("Unable to derive system identity for Host LMS {} ({}); "
					+ "falling back to Host LMS code, shared appliances will not be detected",
				getHostLmsCode(), configurationProblem.toString());

			return super.getClientId();
		}
	}

	@Override
	public Mono<LocalRequest> placeHoldRequestAtSupplyingAgency(
		PlaceHoldRequestParameters parameters) {

		final var correlationId = correlationIdFor(
			parameters,
			LifecycleRole.SUPPLIER);
		final var supplyingAgencyId = addressResolver.agencyIdForHost(getHostLms());

		return addressResolver.agencyIdForLocalAgencyCode(
				parameters.getRequestingAgencyCode(),
				ncipIdentityConfiguration.getAgencyId())
			.flatMap(requestingAgencyId -> send(
				parameters,
				LifecycleRole.SUPPLIER,
				NcipProtocol.REQUEST_ITEM,
				correlationId,
				payloadBuilder.requestItem(new NcipRequestItemPayload(
					party(
						requestingAgencyId,
						supplyingAgencyId),
					requestingAgencyId,
					firstText(
						parameters.getLocalPatronBarcode(),
						parameters.getLocalPatronId(),
						parameters.getPatronRequestId()),
					firstText(
						parameters.getSupplyingLocalBibId(),
						parameters.getLocalBibId(),
						parameters.getPatronRequestId()),
					supplyingAgencyId,
					supplyingAgencyId,
					"barcode",
					optionalNcipItemBarcode(
						NcipProtocol.REQUEST_ITEM,
						parameters.getLocalItemBarcode(),
						parameters.getSupplyingLocalItemBarcode(),
						parameters.getLocalItemId(),
						parameters.getSupplyingLocalItemId()),
					firstTextOrNull(
						parameters.getSupplyingLocalItemId(),
						parameters.getLocalItemId()),
					correlationId,
					REQUEST_TYPE,
					REQUEST_SCOPE_TYPE,
					bibliographicDescription(parameters, supplyingAgencyId),
					requireShippingContext(parameters),
					true))));
	}

	private static org.olf.dcb.core.interaction.RequestShippingContext requireShippingContext(
		PlaceHoldRequestParameters parameters) {

		if (parameters.getShippingContext() == null) {
			throw new IllegalStateException("Cannot route supplier request: shipping context is missing");
		}
		return parameters.getShippingContext();
	}

	@Override
	public Mono<LocalRequest> placeHoldRequestAtBorrowingAgency(
		PlaceHoldRequestParameters parameters) {

		final var correlationId = correlationIdFor(
			parameters,
			LifecycleRole.BORROWER);
		final var borrowingAgencyId = addressResolver.agencyIdForHost(getHostLms());

		return Mono.zip(
				addressResolver.agencyIdForLocalAgencyCode(
					parameters.getSupplyingAgencyCode(),
					ncipIdentityConfiguration.getAgencyId()),
				addressResolver.agencyIdForLocalAgencyCode(
					parameters.getRequestingAgencyCode(),
					borrowingAgencyId))
			.flatMap(tuple -> send(
				parameters,
				LifecycleRole.BORROWER,
				NcipProtocol.ACCEPT_ITEM,
				correlationId,
				payloadBuilder.acceptItem(new NcipAcceptItemPayload(
					party(tuple.getT1(), borrowingAgencyId),
					correlationId,
					REQUESTED_ACTION_TYPE,
					tuple.getT2(),
					firstText(
						parameters.getLocalPatronBarcode(),
						parameters.getLocalPatronId(),
						parameters.getPatronRequestId()),
					tuple.getT1(),
					"barcode",
					requiredNcipItemBarcode(
						NcipProtocol.ACCEPT_ITEM,
						parameters.getSupplyingLocalItemBarcode(),
						parameters.getLocalItemBarcode(),
						parameters.getSupplyingLocalItemId(),
						parameters.getLocalItemId()),
					bibliographicDescription(parameters, tuple.getT1())))));
	}

	@Override
	public Mono<List<Item>> getItems(BibRecord bibRecord) {
		final var bibliographicRecordIdentifier = firstText(
			bibRecord.getSourceRecordId(),
			bibRecord.getId() != null ? bibRecord.getId().toString() : null);
		final var agencyCode = firstText(getDefaultAgencyCode(), getHostLmsCode());
		final var payload = payloadBuilder.lookupItemSet(new NcipLookupItemSetPayload(
			party(ncipIdentityConfiguration.getAgencyId(), agencyCode),
			bibliographicRecordIdentifier,
			agencyCode));

		return postLookupItemSet(payload)
			.flatMap(xml -> lookupItemSetResponseToItems(xml, bibliographicRecordIdentifier, agencyCode));
	}

	@Override
	public Mono<Patron> patronAuth(
		String authProfile,
		String patronPrinciple,
		String secret) {

		final var payload = payloadBuilder.lookupUser(new NcipLookupUserPayload(
			party(ncipIdentityConfiguration.getAgencyId(), getDefaultAgencyCode()),
			getDefaultAgencyCode(),
			patronPrinciple,
			secret));

		// No patron is how a sign-in says the credentials were refused; any other problem is still an error
		return postLookupUser(payload)
			.map(ORSApplianceHostLMS::lookupUserResponseToPatron)
			.onErrorResume(NcipUnknownUserException.class, unknownUser -> Mono.empty());
	}

	@Override
	public Mono<String> findCanonicalPatronType(String localPatronType, String localId) {
		if (localPatronType == null) {
			return Mono.empty();
		}

		return referenceValueMappingService.findMapping("patronType",
				getHostLmsCode(), localPatronType, "patronType", "DCB")
			.map(ReferenceValueMapping::getToValue)
			.switchIfEmpty(Mono.error(new NoPatronTypeMappingFoundException(
				"Unable to map patron type \"" + localPatronType + "\" on ORS Appliance Host LMS: \""
					+ getHostLmsCode() + "\" to canonical value",
				getHostLmsCode(), localPatronType)));
	}

	@Override
	public Mono<String> findLocalPatronType(String canonicalPatronType) {
		if (canonicalPatronType == null) {
			return Mono.empty();
		}

		return referenceValueMappingService.findMapping("patronType",
				"DCB", canonicalPatronType, "patronType", getHostLmsCode())
			.map(ReferenceValueMapping::getToValue)
			.switchIfEmpty(Mono.error(new NoPatronTypeMappingFoundException(
				"Unable to map canonical patron type \"" + canonicalPatronType
					+ "\" to a patron type on ORS Appliance Host LMS: \"" + getHostLmsCode() + "\"",
				getHostLmsCode(), canonicalPatronType)));
	}

	@Override
	public Mono<Patron> getPatronByIdentifier(String identifier) {
		return lookupUserByIdentifier(identifier);
	}

	@Override
	public Mono<Patron> getPatronByUsername(String username) {
		return lookupUserByIdentifier(username);
	}

	private Mono<Patron> lookupUserByIdentifier(String identifier) {
		final var payload = payloadBuilder.lookupUser(new NcipLookupUserPayload(
			party(ncipIdentityConfiguration.getAgencyId(), getDefaultAgencyCode()),
			getDefaultAgencyCode(),
			identifier,
			null));

		return postLookupUser(payload)
			.map(ORSApplianceHostLMS::lookupUserResponseToPatron)
			.onErrorMap(NcipUnknownUserException.class,
				unknownUser -> new PatronNotFoundInHostLmsException(identifier, getHostLmsCode()));
	}

	private Mono<String> postLookupUser(String payload) {
		final var endpoint = hostLmsConfiguration.endpointUriFor(getHostLms());
		final var request = peerAuthorizationService.authorize(
			HttpRequest.POST(endpoint, payload)
			.contentType(MediaType.APPLICATION_XML_TYPE)
			.accept(MediaType.APPLICATION_XML_TYPE),
			getHostLms());

		return Mono.from(httpClient.exchange(request, Argument.of(String.class)))
			.map(response -> response.getBody()
				.orElseThrow(() -> new NcipProblemException(
				"NCIP LookupUserResponse body is empty")));
	}

	private static NcipBibliographicDescription bibliographicDescription(
		PlaceHoldRequestParameters parameters,
		String bibliographicRecordAgencyId) {

		return new NcipBibliographicDescription(
			parameters.getTitle(),
			null,
			firstTextOrNull(
				parameters.getLocalBibId(),
				parameters.getSupplyingLocalBibId(),
				parameters.getPatronRequestId()),
			bibliographicRecordAgencyId,
			requiredNcipItemBarcode(
				NcipProtocol.ACCEPT_ITEM,
				parameters.getSupplyingLocalItemBarcode(),
				parameters.getLocalItemBarcode(),
				parameters.getSupplyingLocalItemId(),
				parameters.getLocalItemId()),
			null);
	}

	private Mono<String> postLookupItemSet(String payload) {
		final var endpoint = hostLmsConfiguration.endpointUriFor(getHostLms());
		final var request = peerAuthorizationService.authorize(
			HttpRequest.POST(endpoint, payload)
			.contentType(MediaType.APPLICATION_XML_TYPE)
			.accept(MediaType.APPLICATION_XML_TYPE),
			getHostLms());

		return Mono.from(httpClient.exchange(request, Argument.of(String.class)))
			.map(response -> response.getBody()
				.orElseThrow(() -> new NcipProblemException(
					"NCIP LookupItemSetResponse body is empty")));
	}

	private NcipParty party(String fromAgencyId, String toAgencyId) {
		return new NcipParty(
			fromAgencyId,
			toAgencyId,
			ncipIdentityConfiguration.getSystemId(),
			addressResolver.systemIdForHost(getHostLms()));
	}

	private Mono<LocalRequest> send(
		PlaceHoldRequestParameters parameters,
		LifecycleRole role,
		String messageKind,
		String correlationId,
		String payload) {

		return transport.send(new DeclarativeTransportRequest(
				NcipProtocol.PROTOCOL,
				role,
				LifecycleOperation.PLACE_REQUEST,
				getHostLmsCode(),
				parameters.getSupplyingAgencyCode(),
				correlationId,
				messageKind,
				payload))
			.map(ORSApplianceHostLMS::toLocalRequest);
	}

	private static LocalRequest toLocalRequest(
		DeclarativeTransportResponse response) {

		return LocalRequest.builder()
			.localId(response.remoteRequestId())
			.localStatus(response.status())
			.rawLocalStatus(response.rawStatus())
			.build();
	}

	private static String correlationIdFor(
		PlaceHoldRequestParameters parameters,
		LifecycleRole role) {

		return "%s:%s".formatted(
			firstText(parameters.getPatronRequestId()),
			role.name());
	}

	private static String firstText(String... values) {
		for (final var value : values) {
			if (value != null && !value.isBlank()) {
				return value;
			}
		}

		throw new IllegalArgumentException("Expected at least one non-blank value");
	}

	private static String firstTextOrNull(String... values) {
		for (final var value : values) {
			if (value != null && !value.isBlank()) {
				return value;
			}
		}

		return null;
	}

	private static String optionalNcipItemBarcode(
		String messageKind,
		String primaryBarcode,
		String secondaryBarcode,
		String... internalItemIds) {

		final var barcode = firstTextOrNull(primaryBarcode, secondaryBarcode);
		if (barcode != null) {
			return barcode;
		}

		if (firstTextOrNull(internalItemIds) != null) {
			throw new IllegalArgumentException(
				"Cannot create NCIP " + messageKind + " item identifier without item barcode");
		}

		return null;
	}

	private static String requiredNcipItemBarcode(
		String messageKind,
		String primaryBarcode,
		String secondaryBarcode,
		String... internalItemIds) {

		final var barcode = optionalNcipItemBarcode(
			messageKind,
			primaryBarcode,
			secondaryBarcode,
			internalItemIds);
		if (barcode == null) {
			throw new IllegalArgumentException(
				"Cannot create NCIP " + messageKind + " without item barcode");
		}

		return barcode;
	}

	private static Patron lookupUserResponseToPatron(String xml) {
		final var document = parse(xml);
		final var lookupUserResponse = Optional.ofNullable(
				document.getDocumentElement())
			.flatMap(element -> firstDescendant(element, NcipProtocol.LOOKUP_USER_RESPONSE))
			.orElseThrow(() -> new NcipProblemException(
				"NCIP response does not contain LookupUserResponse"));

		final var problem = firstDescendant(lookupUserResponse, "Problem");
		if (problem.isPresent()) {
			final var message = "LookupUserResponse contains Problem: "
				+ optionalText(problem.get(), "ProblemDetail").orElse("No problem detail supplied");
			if (optionalText(problem.get(), "ProblemType").filter(UNKNOWN_USER_PROBLEM_TYPE::equals).isPresent()) {
				throw new NcipUnknownUserException(message);
			}
			throw new NcipProblemException(message);
		}

		final var localId = requiredText(lookupUserResponse, "UserIdentifierValue");
		final var displayName = optionalText(lookupUserResponse, "UnstructuredPersonalUserName")
			.orElse(localId);
		final var userPrivilege = firstDescendant(lookupUserResponse, "UserPrivilege");
		final var homeLocationCode = userPrivilege
			.flatMap(privilege -> optionalText(privilege, "AgencyId"))
			.or(() -> optionalText(lookupUserResponse, "AgencyId"))
			.orElse(null);
		final var patronType = userPrivilege
			.flatMap(privilege -> optionalText(privilege, "AgencyUserPrivilegeType"))
			.orElse(null);

		return Patron.builder()
			.localId(List.of(localId))
			.localNames(List.of(displayName))
			.localBarcodes(List.of(localId))
			.uniqueIds(List.of(localId))
			.localPatronType(patronType)
			.localHomeLibraryCode(homeLocationCode)
			.isActive(true)
			.build();
	}

	private Mono<List<Item>> lookupItemSetResponseToItems(
		String xml,
		String bibliographicRecordIdentifier,
		String agencyCode) {

		final var document = parse(xml);
		final var lookupItemSetResponse = Optional.ofNullable(document.getDocumentElement())
			.flatMap(element -> firstDescendant(element, "LookupItemSetResponse"))
			.orElseThrow(() -> new NcipProblemException(
				"NCIP response does not contain LookupItemSetResponse"));

		Optional<String> problem = firstDescendant(lookupItemSetResponse, "Problem")
			.flatMap(element -> optionalText(element, "ProblemDetail"));
		if (problem.isPresent()) {
			if (problem.get().startsWith("No items found")) {
				return Mono.just(List.of());
			}
			return Mono.error(new NcipProblemException(
				"LookupItemSetResponse contains Problem: " + problem.get()));
		}

		List<NcipItemSnapshot> snapshots = itemSnapshots(lookupItemSetResponse);
		return Mono.from(agencyRepository.findOneByCode(agencyCode))
			.map(this::ensureAgencyHasHostLms)
			.switchIfEmpty(Mono.error(new NcipProblemException(
				"DCB agency not found for NCIP LookupItemSet agency " + agencyCode)))
			.flatMapMany(agency -> Flux.fromIterable(snapshots)
				// Each snapshot with a location performs a database lookup. Bound those
				// lookups so a large NCIP response cannot exhaust the R2DBC request queue.
				.flatMap(snapshot -> itemFromSnapshot(snapshot, agency, bibliographicRecordIdentifier),
					ITEM_LOCATION_LOOKUP_CONCURRENCY))
			.collectList();
	}

	private DataAgency ensureAgencyHasHostLms(DataAgency agency) {
		if (agency.getHostLms() == null || isBlank(agency.getHostLms().getCode())) {
			HostLms hostLms = getHostLms();
			agency.setHostLms(hostLms instanceof DataHostLms dataHostLms
				? dataHostLms
				: DataHostLms.builder()
					.id(hostLms.getId())
					.code(hostLms.getCode())
					.name(hostLms.getName())
					.clientConfig(hostLms.getClientConfig())
					.build());
		}
		return agency;
	}

	private static boolean isBlank(String value) {
		return value == null || value.isBlank();
	}

	private Mono<Item> itemFromSnapshot(
		NcipItemSnapshot snapshot,
		DataAgency agency,
		String bibliographicRecordIdentifier) {

		if (snapshot.locationCode() == null) {
			return Mono.just(toItem(snapshot, agency, null, bibliographicRecordIdentifier));
		}
		return Mono.from(locationRepository.findOneByCode(snapshot.locationCode()))
			.switchIfEmpty(Mono.just(transientLocation(snapshot.locationCode(), agency)))
			.map(location -> toItem(snapshot, agency, location, bibliographicRecordIdentifier));
	}

	private Location transientLocation(String locationCode, DataAgency agency) {
		return Location.builder()
			.code(locationCode)
			.name(locationCode)
			.type("UNKNOWN")
			.agency(agency)
			.hostSystem(agency.getHostLms())
			.build();
	}

	private Item toItem(
		NcipItemSnapshot snapshot,
		DataAgency agency,
		Location location,
		String bibliographicRecordIdentifier) {

		return Item.builder()
			.localId(snapshot.itemId())
			.localBibId(bibliographicRecordIdentifier)
			.barcode(snapshot.itemId())
			.callNumber(snapshot.callNumber())
			.status(ItemStatus.builder().code(snapshot.status()).build())
			.location(location)
			.agency(agency)
			.localItemType("fallback-host-item")
			.localItemTypeCode("fallback-host-item")
			.canonicalItemType("CIRC")
			.itemAccessType(snapshot.itemAccessType())
			.electronicResourceUrl(snapshot.electronicResourceUrl())
			.availabilityReason(snapshot.availabilityReason())
			.deleted(false)
			.suppressed(false)
			.sourceHostLmsCode(getHostLmsCode())
			.build();
	}

	private static List<NcipItemSnapshot> itemSnapshots(org.w3c.dom.Element lookupItemSetResponse) {
		final var nodes = lookupItemSetResponse.getElementsByTagNameNS(
			NcipPayloadBuilder.NCIP_NAMESPACE,
			"ItemInformation");
		List<NcipItemSnapshot> snapshots = new ArrayList<>();
		for (int i = 0; i < nodes.getLength(); i++) {
			final var itemInformation = (org.w3c.dom.Element) nodes.item(i);
			String itemId = optionalText(itemInformation, "ItemIdentifierValue").orElse(null);
			if (itemId == null) {
				continue;
			}
			snapshots.add(new NcipItemSnapshot(
				itemId,
				optionalText(itemInformation, "CallNumber").orElse(null),
				optionalText(itemInformation, "LocationNameValue").orElse(null),
				itemStatus(optionalText(itemInformation, "CirculationStatus").orElse(null)),
				itemAccessType(itemInformation),
				optionalText(itemInformation, "ReferenceToResource").orElse(null),
				availabilityReason(itemInformation)));
		}
		return snapshots;
	}

	private static ItemStatusCode itemStatus(String circulationStatus) {
		if (circulationStatus == null) {
			return ItemStatusCode.UNKNOWN;
		}
		return switch (circulationStatus.toLowerCase()) {
			case "available", "available on shelf" -> ItemStatusCode.AVAILABLE;
			case "on loan", "checked out" -> ItemStatusCode.CHECKED_OUT;
			default -> ItemStatusCode.UNAVAILABLE;
		};
	}

	private record NcipItemSnapshot(
		String itemId,
		String callNumber,
		String locationCode,
		ItemStatusCode status,
		String itemAccessType,
		String electronicResourceUrl,
		AvailabilityReason availabilityReason) {
	}

	private static String itemAccessType(org.w3c.dom.Element itemInformation) {
		return optionalExtensionText(itemInformation, "ItemAccessType")
			.filter(value -> value.equals("P") || value.equals("E") || value.equals("?"))
			.orElseGet(() -> optionalText(itemInformation, "ReferenceToResource").isPresent() ? "E" : "?");
	}

	private static AvailabilityReason availabilityReason(org.w3c.dom.Element itemInformation) {
		return firstExtensionDescendant(itemInformation, "AvailabilityReason")
			.map(element -> new AvailabilityReason(
				element.hasAttribute("code") ? element.getAttribute("code") : null,
				element.getTextContent().trim()))
			.filter(reason -> !reason.label().isBlank())
			.orElse(null);
	}

	private static org.w3c.dom.Document parse(String xml) {
		try {
			final var factory = DocumentBuilderFactory.newInstance();
			factory.setNamespaceAware(true);
			return factory.newDocumentBuilder()
				.parse(new ByteArrayInputStream(xml.getBytes(java.nio.charset.StandardCharsets.UTF_8)));
		}
		catch (Exception e) {
			throw new NcipProblemException("Could not parse NCIP LookupUserResponse", e);
		}
	}

	private static Optional<org.w3c.dom.Element> firstDescendant(
		org.w3c.dom.Element element,
		String name) {

		final var nodes = element.getElementsByTagNameNS(
			NcipPayloadBuilder.NCIP_NAMESPACE,
			name);

		if (nodes.getLength() == 0) {
			return Optional.empty();
		}

		return Optional.of((org.w3c.dom.Element) nodes.item(0));
	}

	private static Optional<org.w3c.dom.Element> firstExtensionDescendant(
		org.w3c.dom.Element element,
		String name) {

		final var nodes = element.getElementsByTagNameNS(
			NcipPayloadBuilder.OPENRS_SHIPPING_NAMESPACE,
			name);

		return nodes.getLength() == 0
			? Optional.empty()
			: Optional.of((org.w3c.dom.Element) nodes.item(0));
	}

	private static Optional<String> optionalExtensionText(
		org.w3c.dom.Element element,
		String name) {

		return firstExtensionDescendant(element, name)
			.map(org.w3c.dom.Element::getTextContent)
			.map(String::trim)
			.filter(value -> !value.isBlank());
	}

	private static String requiredText(org.w3c.dom.Element element, String name) {
		return optionalText(element, name)
			.orElseThrow(() -> new NcipProblemException(
				"NCIP LookupUserResponse requires " + name));
	}

	private static Optional<String> optionalText(
		org.w3c.dom.Element element,
		String name) {

		return firstDescendant(element, name)
			.map(org.w3c.dom.Element::getTextContent)
			.map(String::trim)
			.filter(value -> !value.isBlank());
	}

	// Declared rather than inherited: the appliance is reached over NCIP alone, which has no
	// message listing item types, patron types or locations
	@Override
	public Mono<ConfigurationReport> checkConfiguration() {
		return Mono.just(ConfigurationReport.notSupported(getHostLmsCode(),
			"The ORS appliance is reached over NCIP, which cannot list its item types, patron types or locations"));
	}

	@Override
	public Mono<PingResponse> ping() {
		return Mono.just(PingResponse.notImplemented(getHostLmsCode(),
			"the appliance's NCIP check is not wired yet"));
	}
}
