package org.olf.dcb.request.fulfilment;

import java.io.IOException;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;

import org.olf.dcb.core.interaction.RecordOnHoldRefusal;
import org.zalando.problem.ThrowableProblem;

import com.fasterxml.jackson.annotation.JsonInclude;

import io.micronaut.core.annotation.Nullable;
import io.micronaut.http.client.exceptions.HttpClientException;
import io.micronaut.serde.annotation.Serdeable;

/**
 * What one delete in a request's cleanup did: each hold DCB placed at a lending library, then the
 * hold, the item and the bib at the borrowing and pickup libraries. Each step is written to the request's audit as
 * one entry, and staff cleanup reads those entries back to answer with what happened.
 *
 * @param reason what happened, one value for each thing that can; null for an entry written before
 *   reasons were recorded
 * @param hostLmsCode the Host LMS the record is at
 * @param localId the record's id in that system, when DCB knows it
 * @param message what happened, in words staff can act on; never a patron's barcode, name or PIN
 */
@Serdeable
public record CleanupStep(Agency agency, Step step, Outcome outcome,
	@JsonInclude(JsonInclude.Include.ALWAYS) @Nullable Reason reason,
	@Nullable String hostLmsCode, @Nullable String localId, String message) {

	public enum Agency { BORROWING, PICKUP, SUPPLYING }

	public enum Step { HOLD, ITEM, BIB }

	public enum Outcome { SUCCEEDED, SKIPPED, FAILED }

	public enum Reason {
		DELETED, CANCELLED, DELETED_AND_CLOSED, UNRECOGNISED_ANSWER,
		NO_RECORD, STATUS_UNKNOWN, LAST_FOUND_MISSING, NOT_THERE, CHECK_FAILED, NO_ANSWER,
		REFUSED, ON_HOLD
	}

	// A library system's error text is never put in a step's message: staff of every library in the
	// request read the steps, and that text can carry another library's server details or a patron's
	// barcode echoed back. It stays in the audit entry's data, for those who can read the audit.
	// See Target#whatWentWrong
	private static final String ERROR_IN_AUDIT = "The system's error is recorded in the request's audit.";

	/** Passed to {@link Target#deleted} by a caller whose delete was answered "not found". */
	static final String ALREADY_DELETED = "ALREADY_DELETED";

	private static final String AGENCY_KEY = "cleanupAgency";
	private static final String STEP_KEY = "cleanupStep";
	private static final String OUTCOME_KEY = "cleanupOutcome";
	private static final String REASON_KEY = "cleanupReason";
	private static final String HOST_LMS_KEY = "cleanupHostLmsCode";
	private static final String LOCAL_ID_KEY = "cleanupLocalId";
	private static final String MESSAGE_KEY = "cleanupMessage";

	static Target of(Agency agency, Step step, @Nullable String hostLmsCode, @Nullable String localId) {
		return new Target(agency, step, hostLmsCode, localId);
	}

	/**
	 * Whether the record may still be in the library's system after this step. Only a delete, or a
	 * skip because DCB knows there is nothing there, rules it out; a step with no reason does not.
	 */
	public boolean mayLeaveRecord() {
		// An answer DCB does not recognise does not tell it the record is gone
		if (reason == Reason.UNRECOGNISED_ANSWER) {
			return true;
		}

		if (outcome == Outcome.SUCCEEDED) {
			return false;
		}

		if (outcome == Outcome.FAILED || reason == null) {
			return true;
		}

		return switch (reason) {
			case NO_RECORD, NOT_THERE, LAST_FOUND_MISSING -> false;
			default -> true;
		};
	}

	/**
	 * A failed item or bib delete names the hold delete before it when that did not succeed: a hold
	 * still on the record is a common reason a library's system refuses to delete it.
	 */
	CleanupStep after(CleanupStep hold) {
		if (outcome != Outcome.FAILED || hold.outcome() == Outcome.SUCCEEDED) {
			return this;
		}

		final var holdDelete = hold.outcome() == Outcome.FAILED ? "failed" : "was skipped";
		final var sentence = message.endsWith(".") ? message : message + ".";

		return new CleanupStep(agency, step, outcome, reason, hostLmsCode, localId,
			"%s Earlier in this cleanup the hold delete %s: %s".formatted(sentence, holdDelete, hold.message()));
	}

	String auditDescription() {
		return "%s : %s - %s".formatted(action(), outcomeWord(), message);
	}

	/**
	 * @param detail what this delete's audit entry recorded before it was a step, kept alongside it
	 */
	Map<String, Object> auditData(Map<String, Object> detail) {
		final var data = new HashMap<>(detail);

		data.put(AGENCY_KEY, agency.name());
		data.put(STEP_KEY, step.name());
		data.put(OUTCOME_KEY, outcome.name());
		data.put(MESSAGE_KEY, message);

		if (reason != null) {
			data.put(REASON_KEY, reason.name());
		}

		if (hostLmsCode != null) {
			data.put(HOST_LMS_KEY, hostLmsCode);
		}

		if (localId != null) {
			data.put(LOCAL_ID_KEY, localId);
		}

		return data;
	}

	public static Optional<CleanupStep> fromAuditData(@Nullable Map<String, Object> data) {
		if (data == null || !(data.get(AGENCY_KEY) instanceof String agency)
			|| !(data.get(STEP_KEY) instanceof String step)
			|| !(data.get(OUTCOME_KEY) instanceof String outcome)) {

			return Optional.empty();
		}

		try {
			return Optional.of(new CleanupStep(Agency.valueOf(agency), Step.valueOf(step), Outcome.valueOf(outcome),
				reasonOrNull(data.get(REASON_KEY)), stringOrNull(data.get(HOST_LMS_KEY)),
				stringOrNull(data.get(LOCAL_ID_KEY)), Objects.toString(data.get(MESSAGE_KEY), "")));
		}
		catch (IllegalArgumentException unknownName) {
			return Optional.empty();
		}
	}

	private static Reason reasonOrNull(@Nullable Object value) {
		if (!(value instanceof String name)) {
			return null;
		}

		try {
			return Reason.valueOf(name);
		}
		catch (IllegalArgumentException unknownName) {
			return null;
		}
	}

	private static String stringOrNull(@Nullable Object value) {
		return value != null ? value.toString() : null;
	}

	private String action() {
		return switch (agency) {
			case BORROWING -> switch (step) {
				case HOLD -> "Delete borrower hold";
				case ITEM -> "Delete virtual item";
				case BIB -> "Delete virtual bib";
			};
			case PICKUP -> switch (step) {
				case HOLD -> "Delete pickup hold";
				case ITEM -> "Delete pickup item";
				case BIB -> "Delete pickup bib";
			};
			case SUPPLYING -> switch (step) {
				case HOLD -> "Delete supplier hold";
				case ITEM -> "Delete supplier item";
				case BIB -> "Delete supplier bib";
			};
		};
	}

	private String outcomeWord() {
		return switch (outcome) {
			case SUCCEEDED -> "Success";
			case SKIPPED -> "Skipped";
			case FAILED -> "Failed";
		};
	}

	/**
	 * The record one delete is about, and the words for each thing that can happen to it.
	 */
	record Target(Agency agency, Step step, @Nullable String hostLmsCode, @Nullable String localId) {
		CleanupStep noRecord() {
			return skipped(Reason.NO_RECORD, "DCB has no %s at %s to delete".formatted(kind(), hostLmsCode));
		}

		CleanupStep statusUnknown() {
			return skipped(Reason.STATUS_UNKNOWN,
				"DCB did not know the status of %s at %s, so did not try to delete it".formatted(name(), hostLmsCode));
		}

		CleanupStep lastFoundMissing() {
			return skipped(Reason.LAST_FOUND_MISSING,
				"DCB last found %s missing at %s, so did not try to delete it".formatted(name(), hostLmsCode));
		}

		CleanupStep lastFoundCancelled() {
			return skipped(Reason.NOT_THERE,
				"DCB last found %s cancelled at %s, so did not try to delete it".formatted(name(), hostLmsCode));
		}

		CleanupStep notThere() {
			return skipped(Reason.NOT_THERE, "%s has no %s to delete".formatted(hostLmsCode, name()));
		}

		CleanupStep checkFailed(Throwable error) {
			return skipped(Reason.CHECK_FAILED,
				"DCB could not check whether %s exists at %s, so did not try to delete it. %s"
					.formatted(name(), hostLmsCode, whatWentWrong(error)));
		}

		CleanupStep noAnswer() {
			return skipped(Reason.NO_ANSWER, "%s did not report deleting %s".formatted(hostLmsCode, name()));
		}

		CleanupStep refused(Throwable error) {
			if (error instanceof RecordOnHoldRefusal) {
				return failed(Reason.ON_HOLD,
					"%s did not delete %s because a hold is still on it".formatted(hostLmsCode, name()));
			}

			return failed(Reason.REFUSED, "%s did not delete %s. %s".formatted(hostLmsCode, name(), whatWentWrong(error)));
		}

		CleanupStep deleted(String result) {
			return switch (result) {
				case "OK", "OK_DELETED" -> succeeded(Reason.DELETED, "Deleted %s at %s".formatted(name(), hostLmsCode));
				case "OK_CANCELLED" -> succeeded(Reason.CANCELLED,
					"Cancelled %s at %s, which would not delete it".formatted(name(), hostLmsCode));
				case "OK_CLOSED" -> succeeded(Reason.DELETED_AND_CLOSED,
					"Deleted %s at %s and closed its transaction".formatted(name(), hostLmsCode));
				case ALREADY_DELETED -> notThere();
				// An adapter answers "ERROR" when the library's system did not confirm the delete
				case "ERROR" -> failed(Reason.REFUSED,
					"%s answered that it did not delete %s".formatted(hostLmsCode, name()));
				// The transaction may still be active, and an active mod-dcb transaction ships the item again
				case "OK_NOT_RESOLVED" -> failed(Reason.REFUSED,
					"%s could neither close nor cancel %s, so it may still be active".formatted(hostLmsCode, name()));
				default -> succeeded(Reason.UNRECOGNISED_ANSWER,
					"Asked %s to delete %s; it answered \"%s\"".formatted(hostLmsCode, name(), result));
			};
		}

		private CleanupStep succeeded(Reason reason, String message) {
			return new CleanupStep(agency, step, Outcome.SUCCEEDED, reason, hostLmsCode, localId, message);
		}

		private CleanupStep skipped(Reason reason, String message) {
			return new CleanupStep(agency, step, Outcome.SKIPPED, reason, hostLmsCode, localId, message);
		}

		private CleanupStep failed(Reason reason, String message) {
			return new CleanupStep(agency, step, Outcome.FAILED, reason, hostLmsCode, localId, message);
		}

		/**
		 * DCB's own diagnosis, such as a Host LMS it has no client for, names nothing outside DCB and
		 * tells staff what to fix. Anything that came back from, or on the way to, a library's system
		 * is left in the audit instead.
		 */
		private static String whatWentWrong(Throwable error) {
			if (cameFromALibrarySystem(error) || error.getMessage() == null) {
				return ERROR_IN_AUDIT;
			}

			final var message = error.getMessage();

			return message.endsWith(".") ? message : message + ".";
		}

		private static boolean cameFromALibrarySystem(Throwable error) {
			// Bounded, so a cause chain that loops cannot hang the cleanup
			Throwable cause = error;

			for (int depth = 0; cause != null && depth < 20; depth++, cause = cause.getCause()) {
				// Problems are how DCB reports a library system's response; HTTP client and I/O
				// errors carry the system's address, and its error text when it sent one
				if (cause instanceof ThrowableProblem || cause instanceof HttpClientException
					|| cause instanceof IOException) {

					return true;
				}
			}

			return false;
		}

		private String kind() {
			return step.name().toLowerCase(Locale.ROOT);
		}

		private String name() {
			return localId != null
				? "%s %s".formatted(kind(), localId)
				: "the %s (DCB has no local id for it)".formatted(kind());
		}

	}
}
