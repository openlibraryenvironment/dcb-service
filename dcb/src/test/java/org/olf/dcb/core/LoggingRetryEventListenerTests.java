package org.olf.dcb.core;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.everyItem;
import static org.hamcrest.Matchers.hasItem;
import static org.hamcrest.Matchers.is;
import static org.hamcrest.Matchers.not;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.mockito.Mockito.doReturn;

import java.time.Instant;
import java.util.List;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.olf.dcb.core.interaction.sierra.SierraReadTimeoutProblem;
import org.olf.dcb.core.model.Alarm;
import org.olf.dcb.core.svc.AlarmsService;
import org.slf4j.LoggerFactory;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;

import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import io.micronaut.aop.MethodInvocationContext;
import io.micronaut.http.HttpRequest;
import io.micronaut.http.client.exceptions.ReadTimeoutException;
import io.micronaut.retry.RetryState;
import io.micronaut.retry.event.RetryEvent;
import reactor.core.publisher.Mono;

@ExtendWith(MockitoExtension.class)
@TestInstance(TestInstance.Lifecycle.PER_METHOD)
class LoggingRetryEventListenerTests {
	@Mock
	private AlarmsService alarmsService;
	@Mock
	private MethodInvocationContext<?, ?> invocation;
	@Mock
	private RetryState retryState;
	private final SimpleMeterRegistry meterRegistry = new SimpleMeterRegistry();

	private final Logger logger = (Logger) LoggerFactory.getLogger(LoggingRetryEventListener.class);
	private final Level levelBefore = logger.getLevel();
	private final ListAppender<ILoggingEvent> captured = new ListAppender<>();

	@AfterEach
	void detachAppender() {
		logger.detachAppender(captured);
		logger.setLevel(levelBefore);
	}

	// The event for the last retry fires before that attempt is made, so nothing has been exhausted yet
	@Test
	void logsTheLastRetryAsTheLastAttemptStarting() {
		captureInfo();
		when(retryState.currentAttempt()).thenReturn(3);
		when(retryState.getMaxAttempts()).thenReturn(3);
		when(invocation.getParameterValues()).thenReturn(new Object[0]);
		doReturn(LoggingRetryEventListener.class).when(invocation).getDeclaringType();
		when(invocation.getName()).thenReturn("items");

		new LoggingRetryEventListener(alarmsService, meterRegistry)
			.onApplicationEvent(new RetryEvent(invocation, retryState, new IllegalStateException("no answer")));

		assertThat(messages(), hasItem(containsString("attempt 3 of 4 failed, making the last attempt")));
		assertThat(messages(), everyItem(not(containsString("xhausted"))));
	}

	@Test
	void logsASierraReadTimeoutBeforeTheLastAttemptAsTheLastAttemptStarting() {
		captureInfo();
		final var timeout = new SierraReadTimeoutProblem(ReadTimeoutException.TIMEOUT_EXCEPTION,
			HttpRequest.GET("/iii/sierra-api/v6/items/1047261"), "EXAMPLE_SIERRA");
		when(retryState.currentAttempt()).thenReturn(3);
		when(retryState.getMaxAttempts()).thenReturn(3);
		when(invocation.getName()).thenReturn("items");
		when(alarmsService.raiseAccumulating(any(), eq("timedOutRequests"), any())).thenReturn(Mono.empty());

		new LoggingRetryEventListener(alarmsService, meterRegistry)
			.onApplicationEvent(new RetryEvent(invocation, retryState, timeout));

		assertThat(messages(), hasItem(containsString("attempt 3 of 4 for items timed out, making the last attempt")));
		assertThat(messages(), everyItem(not(containsString("xhausted"))));
	}

	private void captureInfo() {
		logger.setLevel(Level.INFO);
		captured.start();
		logger.addAppender(captured);
	}

	private List<String> messages() {
		return captured.list.stream().map(ILoggingEvent::getFormattedMessage).toList();
	}

	@Test
	void raisesOneAlarmForAnExhaustedSierraReadTimeout() {
		final var timeout = new SierraReadTimeoutProblem(ReadTimeoutException.TIMEOUT_EXCEPTION,
			HttpRequest.POST("/iii/sierra-api/v6/token", ""), "EXAMPLE_SIERRA");
		when(retryState.currentAttempt()).thenReturn(3);
		when(retryState.getMaxAttempts()).thenReturn(3);
		when(invocation.getName()).thenReturn("items");
		when(alarmsService.raiseAccumulating(any(), eq("timedOutRequests"),
			eq("items: POST /iii/sierra-api/v6/token"))).thenReturn(Mono.empty());

		new LoggingRetryEventListener(alarmsService, meterRegistry)
			.onApplicationEvent(new RetryEvent(invocation, retryState, timeout));

		final ArgumentCaptor<Alarm> alarm = ArgumentCaptor.forClass(Alarm.class);
		verify(alarmsService).raiseAccumulating(alarm.capture(), eq("timedOutRequests"),
			eq("items: POST /iii/sierra-api/v6/token"));
		assertThat(alarm.getValue().getCode(), is("ILS.EXAMPLE_SIERRA.SIERRA_READ_TIMEOUT"));
		assertThat(alarm.getValue().getExpires().isAfter(Instant.now()), is(true));
	}

	@Test
	void doesNotRaiseAnAlarmBeforeSierraRetriesAreExhausted() {
		final var timeout = new SierraReadTimeoutProblem(ReadTimeoutException.TIMEOUT_EXCEPTION,
			HttpRequest.POST("/iii/sierra-api/v6/token", ""), "EXAMPLE_SIERRA");
		when(retryState.currentAttempt()).thenReturn(1);
		when(retryState.getMaxAttempts()).thenReturn(3);
		when(invocation.getParameterValues()).thenReturn(new Object[0]);
		doReturn(LoggingRetryEventListener.class).when(invocation).getDeclaringType();
		when(invocation.getName()).thenReturn("items");

		new LoggingRetryEventListener(alarmsService, meterRegistry)
			.onApplicationEvent(new RetryEvent(invocation, retryState, timeout));

		verifyNoInteractions(alarmsService);
	}
}
