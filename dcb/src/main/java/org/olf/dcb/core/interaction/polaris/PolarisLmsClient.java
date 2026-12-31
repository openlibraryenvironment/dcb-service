package org.olf.dcb.core.interaction.polaris;

import jakarta.inject.Inject;
import org.olf.dcb.core.interaction.InteractionWaits;
import org.olf.dcb.rules.RulesetNames;
import static io.micronaut.http.MediaType.APPLICATION_JSON;
import static java.lang.Boolean.FALSE;
import static java.lang.Boolean.TRUE;
import static org.olf.dcb.core.Constants.UUIDs.NAMESPACE_DCB;
import static org.olf.dcb.core.interaction.UnexpectedHttpResponseProblem.unexpectedResponseProblem;
import static org.olf.dcb.core.interaction.polaris.Direction.POLARIS_TO_HOST_LMS;
import static org.olf.dcb.core.interaction.polaris.MarcConverter.convertToMarcRecord;
import static org.olf.dcb.core.interaction.polaris.PolarisConstants.AVAILABLE;
import static org.olf.dcb.core.interaction.polaris.PolarisConstants.UUID5_PREFIX;
import static org.olf.dcb.core.interaction.polaris.PolarisItem.mapItemStatus;
import static org.olf.dcb.core.model.WorkflowConstants.EXPEDITED_WORKFLOW;
import static org.olf.dcb.core.model.WorkflowConstants.PICKUP_ANYWHERE_WORKFLOW;
import static org.olf.dcb.utils.PropertyAccessUtils.getValue;
import static org.olf.dcb.utils.PropertyAccessUtils.getValueOrNull;
import static reactor.function.TupleUtils.function;
import static services.k_int.utils.ReactorUtils.raiseError;
import static services.k_int.utils.StringUtils.parseList;
import static services.k_int.utils.StringUtils.stringEquals;

import java.io.UncheckedIOException;
import java.net.URI;
import java.time.Duration;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.time.Instant;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.time.temporal.ChronoUnit;
import java.io.IOException;
import java.util.ArrayList;
import java.util.BitSet;
import java.util.Collections;
import java.util.List;
import java.util.function.Supplier;
import java.util.Set;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

import org.marc4j.marc.Record;
import org.olf.dcb.configuration.ConfigurationRecord;
import org.olf.dcb.core.ConsortiumService;
import org.olf.dcb.core.HostLmsService;
import org.olf.dcb.core.ProcessStateService;
import org.olf.dcb.core.events.RulesetCacheInvalidator;
import org.olf.dcb.core.interaction.Bib;
import org.olf.dcb.core.interaction.HoldPlacementLookup;
import org.olf.dcb.core.interaction.RenewalBlockingHolds;
import org.olf.dcb.core.interaction.CancelHoldRequestParameters;
import org.olf.dcb.core.interaction.CheckInItemCommand;
import org.olf.dcb.core.interaction.CheckoutItemCommand;
import org.olf.dcb.core.interaction.ConfigurationReport;
import org.olf.dcb.core.interaction.CreateItemCommand;
import org.olf.dcb.core.interaction.MappingVocabulary;
import org.olf.dcb.core.interaction.DeleteCommand;
import org.olf.dcb.core.interaction.DueDates;
import org.olf.dcb.core.interaction.HttpResponsePredicates;
import org.olf.dcb.core.interaction.HostLmsClient;
import org.olf.dcb.core.interaction.HostLmsItem;
import org.olf.dcb.core.interaction.HostLmsPropertyDefinition;
import org.olf.dcb.core.interaction.HostLmsRenewal;
import org.olf.dcb.core.interaction.HostLmsRequest;
import org.olf.dcb.core.interaction.LocalRequest;
import org.olf.dcb.core.interaction.MultipleVirtualPatronsFound;
import org.olf.dcb.core.interaction.Patron;
import org.olf.dcb.core.interaction.PatronNotFoundInHostLmsException;
import org.olf.dcb.core.interaction.PatronStatusUncheckedException;
import org.olf.dcb.core.interaction.ClockSkew;
import org.olf.dcb.core.interaction.PingResponse;
import org.olf.dcb.core.interaction.PlaceHoldRequestParameters;
import org.olf.dcb.core.interaction.PreventRenewalCommand;
import org.olf.dcb.core.interaction.RelativeUriResolver;
import org.olf.dcb.core.interaction.UnexpectedHttpResponseProblem;
import org.olf.dcb.core.interaction.UnsupportedAuthProfileException;
import org.olf.dcb.core.interaction.VirtualPatronRemoval;
import org.olf.dcb.core.interaction.VirtualPatronNotFound;
import org.olf.dcb.core.interaction.NotDcbsVirtualPatronException;
import org.olf.dcb.core.interaction.polaris.ApplicationServicesClient.BibInfo;
import org.olf.dcb.core.interaction.polaris.ApplicationServicesClient.BibliographicRecord;
import org.olf.dcb.core.interaction.polaris.ApplicationServicesClient.CirculationData;
import org.olf.dcb.core.interaction.polaris.ApplicationServicesClient.ItemRecordFull;
import org.olf.dcb.core.interaction.polaris.ApplicationServicesClient.LibraryHold;
import org.olf.dcb.core.interaction.polaris.PAPIClient.PatronCirculationBlocksResult;
import org.olf.dcb.core.interaction.polaris.PAPIClient.PatronRegistrationCreateResult;
import org.olf.dcb.core.interaction.polaris.exceptions.HoldRequestException;
import org.olf.dcb.core.interaction.polaris.exceptions.PolarisConfigurationException;
import org.olf.dcb.core.interaction.shared.MissingParameterException;
import org.olf.dcb.core.interaction.shared.NoPatronTypeMappingFoundException;
import org.olf.dcb.core.interaction.shared.NumericPatronTypeMapper;
import org.olf.dcb.core.interaction.shared.PublisherState;
import org.olf.dcb.core.model.PatronIdentity;
import org.olf.dcb.core.model.Alarm;
import org.olf.dcb.core.model.BibRecord;
import org.olf.dcb.core.model.DataHostLms;
import org.olf.dcb.core.model.HostLms;
import org.olf.dcb.core.model.Item;
import org.olf.dcb.core.model.Location;
import org.olf.dcb.core.model.ReferenceValueMapping;
import org.olf.dcb.core.svc.AlarmsService;
import org.olf.dcb.core.model.SupplierRequest;
import org.olf.dcb.core.svc.ReferenceValueMappingService;
import org.olf.dcb.dataimport.job.SourceRecordDataSource;
import org.olf.dcb.dataimport.job.SourceRecordImportChunk;
import org.olf.dcb.dataimport.job.model.SourceRecord;
import org.olf.dcb.ingest.marc.MarcIngestSource;
import org.olf.dcb.ingest.model.IngestRecord;
import org.olf.dcb.ingest.model.RawSource;
import org.olf.dcb.rules.ObjectRulesService;
import org.olf.dcb.rules.ObjectRuleset;
import org.olf.dcb.storage.RawSourceRepository;
import org.reactivestreams.Publisher;
import org.zalando.problem.Problem;
import org.zalando.problem.ThrowableProblem;

import com.fasterxml.jackson.annotation.JsonAlias;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;

import io.micronaut.core.annotation.Nullable;
import io.micronaut.context.annotation.Parameter;
import io.micronaut.context.annotation.Prototype;
import io.micronaut.core.annotation.Creator;
import io.micronaut.core.annotation.NonNull;
import io.micronaut.core.convert.ConversionService;
import io.micronaut.core.type.Argument;
import io.micronaut.core.util.StringUtils;
import io.micronaut.data.r2dbc.operations.R2dbcOperations;
import io.micronaut.http.HttpMethod;
import io.micronaut.http.HttpRequest;
import io.micronaut.http.HttpResponse;
import io.micronaut.http.HttpStatus;
import io.micronaut.http.MutableHttpRequest;
import io.micronaut.http.client.HttpClient;
import io.micronaut.http.client.annotation.Client;
import io.micronaut.http.client.exceptions.HttpClientResponseException;
import io.micronaut.http.uri.UriBuilder;
import io.micronaut.json.tree.JsonArray;
import io.micronaut.json.tree.JsonNode;
import io.micronaut.retry.annotation.Retryable;
import io.micronaut.serde.ObjectMapper;
import io.micronaut.serde.annotation.Serdeable;
import jakarta.validation.constraints.NotNull;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.extern.slf4j.Slf4j;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import reactor.util.function.Tuple2;
import reactor.util.retry.Retry;
import services.k_int.utils.MapUtils;
import services.k_int.utils.UUIDUtils;

@Slf4j
@Prototype
public class PolarisLmsClient implements MarcIngestSource<PolarisLmsClient.BibsPagedRow>, HostLmsClient, SourceRecordDataSource {
	// Status names of a copy that can fill a hold soon, unless the library sets RenewalBlockingHolds.COPY_STATUSES_KEY
	private static final Set<String> COPY_STATUSES_THAT_COUNT = Set.of(PolarisConstants.AVAILABLE,
		PolarisConstants.CHECKED_OUT, PolarisConstants.ON_HOLD_SHELF, PolarisConstants.TRANSFERRED,
		PolarisConstants.IN_TRANSIT, PolarisConstants.SHELVING, PolarisConstants.ROUTED, PolarisConstants.IN_PROCESS,
		PolarisConstants.E_CONTENT_EXTERNAL_LOAN);

	private final URI defaultBaseUrl;
	private final URI applicationServicesOverrideURL;
	private final HostLms lms;
	private final HttpClient client;
	private final ProcessStateService processStateService;
	private final RawSourceRepository rawSourceRepository;
	private final ConversionService conversionService;
	private final ReferenceValueMappingService referenceValueMappingService;
	private final NumericPatronTypeMapper numericPatronTypeMapper;
	private final IngestHelper ingestHelper;
	private final PolarisItemMapper itemMapper;
	private final PAPIClient PAPIService;
	private final ApplicationServicesClient ApplicationServices;
	// NB: PolarisConfig must be bound with Jackson, NOT Micronaut's ObjectMapper, even
	// though it is @Serdeable. PolarisConfig.baseUrl is declared as Object, and Micronaut
	// Serde 3 silently binds null into Object-typed bean properties -- every Polaris test
	// then fails with "Missing required config value: base-url". That is why the Micronaut
	// 5 migration moved this to Jackson.
	//
	// FAIL_ON_UNKNOWN_PROPERTIES must be disabled: it defaults to true on a plain
	// ObjectMapper, whereas Micronaut Serde ignored unknown properties. Without this, any
	// stored Host LMS config carrying a key DCB does not model -- a real deployment had
	// "staff-ui" -- fails client instantiation outright with
	// "Unrecognized field ... not marked as ignorable".
	private static final com.fasterxml.jackson.databind.ObjectMapper CLIENT_CONFIG_MAPPER =
		com.fasterxml.jackson.databind.json.JsonMapper.builder()
			.disable(com.fasterxml.jackson.databind.DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES)
			.build();
	private final ObjectMapper objectMapper;
	private final ObjectRulesService objectRuleService;
	private final RulesetCacheInvalidator cacheInvalidator;
	private final HostLmsService hostLmsService;

	// ToDo align these URLs
  private static final URI ERR0211 = URI.create("https://openlibraryfoundation.atlassian.net/wiki/spaces/DCB/pages/0211/Polaris/UnableToCreateItem");
	private static final String ILL_BORROWING_FLOW = "ILL";

	// Synch_BibsByIDGet accepts at most 50 ids per call.
	private static final int BIBS_BY_ID_LIMIT = 50;
	private static final int ITEM_ENRICHMENT_CONCURRENCY = 4;
	// What a copy checked in at a branch reads when Polaris sends it on rather than shelving it
	private static final Set<String> ROUTED_ON_CHECK_IN = Set.of(HostLmsItem.ITEM_TRANSIT, HostLmsItem.ITEM_ON_HOLDSHELF);

	// Polaris creates a new blocking note rather than replacing one when the note id is 1
	private static final Integer CREATE_NEW_BLOCKING_NOTE = 1;
	private static final Integer NO_RENEWALS = 0;
	private static final String RENEWAL_PREVENTED_NOTE =
		"A hold has been placed on this item by a patron at the owning library. The renewal limit has been set to 0. Please do not renew";
	private static final String RENEWAL_NOT_PREVENTED_NOTE =
		"A hold has been placed on this item by a patron at the owning library. The renewal limit has not been set to 0 because of a failure. Please do not renew";

	// How far to rewind startdatemodified when the delta window rolls forward - see
	// PolarisConfig.getHarvestWatermarkOverlap(). Every minute of overlap is re-harvested on every
	// cycle and the import job runs on a two minute fixed delay, so this is a recurring cost.

	// Duration which constitutes a jump, the harvest should be crawling over bibs
	private static final Duration WATERMARK_LEAP_ALARM = Duration.ofDays(7);

	// Retried within the run because a failed import waits for every other import to finish
	// before it is scheduled again
	private Retry failedHarvestPageRetry() {
		return Retry.backoff(2, waits().getPolarisHarvestPageRetry())
			.filter(FailedHarvestPageException.class::isInstance)
			.onRetryExhaustedThrow((spec, signal) -> signal.failure());
	}

	private InteractionWaits waits = InteractionWaits.DEFAULTS;

	@Inject
	void setWaits(InteractionWaits waits) {
		this.waits = waits;
	}

	InteractionWaits waits() {
		return waits;
	}

	private final PolarisConfig polarisConfig;
	
	private final R2dbcOperations r2dbcOperations;
	private final PolarisTokenCache tokenCache;
	private final PolarisReferenceDataCache referenceDataCache;
	private final AlarmsService alarmsService;

	@Creator
	PolarisLmsClient(@Parameter("hostLms") HostLms hostLms,
									 @Client(configuration = PolarisClientConfig.class) HttpClient client, ProcessStateService processStateService, RawSourceRepository rawSourceRepository,
									 ConversionService conversionService, ReferenceValueMappingService referenceValueMappingService,
									 NumericPatronTypeMapper numericPatronTypeMapper, PolarisItemMapper itemMapper,
									 R2dbcOperations r2dbcOperations, ObjectMapper objectMapper,
									 ObjectRulesService objectRuleService, RulesetCacheInvalidator cacheInvalidator, HostLmsService hostLmsService,
									 ConsortiumService consortiumService, PolarisTokenCache tokenCache,
									 PolarisReferenceDataCache referenceDataCache, AlarmsService alarmsService) {

		log.debug("Creating Polaris HostLms client for HostLms {}", hostLms);

		this.lms = hostLms;
		this.objectMapper = objectMapper;
		this.conversionService = conversionService;
		this.cacheInvalidator = cacheInvalidator;
		this.hostLmsService = hostLmsService;
		this.polarisConfig = convertConfig(hostLms);
		this.defaultBaseUrl = UriBuilder.of(polarisConfig.getBaseUrl()).build();
		this.applicationServicesOverrideURL = applicationServicesOverrideURL();
		this.tokenCache = tokenCache;
		this.referenceDataCache = referenceDataCache;
		this.alarmsService = alarmsService;
		this.ApplicationServices = new ApplicationServicesClient(this, polarisConfig, tokenCache);
		this.PAPIService = new PAPIClient(this, polarisConfig, conversionService, lms, consortiumService, tokenCache);
		this.itemMapper = itemMapper;
		this.ingestHelper = new IngestHelper(this, hostLms, processStateService);
		this.processStateService = processStateService;
		this.rawSourceRepository = rawSourceRepository;
		this.referenceValueMappingService = referenceValueMappingService;
		this.numericPatronTypeMapper = numericPatronTypeMapper;
		this.client = client;
		this.r2dbcOperations = r2dbcOperations;
		this.objectRuleService = objectRuleService;
	}

	static PolarisConfig convertConfig(HostLms hostLms) {
		Map<String, Object> lmsConf = hostLms.getClientConfig();

		try {
			return CLIENT_CONFIG_MAPPER.convertValue(lmsConf, PolarisConfig.class);
		} catch (IllegalArgumentException e) {
			throw new RuntimeException( e );
		}
	}

	private URI applicationServicesOverrideURL() {
		return polarisConfig.getOverrideBaseUrl() != null
			? UriBuilder.of(polarisConfig.getOverrideBaseUrl()).build()
			: null;
	}

	@Override
	public Mono<LocalRequest> placeHoldRequestAtSupplyingAgency(
		PlaceHoldRequestParameters parameters) {

		return placeHoldRequest(parameters, false);
	}

	@Override
	public Mono<LocalRequest> placeHoldRequestAtBorrowingAgency(PlaceHoldRequestParameters parameters) {
		// PUA - the borrower pickup location is outside the system so use the ILL location
		// this is how we place supplier holds. Following the same pattern here
		if (isFollowingWorkflow(parameters, PICKUP_ANYWHERE_WORKFLOW) || isFollowingWorkflow(parameters, EXPEDITED_WORKFLOW)) {
			return placeHoldRequest(parameters, false);
		}

		if (followsIllBorrowingFlow(polarisConfig)) {
			return refuseIllBorrowingFlow();
		}

		// Default response is the same as the DCB_BORROWING_FLOW
		return placeHoldRequest(parameters, TRUE);
		}

	@Override
	public Mono<LocalRequest> placeHoldRequestAtPickupAgency(PlaceHoldRequestParameters parameters) {
		log.debug("placeHoldRequestAtPickupAgency({})", parameters);

		return placeHoldRequest(parameters, true);
	}

	@Override
	public Mono<LocalRequest> placeHoldRequestAtLocalAgency(PlaceHoldRequestParameters parameters) {
		log.debug("placeHoldRequestAtLocalAgency({})", parameters);
		return placeHoldRequestAtBorrowingAgency(parameters);
	}

	@Override
	public Mono<HostLmsRenewal> renew(HostLmsRenewal hostLmsRenewal) {
		log.info("renew item {} for patron {}", hostLmsRenewal.getLocalItemId(),
			hostLmsRenewal.getLocalPatronId());

		return renewalPatronBarcode(hostLmsRenewal)
			.flatMap(patronBarcode -> PAPIService.itemCheckoutPost(
				hostLmsRenewal.getLocalItemBarcode(), patronBarcode))
			.map(itemCheckoutResult -> hostLmsRenewal)
			.doOnError(e -> log.error("Error renewing item {}", hostLmsRenewal.getLocalItemId(), e));
	}

	// Polaris gives a virtual patron its own prefixed barcode, so the one DCB stored is refused
	// with -4005 "Invalid patron barcode". Ask Polaris, as checkout does.
	private Mono<String> renewalPatronBarcode(HostLmsRenewal hostLmsRenewal) {
		final var localPatronId = hostLmsRenewal.getLocalPatronId();

		if (localPatronId == null) {
			return Mono.justOrEmpty(hostLmsRenewal.getLocalPatronBarcode());
		}

		return ApplicationServices.getPatronBarcode(localPatronId);
	}

	@Override
	public Mono<LocalRequest> updateHoldRequest(LocalRequest localRequest) {

		log.debug("updatePatronRequest({})", localRequest);

		final var itemId = localRequest.getRequestedItemId();

		// holds get deleted in polaris after being filled
		// adding a note to help staff know where to send the item back
		final var supplierAgencyCode = getValueOrNull(localRequest, LocalRequest::getSupplyingAgencyCode);
		final var supplierHostLmsCode = getValueOrNull(localRequest, LocalRequest::getSupplyingHostLmsCode);
		final String noteForStaff = getNoteForStaff(supplierAgencyCode, supplierHostLmsCode);

		return Mono.zip(
				ApplicationServices.itemrecords(itemId, FALSE),
				getMappedItemType(localRequest.getCanonicalItemType())
			)
			.doOnSuccess(item -> log.debug("Successfully received item record: {}", item))
			.doOnError(error -> log.error("Error retrieving item record: {}", error.getMessage()))
			.flatMap(tuple -> {
				final var item = tuple.getT1();
				final var itemType = Integer.valueOf(tuple.getT2());
				final var itemStatusId = item.getItemStatusID();
				final var newBarcode = localRequest.getRequestedItemBarcode();

				return ApplicationServices.updateItemRecord(itemId, itemStatusId, newBarcode, noteForStaff, itemType);
			})
			.doOnSuccess(item -> log.debug("Successfully updated item, returning {}.", item))
			.doOnError(error -> log.error("Error updating item: {}", error.getMessage()))
			.then(Mono.defer(() -> getRequest(HostLmsRequest.builder().localId(localRequest.getLocalId()).build())))
			.map(hostLmsRequest -> LocalRequest.builder()
				.localId(hostLmsRequest.getLocalId())
				.localStatus(hostLmsRequest.getStatus())
				.rawLocalStatus(hostLmsRequest.getRawStatus())
				.requestedItemId(hostLmsRequest.getRequestedItemId())
				.build());
	}

	static boolean followsIllBorrowingFlow(PolarisConfig config) {
		return ILL_BORROWING_FLOW.equals(config.getBorrowerLendingFlow());
	}

	// HostLmsConfigValidator refuses this flow on save; a value stored without it (REST, import)
	// is refused here too, because the flow does not work after placement
	private <T> Mono<T> refuseIllBorrowingFlow() {
		return Mono.error(new PolarisConfigurationException(
			"Host LMS %s sets borrower-lending-flow %s, which DCB does not support. Remove it from the Host LMS configuration."
				.formatted(getHostLmsCode(), ILL_BORROWING_FLOW)));
	}

	@Retryable(attempts = "2", delay = "2s")
	protected <T> Mono<T> delayAndRetryTransformer ( Mono<T> targetFunction ) {
		return Mono.delay(waits().getPolarisHoldLookup())
			.then(targetFunction);
	}

	public Mono<LocalRequest> getLocalHoldRequestIdv2(String patronId, String title, String note, String activationDate) {
		log.debug("getLocalHoldRequestIdv2({}, {}, {}, {})", patronId, title, note, activationDate);
		
		return Mono.just(patronId)
			.flatMap(ApplicationServices::listPatronLocalHolds)
			.transform(this::delayAndRetryTransformer)
			.doOnNext(entries -> log.debug("Got Polaris Holds: {}", entries))
			.flatMapMany(Flux::fromIterable)
			.filter(holds -> shouldIncludeHold(holds, title, note, activationDate))
			.collectList()
			.flatMap(this::chooseHold)
			// We should retrieve the item record for the selected hold and store the barcode here
			.onErrorResume(NullPointerException.class, error -> {
				log.debug("NullPointerException occurred when getting Hold: {}", error.getMessage());
				return Mono.error(new HoldRequestException("Error occurred when getting Hold"));
			});
	}

	private Boolean shouldIncludeHold(ApplicationServicesClient.SysHoldRequest sysHoldRequest,
		String title, String note, String activationDate) {

		final var zonedDateTime = ZonedDateTime.parse(sysHoldRequest.getActivationDate());
		final var formattedDate = zonedDateTime.format(DateTimeFormatter.ofPattern("yyyy-MM-dd"));

		if (Objects.equals(sysHoldRequest.getPacDisplayNotes(), note)) {
			log.info("hold matched on getPacDisplayNotes.");
			log.info("known title: {}=={}, " +
					"known activation date: {}=={}",
				title, sysHoldRequest.getTitle(),
				activationDate, formattedDate);

			return TRUE;
		}

		return FALSE;
	}

	/**
	 * Borrower requests use a real pickup location, supplier requests will usually pass through
	 * the agency code so we have a rough idea where the item is going
	 */
	private Mono<LocalRequest> placeHoldRequest(
		PlaceHoldRequestParameters parameters, boolean isInternalPickupLocation) {

		log.info("placeHoldRequest {} {}", parameters, isInternalPickupLocation);

		// If this is a borrowing agency then we are placing a hold on a virtual item. The item should have been created
		// with a home location of the declared ILL location. The pickup location should be the pickup location specified
		// by the borrower.

		// if this is a supplying agency then we will be using the ILL location as the pickup location for an item that
		// already exists. The vpatron should have been created at the ILL location.

		return getBibWithItem(parameters)
			.map(tuple -> {
				final var bib = tuple.getT1();
				final var item = tuple.getT2();

				String pickupLocation = getPickupLocation(parameters, isInternalPickupLocation);

				log.info("Derived pickup location for hold isInternalPickupLocation={} : {}", isInternalPickupLocation, pickupLocation);

				return HoldRequestParameters.builder()
					.localPatronId(parameters.getLocalPatronId())
					.recordNumber(parameters.getLocalItemId())
					.title(bib.getBrowseTitle())
					.primaryMARCTOMID(bib.getPrimaryMARCTOMID())
					.pickupLocation(pickupLocation)
					.note(parameters.getNote())
					.dcbPatronRequestId(parameters.getPatronRequestId())
					.localItemLocationId(item.getAssignedBranchID())
					.bibliographicRecordID(bib.getBibliographicRecordID())
					.itemBarcode(item.getBarcode())
					.build();
			})
			.doOnNext(hr -> log.debug("Attempt to place hold... {}", hr))
			.flatMap(hr -> {
				final Mono<LocalRequest> lookForIt = Mono.defer(() -> openHoldPlacedFor(hr));

				final Mono<LocalRequest> place = ApplicationServices.createHoldRequestWorkflow(hr)
					.doOnNext(__ -> log.info("Hold paced, attempting to get hold.. "))
					.doOnError(error -> log.error("Failed to place hold.. ", error))
					.flatMap(function(this::getLocalHoldRequestId));

				return lookForIt.switchIfEmpty(Mono.defer(() ->
					HoldPlacementLookup.lookAfterUnknownOutcome(place, lookForIt, getHostLmsCode())));
			});
	}

	// Polaris lists cancelled and expired holds with the open ones; only these can still be filled: Inactive,
	// Active, Pending, Shipped, Held, Unclaimed (8) and Located (18)
	private static final Set<Integer> OPEN_HOLD_STATUSES = Set.of(1, 3, 4, 5, 6, 8, 18);

	/** The open hold DCB placed for this request, found by its transaction note, or empty. */
	private Mono<LocalRequest> openHoldPlacedFor(HoldRequestParameters hr) {
		return ApplicationServices.listPatronLocalHolds(hr.getLocalPatronId())
			.flatMapMany(Flux::fromIterable)
			.filter(hold -> hold.getSysHoldStatusID() != null && OPEN_HOLD_STATUSES.contains(hold.getSysHoldStatusID())
				&& Objects.equals(hold.getBibliographicRecordID(), hr.getBibliographicRecordID())
				&& hasMatchingTransactionNote(hold, hr.getNote()))
			.collectList()
			.filter(holds -> !holds.isEmpty())
			.flatMap(this::chooseHold)
			.doOnNext(hold -> log.info("Hold {} for patron request {} is already in {}; not placing another",
				hold.getLocalId(), hr.getDcbPatronRequestId(), getHostLmsCode()));
	}

	public Mono<LocalRequest> getLocalHoldRequestId(
		String patronId, Integer bibId, String activationDate,
		String note, HoldRequestParameters parameters) {

		log.debug("getPatronHoldRequestId({}, {})", bibId, activationDate);

		final var fetchDelay = polarisConfig.getHoldFetchingDelay(PolarisConfig.DEFAULT_HOLD_FETCHING_DELAY);
		final var maxFetchRetry = polarisConfig.getMaxHoldFetchingRetry(PolarisConfig.DEFAULT_HOLD_FETCHING_MAX_RETRY);
		AtomicInteger retryCount = new AtomicInteger(0);

		return fetchAndProcessHolds(patronId, bibId, activationDate, note, parameters, fetchDelay)
			.retryWhen(Retry.max(maxFetchRetry + 1)
				.filter(throwable -> throwable instanceof Problem && retryCount.get() < maxFetchRetry)
				.doBeforeRetry(retrySignal -> log.debug("Fetch hold retry: {}", retryCount.incrementAndGet()))
			)
			.doOnSuccess(result -> log.debug("Fetch hold succeeded after {} retries", retryCount.get()))
			// We should retrieve the item record for the selected hold and store the barcode here
			.onErrorResume(NullPointerException.class, error -> {
				log.debug("NullPointerException occurred when getting Hold: {}", error.getMessage());
				return Mono.error(new HoldRequestException("Error occurred when getting Hold"));
			});
	}

	public Mono<LocalRequest> fetchAndProcessHolds(String patronId, Integer bibId,
		String activationDate, String note, HoldRequestParameters parameters, Integer delay) {

		return Mono.just(patronId)
			.delayElement(Duration.ofSeconds(delay))
			.flatMap(ApplicationServices::listPatronLocalHolds)
			.doOnSuccess(resp -> log.debug("Full log resp of getting hold after placing in {}: {}", getHostLmsCode(), resp))
			.doOnError(error -> log.error("Full log resp of getting hold after placing in {}", getHostLmsCode(), error))
			.doOnNext(logLocalHolds())
			.flatMap(holds -> processHolds(holds, bibId, activationDate, note, patronId, parameters));
	}

	private Mono<LocalRequest> processHolds(
		List<ApplicationServicesClient.SysHoldRequest> holds, Integer bibId,
		String activationDate, String note, String patronId,
		HoldRequestParameters parameters) {

		if (holds.isEmpty()) {
			return raiseError(Problem.builder()
				.withTitle("No holds to process for local patron id: " + patronId)
				.withDetail("Match attempted : bibId %s, activationDate %s, note %s".formatted(bibId, activationDate, note))
				.with("returned-list", holds)
				.with("hold-request-sent", parameters)
				.build());
		}

		final var holdCount = holds.size();

		return Flux.fromIterable(holds)
			.filter(hold -> shouldIncludeHold(hold, bibId, note, activationDate, holdCount))
			.collectList()
			.flatMap(this::chooseHold)
			.switchIfEmpty(raiseError(Problem.builder()
				.withTitle("Could not identify hold for local patron id: " + patronId)
				.withDetail("Match attempted : bibId %s, activationDate %s, note %s".formatted(bibId, activationDate, note))
				.with("holds-returned-count", holdCount)
				.with("returned-list", holds)
				.with("hold-request-sent", parameters)
				.build())
			);
	}

	private static Consumer<List<ApplicationServicesClient.SysHoldRequest>> logLocalHolds() {
		return entries -> log.debug("Retrieved {} local holds: {}", entries.size(), entries);
	}

	private Boolean shouldIncludeHold(ApplicationServicesClient.SysHoldRequest sysHoldRequest,
		Integer bibId, String note, String activationDate, Integer holdCount) {

		if (Objects.equals(sysHoldRequest.getBibliographicRecordID(), bibId) &&
			hasMatchingTransactionNote(sysHoldRequest, note)) {

			log.info("Hold found by bibId and note.");

			return TRUE;
		}

		else if (Objects.equals(sysHoldRequest.getBibliographicRecordID(), bibId) &&
			isEqualActivationDateIfPresent(sysHoldRequest, activationDate)) {

			log.info("Hold found by bibId and activationDate.");

			return TRUE;
		}

		else if (Objects.equals(sysHoldRequest.getBibliographicRecordID(), bibId) &&
			holdCount == 1) {

			log.info("Only hold found by bibId.");

			return TRUE;
		}

		return FALSE;
	}

	private static boolean isEqualActivationDateIfPresent(
		ApplicationServicesClient.SysHoldRequest sysHoldRequest, String activationDate) {

		if (sysHoldRequest.getActivationDate() != null && activationDate != null) {
			return Objects.equals(activationDate, sysHoldRequest.getActivationDate());
		}

		return FALSE;
	}

	private static boolean hasMatchingTransactionNote(
		ApplicationServicesClient.SysHoldRequest sysHoldRequest, String note) {

		final var returnedDisplayNote = notNullDisplayNote(sysHoldRequest);

		// Our DCB holds always carry a transaction note. A hold with no display note therefore
		// cannot be one of ours, and must not be treated as a match. This matters most in the local
		// (same library) workflow, where the real patron may already hold their own note-less holds
		// on the same bib - failing open here matched those too and produced spurious
		// "multiple hold requests found" failures.
		if (returnedDisplayNote == null || note == null) {
			return FALSE;
		}

		return Objects.equals(extractTno(returnedDisplayNote), extractTno(note));
	}

	private static String notNullDisplayNote(ApplicationServicesClient.SysHoldRequest sysHoldRequest) {
		return sysHoldRequest.getPacDisplayNotes() != null ? sysHoldRequest.getPacDisplayNotes() : null;
	}

	private static String extractTno(String str) {
		Pattern pattern = Pattern.compile("tno=[^\\s]+");
		Matcher matcher = pattern.matcher(str);
		if (matcher.find()) {
			return matcher.group();
		}
		return null;
	}

	private Mono<LocalRequest> chooseHold(List<ApplicationServicesClient.SysHoldRequest> filteredHolds) {
		log.debug("chooseHold({})", filteredHolds);

		if (filteredHolds.size() == 1) {

			final var sph = filteredHolds.get(0);

			final var extractedId = sph.getSysHoldRequestID();

			return getPlaceHoldRequestData(extractedId);

		} else if (filteredHolds.size() > 1) {
			// Raised as a Problem, not a HoldRequestException, so the caller's retry - which only
			// retries Problems - lets Polaris settle before we give up. Right after placing, the
			// display notes that disambiguate our hold from the patron's other holds on the same
			// bib can lag, briefly leaving more than one apparent match.
			return raiseError(Problem.builder()
				.withTitle("Multiple hold requests found")
				.withDetail(filteredHolds.size() + " holds matched the request")
				.with("matched-holds", filteredHolds.toString())
				.build());
		} else {
			return Mono.empty();
		}
	}

	// Passing the parameters along with if the location exists within the polaris system
	private String getPickupLocation(PlaceHoldRequestParameters parameters, boolean isInternalPickupLocation) {
		// Different systems will use different pickup locations - we default to passing through
		// parameters.getPickupLocationCode

		// This is the code passed through from the users selected pickup location
		String pickupLocationCode = parameters.getPickupLocationCode();

		// If location doesn't exist within the system, fallback to location ID defined in the config
		if(!isInternalPickupLocation){
			Integer illLocationId = polarisConfig.getIllLocationId();
			if (illLocationId == null) {
				throw new IllegalArgumentException("Please add the config value 'ill-location-id' for polaris.");
			}
			return String.valueOf(illLocationId);
		}

		// If location exists within the system, overwrite the location code
		Location pickupLocation = parameters.getPickupLocation();
		if (pickupLocation != null && pickupLocation.getLocalId() != null){
			log.debug("Overriding pickup location code with ID from selected record");
			return pickupLocation.getLocalId();
		}

		return pickupLocationCode;
	}

	private Mono<Tuple2<BibliographicRecord, ItemRecordFull>> getBibWithItem(
		PlaceHoldRequestParameters parameters) {

		return getBibIdFromItemId(parameters.getLocalItemId())
			.flatMap(this::getBib)
			.zipWith(ApplicationServices.itemrecords(parameters.getLocalItemId(), FALSE));
	}

	@Override
	public Mono<HostLmsRequest> getRequest(HostLmsRequest request) {
		final var localRequestId = getValueOrNull(request, HostLmsRequest::getLocalId);

		log.info("getRequest({})", localRequestId);

		return parseLocalRequestId(localRequestId)
			.flatMap(ApplicationServices::getLocalHoldRequest)
			.map(hold -> HostLmsRequest.builder()
				.localId(localRequestId)
				.status(checkHoldStatus(hold.getSysHoldStatus()))
				.rawStatus(hold.getSysHoldStatus())
				.requestedItemId(getValueOrNull(hold, LibraryHold::getItemRecordID, Object::toString))
				.requestedItemBarcode(getValueOrNull(hold, LibraryHold::getItemBarcode))
				.build());
	}

	private Mono<Integer> parseLocalRequestId(String localRequestId) {
		try {
			int parsedLocalRequestId = Integer.parseInt(localRequestId);
			return Mono.just(parsedLocalRequestId);
		} catch (NumberFormatException e) {
			return Mono.error(new NumberFormatException("Cannot convert localRequestId: " + localRequestId + " to an Integer."));
		} catch (NullPointerException e) {
			return Mono.error(new NullPointerException("Cannot use null localRequestId to fetch local request."));
		}
	}

	/**
	 * From <a href="https://qa-polaris.polarislibrary.com/polaris.applicationservices/help/sysholdstatuses/get_syshold_statuses">statuses</a>
	 */
	private String checkHoldStatus(String status) {
		log.debug("Checking hold status: {}", status);
		return switch (status) {
			case "Cancelled" -> HostLmsRequest.HOLD_CANCELLED;
			case "Pending", "Active",
				// Edge case that the item has been put in transit by staff
				// before DCB had a chance to confirm the supplier request
				"Shipped",
				// An item found for the hold; Polaris moves it on to Shipped within hours
				"Located" -> HostLmsRequest.HOLD_CONFIRMED;
			// Unclaimed: the hold-shelf period has passed but the item is still there, and patrons do
			// still collect (39 of 442 in one consortium's production, Aug to Oct 2026). Polaris cancels it later.
			case "Held", "Unclaimed" -> HostLmsRequest.HOLD_READY;
			case "Missing" -> HostLmsRequest.HOLD_MISSING;
			default -> status;
		};
	}

	@Override
	public Mono<String> createBib(Bib bib) {
		if (followsIllBorrowingFlow(polarisConfig)) {
			return refuseIllBorrowingFlow();
		}

		return ApplicationServices.createBibliographicRecord(bib)
			.flatMap(this::confirmHiddenVirtualBib)
			.map(String::valueOf);
	}

	// Polaris can answer a create with the id of a bib it already had. A holdable virtual item on
	// a bib the PAC displays joins that bib's local hold queue and traps for the next local hold, so
	// a bib Polaris reports displayed is refused. A read that says nothing refuses nothing: it is
	// reported, and the request goes on as it did before the read-back existed
	private Mono<Integer> confirmHiddenVirtualBib(Integer bibId) {
		return ApplicationServices.getBibliographicRecordByID(String.valueOf(bibId))
			.map(record -> Optional.ofNullable(record.getDisplayInPAC()))
			.defaultIfEmpty(Optional.empty())
			.onErrorResume(error -> {
				log.warn("Could not read virtual bib {} back from {}: {}", bibId, getHostLmsCode(), error.toString());
				return Mono.just(Optional.empty());
			})
			.flatMap(displayInPac -> {
				if (displayInPac.isEmpty()) {
					return raiseUnconfirmedVirtualBibAlarm(bibId).thenReturn(bibId);
				}

				return FALSE.equals(displayInPac.get())
					? Mono.just(bibId)
					: Mono.error(Problem.builder()
						.withTitle("Polaris did not create a hidden virtual bib")
						.withDetail("Bib %d at %s is displayed in the PAC, so no virtual item was attached to it"
							.formatted(bibId, getHostLmsCode()))
						.with("localBibId", bibId)
						.build());
			});
	}

	private Mono<Void> raiseUnconfirmedVirtualBibAlarm(Integer bibId) {
		final var alarmCode = "ILS." + getHostLmsCode() + ".POLARIS_VIRTUAL_BIB_UNCONFIRMED";

		return alarmsService.raiseAccumulating(Alarm.builder()
				.id(UUIDUtils.generateAlarmId(alarmCode))
				.code(alarmCode)
				.expires(Instant.now().plus(Duration.ofDays(5)))
				.build(),
			"bibIds", String.valueOf(bibId))
			.onErrorResume(error -> {
				log.warn("Unable to record {} for bib {}", alarmCode, bibId, error);
				return Mono.empty();
			});
	}

	@Override
	public Mono<String> cancelHoldRequest(CancelHoldRequestParameters parameters) {

		final var localId = parameters.getPatronId();
		final var RequestID = parameters.getLocalRequestId();
		final var wsid = polarisConfig.getServicesWorkstationId();
		final var userid = polarisConfig.getLogonUserId();

		return ApplicationServices.getPatronBarcode(localId)
				.flatMap(barcode -> PAPIService.holdRequestCancel(barcode, RequestID, wsid, userid));
	}

	@Override
	public Mono<HostLmsItem> createItem(CreateItemCommand createItemCommand) {
		log.debug("createItem({})",createItemCommand);

		if (followsIllBorrowingFlow(polarisConfig)) {
			return refuseIllBorrowingFlow();
		}

		return ApplicationServices.addItemRecord(createItemCommand)
			.doOnSuccess(r -> log.debug("Got create item response from Polaris: {}",r))
			.map(itemCreateResponse -> {
				if (itemCreateResponse.getAnswerExtension() == null) {
					final var messages = itemCreateResponse.getInformationMessages() != null
						? itemCreateResponse.getInformationMessages().toString()
						: "NO DETAILS";

					throw new RuntimeException("Missing answer" + messages);
				}
				return HostLmsItem.builder()
					.localId(String.valueOf(itemCreateResponse.getAnswerExtension().getAnswerData().getItemRecord().getItemRecordID()))
					.status(String.valueOf(itemCreateResponse.getAnswerExtension().getAnswerData().getItemRecord().getItemStatusID()))
					.rawStatus(itemCreateResponse.getAnswerExtension().getAnswerData().getItemRecord().getItemStatusDescription())
					.build();
			})
			.onErrorMap(error -> {

				if (error instanceof Problem) return error;

				log.error("Error attempting to create item {} : {}", createItemCommand, error.getMessage());
				return Problem.builder()
					.withType(ERR0211)
					.withTitle("Unable to create virtual item at polaris - pr=" + createItemCommand.getPatronRequestId()
						+ " cit=" + createItemCommand.getCanonicalItemType())
					.withDetail(error.getMessage())
					.with("createItemCommand", createItemCommand)
					.build();
			});
	}

	@Override
	public Mono<List<Item>> getItems(BibRecord bib) {
		final var localBibId = bib.getSourceRecordId();

		// @see: https://documentation.iii.com/polaris/PAPI/7.1/PAPIService/Synch_ItemsByBibIDGet.htm
		return PAPIService.synch_ItemGetByBibID(localBibId)
			.flatMapMany(Flux::fromIterable)
			.transform(items -> enrichItemsWithBoundedConcurrency(items, item ->
				fetchFullItemStatus(item)
					.flatMap(this::setMaterialTypeCode)
					.flatMap(mapItemWithRuleset(localBibId))
					.flatMap(this::enrichWithCombinedNumberOfHoldsOnItem)))
			.collectList();
	}

	static <T, R> Flux<R> enrichItemsWithBoundedConcurrency(Flux<T> items,
		Function<? super T, ? extends Publisher<? extends R>> enrichment) {

		return items.flatMap(enrichment, ITEM_ENRICHMENT_CONCURRENCY);
	}

	private Function<PAPIClient.ItemGetRow, Mono<Item>> mapItemWithRuleset(String localBibId) {
		return result -> getLmsItemSuppressionRuleset()
			.flatMap(objectRuleset -> itemMapper.mapItemGetRowToItem(result, lms.getCode(), localBibId, objectRuleset, polarisConfig));
	}

	private Mono<DataHostLms> refetchLms() {
		
		return Mono.fromSupplier( lms::getId )
			.flatMap( hostLmsService::findById )
			.cacheInvalidateWhen( cacheInvalidator::getInvalidator );
	}

	private Mono<Optional<ObjectRuleset>> _lmsItemSuppressionRuleset = null;
	private synchronized Mono<Optional<ObjectRuleset>> getLmsItemSuppressionRuleset() {

		if (_lmsItemSuppressionRuleset == null) {

			_lmsItemSuppressionRuleset = refetchLms()
				.mapNotNull( lms -> RulesetNames.named(lms.getItemSuppressionRulesetName()) )
				.flatMap( name -> objectRuleService.findByName(name)
					.doOnSuccess(val -> {
						if (val == null) {
							log.warn("Host LMS [{}] specified using ruleset [{}] for item suppression, but no ruleset with that name could be found", lms.getCode(), name);
							return;
						}

						log.debug("Found item suppression ruleset [{}] for Host LMS [{}]", name, lms.getCode());
					}))
				.singleOptional()
				.cacheInvalidateWhen( cacheInvalidator::getInvalidator );
		}
		return  _lmsItemSuppressionRuleset;
	}

	@Override
	public Mono<HostLmsItem> getItem(HostLmsItem hostLmsItem) {
		final var localItemId = hostLmsItem.getLocalId();

		return parseLocalItemId(localItemId)
			.flatMap(id -> ApplicationServices.itemrecords(id,TRUE))
			.doOnSuccess(itemRecordFull -> log.debug("Got item: {}", itemRecordFull))
			.map(item -> validate(localItemId, item))
			.flatMap(this::collectItemStatusName)
			.map(itemRecord -> {
				final var hostLmsStatus = mapItemStatus(POLARIS_TO_HOST_LMS, itemRecord.getItemStatusName());

				final var renewalCount = getValue(itemRecord, ItemRecordFull::getCirculationData,
					CirculationData::getRenewalCount, 0);

				final var bibInfo = getValueOrNull(itemRecord, ItemRecordFull::getBibInfo);

				final var renewals = getValueOrNull(bibInfo, BibInfo::getRenewals);
				final var renewalLimit = getValueOrNull(bibInfo, BibInfo::getRenewalLimit);

				final var isAtRenewalLimit = Objects.equals(renewals, renewalLimit);

				// Set based on material type in Polaris. We need to first understand if we are at the renewal limit, and then understand if we are not renewable for another reason
				// e.g. are we at the renewal limit, and can we even renew this item at all? (regardless of limit)
				final var isItemRenewable = getValue(bibInfo, BibInfo::getCanItemBeRenewed, false);
				final var bibId = getValueOrNull(bibInfo, BibInfo::getBibliographicRecordID);

				return HostLmsItem.builder()
					.localId(String.valueOf(itemRecord.getItemRecordID()))
					.status(hostLmsStatus)
					.rawStatus(itemRecord.getItemStatusName())
					// CH: Note that itemStatusName no longer appears to exist in Polaris API responses. No sign in docs of when this changed.
					// As such we will need to re-work the above.
					.barcode(itemRecord.getBarcode())
					.renewalCount(renewalCount)
					.bibId(bibId == null ? null : String.valueOf(bibId))
					.dueDate(DueDates.parse(getValue(itemRecord, ItemRecordFull::getCirculationData,
						CirculationData::getDueDate, null)))
					// If the item is renewable at the top level AND we're not at the renewal limit
					.renewable(isItemRenewable && !isAtRenewalLimit) // Seems to be false until the item is checked out.
					.build();
			})
			.flatMap(this::enrichWithCombinedNumberOfHoldsOnItem)
			.defaultIfEmpty(HostLmsItem.builder()
				.localId(localItemId)
				.status("MISSING")
				.build());
	}


	// For availability an unreadable hold is not counted: a timeout must not hide a copy from resolution
	private Mono<Item> enrichWithCombinedNumberOfHoldsOnItem(Item item) {
		String localId = item.getLocalId();
		Integer currentHoldCount = item.getHoldCount();
		String barcode = item.getBarcode();

		return enrichHoldCount(localId, currentHoldCount, barcode, false, null)
			.map(updatedHoldCount -> {
				item.setHoldCount(updatedHoldCount);
				return item;
			});
	}

	// For renewal an unreadable hold counts: wrongly refusing a renewal can be put right,
	// renewing over another patron's hold cannot
	private Mono<HostLmsItem> enrichWithCombinedNumberOfHoldsOnItem(HostLmsItem item) {
		String localId = item.getLocalId();
		Integer currentHoldCount = item.getHoldCount();
		String barcode = item.getBarcode();

		// Title holds matter only to a renewal, so only on a copy out on loan
		final var titleHolds = HostLmsItem.ITEM_LOANED.equals(item.getStatus()) && countsTitleHolds()
			? new AtomicInteger() : null;

		return enrichHoldCount(localId, currentHoldCount, barcode, true, titleHolds)
			.flatMap(updatedHoldCount -> {
				if (titleHolds == null) {
					item.setHoldCount(updatedHoldCount);
					return Mono.just(item);
				}

				return titleHoldsThatBlock(item, titleHolds.get())
					.map(blocking -> {
						item.setHoldCount(updatedHoldCount - titleHolds.get() + blocking);
						item.setTitleHoldCount(blocking);
						return item;
					});
			});
	}

	private boolean countsTitleHolds() {
		final var setting = polarisConfig.getRenewalBlockingHolds();

		return RenewalBlockingHolds.TITLE.equals(setting) || RenewalBlockingHolds.TITLE_UNFILLED.equals(setting)
			|| RenewalBlockingHolds.TITLE_PER_COPY.equals(setting);
	}

	/**
	 * The title holds in this copy's queue that block its renewal, by the library's choice: all of them; those
	 * the title's other holdable copies on the shelf cannot fill; or those beyond its number for each holdable
	 * copy whose status is one that counts. Copies are judged by status name, as libraries rename the
	 * descriptions PAPI returns. If the copies cannot be read, every title hold counts.
	 */
	private Mono<Integer> titleHoldsThatBlock(HostLmsItem item, int titleHolds) {
		final var setting = polarisConfig.getRenewalBlockingHolds();
		final var unfilled = RenewalBlockingHolds.TITLE_UNFILLED.equals(setting);
		final var titlePerCopy = RenewalBlockingHolds.TITLE_PER_COPY.equals(setting);
		final var perCopy = titlePerCopy
			? RenewalBlockingHolds.titleHoldsPerCopyFrom(polarisConfig.getRenewalBlockingTitleHoldsPerCopy())
			: java.util.OptionalInt.empty();
		final var statusesThatCount = RenewalBlockingHolds.copyStatusesFrom(
				polarisConfig.getRenewalBlockingCopyStatuses(), COPY_STATUSES_THAT_COUNT)
			.map(PolarisItem::normalised);

		if (titlePerCopy && (perCopy.isEmpty() || statusesThatCount.isEmpty())) {
			log.warn("{} on {} has no valid {} or {}; counting every title hold", RenewalBlockingHolds.TITLE_PER_COPY,
				getHostLmsCode(), RenewalBlockingHolds.PER_COPY_KEY, RenewalBlockingHolds.COPY_STATUSES_KEY);

			return Mono.just(titleHolds);
		}

		if (titleHolds == 0 || item.getBibId() == null || !(unfilled || titlePerCopy)) {
			return Mono.just(titleHolds);
		}

		return Mono.zip(PAPIService.synch_ItemGetByBibID(item.getBibId()), fetchItemStatusesFromApi())
			.map(copiesAndStatuses -> {
				final var statuses = copiesAndStatuses.getT2();
				final var copies = copiesAndStatuses.getT1().stream()
					.map(copy -> new CopyStatus(String.valueOf(copy.getItemRecordID()), statusNameOf(copy, statuses),
						TRUE.equals(copy.getHoldable())))
					.toList();

				final int theCopiesTake = unfilled
					? (int) copies.stream()
						.filter(copy -> !Objects.equals(copy.itemId(), item.getLocalId()))
						.filter(copy -> copy.holdable() && AVAILABLE.equals(copy.statusName()))
						.count()
					: perCopy.getAsInt() * (int) copies.stream()
						.filter(copy -> copy.holdable() && copy.statusName() != null
							&& statusesThatCount.get().contains(PolarisItem.normalisedStatus(copy.statusName())))
						.count();

				return Math.max(0, titleHolds - theCopiesTake);
			})
			.defaultIfEmpty(titleHolds)
			.onErrorResume(error -> {
				log.warn("Could not read the copies of bib {} on {}; counting every title hold", item.getBibId(),
					getHostLmsCode(), error);
				return Mono.just(titleHolds);
			});
	}

	private record CopyStatus(String itemId, @Nullable String statusName, boolean holdable) { }

	@Nullable
	private static String statusNameOf(PAPIClient.ItemGetRow copy, List<PolarisItemStatus> statuses) {
		return statuses.stream()
			.filter(status -> stringEquals(copy.getCircStatus(), status.getDescription()))
			.map(PolarisItemStatus::getName)
			.findFirst()
			.orElse(null);
	}

	/**
	 // Make calls to get any holds on the item, or on the title
	 */

	/**
	 * {@code titleHolds}, when given, counts the title-level holds in this copy's queue as well: the holds
	 * the copy itself could fill, so not those another copy will.
	 */
	private Mono<Integer> enrichHoldCount(String localId, Integer currentHoldCount, String itemBarcode,
		boolean unreadableHoldCounts, @Nullable AtomicInteger titleHolds) {
		// prevent NPEs
		final int currentCount = currentHoldCount != null ? currentHoldCount : 0;
		if (localId == null) return Mono.just(currentCount);

		log.debug("Current count is {}", currentCount);

		final int itemId = Integer.parseInt(localId);
		final int PAGE_SIZE = 50; // In practice, we are extremely unlikely to need to paginate here.
		// But it is possible for really popular items.

		return ApplicationServices.getReservationsForItem(itemId, 0, PAGE_SIZE)
			// expand can help us grab all the reservations
			.expand(response -> {
				int totalCount = response.getTotalCount() != null ? response.getTotalCount() : 0;
				if (totalCount == 0) return Mono.empty(); // If the total count is zero, we know there are no holds at all. So no need to do anything else
				int currentOffset = response.getOffset() != null ? response.getOffset() : 0;
				int nextOffset = currentOffset + PAGE_SIZE;
				if (nextOffset < totalCount) {
					return ApplicationServices.getReservationsForItem(itemId, nextOffset, PAGE_SIZE);
				}
				return Mono.empty();
			})
			// Check if there are any reservations
			// NOTE: Because of Polaris API decisions, you must have a limit set on the getReservationsForItem call
			// Or you'll be relying on the total count which could include cancelled holds
			.map(response -> response.getReservations() != null ? response.getReservations() : Collections.<ApplicationServicesClient.ItemReservationRecord>emptyList())
			.flatMapIterable(list -> list)
			.filter(hold -> {
				// Now it's time for the Polaris item-level hold count dance
				// Only keep ones that are NOT cancelled (Polaris status 16). This includes null statuses for safety purposes.
				Integer status = hold.getSysHoldStatusID();
				if (status != null && status.equals(16)) return false;
				String holdBarcode = hold.getItemBarcode();
				// Then we need to filter so we only get the holds for this specific item
				// Despite this being an API call for the holds on this item only, others can slip through
				// At this stage, we let the "null barcodes" through. They are probably, but not always, bib-level holds.
				return holdBarcode == null || itemBarcode == null || holdBarcode.equals(itemBarcode);
			})
			.concatMap(hold -> {
				if (hold.getItemBarcode() != null) {
					// We already verified the barcode matches above. This should not be needed but Polaris does some weird things
					return Mono.just(true);
				}
				// Unfortunately, this is necessary because on checked out items, Polaris will allow item-level holds
				// but will still set a null item barcode. So to the above part they look like bib-level holds.
				// For preventing renewals, we need to be able to spot item-level holds on checked out items.
				// So sadly we have to make another request to interrogate the hold itself.
				// This will tell us whether it is a bib level hold (not currently relevant to hold count) or an item hold.
				return ApplicationServices.getLocalHoldRequest(hold.getSysHoldRequestID())
					.map(detail -> {
						Integer holdItemId = detail.getItemRecordID();

						// Only match if the hold item ID is equal to our item ID
						if (holdItemId != null && holdItemId.equals(itemId)) {
							return true;
						}

						if (holdItemId == null && titleHolds != null) {
							titleHolds.incrementAndGet();
							return true;
						}

						return false;
					})
					.defaultIfEmpty(unreadableHoldCounts)
					.onErrorReturn(unreadableHoldCounts);
			})
			.filter(Boolean::booleanValue)
			.count()
			.map(Long::intValue)
			// If we get nothing fall back to the original count
			.defaultIfEmpty(currentCount);
	}

	private Mono<String> parseLocalItemId(String localItemId) {
		if (localItemId == null) {
			return Mono.error(new NullPointerException("Cannot use null localItemId to fetch local item."));
		}
		return Mono.just(localItemId);
	}

	private ItemRecordFull validate(String knownId, ItemRecordFull item) {
		final var fetchedId = String.valueOf(item.getItemRecordID());

		if (Objects.equals(knownId, fetchedId) &&
		item.getItemStatusDescription() != null &&
		item.getBarcode() != null) {

			return item;
		}

		log.error("Unexpected item record fetched. Known id: {} fetched record: {}", knownId, item);
		throw new IllegalArgumentException("Fetched record wasn't validated.");
	}

	private Mono<ItemRecordFull> collectItemStatusName(ItemRecordFull itemRecord) {
		final var description = itemRecord.getItemStatusDescription();

		return fetchItemStatusObjectBy(SearchType.DESCRIPTION, description)
			.map(itemStatus -> {

				final var name = itemStatus.getName();
				itemRecord.setItemStatusName(name);

				return itemRecord;
			});
	}

	@Override
	public Mono<String> updateItemStatus(HostLmsItem hostLmsItem, CanonicalItemState crs) {
		final var itemId = getValueOrNull(hostLmsItem, HostLmsItem::getLocalId);

		// No default branch, on purpose: a state added to CanonicalItemState does not compile until
		// it is handled here, so it can never reach a Polaris library unhandled.
		return switch (crs) {
			case AVAILABLE -> updateItemToAvailable(itemId).thenReturn("OK");
			case TRANSIT -> updateItemToPickupTransit(itemId).thenReturn("OK");
			// Sent in every workflow; Polaris's own check-in already did what these mean
			case RECEIVED, COMPLETED -> Mono.just("OK")
				.doOnSuccess(ok -> log.debug("Polaris has nothing to do for item state {}", crs));
			// DCB sends none of these to Polaris today. Failing would stop the request, so answer as
			// before and raise an alarm instead.
			case OFFSITE, MISSING, ONHOLDSHELF -> raiseUnsupportedItemStateAlarm(crs).thenReturn("OK");
		};
	}

	// A virtual patron search answered -1 in a way only seen as "no match" on one Polaris
	Mono<Void> raiseUnconfirmedNoMatchAlarm(String answer) {
		final var alarmCode = "ILS." + getHostLmsCode() + ".POLARIS_UNCONFIRMED_NO_MATCH";

		log.warn("POLARIS_UNCONFIRMED_NO_MATCH :: Host: {} answered a virtual patron search with -1: {}",
			getHostLmsCode(), answer);

		return alarmsService.raiseAccumulating(Alarm.builder()
				.id(UUIDUtils.generateAlarmId(alarmCode))
				.code(alarmCode)
				.expires(Instant.now().plus(Duration.ofDays(5)))
				.build(),
			"answers", answer)
			.onErrorResume(error -> {
				log.warn("Unable to record {}", alarmCode, error);
				return Mono.empty();
			});
	}

	private Mono<Void> raiseUnsupportedItemStateAlarm(CanonicalItemState crs) {
		final var alarmCode = "ILS." + getHostLmsCode() + ".POLARIS_UNSUPPORTED_ITEM_STATE";

		log.warn("POLARIS_UNSUPPORTED_ITEM_STATE :: Host: {} was asked to set item state {}, which it cannot",
			getHostLmsCode(), crs);

		return alarmsService.raiseAccumulating(Alarm.builder()
				.id(UUIDUtils.generateAlarmId(alarmCode))
				.code(alarmCode)
				.expires(Instant.now().plus(Duration.ofDays(5)))
				.build(),
			"itemStates", crs.name())
			.onErrorResume(error -> {
				log.warn("Unable to record unsupported Polaris item state against {}", alarmCode, error);
				return Mono.empty();
			});
	}

	private Mono<Void> updateItemToAvailable(String itemId) {
		return fetchItemStatusObjectBy(SearchType.NAME, AVAILABLE)
			.map(PolarisItemStatus::getItemStatusID)
			.flatMap(statusId -> updateItem(itemId, statusId));
	}

	// A second check-in would route the copy afresh, so a copy already routed or out is left alone; this is
	// what lets the in-transit step be repeated after a call that got no answer
	private Mono<Void> updateItemToPickupTransit(String itemId) {
		return getItem(HostLmsItem.builder().localId(itemId).build())
			.map(item -> getValue(item.getStatus(), "Unknown"))
			.defaultIfEmpty("Unknown")
			.flatMap(status -> ROUTED_ON_CHECK_IN.contains(status) || HostLmsItem.ITEM_LOANED.equals(status)
				? Mono.<Void>empty().doOnSubscribe(s -> log.info("Polaris item {} on {} is already {}; not checking it in again",
					itemId, getHostLmsCode(), status))
				: ApplicationServices.checkIn(itemId, polarisConfig.getIllLocationId()).then());
	}

	private Mono<Void> updateItem(String itemId, Integer toStatus) {

		return ApplicationServices.itemrecords(itemId,FALSE)
			.flatMap(item -> ApplicationServices.updateItemRecordStatus(itemId, item.getItemStatusID(), toStatus));
	}

	@Override
	public Mono<Patron> findVirtualPatron(org.olf.dcb.core.model.Patron patron) {
		final var barcodeListAsString = getValueOrNull(patron,
			org.olf.dcb.core.model.Patron::determineHomeIdentityBarcode);

		final var firstBarcodeInList = parseList(barcodeListAsString).get(0);
		// note: if a patron isn't found a empty mono will need to be returned
		// to then create the patron
		return PAPIService.patronSearch(firstBarcodeInList)
			.map(PAPIClient.PatronSearchRow::getPatronID)
			.flatMap(this::foundVirtualPatron)
			.onErrorResume(MultipleVirtualPatronsFound.class, multiple -> chooseVirtualPatron(multiple, patron));
	}

	/**
	 * Several Polaris patrons match the borrower. Use the virtual patron DCB used last, when every
	 * match is a virtual patron, and say in the request's audit which others to clean up. A match
	 * without the virtual patron barcode prefix is a real patron, and the request is refused.
	 */
	private Mono<Patron> chooseVirtualPatron(MultipleVirtualPatronsFound multiple,
		org.olf.dcb.core.model.Patron patron) {

		final List<PAPIClient.PatronSearchRow> rows = multiple.getParameters().get("Response")
			instanceof PAPIClient.PatronSearchResult result && result.getPatronSearchRows() != null
				? result.getPatronSearchRows()
				: List.of();

		final var prefix = polarisConfig.getPatronBarcodePrefix(PolarisConfig.DEFAULT_PATRON_BARCODE_PREFIX);

		if (rows.isEmpty() || rows.stream().anyMatch(row -> row.getBarcode() == null || !row.getBarcode().startsWith(prefix))) {
			return Mono.error(MultipleVirtualPatronsFound.builder()
				.withDetail("%d patrons match at %s and at least one is not a virtual patron (its barcode does not start with %s). Resolve in Polaris."
					.formatted(rows.size(), getHostLmsCode(), prefix))
				.build());
		}

		final var lastUsed = Optional.ofNullable(patron.getPatronIdentities()).orElse(List.of()).stream()
			.filter(identity -> FALSE.equals(identity.getHomeIdentity()))
			.filter(identity -> identity.getHostLms() != null && Objects.equals(identity.getHostLms().getId(), lms.getId()))
			.map(PatronIdentity::getLocalId)
			.filter(Objects::nonNull)
			.collect(Collectors.toSet());

		final var chosen = rows.stream()
			.filter(row -> row.getPatronID() != null && lastUsed.contains(String.valueOf(row.getPatronID())))
			.findFirst();

		if (chosen.isEmpty()) {
			return Mono.error(multiple);
		}

		final var others = rows.stream()
			.map(PAPIClient.PatronSearchRow::getPatronID)
			.filter(id -> !Objects.equals(id, chosen.get().getPatronID()))
			.map(String::valueOf)
			.collect(Collectors.joining(", "));

		log.warn("{} virtual patrons match at {}; using {}, the one DCB used last", rows.size(), getHostLmsCode(),
			chosen.get().getPatronID());

		return foundVirtualPatron(chosen.get().getPatronID())
			.map(found -> found.addWarning(("Polaris at %s holds %d virtual patrons for this borrower. DCB used %s, "
				+ "the one it used last. Merge or delete the others in Polaris: %s")
				.formatted(getHostLmsCode(), rows.size(), chosen.get().getPatronID(), others)));
	}

	private Mono<Patron> foundVirtualPatron(Integer patronId) {
		log.info("Found virtual patron with local id: {}", patronId);

		return ApplicationServices.handlePatronBlock(patronId)
			.map(String::valueOf)
			.flatMap(ApplicationServices::getVirtualPatronAndCheckExpiry)	// Check expiry and update if needed
			.flatMap(this::enrichWithCanonicalPatronType)
			.switchIfEmpty(Mono.defer(() -> Mono.error(patronNotFound(String.valueOf(patronId), getHostLmsCode()))));
	}

	@Override
	public Mono<String> createPatron(Patron patron) {
		log.debug("createPatron({}) at {}", patron, lms);

		return collectDefaultsForCreatePatron(patron)
			.flatMap(PAPIService::patronRegistrationCreate)
			.doOnSuccess(response -> log.debug("Successful result creating patron: {}", response))
			.flatMap(result -> validateCreatePatronResult(result, patron))
			.doOnError(error -> log.error("Error trying to create patron: ", error));
	}

	// The date updates live here rather than in ApplicationServicesClient because they use the PAPI
	// patron update (the only endpoint that accepts both ExpirationDate and AddrCheckDate)
	Mono<Boolean> updateVirtualPatronDates(String barcode, String expirationDate, String addrCheckDate) {
		return PAPIService.patronRegistrationUpdateDates(barcode, expirationDate, addrCheckDate);
	}

	private Mono<Patron> collectDefaultsForCreatePatron(Patron patron) {
		return fetchItemLocation(patron)
			.flatMap(this::fetchPatronDefaultsByOrg);
	}

	private Mono<Patron> fetchPatronDefaultsByOrg(Patron patron) {
		return ApplicationServices.patrondefaults(polarisConfig.getIllLocationId())
			.onErrorResume(error -> {
				log.error(error.getMessage() != null ? error.getMessage() : "Unable to get patron defaults.");

				log.info("fetchPatronDefaultsByOrg using empty strings as fallback");
				return Mono.just(ApplicationServicesClient.PatronDefaults.builder().city("").state("").postalCode("").build());
			})
			.map(chain -> {
				patron.setCity(chain.getCity());
				patron.setState(chain.getState());
				patron.setPostalCode(chain.getPostalCode());
				return patron;
			});
	}

	private Mono<Patron> fetchItemLocation(Patron patron) {
		return ApplicationServices.itemrecords(patron.getLocalItemId(),FALSE)
			.map(item -> patron.setLocalItemLocationId(item.getAssignedBranchID()));
	}

	private Mono<String> validateCreatePatronResult(
		PatronRegistrationCreateResult result, Patron patron) {

		// Assume success if no error code present
		final var errorCode = getValue(result, PatronRegistrationCreateResult::getPapiErrorCode, 0);

		if (errorCode != 0) {
			final var errorMessage = result.getErrorMessage();

			return Mono.error(
				Problem.builder()
					.withType(ERR0211)
					.withTitle("Unable to create virtual patron at polaris - error code: %d"
						.formatted(errorCode))
					.withDetail(errorMessage)
					.with("patron", patron)
					.with("errorCode", errorCode)
					.with("errorMessage", errorMessage)
					.build());
		}

		final var localPatronId = result.getPatronID();
		// Polaris assigns the (prefixed) barcode and returns it here - this is what the PAPI patron
		// update is keyed by, not the local patron id we send to the block endpoints.
		final var barcode = result.getBarcode();

		// The registration create already stamps the address check date far into the future. Only
		// re-apply it (with override + fallback), and only warn staff, when Polaris actually still
		// raised the verify-patron-data block - i.e. a system with local rules clamped the create
		// date. A patron whose date was accepted has no block and is never flagged.
		return ApplicationServices.reconcileVirtualPatronAddressCheck(localPatronId, barcode, patron)
			.map(String::valueOf);
	}

	@Override
	public Mono<Patron> updatePatron(String localId, String patronType) {
		// may need to get patron or get patron defaults in order to retrieve data for updating.
		return ApplicationServices.getPatronBarcode(localId)
			.flatMap(barcode -> PAPIService.patronRegistrationUpdate(barcode, patronType))
			.flatMap(barcode -> getPatronByLocalId(localId));
	}

	@Override
	public Mono<String> findLocalPatronType(String canonicalPatronType) {
		return referenceValueMappingService.findMapping("patronType", "DCB",
				canonicalPatronType, getHostLmsCode())
			.map(ReferenceValueMapping::getToValue)
			.switchIfEmpty(Mono.error(new NoPatronTypeMappingFoundException(
				String.format("Patron type mapping missing. " +
						"Details: fromContext: %s, fromCategory: %s, fromValue: %s, toContext: %s, toCategory: %s, toValue: %s",
					"DCB", "patronType", canonicalPatronType, getHostLmsCode(), "patronType", null)
			)));
	}

	@Override
	public Mono<String> findCanonicalPatronType(String localPatronType, String localId) {
		return numericPatronTypeMapper.mapLocalPatronTypeToCanonical(
			getHostLmsCode(), localPatronType, localId);
	}

	@Override
	public Mono<Patron> getPatronByLocalId(String localPatronId) {

		if (safeParseInteger(localPatronId) == null) {
			log.error("GUARD CLAUSE : localPatronId '{}' cannot be parsed as integer", localPatronId);

			return Mono.error(patronNotFound(localPatronId, getHostLmsCode()));
		}

		return ApplicationServices.getPatron(localPatronId)
			.flatMap(this::enrichWithCanonicalPatronType)
			.zipWhen(this::getPatronCirculationBlocks, PolarisLmsClient::isBlocked)
			.switchIfEmpty(Mono.defer(() -> Mono.error(patronNotFound(localPatronId, getHostLmsCode()))));
	}

	public Integer safeParseInteger(String str) {
		try {
			return Integer.parseInt(str);
		} catch (NumberFormatException e) {
			return null;
		}
	}

	@Override
	public Mono<Patron> getPatronByIdentifier(String identifier) {
			return getPatronByLocalId(identifier)
				.switchIfEmpty(Mono.error(patronNotFound(identifier, getHostLmsCode())));
	}

	private Mono<Patron> enrichWithCanonicalPatronType(Patron patron) {
		return numericPatronTypeMapper.mapLocalPatronTypeToCanonical(getHostLmsCode(),
				patron.getLocalPatronType(), patron.getFirstLocalId())
			.map(patron::setCanonicalPatronType)
			.defaultIfEmpty(patron);
	}

	private Mono<PatronCirculationBlocksResult> getPatronCirculationBlocks(Patron patron) {
		log.debug("getPatronCirculationBlocks: {}", patron);

		final var barcode = getValueOrNull(patron, Patron::getFirstBarcode);

		return PAPIService.getPatronCirculationBlocks(barcode)
			.onErrorMap(CannotGetPatronBlocksProblem.class, problem -> new PatronStatusUncheckedException(
				getValueOrNull(patron, Patron::getFirstLocalId), getHostLmsCode(), problem));
	}

	private static Patron isBlocked(Patron patron, PatronCirculationBlocksResult blocks) {
		return patron.setIsBlocked(!TRUE.equals(blocks.getCanPatronCirculate()));
	}

	@Override
	public Mono<Patron> getPatronByUsername(String username) {

		// note: the auth controller is passing a patron barcode here
		log.info("getPatronByUsername using a barcode");
		final var barcode = username;

		return ApplicationServices.getPatronIdByIdentifier(barcode, "barcode")
			.doOnSuccess(id -> log.info("getPatronByUsername found patron id: {}", id))
			.flatMap(this::getPatronByLocalId)
			.switchIfEmpty(Mono.defer(() -> Mono.error(patronNotFound(username, getHostLmsCode()))));
	}

	@Override
	public Mono<Integer> countHoldsForPatron(String localPatronId) {
		log.debug("countHoldsForPatron({})", localPatronId);

		// Deliberately excludes ILL requests: they are governed by separate Polaris
		// limits. Under-counting only means a request fails later, as it does today.
		return ApplicationServices.listPatronLocalHolds(localPatronId)
			.map(List::size)
			// An error here must not be reported as a count of zero
			.doOnError(error -> log.warn("Could not count holds for patron {} at {}",
				localPatronId, getHostLmsCode(), error))
			.onErrorResume(error -> Mono.empty());
	}

	@Override
	public List<String> missingConfiguration() {
		return polarisConfig.missingRequiredValues();
	}

	@Override
	public List<String> supportedAuthProfiles() {
		return AUTH_PROFILES;
	}

	@Override
	public Mono<Patron> patronAuth(String authProfile, String patronPrinciple, String secret) {
		return switch (authProfile) {
			case "BASIC/BARCODE+PIN" -> PAPIService.patronValidate(patronPrinciple, secret);
			case "BASIC/BARCODE+PASSWORD" -> PAPIService.patronValidate(patronPrinciple, secret);
			case null, default -> Mono.error(
				new UnsupportedAuthProfileException(getHostLmsCode(), authProfile, AUTH_PROFILES));
		};
	}

	static final List<String> AUTH_PROFILES = List.of("BASIC/BARCODE+PIN", "BASIC/BARCODE+PASSWORD");

	@Override
	public Mono<String> checkOutItemToPatron(CheckoutItemCommand checkout) {

		final var itemId = getValueOrNull(checkout, CheckoutItemCommand::getItemId);
		final var localRequestId = getValueOrNull(checkout, CheckoutItemCommand::getLocalRequestId);
		final var patronId = getValueOrNull(checkout, CheckoutItemCommand::getPatronId);

		if (itemId == null) {
			return Mono.error(new MissingParameterException("itemId"));
		}

		if (localRequestId == null) {
			log.warn("checkOutItemToPatron: localRequestId is null");
		}

		if (patronId == null) {
			return Mono.error(new MissingParameterException("patronId"));
		}

		final var patronBarcode = getValueOrNull(checkout, CheckoutItemCommand::getPatronBarcode);
		final var hostLmsItem = HostLmsItem.builder().localId(itemId).build();

		return updateItemStatus(hostLmsItem, CanonicalItemState.AVAILABLE)
			.doOnNext(__ -> log.info("checkOutItemToPatron({}, {})", itemId, localRequestId))
			.then(Mono.zip(
				ApplicationServices.getItemBarcode(itemId),
				ApplicationServices.getPatronBarcode(patronId)
			))
			.flatMap(tuple -> checkoutItem(tuple.getT1(), tuple.getT2(), patronId));
	}

	/**
	 * The PAPI item checkout cannot override patron blocks, so Polaris re-derives a virtual patron's
	 * self-inflicted blocks (a lapsed address check or an expired registration) at circulation time
	 * and fails the loan even after we have cleared them. When those are the only blocks present we
	 * fall back to the Application Services check-out workflow, which can bypass them. Every other
	 * case keeps the proven PAPI path, so genuine blocks (fines, barred, lost card) still stop the
	 * checkout.
	 */
	private Mono<String> checkoutItem(String itemBarcode, String patronBarcode, String patronId) {
		final var localPatronId = safeParseInteger(patronId);

		final Mono<Boolean> onlySelfResolvableBlocks = localPatronId != null
			? ApplicationServices.isBlockedOnlyBySelfResolvableBlocks(localPatronId)
			: Mono.just(FALSE);

		return onlySelfResolvableBlocks.flatMap(bypassBlocks -> {
			if (Boolean.TRUE.equals(bypassBlocks)) {
				log.info("Virtual patron {} blocked only by self-inflicted blocks (address check / expiry); checking out via workflow with block override", patronId);

				return ApplicationServices.checkoutItemToPatron(itemBarcode, patronBarcode, true)
					.thenReturn("OK");
			}

			return PAPIService.itemCheckoutPost(itemBarcode, patronBarcode)
				.thenReturn("OK")
				.onErrorResume(PAPIClient::isPatronBlockRefusal,
					refusal -> overrideBlockRefusal(itemBarcode, patronBarcode, localPatronId, refusal));
		});
	}

	/**
	 * Polaris works some blocks out only at checkout, so the stored list read above can be empty and
	 * the PAPI checkout still refused. Override once, unless a person placed a block on the patron.
	 * The circulation blocks are read so the log says which block it was.
	 */
	private Mono<String> overrideBlockRefusal(String itemBarcode, String patronBarcode,
		Integer localPatronId, Throwable refusal) {

		if (!polarisConfig.isOverrideBlocksAtCheckout() || localPatronId == null) {
			return Mono.error(refusal);
		}

		return describeCirculationBlocks(patronBarcode)
			.doOnNext(blocks -> log.debug("Circulation blocks for virtual patron {} at {}: {}",
				localPatronId, getHostLmsCode(), blocks))
			.zipWith(ApplicationServices.hasOnlySelfResolvableBlocksOrNone(localPatronId))
			.flatMap(function((blocks, overridable) -> {
				if (!overridable) {
					log.info("Polaris refused checkout to virtual patron {} at {} with a block a person placed; not overriding",
						localPatronId, getHostLmsCode());

					return Mono.<String>error(refusal);
				}

				log.info("Polaris refused checkout to virtual patron {} at {} for {} circulation block(s); retrying with override",
					localPatronId, getHostLmsCode(), blocks.size());

				return ApplicationServices.checkoutItemToPatron(itemBarcode, patronBarcode, true)
					.thenReturn("OK");
			}));
	}

	private Mono<List<String>> describeCirculationBlocks(String patronBarcode) {
		return PAPIService.getPatronCirculationBlocks(patronBarcode)
			.map(result -> Optional.ofNullable(result.getBlocks()).orElse(List.of()).stream()
				.map(PAPIClient.CirculationBlock::getBlockDescription)
				.filter(Objects::nonNull)
				.toList())
			.onErrorResume(error -> {
				log.warn("Could not read circulation blocks at {}: {}", getHostLmsCode(), error.getMessage());
				return Mono.just(List.of());
			})
			.defaultIfEmpty(List.of());
	}

	private Mono<LocalRequest> getPlaceHoldRequestData(Integer holdRequestId) {
		log.info("Get hold request data for {}", holdRequestId);

		return ApplicationServices.getLocalHoldRequest(holdRequestId)
			.doOnSuccess(hold -> {
				// TODO: add extra check on notes
				final var nonPublicNotes = hold.getNonPublicNotes();
				final var staffDisplayNotes = hold.getStaffDisplayNotes();
				log.info("nonPublicNotes: {}, staffDisplayNotes: {}", nonPublicNotes, staffDisplayNotes);
			})
			.doOnSuccess(hold -> log.debug("Received hold from Host LMS \"%s\": %s"
				.formatted(getHostLmsCode(), hold)))
			.map(response -> LocalRequest.builder()
				.localId(holdRequestId != null
					? holdRequestId.toString()
					: "")
				.localStatus( getLocalStatus(response) )
				.rawLocalStatus(getValue(response, LibraryHold::getSysHoldStatus, Object::toString, ""))
				.requestedItemId(getValueOrNull(response, LibraryHold::getItemRecordID, Object::toString))
				.requestedItemBarcode(getValueOrNull(response, LibraryHold::getItemBarcode))
				.build());
	}

	private String getLocalStatus(LibraryHold response) {
		var value = getValue(response, LibraryHold::getSysHoldStatus, Object::toString, "");
		return checkHoldStatus(value);
	}

	// The walk moves past a row it could not read, so a bib skipped here is not harvested again
	// until it changes. The alarm keeps up to 100 bib ids per Host LMS for an operator.
	private void recordUnstagedBib(JsonNode rawJson, Throwable error) {
		final var bibId = Optional.ofNullable(rawJson.get("BibliographicRecordID"))
			.map(JsonNode::coerceStringValue)
			.orElse("unknown");

		log.error("POLARIS_HARVEST_UNSTAGED :: Host: {} bib {} could not be read from the harvested page", lms.getCode(), bibId, error);

		final var alarmCode = "ILS." + lms.getCode() + ".POLARIS_HARVEST_UNSTAGED";

		alarmsService.raiseAccumulating(Alarm.builder()
				.id(UUIDUtils.generateAlarmId(alarmCode))
				.code(alarmCode)
				.expires(Instant.now().plus(Duration.ofDays(5)))
				.build(),
			"unstagedBibs", bibId)
			.subscribe(
				ignored -> { },
				alarmError -> log.warn("Unable to record unstaged Polaris bib against {}", alarmCode, alarmError));
	}

	private Mono<BibliographicRecord> getBib(String localBibId) {
		return ApplicationServices.getBibliographicRecordByID(localBibId);
	}

	private Mono<String> getBibIdFromItemId(String recordNumber) {
		return ApplicationServices.itemrecords(recordNumber,FALSE)
			.map(record -> record.getBibInfo().getBibliographicRecordID())
			.map(String::valueOf);
	}

	private Mono<PAPIClient.ItemGetRow> setMaterialTypeCode(PAPIClient.ItemGetRow itemGetRow) {
		return fetchMaterialTypesFromApi()
			.flatMapMany(Flux::fromIterable)
			.filter(materialType -> stringEquals(itemGetRow.getMaterialType(), materialType.getDescription()))
			.map(materialType -> String.valueOf(materialType.getMaterialTypeID()))
			.next()
			.doOnSuccess(itemGetRow::setMaterialTypeID)
			.thenReturn(itemGetRow);
	}

	private Mono<PAPIClient.ItemGetRow> fetchFullItemStatus(PAPIClient.ItemGetRow itemGetRow) {

		final var description = itemGetRow.getCircStatus();

		// A status missing from the library's list leaves this item UNKNOWN, not the whole bib failed
		return fetchItemStatusesFromApi()
			.map(statuses -> {
				statuses.stream()
					.filter(status -> stringEquals(description, status.getDescription()))
					.findFirst()
					.ifPresentOrElse(status -> {
						itemGetRow.setCircStatusID(status.getItemStatusID());
						itemGetRow.setCircStatusName(status.getName());
						itemGetRow.setCircStatusBanner(status.getBannerText());
					}, () -> log.warn("Item {} at {} has status \"{}\", which is not in its item status list: its status is unknown",
						itemGetRow.getItemRecordID(), getHostLmsCode(), description));

				return itemGetRow;
			});
	}
	
	private Mono<PolarisItemStatus> fetchItemStatusObjectBy(SearchType type, String value) {

		return fetchItemStatusesFromApi()
			.flatMap(list -> switch (type) {
				case DESCRIPTION -> matchByDescription(list, value);
				case NAME -> matchByName(list, value);
			});
	}

	enum SearchType { DESCRIPTION, NAME }

	private Mono<PolarisItemStatus> matchByName(List<PolarisItemStatus> list, String name) {
		return Flux.fromIterable(list)
			.filter(status -> stringEquals(name, status.getName()))
			.next() // Take the first matching item status
			.switchIfEmpty(Mono.error(new IllegalArgumentException("No item status found with name: " + name)));
	}

	private Mono<PolarisItemStatus> matchByDescription(List<PolarisItemStatus> list, String description) {
		return Flux.fromIterable(list)
			.filter(status -> stringEquals(description, status.getDescription()))
			.next() // Take the first matching item status
			.switchIfEmpty(Mono.error(new IllegalArgumentException("No item status found with description: " + description)));
	}

	private Mono<List<PolarisItemStatus>> fetchItemStatusesFromApi() {
		return referenceDataCache.get(getHostLmsCode(), PolarisReferenceDataCache.Kind.ITEM_STATUSES,
			() -> ApplicationServices.listItemStatuses()
				.doOnSubscribe(subscription -> log.info("Fetching item statuses for {}", getHostLmsCode())));
	}

	private Mono<List<ApplicationServicesClient.MaterialType>> fetchMaterialTypesFromApi() {
		return referenceDataCache.get(getHostLmsCode(), PolarisReferenceDataCache.Kind.MATERIAL_TYPES,
			() -> ApplicationServices.listMaterialTypes()
				.doOnSubscribe(subscription -> log.info("Fetching material types for {}", getHostLmsCode())));
	}

	/**
	 * The one place a rejected token is recovered from.
	 *
	 * Retry has to sit ABOVE request construction, not around the send: by the time a request is
	 * built it has already been signed - Application Services sets the Authorization header and
	 * PAPIAuthFilter rewrites the URI to embed the token - so replaying the request alone would
	 * just resend the token Polaris has already refused. Re-subscribing the request Mono mints a
	 * fresh request and re-reads the token cache, which is why these methods take a Mono.
	 *
	 * It also has to sit above the error mapping below, which converts every failure into an
	 * UnexpectedHttpResponseProblem and would hide the 401 from the filter.
	 *
	 * Safe for POST/PUT/DELETE: unlike a read timeout, a 401 means Polaris definitively did not
	 * process the request, so there is nothing to duplicate.
	 */
	private Retry reauthenticateOnceOnUnauthorised() {
		return Retry.max(1)
			.filter(HttpResponsePredicates::isUnauthorised)
			.doBeforeRetry(signal -> {
				log.info("Polaris rejected the token for {}, re-authenticating and retrying once",
					getHostLmsCode());
				tokenCache.invalidate(getHostLmsCode());
			})
			// Surface the original 401 rather than Reactor's RetryExhaustedException, so the
			// error handling below still recognises it.
			.onRetryExhaustedThrow((spec, signal) -> signal.failure());
	}

	/**
	 * Make HTTP request to a Polaris system
	 *
	 * @param requestMono Request to send. Must be re-subscribable - re-subscription is what
	 *                    re-authenticates after a 401.
	 * @return Deserialized response body or error
	 * @param <T> Type to deserialize the response to
	 */
	<T> Mono<HttpResponse<T>> exchange(Mono<? extends MutableHttpRequest<?>> requestMono, Class<T> returnClass,
		Boolean useGenericHttpClientResponseExceptionHandler) {

		return doExchange(requestMono, returnClass, useGenericHttpClientResponseExceptionHandler, TRUE);
	}

	private <T> Mono<T> withResponseTimeout(Mono<T> response) {
		return polarisConfig.getResponseTimeout()
			.map(response::timeout)
			.orElse(response);
	}

	private <T> Mono<HttpResponse<T>> doExchange(Mono<? extends MutableHttpRequest<?>> requestMono, Class<T> returnClass,
		Boolean useGenericHttpClientResponseExceptionHandler, Boolean reauthenticateOn401) {

		return Mono.defer(() -> {
			// Created per subscription, so concurrent callers cannot overwrite each other's.
			final var sent = new AtomicReference<MutableHttpRequest<?>>();

			return requestMono
				.doOnNext(sent::set)
				.flatMap(request -> withResponseTimeout(Mono.from(client.exchange(request, returnClass))))
				.transform(send -> TRUE.equals(reauthenticateOn401)
					? send.retryWhen(reauthenticateOnceOnUnauthorised()) : send)
				.doOnError(error -> logRequestFailure(sent.get(), error))
				.onErrorResume(error -> {

					// we want to automatically handle HttpClientResponseExceptions
					if (error instanceof HttpClientResponseException && useGenericHttpClientResponseExceptionHandler) {
						return raiseError(unexpectedResponseProblem((HttpClientResponseException) error, sent.get(), getHostLmsCode()));
					}

					// we want to manually handle HttpClientResponseExceptions
					else if (error instanceof HttpClientResponseException) { // useGenericHttpClientResponseExceptionHandler == false
						return raiseError(error);
					}

					// Already counted where it was built, such as a sign-in behind this call; wrapping counts it again
					if (error instanceof UnexpectedHttpResponseProblem) {
						return Mono.error(error);
					}

					// an error happened before we got a response
					return raiseError(unexpectedResponseProblem(error, sent.get(), getHostLmsCode()));
				});
		});
	}

	/**
	 * Make HTTP request to a Polaris system with no extra error handling
	 *
	 * @param requestMono Request to send
	 * @param responseBodyType Expected type of the response body
	 * @return Deserialized response body or error, that might have been transformed already by handler
	 * @param <T> Type to deserialize the response to
	 */
	<T> Mono<T> retrieve(Mono<? extends MutableHttpRequest<?>> requestMono, Argument<T> responseBodyType) {
		return retrieve(requestMono, responseBodyType, noExtraErrorHandling());
	}

	/**
	 * Make HTTP request to a Polaris system
	 *
	 * @param requestMono Request to send. Must be re-subscribable - re-subscription is what
	 *                    re-authenticates after a 401.
	 * @param responseBodyType Expected type of the response body
	 * @param errorHandlingTransformer method for handling errors after the response has been received
	 * @return Deserialized response body or error, that might have been transformed already by handler
	 * @param <T> Type to deserialize the response to
	 */
	<T> Mono<T> retrieve(Mono<? extends MutableHttpRequest<?>> requestMono, Argument<T> responseBodyType,
		Function<Mono<T>, Mono<T>> errorHandlingTransformer) {

		return doRetrieve(requestMono, responseBodyType, errorHandlingTransformer, TRUE);
	}

	private <T> Mono<T> doRetrieve(Mono<? extends MutableHttpRequest<?>> requestMono, Argument<T> responseBodyType,
		Function<Mono<T>, Mono<T>> errorHandlingTransformer, Boolean reauthenticateOn401) {

		return Mono.defer(() -> {
			final var sent = new AtomicReference<MutableHttpRequest<?>>();

			return requestMono
				.doOnNext(sent::set)
				.flatMap(request -> withResponseTimeout(Mono.<T>from(client.retrieve(request, responseBodyType))))
				.transform(send -> TRUE.equals(reauthenticateOn401)
					? send.retryWhen(reauthenticateOnceOnUnauthorised()) : send)
				.doOnError(error -> logRequestFailure(sent.get(), error))
				// Additional request specific error handling
				.transform(errorHandlingTransformer)
				// This has to go after more specific error handling
				// as will convert any client response exception to a problem
				.doOnError(HttpClientResponseException.class, error -> log.error("Unexpected response from Host LMS: {}", getHostLmsCode(), error))
				.onErrorMap(HttpClientResponseException.class, responseException ->
					unexpectedResponseProblem(responseException, sent.get(), getHostLmsCode()))
				.onErrorResume(error -> {
					if (error instanceof Problem) {
						return Mono.error(error);
					}

					return raiseError(unexpectedResponseProblem(error, sent.get(), getHostLmsCode()));
				});
		});
	}

	/**
	 * Send an already-signed request WITHOUT re-authenticating on a 401.
	 *
	 * Only the auth filters should use these. They are the authentication, so a 401 here means the
	 * credentials are wrong - a bad staff password, a mistyped patron PIN - not that a cached token
	 * went stale. Retrying would double the auth load at exactly the moment authentication is
	 * failing, and turn one clear "bad credentials" log line into two.
	 */
	<T> Mono<HttpResponse<T>> exchangeWithoutAuthRetry(MutableHttpRequest<?> request, Class<T> returnClass,
		Boolean useGenericHttpClientResponseExceptionHandler) {

		return doExchange(Mono.just(request), returnClass, useGenericHttpClientResponseExceptionHandler, FALSE);
	}

	<T> Mono<T> retrieveWithoutAuthRetry(MutableHttpRequest<?> request, Argument<T> responseBodyType) {
		return doRetrieve(Mono.just(request), responseBodyType, noExtraErrorHandling(), FALSE);
	}

	// Method, redacted path and status only: the headers carry the staff credential or a
	// signature, an authentication body carries a patron's PIN, and a PAPI path a barcode
	private static void logRequestFailure(MutableHttpRequest<?> request, Throwable error) {
		log.error("Polaris request failed: {} {} - {}",
			request != null ? request.getMethod() : "(not sent)",
			request != null ? redactedPath(request.getUri().getRawPath()) : "",
			error instanceof HttpClientResponseException responseError
				? responseError.getStatus().getCode()
				: error.getClass().getSimpleName());
	}

	// The segment after each of these is a patron's or an item's barcode
	private static final Set<String> SEGMENTS_BEFORE_A_BARCODE = Set.of("patron", "item", "itemrecords");

	/** The path with its query and every barcode segment removed, for logging. */
	static String redactedPath(String path) {
		if (path == null) {
			return null;
		}

		final var queryStart = path.indexOf('?');
		final var segments = (queryStart >= 0 ? path.substring(0, queryStart) : path).split("/", -1);

		for (int index = 1; index < segments.length; index++) {
			if (SEGMENTS_BEFORE_A_BARCODE.contains(segments[index - 1].toLowerCase())) {
				segments[index] = "{redacted}";
			}
		}

		return String.join("/", segments);
	}


	/**
	 * Utility method to specify that no specialised error handling will be needed for this request
	 *
	 * @return transformer that provides no additionally error handling
	 * @param <T> Type of response being handled
	 */
	static <T> Function<Mono<T>, Mono<T>> noExtraErrorHandling() {
		return Function.identity();
	}

	<T> Mono<MutableHttpRequest<?>> createRequest(HttpMethod method, String path) {
		log.debug("{} {}", method, redactedPath(path));

		return Mono.just(UriBuilder.of(path).build())
			.map(this::defaultResolve)
			.map(resolvedUri -> HttpRequest.<T>create(method, resolvedUri.toString()).accept(APPLICATION_JSON));
	}

	<T> Mono<MutableHttpRequest<?>> createRequestWithOverrideURL(HttpMethod method, String path) {
		log.debug("{} {}", method, redactedPath(path));

		return Mono.just(UriBuilder.of(path).build())
			.map(this::overrideResolve)
			.map(resolvedUri -> HttpRequest.<T>create(method, resolvedUri.toString()).accept(APPLICATION_JSON));
	}

	Boolean isApplicationServicesBaseUrlPresent() {
		return applicationServicesOverrideURL != null ? TRUE : FALSE;
	}

	URI defaultResolve(URI relativeURI) {
		return RelativeUriResolver.resolve(defaultBaseUrl, relativeURI);
	}

	URI overrideResolve(URI relativeURI) {
		return RelativeUriResolver.resolve(applicationServicesOverrideURL, relativeURI);
	}

	private UUID uuid5ForBibPagedRow(@NotNull final BibsPagedRow result) {
		final String concat = UUID5_PREFIX + ":" + lms.getCode() + ":" + result.getBibliographicRecordID();
		return UUIDUtils.nameUUIDFromNamespaceAndString(NAMESPACE_DCB, concat);
	}

	private UUID uuid5ForRawJson(@NotNull final BibsPagedRow result) {
		final String concat = UUID5_PREFIX + ":" + lms.getCode() + ":raw:" + result.getBibliographicRecordID();
		return UUIDUtils.nameUUIDFromNamespaceAndString(NAMESPACE_DCB, concat);
	}

	@Override
	public boolean isEnabled() {
		return MapUtils.getAsOptionalString(lms.getClientConfig(), "ingest").map(StringUtils::isTrue).orElse(TRUE);
	}

	@Override
	public @NonNull String getName() {
		return lms.getName();
	}

	@Override
	public HostLms getHostLms() { return lms; }

	@Override
	public List<HostLmsPropertyDefinition> getSettings() {
		return Collections.emptyList();
	}

	@Override
	public Mono<String> deleteItem(DeleteCommand deleteCommand) {

		final var id = getValueOrNull(deleteCommand, DeleteCommand::getItemId);

		// workflow POST delete
		// workflow PUT continue delete
		// workflow PUT don't delete bib if last item
		// ERROR PolarisWorkflowException
		return ApplicationServices.deleteItemRecord(id)
				.flatMap(workflowResponse -> {
					if (Objects.equals(workflowResponse.getWorkflowStatus(), ApplicationServicesClient.WorkflowResponse.CompletedSuccessfully)) {
						log.debug("Workflow success for item {}", id);
						// The workflow can complete without the item necessarily being deleted
						// Hence a success is not a definite indicator that the item definitely got deleted in Polaris
						// We need to verify that it has been included in the deleted list
						// https://qa-polaris.polarislibrary.com/Polaris.ApplicationServices/help/workflow/delete_item_record
						var answerData = Optional.ofNullable(workflowResponse.getAnswerExtension())
							.map(ApplicationServicesClient.AnswerExtension::getAnswerData)
							.orElse(null);

						// More of a theoretical scenario than anything else, really
						if (answerData == null) {
							log.warn("Workflow for item {} completed successfully (Status: 1) but returned no AnswerExtension data. Unable to confirm virtual item deletion.", id);
							return Mono.just("OK_WORKFLOW_NO_ANSWER");
						}

						// If our ID is in the deleted list, we're definitely all good
						if (Optional.ofNullable(answerData.getDeletedRecordIds()).orElse(Collections.emptyList()).contains(id)) {
							log.info("Successfully deleted item record {}", id);
							return Mono.just("OK");
						}

						// Apparently IDs can also be in the blocked list.
						// This is important as it would appear to be deleted, but it wouldn't actually have been deleted
						if (Optional.ofNullable(answerData.getBlockedRecordIds()).orElse(Collections.emptyList()).contains(id)) {
							log.warn("Workflow for item {} completed (Status: 1), but deletion was BLOCKED by Polaris.", id);
							return Mono.error(Problem.builder()
								.withTitle("Polaris refused to delete the virtual item")
								.withDetail("Polaris listed item %s at %s as blocked, usually because a loan or hold still links to it"
									.formatted(id, getHostLmsCode()))
								.with("localItemId", id)
								.build());
						}
						// Weirdly it wasn't in either list
						log.warn("Polaris Workflow for item {} completed but ID was not present in the response", id);
						return Mono.just("OK_WORKFLOW_ID_MISSING");
					}
					else
					{
						log.warn("deleteItemRecord for item {} completed with non-success status: {}. Response: {}", id, workflowResponse.getWorkflowStatus(), workflowResponse);
						return Mono.just("OK"); // Appears there is a scenario where we don't get an immediate success response but we do still manage to delete the item
					}
			})
			.defaultIfEmpty("ERROR");// And if the response is empty, assume it failed
	}

	@Override
	public Mono<String> deleteBib(String id) {
		// workflow POST delete
		// workflow PUT continue delete
		// ERROR PolarisWorkflowException
		return ApplicationServices.deleteBibliographicRecord(id).thenReturn("OK").defaultIfEmpty("ERROR");
	}

	// PAPI has no patron delete, so a virtual patron can only be expired
	@Override
	public Set<VirtualPatronRemoval> virtualPatronRemovals() {
		return Set.of(VirtualPatronRemoval.EXPIRE);
	}

	/**
	 * Expire the record at the identity's Polaris id, if it is DCB's virtual patron: its barcode has
	 * the virtual patron prefix and, where DCB recorded a barcode for this identity, is that barcode
	 * with or without the prefix. The recorded barcode is what ties a record the borrower's current
	 * barcode no longer finds to this borrower.
	 */
	@Override
	public Mono<Void> retireVirtualPatron(PatronIdentity virtualIdentity) {
		final var localId = getValueOrNull(virtualIdentity, PatronIdentity::getLocalId);

		if (localId == null) {
			return Mono.error(new IllegalArgumentException("A virtual patron to retire needs its Polaris patron id"));
		}

		final var prefix = polarisConfig.getPatronBarcodePrefix(PolarisConfig.DEFAULT_PATRON_BARCODE_PREFIX);
		final var recorded = Optional.ofNullable(parseList(getValueOrNull(virtualIdentity, PatronIdentity::getLocalBarcode)))
			.orElse(List.of());
		final var yesterday = LocalDate.now(ZoneOffset.UTC).minusDays(1).toString();

		return ApplicationServices.getPatronBarcode(localId)
			.onErrorMap(PolarisLmsClient::isNotFound, notFound -> VirtualPatronNotFound.builder()
				.withDetail("Polaris at " + getHostLmsCode() + " has no patron " + localId)
				.build())
			.switchIfEmpty(Mono.error(() -> new NotDcbsVirtualPatronException(
				"Polaris patron " + localId + " at " + getHostLmsCode() + " has no barcode, so it is not DCB's virtual patron")))
			.flatMap(barcode -> isDcbsVirtualPatron(barcode, prefix, recorded)
				? PAPIService.patronRegistrationUpdateDates(barcode, yesterday, null)
				: Mono.error(new NotDcbsVirtualPatronException("Polaris patron " + localId + " at " + getHostLmsCode()
					+ " is not DCB's virtual patron: its barcode lacks the prefix " + prefix + " or is not the one DCB recorded")))
			.flatMap(updated -> TRUE.equals(updated)
				? Mono.<Void>empty()
				: Mono.error(new IllegalStateException(
					"Polaris refused to expire virtual patron " + localId + " at " + getHostLmsCode())));
	}

	static boolean isDcbsVirtualPatron(String barcode, String prefix, List<String> recorded) {
		return barcode.startsWith(prefix)
			&& (recorded.isEmpty() || recorded.stream().map(String::trim)
				.anyMatch(dcbs -> barcode.equals(dcbs) || barcode.equals(prefix + dcbs)));
	}

	// Application Services answers an unknown patron id with 404, which arrives wrapped
	private static boolean isNotFound(Throwable error) {
		return HttpResponsePredicates.isNotFound(error)
			|| (error instanceof ThrowableProblem problem && problem.getParameters() != null
				&& Integer.valueOf(404).equals(problem.getParameters().get("responseStatusCode")));
	}

  public Mono<String> deletePatron(String id) {
    log.info("Delete patron is not currently implemented");
    return Mono.empty();
  }

	@Override
	public String getDefaultControlIdNamespace() {
		return lms.getName();
	}

  // N.B.   public Mono<SourceRecordImportChunk> getChunk( Optional<JsonNode> checkpoint ) is now the main entry point for harvest v2 NOT this method
	// Still being called
	@Override
	public Publisher<BibsPagedRow> getResources(Instant since, Publisher<String> terminator) {
		log.info("Fetching MARC JSON from Polaris for {}", lms.getName());

		Integer pageSize = polarisConfig.getPageSize();
		if (pageSize > 90) {
			log.info("Limiting POLARIS page size to 100");
			pageSize = 90;
		}

		return Flux.from( ingestHelper.pageAllResults(pageSize, terminator) )
			.filter(bibsPagedRow -> bibsPagedRow.getBibliographicRecordXML() != null)
			.onErrorResume(t -> {
				log.error("Error ingesting data {}", t.getMessage());
				t.printStackTrace();
				return Mono.empty();
			})
			.switchIfEmpty(
				Mono.fromCallable(() -> {
					log.info("No results returned. Stopping");
					return null;
				}));
	}

	@Override
	public IngestRecord.IngestRecordBuilder initIngestRecordBuilder(BibsPagedRow resource) {
		return IngestRecord.builder()
			.uuid(uuid5ForBibPagedRow(resource))
			.sourceSystem(lms)
			.sourceRecordId(String.valueOf(resource.getBibliographicRecordID()))
			// TODO: resolve differences from sierra
			.suppressFromDiscovery(!resource.getIsDisplayInPAC())
			.deleted(TRUE.equals(resource.getDcbDeleted()));
	}

	@Override
	public Record resourceToMarc(BibsPagedRow resource) {
		return convertToMarcRecord(resource.getBibliographicRecordXML());
	}

	@Override
	public RawSourceRepository getRawSourceRepository() {
		return rawSourceRepository;
	}

	@Override
	public RawSource resourceToRawSource(BibsPagedRow resource) {
		final var record = convertToMarcRecord(resource.getBibliographicRecordXML());
		final var rawJson = conversionService.convertRequired(record, JsonNode.class);

		@SuppressWarnings("unchecked")
		final Map<String, ?> rawJsonString = conversionService.convertRequired(rawJson, Map.class);

		return RawSource.builder()
			.id(uuid5ForRawJson(resource))
			.hostLmsId(lms.getId())
			.remoteId(String.valueOf(record.getId()))
			.json(rawJsonString)
			.build();
	}

	@Override
	public Publisher<ConfigurationRecord> getConfigStream() {
		log.debug("{}, {}", "getConfigStream() not implemented, returning: ", null);

		return Mono.empty();
	}

	@Override
	public ProcessStateService getProcessStateService() {
		return this.processStateService;
	}

	@Override
	public PublisherState mapToPublisherState(Map<String, Object> mapData) {
		return ingestHelper.mapToPublisherState(mapData);
	}

	@Override
	public Publisher<PublisherState> saveState(UUID context, String process, PublisherState state) {
		return ingestHelper.saveState(state);
	}

	Publisher<BibsPagedResult> getBibs(String date, Integer lastId, Integer nrecs) {
		return PAPIService.synch_BibsPagedGet(date, lastId, nrecs);
	}

	Mono<String> getMappedItemType(String itemTypeCode) {

		final var hostlmsCode = getHostLmsCode();

		if (hostlmsCode != null && itemTypeCode != null) {
			return referenceValueMappingService.findMapping("ItemType", "DCB",
					itemTypeCode, "ItemType", hostlmsCode)
				.map(ReferenceValueMapping::getToValue)
				.switchIfEmpty(raiseError(Problem.builder()
					.withTitle("Unable to find item type mapping from DCB to " + hostlmsCode)
					.withDetail("Attempt to find item type mapping returned empty")
					.with("Source category", "ItemType")
					.with("Source context", "DCB")
					.with("DCB item type code", itemTypeCode)
					.with("Target category", "ItemType")
					.with("Target context", hostlmsCode)
					.build())
				);
		}

		log.error(String.format("Request to map item type was missing required parameters %s/%s", hostlmsCode, itemTypeCode));
		return raiseError(Problem.builder()
			.withTitle("Request to map item type was missing required parameters")
			.withDetail(String.format("itemTypeCode=%s, hostLmsCode=%s", itemTypeCode, hostlmsCode))
			.with("Source category", "ItemType")
			.with("Source context", "DCB")
			.with("DCB item type code", itemTypeCode)
			.with("Target category", "ItemType")
			.with("Target context", hostlmsCode)
			.build());
	}

	@Builder
	@Data
	@AllArgsConstructor
	@Serdeable
	public static class PolarisItemStatus {
		@JsonProperty("BannerText")
		private String bannerText;
		@JsonProperty("Description")
		private String description;
		@JsonProperty("ItemStatusID")
		private Integer itemStatusID;
		@JsonProperty("Name")
		private String name;
	}

	@Builder
	@Data
	@AllArgsConstructor
	@Serdeable
	public static class BibsPagedResult {
		@JsonProperty("PAPIErrorCode")
		private Integer PAPIErrorCode;
		@JsonProperty("ErrorMessage")
		private String errorMessage;
		@JsonProperty("LastID")
		private Integer lastID;
		@JsonProperty("GetBibsByIDRows")
		@JsonAlias("GetBibsPagedRows")
		private List<BibsPagedRow> getBibsPagedRows;
	}

	@Builder
	@Data
	@AllArgsConstructor
	@Serdeable
	public static class BibsPagedRow {
		@JsonProperty("BibliographicRecordID")
		private Integer bibliographicRecordID;
		@JsonProperty("IsDisplayInPAC")
		private Boolean isDisplayInPAC;
		@JsonProperty("CreationDate")
		private String creationDate;
		@JsonProperty("FirstAvailableDate")
		private String firstAvailableDate;
		@JsonProperty("ModificationDate")
		@JsonInclude(JsonInclude.Include.NON_NULL)
		private String modificationDate;
		@JsonProperty("BibliographicRecordXML")
		@JsonInclude(JsonInclude.Include.NON_NULL)
		private String bibliographicRecordXML;
		// Not a PAPI field: set only on the rows DCB writes for bibs Polaris reports deleted
		@JsonProperty("DCBDeleted")
		@JsonInclude(JsonInclude.Include.NON_NULL)
		private Boolean dcbDeleted;
	}

	private static RuntimeException patronNotFound(String localId, String hostLmsCode) {
		return new PatronNotFoundInHostLmsException(localId, hostLmsCode);
	}

	@Override
	public Mono<String> checkInItem(CheckInItemCommand checkInItemCommand){
		log.debug("Check In Item({})", checkInItemCommand);

		return PAPIService.itemCheckInPost(checkInItemCommand.getItemBarcode())
			.map(itemCheckInResult -> "OK");
	}

  @Override
  public Mono<String> deleteHold(DeleteCommand deleteCommand) {
		String requestId = deleteCommand.getRequestId();
		String patronId = deleteCommand.getPatronId();
		log.debug("Delete hold for Polaris. Patron ID {}, request ID {}", patronId, requestId);
		if (requestId == null || patronId == null) {
			log.error("DeleteCommand is missing required request ID or patronId. {}", deleteCommand);
			return Mono.error(new MissingParameterException("DeleteCommand missing requestId or patronId"));
		}

		// First we try to delete the hold.
		// Please be aware that if the hold is pending, active, held or shipped, Polaris will return a 400 and won't let us delete it
		// Polaris may also give us an 'unbreakable link' error when trying to delete a virtual item if we ignore this
		// So if our first deletion attempt fails, we fall back to cancelling the hold and then we try and delete it again.
		// https://qa-polaris.polarislibrary.com/Polaris.ApplicationServices/help/holdrequests/delete_holdrequest_local
		return ApplicationServices.deleteHoldRequest(requestId)
			.flatMap(deleteSucceeded -> {
				if (Boolean.TRUE.equals(deleteSucceeded)) {
					return Mono.just("OK_DELETED");
				}
				// If it's not succeeded and we don't know why, generic error
				return Mono.just("ERROR");
			})
			.onErrorResume(HttpClientResponseException.class, error -> {
				if (error.getStatus() == HttpStatus.BAD_REQUEST) {
					log.info("Delete hold {} failed (Status 400). Hold likely in non-deletable status. Attempting to cancel then re-delete.", requestId);
					return this.cancelHoldRequest(CancelHoldRequestParameters.builder()
							.patronId(patronId)
							.localRequestId(requestId)
							.build())
						.flatMap(cancelResult -> {
							log.debug("Hold cancelled (Result: {}). Retrying delete for {}.", cancelResult, requestId);
							return ApplicationServices.deleteHoldRequest(requestId);
						})
						.map(retrySucceeded -> {
							if (Boolean.TRUE.equals(retrySucceeded)) {
								return "OK_DELETED";
							}
							// Even if the second delete returns false, the hold is cancelled.
							return "OK_CANCELLED";
						})
						// Fail-safe to OK_CANCELLED: as we have tried to break the link and Polaris might just be being a bit slow.
						// This is being generous to Polaris: we may want to make this more strict in future.
						.onErrorResume(retryError -> {
							log.warn("Secondary delete failed for {}. Returning OK_CANCELLED.", requestId, retryError);
							return Mono.just("OK_CANCELLED");
						});
				}
				// Fallback if an error has fallen through somehow that we don't know about
				return Mono.error(error);
			});
	}


	@Override
	public @NonNull String getClientId() {
		// Uri "toString" behaviour will sometimes return the string provided at initialization.
		// While this is OK for general operation, we need to compare values here. Resolving a relative URI
		// will force the toString method to construct a new string representation, meaning it's more comparable.
		return qualifySystemIdentity(this.defaultBaseUrl.resolve("/").toString());
	}

	public R2dbcOperations getR2dbcOperations() {
		return r2dbcOperations;
	}
	
	@Override
	public boolean isSourceImportEnabled() {
		return isEnabled();
	}
	
	public BibsPagedGetParams mergeApiParameters(Optional<BibsPagedGetParams> parameters) {
		
		final int maxPageSize = 90;
		
		return parameters
			// Create builder from the existing params.
			.map( BibsPagedGetParams::toBuilder )
			
			// No current properties just set offset to 0
			.orElse(BibsPagedGetParams.builder()
					.lastId(0)) // Default 0
			
			// Ensure we add the constant parameters.
			.nrecs(Optional.ofNullable(polarisConfig.getPageSize())
					.map( pageSize -> {
						if (pageSize > maxPageSize) {
							log.info("Limiting POLARIS page size to {}", maxPageSize);
							return maxPageSize;
						}
						
						return pageSize;
					})
					.orElseGet(() -> {
						log.info("Defaulting page size to {}", maxPageSize);
						return maxPageSize;
					}))
			.build();
		
	}
	
  /**
   * N.B. This is now the main entry point for harvestV2
   */
	@Override
	public Mono<SourceRecordImportChunk> getChunk( Optional<JsonNode> checkpoint ) {
		try {

			// Use the inbuilt marshalling to convert into the BibParams.
			final Optional<ExtendedBibsPagedGetParams> optExtParams = checkpoint.isPresent() ? Optional.of( objectMapper.readValueFromTree(checkpoint.get(), ExtendedBibsPagedGetParams.class) ) : Optional.empty();
			final ExtendedBibsPagedGetParams extParams = optExtParams.isPresent() ? optExtParams.get() : new ExtendedBibsPagedGetParams();

			// Extract the bibs paged params needed for the HTTP request from the extended params we store against the checkpoint
			final Optional<BibsPagedGetParams> optParams = optExtParams.isPresent() ? Optional.of(optExtParams.get().toBibsPagedGetParams()) : Optional.empty();


				
				final BibsPagedGetParams apiParams = mergeApiParameters(optParams);
				final Instant now = Instant.now();

				if (extParams.getWalkStartedAt() == null) {
					extParams.setWalkStartedAt(now);
				}

				log.info("Polaris get bibs page from {} with params {}",lms.getName(),apiParams);

				return Mono.just( apiParams )

					// functioned out for different implementations
					.flatMap(params -> Mono.defer(() -> fetchBibs(params))
						.flatMap(this::refuseFailedPage)
						.retryWhen(failedHarvestPageRetry()))

          .doOnNext ( bibsPaged -> log.trace("bibsPaged {}",bibsPaged) )
					
					.flatMap( bibsPaged -> {

            if ( bibsPaged.get("PAPIErrorCode") != null ) // THIS CAN BE A POSITIVE VALUE AND NOT MEAN AN ERROR
              log.info("PAPIErrorCode: {}",bibsPaged.get("PAPIErrorCode").getValue());
						log.trace("Bibs paged {}", bibsPaged);


            if ( bibsPaged.get("ErrorMessage") != null )
              log.info("ErrorMessage: {}",bibsPaged.get("ErrorMessage").getValue());

						 int lastId = bibsPaged.get("LastID") != null ? bibsPaged.get("LastID").getIntValue() : 0;

						 return Mono.just( bibsPaged )
							// A malformed page must ERROR, never vanish. An empty Mono here ends the job run
							// without saving a checkpoint, which freezes lastId and startdatemodified forever
							// and can only be cleared by deleting the job_checkpoint row by hand. Erroring
							// aborts this run and retries on the next schedule with the checkpoint intact.
							.<JsonNode>handle( (itemPage, sink) -> {
								var entries = itemPage.get("GetBibsPagedRows");

								if (entries == null) {
									// Try the other property
									entries = itemPage.get("GetBibsByIDRows");
								}

								if (entries == null) {
									sink.error(new IllegalStateException(
										"Polaris response for %s contained neither [.GetBibsPagedRows] nor [.GetBibsByIDRows]"
											.formatted(lms.getCode())));
									return;
								}

								if (!entries.isArray()) {
									sink.error(new IllegalStateException(
										"Polaris [.GetBibsPagedRows] for %s was not an array".formatted(lms.getCode())));
									return;
								}

								sink.next(entries);
							})
							.cast( JsonArray.class )
							.flatMap( jsonArr -> {

								try {

									// if is_last_chunk we should set startdatemodified to the highest startdatemodified we have seen so far
									// so that in the next run we start with the most recently modified record.

									// If we don't do this, and the records go 1, 2, 3, 4, 5, 6 in the first pass, leaving next-id = 6
									// and the next page of data is 1,2,3,4,5,6.... 2,3,4,2,6 then the ingest will pick up at record 6 and skip
									// the edits for 2,3,4,4.. which will cause problems.

									// Completeness is decided by the cursor, never by the row count.
									//
									//  - Delta path: Synch_BibsUpdatedPagedGet returns only ids that exist, so a short
									//    id page genuinely means the end of the window. IdsReturned is set by mergeBibRows.
									//
									//  - Full harvest: Synch_BibsPagedGet pages an ID *window* and omits ids that do not
									//    exist ("If a bibliographic record requested does not exist, a row will not be
									//    returned"), so rows run short at the first gap - long before the end of the
									//    catalogue. Terminating on row count there strands every bib above that gap,
									//    because delta mode only ever surfaces records modified after the watermark.
									final int requestLastId = apiParams.getLastId() == null ? 0 : apiParams.getLastId();
									final var idsReturnedNode = bibsPaged.get("IdsReturned");

									final boolean isLastChunk;

									if ( idsReturnedNode != null ) {
										isLastChunk = idsReturnedNode.getIntValue() != apiParams.getNrecs();
									}
									else {
										// Correct whether a page is "the next N existing records" or an ID window: an
										// empty page means we ran off the end, and a cursor that fails to advance means
										// we are done - which also stops expand() spinning against the library's server.
										isLastChunk = jsonArr.size() == 0 || lastId <= requestLastId;
									}

									log.info("Got page of size {} from polaris (requested {}, lastid {} -> {}), therefore isLastChunk={}",
										jsonArr.size(), apiParams.getNrecs(), requestLastId, lastId, isLastChunk);
									
									final var builder = SourceRecordImportChunk.builder()
											.lastChunk( isLastChunk )
											.incremental(apiParams.getStartdatemodified() != null);

									jsonArr.values().forEach(rawJson -> {

										try {
											builder.dataEntry( SourceRecord.builder()
												.hostLmsId( lms.getId() )
												.lastFetched( now )
												.remoteId( rawJson.get("BibliographicRecordID").coerceStringValue() )
												.sourceRecordData( rawJson )
												.build());

											Instant modification_instant = convertMSJsonDate(rawJson.get("ModificationDate").getStringValue());

											if ( ( modification_instant != null ) &&
                           ( ( extParams.getHighestDateUpdatedSeen() == null ) ||
											       ( extParams.getHighestDateUpdatedSeen().isBefore(modification_instant) ) ) ) {
											  extParams.setHighestDateUpdatedSeen(modification_instant);
												log.debug("{} extParams.setHighestDateUpdatedSeen({})",lms.getCode(), modification_instant);
										  }

					  			} catch (Throwable t) {
											recordUnstagedBib(rawJson, t);
										}
								});

								if ( isLastChunk ) {
									// If this is the last chunk, set the highest updated date seen, null out our transient and set recno to 0;
									// The id walk is complete, so every record modified since the cursor has now been
									// visited and the highest date seen across the whole walk is safe to adopt.
									final Instant startDateModified = extParams.getStartdatemodified();
									final Instant highestSeen = extParams.getHighestDateUpdatedSeen();

									if ( highestSeen == null ) {
										// If we dont have a highest seen cursor then this will retrigger a full harvest
										// We only want to be triggering that when the job_checkpoint row for the host has been dropped
										log.warn("POLARIS_HARVEST_NO_DATES :: Host: {} startdatemodified: {} held - {} records fetched, none with a parseable ModificationDate",
											lms.getCode(), startDateModified, jsonArr.size());
									}
									else if ( startDateModified == null || highestSeen.isAfter(startDateModified) ) {

										if ( startDateModified != null
											&& Duration.between(startDateModified, highestSeen).compareTo(WATERMARK_LEAP_ALARM) > 0 ) {

											// ALARM ONLY - the cursor still moves below regardless. The harvest is expected to
											// crawl, so a jump this large means either a long DCB outage or a window we
											// failed to walk. Investigate before assuming records were skipped.
											log.warn("POLARIS_WATERMARK_LEAP :: Host: {} cursor moved {} -> {} on {} records, skipped records will not be harvested",
												lms.getCode(), startDateModified, highestSeen, jsonArr.size());
										}

										final Instant walkStartedAt = extParams.getWalkStartedAt();
										final Instant watermark = walkStartedAt != null && walkStartedAt.isBefore(highestSeen)
											? walkStartedAt
											: highestSeen;

										extParams.setStartdatemodified(
											watermark.minus(polarisConfig.getHarvestWatermarkOverlap()));
									}

									extParams.setWalkStartedAt(null);
									extParams.setLastId(Integer.valueOf(0));
                  extParams.setPagesInCurrentCheckpoint(Integer.valueOf(0));
                  extParams.setCheckpointDate(Instant.now());
                  extParams.setRecordsInLastPage(jsonArr.size());
                  extParams.setHostCode(lms.getCode());
								}
								else {
                  extParams.setPagesInCurrentCheckpoint(extParams.getPagesInCurrentCheckpoint() == null ? 1 : extParams.getPagesInCurrentCheckpoint().intValue() + 1 );
                  extParams.setCheckpointDate(Instant.now());
                  extParams.setRecordsInLastPage(jsonArr.size());
									extParams.setLastId(Integer.valueOf(lastId));
								}

								if (!isLastChunk) {
									return Mono.just(withCheckpoint(builder, extParams));
								}

								return readDeletions(extParams, now)
									.map(deleted -> {
										deleted.forEach(builder::dataEntry);
										return withCheckpoint(builder, extParams);
									});
								
							} catch (Exception e) {
								return Mono.error( e );
							}
						});
				});
		} catch (Exception e) {
			return Mono.error( e );
		}
	}

	// The checkpoint returned with the data is the one that fetches the next chunk
	private SourceRecordImportChunk withCheckpoint(SourceRecordImportChunk.SourceRecordImportChunkBuilder builder,
		ExtendedBibsPagedGetParams extParams) {

		try {
			final JsonNode newCheckpoint = objectMapper.writeValueToTree(extParams);
			log.info("Polaris checkpoint {} {} {}", lms.getCode(), extParams, newCheckpoint);

			return builder.checkpoint(newCheckpoint).build();
		}
		catch (IOException e) {
			throw new UncheckedIOException("Could not write the Polaris harvest checkpoint", e);
		}
	}

	// The PAPI walk never sees a deleted bib. When a walk ends, read the ids Polaris reports deleted
	// and emit a deleted row for each, keyed like the bib's own row, so ingest removes it. Bounded per
	// run; the cursor resumes where a capped run stopped. A failed read leaves the watermark alone.
	static final Duration FIRST_DELETIONS_WINDOW = Duration.ofDays(90);
	static final Duration DELETIONS_INTERVAL = Duration.ofMinutes(30);
	private static final int DELETIONS_PAGE_SIZE = 100;
	private static final int DELETIONS_PAGES_PER_RUN = 20;

	private Mono<List<SourceRecord>> readDeletions(ExtendedBibsPagedGetParams extParams, Instant now) {
		final Instant since = extParams.getDeletedSince() != null
			? extParams.getDeletedSince()
			: now.minus(FIRST_DELETIONS_WINDOW);
		final int startId = extParams.getDeletedLastId() == null ? 0 : extParams.getDeletedLastId();

		// Read again once the watermark is this old, not on every two-minute run
		if (startId == 0 && extParams.getDeletedSince() != null && since.isAfter(now.minus(DELETIONS_INTERVAL))) {
			return Mono.just(List.of());
		}

		if (startId == 0 && extParams.getDeletionsFailedAt() != null
			&& extParams.getDeletionsFailedAt().isAfter(now.minus(DELETIONS_INTERVAL))) {
			return Mono.just(List.of());
		}

		final String sinceParam = since.truncatedTo(ChronoUnit.MILLIS).toString();

		return deletedBibPage(sinceParam, startId)
			.expand(ids -> ids.size() < DELETIONS_PAGE_SIZE
				? Mono.empty()
				: deletedBibPage(sinceParam, ids.get(ids.size() - 1)))
			.take(DELETIONS_PAGES_PER_RUN)
			.collectList()
			.map(pages -> {
				final List<Integer> deletedIds = pages.stream().flatMap(List::stream).toList();
				final boolean capped = pages.size() == DELETIONS_PAGES_PER_RUN
					&& pages.get(pages.size() - 1).size() == DELETIONS_PAGE_SIZE;

				if (capped) {
					extParams.setDeletedSince(since);
					extParams.setDeletedLastId(deletedIds.get(deletedIds.size() - 1));
				}
				else {
					extParams.setDeletedSince(now.minus(polarisConfig.getHarvestWatermarkOverlap()));
					extParams.setDeletedLastId(0);
				}

				log.info("POLARIS_HARVEST_DELETIONS :: Host: {} {} bib(s) deleted since {}{}", lms.getCode(),
					deletedIds.size(), sinceParam, capped ? ", more to read next run" : "");

				extParams.setDeletionsFailedAt(null);

				return deletedIds.stream().map(id -> deletedBibRow(id, now)).toList();
			})
			.onErrorResume(error -> {
				log.warn("POLARIS_HARVEST_DELETIONS :: Host: {} could not read deleted bibs since {}; will retry in {}",
					lms.getCode(), sinceParam, DELETIONS_INTERVAL, error);
				extParams.setDeletionsFailedAt(now);
				return Mono.just(List.of());
			});
	}

	private Mono<List<Integer>> deletedBibPage(String since, int lastId) {
		return Mono.from(PAPIService.synch_GetDeletedBibsPaged(since, DELETIONS_PAGE_SIZE, lastId))
			.map(result -> Optional.ofNullable(result.getBibIDListRows()).orElseGet(List::of).stream()
				.map(PAPIClient.BibIDListRow::getBibliographicRecordID)
				.filter(Objects::nonNull)
				.toList());
	}

	private SourceRecord deletedBibRow(Integer bibId, Instant now) {
		return SourceRecord.builder()
			.hostLmsId(lms.getId())
			.lastFetched(now)
			.remoteId(String.valueOf(bibId))
			.sourceRecordData(JsonNode.createObjectNode(Map.of(
				"BibliographicRecordID", JsonNode.createNumberNode(bibId),
				"IsDisplayInPAC", JsonNode.createBooleanNode(false),
				"DCBDeleted", JsonNode.createBooleanNode(true))))
			.build();
	}

	// A negative PAPIErrorCode is a failure, whatever rows the page carries
	private Mono<JsonNode> refuseFailedPage(JsonNode page) {
		final var code = page.get("PAPIErrorCode");

		if (code == null || !code.isNumber() || code.getIntValue() >= 0) {
			return Mono.just(page);
		}

		final var message = page.get("ErrorMessage");

		return Mono.error(new FailedHarvestPageException(lms.getCode(), code.getIntValue(),
			message == null || message.isNull() ? null : message.coerceStringValue()));
	}

	static class FailedHarvestPageException extends IllegalStateException {
		FailedHarvestPageException(String hostLmsCode, int papiErrorCode, String errorMessage) {
			super("Polaris failed a harvest page for %s: PAPIErrorCode %d, %s"
				.formatted(hostLmsCode, papiErrorCode, errorMessage));
		}
	}

	private Mono<JsonNode> fetchBibs(BibsPagedGetParams params) {
		return synch_GetUpdatedBibsThenFetchBibs(params);
	}


	public Mono<JsonNode> synch_GetUpdatedBibsThenFetchBibs(BibsPagedGetParams params) {

		// A null cursor means we have nothing to resume from, so this is the initial load
		if (params.getStartdatemodified() == null) {
			return Mono.from(PAPIService.synch_BibsPagedGetRaw(params));
		}

		// We've transitioned to fetching updated bibs

		final String dateStr = params.getStartdatemodified()
			.truncatedTo(ChronoUnit.MILLIS)
			.toString();

		// Synch_BibsUpdatedPagedGet pages by BIB ID, so lastid is the continuation cursor within a single date window.
		final int lastId = params.getLastId() == null ? 0 : params.getLastId();

		final int nrecs = params.getNrecs();

		log.info("get updated bibs : {} lastid={} since={} nrecs={}", lms.getCode(), lastId, dateStr, nrecs);

		return Mono.from(PAPIService.synch_GetUpdatedBibsPaged(dateStr, nrecs, lastId))
			.flatMap(response -> {

				final var ids = Optional.ofNullable(response.getBibIDListRows())
					.orElseGet(List::of)
					.stream()
					.map(PAPIClient.BibIDListRow::getBibliographicRecordID)
					.filter(Objects::nonNull)
					.toList();

				if (ids.isEmpty()) {
					// A well formed empty page, NOT a null node. getChunk must always emit a chunk so that
					// the checkpoint gets written - otherwise lastId stays pinned at the previous page and
					// the harvest is wedged permanently. An empty page drives isLastChunk, which resets
					// lastId to 0 and rolls startdatemodified forward, so the harvest self heals.
					return Mono.just(emptyBibPage(lastId));
				}

				/*
					RESTRICTION:
					No more than 50 bibliographic records may be requested at a time. Bibliographic record IDs must be numeric.
					If a bibliographic record requested does not exist, a row will not be returned.
					https://documentation.iii.com/polaris/PAPI/7.4/PAPIService/Synch_BibsByIDGet.htm#papiservicesynchdiscovery_454418000_1271378

					Changed this so that we're no longer truncating the ids that have been fetched, which caused a bunch to be missed
				*/
				return Flux.fromIterable(ids)
					.buffer(BIBS_BY_ID_LIMIT)
					.concatMap(batch -> Mono.from(PAPIService.synch_BibsByIDGetRaw(
						batch.stream()
							.map(String::valueOf)
							.collect(Collectors.joining(",")))))
					.collectList()
					.map(responses -> mergeBibRows(responses, ids));
			});
	}

	// Flatten the batched bibs we fetched and append the metadata getChunk needs (LastID, IdsReturned,
	// GetBibsPagedRows). Row count is not a completeness signal: Synch_BibsByIDGet omits bibs that no
	// longer exist, so the requested id count is the only honest measure of how much of the window we
	// consumed.
	private JsonNode mergeBibRows(List<JsonNode> responses, List<Integer> requestedIds) {

		final List<JsonNode> rows = new ArrayList<>();

		for (JsonNode response : responses) {
			var arr = response.get("GetBibsByIDRows");
			if (arr == null) arr = response.get("GetBibsPagedRows");
			if (arr != null && arr.isArray()) arr.values().forEach(rows::add);
		}

		// The only signal DCB ever receives that a bib was deleted, .deleted(false) is hardcoded in initIngestRecordBuilder
		if (rows.size() < requestedIds.size()) {
			log.warn("{} Synch_BibsByIDGet returned {} rows for {} ids - {} bibs no longer exist",
				lms.getCode(), rows.size(), requestedIds.size(), requestedIds.size() - rows.size());
		}

		// max(), not the last element. expand() has no iteration ceiling, so a cursor that can move
		// backwards is an unbounded request loop against a library's PAPI server.
		final int nextCursor = requestedIds.stream()
			.mapToInt(Integer::intValue)
			.max()
			.orElse(0);

		return JsonNode.createObjectNode(Map.of(
			"GetBibsPagedRows", JsonNode.createArrayNode(rows),
			"LastID",           JsonNode.createNumberNode(nextCursor),
			"IdsReturned",      JsonNode.createNumberNode(requestedIds.size())));
	}

	/**
	 * A Polaris harvest that has stopped writing checkpoints is almost always stuck behind an id
	 * cursor that no longer matches anything in its date window. Rewinding the cursor re-walks that
	 * window, which is idempotent, and deliberately does NOT clear startdatemodified - that would
	 * trigger a full catalogue harvest off the back of what may be a false positive.
	 */
	@Override
	public Optional<JsonNode> nudgeStalledCheckpoint(JsonNode checkpoint, Duration stallThreshold) {
		try {
			final var params = objectMapper.readValueFromTree(checkpoint, ExtendedBibsPagedGetParams.class);

			final Instant checkpointDate = params.getCheckpointDate();

			// Pre-MR-1 checkpoints predate this field. Nothing to measure against, so leave it alone
			// and let the next successful chunk stamp one.
			if ( checkpointDate == null ) return Optional.empty();

			if ( Duration.between(checkpointDate, Instant.now()).compareTo(stallThreshold) < 0 ) {
				return Optional.empty();
			}

			if ( params.getLastId() == null || params.getLastId() == 0 ) {
				// Already at the start of the window, so no cursor rewind can help. Something else is
				// wrong - a failing upstream call, or a source with genuinely nothing to do.
				log.error("POLARIS_CHECKPOINT_STALLED :: Host: {} has not progressed since {} and the id "
					+ "cursor is already 0, a nudge cannot help - investigate", lms.getCode(), checkpointDate);
				return Optional.empty();
			}

			log.warn("POLARIS_CHECKPOINT_NUDGE :: Host: {} has not progressed since {}, resetting lastId {} "
				+ "-> 0. Window {} is retained, so this re-walks it rather than starting a full harvest",
				lms.getCode(), checkpointDate, params.getLastId(), params.getStartdatemodified());

			params.setLastId(Integer.valueOf(0));
			params.setCheckpointDate(Instant.now());

			return Optional.of(objectMapper.writeValueToTree(params));
		}
		catch (IOException e) {
			log.error("Could not read Polaris checkpoint for {} while checking for a stall",
				lms.getCode(), e);
			return Optional.empty();
		}
	}

	/**
	 * Re-fetch bibs that Polaris holds but DCB does not.
	 *
	 * Unwedging a harvest does not recover records it previously skipped: delta mode only ever
	 * surfaces records modified after the watermark, and skipped records are older than it. The only
	 * alternatives are a full re-harvest (checkpoint reset) or this sweep, which fetches the gaps and
	 * nothing else. Ids that never existed simply return no row, which is harmless.
	 *
	 * Membership is a BitSet over the bib id space rather than a Set of ids - bounded at one bit per
	 * bib (~125KB for a million record catalogue) instead of millions of boxed objects.
	 */
	public Flux<SourceRecord> findMissingRecords(Publisher<String> knownRemoteIds) {

		return PAPIService.synch_BibsMaxIDGet()
			.flatMapMany(maxBibId -> Flux.from(knownRemoteIds)
				// reduceWith, not reduce: the accumulator must be created per subscription, never
				// captured from enclosing scope and re-used across them.
				.reduceWith(() -> new BitSet(maxBibId + 1), (held, remoteId) -> {
					try {
						final int id = Integer.parseInt(remoteId.trim());
						if (id > 0 && id <= maxBibId) held.set(id);
					}
					catch (NumberFormatException e) {
						log.warn("{} non numeric source record remote id [{}], ignored by reconciliation",
							lms.getCode(), remoteId);
					}
					return held;
				})
				.flatMapMany(held -> {
					final int missing = maxBibId - held.cardinality();

					log.info("POLARIS_RECONCILE :: Host: {} maxBibId {}, DCB holds {}, {} ids to probe",
						lms.getCode(), maxBibId, held.cardinality(), missing);

					if ( missing > maxBibId / 2 ) {
						// Be honest about the economics: the sweep costs one request per 50 gaps, a full
						// harvest costs one per nrecs rows. Sparse damage favours the sweep, wide damage
						// does not.
						log.warn("POLARIS_RECONCILE_WIDE :: Host: {} is missing {} of {} bibs. Resetting the "
							+ "checkpoint for a full re-harvest will cost fewer requests than this sweep ({} vs {})",
							lms.getCode(), missing, maxBibId, maxBibId / 90, missing / BIBS_BY_ID_LIMIT);
					}

					final Instant fetchedAt = Instant.now();

					// Lazily generated, so the gap list is never materialised. concatMap keeps this
					// strictly sequential - a reconciliation sweep must not stampede a library server.
					return Flux.range(1, maxBibId)
						.filter(id -> !held.get(id))
						.buffer(BIBS_BY_ID_LIMIT)
						.concatMap(batch -> fetchBibBatch(batch, fetchedAt));
				}));
	}

	private Flux<SourceRecord> fetchBibBatch(List<Integer> bibIds, Instant fetchedAt) {

		final var idParam = bibIds.stream()
			.map(String::valueOf)
			.collect(Collectors.joining(","));

		return Mono.from(PAPIService.synch_BibsByIDGetRaw(idParam))
			.flatMapMany(response -> {
				var rows = response.get("GetBibsByIDRows");
				if (rows == null) rows = response.get("GetBibsPagedRows");

				if (rows == null || !rows.isArray()) {
					return Flux.empty();
				}

				final List<SourceRecord> records = new ArrayList<>();
				rows.values().forEach(rawJson -> {
					try {
						records.add(SourceRecord.builder()
							.hostLmsId(lms.getId())
							.lastFetched(fetchedAt)
							.remoteId(rawJson.get("BibliographicRecordID").coerceStringValue())
							.sourceRecordData(rawJson)
							.build());
					}
					catch (Throwable t) {
						log.error("Error creating SourceRecord from reconciliation JSON", t);
					}
				});

				return Flux.fromIterable(records);
			});
	}

	// The shape getChunk expects when a delta window has no further updates. Emitting this rather than
	// a null node is what allows a wedged harvest to recover without an operator deleting the checkpoint.
	private JsonNode emptyBibPage(int lastId) {
		return JsonNode.createObjectNode(Map.of(
			"GetBibsPagedRows", JsonNode.createArrayNode(List.of()),
			"LastID",           JsonNode.createNumberNode(lastId),
			"IdsReturned",      JsonNode.createNumberNode(0)));
	}

	private Instant convertMSJsonDate(String msDate) {
		return PolarisDates.parseMsJsonDate(msDate);
	}

	@Override
	public BibsPagedRow convertSourceToInternalType(SourceRecord source) {
		return conversionService.convertRequired(source.getSourceRecordData(), BibsPagedRow.class);
	}

	static String getNoteForStaff(String supplierAgencyCode, String supplierHostLmsCode) {
		return "Supplier Agency Code: " + supplierAgencyCode
			+ ", \nSupplier Hostlms Code: " + supplierHostLmsCode;
	}

	@Override
	public Mono<Void> preventRenewalOnLoan(PreventRenewalCommand prc) {
		log.info("Polaris prevent renewal {}", prc);

		final var itemId = prc.getItemId();

		// Both halves of this are item specific: the workflow has to send the current status back
		// unchanged, and the blocking note has to be posted to the organisation that owns the item.
		return ApplicationServices.itemrecords(itemId, FALSE)
			.flatMap(item -> applyRenewalPrevention(itemId, item));
	}

	// DCB-2175
	@Override
	public boolean canSeeVirtualItemsByBarcode() {
		return true;
	}

	/**
	 * Polaris sends a copy checked in at any branch straight on to a hold it can fill, so a lent copy coming
	 * home to a title with a queue reads in transit, or held, and never available. Checking the copy out to the
	 * virtual patron filled DCB's own hold, which Polaris then no longer finds. So a routed copy whose hold is
	 * gone has been checked in; one whose hold remains was never checked out, and is still on its outbound trip.
	 * A copy its library has withdrawn, sent for repair or otherwise taken out of circulation is back in its
	 * library's hands, whatever it reads next.
	 */
	@Override
	public boolean showsCheckInAtSupplier(SupplierRequest supplierRequest) {
		final var itemStatus = getValueOrNull(supplierRequest, SupplierRequest::getLocalItemStatus);

		return HostLmsClient.super.showsCheckInAtSupplier(supplierRequest)
			|| PolarisItem.isHeldByTheOwningLibrary(itemStatus)
			|| (itemStatus != null && ROUTED_ON_CHECK_IN.contains(itemStatus)
				&& HostLmsRequest.HOLD_MISSING.equals(getValueOrNull(supplierRequest, SupplierRequest::getLocalStatus)));
	}

	public Mono<HostLmsItem> getItemByBarcode(String barcode) {
		log.debug("Fetching Polaris item by barcode: {}", barcode);

		return ApplicationServices.getItem(barcode, true)
			.doOnSuccess(itemRecordFull -> log.debug("Got item: {}", itemRecordFull))
			.flatMap(this::collectItemStatusName)
			.map(itemRecord -> {
				final var hostLmsStatus = mapItemStatus(POLARIS_TO_HOST_LMS, itemRecord.getItemStatusName());

				final var renewalCount = Optional.of(itemRecord)
					.map(ItemRecordFull::getCirculationData)
					.map(CirculationData::getRenewalCount)
					.orElse(0);

				final var bibInfo = itemRecord.getBibInfo();
				final var isAtRenewalLimit = bibInfo != null
					&& Objects.equals(bibInfo.getRenewals(), bibInfo.getRenewalLimit());
				// Set based on material type in Polaris. We need to first understand if we are at the renewal limit, and then understand if we are not renewable for another reason
				// e.g. are we at the renewal limit, and can we even renew this item at all? (regardless of limit)
				final var isItemRenewable = bibInfo != null && Boolean.TRUE.equals(bibInfo.getCanItemBeRenewed());
				final String bibId = bibInfo != null && bibInfo.getBibliographicRecordID() != null
					? String.valueOf(bibInfo.getBibliographicRecordID())
					: null;
				return HostLmsItem.builder()
					.localId(String.valueOf(itemRecord.getItemRecordID()))
					.status(hostLmsStatus)
					.rawStatus(itemRecord.getItemStatusName())
					// CH: Note that itemStatusName no longer appears to exist in Polaris API responses. No sign in docs of when this changed.
					// As such we will need to re-work the above.
					.barcode(itemRecord.getBarcode())
					.renewalCount(renewalCount)
					.bibId(bibId)
					// If the item is renewable at the top level AND we're not at the renewal limit
					.renewable(isItemRenewable && !isAtRenewalLimit) // Seems to be false until the item is checked out.
					.build();
			})
			// No item for the barcode is empty, as every other adapter answers: a substituted MISSING
			// item read as "not available" to a walk-up and hid the 404 from the item lookup route
			.flatMap( this::enrichWithCombinedNumberOfHoldsOnItem );
}


	/**
	 * The renewal limit is what actually stops the renewal; the blocking note tells staff why.
	 * The note is only placed once Polaris has confirmed the limit, so the note can never claim
	 * something the item record does not say.
	 */
	private Mono<Void> applyRenewalPrevention(String itemId, ItemRecordFull item) {
		// Virtual items are assigned to the ILL location, which is the fallback when Polaris
		// reports no branch for the item at all
		final var branchId = item.getAssignedBranchID() != null
			? item.getAssignedBranchID()
			: polarisConfig.getIllLocationId();

		return ApplicationServices.updateItemRenewalLimit(itemId, NO_RENEWALS, item.getItemStatusID())
			// Only the limit failing warrants the warning note; re-raising skips the note below
			.onErrorResume(error -> warnStaffRenewalNotPrevented(itemId, branchId, error))
			.then(ApplicationServices.placeItemBlock(itemId, CREATE_NEW_BLOCKING_NOTE,
				RENEWAL_PREVENTED_NOTE, branchId));
	}

	/**
	 * DCB could not stop the renewal itself, so the only remaining protection is telling staff.
	 * The note is best effort - the workflow needs to see the original failure either way, so that
	 * the request is audited and marked as not renewable.
	 */
	private Mono<Void> warnStaffRenewalNotPrevented(String itemId, Integer branchId, Throwable cause) {
		return ApplicationServices.placeItemBlock(itemId, CREATE_NEW_BLOCKING_NOTE,
				RENEWAL_NOT_PREVENTED_NOTE, branchId)
			.onErrorResume(noteError -> {
				log.error("Could not place a do not renew note on item {} at branch {}",
					itemId, branchId, noteError);

				return Mono.empty();
			})
			.then(Mono.<Void>error(cause));
	}

	/**
	 * DCB reaches Polaris with two credentials: the staff login behind Application Services, and
	 * the PAPI access id and key. Each is checked, and PAPI reports its release.
	 */
	public Mono<PingResponse> ping() {
		final var start = Instant.now();
		final var unknownVersion = getHostSystemType() + " (version unknown)";

		return Mono.defer(() -> {
				// A cached token would pass without the staff password being checked at all
				tokenCache.invalidate(getHostLmsCode());

				return checkCredential("the Application Services staff login", ApplicationServices.test());
			})
			// The PAPI signature includes the date, so Polaris's clock is worth knowing
			.map(ClockSkew::facts)
			.defaultIfEmpty(Map.of())
			.flatMap(facts -> checkCredential("the PAPI access key", PAPIService.validateApiKey())
				.then(PAPIService.apiVersion()
					.mapNotNull(PAPIClient.ApiResult::getVersion)
					.map(version -> getHostSystemType() + " PAPI " + version)
					.defaultIfEmpty(unknownVersion)
					.onErrorReturn(unknownVersion))
				.map(version -> PingResponse.ok(getHostLmsCode(), version,
					Duration.between(start, Instant.now()), facts)))
			.onErrorResume(error -> Mono.just(PingResponse.error(getHostLmsCode(), unknownVersion,
				error.getMessage(), error, Duration.between(start, Instant.now()))));
	}

	// For PolarisAuthTokenCachingTests: ping() logs in afresh, so it cannot show the cache at work
	ApplicationServicesClient applicationServices() {
		return ApplicationServices;
	}

	private static <T> Mono<T> checkCredential(String credential, Mono<T> check) {
		return check
			.onErrorMap(error -> new IllegalStateException(
				"Polaris did not accept " + credential + ": " + describeFailure(error), error));
	}

	// The status separates a refused credential (401/403) from Polaris failing (5xx). Never the
	// body: Polaris's error page can echo the request's Authorization header into it
	private static String describeFailure(Throwable error) {
		if (error instanceof ThrowableProblem problem) {
			final var parameters = problem.getParameters();

			if (parameters.get("responseStatusCode") instanceof Integer status) {
				return "HTTP " + status;
			}
			// The staff login fails inside the request it authenticates, so its status is the cause's
			if (parameters.get("causeResponseStatusCode") instanceof Integer status) {
				return "HTTP " + status;
			}
		}

		return error.getClass().getSimpleName();
	}

  public String getHostSystemType() {
    return "POLARIS";
  }

  public String getHostSystemVersion() {
    return "v1";
  }

	/**
	 * Branches, patron codes and material types: three list calls. Triggered by an implementer
	 * from the tools API, never on a request path.
	 */
	@Override
	public Mono<ConfigurationReport> checkConfiguration() {
		return Mono.zip(
				emptyWhenUnreadable(MappingVocabulary.LOCATION),
				emptyWhenUnreadable(MappingVocabulary.ITEM_TYPE),
				emptyWhenUnreadable(MappingVocabulary.PATRON_TYPE))
			.map(answers -> new ConfigurationReport(getHostLmsCode(),
				ConfigurationReport.Status.CHECKED, null,
				List.of(
					ConfigurationReport.check("logon-branch-id",
						configuredOrNull(polarisConfig::getLogonBranchId), answers.getT1(), "Polaris"),
					ConfigurationReport.check("item.ill-location-id",
						configuredOrNull(polarisConfig::getIllLocationId), answers.getT1(), "Polaris")),
				List.of(
					ConfigurationReport.vocabulary("Branches", answers.getT1(), "Polaris"),
					ConfigurationReport.vocabulary("Material types", answers.getT2(), "Polaris"),
					ConfigurationReport.vocabulary("Patron codes", answers.getT3(), "Polaris"))));
	}

	@Override
	public Mono<List<ConfigurationReport.Entry>> fetchVocabulary(MappingVocabulary vocabulary) {
		return switch (vocabulary) {
			// An item's DCB location is its branch LocationID (PolarisItemMapper.getLocation)
			case LOCATION -> PAPIService.listBranches()
				.map(result -> Optional.ofNullable(result.getOrganizationsGetRows()).orElse(List.of()).stream()
					.filter(row -> row.getOrganizationID() != null)
					.map(row -> new ConfigurationReport.Entry(row.getOrganizationID().toString(),
						row.getDisplayName() != null ? row.getDisplayName() : row.getName()))
					.toList());
			case ITEM_TYPE -> ApplicationServices.listMaterialTypes()
				.map(types -> types.stream()
					.filter(type -> type.getMaterialTypeID() != null)
					.map(type -> new ConfigurationReport.Entry(type.getMaterialTypeID().toString(),
						type.getDescription()))
					.toList());
			case PATRON_TYPE -> PAPIService.listPatronCodes()
				.map(result -> Optional.ofNullable(result.getPatronCodesRows()).orElse(List.of()).stream()
					.filter(row -> row.getPatronCodeID() != null)
					.map(row -> new ConfigurationReport.Entry(row.getPatronCodeID().toString(),
						row.getDescription()))
					.toList());
		};
	}

	private Mono<List<ConfigurationReport.Entry>> emptyWhenUnreadable(MappingVocabulary vocabulary) {
		return fetchVocabulary(vocabulary)
			.onErrorResume(error -> {
				log.warn("Could not read {} from Polaris at {}", vocabulary, getHostLmsCode(), error);

				return Mono.just(List.of());
			});
	}

	// The typed accessors throw on a missing required setting; a report names it instead
	private static String configuredOrNull(Supplier<Integer> setting) {
		try {
			return String.valueOf(setting.get());
		}
		catch (PolarisConfigurationException missing) {
			return null;
		}
	}

  public String getHostLmsCode() {
    String result = lms.getCode();
    if ( result == null ) {
      log.warn("getCode from hostLms returned NULL : {}",lms);
    }
    return result;
  }

}
