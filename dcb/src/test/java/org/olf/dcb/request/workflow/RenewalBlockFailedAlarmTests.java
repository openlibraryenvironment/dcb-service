package org.olf.dcb.request.workflow;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.is;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.mockito.ArgumentCaptor;
import org.olf.dcb.core.HostLmsService;
import org.olf.dcb.core.interaction.HostLmsClient;
import org.olf.dcb.core.model.Alarm;
import org.olf.dcb.core.model.PatronRequest;
import org.olf.dcb.core.svc.AlarmsService;
import org.olf.dcb.request.fulfilment.PatronRequestAuditService;
import org.olf.dcb.request.fulfilment.RequestWorkflowContext;
import org.olf.dcb.storage.PatronRequestRepository;

import reactor.core.publisher.Mono;

/** A renewal block that cannot be written is never retried, so it raises an alarm against the borrowing system. */
@TestInstance(TestInstance.Lifecycle.PER_METHOD)
class RenewalBlockFailedAlarmTests {
	private static final String BORROWER = "northfield-borrower";

	private final PatronRequestRepository patronRequestRepository = mock(PatronRequestRepository.class);
	private final PatronRequestAuditService auditService = mock(PatronRequestAuditService.class);
	private final HostLmsService hostLmsService = mock(HostLmsService.class);
	private final AlarmsService alarmsService = mock(AlarmsService.class);

	@Test
	void aBlockThatCannotBeWrittenRaisesAnAlarmAgainstTheBorrowingSystem() {
		final var borrowerClient = mock(HostLmsClient.class);
		when(hostLmsService.getClientFor(BORROWER)).thenReturn(Mono.just(borrowerClient));
		when(borrowerClient.preventRenewalOnLoan(any()))
			.thenReturn(Mono.error(new IllegalStateException("no renewal policy at the borrower")));
		when(auditService.addAuditEntry(any(PatronRequest.class), anyString())).thenReturn(Mono.empty());
		when(patronRequestRepository.saveOrUpdate(any())).thenAnswer(call -> Mono.just(call.getArgument(0)));
		when(alarmsService.raiseAccumulating(any(), anyString(), anyString())).thenReturn(Mono.empty());

		final var patronRequestId = UUID.randomUUID();
		final var context = new RequestWorkflowContext()
			.setPatronRequest(PatronRequest.builder()
				.id(patronRequestId)
				.status(PatronRequest.Status.LOANED)
				.build())
			.setPatronSystemCode(BORROWER);

		new BorrowerRenewalBlock(patronRequestRepository, auditService, hostLmsService, alarmsService)
			.prevent(context, request -> Mono.empty())
			.block();

		final var alarm = ArgumentCaptor.forClass(Alarm.class);
		verify(alarmsService).raiseAccumulating(alarm.capture(), eq("patronRequests"), eq(patronRequestId.toString()));
		assertThat(alarm.getValue().getCode(), is("SYSTEM.REQ-WORKFLOW.RENEWAL-BLOCK-FAILED." + BORROWER));
		assertThat(context.getPatronRequest().getRenewalStatus(), is(PatronRequest.RenewalStatus.UNSUPPORTED));
	}
}
