package org.olf.dcb.request.workflow;

import static org.olf.dcb.core.interaction.HostLmsItem.ITEM_MISSING;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Function;

import org.olf.dcb.core.HostLmsService;
import org.olf.dcb.core.interaction.HostLmsItem;
import org.olf.dcb.core.interaction.RenewalBlockingHolds;
import org.olf.dcb.core.model.HostLms;
import org.olf.dcb.core.model.PatronRequest;
import org.olf.dcb.core.model.PatronRequestAudit;
import org.olf.dcb.core.model.PatronRequest.Status;
import org.olf.dcb.core.model.SupplierRequest;
import org.olf.dcb.request.fulfilment.PatronRequestAuditService;
import org.olf.dcb.request.fulfilment.RequestWorkflowContext;
import org.olf.dcb.statemodel.DCBGuardCondition;
import org.olf.dcb.statemodel.DCBTransitionResult;
import org.olf.dcb.storage.PatronRequestRepository;

import io.micronaut.core.annotation.Nullable;
import jakarta.inject.Named;
import jakarta.inject.Singleton;
import lombok.extern.slf4j.Slf4j;
import org.olf.dcb.storage.SupplierRequestRepository;
import reactor.core.publisher.Mono;

/**
 * Back at the owning institution, a patron has placed a hold on a loaned item
 */
@Slf4j
@Singleton
@Named("SupplierHoldDetected")
public class HandleSupplierHoldDetected implements PatronRequestStateTransition {

	private final PatronRequestRepository patronRequestRepository;
	// Provider to prevent circular reference exception by allowing lazy access to this singleton.
	private final SupplierRequestRepository supplierRequestRepository;
	private final PatronRequestAuditService auditService;
	private final HostLmsService hostLmsService;
	private final BorrowerRenewalBlock borrowerRenewalBlock;

	private static final List<Status> possibleSourceStatus = List.of(Status.LOANED);
	
	public HandleSupplierHoldDetected(PatronRequestRepository patronRequestRepository, SupplierRequestRepository supplierRequestRepository,
		PatronRequestAuditService auditService, HostLmsService hostLmsService, BorrowerRenewalBlock borrowerRenewalBlock) {

		this.patronRequestRepository = patronRequestRepository;
		this.auditService = auditService;
		this.hostLmsService = hostLmsService;
		this.supplierRequestRepository = supplierRequestRepository;
		this.borrowerRenewalBlock = borrowerRenewalBlock;
	}

	@Override
	public boolean isApplicableFor(RequestWorkflowContext ctx) {
		// Applicable if LOANED, if supplier request is not null, and a hold count exists at the supplier
		// And of course only if the renewal status is ALLOWED (i.e. we didn't already prevent renewals, and renewals are supported)
		// A potential extension might be to check the item status here too: if it will never be renewable, we could save some pain and auto-prevent renewals.

		return ( getPossibleSourceStatus().contains(ctx.getPatronRequest().getStatus()) ) &&
			( ctx.getSupplierRequest() != null ) &&
				shouldPreventRenewal(ctx) && 	(
					(ctx.getPatronRequest().getRenewalStatus() == null) ||
					(PatronRequest.RenewalStatus.ALLOWED == ctx.getPatronRequest().getRenewalStatus()));
	}

	/** Return true if there is still a hold on the supplier after checkout.
	 * But we need some guards just in case we've not got the correct hold count.
	 * And we need to make sure we allow the initial loan, as sometimes there is a delay*/

	@Override
	public Mono<RequestWorkflowContext> attempt(RequestWorkflowContext ctx) {
		log.info("PR {} detected that a hold has been placed at the owning library. verifying...", ctx.getPatronRequest().getId());

		// At this point, we think we have detected a hold. But we need to check that
		// As sometimes DCB will not update the local hold count in time
		// So we will end up always preventing renewals if we do not check the current value.
		final var supplierRequest = ctx.getSupplierRequest();
		final var supplierSystemCode = supplierRequest.getHostLmsCode();

		final var supplierItemId = HostLmsItem.builder()
			.localId(supplierRequest.getLocalItemId())
			.localRequestId(supplierRequest.getLocalId())
			.bibId(supplierRequest.getLocalBibId())
			.holdingId(supplierRequest.getLocalHoldingId())
			.build();

		// Quick check of the actual item. Does it really have a hold?
		return hostLmsService.getClientFor(supplierSystemCode)
			.flatMap(client -> Mono.from(client.getItem(supplierItemId)))
			// Alma and Koha answer a vanished item with nothing, Sierra and Polaris with MISSING
			.switchIfEmpty(Mono.error(() -> supplierItemGone(supplierRequest)))
			.flatMap(freshItem -> {
				log.info("Lender item {} at {}: {} hold(s), {} title-level", freshItem.getLocalId(), supplierSystemCode,
					freshItem.getHoldCount(), freshItem.getTitleHoldCount());
				// Unknown is not zero: saving 0 would erase the hold tracking saw, and skip prevention
				if (freshItem.getHoldCount() == null) {
					return Mono.error(ITEM_MISSING.equals(freshItem.getStatus())
						? supplierItemGone(supplierRequest)
						: new IllegalStateException(supplierSystemCode
							+ " did not report a hold count for item " + supplierRequest.getLocalItemId()));
				}

				final int freshHoldCount = freshItem.getHoldCount();
				// We set the new value, and, just to be sure, we persist it also.
				// We should probably NOT do this if it's the same as the old hold count
				// We should also probably update the whole item on the supplier request?
				supplierRequest.setLocalHoldCount(freshHoldCount);
				return Mono.from(supplierRequestRepository.saveOrUpdate(supplierRequest))
					.doOnSuccess(sr -> log.debug("Updated local hold count cache for PR {} to {}", ctx.getPatronRequest().getId(), freshHoldCount))
					.thenReturn(freshItem);
			})
			.flatMap(freshItem -> {
				// Now we know that we have got the up-to-date hold value
				if (freshItem.getHoldCount() > 0) {
					log.debug("Holds confirmed ({}). Preventing renewals at borrowing library.", freshItem.getHoldCount());
					return executePreventRenewal(ctx, patronRequest -> auditService.addAuditEntry(patronRequest,
						"Hold confirmed at owning Library. Borrowing Library told to prevent renewals",
						holdCounts(freshItem, ctx.getLenderSystem())));
				} else {
					log.info("False positive detected (Count is 0). DB updated. Skipping renewal prevention.");
					return auditService.addAuditEntry(ctx.getPatronRequest(),
							"Renewal not prevented: hold count checked in the local system and verified as 0.") //
						.thenReturn(ctx);				}
			})
			.onErrorResume(error -> {
				log.error("Error verifying supplier hold count for PR {}. Defaulting to proceeding with caution.", ctx.getPatronRequest().getId(), error);
				return auditService.addAuditEntry(ctx.getPatronRequest(),
						"Error verifying supplier hold count (" + error.getMessage() + "). Defaulting to preventing renewals.") //
					.then(executePreventRenewal(ctx, patronRequest -> auditService.addAuditEntry(patronRequest,
						"Borrowing Library told to prevent renewals")));
			});
	}

	private static IllegalStateException supplierItemGone(SupplierRequest supplierRequest) {
		return new IllegalStateException(supplierRequest.getHostLmsCode() + " no longer has item "
			+ supplierRequest.getLocalItemId() + ", so it cannot say whether anyone is waiting for it");
	}

	// Which kind of hold caused a block, and the lending library's rule that counted it
	private static Map<String, Object> holdCounts(HostLmsItem supplierItem, @Nullable HostLms lender) {
		final var counts = new HashMap<String, Object>();
		counts.put("holdCount", supplierItem.getHoldCount());

		if (supplierItem.getTitleHoldCount() != null) {
			counts.put("titleHoldCount", supplierItem.getTitleHoldCount());
		}

		final Map<String, Object> config = lender == null || lender.getClientConfig() == null
			? Map.of() : lender.getClientConfig();

		if (config.get(RenewalBlockingHolds.KEY) != null) {
			counts.put(RenewalBlockingHolds.KEY, config.get(RenewalBlockingHolds.KEY));
		}

		RenewalBlockingHolds.titleHoldsPerCopy(config)
			.ifPresent(perCopy -> counts.put(RenewalBlockingHolds.PER_COPY_KEY, perCopy));

		if (config.get(RenewalBlockingHolds.COPY_STATUSES_KEY) != null) {
			counts.put(RenewalBlockingHolds.COPY_STATUSES_KEY, config.get(RenewalBlockingHolds.COPY_STATUSES_KEY));
		}

		return counts;
	}

	private Mono<RequestWorkflowContext> executePreventRenewal(RequestWorkflowContext ctx,
		Function<PatronRequest, Mono<PatronRequestAudit>> auditOutcome) {

		return borrowerRenewalBlock.prevent(ctx, auditOutcome);
	}

	/** Return true if there is still a hold on the supplier after checkout.
	 * But we need some guards just in case we've not got the correct hold count.
	 * And we need to make sure we allow the initial loan, as sometimes there is a delay*/
	private static boolean shouldPreventRenewal(RequestWorkflowContext ctx) {
		if (ctx.getSupplierRequest() != null) {
			int hold_count = ctx.getSupplierRequest().getLocalHoldCount() != null ? ctx.getSupplierRequest().getLocalHoldCount() : 0;
			// When we reach LOANED, the following questions need to be asked
			// Does the SUPPLIER item have a hold?
			// If no, we should NOT prevent renewal
			// If we think it does have a hold, we must be sure that this is a current hold, and we're not lagging detecting our own hold
			if (hold_count == 0) {
				log.debug("No holds! Renewal is allowed");
				return false;
			} else {
				log.debug("Hold up! Renewal not allowed ..");
				return true;
			}
		} else {
			// Fail-safe: do not prevent renewals unless we are sure there are still holds
			// See the 8.46.1 regression failure where everything broke - CH
			return false;
		}
	};

	@Override
	public List<Status> getPossibleSourceStatus() {
		return possibleSourceStatus;
	}
	
	@Override
	public Optional<PatronRequest.Status> getTargetStatus() {
		return Optional.of(PatronRequest.Status.LOANED);
	}

	@Override
	public boolean attemptAutomatically() {
		return true;
	}

	@Override
	public String getName() {
		return "HandleSupplierHoldDetected";
	}

	@Override
	public List<DCBGuardCondition> getGuardConditions() {
		return List.of( new DCBGuardCondition("DCBPatronRequest state is LOANED and detected a hold placed on the Supplier item"));
	}

	@Override
	public List<DCBTransitionResult> getOutcomes() {
		return List.of( new DCBTransitionResult("LOANED",PatronRequest.Status.LOANED.toString()));
	}
}
