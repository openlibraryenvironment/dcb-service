package org.olf.dcb.core.api.discovery;

import static java.util.UUID.randomUUID;
import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.contains;
import static org.hamcrest.Matchers.is;
import static org.hamcrest.Matchers.notNullValue;
import static org.hamcrest.Matchers.nullValue;
import static org.olf.dcb.core.model.PatronRequest.Status.CONFIRMED;
import static org.olf.dcb.core.model.PatronRequest.Status.ERROR;
import static org.olf.dcb.test.PublisherUtils.singleValueFrom;

import java.time.Instant;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.olf.dcb.core.api.discovery.RequestChangesService.RequestChange;
import org.olf.dcb.core.model.PatronRequest;
import org.olf.dcb.request.failure.FailureCode;
import org.olf.dcb.test.DcbTest;
import org.olf.dcb.test.PatronRequestsFixture;

import jakarta.inject.Inject;

@DcbTest
class RequestChangesServiceTests {
	@Inject
	private RequestChangesService service;
	@Inject
	private PatronRequestsFixture patronRequestsFixture;

	@BeforeEach
	void beforeEach() {
		patronRequestsFixture.deleteAll();
	}

	@Test
	void shouldPageEveryChangeOnceInTheOrderTheyChanged() {
		final var before = Instant.now().minusSeconds(5);

		final var first = save(CONFIRMED, null);
		final var second = save(CONFIRMED, null);
		final var third = save(ERROR,
			"Polaris refused the hold: the patron has reached its request limit for this material type, or its patron type may not request it");

		final var page1 = singleValueFrom(service.changesSince(before, null, 2));

		assertThat(page1.changes().stream().map(RequestChange::id).toList(), contains(first.getId(), second.getId()));
		assertThat(page1.next(), is(notNullValue()));

		final var page2 = singleValueFrom(service.changesSince(page1.next().since(), page1.next().afterId(), 2));

		assertThat(page2.changes().stream().map(RequestChange::id).toList(), contains(third.getId()));
		assertThat(page2.next(), is(nullValue()));

		final var failed = page2.changes().getFirst();
		assertThat(failed.failureCode(), is(FailureCode.LIBRARY_LIMIT_REACHED));
		assertThat(failed.discoveryStatus(), is("ERROR_SCENARIO"));
	}

	@Test
	void shouldNeverAnswerMoreThanTheLargestPage() {
		final var before = Instant.now().minusSeconds(5);

		for (int i = 0; i < 3; i++) {
			save(CONFIRMED, null);
		}

		final var page = singleValueFrom(service.changesSince(before, null, 100_000));

		assertThat(page.changes().size(), is(3));
		assertThat(page.next(), is(nullValue()));
	}

	@Test
	void shouldStartBeforeEveryIdChangedAtTheSameMoment() {
		// Sorts first in Postgres's uuid order, which compares bytes unsigned
		final var lowId = java.util.UUID.fromString("10000000-0000-4000-8000-000000000000");

		patronRequestsFixture.savePatronRequest(PatronRequest.builder().id(lowId).status(CONFIRMED).build());

		final var changedAt = patronRequestsFixture.findById(lowId).getDateUpdated();

		final var page = singleValueFrom(service.changesSince(changedAt, null, 10));

		assertThat(page.changes().stream().map(RequestChange::id).toList(), contains(lowId));
	}

	// Each save gets a later date_updated than the one before
	private PatronRequest save(PatronRequest.Status status, String errorMessage) {
		final var patronRequest = PatronRequest.builder()
			.id(randomUUID())
			.status(status)
			.errorMessage(errorMessage)
			.build();

		patronRequestsFixture.savePatronRequest(patronRequest);

		try {
			Thread.sleep(5);
		} catch (InterruptedException e) {
			Thread.currentThread().interrupt();
		}

		return patronRequest;
	}
}
