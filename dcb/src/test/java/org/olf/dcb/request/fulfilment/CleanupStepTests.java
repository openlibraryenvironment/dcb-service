package org.olf.dcb.request.fulfilment;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.is;
import static org.hamcrest.Matchers.nullValue;

import java.util.Map;

import org.junit.jupiter.api.Test;

class CleanupStepTests {
	@Test
	void aStepRecordedBeforeReasonsWereKeptReadsBackWithNoReason() {
		final var step = CleanupStep.fromAuditData(Map.of(
			"cleanupAgency", "BORROWING",
			"cleanupStep", "ITEM",
			"cleanupOutcome", "FAILED",
			"cleanupHostLmsCode", "westbrook",
			"cleanupLocalId", "5001",
			"cleanupMessage", "westbrook did not delete item 5001")).orElseThrow();

		assertThat(step.outcome(), is(CleanupStep.Outcome.FAILED));
		assertThat(step.reason(), is(nullValue()));
		assertThat(step.mayLeaveRecord(), is(true));
	}

	@Test
	void everyAnswerAnAdapterGivesForADoneDeleteRulesTheRecordOut() {
		final var hold = CleanupStep.of(CleanupStep.Agency.SUPPLYING, CleanupStep.Step.HOLD, "westbrook", "7001");

		for (String done : new String[] { "OK", "OK_DELETED", "OK_CANCELLED", "OK_CLOSED" }) {
			assertThat(done, hold.deleted(done).mayLeaveRecord(), is(false));
		}
	}

	@Test
	void aTransactionNeitherClosedNorCancelledMayLeaveTheRecord() {
		final var step = CleanupStep.of(CleanupStep.Agency.SUPPLYING, CleanupStep.Step.HOLD, "westbrook", "tx-1")
			.deleted("OK_NOT_RESOLVED");

		assertThat(step.outcome(), is(CleanupStep.Outcome.FAILED));
		assertThat(step.mayLeaveRecord(), is(true));
	}

	@Test
	void anAnswerDcbDoesNotRecogniseMayLeaveTheRecord() {
		final var step = CleanupStep.of(CleanupStep.Agency.BORROWING, CleanupStep.Step.ITEM, "westbrook", "5001")
			.deleted("OK_WORKFLOW_ID_MISSING");

		assertThat(step.reason(), is(CleanupStep.Reason.UNRECOGNISED_ANSWER));
		assertThat(step.mayLeaveRecord(), is(true));
	}
}
