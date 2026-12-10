package org.olf.dcb.request.workflow;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.is;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.olf.dcb.core.model.PatronRequest.Status.LOANED;
import static org.olf.dcb.core.model.PatronRequest.Status.PICKUP_TRANSIT;

import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.olf.dcb.core.model.PatronRequest;
import org.olf.dcb.core.model.SupplierRequest;
import org.olf.dcb.request.fulfilment.PatronRequestAuditService;
import org.olf.dcb.request.fulfilment.RequestWorkflowContext;
import org.olf.dcb.request.fulfilment.RequestWorkflowContextHelper;
import org.olf.dcb.security.AgencyClaims;
import org.olf.dcb.security.CallerScope;
import org.olf.dcb.security.RoleNames;
import org.zalando.problem.ThrowableProblem;

import io.micronaut.http.exceptions.HttpStatusException;
import reactor.core.publisher.Mono;

class StopRenewalsServiceTests {
	private static final UUID REQUEST_ID = UUID.randomUUID();

	private RequestWorkflowContextHelper contextHelper;
	private BorrowerRenewalBlock renewalBlock;
	private StopRenewalsService service;

	@BeforeEach
	void beforeEach() {
		contextHelper = mock(RequestWorkflowContextHelper.class);
		renewalBlock = mock(BorrowerRenewalBlock.class);
		service = new StopRenewalsService(contextHelper, renewalBlock, mock(PatronRequestAuditService.class));
	}

	@Test
	void theLendingLibraryStopsRenewalsOnALoanItSupplied() {
		final var ctx = loan(null);
		when(contextHelper.fetchWorkflowContext(REQUEST_ID)).thenReturn(Mono.just(ctx));
		when(renewalBlock.prevent(any(), any())).thenAnswer(call -> {
			ctx.getPatronRequest().setRenewalStatus(PatronRequest.RenewalStatus.DISALLOWED);
			return Mono.just(ctx);
		});

		assertThat(service.stop(REQUEST_ID, library("LENDER"), "a.librarian").block(), is("Renewals stopped"));
		verify(renewalBlock).prevent(any(), any());
	}

	@Test
	void pressingItAgainChangesNothing() {
		when(contextHelper.fetchWorkflowContext(REQUEST_ID))
			.thenReturn(Mono.just(loan(PatronRequest.RenewalStatus.DISALLOWED)));

		assertThat(service.stop(REQUEST_ID, library("LENDER"), "a.librarian").block(),
			is(StopRenewalsService.ALREADY_STOPPED));
		verify(renewalBlock, never()).prevent(any(), any());
	}

	@Test
	void theBorrowingLibraryCannotStopRenewals() {
		assertThrows(HttpStatusException.class,
			() -> StopRenewalsService.ensureStoppableBy(loan(null), library("BORROWER")));
	}

	@Test
	void consortiumStaffCanStopRenewals() {
		final var ctx = loan(null);
		assertThat(StopRenewalsService.ensureStoppableBy(ctx,
			CallerScope.from(List.of(RoleNames.CONSORTIUM_ADMIN), Map.of())), is(ctx));
	}

	@Test
	void onlyALoanCanHaveRenewalsStopped() {
		final var ctx = loan(null);
		ctx.getPatronRequest().setStatus(PICKUP_TRANSIT);

		assertThrows(ThrowableProblem.class, () -> StopRenewalsService.ensureStoppableBy(ctx, library("LENDER")));
	}

	private static RequestWorkflowContext loan(PatronRequest.RenewalStatus renewalStatus) {
		return new RequestWorkflowContext()
			.setPatronSystemCode("BORROWER-LMS")
			.setPatronRequest(new PatronRequest()
				.setId(REQUEST_ID)
				.setStatus(LOANED)
				.setLocalItemId("4501")
				.setRenewalStatus(renewalStatus))
			.setSupplierRequest(new SupplierRequest().setLocalAgency("LENDER"));
	}

	private static CallerScope library(String agencyCode) {
		return CallerScope.from(List.of(RoleNames.LIBRARY_ADMIN), Map.of(AgencyClaims.CODE, List.of(agencyCode)));
	}
}
