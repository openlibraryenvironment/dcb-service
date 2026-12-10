package org.olf.dcb.core.api.discovery;

import static java.util.UUID.randomUUID;
import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.is;
import static org.hamcrest.Matchers.notNullValue;
import static org.hamcrest.Matchers.nullValue;
import static org.olf.dcb.core.model.PatronRequest.Status.CONFIRMED;
import static org.olf.dcb.core.model.PatronRequest.Status.ERROR;
import static org.olf.dcb.test.PublisherUtils.singleValueFrom;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.olf.dcb.core.api.serde.PatronRequestSummaryProjection;
import org.olf.dcb.core.model.PatronRequest;
import org.olf.dcb.request.failure.FailureClassifier;
import org.olf.dcb.request.failure.FailureCode;
import org.olf.dcb.request.fulfilment.PatronRequestAuditService;
import org.olf.dcb.test.DcbTest;
import org.olf.dcb.test.PatronRequestsFixture;

import jakarta.inject.Inject;

@DcbTest
class PatronFailureEnricherTests {
	private static final String LIMIT_REFUSAL =
		"Polaris refused the hold: the patron has reached its request limit for this material type, or its patron type may not request it";

	@Inject
	private PatronFailureEnricher enricher;
	@Inject
	private PatronRequestsFixture patronRequestsFixture;
	@Inject
	private PatronRequestAuditService auditService;

	@BeforeEach
	void beforeEach() {
		patronRequestsFixture.deleteAll();
	}

	@Test
	void shouldGiveARequestInErrorItsPatronFacingFailureAndNoInternalDetail() {
		final var failed = saved(ERROR, LIMIT_REFUSAL);
		final var failedAt = Instant.now().minusSeconds(120);

		singleValueFrom(auditService.addAuditEntry(failed, CONFIRMED, ERROR, Optional.of(LIMIT_REFUSAL), Optional.of(Map.of())));
		singleValueFrom(auditService.addAuditEntry(failed, ERROR, ERROR,
			Optional.of(FailureClassifier.REVIEWED_BY + "a.reviewer: something"), Optional.of(Map.of())));

		final var summaries = singleValueFrom(enricher.forPatron(List.of(projection(failed))));

		final var summary = summaries.getFirst();

		assertThat(summary.errorMessage(), is(nullValue()));
		assertThat(summary.failure(), is(notNullValue()));
		assertThat(summary.failure().code(), is(FailureCode.LIBRARY_LIMIT_REACHED));
		assertThat(summary.failure().message(), is(FailureCode.LIBRARY_LIMIT_REACHED.patronMessage()));
		assertThat(summary.failure().libraryIsLooking(), is(true));
		assertThat(summary.failure().failedAt().isAfter(failedAt), is(true));
	}

	@Test
	void shouldNotSayTheLibraryIsLookingBeforeAnyoneHasReviewedIt() {
		final var failed = saved(ERROR, "Something nobody has a rule for");

		singleValueFrom(auditService.addAuditEntry(failed, CONFIRMED, ERROR, Optional.of("x"), Optional.of(Map.of())));

		final var summary = singleValueFrom(enricher.forPatron(List.of(projection(failed)))).getFirst();

		assertThat(summary.failure().code(), is(FailureCode.OTHER));
		assertThat(summary.failure().libraryIsLooking(), is(false));
	}

	@Test
	void shouldLeaveARequestThatHasNotFailedAlone() {
		final var confirmed = saved(CONFIRMED, null);

		final var summary = singleValueFrom(enricher.forPatron(List.of(projection(confirmed)))).getFirst();

		assertThat(summary.failure(), is(nullValue()));
	}

	private PatronRequest saved(PatronRequest.Status status, String errorMessage) {
		final var patronRequest = PatronRequest.builder()
			.id(randomUUID())
			.status(status)
			.errorMessage(errorMessage)
			.build();

		patronRequestsFixture.savePatronRequest(patronRequest);

		return patronRequest;
	}

	private static PatronRequestSummaryProjection projection(PatronRequest patronRequest) {
		return new PatronRequestSummaryProjection(patronRequest.getId(), patronRequest.getStatus().name(), null, null,
			null, patronRequest.getErrorMessage(), "A title", null, null, null, null, Instant.now(), Instant.now());
	}
}
