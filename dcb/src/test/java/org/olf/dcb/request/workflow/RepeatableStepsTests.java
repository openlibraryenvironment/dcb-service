package org.olf.dcb.request.workflow;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.instanceOf;
import static org.hamcrest.Matchers.is;
import static org.hamcrest.Matchers.sameInstance;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.olf.dcb.core.model.PatronRequest.Status.PICKUP_TRANSIT;
import static org.olf.dcb.core.interaction.UnexpectedHttpResponseProblem.unexpectedResponseProblem;
import static org.olf.dcb.core.model.PatronRequest.Status.REQUEST_PLACED_AT_BORROWING_AGENCY;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.olf.dcb.core.model.Alarm;
import org.olf.dcb.core.model.PatronRequest;
import org.olf.dcb.core.model.PatronRequest.Status;
import org.olf.dcb.core.model.PatronRequestAudit;
import org.olf.dcb.core.svc.AlarmsService;
import org.olf.dcb.request.fulfilment.PatronRequestAuditService;
import org.olf.dcb.request.fulfilment.RequestWorkflowContext;
import org.olf.dcb.storage.PatronRequestAuditRepository;

import io.micronaut.http.HttpRequest;
import io.micronaut.http.client.exceptions.ReadTimeoutException;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

class RepeatableStepsTests {
	private static final String STEP = "HandleSupplierInTransit";

	private PatronRequestAuditRepository auditRepository;
	private PatronRequestAuditService auditService;
	private AlarmsService alarmsService;
	private RepeatableSteps repeatableSteps;
	private PatronRequestStateTransition step;

	@BeforeEach
	void beforeEach() {
		auditRepository = mock(PatronRequestAuditRepository.class);
		auditService = mock(PatronRequestAuditService.class);
		alarmsService = mock(AlarmsService.class);
		step = mock(PatronRequestStateTransition.class);

		when(step.getName()).thenReturn(STEP);
		when(auditService.addAuditEntry(any(PatronRequest.class), any(Status.class), any(Status.class), any(), any()))
			.thenReturn(Mono.just(PatronRequestAudit.builder().build()));
		when(alarmsService.raiseAccumulating(any(), anyString(), anyString())).thenReturn(Mono.empty());

		repeatableSteps = new RepeatableSteps(auditRepository, auditService, alarmsService);
	}

	@Test
	void theFirstUnansweredAttemptKeepsTheRequestWhereItWas() {
		final var ctx = contextMovedOnInMemory();
		history(List.of());

		final var error = assertThrows(RuntimeException.class, () -> attempt(ctx));

		assertThat(error, instanceOf(RepeatableStepDeferred.class));
		assertThat("not saved as moved on", ctx.getPatronRequest().getStatus(), is(REQUEST_PLACED_AT_BORROWING_AGENCY));
		verify(auditService).addAuditEntry(any(PatronRequest.class), eq(REQUEST_PLACED_AT_BORROWING_AGENCY),
			eq(REQUEST_PLACED_AT_BORROWING_AGENCY), eq(Optional.of(RepeatableSteps.NO_ANSWER.formatted(STEP))), any());
		verify(alarmsService, never()).raiseAccumulating(any(), anyString(), anyString());
	}

	@Test
	void theThirdUnansweredAttemptInARowGoesToErrorWithAnAlarm() {
		final var ctx = contextMovedOnInMemory();
		history(List.of(noAnswer(), attempted(), noAnswer(), attempted()));

		final var unanswered = ReadTimeoutException.TIMEOUT_EXCEPTION;

		final var error = assertThrows(RuntimeException.class,
			() -> repeatableSteps.deferOrGiveUp(step, ctx, REQUEST_PLACED_AT_BORROWING_AGENCY, unanswered).block());

		assertThat(error, sameInstance(unanswered));
		verify(alarmsService).raiseAccumulating(any(), eq("patronRequestIds"), anyString());
	}

	@Test
	void theAlarmNamesTheLibrarySystemThatDidNotAnswer() {
		final var ctx = contextMovedOnInMemory();
		history(List.of(noAnswer(), attempted(), noAnswer(), attempted()));

		final var unanswered = unexpectedResponseProblem(ReadTimeoutException.TIMEOUT_EXCEPTION,
			HttpRequest.PUT("/items/1047261", ""), "westbrook-library");

		assertThrows(RuntimeException.class,
			() -> repeatableSteps.deferOrGiveUp(step, ctx, REQUEST_PLACED_AT_BORROWING_AGENCY, unanswered).block());

		final var alarm = ArgumentCaptor.forClass(Alarm.class);
		verify(alarmsService).raiseAccumulating(alarm.capture(), eq("patronRequestIds"), anyString());
		assertThat(alarm.getValue().getCode(), is(RepeatableSteps.ALARM_CODE + ".westbrook-library"));
	}

	@Test
	void aStatusChangeEndsTheRun() {
		final var entries = new ArrayList<PatronRequestAudit>();
		entries.add(noAnswer());
		entries.add(PatronRequestAudit.builder().fromStatus(Status.CONFIRMED).toStatus(REQUEST_PLACED_AT_BORROWING_AGENCY)
			.briefDescription("Action completed : PlacePatronRequestAtBorrowingAgency").auditDate(Instant.now()).build());
		entries.add(noAnswer());

		assertThat(RepeatableSteps.unansweredInARow(entries, STEP, REQUEST_PLACED_AT_BORROWING_AGENCY), is(1));
	}

	private void attempt(RequestWorkflowContext ctx) {
		repeatableSteps.deferOrGiveUp(step, ctx, REQUEST_PLACED_AT_BORROWING_AGENCY, ReadTimeoutException.TIMEOUT_EXCEPTION)
			.block();
	}

	private void history(List<PatronRequestAudit> newestFirst) {
		when(auditRepository.findTop20ByPatronRequestOrderByAuditDateDesc(any())).thenReturn(Flux.fromIterable(newestFirst));
	}

	// HandleSupplierInTransit sets the new status before it calls out
	private static RequestWorkflowContext contextMovedOnInMemory() {
		return new RequestWorkflowContext().setPatronRequest(new PatronRequest()
			.setId(UUID.randomUUID())
			.setStatus(PICKUP_TRANSIT));
	}

	private static PatronRequestAudit noAnswer() {
		return PatronRequestAudit.builder()
			.fromStatus(REQUEST_PLACED_AT_BORROWING_AGENCY)
			.toStatus(REQUEST_PLACED_AT_BORROWING_AGENCY)
			.briefDescription(RepeatableSteps.NO_ANSWER.formatted(STEP))
			.auditDate(Instant.now())
			.build();
	}

	private static PatronRequestAudit attempted() {
		return PatronRequestAudit.builder()
			.fromStatus(REQUEST_PLACED_AT_BORROWING_AGENCY)
			.toStatus(REQUEST_PLACED_AT_BORROWING_AGENCY)
			.briefDescription("Action attempted : " + STEP)
			.auditDate(Instant.now())
			.build();
	}
}
