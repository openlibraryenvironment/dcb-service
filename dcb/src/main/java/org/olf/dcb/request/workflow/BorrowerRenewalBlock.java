package org.olf.dcb.request.workflow;

import java.time.Duration;
import java.time.Instant;
import java.util.function.Function;

import org.olf.dcb.core.HostLmsService;
import org.olf.dcb.core.interaction.PreventRenewalCommand;
import org.olf.dcb.core.model.Alarm;
import org.olf.dcb.core.model.PatronRequest;
import org.olf.dcb.core.model.PatronRequestAudit;
import org.olf.dcb.core.svc.AlarmsService;
import org.olf.dcb.request.fulfilment.PatronRequestAuditService;
import org.olf.dcb.request.fulfilment.RequestWorkflowContext;
import org.olf.dcb.storage.PatronRequestRepository;

import jakarta.inject.Singleton;
import lombok.extern.slf4j.Slf4j;
import reactor.core.publisher.Mono;
import services.k_int.utils.UUIDUtils;

/**
 * Stops the patron renewing a loan at the borrowing library, the one way DCB does it: when the lender's
 * copy is wanted by its own patrons, and when the lending library asks.
 */
@Slf4j
@Singleton
public class BorrowerRenewalBlock {
	private final PatronRequestRepository patronRequestRepository;
	private final PatronRequestAuditService auditService;
	private final HostLmsService hostLmsService;
	private final AlarmsService alarmsService;

	static final String BLOCK_FAILED_ALARM_PREFIX = "SYSTEM.REQ-WORKFLOW.RENEWAL-BLOCK-FAILED.";

	public BorrowerRenewalBlock(PatronRequestRepository patronRequestRepository,
		PatronRequestAuditService auditService, HostLmsService hostLmsService, AlarmsService alarmsService) {

		this.patronRequestRepository = patronRequestRepository;
		this.auditService = auditService;
		this.hostLmsService = hostLmsService;
		this.alarmsService = alarmsService;
	}

	/**
	 * Applies the block and records the request as not renewable, then writes {@code auditOutcome}. A
	 * failure is recorded and the request marked as one whose renewal cannot be blocked; it does not fail.
	 */
	public Mono<RequestWorkflowContext> prevent(RequestWorkflowContext ctx,
		Function<PatronRequest, Mono<PatronRequestAudit>> auditOutcome) {

		return hostLmsService.getClientFor(ctx.getPatronSystemCode())
			.flatMap(hostLmsClient -> hostLmsClient.preventRenewalOnLoan(
				PreventRenewalCommand.builder()
					.requestId(ctx.getPatronRequest().getLocalRequestId())
					.itemBarcode(ctx.getPatronRequest().getPickupItemBarcode())
					.itemId(ctx.getPatronRequest().getLocalItemId())
					.localBibId(ctx.getPatronRequest().getLocalBibId())
					.localHoldingId(ctx.getPatronRequest().getLocalHoldingId())
					.build()))
			.then(markRenewalStatus(ctx, PatronRequest.RenewalStatus.DISALLOWED))
			.flatMap(updatedCtx -> auditOutcome.apply(updatedCtx.getPatronRequest())
				.thenReturn(updatedCtx))
			.onErrorResume(error -> {
				log.warn("Failed to prevent renewal for PR {}: {}", ctx.getPatronRequest().getId(), error.getMessage());
				return auditService.addAuditEntry(ctx.getPatronRequest(),
						"Failed to prevent renewal at borrowing library: " + error.getMessage())
					.then(raiseBlockFailedAlarm(ctx))
					// So the request is not retried for ever, while making it plain something is not right
					.then(markRenewalStatus(ctx, PatronRequest.RenewalStatus.UNSUPPORTED));
			});
	}

	// UNSUPPORTED is never retried, so without this the patron goes on renewing and nobody is told
	Mono<Void> raiseBlockFailedAlarm(RequestWorkflowContext ctx) {
		final var alarmCode = BLOCK_FAILED_ALARM_PREFIX + ctx.getPatronSystemCode();

		return alarmsService.raiseAccumulating(Alarm.builder()
					.id(UUIDUtils.generateAlarmId(alarmCode))
					.code(alarmCode)
					.expires(Instant.now().plus(Duration.ofDays(5)))
					.build(),
				"patronRequests", String.valueOf(ctx.getPatronRequest().getId()))
			.onErrorResume(alarmError -> {
				log.warn("Unable to raise {} for PR {}", alarmCode, ctx.getPatronRequest().getId(), alarmError);
				return Mono.empty();
			});
	}

	private Mono<RequestWorkflowContext> markRenewalStatus(RequestWorkflowContext ctx, PatronRequest.RenewalStatus status) {
		ctx.getPatronRequest().setRenewalStatus(status);
		return Mono.from(patronRequestRepository.saveOrUpdate(ctx.getPatronRequest()))
			.thenReturn(ctx);
	}
}
