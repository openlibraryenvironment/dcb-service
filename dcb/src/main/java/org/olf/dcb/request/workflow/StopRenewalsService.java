package org.olf.dcb.request.workflow;

import static org.olf.dcb.utils.PropertyAccessUtils.getValue;
import static org.olf.dcb.utils.PropertyAccessUtils.getValueOrNull;

import java.util.HashMap;
import java.util.UUID;

import org.olf.dcb.core.model.PatronRequest;
import org.olf.dcb.core.model.PatronRequest.Status;
import org.olf.dcb.core.model.SupplierRequest;
import org.olf.dcb.request.fulfilment.PatronRequestAuditService;
import org.olf.dcb.request.fulfilment.RequestWorkflowContext;
import org.olf.dcb.request.fulfilment.RequestWorkflowContextHelper;
import org.olf.dcb.security.CallerScope;
import org.zalando.problem.Problem;
import org.zalando.problem.ThrowableProblem;

import io.micronaut.http.HttpStatus;
import io.micronaut.http.exceptions.HttpStatusException;
import jakarta.inject.Singleton;
import reactor.core.publisher.Mono;

/**
 * The lending library, or consortium staff, stops the patron renewing a copy it lent: the same block DCB
 * applies when the copy has holds at the lending library. Pressing it again changes nothing.
 */
@Singleton
public class StopRenewalsService {
	public static final String STOPPED = "Renewals stopped at the lending library's request, by %s";
	public static final String ALREADY_STOPPED = "Renewals were already stopped";

	private final RequestWorkflowContextHelper requestWorkflowContextHelper;
	private final BorrowerRenewalBlock borrowerRenewalBlock;
	private final PatronRequestAuditService auditService;

	public StopRenewalsService(RequestWorkflowContextHelper requestWorkflowContextHelper,
		BorrowerRenewalBlock borrowerRenewalBlock, PatronRequestAuditService auditService) {

		this.requestWorkflowContextHelper = requestWorkflowContextHelper;
		this.borrowerRenewalBlock = borrowerRenewalBlock;
		this.auditService = auditService;
	}

	public Mono<String> stop(UUID patronRequestId, CallerScope caller, String callerName) {
		return requestWorkflowContextHelper.fetchWorkflowContext(patronRequestId)
			.map(ctx -> ensureStoppableBy(ctx, caller))
			.flatMap(ctx -> {
				if (PatronRequest.RenewalStatus.DISALLOWED == ctx.getPatronRequest().getRenewalStatus()) {
					return Mono.just(ALREADY_STOPPED);
				}

				final var data = new HashMap<String, Object>();
				data.put("stoppedBy", callerName);
				data.put("lender", getValue(getValueOrNull(ctx, RequestWorkflowContext::getSupplierRequest,
					SupplierRequest::getLocalAgency), "Unknown"));

				return borrowerRenewalBlock.prevent(ctx, patronRequest ->
						auditService.addAuditEntry(patronRequest, STOPPED.formatted(callerName), data))
					.map(updated -> PatronRequest.RenewalStatus.DISALLOWED == updated.getPatronRequest().getRenewalStatus()
						? "Renewals stopped"
						: "The borrowing library's system could not stop renewals; see the request's history");
			});
	}

	static RequestWorkflowContext ensureStoppableBy(RequestWorkflowContext ctx, CallerScope caller) {
		final var patronRequest = ctx.getPatronRequest();
		final var lender = getValueOrNull(ctx, RequestWorkflowContext::getSupplierRequest, SupplierRequest::getLocalAgency);

		if (caller.requiresNarrowing()
			&& (caller.isIncoherent() || lender == null || !caller.agencyCodes().contains(lender))) {

			throw new HttpStatusException(HttpStatus.FORBIDDEN,
				"Only the lending library or consortium staff can stop renewals on this loan.");
		}

		if (patronRequest.getStatus() != Status.LOANED) {
			throw refusal("This request is not on loan",
				"Renewals can be stopped only while the item is on loan. This request is %s."
					.formatted(patronRequest.getStatus()), patronRequest.getId());
		}

		if (ctx.getPatronSystemCode() == null || patronRequest.getLocalItemId() == null) {
			throw refusal("This loan has no borrowing record",
				"No item is recorded at the borrowing library for this request.", patronRequest.getId());
		}

		return ctx;
	}

	private static ThrowableProblem refusal(String title, String detail, UUID patronRequestId) {
		return Problem.builder()
			.withTitle(title)
			.withStatus(org.zalando.problem.Status.CONFLICT)
			.withDetail(detail)
			.with("patronRequestId", String.valueOf(patronRequestId))
			.build();
	}
}
