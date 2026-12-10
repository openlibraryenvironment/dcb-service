package org.olf.dcb.core.interaction.sierra;

import static io.micronaut.http.HttpResponse.notFound;
import static io.micronaut.http.HttpResponse.ok;
import static io.micronaut.http.HttpResponse.serverError;
import static io.micronaut.http.HttpResponse.status;
import static io.micronaut.http.HttpStatus.FORBIDDEN;
import static org.hamcrest.CoreMatchers.is;
import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.contains;
import static org.hamcrest.Matchers.empty;

import java.util.List;
import java.util.Map;
import java.util.Optional;

import org.junit.jupiter.api.Test;

import io.micronaut.http.client.exceptions.HttpClientResponseException;
import services.k_int.interaction.sierra.SierraError;

class SierraResponseErrorMatcherTests {
	private final SierraResponseErrorMatcher errorMatcher = new SierraResponseErrorMatcher();

	@Test
	void shouldNotBeNoRecordsWhenExceptionIsNotHttpClientResponseException() {
		assertThat(errorMatcher.isNoRecordsError(new RuntimeException()), is(false));
	}

	@Test
	void shouldNotBeNoRecordsFoundWhenStatusCodeIsAnythingExceptNotFound() {
		final var exception = new HttpClientResponseException("", ok());

		assertThat(errorMatcher.isNoRecordsError(exception), is(false));
	}

	@Test
	void shouldNotBeNoRecordsFoundWhenBodyIsNotSierraError() {
		final var exception = new HttpClientResponseException("",
			notFound("Some message"));

		assertThat(errorMatcher.isNoRecordsError(exception), is(false));
	}

	@Test
	void shouldNotBeNoRecordsFoundWhenCodeIsAnythingExcept107() {
		final var exception = new HttpClientResponseException("",
			notFound(createSierraError(345)));

		assertThat(errorMatcher.isNoRecordsError(exception), is(false));
	}

	@Test
	void shouldBeNoRecordsFoundWhenCodeIs107() {
		final var exception = new HttpClientResponseException("",
			notFound().body(createSierraError(107)));

		assertThat(errorMatcher.isNoRecordsError(exception), is(true));
	}

	// XCirc reports 132 / specificCode 2 for both of the conditions below. Only the
	// description tells them apart, so these two cases must stay mutually exclusive.

	@Test
	void shouldBePatronRecordProblemWhenXCircDescribesTheLibraryRecord() {
		final var exception = new HttpClientResponseException("",
			serverError().body(createXCircError(
				"XCirc error : There is a problem with your library record.  Please see a librarian.")));

		assertThat(errorMatcher.isPatronRecordProblem(exception), is(true));
		assertThat(errorMatcher.isRecordNotAvailable(exception), is(false));
	}

	@Test
	void shouldBeRecordNotAvailableWhenXCircDescribesTheRecord() {
		final var exception = new HttpClientResponseException("",
			serverError().body(createXCircError("This record is not available")));

		assertThat(errorMatcher.isRecordNotAvailable(exception), is(true));
		assertThat(errorMatcher.isPatronRecordProblem(exception), is(false));
	}

	@Test
	void shouldFallBackToRecordNotAvailableWhenXCircDescriptionIsUnrecognised() {
		final var exception = new HttpClientResponseException("",
			serverError().body(createXCircError("Bib record cannot be loaded")));

		assertThat(errorMatcher.isRecordNotAvailable(exception), is(true));
		assertThat(errorMatcher.isPatronRecordProblem(exception), is(false));
	}

	@Test
	void shouldFallBackToRecordNotAvailableWhenXCircGivesNoDescription() {
		final var exception = new HttpClientResponseException("",
			serverError().body(createXCircError(null)));

		assertThat(errorMatcher.isRecordNotAvailable(exception), is(true));
		assertThat(errorMatcher.isPatronRecordProblem(exception), is(false));
	}

	@Test
	void shouldNotBePatronRecordProblemWhenCodeIsAnythingExcept132() {
		final var exception = new HttpClientResponseException("",
			serverError().body(new SierraError("", 109, 2,
				"Internal server error", "There is a problem with your library record")));

		assertThat(errorMatcher.isPatronRecordProblem(exception), is(false));
	}

	@Test
	void aRenewalDeniedByWebPacIsRefused() {
		assertThat(errorMatcher.isRenewalRefused(webPacDenial("  RENEW NOT ALLOWED")), is(true));
		assertThat(errorMatcher.isRenewalRefused(webPacDenial("  ON HOLD")), is(true));
	}

	@Test
	void aRenewalTooSoonToRenewIsNotRefused() {
		assertThat(errorMatcher.isRenewalRefused(webPacDenial("  TOO SOON TO RENEW")), is(false));
	}

	@Test
	void aRenewalDeniedByXCircIsRefused() {
		assertThat(errorMatcher.isRenewalRefused(new HttpClientResponseException("",
			serverError().body(createXCircError("This record is not available")))), is(true));
	}

	@Test
	void aRateLimitedRenewalIsNotRefused() {
		assertThat(errorMatcher.isRenewalRefused(new HttpClientResponseException("",
			serverError().body(new SierraError("", 138, 0, "Rate limit exceeded", "Rate limit exceeded for endpoint")))),
			is(false));
	}

	@Test
	void aTooSoonWordingTheLibraryAddedIsNotARefusal() {
		final var matcher = matcherFor(Map.of("too-soon-to-renew", List.of("Wait Before Renewing")));

		assertThat(matcher.isRenewalRefused(webPacDenial("  PLEASE WAIT BEFORE RENEWING")), is(false));
		assertThat(errorMatcher.isRenewalRefused(webPacDenial("  PLEASE WAIT BEFORE RENEWING")), is(true));
	}

	@Test
	void theBuiltInTooSoonWordingStillHoldsWhenALibraryAddsItsOwn() {
		final var matcher = matcherFor(Map.of("too-soon-to-renew", List.of("wait before renewing")));

		assertThat(matcher.isRenewalRefused(webPacDenial("  TOO SOON TO RENEW")), is(false));
	}

	@Test
	void aPatronRecordWordingTheLibraryAddedIsAPatronRecordProblem() {
		final var matcher = matcherFor(Map.of("patron-record-problem", List.of("see the circulation desk about your card")));
		final var exception = new HttpClientResponseException("",
			serverError().body(createXCircError("XCirc error : Please see the circulation desk about your card.")));

		assertThat(matcher.isPatronRecordProblem(exception), is(true));
		assertThat(matcher.isRecordNotAvailable(exception), is(false));
		assertThat(errorMatcher.isPatronRecordProblem(exception), is(false));
	}

	@Test
	void aRefusalInWordingNotSeenBeforeIsStillRefusedAndReportedAsUnrecognised() {
		final var denial = webPacDenial("  RENEWAL REFUSED BY LOCAL POLICY");

		assertThat(errorMatcher.isRenewalRefused(denial), is(true));
		assertThat(errorMatcher.unrecognisedRenewalRefusal(denial), is(Optional.of("  RENEWAL REFUSED BY LOCAL POLICY")));
	}

	@Test
	void refusalsInWordingSeenBeforeAreNotReportedAsUnrecognised() {
		for (String seen : List.of("  RENEW NOT ALLOWED", "  ON HOLD", "You cannot renew items because:  You have overdue items")) {
			assertThat(seen, errorMatcher.unrecognisedRenewalRefusal(webPacDenial(seen)), is(Optional.empty()));
		}
	}

	@Test
	void onlyAWebPacRefusalIsReportedAsUnrecognised() {
		assertThat(errorMatcher.unrecognisedRenewalRefusal(webPacDenial("  TOO SOON TO RENEW")), is(Optional.empty()));
		assertThat(errorMatcher.unrecognisedRenewalRefusal(new HttpClientResponseException("",
			serverError().body(createXCircError("This record is not available")))), is(Optional.empty()));
	}

	@Test
	void aMalformedSettingLeavesTheBuiltInPhrases() {
		final var messages = SierraRecognisedMessages.from(Map.of("recognised-messages",
			Map.of("too-soon-to-renew", "not a list", "patron-record-problem", List.of(" ", 7))));

		assertThat(messages.tooSoonToRenew(), contains("too soon to renew"));
		assertThat(messages.patronRecordProblem(), contains("problem with your library record"));
		assertThat(SierraRecognisedMessages.problems(Map.of("too-soon-to-renew", List.of("a"))), is(empty()));
	}

	private static SierraResponseErrorMatcher matcherFor(Map<String, Object> recognisedMessages) {
		return new SierraResponseErrorMatcher(SierraRecognisedMessages.from(
			Map.of(SierraRecognisedMessages.SETTING, recognisedMessages)));
	}

	private static HttpClientResponseException webPacDenial(String description) {
		return new HttpClientResponseException("",
			status(FORBIDDEN).body(new SierraError("", 134, 0, "WebPAC Error", description)));
	}

	private static SierraError createSierraError(int code) {
		return new SierraError("", code, 0, "", "");
	}

	private static SierraError createXCircError(String description) {
		return new SierraError("", 132, 2, "XCirc error", description);
	}
}
