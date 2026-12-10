package org.olf.dcb.request.workflow;

import static java.util.UUID.randomUUID;
import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.*;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.olf.dcb.core.model.PatronRequest.Status.ERROR;
import static org.olf.dcb.core.model.PatronRequest.Status.PICKUP_TRANSIT;
import static org.olf.dcb.core.model.PatronRequest.Status.REQUEST_PLACED_AT_BORROWING_AGENCY;
import static org.olf.dcb.core.model.PatronRequest.Status.RESOLVED;
import static org.olf.dcb.test.PublisherUtils.singleValueFrom;
import static org.olf.dcb.test.matchers.PatronRequestAuditMatchers.hasAuditDataDetail;
import static org.olf.dcb.test.matchers.PatronRequestAuditMatchers.hasAuditDataProperty;
import static org.olf.dcb.test.matchers.PatronRequestAuditMatchers.hasBriefDescription;
import static org.olf.dcb.test.matchers.PatronRequestAuditMatchers.hasFromStatus;
import static org.olf.dcb.test.matchers.PatronRequestAuditMatchers.hasToStatus;
import static org.olf.dcb.test.matchers.PatronRequestMatchers.hasErrorMessage;
import static org.olf.dcb.test.matchers.PatronRequestMatchers.hasStatus;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.olf.dcb.core.model.PatronRequest;
import org.olf.dcb.request.fulfilment.RequestWorkflowContext;
import org.olf.dcb.test.DcbTest;
import org.olf.dcb.test.PatronRequestsFixture;
import org.zalando.problem.Problem;
import org.zalando.problem.ThrowableProblem;

import jakarta.inject.Inject;
import reactor.core.publisher.Mono;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Map;
import java.util.Optional;

@DcbTest
class PatronRequestWorkflowServiceTests {
	@Inject
	private PatronRequestWorkflowService workflowService;

	@Inject
	private PatronRequestsFixture patronRequestsFixture;

	@BeforeEach
	void beforeEach() {
		patronRequestsFixture.deleteAll();
	}

	@Test
	void shouldTransitionPatronRequestToErrorStatusForException() {
		// Arrange
		final var patronRequestId = randomUUID();

		final var patronRequest = PatronRequest.builder()
			.id(patronRequestId)
			.status(RESOLVED)
			.build();

		patronRequestsFixture.savePatronRequest(patronRequest);

		// Act
		assertThrows(RuntimeException.class, () -> singleValueFrom(
			Mono.just(patronRequest)
				.flatMap(pr -> raiseException("Something went wrong"))
				.transform(workflowService.getErrorTransformerFor(patronRequest))));

		// Assert
		final var updatedPatronRequest = patronRequestsFixture.findById(patronRequestId);

		assertThat(updatedPatronRequest, allOf(
			notNullValue(),
			hasStatus(ERROR),
			hasErrorMessage("Something went wrong")
		));

		final var onlyAuditEntry = patronRequestsFixture.findOnlyAuditEntry(
			updatedPatronRequest);

		assertThat(onlyAuditEntry, allOf(
			notNullValue(),
			hasFromStatus(RESOLVED),
			hasToStatus(ERROR),
			hasBriefDescription("Something went wrong")
		));
	}

	@Test
	void shouldTransitionPatronRequestToErrorStatusForProblem() {
		// Arrange
		final var patronRequestId = randomUUID();

		final var patronRequest = PatronRequest.builder()
			.id(patronRequestId)
			.status(RESOLVED)
			.build();

		patronRequestsFixture.savePatronRequest(patronRequest);

		// Act
		assertThrows(ThrowableProblem.class, () -> singleValueFrom(
			Mono.just(patronRequest)
				.flatMap(pr -> raiseProblem("Cannot Perform Operation",
					"Something went wrong", "exampleParameter", "example-value"))
				.transform(workflowService.getErrorTransformerFor(patronRequest))));

		// Assert
		final var updatedPatronRequest = patronRequestsFixture.findById(patronRequestId);

		assertThat(updatedPatronRequest, allOf(
			notNullValue(),
			hasStatus(ERROR),
			hasErrorMessage("Cannot Perform Operation")
		));

		final var onlyAuditEntry = patronRequestsFixture.findOnlyAuditEntry(updatedPatronRequest);

		assertThat(onlyAuditEntry, allOf(
			notNullValue(),
			hasFromStatus(RESOLVED),
			hasToStatus(ERROR),
			hasBriefDescription("Cannot Perform Operation"),
			hasAuditDataDetail("Something went wrong"),
			hasAuditDataProperty("exampleParameter", "example-value")
		));
	}

	@Test
	void shouldTransitionPatronRequestToErrorStatusForProblemWithoutDetail() {
		// Arrange
		final var patronRequestId = randomUUID();

		final var patronRequest = PatronRequest.builder()
			.id(patronRequestId)
			.status(RESOLVED)
			.build();

		patronRequestsFixture.savePatronRequest(patronRequest);

		// Act
		assertThrows(ThrowableProblem.class, () -> singleValueFrom(
			Mono.just(patronRequest)
				.flatMap(pr -> raiseProblem("Cannot Perform Operation"))
				.transform(workflowService.getErrorTransformerFor(patronRequest))));

		// Assert
		final var updatedPatronRequest = patronRequestsFixture.findById(patronRequestId);

		assertThat(updatedPatronRequest, allOf(
			notNullValue(),
			hasStatus(ERROR),
			hasErrorMessage("Cannot Perform Operation")
		));

		final var onlyAuditEntry = patronRequestsFixture.findOnlyAuditEntry(updatedPatronRequest);

		assertThat(onlyAuditEntry, allOf(
			notNullValue(),
			hasBriefDescription("Cannot Perform Operation"),
			hasProperty("auditData", aMapWithSize(2))
		));
	}

	@Test
	void shouldTransitionPatronRequestToErrorStatusForProblemWithoutTitle() {
		// Arrange
		final var patronRequestId = randomUUID();

		final var patronRequest = PatronRequest.builder()
			.id(patronRequestId)
			.status(RESOLVED)
			.build();

		patronRequestsFixture.savePatronRequest(patronRequest);

		// Act
		assertThrows(ThrowableProblem.class, () -> singleValueFrom(
			Mono.just(patronRequest)
				.flatMap(pr -> raiseProblem(null, "Some Detail", "some-parameter", "some-value"))
				.transform(workflowService.getErrorTransformerFor(patronRequest))));

		// Assert
		final var updatedPatronRequest = patronRequestsFixture.findById(patronRequestId);

		assertThat(updatedPatronRequest, allOf(
			notNullValue(),
			hasStatus(ERROR),
			hasErrorMessage("Some Detail")
		));

		final var onlyAuditEntry = patronRequestsFixture.findOnlyAuditEntry(updatedPatronRequest);

		assertThat(onlyAuditEntry, allOf(
			notNullValue(),
			hasBriefDescription("Some Detail")
		));
	}

	@Test
	void shouldTolerateTooLongErrorMessageWhenTransitioningPatronRequestToErrorStatus() {
		// Arrange
		final var patronRequestId = randomUUID();

		final var patronRequest = PatronRequest.builder()
			.id(patronRequestId)
			.status(RESOLVED)
			.build();

		patronRequestsFixture.savePatronRequest(patronRequest);

		// Act
		assertThrows(RuntimeException.class, () -> singleValueFrom(
			Mono.just(patronRequest)
				.flatMap(pr -> raiseException("e".repeat(300)))
				.transform(workflowService.getErrorTransformerFor(patronRequest))));

		// Assert
		final var updatedPatronRequest = patronRequestsFixture.findById(patronRequestId);

		assertThat(updatedPatronRequest, allOf(
			notNullValue(),
			hasStatus(ERROR),
			hasErrorMessage("e".repeat(255))
		));
	}

	@Test
	void shouldStampTheTimeARequestEntersError() {
		final var patronRequest = PatronRequest.builder()
			.id(randomUUID())
			.status(RESOLVED)
			.currentStatusTimestamp(Instant.parse("2026-01-05T10:00:00Z"))
			.build();

		patronRequestsFixture.savePatronRequest(patronRequest);

		final var before = Instant.now().truncatedTo(ChronoUnit.MILLIS);

		assertThrows(RuntimeException.class, () -> singleValueFrom(
			Mono.just(patronRequest)
				.flatMap(pr -> raiseException("Something went wrong"))
				.transform(workflowService.getErrorTransformerFor(patronRequest))));

		final var errored = patronRequestsFixture.findById(patronRequest.getId());

		assertThat(errored, hasStatus(ERROR));
		assertThat(errored.getCurrentStatusTimestamp(), is(greaterThanOrEqualTo(before)));
	}

	@Test
	void shouldKeepTheTimeARequestEnteredErrorWhenItErrorsAgain() {
		final var enteredError = Instant.parse("2026-01-05T10:00:00Z");

		final var patronRequest = PatronRequest.builder()
			.id(randomUUID())
			.status(ERROR)
			.currentStatusTimestamp(enteredError)
			.build();

		patronRequestsFixture.savePatronRequest(patronRequest);

		assertThrows(RuntimeException.class, () -> singleValueFrom(
			Mono.just(patronRequest)
				.flatMap(pr -> raiseException("Something else went wrong"))
				.transform(workflowService.getErrorTransformerFor(patronRequest))));

		final var erroredAgain = patronRequestsFixture.findById(patronRequest.getId());

		assertThat(erroredAgain, allOf(hasStatus(ERROR), hasErrorMessage("Something else went wrong")));
		assertThat(erroredAgain.getCurrentStatusTimestamp(), is(enteredError));
	}

	@Test
	void aStepThatFailsAfterMovingTheRequestOnInMemoryEntersErrorFromWhereTheRequestWas() {
		final var patronRequest = patronRequestsFixture.savePatronRequest(PatronRequest.builder()
			.id(randomUUID())
			.status(REQUEST_PLACED_AT_BORROWING_AGENCY)
			.build());

		final var context = new RequestWorkflowContext()
			.setPatronRequest(patronRequest)
			.setPatronRequestStateOnEntry(REQUEST_PLACED_AT_BORROWING_AGENCY);

		final var step = mock(PatronRequestStateTransition.class);
		when(step.getName()).thenReturn("MovesOnThenFails");
		when(step.attempt(context)).thenAnswer(invocation -> {
			context.getPatronRequest().setStatus(PICKUP_TRANSIT);
			return Mono.error(new IllegalStateException("The borrowing library did not answer"));
		});

		assertThrows(IllegalStateException.class, () -> singleValueFrom(
			workflowService.progressUsing(context, Optional.of(step))));

		final var updated = patronRequestsFixture.findById(patronRequest.getId());
		assertThat(updated, hasStatus(ERROR));
		assertThat(updated.getPreviousStatus(), is(REQUEST_PLACED_AT_BORROWING_AGENCY));

		final var intoError = patronRequestsFixture.findAuditEntries(updated).stream()
			.filter(entry -> entry.getToStatus() == ERROR && entry.getFromStatus() != ERROR)
			.toList();
		assertThat(intoError, hasSize(1));
		assertThat(intoError.get(0), hasFromStatus(REQUEST_PLACED_AT_BORROWING_AGENCY));
	}

	private static Mono<PatronRequest> raiseException(String message) {
		return Mono.error(new RuntimeException(message));
	}

	private static Mono<PatronRequest> raiseProblem(String title) {
		return Mono.error(Problem.builder()
			.withTitle(title)
			.build());
	}

	private static Mono<PatronRequest> raiseProblem(String title, String detail,
		String parameterKey, String parameterValue) {

		return Mono.error(Problem.builder()
			.withTitle(title)
			.withDetail(detail)
			.with(parameterKey, parameterValue)
			.build());
	}
}
