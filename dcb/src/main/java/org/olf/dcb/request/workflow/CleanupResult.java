package org.olf.dcb.request.workflow;

import static org.olf.dcb.request.fulfilment.CleanupStep.Agency.SUPPLYING;
import static org.olf.dcb.request.fulfilment.CleanupStep.Step.HOLD;

import java.util.List;
import java.util.UUID;

import org.olf.dcb.core.model.PatronRequest.Status;
import org.olf.dcb.request.fulfilment.CleanupStep;
import org.olf.dcb.request.fulfilment.CleanupStep.Outcome;
import org.olf.dcb.request.fulfilment.CleanupStep.Reason;

import com.fasterxml.jackson.annotation.JsonInclude;

import io.micronaut.core.annotation.Nullable;
import io.micronaut.serde.annotation.Serdeable;

/**
 * What staff cleanup of one request did.
 *
 * @param id the request cleaned up
 * @param status the request's status after cleanup
 * @param complete true when no record DCB placed for the request may still be in a library's system:
 *   every step deleted its record or found there was none to delete
 * @param steps each delete at the supplying, borrowing and pickup libraries, in the order it ran;
 *   empty when cleanup had nothing to delete, such as a request that was already finalised
 * @param lenderHolds the holds DCB placed at lending libraries, read from the steps
 */
@Serdeable
public record CleanupResult(UUID id, Status status, boolean complete,
	@JsonInclude(JsonInclude.Include.ALWAYS) List<CleanupStep> steps, LenderHolds lenderHolds) {

	static CleanupResult of(UUID id, Status status, List<CleanupStep> steps) {
		return new CleanupResult(id, status, steps.stream().noneMatch(CleanupStep::mayLeaveRecord), steps,
			LenderHolds.from(steps));
	}

	/**
	 * Every hold DCB placed at a lending library for the request and what cleanup did to it, including
	 * one skipped because DCB knew it was gone. A supplier request with no hold id is not a hold.
	 *
	 * @param count how many holds there were
	 * @param holds each hold, in the order cleanup reached it
	 */
	@Serdeable
	public record LenderHolds(int count, @JsonInclude(JsonInclude.Include.ALWAYS) List<LenderHold> holds) {
		static LenderHolds from(List<CleanupStep> steps) {
			final var holds = steps.stream()
				.filter(step -> step.agency() == SUPPLYING && step.step() == HOLD && step.localId() != null)
				.map(step -> new LenderHold(step.hostLmsCode(), step.localId(), step.outcome(), step.reason()))
				.toList();

			return new LenderHolds(holds.size(), holds);
		}
	}

	/**
	 * @param reason null for a step written before reasons were recorded
	 */
	@Serdeable
	public record LenderHold(@Nullable String hostLmsCode, String localId, Outcome outcome,
		@JsonInclude(JsonInclude.Include.ALWAYS) @Nullable Reason reason) {
	}
}
