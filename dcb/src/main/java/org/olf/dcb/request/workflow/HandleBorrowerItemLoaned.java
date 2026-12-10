package org.olf.dcb.request.workflow;

import static org.olf.dcb.request.fulfilment.PatronRequestAuditService.auditThrowable;
import static org.olf.dcb.utils.PropertyAccessUtils.getValueOrNull;
import static services.k_int.utils.MapUtils.putNonNullValue;

import java.util.HashMap;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

import org.olf.dcb.core.HostLmsService;
import org.olf.dcb.core.interaction.CheckoutItemCommand;
import org.olf.dcb.core.interaction.HostLmsClient;
import org.olf.dcb.core.interaction.HostLmsItem;
import org.olf.dcb.core.model.PatronIdentity;
import org.olf.dcb.core.model.PatronRequest;
import org.olf.dcb.core.model.PatronRequest.Status;
import org.olf.dcb.core.model.SupplierRequest;
import org.olf.dcb.request.fulfilment.PatronRequestAuditService;
import org.olf.dcb.request.fulfilment.RequestWorkflowContext;
import org.olf.dcb.statemodel.DCBGuardCondition;
import org.olf.dcb.statemodel.DCBTransitionResult;
import org.olf.dcb.storage.PatronRequestRepository;

import jakarta.inject.Named;
import jakarta.inject.Singleton;
import lombok.extern.slf4j.Slf4j;
import reactor.core.publisher.Mono;

@Slf4j
@Singleton
@Named("BorrowerRequestLoaned")
public class HandleBorrowerItemLoaned implements PatronRequestStateTransition {
	private final PatronRequestRepository patronRequestRepository;
	private final HostLmsService hostLmsService;
	private final PatronRequestAuditService patronRequestAuditService;
	private final BorrowerCheckoutRefusedAlarm borrowerCheckoutRefusedAlarm;

	private static final List<Status> possibleSourceStatus = List.of(Status.READY_FOR_PICKUP);
	private static final List<String> triggeringItemStates = List.of(HostLmsItem.ITEM_LOANED);

	public HandleBorrowerItemLoaned(PatronRequestRepository patronRequestRepository,
		HostLmsService hostLmsService,
		PatronRequestAuditService patronRequestAuditService,
		BorrowerCheckoutRefusedAlarm borrowerCheckoutRefusedAlarm) {

		this.patronRequestRepository = patronRequestRepository;
		this.hostLmsService = hostLmsService;
		this.patronRequestAuditService = patronRequestAuditService;
		this.borrowerCheckoutRefusedAlarm = borrowerCheckoutRefusedAlarm;
	}

	@Override
	public boolean isApplicableFor(RequestWorkflowContext ctx) {

		final var isPossibleSourceStatus = getPossibleSourceStatus().contains(ctx.getPatronRequest().getStatus());
		final var isTriggeringLocalItemStatus = Optional.ofNullable(ctx.getPatronRequest().getLocalItemStatus())
			.map(triggeringItemStates::contains)
			.orElse(false);
		final var isTriggeringPickupItemStatus = Optional.ofNullable(ctx.getPatronRequest().getPickupItemStatus())
			.map(triggeringItemStates::contains)
			.orElse(false);

		return isPossibleSourceStatus && (isTriggeringLocalItemStatus || isTriggeringPickupItemStatus);
	}

	@Override
	public Mono<RequestWorkflowContext> attempt(RequestWorkflowContext ctx) {
		log.info("Execute action: HandleBorrowerItemLoaned...");
		ctx.getPatronRequest().setStatus(PatronRequest.Status.LOANED);

		// attempt a supplier side checkout to keep requests in both systems in sync
		return checkHomeItemOutToVirtualPatron(ctx)
			// we also need to handle the borrowing side when the real checkout was done at the pickup location
			.flatMap(this::handlePUAWorkflow)
			.flatMap(this::updatePatronRequest);
	}

	private Mono<RequestWorkflowContext> handlePUAWorkflow(RequestWorkflowContext ctx) {
		if (ctx.getPatronRequest().isUsingPickupAnywhereWorkflow()) {
			log.debug("PUA workflow");

			if (Optional.ofNullable(ctx.getPatronRequest().getLocalItemStatus())
				.map(triggeringItemStates::contains)
				.orElse(false)) {
				log.warn("PUA workflow, skipping home item checkout to local patron");
				ctx.getPatronRequest().setLoanedAtPatronLibrary(Boolean.TRUE);

				return Mono.just(ctx);
			}

			return checkHomeItemOutToLocalPatron(ctx);
		}

		return Mono.just(ctx);
	}

	public Mono<RequestWorkflowContext> checkHomeItemOutToVirtualPatron(
		RequestWorkflowContext rwc) {
		final var supplierRequest = rwc.getSupplierRequest();
		if (hasDeclarativeProtocol(supplierRequest)) {
			rwc.getWorkflowMessages().add(
				"Skipped supplier-side virtual patron checkout for declarative supplier request");
			return Mono.just(rwc);
		}

		if ((supplierRequest != null) &&
			(supplierRequest.getLocalItemId() != null) &&
			(rwc.getLenderSystemCode() != null) &&
			(rwc.getPatronVirtualIdentity() != null)) {

			// In some systems a patron can have multiple barcodes. In those systems getLocalBarcode will be encoded as [value, value, value]
			// So we trim the opening and closing [] and split on the ", " Otherwise just split on ", " just in case
			final String[] patron_barcodes = extractPatronBarcodes(rwc.getPatronVirtualIdentity().getLocalBarcode());

			if ((patron_barcodes != null) && (patron_barcodes.length > 0)) {

				String home_item_barcode = rwc.getSupplierRequest().getLocalItemBarcode();

				final var virtualIdentityId = getValueOrNull(rwc.getPatronVirtualIdentity(), PatronIdentity::getId);

				log.info("Update check home item out : {} to virtual identity {} at {}",
					home_item_barcode, virtualIdentityId, rwc.getLenderSystemCode());

				return hostLmsService.getClientFor(rwc.getLenderSystemCode())
					.flatMap(hostLmsClient -> checkoutItemToPatronIfEnabled(rwc, hostLmsClient, patron_barcodes))
					.doOnNext(srwc -> {
						String homeItemBarcode = Objects.toString(home_item_barcode, "unknown");
						String lenderSystemCode = Objects.toString(rwc.getLenderSystemCode(), "unknown");
						String message = String.format("Home item (b=%s@%s) checked out to virtual patron (identity %s)",
							homeItemBarcode, lenderSystemCode, virtualIdentityId
						);
						rwc.getWorkflowMessages().add(message);
					})
					.onErrorResume(error -> {
						log.error("Problem checking out item {} to the virtual patron at {}", home_item_barcode,
							rwc.getLenderSystemCode(), error);

						var auditData = new HashMap<String, Object>();
						auditData.put("virtual-identity-id", virtualIdentityId);
						auditData.put("home-item-barcode", home_item_barcode);
						auditData.put("lender-system-code", rwc.getLenderSystemCode());
						auditThrowable(auditData, "Throwable", error);

						// The loan stands, but without this checkout the lender's side is left as it was: Koha traps
						// the copy again when it comes home, Polaris shows it Transferred and routes it on check-in
						rwc.getPatronRequest().setNeedsAttention(Boolean.TRUE);

						return patronRequestAuditService
							.addAuditEntry(rwc.getPatronRequest(), "Virtual checkout failed : " + error.getMessage(), auditData)
							.thenReturn(rwc);
					})
					.thenReturn(rwc);
			} else {

				log.error("NO BARCODE FOR PATRON VIRTUAL IDENTITY. UNABLE TO CHECK OUT for request {}",
					getValueOrNull(rwc.getPatronRequest(), PatronRequest::getId));

				rwc.getPatronRequest().setNeedsAttention(Boolean.TRUE);

				return patronRequestAuditService.addAuditEntry(
						rwc.getPatronRequest(),
						"NO BARCODE FOR PATRON VIRTUAL IDENTITY. UNABLE TO CHECK OUT")
					.thenReturn(rwc);
			}
		} else {
			return auditMissingCheckoutData(rwc, supplierRequest);
		}
	}

	// Identifiers and what was missing only: an identity's or the context's toString carries barcodes
	private Mono<RequestWorkflowContext> auditMissingCheckoutData(RequestWorkflowContext rwc,
		SupplierRequest supplierRequest) {

		final var virtualIdentity = rwc.getPatronVirtualIdentity();

		final var message = ("Missing data attempting to set home item off campus: supplierRequestMissing=%s, "
			+ "localItemIdMissing=%s, lenderSystemCodeMissing=%s, virtualIdentityMissing=%s").formatted(
			supplierRequest == null,
			getValueOrNull(supplierRequest, SupplierRequest::getLocalItemId) == null,
			rwc.getLenderSystemCode() == null,
			virtualIdentity == null);

		final var auditData = new HashMap<String, Object>();
		putNonNullValue(auditData, "supplierRequestId", getValueOrNull(supplierRequest, SupplierRequest::getId));
		putNonNullValue(auditData, "virtualIdentityId", getValueOrNull(virtualIdentity, PatronIdentity::getId));

		log.error("{} for request {}, supplier request {}, virtual identity {}", message,
			getValueOrNull(rwc.getPatronRequest(), PatronRequest::getId),
			auditData.get("supplierRequestId"), auditData.get("virtualIdentityId"));

		return patronRequestAuditService.addAuditEntry(rwc.getPatronRequest(), message, auditData)
			.thenReturn(rwc);
	}

	private static boolean hasDeclarativeProtocol(
		SupplierRequest supplierRequest) {

		final var protocol = getValueOrNull(
			supplierRequest, SupplierRequest::getProtocol);
		return protocol != null && !protocol.isBlank();
	}

	private Mono<RequestWorkflowContext> checkoutItemToPatronIfEnabled(
		RequestWorkflowContext rwc, HostLmsClient hostLmsClient, String[] patronBarcode) {

		final var supplierRequest = rwc.getSupplierRequest();

		if ( hostLmsClient.reflectPatronLoanAtSupplier() ) {

			return hostLmsClient.checkOutItemToPatron(lenderCheckoutCommand(rwc, patronBarcode[0]))
				.doOnNext(resp -> log.debug("checkOutItemToPatron returned {}", resp))
				.thenReturn(rwc);
		}
		else {
			rwc.getWorkflowMessages().add("reflectPatronLoanAtSupplier disabled for this client");
			return Mono.just(rwc);
		}
	}

	private static CheckoutItemCommand lenderCheckoutCommand(RequestWorkflowContext rwc, String virtualPatronBarcode) {
		final var supplierRequest = rwc.getSupplierRequest();

		return CheckoutItemCommand.builder()
			.itemId(supplierRequest.getLocalItemId())
			.itemBarcode(supplierRequest.getLocalItemBarcode())
			.patronId(rwc.getPatronVirtualIdentity().getLocalId())
			.patronBarcode(virtualPatronBarcode)
			.localRequestId(supplierRequest.getLocalId())
			.libraryCode(supplierRequest.getLocalItemLocationCode())
			.virtualPatron(true)
			.build();
	}

	/**
	 * The lender checkout alone, failing rather than auditing, for a person retrying one that failed.
	 * Errors when the request lacks what the checkout needs or the lender's system refuses.
	 */
	public Mono<String> checkOutAtLender(RequestWorkflowContext rwc, HostLmsClient lenderClient) {
		final var supplierRequest = rwc.getSupplierRequest();
		final String[] barcodes = extractPatronBarcodes(getValueOrNull(rwc,
			RequestWorkflowContext::getPatronVirtualIdentity, PatronIdentity::getLocalBarcode));

		if (supplierRequest == null || supplierRequest.getLocalItemId() == null
			|| barcodes == null || barcodes.length == 0) {

			return Mono.error(new IllegalStateException(
				"The request has no lender item or virtual patron barcode to check out with"));
		}

		return lenderClient.checkOutItemToPatron(lenderCheckoutCommand(rwc, barcodes[0]));
	}

	private String[] extractPatronBarcodes(String inputstr) {
		String[] result = null;
		if (inputstr != null) {
			if (inputstr.startsWith("[")) {
				result = inputstr.substring(1, inputstr.length() - 1).split(", ");
			} else {
				return inputstr.split(", ");
			}
		}
		return result;
	}

	public Mono<RequestWorkflowContext> checkHomeItemOutToLocalPatron(RequestWorkflowContext rwc) {
		log.debug("checkHomeItemOutToLocalPatron");

		final var command = buildCheckoutCommand(rwc);

		return hostLmsService.getClientFor(rwc.getPatronSystemCode())
			.flatMap(hostLmsClient -> hostLmsClient.checkOutItemToPatron(command))
			// The virtual item is lent now. Its last tracked status may say available, which
			// HandleBorrowerRequestReturnTransit would read as returned in this same pass
			.doOnNext(ok -> rwc.getPatronRequest()
				.setLocalItemStatus(HostLmsItem.ITEM_LOANED)
				.setLoanedAtPatronLibrary(Boolean.TRUE))
			.map(ok -> logSuccessfulCheckout(rwc, command.getItemId()))
			.onErrorResume(error -> handleCheckoutError(error, rwc, command.getItemId()));
	}

	private CheckoutItemCommand buildCheckoutCommand(RequestWorkflowContext rwc) {

		final var patronRequest = getValueOrNull(rwc, RequestWorkflowContext::getPatronRequest);
		final var localItemId = getValueOrNull(patronRequest, PatronRequest::getLocalItemId);
		final String[] patronBarcodes = extractPatronBarcodes(
			getValueOrNull(rwc, RequestWorkflowContext::getPatronHomeIdentity, PatronIdentity::getLocalBarcode));
		final var homeIdentityLocalId = getValueOrNull(rwc, RequestWorkflowContext::getPatronHomeIdentity, PatronIdentity::getLocalId);
		final var localRequestId = getValueOrNull(rwc, RequestWorkflowContext::getPatronRequest, PatronRequest::getLocalRequestId);
		final var libraryCode = getValueOrNull(rwc, RequestWorkflowContext::getPatronHomeIdentity, PatronIdentity::getLocalHomeLibraryCode);

		return CheckoutItemCommand.builder()
			.itemId(localItemId)
			// The virtual item carries the supplier's item barcode, and Alma looks the item up by it
			.itemBarcode(getValueOrNull(rwc, RequestWorkflowContext::getSupplierRequest,
				SupplierRequest::getLocalItemBarcode))
			.patronId(homeIdentityLocalId)
			.patronBarcode(firstBarcode(patronBarcodes))
			.localRequestId(localRequestId)
			.libraryCode(libraryCode)
			.build();
	}

	private static String firstBarcode(String[] barcodes) {
		return barcodes != null && barcodes.length > 0 ? barcodes[0] : null;
	}

	private RequestWorkflowContext logSuccessfulCheckout(RequestWorkflowContext rwc, String localItemId) {
		String patronSystemCode = Objects.toString(rwc.getPatronSystemCode(), "unknown");
		String message = String.format("Home item (b=%s@%s) checked out to home patron (identity %s)",
			localItemId, patronSystemCode, homeIdentityId(rwc));
		rwc.getWorkflowMessages().add(message);

		return rwc;
	}

	private static UUID homeIdentityId(RequestWorkflowContext rwc) {
		return getValueOrNull(rwc, RequestWorkflowContext::getPatronHomeIdentity, PatronIdentity::getId);
	}

	private Mono<RequestWorkflowContext> handleCheckoutError(Throwable error, RequestWorkflowContext rwc,
		String localItemId) {
		log.error("Problem checking out item {} to the home patron at {}", localItemId,
			rwc.getPatronSystemCode(), error);

		var auditData = new HashMap<String, Object>();
		auditData.put("patron-identity-id", homeIdentityId(rwc));
		auditData.put("home-item-id", localItemId);
		auditData.put("patron-system-code", rwc.getPatronSystemCode());
		auditThrowable(auditData, "Throwable", error);

		// The physical loan already happened at the pickup library, so this does not fail the
		// request - but the patron's own library now has no record of it, which is for a person
		rwc.getPatronRequest().setNeedsAttention(Boolean.TRUE);

		return patronRequestAuditService
			.addAuditEntry(rwc.getPatronRequest(), "Patron checkout failed : " + error.getMessage(), auditData)
			.then(Mono.defer(() -> borrowerCheckoutRefusedAlarm.raise(rwc.getPatronSystemCode(),
				rwc.getPatronRequest().getId())))
			.thenReturn(rwc);
	}

	private Mono<RequestWorkflowContext> handleMissingPatronBarcode(RequestWorkflowContext rwc) {
		log.error("NO BARCODE FOR PATRON HOME IDENTITY. UNABLE TO CHECK OUT for request {}",
			rwc.getPatronRequest().getId());

		return patronRequestAuditService.addAuditEntry(
				rwc.getPatronRequest(),
				"NO BARCODE FOR PATRON HOME IDENTITY. UNABLE TO CHECK OUT")
			.thenReturn(rwc);
	}

	private Mono<RequestWorkflowContext> updatePatronRequest(RequestWorkflowContext requestWorkflowContext) {
		return Mono.from(patronRequestRepository.saveOrUpdate(requestWorkflowContext.getPatronRequest()))
			.thenReturn(requestWorkflowContext);
	}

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
		return "HandleBorrowerItemLoaned";
	}

	@Override
	public List<DCBGuardCondition> getGuardConditions() {
		return List.of(new DCBGuardCondition("DCBRequestStatus is ( READY_FOR_PICKUP OR RECEIVED_AT_PICKUP OR PICKUP_TRANSIT ) AND ItemStatus is LOANED"));
	}

	@Override
	public List<DCBTransitionResult> getOutcomes() {
		return List.of(new DCBTransitionResult("LOANED",PatronRequest.Status.LOANED.toString()));
	}
}
