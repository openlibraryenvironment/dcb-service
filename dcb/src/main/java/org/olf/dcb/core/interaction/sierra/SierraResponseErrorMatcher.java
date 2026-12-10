package org.olf.dcb.core.interaction.sierra;

import io.micronaut.http.HttpResponse;
import io.micronaut.http.client.exceptions.HttpClientResponseException;
import services.k_int.interaction.sierra.SierraError;

import java.util.List;
import java.util.Optional;
import java.util.function.Predicate;

import static org.olf.dcb.core.interaction.HttpResponsePredicates.isClientResponseException;

class SierraResponseErrorMatcher {
	/**
	 * Error codes as defined in the Sierra API documentation.
	 * These codes correspond to specific error conditions described in the API documentation.
	 *
	 * @see <a href="https://techdocs.iii.com/sierraapi/Content/zAppendix/errorHandling.htm">Sierra API Error Handling</a>
	 */
	private static final int RECORD_NOT_FOUND = 107;
	private static final int REQUEST_DENIED_BY_XCIRC = 132;
	// How production Sierras refuse a renewal: 403, 134/0, "TOO SOON TO RENEW", "RENEW NOT ALLOWED", "ON HOLD"
	private static final int REQUEST_DENIED_BY_WEBPAC = 134;
	// The refusals seen from production Sierras (7 Dec 2026); other wording is still a refusal, and alarmed
	private static final List<String> KNOWN_RENEWAL_REFUSALS = List.of(
		"renew not allowed", "on hold", "you cannot renew items because");

	// 159 is "Record delete error"; only its description gives the reason
	private static final int RECORD_DELETE_ERROR = 159;
	private static final String RECORD_ON_HOLD = "because it is on hold";

	private final SierraRecognisedMessages messages;

	SierraResponseErrorMatcher() {
		this(SierraRecognisedMessages.BUILT_IN);
	}

	SierraResponseErrorMatcher(SierraRecognisedMessages messages) {
		this.messages = messages;
	}

	public boolean isNoRecordsError(Throwable throwable) {
		return isClientResponseException(throwable, this::isNoRecordsFoundError);
	}

	public boolean isPatronRecordProblem(Throwable throwable) {
		return isClientResponseException(throwable, this::isPatronRecordProblem);
	}

	public boolean isRecordNotAvailable(Throwable throwable) {
		return isClientResponseException(throwable, this::isRecordNotAvailable);
	}

	public boolean isRecordOnHold(Throwable throwable) {
		return isClientResponseException(throwable, this::isRecordOnHold);
	}

	public boolean isRenewalRefused(Throwable throwable) {
		return isClientResponseException(throwable, this::isRenewalRefused);
	}

	/**
	 * The description of a renewal refusal in wording DCB does not recognise: neither a "too soon"
	 * phrase nor a refusal seen before. It is still a refusal; this is so that a reworded message is
	 * noticed.
	 */
	public Optional<String> unrecognisedRenewalRefusal(Throwable throwable) {
		if (!isRenewalRefused(throwable) || !(throwable instanceof HttpClientResponseException exception)) {
			return Optional.empty();
		}

		return getErrorBody(exception.getResponse())
			.filter(error -> error.getCode() == REQUEST_DENIED_BY_WEBPAC)
			.filter(error -> !SierraRecognisedMessages.describedBy(error.getDescription(), KNOWN_RENEWAL_REFUSALS))
			.map(error -> String.valueOf(error.getDescription()));
	}

	private boolean isRenewalRefused(HttpResponse<?> response) {
		return test(response, error -> error.getCode() == REQUEST_DENIED_BY_XCIRC
			|| (error.getCode() == REQUEST_DENIED_BY_WEBPAC
				&& !SierraRecognisedMessages.describedBy(error.getDescription(), messages.tooSoonToRenew())));
	}

	private boolean isRecordOnHold(HttpResponse<?> response) {
		return test(response, error -> error.getCode() == RECORD_DELETE_ERROR && describes(error, RECORD_ON_HOLD));
	}

	private boolean isNoRecordsFoundError(HttpResponse<?> response) {
		return hasErrorCode(response, RECORD_NOT_FOUND);
	}

	/**
	 * 132 is a category ("Request denied by XCirc"), not a diagnosis, and specificCode
	 * does not narrow it - 132/2 is reported for "This record is not available", for
	 * "Bib record cannot be loaded" and for the patron record problem this finds. Sierra's
	 * description text is the only discriminator it gives us.
	 * <p>
	 * Matching on prose is brittle. It is still preferable to the alternative of
	 * reporting every XCirc denial as an item availability problem and attaching item
	 * diagnostics to faults that lie with the patron record. The phrases are
	 * {@link SierraRecognisedMessages#patronRecordProblem()}.
	 */
	private boolean isPatronRecordProblem(HttpResponse<?> response) {
		return test(response, error -> error.getCode() == REQUEST_DENIED_BY_XCIRC
			&& SierraRecognisedMessages.describedBy(error.getDescription(), messages.patronRecordProblem()));
	}

	// Any XCirc denial we cannot attribute to the patron record keeps the existing
	// treatment, so that unrecognised descriptions still surface item state.
	private boolean isRecordNotAvailable(HttpResponse<?> response) {
		return hasErrorCode(response, REQUEST_DENIED_BY_XCIRC)
			&& !isPatronRecordProblem(response);
	}

	private static boolean describes(SierraError error, String text) {
		final var description = error.getDescription();

		return description != null && description.toLowerCase().contains(text);
	}

	private boolean hasErrorCode(HttpResponse<?> response, int errorCode) {
		return test(response, error -> error.getCode() == errorCode);
	}

	private boolean test(HttpResponse<?> response, Predicate<SierraError> predicate) {
		return getErrorBody(response)
			.map(predicate::test)
			.orElse(false);
	}

	private Optional<SierraError> getErrorBody(HttpResponse<?> response) {
		return response.getBody(SierraError.class);
	}
}
