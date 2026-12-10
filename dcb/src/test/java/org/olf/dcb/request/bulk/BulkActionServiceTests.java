package org.olf.dcb.request.bulk;

import static java.util.UUID.randomUUID;
import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.contains;
import static org.hamcrest.Matchers.everyItem;
import static org.hamcrest.Matchers.is;
import static org.hamcrest.Matchers.lessThanOrEqualTo;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.olf.dcb.core.model.PatronRequest.Status.ERROR;

import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.olf.dcb.core.model.PatronRequest;
import org.olf.dcb.security.AgencyClaims;
import org.olf.dcb.security.RoleNames;
import org.olf.dcb.test.DcbTest;
import org.olf.dcb.test.PatronRequestsFixture;
import org.zalando.problem.ThrowableProblem;

import io.micronaut.security.authentication.Authentication;
import io.micronaut.security.authentication.ServerAuthentication;
import jakarta.inject.Inject;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

@DcbTest
class BulkActionServiceTests {
	@Inject
	private BulkActionService bulkActionService;
	@Inject
	private PatronRequestsFixture patronRequestsFixture;

	@BeforeEach
	void beforeEach() {
		patronRequestsFixture.deleteAll();
	}

	@Test
	void shouldMarkEachRequestReviewedAndReportItsProgress() {
		final var first = needingAttention();
		final var second = needingAttention();
		final var staff = consortiumStaff("staff.member");

		final var answer = bulkActionService.run(BulkAction.MARK_REVIEWED, List.of(first.getId(), second.getId()), staff).block();

		assertThat(answer.results().stream().map(BulkResults.Result::requestId).toList(), contains(first.getId(), second.getId()));
		assertThat(answer.results().stream().map(BulkResults.Result::outcome).toList(), everyItem(is(BulkResults.Outcome.DONE)));
		assertThat(patronRequestsFixture.findById(first.getId()).getNeedsAttention(), is(false));
		assertThat(patronRequestsFixture.findById(second.getId()).getNeedsAttention(), is(false));
	}

	@Test
	void shouldRefuseALibraryCallerAnotherLibrarysRequestAndChangeNothing() {
		final var notTheirs = needingAttention();
		final var librarian = new ServerAuthentication("westbrook.librarian", List.of(RoleNames.LIBRARY_ADMIN),
			Map.of(AgencyClaims.CODE, List.of("WESTBROOK"), "iss", "https://idp.test.invalid", "sub", "westbrook-librarian-0001"));

		final var answer = bulkActionService.run(BulkAction.MARK_REVIEWED, List.of(notTheirs.getId()), librarian).block();

		assertThat(answer.results().getFirst().outcome(), is(BulkResults.Outcome.REFUSED));
		assertThat(patronRequestsFixture.findById(notTheirs.getId()).getNeedsAttention(), is(true));
	}

	@Test
	void shouldRefuseToStopRenewalsOnARequestThatIsNotOnLoan() {
		final var notOnLoan = needingAttention();
		final var staff = consortiumStaff("lending.staff");

		final var answer = bulkActionService.run(BulkAction.STOP_RENEWALS, List.of(notOnLoan.getId()), staff).block();

		assertThat(answer.results().getFirst().outcome(), is(BulkResults.Outcome.REFUSED));
	}

	@Test
	void shouldRefuseMoreRequestsThanOneCallTakes() {
		final var tooMany = java.util.stream.Stream.generate(UUID::randomUUID).limit(BulkActionService.MAX_REQUESTS + 1).toList();

		final var refusal = assertThrows(ThrowableProblem.class,
			() -> bulkActionService.run(BulkAction.REVIEW, tooMany, consortiumStaff("someone")).block());

		assertThat(refusal.getStatus().getStatusCode(), is(400));
	}

	@Test
	void shouldNeverCallOneLibrarySystemMoreThanTwiceAtATime() {
		final var running = new AtomicInteger();
		final var mostAtOnce = new AtomicInteger();

		Flux.range(0, 8)
			.flatMap(i -> bulkActionService.withPermits(Set.of("NORTHFIELD-LMS"), Mono.defer(() -> {
				mostAtOnce.accumulateAndGet(running.incrementAndGet(), Math::max);
				// Counted down inside the work, which ends before its permit is released
				return Mono.delay(Duration.ofMillis(50)).then(Mono.fromRunnable(running::decrementAndGet));
			})), 8)
			.blockLast(Duration.ofSeconds(10));

		assertThat(mostAtOnce.get(), lessThanOrEqualTo(BulkActionService.PER_SYSTEM));
	}

	private PatronRequest needingAttention() {
		final var patronRequest = PatronRequest.builder()
			.id(randomUUID())
			.status(ERROR)
			.needsAttention(true)
			.build();

		patronRequestsFixture.savePatronRequest(patronRequest);

		return patronRequest;
	}

	private static Authentication consortiumStaff(String name) {
		return new ServerAuthentication(name, List.of(RoleNames.CONSORTIUM_ADMIN),
			Map.of("iss", "https://idp.test.invalid", "sub", "subject-of-" + name));
	}
}
