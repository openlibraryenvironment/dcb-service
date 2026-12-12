package org.olf.dcb.request.resolution;

import static java.util.Collections.emptyList;
import static java.util.Optional.of;
import static org.olf.dcb.core.interaction.shared.NumericItemTypeMapper.UNKNOWN_INVALID_LOCAL_ITEM_TYPE;
import static org.olf.dcb.core.interaction.shared.NumericItemTypeMapper.UNKNOWN_NO_MAPPING_FOUND;
import static org.olf.dcb.core.interaction.shared.NumericItemTypeMapper.UNKNOWN_NULL_HOSTLMSCODE;
import static org.olf.dcb.core.interaction.shared.NumericItemTypeMapper.UNKNOWN_NULL_LOCAL_ITEM_TYPE;
import static org.olf.dcb.core.interaction.shared.NumericItemTypeMapper.UNKNOWN_UNEXPECTED_FAILURE;
import static org.olf.dcb.item.availability.AvailabilityOptions.ignoreCache;
import static org.olf.dcb.request.resolution.ResolutionSortOrder.CODE_AVAILABILITY_DATE;
import static org.olf.dcb.request.resolution.ResolutionStep.applyOperationOnCondition;
import static org.olf.dcb.utils.PropertyAccessUtils.getValue;
import static org.olf.dcb.utils.PropertyAccessUtils.getValueOrNull;
import static reactor.core.publisher.Flux.fromIterable;

import java.time.Duration;
import java.util.List;
import java.util.Objects;
import java.util.function.Function;
import java.util.stream.Collectors;

import org.olf.dcb.core.interaction.shared.MissingParameterException;
import org.olf.dcb.core.model.Agency;
import org.olf.dcb.core.model.Item;
import org.olf.dcb.core.model.Patron;
import org.olf.dcb.core.model.PatronRequest;
import org.olf.dcb.item.availability.AvailabilityReport;
import org.olf.dcb.item.availability.LiveAvailabilityService;
import org.olf.dcb.request.fulfilment.PlacePatronRequestCommand;
import org.olf.dcb.request.fulfilment.RequestWorkflowContext;
import org.olf.dcb.request.fulfilment.RequestWorkflowContextHelper;
import org.olf.dcb.request.workflow.exceptions.PickupLocationAgencyNotParticipatingProblem;
import org.zalando.problem.Problem;

import io.micronaut.context.annotation.Value;
import io.micronaut.core.annotation.Nullable;
import jakarta.inject.Singleton;
import lombok.extern.slf4j.Slf4j;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

@Slf4j
@Singleton
public class PatronRequestResolutionService {
	private final LiveAvailabilityService liveAvailabilityService;
	private final RequestWorkflowContextHelper requestWorkflowContextHelper;

	private final List<ResolutionSortOrder> allResolutionStrategies;
	private final String itemResolver;
	private final ManualSelection manualSelection;
	private final AllItemFilters itemFilters;
	private final VirtualItemBarcodeCheck virtualItemBarcodeCheck;
	private final Duration timeout;

	// Each check asks the borrowing and pickup systems: past this many copies, the next is chosen unchecked
	private static final int MAX_COPIES_CHECKED = 5;

	public PatronRequestResolutionService(LiveAvailabilityService liveAvailabilityService,
		RequestWorkflowContextHelper requestWorkflowContextHelper,
		@Value("${dcb.itemresolver.code:}") @Nullable String itemResolver,
		List<ResolutionSortOrder> allResolutionStrategies, ManualSelection manualSelection,
		AllItemFilters itemFilters, VirtualItemBarcodeCheck virtualItemBarcodeCheck,
		@Value("${dcb.resolution.live-availability.timeout:PT30S}") Duration timeout) {

		this.liveAvailabilityService = liveAvailabilityService;
		this.requestWorkflowContextHelper = requestWorkflowContextHelper;
		this.itemResolver = itemResolver;
		this.allResolutionStrategies = allResolutionStrategies;
		this.manualSelection = manualSelection;
		this.itemFilters = itemFilters;
		this.virtualItemBarcodeCheck = virtualItemBarcodeCheck;
		this.timeout = timeout;

		log.debug("Using live availability timeout of {} during resolution", timeout);
		log.debug("Available item resolver strategies (selected={})", this.itemResolver);

		for (ResolutionSortOrder t : allResolutionStrategies) {
			log.debug(t.getClass().getName());
		}
	}

	public Mono<ResolutionParameters> resolutionParametersFor(PatronRequest patronRequest,
		List<String> excludedSupplyingAgencyCodes, boolean includeDeletedClusterRecords) {

		final var patron = getValueOrNull(patronRequest, PatronRequest::getPatron);

		return findPickupAgencyCodeForLocation(patronRequest)
			.map(pickupAgencyCode -> ResolutionParameters.builder()
				.borrowingAgencyCode(getValueOrNull(patron, Patron::determineAgencyCode))
				.borrowingHostLmsCode(getValueOrNull(patronRequest, PatronRequest::getPatronHostlmsCode))
				.bibClusterId(getValueOrNull(patronRequest, PatronRequest::getBibClusterId))
				.includeDeletedClusterRecords(includeDeletedClusterRecords)
				.pickupLocationCode(getValueOrNull(patronRequest, PatronRequest::getPickupLocationCode))
				.pickupAgencyCode(pickupAgencyCode)
				.excludedSupplyingAgencyCodes(excludedSupplyingAgencyCodes)
				.isExpeditedCheckout(getValueOrNull(patronRequest, PatronRequest::getIsExpeditedCheckout))
				.requestedVolumeDesignation(getValueOrNull(patronRequest, PatronRequest::getRequestedVolumeDesignation))
				.patronId(getValueOrNull(patron, Patron::getId))
				.patronRequestId(getValueOrNull(patronRequest, PatronRequest::getId))
				.manualItemSelection(ManualItemSelection.builder()
					.isManuallySelected(getValue(patronRequest, PatronRequest::getIsManuallySelectedItem, false))
					.localItemId(getValueOrNull(patronRequest, PatronRequest::getLocalItemId))
					.hostLmsCode(getValueOrNull(patronRequest, PatronRequest::getLocalItemHostlmsCode))
					.agencyCode(getValueOrNull(patronRequest, PatronRequest::getLocalItemAgencyCode))
					.build())
				.build()
			);
	}

	public Mono<ResolutionParameters> resolutionParametersFor(
		PlacePatronRequestCommand command, Patron patron) {

		log.debug("resolutionParametersFor({}, {})", command, patron);

		final var fakePatronRequest = PatronRequest.builder()
			.pickupLocationCode(getValueOrNull(command, PlacePatronRequestCommand::getPickupLocationCode))
			.build();

		return findPickupAgencyCodeForPlacement(fakePatronRequest)
			.map(pickupAgencyCode -> ResolutionParameters.builder()
				.borrowingAgencyCode(getValueOrNull(patron, Patron::determineAgencyCode))
				.borrowingHostLmsCode(
					getValueOrNull(command, PlacePatronRequestCommand::getRequestorLocalSystemCode))
				.bibClusterId(getValueOrNull(command, PlacePatronRequestCommand::getCitation,
					PlacePatronRequestCommand.Citation::getBibClusterId))
				.includeDeletedClusterRecords(false)
				.pickupLocationCode(
					getValueOrNull(command, PlacePatronRequestCommand::getPickupLocationCode))
				.pickupAgencyCode(pickupAgencyCode)
				.manualItemSelection(mapManualItemSelection(
					getValueOrNull(command, PlacePatronRequestCommand::getItem)))
				.isExpeditedCheckout(getValueOrNull(command, PlacePatronRequestCommand::getIsExpeditedRequest))
				.requestedVolumeDesignation(getValueOrNull(command, PlacePatronRequestCommand::getCitation,
					PlacePatronRequestCommand.Citation::getVolumeDesignator))
				.patronLocalId(getValueOrNull(command, PlacePatronRequestCommand::getRequestor,
					PlacePatronRequestCommand.Requestor::getLocalId))
				.build()
			);
	}

	private static ManualItemSelection mapManualItemSelection(
		PlacePatronRequestCommand.Item item) {
		if (item == null) {
			return null;
		}

		final var id = getValueOrNull(item, PlacePatronRequestCommand.Item::getLocalId);
		final var hostLmsCode = getValueOrNull(item, PlacePatronRequestCommand.Item::getLocalSystemCode);
		final var agencyCode = getValueOrNull(item, PlacePatronRequestCommand.Item::getAgencyCode);

		if (id == null || hostLmsCode == null || agencyCode == null) {
			log.warn("Possibly incomplete manually selected item: {}", item);

			return null;
		}

		return ManualItemSelection.builder()
			.isManuallySelected(true)
			.localItemId(id)
			.hostLmsCode(hostLmsCode)
			.agencyCode(agencyCode)
			.build();
	}

	private Mono<String> findPickupAgencyCodeForLocation(PatronRequest patronRequest) {
		// build a temporary context to allow the pickup agency to be set
		final var context = new RequestWorkflowContext()
			.setPatronRequest(patronRequest);

		return requestWorkflowContextHelper.resolvePickupLocationAgency(context)
			.map(RequestWorkflowContext::getPickupAgencyCode);
	}

	/**
	 * As {@link #findPickupAgencyCodeForLocation}, refusing a location at an agency that neither
	 * supplies nor borrows. Only a new request is refused: a request already placed keeps its pickup
	 * location when its agency is switched off.
	 */
	private Mono<String> findPickupAgencyCodeForPlacement(PatronRequest patronRequest) {
		return requestWorkflowContextHelper.resolvePickupLocationAgency(new RequestWorkflowContext()
				.setPatronRequest(patronRequest))
			.flatMap(context -> isSwitchedOff(context.getPickupAgency())
				? Mono.<RequestWorkflowContext>error(
					new PickupLocationAgencyNotParticipatingProblem(patronRequest.getPickupLocationCode()))
				: Mono.just(context))
			.map(RequestWorkflowContext::getPickupAgencyCode);
	}

	// Both flags explicitly false, as a deletion leaves them; an agency that never set them is not refused
	private static boolean isSwitchedOff(@Nullable Agency agency) {
		return agency != null
			&& Boolean.FALSE.equals(agency.getIsSupplyingAgency())
			&& Boolean.FALSE.equals(agency.getIsBorrowingAgency());
	}

	public Mono<Resolution> resolve(ResolutionParameters parameters) {
		log.debug("resolve(parameters={}) resolver={}", parameters, itemResolver);

		final var isManuallySelected = getValue(parameters, ResolutionParameters::getManualItemSelection,
			ManualItemSelection::getIsManuallySelected, false);

		final var resolutionSteps = isManuallySelected
			? manualResolutionSteps()
			: specifiedResolutionSteps();

		final var initialResolution = Resolution.forParameters(parameters);

		return Mono.just(initialResolution)
			.flatMap(resolution -> executeSteps(resolution, resolutionSteps))
			.doOnError(error -> log.warn(
				"There was an error in the liveAvailabilityService.getAvailableItems stream : {}", error.getMessage()))
			.defaultIfEmpty(initialResolution);
	}

	private List<ResolutionStep> manualResolutionSteps() {
		return List.of(
			new ResolutionStep("Get Available Items", this::getAvailableItems),
			new ResolutionStep("Filter Items", this::filterItems),
			new ResolutionStep("Manual Selection", this::handleManualSelection)
		);
	}

	private List<ResolutionStep> specifiedResolutionSteps() {
		return List.of(
			new ResolutionStep("Get Available Items", this::getAvailableItems),
			new ResolutionStep("Filter Items", this::filterItems),
			new ResolutionStep("Sort Items By Availability Date", this::sortItemsByAvailabilityDate),
			new ResolutionStep("Sort Items By tie breaker Strategy", this::sortByTieBreakerStrategy, isTieBreaker()),
			new ResolutionStep("Select First Requestable Item", this::firstRequestableItem)
			);
	}

	/**
	 * Checks if the resolution is a tie breaker.
	 * A tie breaker is when at least the first two items in the sorted list have the same available date.
	 *
	 * @return resolution and true if the resolution is a tie breaker, false otherwise
	 */
	private static Function<Resolution, Boolean> isTieBreaker() {
		return resolution -> {

			final var sortedItems = resolution.getSortedItems();

			if (sortedItems == null || sortedItems.size() < 2) {
				return false;
			}

			return Objects.equals(sortedItems.get(0).getAvailableDate(), sortedItems.get(1).getAvailableDate());
		};
	}

	private Mono<Resolution> executeSteps(Resolution initialResolution, List<ResolutionStep> steps) {
		return fromIterable(steps)
			.reduce(Mono.just(initialResolution), this::applyStep)
			.flatMap(Function.identity());
	}

	private Mono<Resolution> applyStep(Mono<Resolution> monoResolution, ResolutionStep step) {
		return monoResolution.flatMap(resolution -> applyOperationOnCondition(step, resolution));
	}

	private Mono<Resolution> handleManualSelection(Resolution resolution) {
		final var itemSelection = getValueOrNull(resolution, Resolution::getParameters,
			ResolutionParameters::getManualItemSelection);

		final List<Item> items = getValue(resolution, Resolution::getFilteredItems, emptyList());

		return Mono.justOrEmpty(manualSelection.chooseItem(items, itemSelection))
			.filterWhen(item -> virtualItemBarcodeCheck.barcodeAlreadyPresent(item, resolution).map(present -> !present))
			.map(resolution::selectItem);
	}

	private Mono<Resolution> sortItemsByAvailabilityDate(Resolution resolution) {
		return applySortingStrategy(CODE_AVAILABILITY_DATE, resolution);
	}

	private Mono<Resolution> sortByTieBreakerStrategy(Resolution resolution) {
		final var sortedItems = resolution.getSortedItems();
		final var firstAvailableDate = sortedItems.get(0).getAvailableDate();
		final var sameAvailabilityDateItems = sortedItems.stream()
			.filter(item -> Objects.equals(item.getAvailableDate(), firstAvailableDate))
			.collect(Collectors.toList());

		log.debug("Items with same availability date as the first item: {}", sameAvailabilityDateItems.size());

//		resolution.trackSortedItems(sameAvailabilityDateItems);

		// I think previously we were not doing anything with the sorted items and that causes issues
		// now we do. let's see what happens
		final var resolutionWithTiedItems = resolution.trackSortedItems(sameAvailabilityDateItems);

		return applySortingStrategy(itemResolver, resolutionWithTiedItems);
	}

	// Only apply the sorting strategy if it is a valid strategy code
	private Mono<Resolution> applySortingStrategy(String code, Resolution resolution) {
		return Mono.justOrEmpty(code)
			.flatMap(codeParam -> allResolutionStrategies.stream()
				.filter(strategy -> strategy.getCode().equals(codeParam))
				.findFirst()
				.map(strategy -> sortItems(strategy, resolution))
				.orElse(Mono.empty())
			)
			.switchIfEmpty(Mono.defer(() -> Mono.just(noStrategyToApply(resolution, code))));
	}

	private static Resolution noStrategyToApply(Resolution resolution, String code) {
		log.warn("Sorting strategy code [{}] could not be applied", code);
		return resolution;
	}

	public Mono<Resolution> firstRequestableItem(Resolution resolution) {
		final var itemList = getItemList(resolution);

		log.debug("Selecting first requestable item from item list size {}", itemList.size());

		// If there are no items to select from, return the resolution as is (so no chosen item)
		if (itemList.isEmpty()) {
			return Mono.just(resolution);
		}

		return fromIterable(itemList)
			.index()
			.concatMap(indexed -> indexed.getT1() < MAX_COPIES_CHECKED
				? virtualItemBarcodeCheck.barcodeAlreadyPresent(indexed.getT2(), resolution)
					.filter(present -> !present)
					.map(absent -> indexed.getT2())
				: Mono.just(indexed.getT2()))
			.next()
			.map(resolution::selectItem)
			.defaultIfEmpty(resolution);
	}

	private Mono<Resolution> getAvailableItems(Resolution resolution) {
		return checkAvailability(resolution)
			.map(report -> resolution
				.trackAllItems(report.getItems())
				.trackAvailabilityErrors(report.getErrors()));
	}

	private Mono<AvailabilityReport> checkAvailability(Resolution resolution) {
		final var clusterRecordId = getValueOrNull(resolution, Resolution::getBibClusterId);

		final var includeDeletedClusterRecords = getValueOrNull(resolution,
			Resolution::getIncludeDeletedClusterRecords);

		return liveAvailabilityService.checkAvailability(clusterRecordId,
			ignoreCache(of(timeout), includeDeletedClusterRecords));
	}

	private Mono<Resolution> sortItems(ResolutionSortOrder sortOrder, Resolution resolution) {
		final var sortParameters = ResolutionSortOrder.Parameters.builder()
			.items(getItemList(resolution))
			.pickupLocationCode(getValueOrNull(resolution, Resolution::getParameters,
				ResolutionParameters::getPickupLocationCode))
			.build();

		return sortOrder.sortItems(sortParameters)
			.doOnNext(items -> {
				if (items != null && !items.isEmpty()) {
					log.debug("First item in sorted list is: {}", items.get(0));
				}
			})
			.map(resolution::trackSortedItems);
	}

	// Prioritise the sorted list over the filtered list
	private static List<Item> getItemList(Resolution resolution) {
		return resolution.getSortedItems() != null && !resolution.getSortedItems().isEmpty()
			? resolution.getSortedItems()
			: resolution.getFilteredItems();
	}

	private Mono<Resolution> filterItems(Resolution resolution) {
		final List<Item> allItems = getValue(resolution, Resolution::getAllItems, emptyList());

		log.debug("All items from live availability: {}", allItems);

		// Validate parameters here as validating within each filter introduces
		// non-deterministic behaviour based upon order the filters are applied
		final var borrowingAgencyCode = getValueOrNull(resolution, ItemFilterParameters::borrowingAgencyCode);

		if (borrowingAgencyCode == null) {
			return Mono.error(new MissingParameterException("borrowingAgencyCode"));
		}

		final var pickupAgencyCode = getValueOrNull(resolution, ItemFilterParameters::pickupAgencyCode);

		if (pickupAgencyCode == null) {
			return Mono.error(new MissingParameterException("pickupAgencyCode"));
		}

		return itemFilters.partition(allItems, resolution)
			.map(outcome -> resolution
				.trackFilteredItems(outcome.included())
				.trackExcludedItems(outcome.excluded()));
	}

	public static Resolution checkMappedCanonicalItemType(Resolution resolution) {
		final var chosenItem = getValueOrNull(resolution, Resolution::getChosenItem);

		// NO_ITEMS_SELECTABLE_AT_ANY_AGENCY
		if (chosenItem == null) return resolution;

		final var canonicalItemType = getValue(chosenItem, Item::getCanonicalItemType, "null");
		final var localItemType = getValue(chosenItem, Item::getLocalItemType, "null");
		final var owningContext = getValue(chosenItem, Item::getOwningContext, "null");

		return switch (canonicalItemType) {
			case UNKNOWN_NULL_LOCAL_ITEM_TYPE -> throw Problem.builder()
				.withTitle("NumericItemTypeMapper")
				.withDetail("No localItemType provided")
				.with("hostLmsCode", owningContext)
				.build();
			case UNKNOWN_NULL_HOSTLMSCODE -> throw Problem.builder()
				.withTitle("NumericItemTypeMapper")
				.withDetail("No hostLmsCode provided")
				.build();
			case UNKNOWN_INVALID_LOCAL_ITEM_TYPE -> throw Problem.builder()
				.withTitle("NumericItemTypeMapper")
				.withDetail("Problem trying to convert " + localItemType + " into long value")
				.with("hostLmsCode", owningContext)
				.build();
			case UNKNOWN_NO_MAPPING_FOUND -> throw Problem.builder()
				.withTitle("NumericItemTypeMapper")
				.withDetail("No canonical item type found for localItemTypeCode " + localItemType)
				.with("hostLmsCode", owningContext)
				.build();
			case UNKNOWN_UNEXPECTED_FAILURE, "null" -> throw Problem.builder()
				.withTitle("NumericItemTypeMapper")
				.withDetail("Unexpected failure")
				.with("hostLmsCode", owningContext)
				.with("localItemTypeCode", localItemType)
				.build();

			// canonicalItemType looks ok, continue
			default -> resolution;
		};
	}
}
