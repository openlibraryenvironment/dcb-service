package org.olf.dcb.core.interaction;

import static org.olf.dcb.core.interaction.UnexpectedHttpResponseProblem.hasUnknownOutcome;

import org.zalando.problem.Problem;
import org.zalando.problem.ThrowableProblem;

import lombok.extern.slf4j.Slf4j;
import reactor.core.publisher.Mono;

/**
 * Settles a hold placement whose answer never came. A timeout leaves it unknown whether the library
 * placed the hold, so the adapter looks for the hold once: found, the placement succeeded; not found,
 * it is treated as not placed, so the adapter's lookup must allow for its system's delay in listing a
 * new hold; the look fails too, the outcome stays unknown and the original error stands.
 */
@Slf4j
public final class HoldPlacementLookup {
	public static final String NOT_PLACED_TITLE = "The hold was not placed: no answer came, and no hold was found afterwards";

	private HoldPlacementLookup() { }

	public static Mono<LocalRequest> lookAfterUnknownOutcome(Mono<LocalRequest> placement,
		Mono<LocalRequest> lookup, String hostLmsCode) {

		return placement.onErrorResume(HoldPlacementLookup::isUnknown, timeout -> lookup
			.doOnNext(found -> log.info("Hold {} found at {} after the placement got no answer", found.getLocalId(), hostLmsCode))
			.switchIfEmpty(Mono.error(() -> notPlaced(hostLmsCode, timeout)))
			.onErrorResume(lookupError -> !(lookupError instanceof NotPlaced), lookupError -> {
				log.warn("Could not look for the hold at {} after the placement got no answer", hostLmsCode, lookupError);
				return Mono.error(timeout);
			}));
	}

	private static boolean isUnknown(Throwable error) {
		return hasUnknownOutcome(error);
	}

	// Deliberately carries no cause: a timeout anywhere in the chain would make the outcome unknown again
	private static ThrowableProblem notPlaced(String hostLmsCode, Throwable timeout) {
		return new NotPlaced(Problem.builder()
			.withTitle(NOT_PLACED_TITLE)
			.withDetail("%s did not answer (%s), and has no hold for this request".formatted(hostLmsCode, timeout.getMessage()))
			.with("hostLmsCode", hostLmsCode)
			.build());
	}

	static final class NotPlaced extends ThrowableProblem {
		private final ThrowableProblem problem;

		NotPlaced(ThrowableProblem problem) {
			this.problem = problem;
		}

		@Override
		public String getTitle() {
			return problem.getTitle();
		}

		@Override
		public String getDetail() {
			return problem.getDetail();
		}

		@Override
		public java.util.Map<String, Object> getParameters() {
			return problem.getParameters();
		}
	}
}
