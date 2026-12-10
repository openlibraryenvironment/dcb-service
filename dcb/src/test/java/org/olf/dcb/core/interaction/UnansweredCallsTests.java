package org.olf.dcb.core.interaction;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.is;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.time.Duration;
import java.time.Instant;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.olf.dcb.core.interaction.UnansweredCalls.Kind;
import org.olf.dcb.core.model.Alarm;
import org.olf.dcb.core.svc.AlarmsService;

import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import io.micronaut.http.HttpRequest;
import reactor.core.publisher.Mono;

class UnansweredCallsTests {
	private static final Instant NOW = Instant.parse("2026-12-08T10:00:00Z");

	private AlarmsService alarmsService;
	private SimpleMeterRegistry meterRegistry;
	private UnansweredCalls calls;

	@BeforeEach
	void beforeEach() {
		alarmsService = mock(AlarmsService.class);
		when(alarmsService.raise(any())).thenReturn(Mono.empty());
		meterRegistry = new SimpleMeterRegistry();
		calls = new UnansweredCalls(alarmsService, meterRegistry, 10);
	}

	@Test
	void shouldStayQuietAtTheThreshold() {
		for (int i = 0; i < 10; i++) {
			calls.record("WESTBROOK", Kind.SIGN_IN, NOW.plusSeconds(i));
		}

		verify(alarmsService, never()).raise(any());
		assertThat(meterRegistry.counter(UnansweredCalls.METRIC, "lms", "WESTBROOK", "kind", "SIGN_IN").count(), is(10.0));
	}

	@Test
	void shouldRaiseAboveTheThresholdWithCountsByKind() {
		for (int i = 0; i < 8; i++) {
			calls.record("WESTBROOK", Kind.SIGN_IN, NOW.plusSeconds(i));
		}
		calls.record("WESTBROOK", Kind.HOLD, NOW.plusSeconds(9));
		calls.record("WESTBROOK", Kind.ITEM, NOW.plusSeconds(10));
		calls.record("WESTBROOK", Kind.ITEM, NOW.plusSeconds(11));

		final var raised = ArgumentCaptor.forClass(Alarm.class);
		verify(alarmsService, times(1)).raise(raised.capture());

		assertThat(raised.getValue().getCode(), is("ILS.WESTBROOK.UNANSWERED_CALLS"));
		assertThat(raised.getValue().getAlarmDetails().get("sign_in"), is(8));
		assertThat(raised.getValue().getAlarmDetails().get("item"), is(2));
		assertThat(raised.getValue().getAlarmDetails().get("unansweredInLastHour"), is(11));
	}

	@Test
	void shouldForgetCallsOlderThanAnHour() {
		for (int i = 0; i < 10; i++) {
			calls.record("WESTBROOK", Kind.ITEM, NOW.plusSeconds(i));
		}

		calls.record("WESTBROOK", Kind.ITEM, NOW.plus(Duration.ofMinutes(61)));

		verify(alarmsService, never()).raise(any());
		assertThat(calls.inLastHour("WESTBROOK"), is(1));
	}

	@Test
	void shouldCountEachLibrarySystemOnItsOwn() {
		for (int i = 0; i < 6; i++) {
			calls.record("WESTBROOK", Kind.ITEM, NOW.plusSeconds(i));
			calls.record("NORTHFIELD", Kind.ITEM, NOW.plusSeconds(i));
		}

		verify(alarmsService, never()).raise(any());
	}

	@Test
	void shouldTellTheKindOfCallFromItsPath() {
		assertThat(UnansweredCalls.kindOf(HttpRequest.POST("/polaris.applicationservices/api/v1/eng/20/authentication/staffuser", "")), is(Kind.SIGN_IN));
		assertThat(UnansweredCalls.kindOf(HttpRequest.GET("/iii/sierra-api/v6/patrons/holds/12")), is(Kind.HOLD));
		assertThat(UnansweredCalls.kindOf(HttpRequest.GET("/iii/sierra-api/v6/items/12")), is(Kind.ITEM));
	}
}
