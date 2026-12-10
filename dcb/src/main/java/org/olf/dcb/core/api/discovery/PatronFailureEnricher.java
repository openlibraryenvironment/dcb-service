package org.olf.dcb.core.api.discovery;

import static org.olf.dcb.core.model.PatronRequest.Status.ERROR;

import java.util.List;

import org.olf.dcb.core.api.serde.PatronRequestFailure;
import org.olf.dcb.core.api.serde.PatronRequestSummary;
import org.olf.dcb.core.api.serde.PatronRequestSummaryProjection;
import org.olf.dcb.core.model.PatronRequest;
import org.olf.dcb.request.failure.FailureClassifier;

import jakarta.inject.Singleton;
import lombok.extern.slf4j.Slf4j;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

/**
 * Adds the patron-facing failure to each request in Error on a page of a patron's requests. One bounded
 * history read per failed request, at most one page of them, one at a time.
 */
@Slf4j
@Singleton
public class PatronFailureEnricher {
	private final FailureClassifier failureClassifier;

	public PatronFailureEnricher(FailureClassifier failureClassifier) {
		this.failureClassifier = failureClassifier;
	}

	/** The patron shape of each row, with its failure where the row is in Error. */
	public Mono<List<PatronRequestSummary>> forPatron(List<PatronRequestSummaryProjection> page) {
		return Flux.fromIterable(page)
			.concatMap(this::forPatron)
			.collectList();
	}

	// The error message is read to classify and is not passed on: the patron shape drops it
	private Mono<PatronRequestSummary> forPatron(PatronRequestSummaryProjection projection) {
		final var summary = PatronStatusMapper.enrichForPatron(projection);

		if (!ERROR.name().equals(projection.status())) {
			return Mono.just(summary);
		}

		final var request = PatronRequest.builder()
			.id(projection.id())
			.status(ERROR)
			.errorMessage(projection.errorMessage())
			.build();

		return failureClassifier.classify(request)
			.map(classification -> summary.withFailure(new PatronRequestFailure(classification.code(),
				classification.code().patronMessage(), classification.failedAt(), classification.reviewed())))
			.defaultIfEmpty(summary)
			.onErrorResume(error -> {
				log.warn("Could not classify the failure of request {}; listed without it", projection.id(), error);
				return Mono.just(summary);
			});
	}
}
