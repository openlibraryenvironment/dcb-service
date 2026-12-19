package org.olf.dcb.core.interaction.sierra;

import jakarta.inject.Inject;
import org.olf.dcb.core.interaction.InteractionWaits;
import org.olf.dcb.core.interaction.UnansweredCalls;
import org.olf.dcb.rules.RulesetNames;
import org.olf.dcb.core.interaction.VirtualPatronEmail;

import static io.micronaut.core.util.StringUtils.isEmpty;
import static java.lang.Boolean.FALSE;
import static java.lang.Boolean.TRUE;
import static java.lang.Integer.parseInt;
import static java.util.Calendar.YEAR;
import static java.util.Objects.nonNull;
import static org.olf.dcb.core.Constants.UUIDs.NAMESPACE_DCB;
import static org.olf.dcb.core.interaction.HostLmsClient.CanonicalItemState.AVAILABLE;
import static org.olf.dcb.core.interaction.HostLmsItem.ITEM_LOANED;
import static org.olf.dcb.core.interaction.HostLmsPropertyDefinition.booleanPropertyDefinition;
import static org.olf.dcb.core.interaction.HostLmsPropertyDefinition.integerPropertyDefinition;
import static org.olf.dcb.core.interaction.HostLmsPropertyDefinition.stringPropertyDefinition;
import static org.olf.dcb.core.interaction.HostLmsPropertyDefinition.urlPropertyDefinition;
import static org.olf.dcb.core.model.FunctionalSettingType.VIRTUAL_PATRON_NAMES_VISIBLE;
import static org.olf.dcb.utils.DCBStringUtilities.deRestify;
import static org.olf.dcb.utils.PropertyAccessUtils.getValue;
import static org.olf.dcb.utils.PropertyAccessUtils.getValueOrNull;
import static services.k_int.interaction.sierra.QueryEntry.buildPatronQuery;
import static services.k_int.interaction.sierra.items.SierraItem.SIERRA_ITEM_FIELDS;
import static services.k_int.utils.MapUtils.getAsOptionalString;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.text.SimpleDateFormat;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Calendar;
import java.util.Collections;
import java.util.Date;
import java.util.HashMap;
import java.util.Set;
import java.util.TreeSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.TimeZone;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Supplier;
import java.util.function.ToIntFunction;

import org.marc4j.marc.Record;
import org.olf.dcb.configuration.BranchRecord;
import org.olf.dcb.configuration.ConfigurationRecord;
import org.olf.dcb.configuration.LocationRecord;
import org.olf.dcb.configuration.PickupLocationRecord;
import org.olf.dcb.configuration.RefdataRecord;
import org.olf.dcb.core.ConsortiumService;
import org.olf.dcb.core.HostLmsService;
import org.olf.dcb.core.ProcessStateService;
import org.olf.dcb.core.events.RulesetCacheInvalidator;
import org.olf.dcb.core.interaction.*;
import org.olf.dcb.core.interaction.HostLmsPropertyDefinition.IntegerHostLmsPropertyDefinition;
import org.olf.dcb.core.interaction.shared.MissingParameterException;
import org.olf.dcb.core.interaction.shared.NumericPatronTypeMapper;
import org.olf.dcb.core.interaction.shared.PublisherState;
import org.olf.dcb.core.model.Alarm;
import org.olf.dcb.core.model.BibRecord;
import org.olf.dcb.core.model.DataHostLms;
import org.olf.dcb.core.model.HostLms;
import org.olf.dcb.core.model.Item;
import org.olf.dcb.core.model.Location;
import org.olf.dcb.core.model.ReferenceValueMapping;
import org.olf.dcb.core.svc.AlarmsService;
import org.olf.dcb.core.svc.ReferenceValueMappingService;
import org.olf.dcb.dataimport.job.SourceRecordDataSource;
import org.olf.dcb.dataimport.job.SourceRecordImportChunk;
import org.olf.dcb.dataimport.job.model.SourceRecord;
import org.olf.dcb.ingest.marc.MarcIngestSource;
import org.olf.dcb.ingest.model.IngestRecord;
import org.olf.dcb.ingest.model.IngestRecord.IngestRecordBuilder;
import org.olf.dcb.ingest.model.RawSource;
import org.olf.dcb.rules.AnnotatedObject;
import org.olf.dcb.rules.ObjectRulesService;
import org.olf.dcb.rules.ObjectRuleset;
import org.olf.dcb.storage.RawSourceRepository;
import org.olf.dcb.tracking.model.LenderTrackingEvent;
import org.olf.dcb.tracking.model.PatronTrackingEvent;
import org.olf.dcb.tracking.model.PickupTrackingEvent;
import org.olf.dcb.tracking.model.TrackingRecord;
import org.reactivestreams.Publisher;
import org.zalando.problem.Problem;

import io.micronaut.context.annotation.Parameter;
import io.micronaut.context.annotation.Prototype;
import io.micronaut.core.annotation.NonNull;
import io.micronaut.core.annotation.Nullable;
import io.micronaut.core.convert.ConversionService;
import io.micronaut.core.util.StringUtils;
import io.micronaut.data.r2dbc.operations.R2dbcOperations;
import io.micronaut.json.tree.JsonArray;
import io.micronaut.json.tree.JsonNode;
import io.micronaut.serde.ObjectMapper;
import jakarta.validation.constraints.NotNull;
import lombok.extern.slf4j.Slf4j;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import reactor.function.TupleUtils;
import reactor.util.function.Tuples;
import reactor.util.retry.Retry;
import services.k_int.interaction.sierra.*;
import services.k_int.interaction.sierra.bibs.BibHoldCount;
import services.k_int.interaction.sierra.bibs.BibParams;
import services.k_int.interaction.sierra.bibs.BibParams.BibParamsBuilder;
import services.k_int.interaction.sierra.bibs.BibPatch;
import services.k_int.interaction.sierra.bibs.BibResult;
import services.k_int.interaction.sierra.bibs.BibResultSet;
import services.k_int.interaction.sierra.configuration.BranchInfo;
import services.k_int.interaction.sierra.configuration.BranchResultSet;
import services.k_int.interaction.sierra.configuration.PickupLocationInfo;
import services.k_int.interaction.sierra.holds.SierraPatronHold;
import services.k_int.interaction.sierra.holds.SierraPatronHoldResultSet;
import services.k_int.interaction.sierra.items.ResultSet;
import services.k_int.interaction.sierra.items.SierraItem;
import services.k_int.interaction.sierra.items.Status;
import services.k_int.interaction.sierra.patrons.ItemPatch;
import services.k_int.interaction.sierra.patrons.PatronHoldPost;
import services.k_int.interaction.sierra.patrons.PatronPatch;
import services.k_int.interaction.sierra.patrons.PatronValidation;
import services.k_int.interaction.sierra.patrons.SierraPatronRecord;
import services.k_int.micronaut.PublisherTransformationService;
import services.k_int.utils.UUIDUtils;


/**
 * See: <a href="https://sandbox.iii.com/iii/sierra-api/swagger/index.html">Sierra API Documentation</a>
 */
@Prototype
@Slf4j
public class SierraLmsClient implements HostLmsClient, MarcIngestSource<BibResult>, SourceRecordDataSource {
	private static final IntegerHostLmsPropertyDefinition GET_HOLDS_RETRY_ATTEMPTS_PROPERTY = integerPropertyDefinition(
		"get-holds-retry-attempts", "Number of retry attempts when getting holds for a patron", FALSE);

	private static final IntegerHostLmsPropertyDefinition GET_PLACE_HOLD_DELAY_PROPERTY = integerPropertyDefinition(
		"place-hold-delay", "Number of seconds to wait before placing a hold for a patron", FALSE);

	private static final IntegerHostLmsPropertyDefinition GET_FETCHING_HOLD_DELAY_PROPERTY = integerPropertyDefinition(
		"get-hold-delay", "Number of seconds to wait before getting a hold for a patron", FALSE);

	private static final IntegerHostLmsPropertyDefinition PAGE_SIZE_PROPERTY = integerPropertyDefinition(
		"page-size", "How many items to retrieve in each page", FALSE);

	private static final HostLmsPropertyDefinition VIRTUAL_PATRON_PIN = stringPropertyDefinition(
		"virtual-patron-pin", "Virtual patrons pin to use", FALSE);

	private static final HostLmsPropertyDefinition VIRTUAL_PATRON_EMAIL = stringPropertyDefinition(
		VirtualPatronEmail.SETTING, "Consortium mailbox for virtual patrons' notices", FALSE);

	private static final HostLmsPropertyDefinition PATRON_SEARCH_TAG = stringPropertyDefinition(
		"patron-search-tag", "VarFieldTag to search for patron by", FALSE);

	public static final String RENEWAL_BLOCKING_HOLDS = RenewalBlockingHolds.KEY;
	public static final String ITEM_HOLDS = RenewalBlockingHolds.ITEM;
	public static final String TITLE_HOLDS = RenewalBlockingHolds.TITLE;
	public static final List<String> RENEWAL_BLOCKING_HOLDS_VALUES = RenewalBlockingHolds.VALUES;

	private static final HostLmsPropertyDefinition RENEWAL_BLOCKING_HOLDS_PROPERTY = stringPropertyDefinition(
		RENEWAL_BLOCKING_HOLDS, "Holds at this library that stop a consortial borrower renewing its copy: "
			+ "item (the default); title, which adds every title hold to the copy's; title-unfilled, which adds only "
			+ "the title holds this library's free copies on the shelf cannot fill; or title-per-copy, which adds only "
			+ "the title holds beyond " + RenewalBlockingHolds.PER_COPY_KEY + " for each copy this library has", FALSE);

	private static final IntegerHostLmsPropertyDefinition RENEWAL_BLOCKING_TITLE_HOLDS_PER_COPY_PROPERTY =
		integerPropertyDefinition(RenewalBlockingHolds.PER_COPY_KEY, "With title-per-copy: how many title holds "
			+ "each copy takes, from " + RenewalBlockingHolds.MIN_PER_COPY + " to " + RenewalBlockingHolds.MAX_PER_COPY
			+ ", before the next one stops a renewal. Only copies whose status is in "
			+ RenewalBlockingHolds.COPY_STATUSES_KEY + " are counted", FALSE);

	// Sierra's standard codes for a copy that can fill a hold soon: available, in transit, on holdshelf
	private static final Set<String> COPY_STATUSES_THAT_COUNT = Set.of("-", "t", "!");

	// Copies beyond this on one bib are not read; that only under-counts capacity, so a renewal is blocked sooner
	private static final int TITLE_COPIES_READ_LIMIT = 500;

	private static final HostLmsPropertyDefinition COPY_STATUSES_PROPERTY = new HostLmsPropertyDefinition(
		RenewalBlockingHolds.COPY_STATUSES_KEY, "With title-per-copy: the item status codes of the copies counted, "
			+ "which replace the default " + COPY_STATUSES_THAT_COUNT.stream().sorted().toList(), FALSE, "List");

	public static final String VIRTUAL_ITEM_ICODE2 = "virtual-item-icode2";

	private static final HostLmsPropertyDefinition VIRTUAL_ITEM_ICODE2_PROPERTY = stringPropertyDefinition(
		VIRTUAL_ITEM_ICODE2, "ICODE2 given to the virtual items DCB creates, for example a code this library "
			+ "suppresses from its catalogue. When absent, Sierra's default applies", FALSE);

	private static final HostLmsPropertyDefinition LOCATION_LOAN_POLICIES_PROPERTY = new HostLmsPropertyDefinition(
		SierraLocationLoanPolicy.SETTING, "Loan policy for the copies at each Sierra location, as a map from location "
			+ "code to one of " + LocationLoanPolicyMap.ALLOWED + ". An unmapped location lends under GENERAL", FALSE, "Map");

	private static final HostLmsPropertyDefinition RECOGNISED_MESSAGES_PROPERTY = new HostLmsPropertyDefinition(
		SierraRecognisedMessages.SETTING, "Wording this library's Sierra uses in place of its standard messages, as a map "
			+ "from one of " + SierraRecognisedMessages.NAMES + " to a list of phrases. Each list adds to the built-in "
			+ "phrase: \"too soon to renew\" and \"problem with your library record\"", FALSE, "Map");

	// Written into item fixed field 71 to exceed every loan rule's renewal limit
	private static final int DCB_RENEWAL_BLOCK = 255;

	// Sierra answers a create with the new record's link before the record can be read, by an unmeasured lag.
	// Five retries backing off from 250 ms to at most 2 s wait about 6 s in all before the step fails
	private static final int CREATED_RECORD_READ_BACK_RETRIES = 5;

	private InteractionWaits waits = InteractionWaits.DEFAULTS;

	@Inject
	void setWaits(InteractionWaits waits) {
		this.waits = waits;
	}

	private Retry createdRecordReadBack() {
		return Retry.backoff(CREATED_RECORD_READ_BACK_RETRIES, waits.getSierraReadBackFirst())
			.maxBackoff(waits.getSierraReadBackMax())
			.filter(CreatedRecordNotReadableException.class::isInstance)
			.onRetryExhaustedThrow((spec, signal) -> signal.failure());
	}

	private static final String UUID5_PREFIX = "ingest-source:sierra-lms";
	private static final Integer FIXED_FIELD_158 = 158;

	private final ConversionService conversionService;
	private final HostLms lms;
	private final SierraApiClient client;
	private final ProcessStateService processStateService;
	private final ReferenceValueMappingService referenceValueMappingService;
	private final RawSourceRepository rawSourceRepository;
	private final NumericPatronTypeMapper numericPatronTypeMapper;
	private final SierraItemMapper itemMapper;
	private final ObjectRulesService objectRuleService;
  private final ObjectMapper objectMapper;
	private final SierraResponseErrorMatcher sierraResponseErrorMatcher = new SierraResponseErrorMatcher();

	private final Integer getHoldsRetryAttempts;
	private final SierraPatronMapper sierraPatronMapper;
	
	private final R2dbcOperations r2dbcOperations;
	private final RulesetCacheInvalidator cacheInvalidator;
	private final HostLmsService hostLmsService;
	private final ConsortiumService consortiumService;
	private final AlarmsService alarmsService;
	private final SierraLocationLoanPolicy locationLoanPolicy;
	private final PatronNameMatch patronNameMatch;

	public SierraLmsClient(@Parameter HostLms lms,
		HostLmsSierraApiClientFactory clientFactory,
		RawSourceRepository rawSourceRepository,
		ProcessStateService processStateService,
		ReferenceValueMappingService referenceValueMappingService,
		ConversionService conversionService,
		NumericPatronTypeMapper numericPatronTypeMapper,
		SierraItemMapper itemMapper,
		ObjectRulesService objectRuleService,
		PublisherTransformationService publisherTransformationService,
		SierraPatronMapper sierraPatronMapper, R2dbcOperations r2dbcOperations,
	 	ObjectMapper objectMapper, RulesetCacheInvalidator cacheInvalidator, HostLmsService hostLmsService,
		ConsortiumService consortiumService, AlarmsService alarmsService,
		SierraLocationLoanPolicy locationLoanPolicy, PatronNameMatch patronNameMatch) {

		this.lms = lms;
		this.objectMapper = objectMapper;

		this.getHoldsRetryAttempts = getGetHoldsRetryAttempts(lms.getClientConfig());
		this.itemMapper = itemMapper;

		// Get a sierra api client.
		client = clientFactory.createClientFor(lms);
		this.rawSourceRepository = rawSourceRepository;
		this.processStateService = processStateService;
		this.referenceValueMappingService = referenceValueMappingService;
		this.conversionService = conversionService;
		this.numericPatronTypeMapper = numericPatronTypeMapper;
		this.objectRuleService = objectRuleService;
		this.sierraPatronMapper = sierraPatronMapper;
		this.r2dbcOperations = r2dbcOperations;
		this.cacheInvalidator = cacheInvalidator;
		this.hostLmsService = hostLmsService;
		this.consortiumService = consortiumService;
		this.alarmsService = alarmsService;
		this.locationLoanPolicy = locationLoanPolicy;
		this.patronNameMatch = patronNameMatch;
	}

	public static final int DEFAULT_GET_HOLDS_RETRY_ATTEMPTS = 25;
	public static final int DEFAULT_PLACE_HOLD_DELAY = 2;
	public static final int DEFAULT_GET_HOLD_DELAY = 1;

	private Integer getGetHoldsRetryAttempts(Map<String, Object> clientConfig) {
		final var retries = GET_HOLDS_RETRY_ATTEMPTS_PROPERTY.getOptionalValueFrom(clientConfig, DEFAULT_GET_HOLDS_RETRY_ATTEMPTS);
		log.debug("Get holds retry attempts set to {} retries for HostLMS {}", retries, lms.getName());
		return retries;
	}

	private Integer getPlaceHoldDelay(Map<String, Object> clientConfig) {
		final var delay = GET_PLACE_HOLD_DELAY_PROPERTY.getOptionalValueFrom(clientConfig, DEFAULT_PLACE_HOLD_DELAY);
		log.info("Place hold delay set to {} seconds for HostLMS {}", delay, lms.getName());
		return delay;
	}

	private Integer getFetchingHoldDelay(Map<String, Object> clientConfig) {
		final var delay = GET_FETCHING_HOLD_DELAY_PROPERTY.getOptionalValueFrom(clientConfig, DEFAULT_GET_HOLD_DELAY);
		log.info("Fetching hold delay set to {} seconds for HostLMS {}", delay, lms.getName());
		return delay;
	}

	private String getVirtualPatronPin(Map<String, Object> clientConfig) {
		final var pin = VIRTUAL_PATRON_PIN.getOptionalValueFrom(clientConfig, null);
		log.info("Virtual patron pin {} for HostLMS {}", pin != null ? "set" : "not set", lms.getName());
		return pin;
	}

	private String getPatronSearchTag(Map<String, Object> clientConfig) {
		final var tag = PATRON_SEARCH_TAG.getOptionalValueFrom(clientConfig, null);
		log.info("Patron search tag set to {} for HostLMS {}", tag, lms.getName());
		return tag;
	}

	@Override
	public HostLms getHostLms() {
		return lms;
	}

	public List<HostLmsPropertyDefinition> getSettings() {
		return List.of(
			urlPropertyDefinition("base-url", "Base URL Of Sierra System", TRUE),
			stringPropertyDefinition("key", "Key for this system", TRUE),
			PAGE_SIZE_PROPERTY,
			stringPropertyDefinition("secret", "Secret for this Sierra system", TRUE),
			booleanPropertyDefinition("ingest", "Enable record harvesting for this source", FALSE),
			GET_HOLDS_RETRY_ATTEMPTS_PROPERTY,
			GET_PLACE_HOLD_DELAY_PROPERTY,
			GET_FETCHING_HOLD_DELAY_PROPERTY,
			VIRTUAL_PATRON_PIN,
			VIRTUAL_PATRON_EMAIL,
			RENEWAL_BLOCKING_HOLDS_PROPERTY,
			RENEWAL_BLOCKING_TITLE_HOLDS_PER_COPY_PROPERTY,
			COPY_STATUSES_PROPERTY,
			VIRTUAL_ITEM_ICODE2_PROPERTY,
			LOCATION_LOAN_POLICIES_PROPERTY,
			RECOGNISED_MESSAGES_PROPERTY,
			stringPropertyDefinition(HostLmsSierraApiClient.API_VERSION,
				"Sierra REST API version, one of " + HostLmsSierraApiClient.API_VERSIONS, FALSE));
	}

  public Flux<SourceRecord> getChunk(JsonNode parameters) {
  	return Flux.just( conversionService.convertRequired(parameters, BibParams.class) )
  		.flatMap( client::bibs )
  		.map( items -> conversionService.convertRequired(parameters, SourceRecord.class) );
  }
	


	@Override
	public boolean isSourceImportEnabled() {
		return this.isEnabled();
	}
	
	public BibParams mergeApiParameters(Optional<BibParams> parameters) {
		
		final int limit = 500;
		
		return parameters
			// Create builder from the existing params.
			.map( BibParams::toBuilder )
			
			// No current properties just set offset to 0
			.orElse(BibParams.builder()
					.offset(0)) // Default 0
			
			// Ensure we add the constant parameters.
			.limit(limit)
			.fields(List.of("id", "updatedDate", "createdDate", "deletedDate", "deleted", "marc", "suppressed", "fixedFields", "varFields" ))
			.build();
		
	}
	
	@Override
  public Mono<SourceRecordImportChunk> getChunk( Optional<JsonNode> checkpoint ) {
  	
		try {

			// Use the inbuilt marshalling to convert into the BibParams.
			final Optional<BibParams> optParams = checkpoint.isPresent() ? Optional.of( objectMapper.readValueFromTree(checkpoint.get(), BibParams.class) ) : Optional.empty();
			
			final BibParams apiParams = mergeApiParameters(optParams);
	  	
	  	final Instant now = Instant.now();
			final Instant walkStartedAt = walkStartOf(apiParams, now);
			return Mono.just( apiParams )
				.flatMap( params -> asOneCall(client.bibsRawResponse(pageRequest(params))))
				.map( page -> Optional.ofNullable( page.get("entries") ))
				// The client reads Sierra's 107 past the last bib as empty: the end of the walk
				.defaultIfEmpty( Optional.of( JsonNode.createArrayNode(List.of()) ))
				.flatMap( entries -> entries
					.filter( JsonNode::isArray )
					.map( jsonArr -> pageChunk(apiParams, (JsonArray) jsonArr, now, walkStartedAt) )
					.orElseGet( () -> unreadablePageChunk(apiParams, walkStartedAt) ));
		} catch (Exception e) {
			return Mono.error( e );
		}
  	
  }
	
	private Mono<SourceRecordImportChunk> pageChunk(BibParams apiParams, JsonArray jsonArr,
		Instant now, Instant walkStartedAt) {

		final boolean lastChunk = jsonArr.size() != apiParams.getLimit();
		final BibParams nextParams;
		boolean firstPageRepeated = false;

		if (lastChunk) {
			LocalDateTime fromLdt = walkStartedAt.minus(HARVEST_OVERLAP).atZone(ZoneOffset.UTC).toLocalDateTime();
			log.trace("Setting from date for {} to {}", lms.getName(), fromLdt);

			nextParams = BibParams.builder()
				.updatedDate(DateTimeRange.builder()
					.fromDate(fromLdt)
					.build())
				.build();
		} else {
			final OptionalLong highestId = highestIdOn(jsonArr);
			final boolean walkingByOffset = Boolean.TRUE.equals(apiParams.getIdRangeIgnored());
			// A Sierra that ignores the id range answers the first page to every id range: the rest of
			// this walk pages by offset, or it would ask for the id range again after each offset page
			firstPageRepeated = !walkingByOffset && apiParams.getLastId() != null && highestId.isPresent()
				&& highestId.getAsLong() <= apiParams.getLastId();

			nextParams = (walkingByOffset
					? apiParams.toBuilder().lastId(null).offset(offsetOf(apiParams) + apiParams.getLimit())
					: firstPageRepeated
						? apiParams.toBuilder().lastId(null).offset(apiParams.getLimit()).idRangeIgnored(true)
						: highestId.isPresent()
							? apiParams.toBuilder().offset(null).lastId(highestId.getAsLong())
							: pastPage(apiParams))
				.walkStartedAt(walkStartedAt)
				.unreadablePageAttempts(null)
				.build();
		}

		final var builder = SourceRecordImportChunk.builder()
			.lastChunk(lastChunk)
			.incremental(apiParams.getUpdatedDate() != null)
			.checkpoint(checkpointFrom(nextParams));

		int withoutId = 0;

		for (final JsonNode rawJson : jsonArr.values()) {
			final JsonNode id = rawJson.get("id");

			if (id == null || !(id.isString() || id.isNumber()) || StringUtils.isEmpty(id.coerceStringValue())) {
				withoutId++;
				continue;
			}

			builder.dataEntry(SourceRecord.builder()
				.hostLmsId(lms.getId())
				.lastFetched(now)
				.remoteId(id.coerceStringValue())
				.sourceRecordData(rawJson)
				.build());
		}

		final Mono<Void> rangeAlarm = firstPageRepeated
			? raiseHarvestAlarm("SIERRA_HARVEST_ID_RANGE_IGNORED", "walks", windowOf(apiParams))
			: Mono.empty();

		if (withoutId == 0) {
			return rangeAlarm.thenReturn(builder.build());
		}

		// The walk moves past these, so they are not harvested until Sierra changes them again
		log.error("SIERRA_HARVEST_UNSTAGED :: Host: {} {} of {} bibs {} had no id and were not harvested",
			lms.getCode(), withoutId, jsonArr.size(), positionOf(apiParams));

		return rangeAlarm.then(raiseHarvestAlarm("SIERRA_HARVEST_UNSTAGED", "bibsWithoutId",
				"%d %s of %s".formatted(withoutId, positionOf(apiParams), windowOf(apiParams))))
			.thenReturn(builder.build());
	}

	// Asked for again on the next runs, then skipped, so one bad page cannot hold the walk for ever
	private static final int UNREADABLE_PAGE_ATTEMPTS = 3;

	private Mono<SourceRecordImportChunk> unreadablePageChunk(BibParams apiParams, Instant walkStartedAt) {
		final String position = positionOf(apiParams);
		final int attempts = Objects.requireNonNullElse(apiParams.getUnreadablePageAttempts(), 0) + 1;

		if (attempts < UNREADABLE_PAGE_ATTEMPTS) {
			log.warn("SIERRA_HARVEST_UNREADABLE_PAGE :: Host: {} bibs page {} had no [entries] array, attempt {} of {}",
				lms.getCode(), position, attempts, UNREADABLE_PAGE_ATTEMPTS);

			// Ends this run with a checkpoint, so the count survives until the next run asks again
			return Mono.just(SourceRecordImportChunk.builder()
				.lastChunk(true)
				.checkpoint(checkpointFrom(apiParams.toBuilder()
					.walkStartedAt(walkStartedAt)
					.unreadablePageAttempts(attempts)
					.build()))
				.build());
		}

		log.error("SIERRA_HARVEST_PAGE_SKIPPED :: Host: {} bibs page {} had no [entries] array {} times, skipping {} bibs",
			lms.getCode(), position, attempts, apiParams.getLimit());

		final var skipped = SourceRecordImportChunk.builder()
			.lastChunk(false)
			.checkpoint(checkpointFrom(pastPage(apiParams)
				.walkStartedAt(walkStartedAt)
				.unreadablePageAttempts(null)
				.build()))
			.build();

		return raiseHarvestAlarm("SIERRA_HARVEST_PAGE_SKIPPED", "skippedPages",
				"%d bibs %s of %s".formatted(apiParams.getLimit(), position, windowOf(apiParams)))
			.thenReturn(skipped);
	}

	private JsonNode checkpointFrom(BibParams params) {
		try {
			return objectMapper.writeValueToTree(params);
		}
		catch (IOException e) {
			throw new UncheckedIOException("Could not write the Sierra harvest checkpoint for " + lms.getCode(), e);
		}
	}

	private static int offsetOf(BibParams params) {
		return Objects.requireNonNullElse(params.getOffset(), 0);
	}

	// Measured on a production Sierra: id=[n,] returns bibs from id n upwards in id order, though the
	// v6 spec documents id as a list only. An offset checkpoint from before keyset paging is read once.
	private static BibParams pageRequest(BibParams params) {
		if (params.getLastId() == null) {
			return params;
		}

		return params.toBuilder()
			.offset(null)
			.id("[%d,]".formatted(params.getLastId() + 1))
			.build();
	}

	// Ids are unique integers, so the page after lastId holds every bib up to lastId + limit: moving
	// there never passes a bib that was not on the page
	private static BibParams.BibParamsBuilder pastPage(BibParams params) {
		return params.getLastId() != null
			? params.toBuilder().lastId(params.getLastId() + params.getLimit())
			: params.toBuilder().offset(offsetOf(params) + params.getLimit());
	}

	private static OptionalLong highestIdOn(JsonArray page) {
		OptionalLong highest = OptionalLong.empty();

		for (final JsonNode entry : page.values()) {
			final JsonNode id = entry.get("id");

			if (id == null || !(id.isString() || id.isNumber())) {
				continue;
			}

			try {
				final long value = Long.parseLong(id.coerceStringValue());

				if (highest.isEmpty() || value > highest.getAsLong()) {
					highest = OptionalLong.of(value);
				}
			}
			catch (NumberFormatException notANumber) {
				// Not a Sierra record number, so it cannot place the walk
			}
		}

		return highest;
	}

	private static String positionOf(BibParams params) {
		return params.getLastId() != null
			? "after id %d".formatted(params.getLastId())
			: "at offset %d".formatted(offsetOf(params));
	}

	private static String windowOf(BibParams params) {
		return params.getUpdatedDate() == null ? "the full harvest" : "updatedDate " + params.getUpdatedDate();
	}

	// One alarm per Host LMS and condition; AlarmsService caps the values it accumulates
	private Mono<Void> raiseHarvestAlarm(String condition, String detailKey, String value) {
		final var alarmCode = "ILS." + lms.getCode() + "." + condition;

		return alarmsService.raiseAccumulating(Alarm.builder()
					.id(UUIDUtils.generateAlarmId(alarmCode))
					.code(alarmCode)
					.expires(Instant.now().plus(Duration.ofDays(5)))
					.build(),
				detailKey, value)
			.onErrorResume(error -> {
				log.warn("Unable to raise {}", alarmCode, error);
				return Mono.empty();
			});
	}

	// A bib edited behind the cursor during a walk is only fetched again if the next window opens
	// before the walk began. The overlap covers clock skew between DCB and Sierra; replays upsert.
	private static final Duration HARVEST_OVERLAP = Duration.ofMinutes(10);

	// A checkpoint written before walkStartedAt existed may be part way through a delta walk. That
	// walk cannot have begun before its own window opened, so the window's start is a safe answer.
	private static Instant walkStartOf(BibParams params, Instant now) {
		if (params.getWalkStartedAt() != null) {
			return params.getWalkStartedAt();
		}

		final boolean firstPage = params.getLastId() == null
			&& (params.getOffset() == null || params.getOffset() == 0);

		if (firstPage || params.getUpdatedDate() == null) {
			return now;
		}

		return params.getUpdatedDate().getFromDate().toInstant(ZoneOffset.UTC);
	}

	private Mono<BibResultSet> fetchPage(Instant since, int offset, int limit) {
		log.trace("Creating subscribable batch;  since={} offset={} limit={}", since, offset, limit);
		return asOneCall(client.bibs(params -> {
			params
				.offset(offset)
				.limit(limit)
				.fields(List.of("id", "updatedDate", "createdDate", "deletedDate", "deleted", "marc", "suppressed", "fixedFields", "varFields" ));

			if (since != null) {
				params.updatedDate(DateTimeRange.build(dtr -> {
					LocalDateTime from_as_local_date_time = since.atZone(java.time.ZoneId.of("UTC")).toLocalDateTime();
					log.trace("Setting from date for {} to {}", lms.getName(), from_as_local_date_time);

					dtr.to(LocalDateTime.now()).fromDate(from_as_local_date_time);
				}));
			}
		})).doOnSubscribe(_s -> log.info("Fetching batch from Sierra {} with since={} offset={} limit={}", lms.getName(),
				since, offset, limit));
	}

	// processStateService now sets the transactional boundary
	// @Transactional(value = TxType.REQUIRES_NEW)
	@Override
	public Mono<PublisherState> saveState(@NonNull UUID id, @NonNull String processName, @NonNull PublisherState state) {
		log.debug("Update state {} - {}", state, lms.getName());

//		return Mono.from(processStateService.updateState(lms.getId(), "ingest", state.storred_state)).thenReturn(state);
		return Mono.from(processStateService.updateState(id, processName, state.storred_state)).thenReturn(state);
	}

	private Publisher<BibResult> pageAllResults(int pageSize, Publisher<String> terminator) {
		return Mono.from(getInitialState(lms.getId(), "ingest"))
				.flatMap(
						state -> Mono.zip(Mono.just(state.toBuilder().build()), fetchPage(state.since, state.offset, pageSize)))
				.expand(TupleUtils.function((state, results) -> {

					var bibs = results.entries();
					log.trace("Fetched a chunk of {} records for {}", bibs.size(), lms.getName());

					state.storred_state.put("lastRequestHRTS", new Date().toString());
					state.storred_state.put("status", "RUNNING");

					log.trace("got page {} of data, containing {} results", state.page_counter++, bibs.size());
					state.possiblyMore = bibs.size() == pageSize;

					// Increment the offset for the next fetch
					state.offset += bibs.size();

					// Track the highest record timestamp we have seen so we know where to pick up next run
					for ( BibResult br : bibs ) {
						if ( br.updatedDate() != null ) {
							long ts = br.updatedDate().toInstant(ZoneOffset.UTC).toEpochMilli();
							if ( ts > state.highest_record_timestamp ) {
								log.debug("Advancing highest timestamp");
								state.highest_record_timestamp = ts;
							}
						}
					}

					// If we have exhausted the currently cached page, and we are at the end,
					// terminate.
					if (!state.possiblyMore) {
						log.info("{} ingest Terminating cleanly - run out of bib results - new timestamp is {}", lms.getName(),
								state.request_start_time);

						// Make a note of the time at which we started this run, so we know where
						// to pick up from next time
						state.storred_state.put("cursor", "deltaSince:" + state.request_start_time);
						state.storred_state.put("name", lms.getName());
						state.storred_state.put("lastCompletedHRTS", new Date().toString());
						state.storred_state.put("status", "COMPLETED");
						state.storred_state.put("highest_record_timestamp", Long.valueOf(state.highest_record_timestamp).toString());

						log.info("No more results to fetch from {}", lms.getName());
						return Mono.empty();

					} else {
						log.trace("Exhausted current page from {} , prep next", lms.getName());
						// We have finished consuming a page of data, but there is more to come.
						// Remember where we got up to and stash it in the DB
						state.storred_state.put("highest_record_timestamp", Long.valueOf(state.highest_record_timestamp).toString());
						if (state.since != null) {
							state.storred_state.put("deltaHRTS", new Date(state.sinceMillis).toString());
							state.storred_state.put("cursor", "deltaSince:" + state.sinceMillis + ":" + state.offset);
						} else {
							state.storred_state.put("cursor", "bootstrap:" + state.offset);
						}
					}
					
					// Create a new mono that first saves the state and then uses it to fetch
					// another page.
					return Mono.just(state.toBuilder().build()) // toBuilder().build() should copy the object.
							.zipWhen(updatedState -> fetchPage(updatedState.since, updatedState.offset, pageSize));
				}))
				
				.takeUntilOther( Mono.from(terminator)
					.doOnNext( reason -> log.info("Ejecting from collect sequence. Reason: {}", reason) ))
				
				.concatMap(TupleUtils.function((state, page) -> {
					return Flux.fromIterable(page.entries())
							// Concatenate with the state so we can propagate signals from the save
							// operation.
							.concatWith(Mono.defer(() -> saveState(lms.getId(), "ingest", state))
									.flatMap(_s -> {
										log.debug("Updating state...");
										return Mono.empty();
									}))
							.doOnNext( bib -> log.debug("SEEN: [{}]", bib.id()) )
							.doOnComplete(() -> log.debug("Consumed {} items", page.entries().size()));
				}));
	}

	@Override
	@NotNull
	public String getDefaultControlIdNamespace() {
		return lms.getName();
	}

	@Override
	public Publisher<BibResult> getResources(Instant since, Publisher<String> terminator) {
		log.info("Fetching MARC JSON from Sierra for {}", lms.getName());

		final int pageSize = PAGE_SIZE_PROPERTY.getOptionalValueFrom(lms.getClientConfig(),
			DEFAULT_PAGE_SIZE);

		return Flux.from(pageAllResults(pageSize, terminator))
				.filter(sierraBib -> sierraBib.marc() != null)
				.onErrorResume(t -> {
					log.error("Error ingesting data {}", t.getMessage());
					t.printStackTrace();
					return Mono.empty();
				}).switchIfEmpty(Mono.fromCallable(() -> {
					log.info("No results returned. Stopping");
					return null;
		}));
	}

	public UUID uuid5ForBibResult(@NotNull final BibResult result) {

		final String concat = UUID5_PREFIX + ":" + lms.getCode() + ":" + result.id();
		return UUIDUtils.nameUUIDFromNamespaceAndString(NAMESPACE_DCB, concat);
	}
	
	private Mono<ObjectRuleset> _lmsBibSuppressionRuleset = null;
//	private synchronized Optional<ObjectRuleset> getLmsBibSuppressionRuleset() {
//		
//		if (_lmsBibSuppressionRuleset == null) {
//			var supSetName = lms.getSuppressionRulesetName();
//			
//			_lmsBibSuppressionRuleset = Mono.justOrEmpty( supSetName )
//				.flatMap( name -> objectRuleService.findByName(name)
//						.doOnSuccess(val -> {
//							if (val == null) {
//								log.warn("Host LMS [{}] specified using ruleset [{}] for bib suppression, but no ruleset with that name could be found", lms.getCode(), name);
//								return;
//							}
//							
//							log.debug("Found bib suppression ruleset [{}] for Host LMS [{}]", name, lms.getCode());
//						}))
//				.mapNotNull( this::setCacheFlag )
//				.cacheInvalidateIf( this::refetchRequired );
//		}
//		
//		// TODO: Blocking!!!! Needs refactoring
//		return  _lmsBibSuppressionRuleset.blockOptional();
//	}

	private Mono<DataHostLms> refetchLms() {
		
		return Mono.fromSupplier( lms::getId )
			.flatMap( hostLmsService::findById )
			.doOnNext( _v -> log.info("Refreshing host lms") )
			.cacheInvalidateWhen( cacheInvalidator::getInvalidator );
	}
	
	private synchronized Mono<ObjectRuleset> getLmsBibSuppressionRuleset() {
		
		if (_lmsBibSuppressionRuleset == null) {
			
			_lmsBibSuppressionRuleset = refetchLms()
				.mapNotNull( lms -> RulesetNames.named(lms.getSuppressionRulesetName()) )
				.flatMap( name -> objectRuleService.findByName(name)
						.doOnSuccess(val -> {
							if (val == null) {
								log.warn("Host LMS [{}] specified using ruleset [{}] for bib suppression, but no ruleset with that name could be found", lms.getCode(), name);
								return;
							}
							
							log.debug("Found bib suppression ruleset [{}] for Host LMS [{}]", name, lms.getCode());
						}))
				.singleOptional()
				.doOnNext( val -> log.info("Refreshed bib suppressison rules. Using [{}]", (val.isPresent() ? val.get().getName() : "[none]" )) )
				.cacheInvalidateWhen( cacheInvalidator::getInvalidator )
				.flatMap( Mono::justOrEmpty );
		}
		return  _lmsBibSuppressionRuleset;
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
				.doOnNext( val -> log.info("Refreshed item suppressison rules. Using [{}]", (val.isPresent() ? val.get().getName() : "[none]" )) )
				.cacheInvalidateWhen( cacheInvalidator::getInvalidator );
		}
		return  _lmsItemSuppressionRuleset;
	}

	@Override
	public Mono<IngestRecordBuilder> reactiveIngestRecordBuilderChanges(@NonNull BibResult resource,
			@NonNull IngestRecordBuilder ingestRecordBuilder) {
		
		return Mono.just(ingestRecordBuilder)
			.zipWith( derriveBibSuppressedFlag(resource) )
			.map( TupleUtils.function((builder, suppress) -> {
				return builder.suppressFromDiscovery(suppress);
			}));
	}
	
	private Mono<Boolean> derriveBibSuppressedFlag( BibResult resource ) {

		if (TRUE.equals(resource.suppressed())) return Mono.just(TRUE);

		List<String> decisionLog = new ArrayList<String>();
		
		// Grab the suppression rules set against the Host Lms
		// False is the default value for suppression if we can't find the named ruleset
		// or if there isn't one.
		return getLmsBibSuppressionRuleset()
		  .map( rules -> rules.negate().test(new AnnotatedObject(resource, decisionLog)) ) // Negate as the rules evaluate "true" for inclusion
		  .defaultIfEmpty(FALSE); // Default to not suppressing
	}

	@Override
	public IngestRecordBuilder initIngestRecordBuilder(BibResult resource) {

		// Use the host LMS as the
		IngestRecordBuilder irb = IngestRecord.builder().uuid(uuid5ForBibResult(resource))
			.sourceSystem(lms)
			.sourceRecordId(resource.id())
//			.suppressFromDiscovery(derriveBibSuppressedFlag(resource))
			.deleted(resource.deleted());

		// log.info("resource id {}",resource.id());

		// If fixedField.get(26) - it's a map with int keys - contains a string "MULTI" then the bib is held at multiple locations
		if ( resource.fixedFields() != null ) {
			FixedField location = resource.fixedFields().get(26);
			// log.info("Got location {}",location);
			if ( ( location != null ) && ( location.getValue() != null ) ) {
				if ( location.getValue().toString().equalsIgnoreCase("MULTI")) {
					// log.info("multi");
					// The resource is held in multiple locations = SOME of those may be electronic, some may be physical - we need to actually parse the MARC to work out which is which
				}
				else {
					// log.info("Adding single location {}",location.getValue());
					irb.heldAtLocation(location.getValue().toString());
				}
			}
		}

		return irb;
	}

	public UUID uuid5ForRawJson(@NotNull final BibResult result) {

		final String concat = UUID5_PREFIX + ":" + lms.getCode() + ":raw:" + result.id();
		return UUIDUtils.nameUUIDFromNamespaceAndString(NAMESPACE_DCB, concat);
	}

	@Override
	public RawSource resourceToRawSource(BibResult resource) {
		final var rawJson = conversionService.convertRequired(resource.marc(), JsonNode.class);

		@SuppressWarnings("unchecked")
		final Map<String, ?> rawJsonString = conversionService.convertRequired(rawJson, Map.class);

		return RawSource.builder()
			.id(uuid5ForRawJson(resource))
			.hostLmsId(lms.getId())
			.remoteId(resource.id())
			.json(rawJsonString)
			.build();
	}

	@Override
	public Record resourceToMarc(BibResult resource) {
		return resource.marc();
	}

	@Override
	public Mono<HostLmsItem> createItem(CreateItemCommand cic) {
		// We start by working out what the right item type is for the target system.
		// E.g. DCB Item Type "STD" is a standard
		// circulating item, and for the "ARTHUR" system, the target iType is "209"
		return getMappedItemType(lms.getCode(), cic.getCanonicalItemType())
			.flatMap(itemType -> {
				log.debug("createItem in SierraLmsClient - itemType will be {}", itemType);

				// https://documentation.iii.com/sierrahelp/Content/sril/sril_records_fixed_field_types_item.html
				final var fixedFields = Map.of(
					61, FixedField.builder().label("DCB-" + itemType).value(itemType).build(),
					88, FixedField.builder().label("REQUEST").value("&").build());

				return Mono.from(
					client.createItem(
						ItemPatch.builder()
							.bibIds(List.of(Integer.parseInt(cic.getBibId())))
							.location(cic.getLocationCode())
							.barcodes(List.of(cic.getBarcode()))
							.owningLocations(List.of(cic.getLocationCode()))
							.itemCode2(VIRTUAL_ITEM_ICODE2_PROPERTY.getOptionalValueFrom(getConfig(), null))
							.fixedFields(fixedFields).build()));
			})
			.doOnSuccess(result -> log.debug("the result of createItem({})", result))
			.map(result -> deRestify(result.getLink()))
			.flatMap(itemId -> readBackCreated("item", itemId, () -> readItem(itemId)))
			.switchIfEmpty(Mono.error(new RuntimeException("Unable to map canonical item type " + cic.getCanonicalItemType() + " for " + lms.getCode() + " context")));
	}

	@Override
	public Mono<String> checkInItem(CheckInItemCommand checkInItemCommand){
		log.debug("checkInItem at {} for item {}", getHostLmsCode(), checkInItemCommand.getItemId());
		return Mono.from(client.itemCheckIn(checkInItemCommand.getItemBarcode())).thenReturn("OK").defaultIfEmpty("ERROR");
	}

	// The item type passed with the item is our canonical system item type, we need
	// to look that up
	// into a local item type using a system mapping
	private Mono<String> getMappedItemType(String targetSystemCode, String itemTypeCode) {

		log.debug("getMappedItemType({},{})", targetSystemCode, itemTypeCode);

		// ToDo: Refactor tests so that this test causes a failure. both values should
		// always be present in
		// a production system, but we have many tests that don't set up the context, so
		// this test is to
		// allow the tests to work without needing ephemeral context.
		if ((targetSystemCode != null) && (itemTypeCode != null)) {
			// Map from the canonical DCB item type to the appropriate type for the target
			// system

			// HostLMS entries now have the ability to specify a cascading list of contexts from most specific to most general
			// E.G. Lib1, Consortium1, LMSType, Global. findMappingUsingHierarchy will follow this tree, returning the most
			// specific mapping possible, but falling back to global config. If no contextHierarchy is set, default to the old
			// behaviour of using the hostLMSCode as the context to search. Usually item types will be declared at the consortial level.
			List<String> contextHierarchy = (List<String>) lms.getClientConfig().get("contextHierarchy");
			if ( contextHierarchy == null )
				contextHierarchy = List.of(targetSystemCode);

			return referenceValueMappingService.findMappingUsingHierarchy("ItemType", "DCB", itemTypeCode, "ItemType", contextHierarchy)
			.map(ReferenceValueMapping::getToValue)
			.switchIfEmpty(Mono.defer(() -> {
				log.error("Unable to map item type DCB:{} to target system {}",itemTypeCode,targetSystemCode);
				return Mono.just("UNKNOWN");
			}));
		}

		log.warn("Request to map item type was missing required parameters");
		return Mono.just("UNKNOWN");
	}

	private Mono<SierraLocationLoanPolicy.ForHostLms> _locationLoanPolicies = null;
	private synchronized Mono<SierraLocationLoanPolicy.ForHostLms> getLocationLoanPolicies() {
		if (_locationLoanPolicies == null) {
			_locationLoanPolicies = locationLoanPolicy.forHostLms(lms).cache();
		}
		return _locationLoanPolicies;
	}

	private Mono<Item> mapItemWithRuleset( SierraItem item, String localBibId ) {
		return Mono.zip(getLmsItemSuppressionRuleset(), getLocationLoanPolicies())
			.flatMap( rules -> itemMapper.mapResultToItem(item, lms.getCode(), localBibId,
				rules.getT1(), rules.getT2()));
	}
	
	public Mono<List<Item>> getItems(BibRecord bib) {
		log.debug("getItems({})", bib);

		final var localBibId = bib.getSourceRecordId();

		return asOneCall(client.items(params -> params
				.deleted(false)
				.bibIds(List.of(localBibId))
				.fields(List.of("id", "updatedDate", "createdDate", "deletedDate", "suppressed", "bibIds", "location",
					"status", "volumes", "barcode", "callNumber", "itemType", "transitInfo", "copyNo", "holdCount",
					"fixedFields", "varFields"))))
			.map(ResultSet::getItems)
			.flatMapMany(Flux::fromIterable)
			.flatMap(result -> mapItemWithRuleset(result, localBibId))
			.collectList();
	}

	public Mono<Patron> patronFind(String varFieldTag, String varFieldContent) {
		log.debug("patronFind({})", varFieldTag);

		return Mono.from(client.patronFind(varFieldTag, varFieldContent))
			.flatMap(this::validatePatronRecordResult)
			.flatMap(patronRecord -> sierraPatronMapper.sierraPatronToHostLmsPatron(patronRecord,
				this.lms.getCode()))
			.onErrorResume(NullPointerException.class, error -> {
				log.error("NullPointerException occurred when finding Patron: {}", error.getMessage());
				return Mono.empty();
			});
	}

	private Mono<SierraPatronRecord> validatePatronRecordResult(SierraPatronRecord result) {

		final var isNotDeletedRecord = result.getDeleted() != null ? !result.getDeleted() : TRUE;

		if (nonNull(result.getId())
			&& nonNull(result.getPatronType())
			&& isNotDeletedRecord) {

			log.info("SierraPatronRecord was validated :: id:{}", result.getId());
			return Mono.just(result);
		}

		log.warn("SierraPatronRecord was not validated :: id:{}", result.getId());
		log.warn("Returning empty.");
		return Mono.empty();
	}

	static final List<String> AUTH_PROFILES = List.of("BASIC/BARCODE+PIN", "BASIC/BARCODE+NAME",
		"BASIC/UNIQUE-ID+PIN", "BASIC/UNIQUE-ID+NAME");

	@Override
	public List<String> supportedAuthProfiles() {
		return AUTH_PROFILES;
	}

	@Override
	public Mono<Patron> patronAuth(String authProfile, String patronPrinciple, String secret) {
		log.info("{} attempt patronAuth({})", lms.getCode(), authProfile);

		return switch (authProfile) {
			case "BASIC/BARCODE+PIN" -> validatePatronCredentials(patronPrinciple, secret, "b");
			case "BASIC/BARCODE+NAME" -> validatePatronByIDAndName(patronPrinciple, secret, "b");
			case "BASIC/UNIQUE-ID+PIN" -> validatePatronCredentials(patronPrinciple, secret,"u");
			case "BASIC/UNIQUE-ID+NAME" -> validatePatronByIDAndName(patronPrinciple, secret, "u");
			case null, default -> Mono.error(
				new UnsupportedAuthProfileException(lms.getCode(), authProfile, AUTH_PROFILES));
		};
	}

	// In sierra validate == process with pin and whatever identifier the patron wants to send but it only returns boolean
	private Mono<Patron> validatePatronCredentials(String principal, String pin, String principalType) {

		final var patronValidationRequest = PatronValidation.builder()
			.barcode(principal)
			.pin(pin)
			.caseSensitivity(Boolean.FALSE)
			.build();

		return Mono.from(client.validatePatron(patronValidationRequest))
			.doOnError(error -> log.debug("validatePatronCredentials failed for {}", lms.getCode(), error))
			.filter(result -> result == Boolean.TRUE)
			.flatMap( result -> patronFind(principalType,principal));
	}

	// The correct URL for validating patrons in sierra is
	// "/iii/sierra-api/v6/patrons/validate";
	// If field is b we will lookup by barcode before attempting name check, if u it will be unique ID
	private Mono<Patron> validatePatronByIDAndName(String principal, String name, String principalField) {
		log.debug("validatePatronByIDAndName({})", principalField);

		if (!PatronNameMatch.hasEnoughLetters(name)) {
			return Mono.empty();
		}

		return patronFind(principalField, principal)
			.filter(patron -> patronNameMatch.accepts(name, patron.getLocalNames(), patron.getLocalNames()));
	}

	@Override
	public Mono<Patron> findVirtualPatron(org.olf.dcb.core.model.Patron patron) {
		// Look up virtual patron using generated unique ID string
		final var uniqueId = getValueOrNull(patron, org.olf.dcb.core.model.Patron::determineUniqueId);

		log.debug("findVirtualPatron, uniqueId:{}", uniqueId);

		final var queryEntry = buildPatronQuery(uniqueId);
		final var offset = 0;
		final var limit = 10;

		return Mono.from(client.patronsQuery(offset, limit, queryEntry))
			.map(queryResultSet -> {

				final var entries = getValueOrNull(queryResultSet, QueryResultSet::getEntries);
				final var entriesSize = (entries != null) ? entries.size() : 0;

				if (entriesSize < 1) {
					log.warn("No virtual Patron found.");

					throw VirtualPatronNotFound.builder()
						.withDetail(entriesSize + " records found")
						.with("offset", offset)
						.with("limit", limit)
						.with("queryEntry", queryEntry)
						.with("Response", queryResultSet)
						.build();
				}

				if (entriesSize > 1) {
					log.error("More than one virtual patron found: {}", queryResultSet);

					throw MultipleVirtualPatronsFound.builder()
						.withDetail(entriesSize + " records found")
						.with("offset", offset)
						.with("limit", limit)
						.with("queryEntry", queryEntry)
						.with("Response", queryResultSet)
						.build();
				}

				final var localPatronId = deRestify(entries.get(0).getLink());

				if (localPatronId == null) {
					log.error("localPatronId could not be extracted from: {}", entries);

					throw Problem.builder()
						.withTitle("Virtual patron ID could not be extracted")
						.withDetail(entriesSize + " records found")
						.with("offset", offset)
						.with("limit", limit)
						.with("queryEntry", queryEntry)
						.with("Response", queryResultSet)
						.build();
				}

				log.debug("findVirtualPatron, patron id successfully extracted: {}", localPatronId);
				return localPatronId;
			})
			.flatMap(this::getPatronByLocalId)
			.flatMap(this::keepVirtualPatronUsable);
	}

	@Override
	public Mono<String> createPatron(Patron patron) {
		log.debug("createPatron at {}", getHostLmsCode());

		if (patron.getExpiryDate() == null) {
			// No patron expiry - default to 10 years hence
			final var calendar = Calendar.getInstance();
			calendar.setTime(new Date());
			calendar.add(YEAR, 10);
			patron.setExpiryDate(calendar.getTime());
		}

		final var df = new SimpleDateFormat("yyyy-MM-dd");
		final var tz = TimeZone.getTimeZone("UTC");
		df.setTimeZone(tz);

		final String patronExpirationDate = df.format(patron.getExpiryDate());
		return consortiumService.isEnabled(VIRTUAL_PATRON_NAMES_VISIBLE) //
			.flatMap(namesVisible -> {
				// If VIRTUAL_PATRON_NAMES_VISIBLE is enabled, use the real names and unique IDs (as librarians use these in existing workflows)
				// If it is not enabled or there aren't any names, fall back to anonymised unique IDs as before
				// This should ensure that there is something to use in any scenario for librarians dealing with virtual patrons
				List<String> namesToUse = new ArrayList<>();

				if (namesVisible && patron.getLocalNames() != null) {
					namesToUse.addAll(patron.getLocalNames());
				}
				if (patron.getUniqueIds() != null) {
					namesToUse.addAll(patron.getUniqueIds());
				}

				final var patronPatch = PatronPatch.builder()
					.patronType(parseInt(patron.getLocalPatronType()))
					.uniqueIds(Objects.requireNonNullElseGet(patron.getUniqueIds(), Collections::emptyList))
					.names(namesToUse)
					.barcodes(Objects.requireNonNullElseGet(patron.getLocalBarcodes(), Collections::emptyList))
					.expirationDate(patronExpirationDate)
					.pin(getVirtualPatronPin(getConfig()))
					.emails(Optional.ofNullable(VirtualPatronEmail.addressOrNull(
							VIRTUAL_PATRON_EMAIL.getOptionalValueFrom(getConfig(), null)))
						.map(List::of)
						.orElse(null))
					.build();

				return Mono.from(client.patrons(patronPatch))
					.doOnSuccess(result -> log.debug("the result of createPatron({})", result))
					.map(patronResult -> deRestify(patronResult.getLink()))
					.onErrorResume(NullPointerException.class, error -> {
						log.debug("NullPointerException occurred when creating Patron: {}", error.getMessage());
						return Mono.error(new RuntimeException("Error occurred when creating Patron"));
					});
			});
	}

	@Override
	public Mono<String> createBib(Bib bib) {
		log.debug("createBib(bib: {})", bib);

		// Setting fixedField 031 to n which indicates that the record should be
		// suppressed from discovery.
		final var fixedFields = Map.of(31, FixedField.builder().label("suppress").value("n").build());
		final var authors = (bib.getAuthor() != null) ? List.of(bib.getAuthor()) : null;
		final var titles = (bib.getTitle() != null) ? List.of(bib.getTitle()) : null;

		final var bibPatch = BibPatch.builder().authors(authors).titles(titles).fixedFields(fixedFields).build();

		log.debug("create bib using Bib patch {}", bibPatch);

		return Mono.from(client.bibs(bibPatch))
			.doOnSuccess(result -> log.debug("the result of createBib({})", result))
			.map(bibResult -> deRestify(bibResult.getLink()))
			.onErrorResume(NullPointerException.class, error -> {
				log.debug("NullPointerException occurred when creating Bib: {}", error.getMessage());
				return Mono.error(new RuntimeException("Error occurred when creating Bib"));
			})
			.switchIfEmpty(Mono.error(new RuntimeException("Failed to create bib record at " + lms.getCode())))
			.flatMap(this::confirmCreatedBib);
	}

	private Mono<String> confirmCreatedBib(String bibId) {
		if (!isRecordId(bibId)) {
			return Mono.error(new IllegalStateException("Sierra at %s answered a bib create with \"%s\", which is not a bib id"
				.formatted(getHostLmsCode(), bibId)));
		}

		return readBackCreated("bib", bibId, () -> Mono.from(client.getBib(bibId)))
			.thenReturn(bibId)
			// A key that may create a bib but not read one (Bibs_Read) cannot confirm it: carry on, as before the read-back
			.onErrorResume(error -> !(error instanceof CreatedRecordNotReadableException), unconfirmed -> {
				log.warn("Could not read back virtual bib {} at {}; using it unconfirmed", bibId, getHostLmsCode(), unconfirmed);

				return Mono.just(bibId);
			});
	}

	// The virtual item is created with Integer.parseInt of this id
	private static boolean isRecordId(String id) {
		try {
			return Integer.parseInt(id) > 0;
		} catch (NumberFormatException notAnId) {
			return false;
		}
	}

	@Override
	public Mono<String> cancelHoldRequest(CancelHoldRequestParameters parameters) {
		log.debug("{}", getHostLms().getName() + " attempting to cancel local hold " + parameters.getLocalRequestId());

		final var localRequestId = getValueOrNull(parameters, CancelHoldRequestParameters::getLocalRequestId);
		final var deleteCommand = DeleteCommand.builder().requestId(localRequestId).build();

		return deleteHold(deleteCommand).thenReturn(localRequestId);
	}

	@Override
	public Mono<LocalRequest> placeHoldRequestAtSupplyingAgency(
		PlaceHoldRequestParameters parameters) {

		// This is left as a comment for now - there is some discussion as to what the best thing to do is in sierra 
		// when placing a hold. For now we revert to the original plan - set the pickup location to the 

		// When placing the hold on a suppling location, the item will be "Picked up" by the transit van at the
		// location where the item currently resides
		// return placeHoldRequest(parameters, parameters.getSupplyingLocalItemLocation());
		/*
		String pickup_location_code = parameters.getPickupLocationCode();

		// We would like pickup location to be code@agency not just agency
    if ( parameters.getPickupLocation() != null ) {
      if ( parameters.getPickupLocation().getCode() != null ) {
				pickup_location_code = parameters.getPickupLocation().getCode() + "@" + parameters.getPickupLocationCode();
			}
		}
		*/
		String pickup_location_code = parameters.getPickupNote();

		return placeHoldRequest(parameters, parameters.getPickupLocationCode(), "supplier")
			// What XCirc refuses for the virtual patron's record only the lending library's staff can clear
			.onErrorMap(PatronRecordProblem.class, refusal -> new SupplierRefusedRequestProblem(getHostLmsCode(),
				"%s's Sierra refused the hold because of DCB's patron record there (P TYPE %s), not because of the item"
					.formatted(getHostLmsCode(), Objects.requireNonNullElse(parameters.getLocalPatronType(), "unknown")),
				refusal));
	}

	@Override
	public Mono<LocalRequest> placeHoldRequestAtPickupAgency(PlaceHoldRequestParameters parameters) {
		log.debug("placeHoldRequestAtPickupAgency for patron request {}", parameters.getPatronRequestId());

		final var pickupLocationCode = getValueOrNull(parameters,
			PlaceHoldRequestParameters::getPickupLocation,
			Location::getCode);

		if (pickupLocationCode == null) {
			throw new IllegalArgumentException("Pickup location cannot be null when placing pickup hold");
		}

		return placeHoldRequest(parameters, pickupLocationCode, "pickup");
	}


	@Override
	public Mono<LocalRequest> placeHoldRequestAtLocalAgency(PlaceHoldRequestParameters parameters) {
		log.debug("placeHoldRequestAtLocalAgency for patron request {}", parameters.getPatronRequestId());

		return placeHoldRequestAtBorrowingAgency(parameters);
	}

	@Override
	public Mono<LocalRequest> placeHoldRequestAtBorrowingAgency(PlaceHoldRequestParameters parameters) {

		// When placing the hold at a pickup system we want to use the pickup location code as selected by
		// the patron

		// Start with the default - a fallback - but unlikely to be correct
		String pickup_location_code = parameters.getPickupLocationCode();

		// Now, look to see if we have attached the location record corresponding to a user selection. If so,
		// Sierra expects us to use the right code for the local pickup location - extract that from the code field
		// of the location record. N.B. This is different to polaris and FOLIO which use local-id because in those
		// systems, a location can have BOTH a code(e.g. "DB") and an ID(e.g. 24).
    if ( parameters.getPickupLocation() != null ) {
      if ( parameters.getPickupLocation().getCode() != null ) {
        log.debug("Overriding pickup location code with code from location record");
        pickup_location_code = parameters.getPickupLocation().getCode();
			}
    }

		return placeHoldRequest(parameters, pickup_location_code, "borrower");
	}

	private Mono<LocalRequest> placeHoldRequest(
		PlaceHoldRequestParameters parameters, String pickupLocation, String role) {
		log.debug("placeHoldRequest({},{}) for patron request {}", role, pickupLocation,
			parameters.getPatronRequestId());

		final String recordNumber;
		final String recordType;

		if (useTitleLevelRequest()) {
			log.debug("place title level request with ID: {} for local patron ID: {}",
				parameters.getLocalBibId(), parameters.getLocalPatronId());

			recordType = "b";
			recordNumber = parameters.getLocalBibId();
		}
		else if (useItemLevelRequest()) {
			log.debug("place item level request for ID: {} for local patron ID: {}",
				parameters.getLocalItemId(), parameters.getLocalPatronId());

			recordType = "i";
			recordNumber = parameters.getLocalItemId();
		}
		else {
			return Mono.error(new RuntimeException(
				"Invalid hold policy for Host LMS \"" + getHostLmsCode() + "\""));
		}

		var patronHoldPost = PatronHoldPost.builder()
			.recordType(recordType)
			.recordNumber(convertToInteger(recordNumber, "hold record number"))
			// We suspect that Sierra needs the pickup location at the supplying agency to be the loc where the item
			// is currently held. We can do this via the RTAC result or by looking up the item and finding the loc.
			// Easiest is to use the RTAC result.
			.pickupLocation(pickupLocation)
			.note(parameters.getNote())
			.build();

		AtomicInteger retryCount = new AtomicInteger(0);

		// getPatronHoldRequestId completing... Either
		// we need retries or a delay.
		final Mono<LocalRequest> placeThenFind = Mono.just(patronHoldPost)
			// Ian: NOTE... SIERRA needs time between placeHoldRequest and
			// Allow a grace period for Sierra
			.delayElement( Duration.ofSeconds(getPlaceHoldDelay(getConfig())) )
			.flatMap(holdPost -> Mono.from(client.placeHoldRequest(parameters.getLocalPatronId(), holdPost)))
			.then(Mono.defer(() -> getPatronHoldRequestId(parameters.getLocalPatronId(),
					recordType, recordNumber, parameters.getPatronRequestId()))
				.doOnSuccess(resp -> log.info("Found hold {} after placing in {}",
					getValueOrNull(resp, LocalRequest::getLocalId), getHostLmsCode()))
				.doOnError(e -> log.error("Full log resp of getting hold after placing in {}", getHostLmsCode(), e))
				.doOnError(e -> log.debug("Retry attempt: " + retryCount.incrementAndGet()))
				.retry(getHoldsRetryAttempts))
			.doOnSuccess(__ -> log.info("Successfully got hold after {} attempts", retryCount.get()));

		final Mono<LocalRequest> lookForIt = Mono.defer(() -> holdAlreadyPlacedFor(parameters.getLocalPatronId(),
			parameters.getPatronRequestId(), recordType, recordNumber));

		// Sierra lists a hold some seconds after accepting it, so the look after no answer first waits the read-back's delay
		final Mono<LocalRequest> lookAfterNoAnswer = Mono.delay(Duration.ofSeconds(getFetchingHoldDelay(getConfig())))
			.then(lookForIt);

		return lookForIt
			.switchIfEmpty(Mono.defer(() -> HoldPlacementLookup.lookAfterUnknownOutcome(placeThenFind, lookAfterNoAnswer, getHostLmsCode())))
			// If we were lucky enough to get back an Item ID, go fetch the barcode, otherwise this is just a bib or volume request
			.flatMap(localRequest -> addBarcodeIfItemIdPresent(localRequest) )
			.doOnError(e -> log.error("Full log resp of getting hold after placing in {}", getHostLmsCode(), e))
			.onErrorResume(NullPointerException.class, error -> {
				log.debug("NullPointerException occurred when creating Hold: {}", error.getMessage());
				return Mono.error(new RuntimeException("Error occurred when creating Hold"));
			});
	}

	@Override
	public Mono<HostLmsRenewal> renew(HostLmsRenewal hostLmsRenewal) {

		log.debug("renew item {} for patron {}", hostLmsRenewal.getLocalItemId(), hostLmsRenewal.getLocalPatronId());

		final var patronId = hostLmsRenewal.getLocalPatronId();
		final var itemId = hostLmsRenewal.getLocalItemId();

		return Mono.from(client.getItemCheckouts(itemId))
			.map(checkoutResultSet -> chooseCheckout(checkoutResultSet, patronId))
			.flatMap(checkoutID -> Mono.from(client.renewal(checkoutID)))
			.onErrorResume(SierraRenewalRefusedProblem.class,
				refusal -> alarmUnrecognisedRefusal(refusal).then(Mono.error(refusal)))
			.doOnSuccess(resp -> log.info("Renewal successful in {}", getHostLmsCode()))
			.map(resp -> {
				final var respItemId = deRestify(resp.getItem());
				final var respPatronId = deRestify(resp.getPatron());
				final var itemBarcode = deRestify(resp.getBarcode());

				return HostLmsRenewal.builder()
					.localRequestId(hostLmsRenewal.getLocalRequestId())
					.localPatronId(respPatronId)
					.localItemId(respItemId)
					.localItemBarcode(itemBarcode)
					.localPatronBarcode(hostLmsRenewal.getLocalPatronBarcode())
					.dueDate(DueDates.parse(resp.getDueDate()))
					.build();
			})
			.doOnError(e -> log.error("Renewal failed in {}", getHostLmsCode(), e));
	}

	// Wording no rule recognises still refuses; the alarm is how a library's reworded message is noticed.
	// Digits are masked: a library's message can carry a count or an amount
	private Mono<Void> alarmUnrecognisedRefusal(SierraRenewalRefusedProblem refusal) {
		final var wording = refusal.getUnrecognisedWording();

		if (wording == null) {
			return Mono.empty();
		}

		final var masked = wording.strip().replaceAll("\\d", "#");

		return raiseHarvestAlarm("SIERRA_RENEWAL_REFUSAL_UNRECOGNISED", "descriptions",
			masked.substring(0, Math.min(masked.length(), SierraRecognisedMessages.MAX_PHRASE_LENGTH)));
	}

	private String chooseCheckout(CheckoutResultSet checkoutResultSet, String patronId) {

		if (checkoutResultSet == null || checkoutResultSet.getEntries() == null) {
			throw Problem.builder()
				.withTitle("Checkout ID not found for renewal")
				.withDetail("No checkout records returned")
				.with("checkoutResultSet", checkoutResultSet)
				.build();
		}

		final var entries =  checkoutResultSet.getEntries();

		log.debug("chooseCheckout from {} entries", entries.size());

		final var matchingEntries = entries.stream()
			.filter(entry -> entry.getPatron() != null)
			.filter(entry -> Objects.equals(patronId, deRestify(entry.getPatron())))
			.toList();

		// Check if a single match is found
		if (matchingEntries.size() == 1) {
			// Return the checkout ID of the single match
			final var matchingEntry = matchingEntries.get(0);
			return deRestify(matchingEntry.getId());
		} else {
			throw Problem.builder()
				.withTitle("Checkout ID not found for renewal")
				.withDetail(getDetail(entries, matchingEntries))
				.with("checkoutIds", entries.stream().map(CheckoutEntry::getId).toList())
				.build();
		}
	}

	private String getDetail(List<CheckoutEntry> entries, List<CheckoutEntry> matchingEntries) {
		if (entries.isEmpty()) {
			return "No checkout records returned";
		} else if (matchingEntries.isEmpty()) {
			return "No checkouts matching local patron id found";
		} else {
			return "Multiple checkouts matching local patron id found";
		}
	}

	@Override
	public Mono<LocalRequest> updateHoldRequest(LocalRequest localRequest) {
		log.info("updateHoldRequest {}", localRequest.getLocalId());

		final var itemId = localRequest.getRequestedItemId();
		final var barcode = localRequest.getRequestedItemBarcode();
		final var supplyingAgencyCode = localRequest.getSupplyingAgencyCode();

		return getMappedItemType(lms.getCode(), localRequest.getCanonicalItemType())
			.flatMap(itemType -> {
					log.debug("updateItem in SierraLmsClient - itemType will be {}", itemType);

					// https://documentation.iii.com/sierrahelp/Content/sril/sril_records_fixed_field_types_item.html
					final var fixedFields = Map.of(
						61, FixedField.builder().label("DCB-" + itemType).value(itemType).build(),
						88, FixedField.builder().label("REQUEST").value("&").build());
					if (itemId == null) {
						return Mono.error(new IllegalArgumentException("Cannot update hold request: item ID is null"));
					}
					final var itemPatch = ItemPatch.builder()
						.barcodes(List.of(barcode))
						.location(supplyingAgencyCode)
						.owningLocations(List.of(supplyingAgencyCode))
						.fixedFields(fixedFields)
						.build();

					return updateItem(itemId, itemPatch);
				})
			.flatMap(_itemID -> getRequest(HostLmsRequest.builder().localId(localRequest.getLocalId()).build()))
			.map(hostLmsRequest -> LocalRequest.builder()
				.localId(hostLmsRequest.getLocalId())
				.localStatus(hostLmsRequest.getStatus())
				.rawLocalStatus(hostLmsRequest.getRawStatus())
				.requestedItemId(hostLmsRequest.getRequestedItemId())
				.build())
			.doOnSuccess(returnValue -> log.info("Successfully updated hold request {}", localRequest.getLocalId()));
	}

	private Mono<LocalRequest> addBarcodeIfItemIdPresent(LocalRequest localRequest) {
		if ( localRequest.getRequestedItemId() != null ) {
			return getItem(HostLmsItem.builder().localId(localRequest.getRequestedItemId()).localRequestId(localRequest.getLocalId()).build())
          .map(item -> LocalRequest.builder()
            .localId(localRequest.getLocalId())
            .localStatus(localRequest.getLocalStatus())
            .requestedItemId(localRequest.getRequestedItemId())
            .requestedItemBarcode(item.getBarcode())
            .build());
		}
		else {
			return Mono.just(localRequest);
		}
	}

	/**
	 * A placement whose hold Sierra accepted but whose read-back failed leaves that hold in Sierra
	 * with no record of it in DCB. Placing again would add a second hold for the same request, so
	 * a hold whose note carries this request's id, on the record being requested, is used instead.
	 * An item hold an earlier supplier on this Sierra left (the same virtual patron, the same note)
	 * is on another item and is not reused.
	 * <p>
	 * When the holds cannot be read the placement fails, rather than risk a second hold: the
	 * read-back after placing is the same read, and would likely miss the hold just posted. More
	 * than one such hold on the record is an error too, as it was: they are duplicates already.
	 */
	private Mono<LocalRequest> holdAlreadyPlacedFor(String localPatronId, String patronRequestId,
		String recordType, String recordNumber) {

		return Mono.from(client.patronHolds(localPatronId))
			.flatMapIterable(holds -> Objects.requireNonNullElse(holds.entries(), List.<SierraPatronHold>of()))
			.filter(hold -> shouldIncludeHold(hold, patronRequestId)
				&& isOnRequestedRecord(hold, recordType, recordNumber))
			.collectList()
			.filter(holds -> !holds.isEmpty())
			.map(holds -> chooseHold(localPatronId, patronRequestId, holds))
			.doOnNext(hold -> log.info("Hold {} for patron request {} is already in {}; not placing another",
				hold.getLocalId(), patronRequestId, getHostLmsCode()));
	}

	/**
	 * Whether a hold could be the one a placement asked for. For an item request, an item hold on a
	 * different item never is: on one Sierra, lenders share the virtual patron and the note, so it is
	 * an earlier lender's hold, and taking it would track the wrong copy. A hold that names no item
	 * (a bib hold Sierra has yet to confirm onto one) is not evidence of another copy and is kept,
	 * as before. A title request is not compared: it becomes an item hold once Sierra picks a copy,
	 * and an item hold does not name its bib, so it matches on the note alone, as before.
	 */
	private static boolean isOnRequestedRecord(SierraPatronHold hold, String recordType, String recordNumber) {
		if (!"i".equals(recordType) || !"i".equals(hold.recordType()) || hold.record() == null) {
			return true;
		}

		return Objects.equals(recordNumber, deRestify(hold.record()));
	}

	private boolean shouldIncludeHold(SierraPatronHold hold, String patronRequestId) {
		log.debug("checking hold {} for patron request {}", getValueOrNull(hold, SierraPatronHold::id), patronRequestId);
		return (hold != null) && (hold.note() != null) && (hold.note().contains(patronRequestId));
	}

	private Mono<LocalRequest> getPatronHoldRequestId(String patronLocalId,
		String recordType, String recordNumber, String patronRequestId) {

		log.debug("getPatronHoldRequestId({}, {} {}, {})", patronLocalId, recordType, recordNumber, patronRequestId);

		return Mono.just(patronLocalId)
			// Ian: TEMPORARY WORKAROUND - Wait for sierra to process the hold and make it
			// visible
			.delayElement( Duration.ofSeconds(getFetchingHoldDelay(getConfig())) )
			.flatMap(id -> Mono.from(client.patronHolds(id)))
			.map(SierraPatronHoldResultSet::entries)
			.doOnNext(entries -> log.debug("{} holds for patron {}", entries.size(), patronLocalId))
			.flatMapMany(Flux::fromIterable)
			// A hold an earlier supplier on this Sierra left for the same request is on another record
			.filter(hold -> shouldIncludeHold(hold, patronRequestId)
				&& isOnRequestedRecord(hold, recordType, recordNumber))
			.collectList()
			.map(filteredHolds -> chooseHold(patronLocalId, patronRequestId, filteredHolds))
			// We should retrieve the item record for the selected hold and store the barcode here
			.onErrorResume(NullPointerException.class, error -> {
				log.debug("NullPointerException occurred when getting Hold: {}", error.getMessage());
				return Mono.error(new RuntimeException("Error occurred when getting Hold"));
			});
	}

	// Informed by
	// https://techdocs.iii.com/sierraapi/Content/zObjects/holdObjectDescription.htm
	private String mapSierraHoldStatusToDCBHoldStatus(String code, String itemId, boolean frozen) {

		if (isEmpty(code)) {
			throw new RuntimeException("Hold from Host LMS \"%s\" has no status code"
				.formatted(getHostLmsCode()));
		}

		return switch (code) {
			// Sierra will not fill a frozen hold until it is thawed, so its item is not confirmed
			case "0" -> ( itemId != null && !frozen ? HostLmsRequest.HOLD_CONFIRMED : HostLmsRequest.HOLD_PLACED );
			case "b" -> HostLmsRequest.HOLD_READY; // Bib ready for pickup
			case "j" -> HostLmsRequest.HOLD_READY; // volume ready for pickup
			case "i" -> HostLmsRequest.HOLD_READY; // Item ready for pickup
			case "t" -> HostLmsRequest.HOLD_TRANSIT; // IN Transit
			case "m" -> HostLmsRequest.HOLD_MISSING;
			default -> code;
		};
	}

	private LocalRequest chooseHold(String localPatronId, String patronRequestId,
		List<SierraPatronHold> filteredHolds) {

		log.debug("chooseHold for patron request {} from {} holds", patronRequestId, filteredHolds.size());

		if (filteredHolds.size() == 1) {

			SierraPatronHold sph = filteredHolds.get(0);

			final var extractedId = deRestify(sph.id());

			String requestedItemId = null;

			if ( ( sph.recordType().equals("i") ) && ( sph.record() != null ) ) {	
				log.info("Found item ID returned by hold.... get the details and set requested item ID to {}", sph.record());
				requestedItemId = deRestify(sph.record());
			}
			final var localStatus = mapSierraHoldStatusToDCBHoldStatus(sph.status().code(), requestedItemId,
				isFrozen(sph));

			// 
			// It's not an error if the hold returns a bib record - that just means that this hold has not yet confirmed
			// Choose hold is about selecting the hold for the request by checking that the note contains the request ID
			// IF it's become an item level hold then we return the selected item ID, but we don't want to throw an exception
			// just because the bib hold has not yet been converted to an item hold
			//
			// else {
			// 	final var errorMessage = "chooseHold returned a record which was NOT an item or record was null %s:%s"
			// 		.formatted(sph.recordType(), sph.record());
			// 	log.warn(errorMessage);
				// Retries are triggered on error signal
			// 	throw new RuntimeException(errorMessage);
			// }

			return LocalRequest.builder()
				.localId(extractedId)
				.localStatus(localStatus)
				.rawLocalStatus(rawHoldStatus(sph))
				.requestedItemId(requestedItemId)
				.build();

		} else if (filteredHolds.size() > 1) {
			throw new RuntimeException("Multiple hold requests found for patron request " + patronRequestId);
		} else {
			throw Problem.builder()
				.withTitle("No holds to process for local patron id: " + localPatronId)
				.withDetail("Match attempted for patron request %s".formatted(patronRequestId))
				.with("filteredHolds", filteredHolds)
				.build();
		}
	}

	// Sierra's v6 spec types frozen as a boolean; this model reads it as text
	private static boolean isFrozen(SierraPatronHold hold) {
		return Boolean.parseBoolean(hold.frozen());
	}

	private static String rawHoldStatus(SierraPatronHold hold) {
		return isFrozen(hold) ? hold.status() + " frozen" : String.valueOf(hold.status());
	}

	private static int convertToInteger(String integer, String parameterDescription) {
		try {
			return parseInt(integer);
		} catch (NumberFormatException e) {
			throw new IllegalArgumentException(
				"Invalid integer value: \"%s\" for parameter \"%s\""
					.formatted(integer, parameterDescription), e);
		}
	}

	private boolean useTitleLevelRequest() {
		return holdPolicyIs("title");
	}

	private boolean useItemLevelRequest() {
		return holdPolicyIs("item");
	}

	private boolean holdPolicyIs(String expectedHoldPolicy) {
		final var actualHoldPolicy = Optional.ofNullable(getConfig())
			.map(config -> config.get("holdPolicy"))
			.orElse("item");

		return actualHoldPolicy.equals(expectedHoldPolicy);
	}

	@Override
	public String getName() {
		return lms.getName();
	}

	@Override
	public boolean isEnabled() {
		return getAsOptionalString(lms.getClientConfig(), "ingest").map(StringUtils::isTrue).orElse(TRUE);
	}

	private UUID uuid5ForBranch(@NotNull final String hostLmsCode, @NotNull final String localBranchId) {
		final String concat = UUID5_PREFIX + ":BRANCH:" + hostLmsCode + ":" + localBranchId;
		return UUIDUtils.nameUUIDFromNamespaceAndString(NAMESPACE_DCB, concat);
	}

	private UUID uuid5ForLocation(@NotNull final String hostLmsCode, @NotNull final String localBranchId,
			@NotNull final String locationCode) {
		final String concat = UUID5_PREFIX + ":LOC:" + hostLmsCode + ":" + localBranchId + ":" + locationCode;
		log.debug("Create uuid5ForLocation {}",concat);
		return UUIDUtils.nameUUIDFromNamespaceAndString(NAMESPACE_DCB, concat);
	}

	private UUID uuid5ForPickupLocation(@NotNull final String hostLmsCode, @NotNull final String locationCode) {
		// ToDo - work out if this shoud be :PL:
		final String concat = UUID5_PREFIX + ":SL:" + hostLmsCode + ":" + locationCode;
		return UUIDUtils.nameUUIDFromNamespaceAndString(NAMESPACE_DCB, concat);
	}

	@Override
	public RawSourceRepository getRawSourceRepository() {
		return rawSourceRepository;
	}

	private ConfigurationRecord mapSierraBranchToBranchConfigurationRecord(BranchInfo bi) {
		final var locations = new ArrayList<LocationRecord>();

		if (bi.locations() != null) {
			for (Map<String, String> sub_location : bi.locations()) {
				// It appears these are not only shelving locations but more general location
				// records attached to the location
				locations.add(new LocationRecord(uuid5ForLocation(lms.getCode(), bi.id(), sub_location.get("code").trim()),
						sub_location.get("code").trim(), sub_location.get("name")));
			}
		}

		return BranchRecord.builder()
			.id(uuid5ForBranch(lms.getCode(), bi.id()))
			.lms(lms)
			.localBranchId(bi.id())
			.branchName(bi.name())
			.lat(bi.latitude() != null ? Float.valueOf(bi.latitude()) : null)
			.lon(bi.longitude() != null ? Float.valueOf(bi.longitude()) : null)
			.subLocations(locations)
			.build();
	}

	private ConfigurationRecord mapSierraPickupLocationToPickupLocationRecord(PickupLocationInfo pli) {
		return PickupLocationRecord.builder()
			.id(uuid5ForPickupLocation(lms.getCode(), pli.code().trim()))
			.lms(lms)
			.code(pli.code().trim())
			.name(pli.name())
			.build();
	}

	private Publisher<ConfigurationRecord> getBranches() {
		final var fields = List.of("name", "address", "emailSource", "emailReplyTo",
			"latitude", "longitude", "locations");

		return Flux.from(asOneCall(client.branches(100, 0, fields)))
			.flatMap(results -> Flux.fromIterable(results.entries()))
			.map(this::mapSierraBranchToBranchConfigurationRecord);
	}

	private Publisher<ConfigurationRecord> getPickupLocations() {
		return Flux.from(asOneCall(client.pickupLocations()))
			.flatMap(Flux::fromIterable)
			.map(this::mapSierraPickupLocationToPickupLocationRecord);
	}

	private Publisher<ConfigurationRecord> getPatronMetadata() {
		return Flux.from(asOneCall(client.patronMetadata()))
			.flatMap(Flux::fromIterable)
			.flatMap(result -> Flux.fromIterable(result.values())
				.flatMap(item -> Mono.just(Tuples.of(item, result.field()))))
			.map(tuple -> mapSierraPatronMetadataToConfigurationRecord(tuple.getT1(), tuple.getT2()));
	}

	private ConfigurationRecord mapSierraPatronMetadataToConfigurationRecord(
		Map<String, Object> rdv, String field) {

		return RefdataRecord.builder()
			.category(field)
			.context(lms.getCode())
			.id(uuid5ForConfigRecord(field, rdv.get("code").toString().trim()))
			.lms(lms)
			.value(rdv.get("code").toString().trim())
			.label(rdv.get("desc").toString())
			.build();
	}

	private UUID uuid5ForConfigRecord(String field, String code) {
		final String concat = UUID5_PREFIX + ":RDV:" + lms.getCode() + ":" + field + ":" + code;
		return UUIDUtils.nameUUIDFromNamespaceAndString(NAMESPACE_DCB, concat);
	}

	private static final int BRANCH_PAGE_SIZE = 100;
	// 50 pages is 5,000 branches, far past any Sierra site; a longer list fails rather than loops
	private static final int MAX_BRANCH_OFFSET = 5_000;

	/**
	 * Every branch page, and the patron metadata. Triggered by an implementer from the tools API,
	 * never on a request path.
	 */
	@Override
	public Mono<ConfigurationReport> checkConfiguration() {
		return Mono.zip(
				emptyWhenUnreadable(MappingVocabulary.LOCATION),
				emptyWhenUnreadable(MappingVocabulary.PATRON_TYPE))
			.map(answers -> new ConfigurationReport(getHostLmsCode(),
				ConfigurationReport.Status.CHECKED, null, List.of(baseUrlCheck(),
					LocationLoanPolicyMap.check(SierraLocationLoanPolicy.SETTING,
						getConfig().get(SierraLocationLoanPolicy.SETTING), SierraLocationLoanPolicy.MATCHING_KEY)),
				List.of(
					ConfigurationReport.vocabulary("Locations", answers.getT1(), "Sierra"),
					ConfigurationReport.vocabulary("Patron types", answers.getT2(), "Sierra"),
					new ConfigurationReport.Vocabulary("Item types", List.of(), false,
						"Sierra's API has no call listing item types"))));
	}

	// Reports a record saved with http before saving refused it; the client goes on using it
	private ConfigurationReport.Check baseUrlCheck() {
		final var scheme = HostLmsSierraApiClient.baseUrlScheme(getConfig());

		return HostLmsSierraApiClient.hasHttpsBaseUrl(getConfig())
			? new ConfigurationReport.Check("base-url", scheme, ConfigurationReport.CheckResult.PRESENT, null)
			: new ConfigurationReport.Check("base-url", scheme, ConfigurationReport.CheckResult.MISSING,
				"Sierra base-url must use https: over http the API key and secret, and patrons' PINs, "
					+ "cross the network unencrypted");
	}

	@Override
	public Mono<List<ConfigurationReport.Entry>> fetchVocabulary(MappingVocabulary vocabulary) {
		return switch (vocabulary) {
			case LOCATION -> allBranches()
				.flatMapIterable(branch -> Optional.ofNullable(branch.locations()).orElse(List.of()).stream()
					.filter(location -> location.get("code") != null)
					.map(location -> new ConfigurationReport.Entry(location.get("code").trim(),
						location.get("name") + " (" + branch.name() + ")"))
					.toList())
				.collectList();
			case PATRON_TYPE -> Flux.from(asOneCall(client.patronMetadata()))
				.flatMapIterable(metadata -> metadata)
				.filter(metadata -> "patronType".equals(metadata.field()))
				.flatMapIterable(metadata -> metadata.values() != null ? metadata.values() : List.of())
				.filter(value -> value.get("code") != null)
				.map(value -> new ConfigurationReport.Entry(metadataCode(value.get("code")),
					Objects.toString(value.get("desc"), null)))
				.collectList();
			case ITEM_TYPE -> Mono.empty();
		};
	}

	private Flux<BranchInfo> allBranches() {
		final var fields = List.of("name", "locations");

		return asOneCall(client.branches(BRANCH_PAGE_SIZE, 0, fields))
			.expand(page -> {
				final var nextOffset = page.start() + page.entries().size();

				if (page.entries().isEmpty() || nextOffset >= page.total()) {
					return Mono.empty();
				}

				if (nextOffset >= MAX_BRANCH_OFFSET) {
					return Mono.error(new IllegalStateException(
						"Sierra reports more than " + MAX_BRANCH_OFFSET + " branches"));
				}

				return asOneCall(client.branches(BRANCH_PAGE_SIZE, nextOffset, fields));
			})
			.flatMapIterable(BranchResultSet::entries);
	}

	// Sierra sends patron type codes as JSON numbers; 3 must read "3", as localPatronType does
	private static String metadataCode(Object code) {
		return code instanceof Number number && number.doubleValue() == number.longValue()
			? Long.toString(number.longValue())
			: code.toString().trim();
	}

	private Mono<List<ConfigurationReport.Entry>> emptyWhenUnreadable(MappingVocabulary vocabulary) {
		return fetchVocabulary(vocabulary)
			.onErrorResume(error -> {
				log.warn("Could not read {} from Sierra at {}", vocabulary, getHostLmsCode(), error);

				return Mono.just(List.of());
			});
	}

	@Override
	public Publisher<ConfigurationRecord> getConfigStream() {

		// II: This is just creating confusion disabling for now
		return Mono.empty();

		// return Flux.from(getBranches())
		// 	.concatWith(getPickupLocations())
		// 	.concatWith(getPatronMetadata());
	}

	public TrackingRecord sierraPatronHoldToTrackingData(SierraPatronHold sph) {
		// log.debug("Convert {}",sph);
		TrackingRecord result = null;
		if (sph.patron().contains("@")) {
			// The patron identifier contains a % - this hold is either a supplier OR a
			// pickup Hold
			if (sph.record().contains("@")) {
				// The record contains a remote reference also - this is a pickup record
				result = PickupTrackingEvent.builder().hostLmsCode(lms.getCode()).build();
			} else {
				// This is a lender hold - shipping an item to a pickup location or direct to a
				// patron home
				result = LenderTrackingEvent.builder().hostLmsCode(lms.getCode()).normalisedRecordType(sph.recordType())
					.localHoldId(deRestify(sph.id())).localPatronReference(deRestify(sph.patron()))
					.localRecordId(deRestify(sph.record())).localHoldStatusCode(sph.status().code())
					.localHoldStatusName(sph.status().name())
					.pickupLocationCode(sph.pickupLocation() != null ? sph.pickupLocation().code() : null)
					.pickupLocationName(sph.pickupLocation() != null ? sph.pickupLocation().name() : null).build();
			}
		} else if (sph.record().contains("@")) {
			// patron does not contain % but record does - this is a request from a remote
			// site to
			// a patron at this system
			result = PatronTrackingEvent.builder().hostLmsCode(lms.getCode()).build();
		} else {
			// Hold record relates to internal activity and can be skipped
			// log.debug("No remote indications for this hold
			// {}/{}/{}",sph.patron(),sph.record(),sph.pickupLocation());
		}
		return result;
	}

	public Publisher<TrackingRecord> getTrackingData() {
		log.debug("getTrackingData");

		final var init = new SierraPatronHoldResultSet(0, 0, new ArrayList<>());

		return Flux.just(init).expand(lastPage -> {
			log.debug("Fetch pages of data from offset {}, total: {}", lastPage.start(), lastPage.total());

			return Mono
				.from(client.getAllPatronHolds(250, lastPage.start() + lastPage.entries().size()))
				.filter(m -> !m.entries().isEmpty()).switchIfEmpty(Mono.empty());

		}).flatMapIterable(SierraPatronHoldResultSet::entries) // <- prefer this to this ->.flatMapIterable(Function.identity())
				// Note to self: *Don't do this* it turns the expand above into an eager hot
				// publisher that will kill the system
				// .onBackpressureBuffer(100, null, BufferOverflowStrategy.ERROR)
				.flatMap(ri -> {
					TrackingRecord tr = sierraPatronHoldToTrackingData(ri);
					if (tr != null)
						return Mono.just(tr);
					else
						return Mono.empty();
				});
	}

	@Override
	public Mono<String> findLocalPatronType(String canonicalPatronType) {

		List<String> contextHierarchy = (List<String>) lms.getClientConfig().get("contextHierarchy");
		if ( contextHierarchy == null )
			contextHierarchy = List.of(getHostLmsCode());

		// Map from DCB-PatronType-e.g.11 to Local, consortial, global
		return referenceValueMappingService.findMappingUsingHierarchy("patronType", "DCB", canonicalPatronType, "patronType", contextHierarchy)
			.map(ReferenceValueMapping::getToValue);
	}

	@Override
	public Mono<String> findCanonicalPatronType(String localPatronType, String localId) {
		return numericPatronTypeMapper.mapLocalPatronTypeToCanonical(
			getHostLmsCode(), localPatronType, localId);
	}

	public Mono<Patron> getPatronByLocalId(String localPatronId) {
		log.debug("getPatronByLocalId({})", localPatronId);

		if (safeParseLong(localPatronId) == null) {
			log.error("GUARD CLAUSE : localPatronId '{}' cannot be parsed as long", localPatronId);

			return Mono.error(patronNotFound(localPatronId, getHostLmsCode()));
		}

		return Mono.from(client.getPatron(Long.valueOf(localPatronId)))
			.flatMap(patronRecord -> sierraPatronMapper.sierraPatronToHostLmsPatron(patronRecord,
				this.lms.getCode()))
			.switchIfEmpty(Mono.error(patronNotFound(localPatronId, getHostLmsCode())));
	}

	private Long safeParseLong(String str) {
		try {
			return Long.parseLong(str);
		} catch (NumberFormatException e) {
			log.debug("NumberFormatException caught for string {} returning null", str);
			return null;
		}
	}

	public Mono<Patron> getPatronByIdentifier(String identifier) {
		log.debug("getPatronByIdentifier at {}", getHostLmsCode());

		final var tag = getPatronSearchTag(getConfig());

		// When the tag has not been set in the Host LMS for patron search we default to finding patron by local ID
		if (isEmpty(tag)) {
			log.warn("getPatronByIdentifier, no \"{}\" configuration value found", PATRON_SEARCH_TAG.getName());
			log.info("getPatronByIdentifier at {} using local id", getHostLmsCode());

			return getPatronByLocalId(identifier)
				.switchIfEmpty(Mono.error(patronNotFound(identifier, getHostLmsCode())));
		}

		log.info("getPatronByIdentifier at {} using tag {}", getHostLmsCode(), tag);
		return patronFind(tag, identifier)
			.switchIfEmpty(Mono.error(patronNotFound(identifier, getHostLmsCode())));
	}

	public Mono<Patron> getPatronByUsername(String username) {
		log.debug("getPatronByUsername at {}", getHostLmsCode());
		// This is complicated because in sierra, users log on by different fields - some systems are
		// configured to have users log in by barcode, and others use uniqueId. Here we're going to try a
		// belt and braces approach and look up by UniqueId first, then Barcode
		return patronFind("u", username)
			.switchIfEmpty(Mono.defer(() -> patronFind("b", username)));
	}

	@Override
	public Mono<Integer> countHoldsForPatron(String localPatronId) {
		log.debug("countHoldsForPatron({})", localPatronId);

		return Mono.from(client.patronHolds(localPatronId))
			.map(SierraPatronHoldResultSet::total)
			// An error here must not be reported as a count of zero
			.doOnError(error -> log.warn("Could not count holds for patron {} at {}",
				localPatronId, getHostLmsCode(), error))
			.onErrorResume(error -> Mono.empty());
	}

	@Override
	public Mono<Patron> updatePatron(String localPatronId, String patronType) {
		log.debug("updatePatron localPatronId {} patronType {}", localPatronId, patronType);

		final var parsedPatronType = parseInt(patronType);
		PatronPatch patronPatch = PatronPatch.builder().patronType(parsedPatronType).build();

		return Mono.from(client.updatePatron(Long.valueOf(localPatronId), patronPatch))
			.doOnSuccess(__ -> log.info("Patron successfully updated."))
			.then(Mono.defer(() -> getPatronByLocalId(localPatronId)))
			.doOnError(error -> log.error("Error updating patron: {}", error.getMessage()));
	}

	public Mono<HostLmsRequest> sierraPatronHoldToHostLmsHold(SierraPatronHold sierraHold) {
		log.debug("sierraHoldToHostLmsHold({})", getValueOrNull(sierraHold, SierraPatronHold::id));

		if ((sierraHold == null) || (sierraHold.id() == null)) {
			return Mono.just(new HostLmsRequest());
		}

		final var holdId = deRestify(sierraHold.id());

		final var requestedItemId = (sierraHold.recordType() != null) && (sierraHold.recordType().equals("i"))
			? deRestify(sierraHold.record())
			: null;

		// Map the hold status into a canonical value
		final var status = sierraHold.status() != null
			? mapSierraHoldStatusToDCBHoldStatus(sierraHold.status().code(), requestedItemId, isFrozen(sierraHold))
			: "";

		final var rawStatus = sierraHold.status() != null ? rawHoldStatus(sierraHold) : null;

		if (requestedItemId == null) {
			return Mono.just(HostLmsRequest.builder().localId(holdId).status(status).rawStatus(rawStatus).build());
		}

		return getItem(HostLmsItem.builder().localId(requestedItemId).localRequestId(holdId).build())
			.map(item -> HostLmsRequest.builder().localId(holdId)
				.status(status).rawStatus(rawStatus)
				.requestedItemId(requestedItemId).requestedItemBarcode(item.getBarcode())
				.build());
	}

	@Override
	public Mono<HostLmsRequest> getRequest(HostLmsRequest request) {

		final var localRequestId = getValueOrNull(request, HostLmsRequest::getLocalId);

		log.debug("getRequest({})", localRequestId);

		return parseLocalRequestId(localRequestId)
			.flatMap(id -> Mono.from(client.getHold(id)))
			.flatMap(this::sierraPatronHoldToHostLmsHold)
			.defaultIfEmpty(new HostLmsRequest(localRequestId, "MISSING"));
	}

	private Mono<Long> parseLocalRequestId(String localRequestId) {
		try {
			Long parsedLocalRequestId = Long.valueOf(localRequestId);
			return Mono.just(parsedLocalRequestId);
		} catch (NumberFormatException e) {
			return Mono.error(new NumberFormatException("Cannot convert localRequestId: " + localRequestId + " to a Long type."));
		} catch (NullPointerException e) {
			return Mono.error(new NullPointerException("Cannot use null localRequestId to fetch local request."));
		}
	}

	// II: We need to talk about this in a review session
	@Override
	public Mono<String> updateItemStatus(HostLmsItem hostLmsItem, CanonicalItemState crs) {

		final var itemId = getValueOrNull(hostLmsItem, HostLmsItem::getLocalId);

		log.debug("updateItemStatus({},{})", itemId, crs);

		// Guard clause for NullPointerException DCB-1398
		if (CanonicalItemState.COMPLETED.equals(crs)) {
			log.info("GUARD CLAUSE : " + getName() + " cannot update item status for CanonicalItemState.COMPLETED");

			return Mono.just("OK");
		}

		// See
		// https://documentation.iii.com/sierrahelp/Content/sril/sril_records_fixed_field_types_item.html#Standard
		// In Sierra "-" == AVAILABLE, !=ON_HOLDSHELF, $=BILLED PAID, m=MISSING,
		// n=BILLED NOT PAID, z=CL RETURNED, o=Lib Use Only, t=In Transit
		// # - RECEIVED
		String status = switch (crs) {
			case TRANSIT -> "t";
			case OFFSITE -> "@";
			case AVAILABLE -> "-";
			case RECEIVED -> "#";
			default -> null;
		};

		if (status != null) {
			final var messages = new ArrayList<String>();
			final var var_fields = new ArrayList<VarField>();
			var_fields.add(
				VarField.builder()
					.fieldTag("m")
					.content("") // 2024-03-09 trying "" instead of "-" to clear the message
					.build()
			);

			final var ip = ItemPatch.builder()
				.status(status)
				// .itemMessage("-") - 21-01-2024 TA asked to have this field (Sierra FixedField) NOT updated by this call
				.messages(messages)
				.varFields(var_fields) // - 21-01-2024 Trying this instead to clear in transit status
				.build();

			return Mono.from(client.updateItem(itemId, ip))
				.thenReturn("OK");
		} else {
			log.warn("Update item status requested for {} and we don't have a sierra translation for that", crs);
			return Mono.error(new NullPointerException("Could not update item "+itemId+" status for hostlms: "+getHostLms().getName()));
		}
	}

	public Mono<String> updateItem(String itemId,ItemPatch itemPatch) {

		return Mono.from(client.updateItem(itemId, itemPatch))
			.doOnSuccess(__ -> log.info("Item successfully updated."))
			.doOnError(error -> log.error("Error updating item: {}", error.getMessage()))
			.thenReturn(itemId);
	}

	private HostLmsItem sierraItemToHostLmsItem(SierraItem item) {
		log.debug("convert item {} to HostLmsItem", item.getId());

		final var status = item.getStatus();

		if ((status == null) || (item.getBarcode() == null) || (item.getId() == null)) {
			log.warn("Sierra item {} has no status, barcode or id", item.getId());
		}

		final var deleted = getValue(item, SierraItem::getDeleted, false);

		// A deleted item keeps the status code it had, which can read available
		final var resolvedStatus = deleted ? "MISSING"
			: SierraItemStatus.circulationStatus(getValueOrNull(status, Status::getCode),
				getValueOrNull(status, Status::getDuedate));

		final var renewalCount = determineLocalRenewalCount(item.getFixedFields());
		// Sierra returns a list of bibIds. We typically just need the first one.
		final String bibId = item.getBibIds() != null && item.getBibIds().length > 0
			? item.getBibIds()[0]
			: null;

		return HostLmsItem.builder()
			.localId(item.getId())
			.barcode(item.getBarcode())
			.status(resolvedStatus)
			.rawStatus(getValue(status, Status::getCode, null))
			.renewalCount(renewalCount)
			// The status block this method reads to decide LOANED carries the due date
			.dueDate(DueDates.parse(getValue(status, Status::getDuedate, null)))
			.holdCount(item.getHoldCount())
			.bibId(bibId)
			.build();
	}



	private Integer determineLocalRenewalCount(Map<Integer, FixedField> fixedFields) {
		// The number of times the item has been renewed by the patron who currently has the item checked out.
		// https://documentation.iii.com/sierrahelp/Default.htm#sril/sril_records_fixed_field_types_item.html
		final var FIXED_FIELD_71 = 71;

		log.info("Attempting to determine renewal count from: {}", fixedFields);

		int localRenewalCount = 0;

		if (fixedFields != null) {
			final var fixedField71 = fixedFields.get(FIXED_FIELD_71);
			if (fixedField71 != null) {
				Object fieldValue = fixedField71.getValue();
				if ( fieldValue instanceof Integer value) {
					log.info("Found renewal counter : {} assigned to {}",fixedField71.getValue(),value);
					localRenewalCount = value;
				}
				else if ( fieldValue instanceof Long value) {
					log.info("Found renewal counter : {} assigned to {}",fixedField71.getValue(),value);
					localRenewalCount = value.intValue();
				}
				else if ( fieldValue instanceof String value) {
					log.info("Found renewal counter : {} assigned to {}",fixedField71.getValue(),value);
					localRenewalCount = Integer.parseInt(value);
				}
				else {
					log.warn("fixedField71 did not contain an Integer: {}",fieldValue.getClass().getName());
				}
			}
			else {
				log.warn("GET fixedField71 returned null");
			}
		}

		// DCB's own renewal block hides how many times the copy was renewed
		return localRenewalCount == DCB_RENEWAL_BLOCK ? null : localRenewalCount;
	}

	@Override
	public Mono<HostLmsItem> getItem(HostLmsItem hostLmsItem) {

		final var localItemId = parseLocalItemId(hostLmsItem.getLocalId());
		final var localRequestId = hostLmsItem.getLocalRequestId();

		log.debug("getItem({}, {})", localItemId, localRequestId);

		return readItem(localItemId)
			.defaultIfEmpty(HostLmsItem.builder()
				.localId(localItemId)
				.status("MISSING")
				.build());
	}

	/** One call to Sierra however many times its client retries it: see {@link UnansweredCalls#asOneCall}. */
	private <T> Mono<T> asOneCall(Publisher<T> call) {
		return UnansweredCalls.asOneCall(getHostLmsCode(), Mono.from(call));
	}

	// Empty when Sierra has no item with this id
	private Mono<HostLmsItem> readItem(String localItemId) {
		return asOneCall(client.getItem(localItemId, String.join(",", SIERRA_ITEM_FIELDS)))
			.map(this::sierraItemToHostLmsItem)
			.flatMap(this::addTitleHoldsWhenTheyBlockRenewal);
	}

	// A record DCB has just created reads as not found until Sierra catches up; it is never a missing record
	private <T> Mono<T> readBackCreated(String recordType, String localId, Supplier<Mono<T>> read) {
		return Mono.defer(read)
			.switchIfEmpty(Mono.error(() -> new CreatedRecordNotReadableException(recordType, localId, getHostLmsCode())))
			.retryWhen(createdRecordReadBack());
	}

	static class CreatedRecordNotReadableException extends RuntimeException {
		CreatedRecordNotReadableException(String recordType, String localId, String hostLmsCode) {
			super("Sierra at %s created %s %s but it could not be read back after %d retries"
				.formatted(hostLmsCode, recordType, localId, CREATED_RECORD_READ_BACK_RETRIES));
		}
	}

	private Mono<HostLmsItem> addTitleHoldsWhenTheyBlockRenewal(HostLmsItem item) {
		final var setting = RENEWAL_BLOCKING_HOLDS_PROPERTY.getOptionalValueFrom(getConfig(), ITEM_HOLDS);
		final var unfilledOnly = RenewalBlockingHolds.TITLE_UNFILLED.equals(setting);
		final var perCopy = RenewalBlockingHolds.TITLE_PER_COPY.equals(setting);

		if (!(TITLE_HOLDS.equals(setting) || unfilledOnly || perCopy)
			|| !ITEM_LOANED.equals(item.getStatus()) || item.getBibId() == null) {

			return Mono.just(item);
		}

		// An unread title count must not fail the item read, or tracking of the loan stops with it
		return Mono.from(client.getBibHoldCount(item.getBibId()))
			.flatMap(bib -> unfilledOnly ? titleHoldsLeftForThisCopy(item, bib.holdCount())
				: perCopy ? titleHoldsBeyondTheRatio(item, bib.holdCount())
				: Mono.just(bib.holdCount() == null ? 0 : bib.holdCount()))
			.map(titleHolds -> addBibHoldsToItemHolds(item, titleHolds))
			.switchIfEmpty(Mono.defer(() -> withoutTitleHolds(item)))
			.onErrorResume(error -> withoutTitleHolds(item));
	}

	// Falls back to the copy's own holds, so a hold on the copy still blocks a renewal. Alarmed: the
	// library chose title holds and is not getting them
	private Mono<HostLmsItem> withoutTitleHolds(HostLmsItem item) {
		log.warn("SIERRA_TITLE_HOLDS_UNREAD :: Host: {} bib {} could not be read, so its title holds were not counted",
			getHostLmsCode(), item.getBibId());

		return raiseHarvestAlarm("SIERRA_TITLE_HOLDS_UNREAD", "bibs", item.getBibId())
			.thenReturn(item);
	}

	/**
	 * Title holds that this copy is needed for: those the library's other copies on the shelf will not fill
	 * first. Read only when the title has holds; if its copies cannot be read, every title hold counts.
	 */
	private Mono<Integer> titleHoldsLeftForThisCopy(HostLmsItem item, @Nullable Integer bibHoldCount) {
		return titleHoldsBeyond(item, bibHoldCount, copies -> (int) copies.stream()
			.filter(copy -> !Objects.equals(copy.getId(), item.getLocalId()))
			.filter(SierraLmsClient::isOnTheShelfAndFree)
			.count());
	}

	/**
	 * Title holds beyond the library's chosen number for each copy it has whose status is one that counts,
	 * this copy included. Without a valid number or list, or if the copies cannot be read, every title hold
	 * counts.
	 */
	private Mono<Integer> titleHoldsBeyondTheRatio(HostLmsItem item, @Nullable Integer bibHoldCount) {
		final var perCopy = RenewalBlockingHolds.titleHoldsPerCopy(getConfig());
		final var statusesThatCount = RenewalBlockingHolds.copyStatusesFrom(
			getConfig().get(RenewalBlockingHolds.COPY_STATUSES_KEY), COPY_STATUSES_THAT_COUNT);

		if (perCopy.isEmpty() || statusesThatCount.isEmpty()) {
			log.warn("{} on {} has no valid {} or {}; counting every title hold", RenewalBlockingHolds.TITLE_PER_COPY,
				getHostLmsCode(), RenewalBlockingHolds.PER_COPY_KEY, RenewalBlockingHolds.COPY_STATUSES_KEY);

			return Mono.just(bibHoldCount == null ? 0 : bibHoldCount);
		}

		return titleHoldsBeyond(item, bibHoldCount, copies -> perCopy.getAsInt() * (int) copies.stream()
			.filter(copy -> hasStatusIn(copy, statusesThatCount.get()))
			.count());
	}

	private Mono<Integer> titleHoldsBeyond(HostLmsItem item, @Nullable Integer bibHoldCount,
		ToIntFunction<List<services.k_int.interaction.sierra.items.SierraItem>> holdsTheCopiesTake) {

		final int titleHolds = bibHoldCount == null ? 0 : bibHoldCount;

		if (titleHolds == 0) {
			return Mono.just(0);
		}

		return asOneCall(client.items(params -> params
				.deleted(false)
				.bibIds(List.of(item.getBibId()))
				.limit(TITLE_COPIES_READ_LIMIT)
				.fields(List.of("id", "status", "holdCount"))))
			.map(ResultSet::getItems)
			.map(copies -> Math.max(0, titleHolds - holdsTheCopiesTake.applyAsInt(copies)))
			.switchIfEmpty(Mono.defer(() -> everyTitleHoldCounts(item, titleHolds, null)))
			.onErrorResume(error -> everyTitleHoldCounts(item, titleHolds, error));
	}

	private Mono<Integer> everyTitleHoldCounts(HostLmsItem item, int titleHolds, @Nullable Throwable error) {
		log.warn("SIERRA_TITLE_COPIES_UNREAD :: Host: {} copies of bib {} could not be read; counting every title hold",
			getHostLmsCode(), item.getBibId(), error);

		return raiseHarvestAlarm("SIERRA_TITLE_COPIES_UNREAD", "bibs", item.getBibId())
			.thenReturn(titleHolds);
	}

	private static boolean hasStatusIn(services.k_int.interaction.sierra.items.SierraItem copy, Set<String> codes) {
		final var status = copy.getStatus();

		return status != null && status.getCode() != null && codes.contains(status.getCode());
	}

	// Sierra "-" with no due date is on the shelf; a hold on the copy itself means it is spoken for
	private static boolean isOnTheShelfAndFree(services.k_int.interaction.sierra.items.SierraItem copy) {
		final var status = copy.getStatus();

		return status != null && "-".equals(status.getCode()) && status.getDuedate() == null
			&& (copy.getHoldCount() == null || copy.getHoldCount() == 0);
	}

	/**
	 * The one place a Sierra copy's hold count takes in its title's. Sierra's bib holdCount counts
	 * title-level holds only and is omitted when there are none (measured 29 Nov 2026), so the two
	 * are added, and an absent count is none.
	 */
	private static HostLmsItem addBibHoldsToItemHolds(HostLmsItem item, @Nullable Integer bibHoldCount) {
		final int titleHolds = bibHoldCount == null ? 0 : bibHoldCount;

		item.setTitleHoldCount(titleHolds);

		if (item.getHoldCount() != null) {
			item.setHoldCount(item.getHoldCount() + titleHolds);
		} else if (titleHolds > 0) {
			// The copy's own count is unknown, but its title's holds are enough to block
			item.setHoldCount(titleHolds);
		}

		return item;
	}

	private String parseLocalItemId(String localItemId) {
		if (localItemId == null) {
			throw new NullPointerException("Cannot use null localItemId to fetch local item.");
		}
		return localItemId;
	}

	// WARNING We might need to make this accept a patronIdentity - as different
	// systems might take different ways to identify the patron
	@Override
	public Mono<String> checkOutItemToPatron(CheckoutItemCommand checkout) {

		final var itemId = getValueOrNull(checkout, CheckoutItemCommand::getItemId);
		final var localRequestId = getValueOrNull(checkout, CheckoutItemCommand::getLocalRequestId);
		final var patronBarcode = getValueOrNull(checkout, CheckoutItemCommand::getPatronBarcode);
		// The configured PIN is the virtual patron's; a library's own patron is sent no PIN at all
		final var patronPin = checkout.isVirtualPatron() ? getVirtualPatronPin(getConfig()) : null;

		if (itemId == null) {
			return Mono.error(new MissingParameterException("itemId"));
		}

		if (localRequestId == null) {
			log.warn("checkOutItemToPatron: localRequestId is null");
		}

		if (patronBarcode == null || patronBarcode.isEmpty()) {
			return Mono.error(new MissingParameterException("patronBarcode"));
		}

		if (checkout.isVirtualPatron() && patronPin == null) {
			log.warn("Virtual patron pin not configured for HostLMS {}", lms.getCode());
		}

		log.debug("checkOutItemToPatron item {} for request {}", itemId, localRequestId);
		
		final var hostLmsItem = HostLmsItem.builder().localId(itemId).build();
		final var knownItemBarcode = getValueOrNull(checkout, CheckoutItemCommand::getItemBarcode);

		// Read first: the status the item had is what a refused checkout puts back
		return readItem(itemId)
			.switchIfEmpty(Mono.error(() -> new IllegalStateException(
				"Sierra at " + getHostLmsCode() + " has no item " + itemId + " to check out")))
			.flatMap(before -> {
				final var itemBarcode = knownItemBarcode != null ? knownItemBarcode : before.getBarcode();

				if (itemBarcode == null) {
					return Mono.error(new MissingParameterException("itemBarcode"));
				}

				// Sierra checkout operation uses patron barcode and item barcode
				return updateItemStatus(hostLmsItem, AVAILABLE)
					.then(Mono.defer(() -> Mono.from(client.checkOutItemToPatron(itemBarcode, patronBarcode, patronPin))))
					.onErrorResume(refusal -> putStatusBackAfterRefusedCheckout(itemId, before.getRawStatus(), refusal));
			})
			.thenReturn("OK");
	}

	/**
	 * The checkout set the item to available ('-') first, and a refusal must not leave it reading
	 * as available. The item message cleared with that status is not put back, and the error
	 * says so.
	 * <p>
	 * An error is not always a refusal: a timeout or a server error can come after Sierra made the
	 * loan. The item is read again first, and a status is put back only when it shows no loan; when
	 * it cannot be read the item is left as it is, since a loan must not be overwritten.
	 */
	private Mono<LinkResult> putStatusBackAfterRefusedCheckout(String itemId, @Nullable String previousStatus,
		Throwable refusal) {

		if (previousStatus == null || "-".equals(previousStatus)) {
			return Mono.error(refusal);
		}

		return readItem(itemId)
			.map(after -> ITEM_LOANED.equals(after.getStatus()) || after.getDueDate() != null)
			.onErrorResume(readFailure -> {
				log.warn("Could not read item {} at {} after a failed checkout; leaving its status as it is",
					itemId, getHostLmsCode(), readFailure);

				return Mono.just(true);
			})
			.defaultIfEmpty(true)
			.flatMap(mayBeOnLoan -> {
				if (mayBeOnLoan) {
					log.warn("Checkout of item {} at {} failed but the item may be on loan; not setting status {} back",
						itemId, getHostLmsCode(), previousStatus);

					return Mono.<LinkResult>error(refusal);
				}

				return setStatusBack(itemId, previousStatus, refusal);
			});
	}

	private Mono<LinkResult> setStatusBack(String itemId, String previousStatus, Throwable refusal) {
		return Mono.from(client.updateItem(itemId, ItemPatch.builder().status(previousStatus).build()))
			.then(Mono.<LinkResult>error(() -> new CheckoutRefusedException(refusal, itemId, getHostLmsCode(),
				previousStatus)))
			.onErrorResume(error -> !(error instanceof CheckoutRefusedException), restoreFailure -> {
				log.warn("Could not set item {} at {} back to status {} after a refused checkout",
					itemId, getHostLmsCode(), previousStatus, restoreFailure);

				return Mono.error(refusal);
			});
	}

	static class CheckoutRefusedException extends RuntimeException {
		CheckoutRefusedException(Throwable refusal, String itemId, String hostLmsCode, String restoredStatus) {
			super("%s. Item %s at %s was set back to status '%s'; its item message was not restored"
				.formatted(refusal.getMessage(), itemId, hostLmsCode, restoredStatus), refusal);
		}
	}

	@Override
	public Mono<String> deleteItem(DeleteCommand deleteCommand) {
		final var id = getValueOrNull(deleteCommand, DeleteCommand::getItemId);

		log.debug("deleteItem({})", id);

		return Mono.from(client.deleteItem(id))
			.onErrorResume(SierraRecordOnHoldProblem.class, onHold -> withHoldCount(onHold,
				readItem(id).mapNotNull(HostLmsItem::getHoldCount)))
			.thenReturn("OK");
	}

	@Override
	public Mono<String> deleteBib(String id) {
		log.debug("deleteBib({})", id);

		return Mono.from(client.deleteBib(id))
			.onErrorResume(SierraRecordOnHoldProblem.class, onHold -> withHoldCount(onHold,
				Mono.from(client.getBibHoldCount(id)).mapNotNull(BibHoldCount::holdCount)))
			.thenReturn("OK");
	}

	// Only on a refused delete: the count tells staff how many holds to look for. Sierra has no call
	// that lists the holds on an item or bib, so their ids cannot be given.
	private static <T> Mono<T> withHoldCount(SierraRecordOnHoldProblem onHold, Mono<Integer> holdCount) {
		return holdCount
			.map(onHold::withHoldCount)
			.onErrorResume(countFailure -> {
				log.warn("Could not count the holds on {} {}", onHold.getRecordType(), onHold.getLocalId(), countFailure);
				return Mono.empty();
			})
			.defaultIfEmpty(onHold)
			.flatMap(Mono::error);
	}

	@Override
  public Mono<String> deleteHold(DeleteCommand deleteCommand) {

		final var id = getValueOrNull(deleteCommand, DeleteCommand::getRequestId);

		log.debug("deleteHold({})", id);

		return Mono.from(client.deleteHold(id)).thenReturn("OK");
	}

	@Override
	public Set<VirtualPatronRemoval> virtualPatronRemovals() {
		return Set.of(VirtualPatronRemoval.DELETE);
	}

  @Override
  public Mono<String> deletePatron(String id) {
		log.info("Sierra delete patron {}",id);
		return Mono.from(client.deletePatron(id)).thenReturn("OK").defaultIfEmpty("ERROR");
  }

	@Override
	public ProcessStateService getProcessStateService() {
		return this.processStateService;
	}

	@Override
	public PublisherState mapToPublisherState(Map<String, Object> current_state) {
		PublisherState generator_state = new PublisherState(current_state);
		log.info("backpressureAwareBibResultGenerator - state=" + current_state + " lmsid=" + lms.getId() + " thread="
				+ Thread.currentThread().getName());

		// If we have a recorded highest record timestampe, reconstitute it here
		String highest_record_timestamp_as_str = (String) current_state.get("highest_record_timestamp");
		if ( highest_record_timestamp_as_str != null ) {
			generator_state.highest_record_timestamp = Long.parseLong(highest_record_timestamp_as_str);
		}

		String cursor = (String) current_state.get("cursor");
		if (cursor != null) {
			log.debug("Cursor: " + cursor);
			String[] components = cursor.split(":");

			if (components[0].equals("bootstrap")) {
				// Bootstrap cursor is used for the initial load where we need to just page
				// through everything
				// from day 0
				generator_state.offset = parseInt(components[1]);
				log.info("Resuming bootstrap for " + lms.getName() + " at offset " + generator_state.offset);
			} else if (components[0].equals("deltaSince")) {
				// Delta cursor is used after the initial bootstrap and lets us know the point
				// in time
				// from where we need to fetch records
				generator_state.sinceMillis = Long.parseLong(components[1]);
				generator_state.since = Instant.ofEpochMilli(generator_state.sinceMillis);
				if (components.length == 3) {
					// We're recovering from an interuption whilst processing a delta
					generator_state.offset = parseInt(components[2]);
				}
				log.info("Resuming delta at timestamp " + generator_state.since + " offset=" + generator_state.offset + " name="
						+ lms.getName());
			}
		} else {
			log.info("Start a fresh ingest");
		}

		// Make a note of the time before we start
		generator_state.request_start_time = System.currentTimeMillis();
		log.debug("Create generator: name={} offset={} since={}", lms.getName(), generator_state.offset,
				generator_state.since);

		return generator_state;
	}

	private static RuntimeException patronNotFound(String localId, String hostLmsCode) {
		return new PatronNotFoundInHostLmsException(localId, hostLmsCode);
	}

	@Override
	public @NonNull String getClientId() {

		// Uri "toString" behaviour will sometimes return the string provided at initialization.
		// While this is OK for general operation, we need to compare values here. Resolving a relative URI
		// will force the toString method to construct a new string representation, meaning it's more comparable.
		return qualifySystemIdentity(HostLmsSierraApiClient.serverRootUriFor(lms.getClientConfig()).toString());
	}

	public R2dbcOperations getR2dbcOperations() {
		return r2dbcOperations;
	}

	@Override
	@NonNull
	public BibResult convertSourceToInternalType(@NonNull SourceRecord source) {
		return conversionService.convertRequired(source.getSourceRecordData(), BibResult.class);
	}

  @Override
  public Mono<Void> preventRenewalOnLoan(PreventRenewalCommand prc) {
		// Item fixed field 71 contains the renewal count https://techdocs.iii.com/sierraapi/Content/zObjects/itemObjectDescription.htm?Highlight=renew
		log.info("Sierra prevent renewal of item {} for request {}", prc.getItemId(), prc.getRequestId());

		if ( prc.getItemId() == null )
			throw new RuntimeException("Prevent Renewal command had null itemId for request " + prc.getRequestId());

		final var fixedFields = Map.of(
            71, FixedField.builder().label("No. of Renewals").value(String.valueOf(DCB_RENEWAL_BLOCK)).build());
            // 75, FixedField.builder().label("Recall date").value("&").build());

		final var itemPatch = ItemPatch.builder()
            .fixedFields(fixedFields)
            .build();

		return updateItem(prc.getItemId(), itemPatch)
			.then();
  }

	/**
	 * Reads the token's own details, which proves the key and secret. The version is the API DCB
	 * speaks: Sierra's release is not published at a documented path.
	 */
	public Mono<PingResponse> ping() {
		final var start = Instant.now();
		final var versionInfo = getHostSystemType() + " API " + getHostSystemVersion();

		return Mono.from(client.getTokenInfo())
			.map(tokenInfo -> PingResponse.ok(getHostLmsCode(), versionInfo,
				Duration.between(start, Instant.now()), tokenFacts(tokenInfo)))
			.onErrorResume(error -> Mono.just(PingResponse.error(getHostLmsCode(), versionInfo,
				error.getMessage(), error, Duration.between(start, Instant.now()))));
	}

	/**
	 * The permission each Sierra operation DCB calls requires, from the per-operation
	 * authorizations in Sierra's v6 API specification.
	 */
	static final Set<String> PERMISSIONS_DCB_USES = Set.of(
		"Bibs_List", "Bibs_Read", "Bibs_Create", "Bibs_Update", "Bibs_Delete",
		"Items_List", "Items_Read", "Items_Create", "Items_Update", "Items_Delete", "Items_Filter",
		"Items_Checkouts_Read",
		"Branches_List", "Branches_PickupLocations_List",
		"Patrons_Metadata_Read", "Patrons_Find", "Patrons_Filter", "Patrons_Validate",
		"Patrons_Read", "Patrons_Create", "Patrons_Update", "Patrons_Delete",
		"Holds_List", "Patrons_Hold_List", "Patrons_Hold_Read", "Patrons_Hold_Request_Create",
		"Patrons_Hold_Delete",
		"Patrons_Checkouts_Create", "Patrons_Checkouts_Renew", "Patrons_Checkouts_Delete");

	// Reported, not enforced: no recorded token-info response shows that its permission
	// strings use the specification's names, and a mismatch would fail every Sierra host
	private static Map<String, Object> tokenFacts(TokenInfo tokenInfo) {
		final var granted = new TreeSet<String>();

		for (var role : Objects.requireNonNullElse(tokenInfo.getRoles(), List.<TokenInfoRole>of())) {
			granted.addAll(Objects.requireNonNullElse(role.getPermissions(), List.of()));
		}

		final var missing = new TreeSet<>(PERMISSIONS_DCB_USES);
		missing.removeAll(granted);

		final var facts = new HashMap<String, Object>();
		facts.put("grantedPermissions", List.copyOf(granted));
		facts.put("missingPermissions", List.copyOf(missing));

		if (tokenInfo.getExpiresIn() != null) {
			facts.put("tokenExpiresInSeconds", tokenInfo.getExpiresIn());
		}

		return facts;
	}

	public String getHostSystemType() {
		return "SIERRA";
	}

	// The client's root is /iii/sierra-api/v6/
	public String getHostSystemVersion() {
		return "v6";
	}

	@Override
	public boolean canSeeVirtualItemsByBarcode() {
		return true;
	}

	@Override
	public Mono<HostLmsItem> getItemByBarcode(String barcode) {
		log.debug("Fetching Sierra item by barcode from {}", getHostLmsCode());

		final var queryEntry = QueryEntry.buildItemBarcodeQuery(barcode);

		return Mono.from(client.itemsQuery(0, 1, queryEntry))
			.flatMap(queryResultSet -> {
				var entries = queryResultSet.getEntries();
				if (entries == null || entries.isEmpty()) {
					log.warn("No item found in Sierra {} for the barcode", getHostLmsCode());
					return Mono.empty();
				}
				// Annoyingly this just gets you the link
				// So it has to be a two step process

				String itemLink = entries.get(0).getLink();
				String itemId = deRestify(itemLink);

				log.debug("Extracted item ID {} for the barcode", itemId);

				return getItem(HostLmsItem.builder().localId(itemId).build());
			})
			.doOnError(e -> log.error("Failed to fetch item by barcode from Sierra {}: {}", getHostLmsCode(), e.getMessage()));
	}

	public String getHostLmsCode() {
    String result = lms.getCode();
    if ( result == null ) {
      log.warn("getCode from hostLms returned NULL : {}",lms);
    }
    return result;
  }

	/**
	 * Keeps a virtual patron DCB has found usable. Its expiry is extended when it falls within 30
	 * days, so that DCB's virtual patrons do not all lapse together. The configured virtual patron
	 * PIN is set as well: a virtual patron made before the PIN was configured has none, and every
	 * checkout to it is refused. Sierra never returns a PIN, so DCB cannot tell whether it is
	 * already set; it is sent on every find while one is configured.
	 */
	private Mono<Patron> keepVirtualPatronUsable(Patron patron) {
		return extendExpiry(patron)
			.flatMap(this::setVirtualPatronPin);
	}

	private Mono<Patron> extendExpiry(Patron patron) {
		if (!expiresWithin30Days(patron)) {
			return Mono.just(patron);
		}

		final var newExpiry = LocalDate.now(ZoneOffset.UTC).plusDays(120);

		// The update answers with no body: the patron is emitted once the write has completed
		return Mono.from(client.updatePatron(Long.valueOf(patron.getFirstLocalId()),
				PatronPatch.builder().expirationDate(newExpiry.toString()).build()))
			.then(Mono.fromSupplier(() -> {
				log.debug("Extended Sierra virtual patron {} at {} to {}",
					patron.getFirstLocalId(), getHostLmsCode(), newExpiry);

				return patron.setExpiryDate(Date.from(newExpiry.atStartOfDay(ZoneOffset.UTC).toInstant()));
			}))
			.onErrorResume(e -> {
				log.error("Failed to extend Sierra virtual patron {} at {}",
					patron.getFirstLocalId(), getHostLmsCode(), e);

				// An already expired patron whose renewal failed will be rejected by XCirc
				// with an error that names the item rather than the patron. Fail here,
				// where the cause is known, rather than placing a hold we know will be denied.
				if (patron.getExpiryDate() != null && patron.getExpiryDate().before(new Date())) {
					return Mono.error(Problem.builder()
						.withTitle("Virtual patron has expired and could not be renewed")
						.withDetail(e.getMessage())
						.with("hostLmsCode", getHostLmsCode())
						.with("localPatronId", patron.getFirstLocalId())
						.with("expiryDate", String.valueOf(patron.getExpiryDate()))
						.build());
				}

				// Not yet expired - the update can be retried on the next request
				return Mono.just(patron);
			});
	}

	// Its own write: a PIN this Sierra's PIN rules refuse must not stop the expiry write above
	private Mono<Patron> setVirtualPatronPin(Patron patron) {
		final var pin = getVirtualPatronPin(getConfig());

		if (pin == null) {
			return Mono.just(patron);
		}

		return Mono.from(client.updatePatron(Long.valueOf(patron.getFirstLocalId()),
				PatronPatch.builder().pin(pin).build()))
			.thenReturn(patron)
			.onErrorResume(e -> {
				log.warn("Could not set the virtual patron PIN on Sierra patron {} at {}",
					patron.getFirstLocalId(), getHostLmsCode(), e);

				return Mono.just(patron);
			});
	}

	private static boolean expiresWithin30Days(Patron patron) {
		return patron.getExpiryDate() != null
			&& patron.getExpiryDate().toInstant().isBefore(Instant.now().plus(30, ChronoUnit.DAYS));
	}
}
