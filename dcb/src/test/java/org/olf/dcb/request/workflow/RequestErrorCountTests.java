package org.olf.dcb.request.workflow;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.is;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyMap;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.olf.dcb.core.model.PatronRequest.Status.CONFIRMED;

import java.util.List;
import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.olf.dcb.core.model.PatronRequest;
import org.olf.dcb.core.svc.AlarmsService;
import org.olf.dcb.request.fulfilment.PatronRequestAuditService;
import org.olf.dcb.request.fulfilment.RequestWorkflowContextHelper;
import org.olf.dcb.request.lifecycle.tracking.RequestTrackingPolicy;
import org.olf.dcb.storage.PatronRequestRepository;
import org.olf.dcb.tracking.TrackingHelpers;

import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

/** A request entering Error is counted by the status it failed from, so a spike shows without a query. */
@TestInstance(TestInstance.Lifecycle.PER_METHOD)
class RequestErrorCountTests {
	private final PatronRequestRepository patronRequestRepository = mock(PatronRequestRepository.class);
	private final PatronRequestAuditService auditService = mock(PatronRequestAuditService.class);
	private final LenderHoldOnError lenderHoldOnError = mock(LenderHoldOnError.class);
	private final SimpleMeterRegistry meterRegistry = new SimpleMeterRegistry();

	private final PatronRequestWorkflowService workflowService = new PatronRequestWorkflowService(List.of(),
		patronRequestRepository, auditService, mock(RequestWorkflowContextHelper.class), mock(TrackingHelpers.class),
		mock(RequestTrackingPolicy.class), mock(AlarmsService.class), lenderHoldOnError, mock(RepeatableSteps.class),
		meterRegistry);

	@Test
	void aRequestEnteringErrorIsCountedByTheStatusItFailedFrom() {
		final var patronRequest = PatronRequest.builder()
			.id(UUID.randomUUID())
			.status(CONFIRMED)
			.build();

		when(patronRequestRepository.updateStatusWithError(any(), anyString())).thenReturn(Mono.empty());
		when(auditService.addErrorAuditEntry(any(), any(), anyString(), anyMap())).thenReturn(Mono.empty());
		when(lenderHoldOnError.settle(any(), any(), any())).thenReturn(Mono.empty());

		assertThrows(IllegalStateException.class, () -> Flux.<PatronRequest>error(new IllegalStateException("refused"))
			.transform(workflowService.getErrorTransformerFor(patronRequest))
			.blockLast());

		assertThat(meterRegistry.counter(PatronRequestWorkflowService.ERROR_METRIC, "from", "CONFIRMED").count(),
			is(1.0));
	}
}
