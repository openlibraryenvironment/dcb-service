package org.olf.dcb.request.fulfilment;

import static org.olf.dcb.core.interaction.HostLmsRequest.HOLD_MISSING;
import static org.olf.dcb.request.fulfilment.CleanupStep.Agency.PICKUP;
import static org.olf.dcb.request.fulfilment.CleanupStep.Step.BIB;
import static org.olf.dcb.request.fulfilment.CleanupStep.Step.HOLD;
import static org.olf.dcb.request.fulfilment.CleanupStep.Step.ITEM;
import static org.olf.dcb.request.fulfilment.PatronRequestAuditService.auditThrowable;
import static org.olf.dcb.utils.PropertyAccessUtils.getValue;
import static org.olf.dcb.utils.PropertyAccessUtils.getValueOrNull;
import static org.olf.dcb.utils.PropertyAccessUtils.getValueOrThrow;

import java.util.HashMap;

import org.olf.dcb.core.UnexpectedlyNullProblem;
import org.olf.dcb.core.interaction.CancelHoldRequestParameters;
import org.olf.dcb.core.interaction.DeleteCommand;
import org.olf.dcb.core.interaction.HostLmsClient;
import org.olf.dcb.core.interaction.HostLmsItem;
import org.olf.dcb.core.interaction.HostLmsRequest;
import org.olf.dcb.core.interaction.Patron;
import org.olf.dcb.core.model.PatronRequest;

import io.micronaut.context.annotation.Prototype;
import lombok.extern.slf4j.Slf4j;
import reactor.core.publisher.Mono;

@Slf4j
@Prototype
public class PickupAgencyService {
	private final PatronRequestAuditService patronRequestAuditService;

	public PickupAgencyService(PatronRequestAuditService patronRequestAuditService) {
		this.patronRequestAuditService = patronRequestAuditService;
	}

	public Mono<RequestWorkflowContext> cleanUp(RequestWorkflowContext requestWorkflowContext) {
		final var patronRequest = getValueOrThrow(requestWorkflowContext,
			RequestWorkflowContext::getPatronRequest,
			() -> new UnexpectedlyNullProblem("Patron request during clean up"));

		if (!patronRequest.involvesPickupAgency()) {
			log.debug("Nothing at a pickup library, skipping cleanup of pickup system");
			return Mono.just(requestWorkflowContext);
		}

		log.debug("PUA workflow, cleaning up pickup system");
		final var pickupSystem = getValueOrNull(requestWorkflowContext, RequestWorkflowContext::getPickupSystem);
		final var pickupSystemCode = getValueOrNull(requestWorkflowContext, RequestWorkflowContext::getPickupSystemCode);

		log.info("WORKFLOW pickup system cleanUp {}", patronRequest);

		if (pickupSystem == null) {
			final var message = "Pickup system cleanup : Skipped";
			final var auditData = new HashMap<String, Object>();

			auditData.put("pickupSystem", getValue(pickupSystemCode, "No value present"));

			return patronRequestAuditService.addAuditEntry(patronRequest, message, auditData)
				.flatMap(audit -> Mono.just(requestWorkflowContext));
		}

		final var steps = new CleanupStepAudit(patronRequestAuditService, patronRequest);

		// The borrower cleanup's order: a hold outlives the item it points at otherwise. The item and bib
		// deletes go ahead whatever happened to the hold.
		return deleteHoldIfPresent(steps, pickupSystem, pickupSystemCode, patronRequest)
			.flatMap(hold -> deleteItemIfPresent(steps, pickupSystem, pickupSystemCode, patronRequest, hold)
				.then(Mono.defer(() -> deleteBibIfPresent(steps, pickupSystem, pickupSystemCode, patronRequest, hold))))
			.thenReturn(requestWorkflowContext);
	}

	private Mono<CleanupStep> deleteHoldIfPresent(CleanupStepAudit steps, HostLmsClient client,
		String pickupSystemCode, PatronRequest patronRequest) {

		final var pickupHoldId = patronRequest.getPickupRequestId();
		final var pickupPatronId = patronRequest.getPickupPatronId();
		final var hold = CleanupStep.of(PICKUP, HOLD, pickupSystemCode, pickupHoldId);

		final var data = new HashMap<String, Object>();
		data.put("pickupRequestId", getValue(pickupHoldId, "No value present"));

		if (pickupHoldId == null) {
			return steps.record(hold.noRecord(), data);
		}

		final var existing = HostLmsRequest.builder().localId(pickupHoldId).localPatronId(pickupPatronId).build();

		final var deleteCommand = DeleteCommand.builder()
			.requestId(pickupHoldId)
			.patronId(pickupPatronId)
			.build();

		return steps.deleteIfExists(hold,
			Mono.defer(() -> client.getRequest(existing))
				.map(found -> found.getLocalId() != null && !HOLD_MISSING.equals(found.getStatus())),
			() -> client.deleteHold(deleteCommand), data, null);
	}

	private Mono<CleanupStep> deleteItemIfPresent(CleanupStepAudit steps, HostLmsClient client,
		String pickupSystemCode, PatronRequest patronRequest, CleanupStep hold) {

		final var pickupItemId = getValueOrNull(patronRequest, PatronRequest::getPickupItemId);
		final var pickupItemStatus = getValueOrNull(patronRequest, PatronRequest::getPickupItemStatus);
		final var item = CleanupStep.of(PICKUP, ITEM, pickupSystemCode, pickupItemId);

		final var data = new HashMap<String, Object>();
		data.put("pickupItemId", getValue(pickupItemId, "No value present"));
		data.put("pickupItemStatus", getValue(pickupItemStatus, "No value present"));

		if (pickupItemId == null) {
			return steps.record(item.noRecord(), data);
		}

		if ("MISSING".equals(pickupItemStatus)) {
			return steps.record(item.lastFoundMissing(), data);
		}

		final var existing = HostLmsItem.builder()
			.localId(pickupItemId)
			.localRequestId(getValueOrNull(patronRequest, PatronRequest::getPickupRequestId))
			.holdingId(getValueOrNull(patronRequest, PatronRequest::getPickupHoldingId))
			.bibId(getValueOrNull(patronRequest, PatronRequest::getPickupBibId))
			.build();

		final var deleteCommand = DeleteCommand.builder()
			.itemId(pickupItemId)
			.bibId(getValueOrNull(patronRequest, PatronRequest::getPickupBibId))
			.holdingsId(getValueOrNull(patronRequest, PatronRequest::getPickupHoldingId))
			.build();

		return steps.deleteIfExists(item,
			Mono.defer(() -> client.getItem(existing)).map(found -> found.getLocalId() != null),
			() -> client.deleteItem(deleteCommand), data, hold);
	}

	private Mono<CleanupStep> deleteBibIfPresent(CleanupStepAudit steps, HostLmsClient client,
		String pickupSystemCode, PatronRequest patronRequest, CleanupStep hold) {

		final var pickupBibId = patronRequest.getPickupBibId();
		final var bib = CleanupStep.of(PICKUP, BIB, pickupSystemCode, pickupBibId);

		final var data = new HashMap<String, Object>();
		data.put("pickupBibId", getValue(pickupBibId, "No value present"));

		if (pickupBibId == null) {
			return steps.record(bib.noRecord(), data);
		}

		return steps.delete(bib, Mono.defer(() -> client.deleteBib(pickupBibId)), data, hold);
	}

	private Mono<String> checkHoldExists(HostLmsClient client, PatronRequest patronRequest, String operation) {
		final var pickupRequestId = patronRequest.getPickupRequestId();
		final var pickupPatronId = patronRequest.getPickupPatronId();
		final var hostlmsRequest = HostLmsRequest.builder().localId(pickupRequestId)
			.localPatronId(pickupPatronId).build();

		return client.getRequest(hostlmsRequest)
			.flatMap(hostLmsRequest -> {

				// if the hold exists a local id will be present.
				// Don't proceed if we know the hold is already missing
				if (hostLmsRequest != null && hostLmsRequest.getLocalId() != null && !HOLD_MISSING.equals(hostLmsRequest.getStatus())) {

					// return the pickupRequestId to proceed with operation
					return Mono.just(pickupRequestId);
				}

				// no local id, skip operation by passing back an empty
				final var message = operation + " pickup hold : Skipped";
				final var auditData = new HashMap<String, Object>();
				auditData.put("hold", hostLmsRequest);
				return patronRequestAuditService.addAuditEntry(patronRequest, message, auditData).then(Mono.<String>empty());
			})
			.onErrorResume(error -> {

				// we encountered an error when confirming the hold exists
				final var message = operation + " pickup hold : Skipped";
				final var auditData = new HashMap<String, Object>();
				auditThrowable(auditData, "Throwable", error);
				return patronRequestAuditService.addAuditEntry(patronRequest, message, auditData).then(Mono.empty());
			});
	}

	public Mono<HostLmsItem> getItem(RequestWorkflowContext requestWorkflowContext) {
		final var pickupSystem = requestWorkflowContext.getPickupSystem();
		final var patronRequest = requestWorkflowContext.getPatronRequest();
		final var pickupItemId = patronRequest.getPickupItemId();
		final var pickupRequestId = patronRequest.getPickupRequestId();

		return pickupSystem.getItem(HostLmsItem.builder()
			.localId(pickupItemId)
			.localRequestId(pickupRequestId)
			.holdingId(patronRequest.getPickupHoldingId())
			.bibId(patronRequest.getPickupBibId())
			.build());
	}

	public Mono<Patron> getPatron(RequestWorkflowContext requestWorkflowContext) {
		final var pickupSystem = requestWorkflowContext.getPickupSystem();
		final var patronRequest = requestWorkflowContext.getPatronRequest();
		final var pickupPatronId = patronRequest.getPickupPatronId();

		return pickupSystem.getPatronByLocalId(pickupPatronId);
	}

	public Mono<String> cancelHoldIfPresent(RequestWorkflowContext requestWorkflowContext) {
		final var pickupSystem = requestWorkflowContext.getPickupSystem();
		final var patronRequest = requestWorkflowContext.getPatronRequest();
		final var pickupItemId = patronRequest.getPickupItemId();
		final var pickupPatronId = patronRequest.getPickupPatronId();

		return checkHoldExists(pickupSystem, patronRequest, "CANCEL")
			.flatMap(pickupRequestId -> pickupSystem.cancelHoldRequest(CancelHoldRequestParameters.builder()
				.localRequestId(pickupRequestId)
				.localItemId(pickupItemId)
				.patronId(pickupPatronId)
				.build()))
			// Catch any skipped cancellations
			.switchIfEmpty(Mono.defer(() -> Mono.just("Ok")));
	}
}
