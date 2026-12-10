package org.olf.dcb.core.api.discovery;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.is;
import static org.hamcrest.Matchers.nullValue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.olf.dcb.core.api.serde.PatronRequestSummaryProjection;
import org.olf.dcb.core.api.serde.RequestChangeProjection;
import org.olf.dcb.core.model.PatronRequest;
import org.olf.dcb.request.failure.FailureClassifier;
import org.olf.dcb.storage.PatronRequestRepository;

import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

// One request whose history cannot be read must not hide the patron's other requests or stop the feed
class FailureClassificationFallbackTests {
	private static final UUID FAILED = UUID.randomUUID();

	private FailureClassifier failureClassifier;

	@BeforeEach
	void beforeEach() {
		failureClassifier = mock(FailureClassifier.class);
		when(failureClassifier.classify(any(PatronRequest.class)))
			.thenReturn(Mono.error(new IllegalStateException("history unreadable")));
	}

	@Test
	void aPatronsListStillAnswersWhenOneFailureCannotBeClassified() {
		final var enricher = new PatronFailureEnricher(failureClassifier);

		final var summaries = enricher.forPatron(List.of(
			new PatronRequestSummaryProjection(FAILED, "ERROR", null, null, null, "x", "A title", null, null, null, null,
				Instant.now(), Instant.now()))).block();

		assertThat(summaries.size(), is(1));
		assertThat(summaries.getFirst().failure(), is(nullValue()));
	}

	@Test
	void theChangeFeedStillAnswersWhenOneFailureCannotBeClassified() {
		final var repository = mock(PatronRequestRepository.class);
		when(repository.findChangedSince(any(), any(), anyInt()))
			.thenReturn(Flux.just(new RequestChangeProjection(FAILED, "ERROR", "x", Instant.now())));

		final var changes = new RequestChangesService(repository, failureClassifier)
			.changesSince(Instant.EPOCH, null, 10).block();

		assertThat(changes.changes().size(), is(1));
		assertThat(changes.changes().getFirst().failureCode(), is(nullValue()));
	}
}
