package org.olf.dcb.request.fulfilment;

import static org.olf.dcb.request.fulfilment.CheckResult.failed;
import static org.olf.dcb.request.fulfilment.CheckResult.failedUm;
import static org.olf.dcb.request.fulfilment.CheckResult.passed;
import static org.olf.dcb.utils.PropertyAccessUtils.getValueOrNull;
import static reactor.function.TupleUtils.consumer;
import static reactor.function.TupleUtils.function;

import java.util.List;

import org.olf.dcb.core.IntMessageService;
import org.olf.dcb.core.UnknownHostLmsException;
import org.olf.dcb.core.interaction.LocalPatronService;
import org.olf.dcb.core.interaction.PatronNotFoundInHostLmsException;
import org.olf.dcb.core.interaction.PatronStatusUncheckedException;
import org.olf.dcb.core.interaction.shared.NoPatronTypeMappingFoundException;
import org.olf.dcb.core.interaction.shared.UnableToConvertLocalPatronTypeException;
import org.olf.dcb.core.model.Patron;
import org.olf.dcb.core.model.PatronIdentity;
import org.olf.dcb.core.model.VolumeDesignation;
import org.olf.dcb.request.resolution.CannotFindClusterRecordException;
import org.olf.dcb.request.resolution.PatronRequestResolutionService;
import org.olf.dcb.request.resolution.Resolution;
import org.olf.dcb.request.resolution.ResolutionParameters;
import org.olf.dcb.request.workflow.exceptions.PickupLocationAgencyNotParticipatingProblem;
import org.olf.dcb.request.workflow.exceptions.UnableToFindPickupLocationProblem;
import org.olf.dcb.request.workflow.exceptions.UnableToResolveAgencyProblem;
import org.olf.dcb.request.workflow.exceptions.UnknownPickupLocationAgencyProblem;

import io.micronaut.context.annotation.Requires;
import jakarta.inject.Singleton;
import lombok.extern.slf4j.Slf4j;
import reactor.core.publisher.Mono;


@Slf4j
@Singleton
@Requires(property = "dcb.requests.preflight-checks.resolve-patron-request.enabled", defaultValue = "true", notEquals = "false")
public class ResolvePatronRequestPreflightCheck implements PreflightCheck {
	private final PatronRequestResolutionService patronRequestResolutionService;
	private final LocalPatronService localPatronService;
	private final IntMessageService intMessageService;

	public ResolvePatronRequestPreflightCheck(
		PatronRequestResolutionService patronRequestResolutionService,
		LocalPatronService localPatronService, IntMessageService intMessageService) {

		this.patronRequestResolutionService = patronRequestResolutionService;
		this.localPatronService = localPatronService;
		this.intMessageService = intMessageService;
	}

	@Override
	public Mono<List<CheckResult>> check(PlacePatronRequestCommand command) {
		// This is a workaround due to the current resolution process
		// being too coupled to a patron request
		return Mono.just(command)
			.zipWhen(this::mapToPatron)
			.flatMap(function(this::determineResolutionParameters))
			.doOnSuccess(patronRequest -> log.debug("Completed mapping to patron request: {}", patronRequest))
			.flatMap(patronRequestResolutionService::resolve)
			.doOnSuccess(resolution -> log.debug("Completed resolution: {}", resolution))
			.map(this::checkResolution)
			// Many of these errors are duplicated from the resolve patron preflight check
			// This is due to both having to resolve the patron before performing the checks
			.onErrorResume(UnableToResolveAgencyProblem.class, this::agencyNotFound)
			.onErrorResume(PatronNotFoundInHostLmsException.class, error -> patronNotFound(
				getValueOrNull(command, PlacePatronRequestCommand::getRequestorLocalSystemCode)))
			.onErrorResume(PatronStatusUncheckedException.class, error -> patronStatusUnchecked(
				getValueOrNull(command, PlacePatronRequestCommand::getRequestorLocalSystemCode)))
			.onErrorResume(NoPatronTypeMappingFoundException.class, this::noPatronTypeMappingFound)
			.onErrorResume(UnableToConvertLocalPatronTypeException.class, this::nonNumericPatronType)
			.onErrorResume(CannotFindClusterRecordException.class, this::clusterRecordNotFound)
			.onErrorReturn(UnknownHostLmsException.class, unknownHostLms(
				getValueOrNull(command, PlacePatronRequestCommand::getRequestorLocalSystemCode)))
			.onErrorResume(UnableToFindPickupLocationProblem.class, this::unknownPickupLocation)
			.onErrorResume(UnknownPickupLocationAgencyProblem.class, this::unknownPickupLocation)
			.onErrorResume(PickupLocationAgencyNotParticipatingProblem.class, this::pickupLocationNotParticipating)
			.defaultIfEmpty(List.of(failedUm("NO_ITEM_SELECTABLE_FOR_REQUEST",
				"Failed due to empty reactive chain",
				intMessageService.getMessage("NO_ITEM_SELECTABLE_FOR_REQUEST"))));
	}

	private Mono<Patron> mapToPatron(PlacePatronRequestCommand command) {
		log.info("mapToPatron {}", command);

		final var localPatronId = getValueOrNull(command,
			PlacePatronRequestCommand::getRequestorLocalId);

		final var borrowingHostLmsCode = getValueOrNull(command,
			PlacePatronRequestCommand::getRequestorLocalSystemCode);

		return localPatronService.findLocalPatronAndAgency(localPatronId, borrowingHostLmsCode)
			.doOnSuccess(consumer((patron, agency) -> log.info("Finished fetching patron: {} and agency: {}", patron, agency)))
			.map(function((patron, agency) -> {
				final var homeIdentity = PatronIdentity.builder()
					.homeIdentity(true)
					.resolvedAgency(agency)
					.build();

				return Patron.builder()
					.patronIdentities(List.of(homeIdentity))
					.build();
			}));
	}

	private Mono<ResolutionParameters> determineResolutionParameters(
		PlacePatronRequestCommand command, Patron patron) {

		return patronRequestResolutionService.resolutionParametersFor(command, patron);
	}

	private List<CheckResult> checkResolution(Resolution resolution) {
		log.debug("checkResolution({})", resolution);

		final var chosenItem = getValueOrNull(resolution, Resolution::getChosenItem);

		if (chosenItem == null && noCopyStatesTheRequestedVolume(resolution)) {
			return List.of(failedUm("REQUESTED_VOLUME_NOT_FOUND",
				"No copy states volume \"%s\" (%d copies checked)".formatted(
					VolumeDesignation.normalise(resolution.requestedVolumeDesignation()),
					resolution.getAllItems().size()),
				intMessageService.getMessage("REQUESTED_VOLUME_NOT_FOUND")));
		}

		if (chosenItem == null) {
			return List.of(failedUm("NO_ITEM_SELECTABLE_FOR_REQUEST",
				"Patron request for cluster record \"%s\" could not be resolved to an item"
					.formatted(resolution.getBibClusterId()),
        intMessageService.getMessage("NO_ITEM_SELECTABLE_FOR_REQUEST"))
			);
		}

		// An expedited checkout lends the chosen copy now; one on loan or on hold cannot be lent
		if (Boolean.TRUE.equals(resolution.isExpeditedCheckout()) && !chosenItem.isAvailable()) {
			return List.of(failedUm("ITEM_NOT_AVAILABLE",
				"Item %s is not available to check out".formatted(chosenItem.getLocalId()),
				intMessageService.getMessage("ITEM_NOT_AVAILABLE")));
		}

		// ConsortialFolioItemMapper maps "Paged", "Awaiting pickup" and "Awaiting delivery" to AVAILABLE,
		// so only the hold count shows the copy is promised to someone
		if (Boolean.TRUE.equals(resolution.isExpeditedCheckout()) && !chosenItem.hasNoHolds()) {
			return List.of(failedUm("ITEM_NOT_AVAILABLE",
				"Item %s is held for another patron".formatted(chosenItem.getLocalId()),
				intMessageService.getMessage("ITEM_NOT_AVAILABLE")));
		}

		return List.of(passed());
	}

	// Copies that do state the volume but cannot be supplied are the ordinary no-item refusal,
	// and so is a title with no copies at all: requesting without a volume would not help either
	private static boolean noCopyStatesTheRequestedVolume(Resolution resolution) {
		final var requestedVolume = VolumeDesignation.normalise(resolution.requestedVolumeDesignation());
		final var allItems = resolution.getAllItems();

		return requestedVolume != null && !allItems.isEmpty()
			&& allItems.stream().noneMatch(item -> VolumeDesignation.matches(requestedVolume, VolumeDesignation.of(item)));
	}

	private Mono<List<CheckResult>> clusterRecordNotFound(CannotFindClusterRecordException error) {
		return Mono.just(List.of(
			failedUm("CLUSTER_RECORD_NOT_FOUND", "Cluster record \"%s\" cannot be found"
					.formatted(getValueOrNull(error, CannotFindClusterRecordException::getClusterRecordId)),
        intMessageService.getMessage("CLUSTER_RECORD_NOT_FOUND")))
		);
	}

	// Not the exception's message: that names the patron, and this description is kept in event_log
	private Mono<List<CheckResult>> patronStatusUnchecked(String hostLmsCode) {
		return Mono.just(List.of(
			failedUm("PATRON_STATUS_UNCHECKED",
				"Could not check whether the patron may borrow: \"%s\" did not answer clearly".formatted(hostLmsCode),
				intMessageService.getMessage("PATRON_STATUS_UNCHECKED"))
		));
	}

	private Mono<List<CheckResult>> patronNotFound(String hostLmsCode) {
		return Mono.just(List.of(
			failed("PATRON_NOT_FOUND",
      "Patron is not recognised in \"%s\"".formatted(hostLmsCode),
      "A borrower account could not be found using the information provided.",
      intMessageService.getMessage("PATRON_NOT_FOUND"))
		));
	}

	private Mono<List<CheckResult>> agencyNotFound(UnableToResolveAgencyProblem error) {

		return Mono.just(List.of(
			failedUm("PATRON_NOT_ASSOCIATED_WITH_AGENCY",
				"Patron with home library code \"%s\" from \"%s\" is not associated with an agency"
					.formatted(error.getHomeLibraryCode(), error.getSystemCode()),
        intMessageService.getMessage("PATRON_NOT_ASSOCIATED_WITH_AGENCY")
      )));
	}

	private List<CheckResult> unknownHostLms(String localSystemCode) {
		return List.of(failedUm("UNKNOWN_BORROWING_HOST_LMS",
			"\"%s\" is not a recognised Host LMS".formatted(localSystemCode),
      intMessageService.getMessage("UNKNOWN_BORROWING_HOST_LMS")));
	}

	private Mono<List<CheckResult>> noPatronTypeMappingFound(
		NoPatronTypeMappingFoundException error) {

		return Mono.just(List.of(
			failedUm("PATRON_TYPE_NOT_MAPPED",
				"Local patron type \"%s\" from \"%s\" is not mapped to a DCB canonical patron type"
					.formatted(error.getLocalPatronType(), error.getHostLmsCode()),
        intMessageService.getMessage("PATRON_TYPE_NOT_MAPPED"))
		));
	}

	private Mono<List<CheckResult>> nonNumericPatronType(
		UnableToConvertLocalPatronTypeException error) {

		return Mono.just(List.of(
			failedUm("LOCAL_PATRON_TYPE_IS_NON_NUMERIC",
				"Local patron from \"%s\" has non-numeric patron type \"%s\""
					.formatted(error.getLocalSystemCode(), error.getLocalPatronTypeCode()),
				intMessageService.getMessage("LOCAL_PATRON_TYPE_IS_NON_NUMERIC")
      )
		));
	}

	private Mono<List<CheckResult>> unknownPickupLocation(UnableToFindPickupLocationProblem error) {
		return Mono.just(List.of(failedUm("UNKNOWN_PICKUP_LOCATION_CODE",
			"\"%s\" is not a recognised pickup location code".formatted(error.getPickupLocationId()),
			intMessageService.getMessage("UNKNOWN_PICKUP_LOCATION_CODE"))));
	}

	private Mono<List<CheckResult>> unknownPickupLocation(UnknownPickupLocationAgencyProblem error) {
		return Mono.just(List.of(failedUm("UNKNOWN_PICKUP_LOCATION_AGENCY",
			"Pickup location \"%s\" is not associated with a known agency"
				.formatted(error.getPickupLocationId()),
			intMessageService.getMessage("UNKNOWN_PICKUP_LOCATION_AGENCY"))));
	}

	private Mono<List<CheckResult>> pickupLocationNotParticipating(PickupLocationAgencyNotParticipatingProblem error) {
		return Mono.just(List.of(failedUm("PICKUP_LOCATION_AGENCY_NOT_PARTICIPATING",
			"Pickup location \"%s\" is at an agency that neither supplies nor borrows"
				.formatted(error.getPickupLocationId()),
			intMessageService.getMessage("PICKUP_LOCATION_AGENCY_NOT_PARTICIPATING"))));
	}
}
