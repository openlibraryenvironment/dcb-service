package org.olf.dcb.request.failure;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.is;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.util.stream.IntStream;

import org.junit.jupiter.api.Test;
import org.olf.dcb.core.api.serde.FailedRequestRow;
import org.olf.dcb.storage.PatronRequestRepository;

import io.micronaut.http.exceptions.HttpStatusException;
import reactor.core.Disposable;
import reactor.core.publisher.Flux;

class FailureCauseInsightsBoundTests {
	@Test
	void refusesACountBeyondTheRunningLimitAndAcceptsOneOnceAnotherEnds() {
		final var repository = mock(PatronRequestRepository.class);
		when(repository.findFailedRequests(any(), any(), any(), any(), anyInt()))
			.thenReturn(Flux.<FailedRequestRow>never(), Flux.<FailedRequestRow>never(), Flux.<FailedRequestRow>empty());

		final var insights = new FailureCauseInsights(repository, mock(FailureClassifier.class));

		final var running = IntStream.range(0, FailureCauseInsights.MAX_RUNNING)
			.mapToObj(i -> insights.causes(null, null, null, null).subscribe())
			.toList();

		final var refusal = assertThrows(HttpStatusException.class, () -> insights.causes(null, null, null, null).block());
		assertThat(refusal.getStatus().getCode(), is(429));

		running.forEach(Disposable::dispose);

		assertThat(insights.causes(null, null, null, null).block().counted(), is(0));
	}
}
