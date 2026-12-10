package org.olf.dcb.core.api.discovery;

import static org.olf.dcb.core.model.PatronRequest.Status.ERROR;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

import org.olf.dcb.core.api.serde.RequestChangeProjection;
import org.olf.dcb.core.model.PatronRequest;
import org.olf.dcb.request.failure.FailureClassifier;
import org.olf.dcb.request.failure.FailureCode;
import org.olf.dcb.storage.PatronRequestRepository;

import io.micronaut.core.annotation.Nullable;
import io.micronaut.serde.annotation.Serdeable;
import jakarta.inject.Singleton;
import lombok.extern.slf4j.Slf4j;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

/**
 * Requests changed since a moment, a page at a time in the order they changed: id, statuses, failure code
 * and when. No patron, library or title detail. A discovery service matches the ids it placed.
 */
@Slf4j
@Singleton
public class RequestChangesService {
	public static final int DEFAULT_SIZE = 100;
	public static final int MAX_SIZE = 200;

	// Postgres orders uuids by their bytes, unsigned, so the all-zero uuid comes before every other
	private static final UUID BEFORE_ANY_ID = new UUID(0L, 0L);

	private final PatronRequestRepository patronRequestRepository;
	private final FailureClassifier failureClassifier;

	public RequestChangesService(PatronRequestRepository patronRequestRepository, FailureClassifier failureClassifier) {
		this.patronRequestRepository = patronRequestRepository;
		this.failureClassifier = failureClassifier;
	}

	public Mono<RequestChanges> changesSince(Instant since, @Nullable UUID afterId, @Nullable Integer requestedSize) {
		final var size = requestedSize == null ? DEFAULT_SIZE : Math.max(1, Math.min(requestedSize, MAX_SIZE));

		return Flux.from(patronRequestRepository.findChangedSince(since, afterId != null ? afterId : BEFORE_ANY_ID, size))
			.concatMap(this::toChange)
			.collectList()
			.map(changes -> new RequestChanges(changes, changes.size() < size || changes.isEmpty()
				? null
				: new Cursor(changes.getLast().dateUpdated(), changes.getLast().id())));
	}

	private Mono<RequestChange> toChange(RequestChangeProjection row) {
		final var change = new RequestChange(row.id(), row.status(), PatronStatusMapper.discoveryStatusOf(row.status()).name(),
			null, row.dateUpdated());

		if (!ERROR.name().equals(row.status())) {
			return Mono.just(change);
		}

		return failureClassifier.classify(PatronRequest.builder()
				.id(row.id())
				.status(ERROR)
				.errorMessage(row.errorMessage())
				.build())
			.map(classification -> change.withFailureCode(classification.code()))
			.defaultIfEmpty(change)
			.onErrorResume(error -> {
				log.warn("Could not classify the failure of request {}; listed without it", row.id(), error);
				return Mono.just(change);
			});
	}

	@Serdeable
	public record RequestChanges(List<RequestChange> changes, @Nullable Cursor next) { }

	/** Where the next page starts: pass both back as since and afterId. Absent on the last page. */
	@Serdeable
	public record Cursor(Instant since, UUID afterId) { }

	@Serdeable
	public record RequestChange(UUID id, @Nullable String status, String discoveryStatus,
		@Nullable FailureCode failureCode, Instant dateUpdated) {

		RequestChange withFailureCode(FailureCode code) {
			return new RequestChange(id, status, discoveryStatus, code, dateUpdated);
		}
	}
}
