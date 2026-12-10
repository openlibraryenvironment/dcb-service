package org.olf.dcb.core.interaction;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.EnumMap;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

import org.olf.dcb.core.model.Alarm;
import org.olf.dcb.core.svc.AlarmsService;

import io.micrometer.core.instrument.MeterRegistry;
import io.micronaut.context.annotation.Value;
import io.micronaut.http.HttpRequest;
import jakarta.annotation.PostConstruct;
import jakarta.inject.Singleton;
import lombok.extern.slf4j.Slf4j;
import reactor.core.publisher.Mono;
import reactor.util.context.ContextView;
import services.k_int.utils.UUIDUtils;

/**
 * Counts, per library system, the calls that got no answer in the last hour, as they happen and with no
 * job, and raises ILS.&lt;host&gt;.UNANSWERED_CALLS once there are more than the threshold. Each pod counts
 * its own calls.
 */
@Slf4j
@Singleton
public class UnansweredCalls {
	public enum Kind { SIGN_IN, ITEM, HOLD, OTHER }

	static final String METRIC = "dcb.ils.unanswered_calls";
	private static final Duration WINDOW = Duration.ofHours(1);
	private static final Duration RAISE_AT_MOST_EVERY = Duration.ofMinutes(5);
	// Far above any useful threshold; only stops a dead system growing the window without limit
	private static final int MAX_KEPT_PER_SYSTEM = 1000;

	// Reported to from a problem's constructor and from adapters' static error paths, none of which can inject it
	private static volatile UnansweredCalls current;

	private final AlarmsService alarmsService;
	private final MeterRegistry meterRegistry;
	private final int threshold;

	// Keys are Host LMS codes, so at most one window per configured library system
	private final Map<String, Deque<Call>> windows = new ConcurrentHashMap<>();
	private final Map<String, Instant> lastRaised = new ConcurrentHashMap<>();

	public UnansweredCalls(AlarmsService alarmsService, MeterRegistry meterRegistry,
		@Value("${dcb.alarms.unanswered-calls.per-hour:10}") int threshold) {

		this.alarmsService = alarmsService;
		this.meterRegistry = meterRegistry;
		this.threshold = threshold;
	}

	@PostConstruct
	void register() {
		current = this;
	}

	public static void reportIfUnanswered(String hostLmsCode, HttpRequest<?> request, Throwable error) {
		reportIfUnanswered(hostLmsCode, kindOf(request), error);
	}

	/** For an adapter whose paths do not say what kind of call they are. */
	public static void reportIfUnanswered(String hostLmsCode, Kind kind, Throwable error) {
		final var counter = current;

		if (counter != null && hostLmsCode != null && UnexpectedHttpResponseProblem.hasUnknownOutcome(error)) {
			counter.record(hostLmsCode, kind, Instant.now());
		}
	}

	/**
	 * Runs {@code call} as one call to a library system, however many attempts a retry inside it makes. It
	 * counts once, as the kind of its last attempt, and only when it ends with no attempt answered. A
	 * problem built inside it reports its attempt to the {@link Attempts} found by {@link #attemptsIn}
	 * rather than counting itself.
	 */
	public static <T> Mono<T> asOneCall(String hostLmsCode, Mono<T> call) {
		return Mono.defer(() -> {
			final var attempts = new Attempts();

			return call
				.doOnError(error -> attempts.ended(hostLmsCode, error))
				.contextWrite(context -> context.put(Attempts.class, attempts));
		});
	}

	/** The call a request is being sent within, when one was started with {@link #asOneCall}. */
	public static Optional<Attempts> attemptsIn(ContextView context) {
		return context.getOrEmpty(Attempts.class);
	}

	/** The attempts of one call. They run one after another, so volatile fields are enough. */
	public static final class Attempts {
		private volatile boolean anyAnswered;
		private volatile Kind lastUnanswered;

		private Attempts() {
		}

		public void attempted(HttpRequest<?> request, Throwable error) {
			if (UnexpectedHttpResponseProblem.hasUnknownOutcome(error)) {
				lastUnanswered = kindOf(request);
			} else {
				anyAnswered = true;
			}
		}

		private void ended(String hostLmsCode, Throwable error) {
			final var counter = current;
			final var kind = lastUnanswered;

			if (counter != null && hostLmsCode != null && kind != null && !anyAnswered
				&& UnexpectedHttpResponseProblem.hasUnknownOutcome(error)) {

				counter.record(hostLmsCode, kind, Instant.now());
			}
		}
	}

	void record(String hostLmsCode, Kind kind, Instant at) {
		meterRegistry.counter(METRIC, "lms", hostLmsCode, "kind", kind.name()).increment();

		final Map<Kind, Integer> counts;

		final var window = windows.computeIfAbsent(hostLmsCode, any -> new ArrayDeque<>());

		synchronized (window) {
			window.addLast(new Call(at, kind));

			while (!window.isEmpty() && (window.size() > MAX_KEPT_PER_SYSTEM
				|| window.peekFirst().at().isBefore(at.minus(WINDOW)))) {

				window.removeFirst();
			}

			if (window.size() <= threshold) {
				return;
			}

			counts = new EnumMap<>(Kind.class);
			window.forEach(call -> counts.merge(call.kind(), 1, Integer::sum));
		}

		final var previous = lastRaised.get(hostLmsCode);

		if (previous != null && previous.isAfter(at.minus(RAISE_AT_MOST_EVERY))) {
			return;
		}

		lastRaised.put(hostLmsCode, at);
		raise(hostLmsCode, counts, at);
	}

	int inLastHour(String hostLmsCode) {
		final var window = windows.get(hostLmsCode);

		if (window == null) {
			return 0;
		}

		synchronized (window) {
			return window.size();
		}
	}

	private void raise(String hostLmsCode, Map<Kind, Integer> counts, Instant at) {
		final var code = "ILS." + hostLmsCode + ".UNANSWERED_CALLS";
		final var total = counts.values().stream().mapToInt(Integer::intValue).sum();

		log.warn("{} :: {} calls to {} got no answer in the last hour (threshold {})", code, total, hostLmsCode, threshold);

		final var alarm = Alarm.builder()
			.id(UUIDUtils.generateAlarmId(code))
			.code(code)
			.expires(at.plus(WINDOW))
			.alarmDetail("unansweredInLastHour", total)
			.alarmDetail("threshold", threshold);

		counts.forEach((kind, count) -> alarm.alarmDetail(kind.name().toLowerCase(Locale.ROOT), count));

		alarmsService.raise(alarm.build())
			.subscribe(raised -> { }, error -> log.warn("Unable to raise {}", code, error));
	}

	public static Kind kindOf(HttpRequest<?> request) {
		final var path = request == null ? "" : request.getPath().toLowerCase(Locale.ROOT);

		if (path.contains("auth") || path.contains("token") || path.contains("staffuser")) {
			return Kind.SIGN_IN;
		}

		if (path.contains("hold") || path.contains("request") || path.contains("transaction")) {
			return Kind.HOLD;
		}

		if (path.contains("item")) {
			return Kind.ITEM;
		}

		return Kind.OTHER;
	}

	private record Call(Instant at, Kind kind) { }
}
