package org.olf.dcb.request.workflow;

import static org.olf.dcb.core.interaction.UnexpectedHttpResponseProblem.hasUnknownOutcome;
import static org.olf.dcb.core.model.PatronRequest.Status.ERROR;
import static org.olf.dcb.core.model.WorkflowConstants.EXPEDITED_WORKFLOW;
import static org.olf.dcb.utils.PropertyAccessUtils.getValue;
import static org.olf.dcb.utils.PropertyAccessUtils.getValueOrNull;

import java.util.HashMap;
import java.util.Map;

import org.olf.dcb.core.HostLmsService;
import org.olf.dcb.core.interaction.CancelHoldRequestParameters;
import org.olf.dcb.core.interaction.HostLmsClient;
import org.olf.dcb.core.model.PatronIdentity;
import org.olf.dcb.core.model.PatronRequest;
import org.olf.dcb.core.model.PatronRequest.Status;
import org.olf.dcb.core.model.SupplierRequest;
import org.olf.dcb.request.fulfilment.PatronRequestAuditService;
import org.olf.dcb.request.lifecycle.LifecycleCapabilityResolver;
import org.olf.dcb.request.lifecycle.LifecycleRole;
import org.olf.dcb.request.lifecycle.StrategyType;
import org.olf.dcb.request.resolution.SupplierRequestService;
import org.olf.dcb.request.review.LenderRecords;
import org.olf.dcb.request.review.LibraryRecordReader;
import org.olf.dcb.storage.PatronRequestRepository;

import jakarta.inject.Singleton;
import lombok.extern.slf4j.Slf4j;
import reactor.core.publisher.Mono;

/**
 * Settles the lender's hold when a request enters Error: a copy that has not left is released for the
 * lender's own patrons, and one that has left is kept and the request flagged for staff. A local request
 * and a walk-up keep their hold.
 */
@Slf4j
@Singleton
public class LenderHoldOnError {
	public static final String CANCELLED =
		"Request in Error: cancelled the hold at %s (hold %s) because the item had not left. Roll back to try again.";
	public static final String ALREADY_LEFT =
		"Request in Error: the item has already left %s, so its hold was kept. Roll back so the item can be received, or clean up once it is back with the lender.";
	public static final String NOT_READ =
		"Request in Error: could not read %s, so its hold was kept. Check for updates when %s answers.";
	public static final String OUTCOME_UNKNOWN =
		"Request in Error: the step that failed may have completed, so the hold at %s was kept. Check for updates before retrying.";
	public static final String CANCEL_FAILED =
		"Request in Error: could not cancel the hold at %s (hold %s), so it was kept. Cancel it at %s, or clean up the request.";
	public static final String UNCLEAR =
		"Request in Error: could not tell whether the item has left %s (item %s, hold %s), so its hold was kept.";

	private final HostLmsService hostLmsService;
	private final SupplierRequestService supplierRequestService;
	private final PatronRequestAuditService patronRequestAuditService;
	private final PatronRequestRepository patronRequestRepository;
	private final LifecycleCapabilityResolver capabilityResolver;
	private final LibraryRecordReader libraryRecordReader;

	public LenderHoldOnError(HostLmsService hostLmsService, SupplierRequestService supplierRequestService,
		PatronRequestAuditService patronRequestAuditService, PatronRequestRepository patronRequestRepository,
		LifecycleCapabilityResolver capabilityResolver, LibraryRecordReader libraryRecordReader) {

		this.hostLmsService = hostLmsService;
		this.supplierRequestService = supplierRequestService;
		this.patronRequestAuditService = patronRequestAuditService;
		this.patronRequestRepository = patronRequestRepository;
		this.capabilityResolver = capabilityResolver;
		this.libraryRecordReader = libraryRecordReader;
	}

	/** Never fails: a request already saved in Error must stay there whatever happens here. */
	public Mono<Void> settle(PatronRequest patronRequest, Status fromStatus, Throwable cause) {
		if (patronRequest == null || patronRequest.getId() == null || fromStatus == ERROR) {
			return Mono.empty();
		}

		// A local request's hold is the patron's own at their own library, which DCB is not a party to
		if (patronRequest.isUsingLocalWorkflow()) {
			return Mono.empty();
		}

		// A walk-up keeps the lender's hold: its copy is in hand at the lender's desk, not on a shelf
		if (isWalkUp(patronRequest)) {
			return Mono.empty();
		}

		// Not the full workflow context: building it audits its own failures, and Error needs only the lender
		return Mono.defer(() -> supplierRequestService.findActiveSupplierRequestFor(patronRequest))
			.flatMap(supplierRequest -> settle(patronRequest, supplierRequest, cause))
			.onErrorResume(error -> {
				log.error("Could not settle the lender's hold for patron request {} in Error", patronRequest.getId(), error);
				return Mono.empty();
			})
			.then();
	}

	// The flag alone is not a walk-up: a request carrying it that resolved to another workflow is
	// supplied as any other, from a copy on the lender's shelf
	private static boolean isWalkUp(PatronRequest patronRequest) {
		return Boolean.TRUE.equals(patronRequest.getIsExpeditedCheckout())
			&& EXPEDITED_WORKFLOW.equals(patronRequest.getActiveWorkflow());
	}

	/** Whether a lender's holds are DCB's to cancel: declarative lenders (the ORS Appliance) settle their own. */
	public Mono<Boolean> isImperativeLender(String hostLmsCode) {
		return hostLmsService.findByCode(hostLmsCode)
			.map(lenderSystem -> capabilityResolver.placementStrategy(lenderSystem, LifecycleRole.SUPPLIER)
				!= StrategyType.DECLARATIVE)
			.defaultIfEmpty(false);
	}

	private Mono<Void> settle(PatronRequest patronRequest, SupplierRequest supplierRequest, Throwable cause) {
		if (supplierRequest.getLocalId() == null || supplierRequest.getHostLmsCode() == null
			|| LenderRecords.isGone(supplierRequest.getLocalStatus())) {

			return Mono.empty();
		}

		return isImperativeLender(supplierRequest.getHostLmsCode())
			.filter(Boolean::booleanValue)
			.flatMap(imperative -> hasUnknownOutcome(cause)
				? keepAndFlag(patronRequest, supplierRequest,
					OUTCOME_UNKNOWN.formatted(LibraryRecordReader.lenderName(supplierRequest)), Map.of())
				: libraryRecordReader.readLender(supplierRequest)
					.flatMap(lender -> decide(patronRequest, supplierRequest, lender)));
	}

	private Mono<Void> decide(PatronRequest patronRequest, SupplierRequest supplierRequest, LenderRecords lender) {
		final var name = lender.lender();

		if (!lender.wasRead()) {
			return keepAndFlag(patronRequest, supplierRequest, NOT_READ.formatted(name, name),
				Map.of("readError", lender.readError()));
		}

		final var details = Map.<String, Object>of("lenderItemStatus", getValue(lender.itemStatus(), "Unknown"),
			"lenderHoldStatus", getValue(lender.holdStatus(), "Unknown"));

		if (lender.isHoldGone()) {
			return recordHoldStatus(supplierRequest, lender.holdStatus()).then();
		}

		if (lender.hasLeft()) {
			return keepAndFlag(patronRequest, supplierRequest, ALREADY_LEFT.formatted(name), details);
		}

		if (lender.isCancellable()) {
			return hostLmsService.getClientFor(supplierRequest.getHostLmsCode())
				.flatMap(client -> cancel(client, patronRequest, supplierRequest, name));
		}

		return keepAndFlag(patronRequest, supplierRequest,
			UNCLEAR.formatted(name, details.get("lenderItemStatus"), details.get("lenderHoldStatus")), details);
	}

	private Mono<Void> cancel(HostLmsClient client, PatronRequest patronRequest,
		SupplierRequest supplierRequest, String lender) {

		final var holdId = supplierRequest.getLocalId();

		return client.cancelHoldRequest(CancelHoldRequestParameters.builder()
				.localRequestId(holdId)
				.localItemId(supplierRequest.getLocalItemId())
				.patronId(getValueOrNull(supplierRequest, SupplierRequest::getVirtualIdentity, PatronIdentity::getLocalId))
				.build())
			.then(Mono.defer(() -> libraryRecordReader.readLenderHold(client, supplierRequest)))
			.flatMap(status -> recordHoldStatus(supplierRequest, status))
			.then(audit(patronRequest, CANCELLED.formatted(lender, holdId), auditData(supplierRequest, Map.of())))
			.onErrorResume(cancelError -> keepAndFlag(patronRequest, supplierRequest,
				CANCEL_FAILED.formatted(lender, holdId, lender), Map.of("cancelError", messageOf(cancelError))));
	}

	// Recorded as tracking would, so a roll back reads the hold as gone and moves on to the next lender
	private Mono<SupplierRequest> recordHoldStatus(SupplierRequest supplierRequest, String status) {
		return supplierRequestService.updateSupplierRequest(supplierRequest.toBuilder().localStatus(status).build());
	}

	private Mono<Void> keepAndFlag(PatronRequest patronRequest, SupplierRequest supplierRequest,
		String description, Map<String, Object> details) {

		return Mono.from(patronRequestRepository.updateNeedsAttention(patronRequest.getId(), true))
			.then(audit(patronRequest, description, auditData(supplierRequest, details)));
	}

	private Mono<Void> audit(PatronRequest patronRequest, String description, Map<String, Object> data) {
		return patronRequestAuditService.addAuditEntry(patronRequest, description, data).then();
	}

	private static Map<String, Object> auditData(SupplierRequest supplierRequest, Map<String, Object> details) {
		final var data = new HashMap<String, Object>(details);
		data.put("supplierHostLmsCode", supplierRequest.getHostLmsCode());
		data.put("supplierHoldId", supplierRequest.getLocalId());
		data.put("supplierItemId", getValue(supplierRequest.getLocalItemId(), "Unknown"));
		return data;
	}

	private static String messageOf(Throwable error) {
		return getValue(error.getMessage(), error.getClass().getSimpleName());
	}
}
