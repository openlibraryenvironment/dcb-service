package org.olf.dcb.request.workflow;

import java.util.List;
import java.util.Optional;
import java.util.function.Supplier;

import org.olf.dcb.core.interaction.CheckInItemCommand;
import org.olf.dcb.core.interaction.HostLmsItem;
import org.olf.dcb.core.HostLmsService;
import org.olf.dcb.core.model.PatronRequest;
import org.olf.dcb.core.model.PatronRequest.Status;
import org.olf.dcb.core.model.SupplierRequest;
import org.olf.dcb.request.fulfilment.RequestWorkflowContext;
import org.olf.dcb.request.fulfilment.PatronRequestAuditService;
import org.olf.dcb.request.lifecycle.SupplierReturnExpectedNotifier;
import org.olf.dcb.statemodel.DCBGuardCondition;
import org.olf.dcb.statemodel.DCBTransitionResult;

import jakarta.inject.Named;
import jakarta.inject.Singleton;
import lombok.extern.slf4j.Slf4j;
import reactor.core.publisher.Mono;

import static org.olf.dcb.core.model.WorkflowConstants.EXPEDITED_WORKFLOW;
import static org.olf.dcb.utils.PropertyAccessUtils.getValueOrNull;


/**
 * HandleBorrowerRequestReturnTransit.
 * When the DCB status is LOANED and the item at the borrowing library is IN_TRANSIT or AVAILABLE then
 * we note that the item has been returned by the patron and is starting it's return leg.
 */
@Slf4j
@Singleton
@Named("BorrowerRequestReturnTransit")
public class HandleBorrowerRequestReturnTransit implements PatronRequestStateTransition {
	private final HostLmsService hostLmsService;
	private final PatronRequestAuditService patronRequestAuditService;
	private final SupplierReturnExpectedNotifier supplierReturnExpectedNotifier;

	private static final List<Status> possibleSourceStatus = List.of(Status.LOANED);
	private static final List<String> possibleLocalItemStatus = List.of(
		HostLmsItem.ITEM_TRANSIT, HostLmsItem.ITEM_AVAILABLE);
	private static final List<String> possibleSupplierLocalItemStatus = List.of(
		HostLmsItem.ITEM_AVAILABLE);
	
	public HandleBorrowerRequestReturnTransit(
		HostLmsService hostLmsService,
		PatronRequestAuditService patronRequestAuditService,
		SupplierReturnExpectedNotifier supplierReturnExpectedNotifier) {
		this.hostLmsService = hostLmsService;
		this.patronRequestAuditService = patronRequestAuditService;
		this.supplierReturnExpectedNotifier = supplierReturnExpectedNotifier;
	}

	@Override
	public boolean isApplicableFor(RequestWorkflowContext ctx) {

		final var patronRequest = getValueOrNull(ctx, RequestWorkflowContext::getPatronRequest);
		final var supplierRequest = getValueOrNull(ctx, RequestWorkflowContext::getSupplierRequest);
		// A walk-up loan is returned at the supplier's desk, so the supplier's item coming back
		// available is the only return signal: the borrower's virtual item reads available
		// whenever the mirrored checkout there failed
		if (isExpedited(patronRequest)) {
			return isPatronRequestStatusApplicable(patronRequest)
				&& isSupplierLocalItemStatusApplicable(supplierRequest);
		}
		// Pickup anywhere is returned at the pickup library, or at the patron's own library once a loan
		// there was recorded: the borrower's virtual item also reads available when no loan was made
		if (patronRequest.isUsingPickupAnywhereWorkflow()) {
			return isPatronRequestStatusApplicable(patronRequest)
				&& (isPickupItemStatusApplicable(patronRequest) || isReturnedAtPatronLibrary(patronRequest));
		}

		return isPatronRequestStatusApplicable(patronRequest) &&
			( isLocalItemStatusApplicable(patronRequest) || isPickupItemStatusApplicable(patronRequest) );
	}

	private boolean isPatronRequestStatusApplicable(PatronRequest patronRequest) {
		return getPossibleSourceStatus().contains(patronRequest.getStatus());
	}

	private boolean isLocalItemStatusApplicable(PatronRequest patronRequest) {
		return patronRequest.getLocalItemStatus() != null && getPossibleLocalItemStatus().contains(patronRequest.getLocalItemStatus());
	}

	private boolean isPickupItemStatusApplicable(PatronRequest patronRequest) {
		return patronRequest.getPickupItemStatus() != null
			&& getPossibleLocalItemStatus().contains(patronRequest.getPickupItemStatus());
	}

	private boolean isReturnedAtPatronLibrary(PatronRequest patronRequest) {
		return Boolean.TRUE.equals(patronRequest.getLoanedAtPatronLibrary())
			&& isLocalItemStatusApplicable(patronRequest);
	}

	private boolean isSupplierLocalItemStatusApplicable(SupplierRequest supplierRequest) {
		return supplierRequest != null && supplierRequest.getLocalItemStatus() != null
			&& possibleSupplierLocalItemStatus.contains(supplierRequest.getLocalItemStatus());
	}

	private static boolean isExpedited(PatronRequest patronRequest) {
		return Boolean.TRUE.equals(patronRequest.getIsExpeditedCheckout())
			&& EXPEDITED_WORKFLOW.equals(patronRequest.getActiveWorkflow());
	}

	@Override
	public Mono<RequestWorkflowContext> attempt(RequestWorkflowContext ctx) {
		// The walk-up checkout also recorded a loan in the patron's own library, and nobody at that
		// library ever handles the book, so the return is recorded there too
		if (isExpedited(ctx.getPatronRequest())) {
			return checkInAtBorrower(ctx)
				.flatMap(rwc -> {
					rwc.getPatronRequest().setStatus(PatronRequest.Status.RETURN_TRANSIT);
					return supplierReturnExpectedNotifier.notifyExpectedReturn(rwc);
				});
		}

		// The library the copy was not returned to still shows the loan, so DCB closes it there
		if(ctx.getPatronRequest().isUsingPickupAnywhereWorkflow()) {
			final Mono<RequestWorkflowContext> checkIn = isPickupItemStatusApplicable(ctx.getPatronRequest())
				? checkInAtBorrower(ctx)
				: checkInAtPickup(ctx);

			return checkIn
				// Explicitly set loaned on success to try and break out of the expedited checkout loop
				.doOnSuccess(patronRequest -> ctx.getPatronRequest().setStatus(PatronRequest.Status.RETURN_TRANSIT))
				.doOnError(error -> log.error("HandleBorrowerRequestReturnTransit attempt failed.", error));
		} else {
			ctx.getPatronRequest().setStatus(PatronRequest.Status.RETURN_TRANSIT);
			return supplierReturnExpectedNotifier.notifyExpectedReturn(ctx);
		}
	}

	@Override
	public List<Status> getPossibleSourceStatus() {
		return possibleSourceStatus;
	}

	public List<String> getPossibleLocalItemStatus() {
		return possibleLocalItemStatus;
	}
	
	@Override
	public Optional<PatronRequest.Status> getTargetStatus() {
		return Optional.of(PatronRequest.Status.RETURN_TRANSIT);
	}

	@Override
	public boolean attemptAutomatically() {
		return true;
	}

	@Override
	public String getName() {
		return "HandleBorrowerRequestReturnTransit";
	}

	@Override
	public List<DCBGuardCondition> getGuardConditions() {
		return List.of( new DCBGuardCondition("DCBPatronRequest state is LOANED and Item at Pickup Library, or at Patron Library after DCB's loan there, state is TRANSIT/AVAILABLE"));
	}

	@Override
	public List<DCBTransitionResult> getOutcomes() {
		return List.of(new DCBTransitionResult("RETURNED","RETURN_TRANSIT"));
	}

	private Mono<RequestWorkflowContext> checkInAtBorrower(RequestWorkflowContext rwc) {
		final PatronRequest patronRequest = rwc.getPatronRequest();

		return checkIn(rwc, rwc.getPatronSystemCode(), "borrowing library", () -> CheckInItemCommand.builder()
			.localRequestId(patronRequest.getLocalRequestId()) // The PATRONS's transaction ID
			.itemId(patronRequest.getLocalItemId())
			.itemBarcode(rwc.getSupplierRequest().getLocalItemBarcode())
			.holdingId(patronRequest.getLocalHoldingId())
			.bibId(patronRequest.getLocalBibId())
			.build());
	}

	// The pickup library's virtual item was created with the supplier's barcode
	private Mono<RequestWorkflowContext> checkInAtPickup(RequestWorkflowContext rwc) {
		final PatronRequest patronRequest = rwc.getPatronRequest();

		return checkIn(rwc, rwc.getPickupSystemCode(), "pickup library", () -> CheckInItemCommand.builder()
			.localRequestId(patronRequest.getPickupRequestId())
			.itemId(patronRequest.getPickupItemId())
			.itemBarcode(rwc.getSupplierRequest().getLocalItemBarcode())
			.holdingId(patronRequest.getPickupHoldingId())
			.bibId(patronRequest.getPickupBibId())
			.build());
	}

	private Mono<RequestWorkflowContext> checkIn(RequestWorkflowContext rwc, String systemCode, String library,
		Supplier<CheckInItemCommand> command) {

		if (systemCode == null) {
			log.error("Missing system code for check-in at the {}.", library);
			return Mono.error(new IllegalStateException(
				"Cannot perform check-in at the " + library + ": missing critical data."));
		}

		return hostLmsService.getClientFor(systemCode)
			.flatMap(hostLmsClient -> hostLmsClient.checkInItem(command.get()))
			.doOnSuccess(response -> log.debug("Successfully checked in item at the {}.", library))
			.thenReturn(rwc)
			.onErrorResume(error -> {
				log.error("An error has occurred with the check-in at the {}", library, error);
				// The virtual item is still on loan there: cleanup cannot delete it, and that library goes
				// on treating it as a loan
				rwc.getPatronRequest().setNeedsAttention(Boolean.TRUE);

				return patronRequestAuditService
					.addAuditEntry(rwc.getPatronRequest(), "Check-in at " + library + " failed: " + error.getMessage())
					.thenReturn(rwc);
			});
	}
}
