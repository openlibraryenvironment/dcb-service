package org.olf.dcb.request.failure;

import static org.olf.dcb.core.model.PatronRequest.Status.ERROR;

import java.time.Instant;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Semaphore;
import java.util.function.Function;
import java.util.stream.Collectors;

import org.olf.dcb.core.api.serde.FailedRequestRow;
import org.olf.dcb.core.model.PatronRequest;
import org.olf.dcb.storage.PatronRequestRepository;

import io.micronaut.core.annotation.Nullable;
import io.micronaut.http.HttpStatus;
import io.micronaut.http.exceptions.HttpStatusException;
import io.micronaut.serde.annotation.Serdeable;
import jakarta.inject.Singleton;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

/**
 * Why requests in a window failed, by cause and library system, from the same rules that explain one
 * request. Counts at most {@value #MAX_REQUESTS} requests, the newest, and says when it stopped there.
 */
@Singleton
public class FailureCauseInsights {
	public static final int MAX_REQUESTS = 2000;
	private static final int CONCURRENT_READS = 8;
	/** Counts running at once on this instance, whoever asked: each is up to 2,000 history reads. */
	static final int MAX_RUNNING = 2;

	private final Semaphore running = new Semaphore(MAX_RUNNING);

	private final PatronRequestRepository patronRequestRepository;
	private final FailureClassifier failureClassifier;

	public FailureCauseInsights(PatronRequestRepository patronRequestRepository, FailureClassifier failureClassifier) {
		this.patronRequestRepository = patronRequestRepository;
		this.failureClassifier = failureClassifier;
	}

	public Mono<FailureCauses> causes(@Nullable String libraryCode, @Nullable String agencyCodes,
		@Nullable Instant startDate, @Nullable Instant endDate) {

		return Mono.defer(() -> running.tryAcquire()
			? count(libraryCode, agencyCodes, startDate, endDate).doFinally(signal -> running.release())
			: Mono.error(new HttpStatusException(HttpStatus.TOO_MANY_REQUESTS,
				"Failure causes are already being counted; try again in a minute")));
	}

	private Mono<FailureCauses> count(@Nullable String libraryCode, @Nullable String agencyCodes,
		@Nullable Instant startDate, @Nullable Instant endDate) {

		return Flux.from(patronRequestRepository.findFailedRequests(libraryCode, agencyCodes, startDate, endDate,
				MAX_REQUESTS + 1))
			.collectList()
			.flatMap(rows -> {
				final var counted = rows.stream().limit(MAX_REQUESTS).toList();

				return Flux.fromIterable(counted)
					.flatMap(row -> classify(row).map(cause -> new Counted(cause, row)), CONCURRENT_READS)
					.collectList()
					.map(classified -> new FailureCauses(counted.size(), rows.size() > MAX_REQUESTS, group(classified)));
			});
	}

	private Mono<FailureCause> classify(FailedRequestRow row) {
		return failureClassifier.classify(PatronRequest.builder()
				.id(row.id())
				.status(ERROR)
				.errorMessage(row.errorMessage())
				.build())
			.map(FailureClassification::cause)
			.defaultIfEmpty(FailureCause.UNCLASSIFIED);
	}

	private static List<CauseCount> group(List<Counted> classified) {
		final Map<List<Object>, Long> counts = classified.stream()
			.collect(Collectors.groupingBy(counted -> List.of(counted.cause(),
					String.valueOf(counted.row().borrowerSystem()), String.valueOf(counted.row().lenderSystem())),
				Collectors.counting()));

		return counts.entrySet().stream()
			.map(entry -> {
				final var cause = (FailureCause) entry.getKey().get(0);
				return new CauseCount(cause.key(), cause.label(), cause.code(), nullIfNull(entry.getKey().get(1)),
					nullIfNull(entry.getKey().get(2)), entry.getValue());
			})
			.sorted(Comparator.comparing(CauseCount::count).reversed().thenComparing(CauseCount::causeKey))
			.toList();
	}

	private static String nullIfNull(Object value) {
		return "null".equals(value) ? null : (String) value;
	}

	private record Counted(FailureCause cause, FailedRequestRow row) { }

	/** counted requests in Error; truncated when the window held more than were counted. */
	@Serdeable
	public record FailureCauses(int counted, boolean truncated, List<CauseCount> causes) { }

	@Serdeable
	public record CauseCount(String causeKey, String cause, FailureCode code, @Nullable String borrowerSystem,
		@Nullable String lenderSystem, long count) { }
}
