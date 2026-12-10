package org.olf.dcb.request.workflow;

import static org.olf.dcb.core.model.FunctionalSettingType.TRIGGER_SUPPLIER_RENEWAL;
import static org.olf.dcb.core.model.PatronRequest.RenewalStatus.DISALLOWED;
import static org.olf.dcb.core.model.PatronRequest.RenewalStatus.UNSUPPORTED;
import static org.olf.dcb.core.model.PatronRequest.Status.LOANED;
import static org.olf.dcb.request.fulfilment.PatronRequestAuditService.auditThrowable;
import static org.olf.dcb.utils.PropertyAccessUtils.getValueOrNull;
import static services.k_int.utils.StringUtils.parseList;

import java.time.Duration;
import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;

import org.olf.dcb.core.ConsortiumService;
import org.olf.dcb.core.HostLmsService;
import org.olf.dcb.core.interaction.HostLmsItem;
import org.olf.dcb.core.interaction.HostLmsRenewal;
import org.olf.dcb.core.interaction.PreventRenewalCommand;
import org.olf.dcb.core.interaction.RenewalRefusal;
import org.olf.dcb.core.model.Alarm;
import org.olf.dcb.core.model.PatronIdentity;
import org.olf.dcb.core.model.PatronRequest;
import org.olf.dcb.core.model.PatronRequest.Status;
import org.olf.dcb.core.model.SupplierRequest;
import org.olf.dcb.core.svc.AlarmsService;
import org.olf.dcb.request.fulfilment.PatronRequestAuditService;
import org.olf.dcb.request.fulfilment.RequestWorkflowContext;

import io.micronaut.context.annotation.Prototype;
import io.micronaut.core.annotation.Nullable;
import lombok.extern.slf4j.Slf4j;
import reactor.core.publisher.Mono;
import services.k_int.utils.UUIDUtils;

@Slf4j
@Prototype
public class SupplierRenewalTransition implements PatronRequestStateTransition {
	private final PatronRequestAuditService patronRequestAuditService;
	private final ConsortiumService consortiumService;
	private final HostLmsService hostLmsService;
	private final AlarmsService alarmsService;
	private final BorrowerRenewalBlock borrowerRenewalBlock;

	private static final List<Status> possibleSourceStatus = List.of(LOANED);
	private static final String RENEWAL_TRIGGERED = "Supplier renewal : Triggered";
	private static final String RENEWAL_PLACED = "Supplier renewal : Placed";
	private static final String LENDER_DUE_FIRST =
		"Supplier renewal : The lending library's due date is earlier than the borrowing library's";
	private static final String RENEWAL_BLOCKED_AT_BORROWER =
		"Supplier renewal : Refused, so the borrowing library was told to prevent renewals";
	// The same lifetime as the other accumulating alarms; each occurrence extends it
	private static final Duration LOANS_DIVERGE_ALARM_LIFETIME = Duration.ofDays(5);
	// Library systems record a due time, so two loans due on the same day can differ by hours
	private static final Duration DUE_DATE_TOLERANCE = Duration.ofDays(1);

	public SupplierRenewalTransition(
		PatronRequestAuditService patronRequestAuditService,
		ConsortiumService consortiumService,
		HostLmsService hostLmsService,
		AlarmsService alarmsService,
		BorrowerRenewalBlock borrowerRenewalBlock) {

		this.patronRequestAuditService = patronRequestAuditService;
		this.consortiumService = consortiumService;
		this.hostLmsService = hostLmsService;
		this.alarmsService = alarmsService;
		this.borrowerRenewalBlock = borrowerRenewalBlock;
	}

	@Override
	public Mono<RequestWorkflowContext> attempt(RequestWorkflowContext context) {
		return consortiumService.isEnabled(TRIGGER_SUPPLIER_RENEWAL)
			.flatMap(enabled -> {
				if (enabled) {
					if (isApplicableFor(context)) {
						return triggerSupplierRenewal(context);
					}
					else {
						log.warn("Supplier renewal was attempted but wasn't triggered");
						return Mono.just(context);
					}
				}
				else {
					// Update the renewal count so that the transition is not repeatedly triggered
					// when the setting is disabled
					return Mono.just(context)
						.map(RequestWorkflowContext::getPatronRequest)
						.flatMap(this::auditDisabled)
						.map(request -> request
							.setRenewalCount(request.getLocalRenewalCount())
							.setOutOfSequenceFlag(true))
						.map(context::setPatronRequest);
				}
			});
	}

	private Mono<PatronRequest> auditDisabled(PatronRequest patronRequest) {
		final var message = "Supplier renewal : Skipping supplier renewal as setting disabled";

		final var auditData = new HashMap<String, Object>();

		auditData.put("renewalCount", getValueOrNull(patronRequest, PatronRequest::getRenewalCount));
		auditData.put("localRenewalCount", getValueOrNull(patronRequest, PatronRequest::getLocalRenewalCount));

		return patronRequestAuditService.addAuditEntry(patronRequest, message, auditData)
			.map(audit -> patronRequest);
	}

	private Mono<RequestWorkflowContext> triggerSupplierRenewal(RequestWorkflowContext ctx) {
		final var patronRequest = ctx.getPatronRequest();
		final var supplierRequest = ctx.getSupplierRequest();

		final var auditData = createAuditData(patronRequest, supplierRequest);

		log.info(RENEWAL_TRIGGERED);

		return patronRequestAuditService.addAuditEntry(patronRequest, RENEWAL_TRIGGERED, auditData)
			.flatMap(audit -> processRenewal(patronRequest, supplierRequest, ctx));
	}

	private Mono<RequestWorkflowContext> processRenewal(
		PatronRequest patronRequest, SupplierRequest supplierRequest, RequestWorkflowContext ctx) {

		// switchIfEmpty before the flatMap, because an empty outcome runs neither branch
		// below it and so leaves no audit entry at all. Every adapter that renews returns a
		// value or throws, so empty here means the renewal did not happen — whether from an
		// unsupported client or from no client being resolved for the supplier at all.
		return performRenewal(supplierRequest, ctx)
			.switchIfEmpty(Mono.error(() -> new NoRenewalOutcomeException(ctx.getLenderSystemCode())))
			// Only the lender's answer is classified: a failure after it renewed is not a refusal
			.materialize()
			.flatMap(outcome -> outcome.isOnError()
				? renewalFailure(patronRequest, outcome.getThrowable(), ctx)
				: renewalSuccess(patronRequest, outcome.get(), ctx));
	}

	private Mono<HostLmsRenewal> performRenewal(SupplierRequest supplierRequest, RequestWorkflowContext ctx) {

		final var supplierHostLms = ctx.getLenderSystemCode();
		final var virtualPatron = ctx.getPatronVirtualIdentity();

		return hostLmsService.getClientFor(supplierHostLms)
			.flatMap(client -> client.renew( createHostLmsRenewal(supplierRequest, virtualPatron) ));
	}

	private Mono<RequestWorkflowContext> renewalSuccess(PatronRequest patronRequest,
		HostLmsRenewal renewal, RequestWorkflowContext ctx) {

		// One lender renewal per borrower renewal: the workflow re-applies this transition until the counts meet
		patronRequest.setRenewalCount(mirroredRenewalCount(patronRequest) + 1);

		final var lenderDueDate = renewal.getDueDate();

		final var auditData = new HashMap<String, Object>();
		auditData.put("DCB.renewalCount", patronRequest.getRenewalCount());

		if (lenderDueDate != null) {
			auditData.put("lenderDueDate", lenderDueDate.toString());
		}

		log.info(RENEWAL_PLACED);

		// Only once every borrower renewal is mirrored: earlier, the borrower's date is ahead by design
		final var allMirrored = !isRenewalCountApplicable(patronRequest);

		return patronRequestAuditService.addAuditEntry(patronRequest, RENEWAL_PLACED, auditData)
			.then(allMirrored && lenderDueDate != null
				? alarmIfLenderDueFirst(ctx, lenderDueDate)
				: Mono.empty())
			.thenReturn(ctx);
	}

	private Mono<Void> alarmIfLenderDueFirst(RequestWorkflowContext ctx, Instant lenderDueDate) {
		final var patronRequest = ctx.getPatronRequest();

		return hostLmsService.getClientFor(ctx.getPatronSystemCode())
			.flatMap(client -> client.getItem(HostLmsItem.builder()
				.localId(patronRequest.getLocalItemId())
				.localRequestId(patronRequest.getLocalRequestId())
				.bibId(patronRequest.getLocalBibId())
				.holdingId(patronRequest.getLocalHoldingId())
				.build()))
			.mapNotNull(HostLmsItem::getDueDate)
			.filter(borrowerDueDate -> lenderDueDate.plus(DUE_DATE_TOLERANCE).isBefore(borrowerDueDate))
			.flatMap(borrowerDueDate -> {
				final var auditData = new HashMap<String, Object>();
				auditData.put("lenderDueDate", lenderDueDate.toString());
				auditData.put("borrowerDueDate", borrowerDueDate.toString());

				return patronRequestAuditService.addAuditEntry(patronRequest, LENDER_DUE_FIRST, auditData)
					.then(raiseLoansDivergeAlarm(ctx, lenderDueDate));
			})
			.onErrorResume(error -> {
				log.warn("Could not compare due dates for PR {}", patronRequest.getId(), error);
				return Mono.empty();
			});
	}

	private Mono<RequestWorkflowContext> renewalFailure(
		PatronRequest patronRequest, Throwable error, RequestWorkflowContext ctx) {

		return isRefusal(error)
			? renewalRefused(patronRequest, error, ctx)
			: renewalNotAnswered(patronRequest, error, ctx);
	}

	/**
	 * The lender may not have refused: it did not answer, could not be reached, failed itself, or
	 * DCB could not ask it. Blocking renewal at the borrower would hold for the rest of the loan on a
	 * single blip, so the borrower's renewals are counted as handled, as before refusals blocked
	 * renewal, which also keeps this transition from re-applying at once. The loans may now differ,
	 * so the alarm is raised for staff to look.
	 */
	private Mono<RequestWorkflowContext> renewalNotAnswered(
		PatronRequest patronRequest, Throwable error, RequestWorkflowContext ctx) {

		return auditRenewalFailure(patronRequest
				.setRenewalCount(patronRequest.getLocalRenewalCount())
				.setOutOfSequenceFlag(true), error)
			.then(lenderDueDate(ctx))
			.flatMap(lenderDueDate -> raiseLoansDivergeAlarm(ctx, lenderDueDate.orElse(null)))
			.thenReturn(ctx);
	}

	/**
	 * Whether the lending library's adapter said the lender answered and refused. Only an adapter can
	 * tell a refusal from a failure, so only an error marked {@link RenewalRefusal} blocks renewal at
	 * the borrower; anything else, including DCB's own errors, is treated as no answer.
	 */
	static boolean isRefusal(Throwable error) {
		Throwable cause = error;

		// Bounded, so a cause chain that loops cannot hang the workflow
		for (int depth = 0; cause != null && depth < 20; depth++, cause = cause.getCause()) {
			if (cause instanceof RenewalRefusal) {
				return true;
			}
		}

		return false;
	}

	static class NoRenewalOutcomeException extends IllegalStateException {
		NoRenewalOutcomeException(String lenderSystemCode) {
			super("Renewal at " + lenderSystemCode + " produced no outcome");
		}
	}

	// The renewal count stays at what was mirrored. Leaving ALLOWED would re-apply this transition at once.
	private Mono<RequestWorkflowContext> renewalRefused(
		PatronRequest patronRequest, Throwable error, RequestWorkflowContext ctx) {

		return auditRenewalFailure(patronRequest.setOutOfSequenceFlag(true), error)
			.then(lenderDueDate(ctx))
			.flatMap(lenderDueDate -> preventRenewalAtBorrower(ctx)
				.then(raiseLoansDivergeAlarm(ctx, lenderDueDate.orElse(null))))
			.thenReturn(ctx);
	}

	private Mono<Optional<Instant>> lenderDueDate(RequestWorkflowContext ctx) {
		final var supplierRequest = ctx.getSupplierRequest();

		return hostLmsService.getClientFor(ctx.getLenderSystemCode())
			.flatMap(client -> client.getItem(HostLmsItem.builder()
				.localId(supplierRequest.getLocalItemId())
				.localRequestId(supplierRequest.getLocalId())
				.bibId(supplierRequest.getLocalBibId())
				.holdingId(supplierRequest.getLocalHoldingId())
				.build()))
			.map(item -> Optional.ofNullable(item.getDueDate()))
			.onErrorResume(error -> {
				log.warn("Could not read the lender's due date for PR {}", ctx.getPatronRequest().getId(), error);
				return Mono.empty();
			})
			.defaultIfEmpty(Optional.empty());
	}

	// UNSUPPORTED when the block cannot be written, as HandleSupplierHoldDetected does
	private Mono<Void> preventRenewalAtBorrower(RequestWorkflowContext ctx) {
		final var patronRequest = ctx.getPatronRequest();

		return hostLmsService.getClientFor(ctx.getPatronSystemCode())
			.flatMap(client -> client.preventRenewalOnLoan(PreventRenewalCommand.builder()
				.requestId(patronRequest.getLocalRequestId())
				.itemBarcode(patronRequest.getPickupItemBarcode())
				.itemId(patronRequest.getLocalItemId())
				.localBibId(patronRequest.getLocalBibId())
				.localHoldingId(patronRequest.getLocalHoldingId())
				.build()))
			.then(Mono.defer(() -> patronRequestAuditService.addAuditEntry(
				patronRequest.setRenewalStatus(DISALLOWED), RENEWAL_BLOCKED_AT_BORROWER)))
			.then()
			.onErrorResume(error -> {
				log.warn("Failed to prevent renewal for PR {}: {}", patronRequest.getId(), error.getMessage());
				return patronRequestAuditService.addAuditEntry(patronRequest.setRenewalStatus(UNSUPPORTED),
						"Failed to prevent renewal at borrowing library: " + error.getMessage())
					.then(borrowerRenewalBlock.raiseBlockFailedAlarm(ctx));
			});
	}

	private Mono<Void> raiseLoansDivergeAlarm(RequestWorkflowContext ctx, @Nullable Instant lenderDueDate) {
		// One alarm per borrowing Host LMS; up to 100 requests accumulate inside it
		final var alarmCode = "SYSTEM.REQ-WORKFLOW.BORROWER-DUE-AFTER-LENDER." + ctx.getPatronSystemCode();
		final var occurrence = "%s due at lender %s".formatted(ctx.getPatronRequest().getId(),
			lenderDueDate != null ? lenderDueDate : "unknown");

		return alarmsService.raiseAccumulating(Alarm.builder()
					.id(UUIDUtils.generateAlarmId(alarmCode))
					.code(alarmCode)
					.expires(Instant.now().plus(LOANS_DIVERGE_ALARM_LIFETIME))
					.build(),
				"patronRequests", occurrence)
			.onErrorResume(error -> {
				log.warn("Unable to raise {} for PR {}", alarmCode, ctx.getPatronRequest().getId(), error);
				return Mono.empty();
			});
	}

	private Mono<PatronRequest> auditRenewalFailure(PatronRequest patronRequest, Throwable error) {
		final var renewalFailedMessage = "Supplier renewal : Failed";

		log.info(renewalFailedMessage);

		final var auditData = new HashMap<String, Object>();
		auditThrowable(auditData, "Throwable", error);

		return patronRequestAuditService.addAuditEntry(patronRequest, renewalFailedMessage, auditData)
			.map(audit -> patronRequest);
	}

	private Map<String, Object> createAuditData(PatronRequest patronRequest, SupplierRequest supplierRequest) {
		final var auditData = new HashMap<String, Object>();
		auditData.put("DCB.renewalCount", getValueOrNull(patronRequest, PatronRequest::getRenewalCount));
		auditData.put("PR.localRenewalCount", getValueOrNull(patronRequest, PatronRequest::getLocalRenewalCount));
		auditData.put("SR.localRenewalCount", getValueOrNull(supplierRequest, SupplierRequest::getLocalRenewalCount));
		return auditData;
	}

	private HostLmsRenewal createHostLmsRenewal(SupplierRequest supplierRequest, PatronIdentity virtualPatron) {

		final var parsedPatronBarcode = getValueOrNull(virtualPatron, PatronIdentity::getFirstBarcode);

		return HostLmsRenewal.builder()
			.localRequestId(getValueOrNull(supplierRequest, SupplierRequest::getLocalId))
			.localItemId(supplierRequest.getLocalItemId())
			.localItemBarcode(supplierRequest.getLocalItemBarcode())
			.localPatronId(virtualPatron.getLocalId())
			.localPatronBarcode(parsedPatronBarcode)
			.build();
	}

	@Override
	public boolean isApplicableFor(RequestWorkflowContext ctx) {
		final var patronRequest = ctx.getPatronRequest();
		return isStatusApplicable(patronRequest)
			&& isLocalItemStatusApplicable(patronRequest)
			&& isRenewalCountApplicable(patronRequest)
			&& isRenewalStatusApplicable(patronRequest);
	}

	private boolean isStatusApplicable(PatronRequest patronRequest) {
		return getPossibleSourceStatus().contains(patronRequest.getStatus());
	}

	private boolean isLocalItemStatusApplicable(PatronRequest patronRequest) {
		return "LOANED".equals(patronRequest.getLocalItemStatus());
	}

	private boolean isRenewalCountApplicable(PatronRequest patronRequest) {
		final var localRenewalCount = patronRequest.getLocalRenewalCount();
		return localRenewalCount != null
			&& localRenewalCount > mirroredRenewalCount(patronRequest);
	}

	private static int mirroredRenewalCount(PatronRequest patronRequest) {
		return Objects.requireNonNullElse(patronRequest.getRenewalCount(), 0);
	}

	// This is here so we don't try to do a supplier renewal when renewal is disallowed / unsupported
	private boolean isRenewalStatusApplicable(PatronRequest patronRequest) {
		return patronRequest.getRenewalStatus() != PatronRequest.RenewalStatus.DISALLOWED && patronRequest.getRenewalStatus() != PatronRequest.RenewalStatus.UNSUPPORTED;
	}

	@Override
	public List<Status> getPossibleSourceStatus() {
		return possibleSourceStatus;
	}

	@Override
	public Optional<Status> getTargetStatus() {
		return Optional.of(LOANED);
	}

	@Override
	public String getName() {
		return "SupplierRenewalTransition";
	}

	@Override
	public boolean attemptAutomatically() {
		return true;
	}

}
