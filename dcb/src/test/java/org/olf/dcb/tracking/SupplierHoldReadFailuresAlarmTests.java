package org.olf.dcb.tracking;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.is;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.olf.dcb.core.interaction.UnexpectedHttpResponseProblem.unexpectedResponseProblem;

import java.util.UUID;
import java.util.concurrent.TimeoutException;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.mockito.ArgumentCaptor;
import org.olf.dcb.core.interaction.sierra.SierraReadTimeoutProblem;
import org.olf.dcb.core.model.Alarm;
import org.olf.dcb.core.model.SupplierRequest;
import org.olf.dcb.core.svc.AlarmsService;
import org.olf.dcb.request.fulfilment.PatronRequestAuditService;
import org.olf.dcb.storage.SupplierRequestRepository;
import org.zalando.problem.Problem;

import io.micronaut.http.HttpRequest;
import io.micronaut.http.HttpResponse;
import io.micronaut.http.client.exceptions.HttpClientResponseException;
import io.micronaut.http.client.exceptions.ReadTimeoutException;
import reactor.core.publisher.Mono;

/** The failing-reads alarm says why each supplier request's reads fail, so support need not open the audit. */
@TestInstance(TestInstance.Lifecycle.PER_METHOD)
class SupplierHoldReadFailuresAlarmTests {
	private final SupplierRequestRepository supplierRequests = mock(SupplierRequestRepository.class);
	private final AlarmsService alarms = mock(AlarmsService.class);
	private final SupplierHoldReadFailures failures = new SupplierHoldReadFailures(supplierRequests,
		mock(PatronRequestAuditService.class), alarms);

	@Test
	void theAlarmNamesASignInRefusal() {
		final var supplierRequestId = UUID.randomUUID();

		when(supplierRequests.updateLocalReadFailingSince(eq(supplierRequestId), any())).thenReturn(Mono.just(1L));
		when(alarms.raiseAccumulating(any(), anyString(), anyString())).thenReturn(Mono.empty());

		failures.recordFailure(SupplierRequest.builder()
				.id(supplierRequestId)
				.hostLmsCode("westbrook-lender")
				.build(),
			Problem.builder().with("responseStatusCode", 401).build()).block();

		final var value = ArgumentCaptor.forClass(String.class);
		verify(alarms).raiseAccumulating(any(Alarm.class), eq("supplierRequests"), value.capture());

		assertThat(value.getValue(), is(supplierRequestId + " (sign-in refused)"));
	}
	@Test
	void theAlarmNamesASierraReadTimeout() {
		assertThat(alarmReasonFor(new SierraReadTimeoutProblem(ReadTimeoutException.TIMEOUT_EXCEPTION,
			HOLD_READ, "westbrook-sierra")), is("timeout"));
	}

	@Test
	void theAlarmNamesAPolarisResponseTimeout() {
		assertThat(alarmReasonFor(unexpectedResponseProblem(new TimeoutException(
				"Did not observe any item or terminal signal within 30000ms in 'flatMap' (and no fallback has been configured)"),
			HOLD_READ, "northfield-polaris")), is("timeout"));
	}

	@Test
	void theAlarmNamesAPolarisReadTimeout() {
		assertThat(alarmReasonFor(unexpectedResponseProblem(ReadTimeoutException.TIMEOUT_EXCEPTION,
			HOLD_READ, "northfield-polaris")), is("timeout"));
	}

	@Test
	void aWrappedFailureThatIsNotATimeoutIsNamedAsBefore() {
		assertThat(alarmReasonFor(unexpectedResponseProblem(new HttpClientResponseException("", HttpResponse.serverError()),
			HOLD_READ, "northfield-polaris")), is("server fault"));
		assertThat(alarmReasonFor(unexpectedResponseProblem(new IllegalStateException("connection closed"),
			HOLD_READ, "northfield-polaris")), is("other"));
	}

	private static final HttpRequest<?> HOLD_READ = HttpRequest.GET("/holds/1");

	private String alarmReasonFor(Throwable error) {
		final var supplierRequestId = UUID.randomUUID();

		when(supplierRequests.updateLocalReadFailingSince(eq(supplierRequestId), any())).thenReturn(Mono.just(1L));
		when(alarms.raiseAccumulating(any(), anyString(), anyString())).thenReturn(Mono.empty());

		failures.recordFailure(SupplierRequest.builder()
				.id(supplierRequestId)
				.hostLmsCode("westbrook-lender")
				.build(),
			error).block();

		final var value = ArgumentCaptor.forClass(String.class);
		verify(alarms, atLeastOnce()).raiseAccumulating(any(Alarm.class), eq("supplierRequests"), value.capture());

		final var prefix = supplierRequestId + " (";
		final var entry = value.getAllValues().stream().filter(v -> v.startsWith(prefix)).findFirst().orElseThrow();
		return entry.substring(prefix.length(), entry.length() - 1);
	}
}
