package org.olf.dcb.request.failure;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.is;
import static org.olf.dcb.core.model.PatronRequest.Status.CONFIRMED;
import static org.olf.dcb.core.model.PatronRequest.Status.ERROR;

import java.io.IOException;
import java.io.InputStream;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Stream;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.MethodSource;
import org.olf.dcb.core.model.PatronRequest;
import org.olf.dcb.core.model.PatronRequest.Status;
import org.olf.dcb.core.model.PatronRequestAudit;
import org.olf.dcb.test.DcbTest;

import io.micronaut.serde.ObjectMapper;
import jakarta.inject.Inject;

@DcbTest
class FailureClassifierTests {
	private static final Instant FAILED = Instant.parse("2026-11-29T21:54:00Z");

	@Inject
	private FailureClassifier classifier;

	@Test
	void shouldTakeTheNewestMatchingEntryBeforeTheRequestError() {
		final var request = requestInError("Unexpected response from: POST /iii/sierra-api/v6/patrons/1/holds/requests");

		final var older = entry(CONFIRMED, ERROR, FAILED.minusSeconds(60), "Read Timeout", Map.of("errorMessage", "Read Timeout"));
		final var newer = entry(CONFIRMED, ERROR, FAILED, "Unexpected response",
			Map.of("detail", "Patron has exceeded the holds limit on this material type."));

		final var result = classifier.classify(request, List.of(older, newer));

		assertThat(result.cause().key(), is("patron-exceeded-hold-limit-for-material-type"));
		assertThat(result.code(), is(FailureCode.LIBRARY_LIMIT_REACHED));
		assertThat(result.failedAt(), is(FAILED));
	}

	@Test
	void shouldIgnoreEntriesWrittenAfterTheRequestWasInError() {
		final var request = requestInError("Something unrecognised");

		final var afterError = entry(ERROR, ERROR, FAILED.plusSeconds(60), "Read Timeout", Map.of("errorMessage", "Read Timeout"));
		final var failure = entry(CONFIRMED, ERROR, FAILED, "Something unrecognised", Map.of());

		final var result = classifier.classify(request, List.of(afterError, failure));

		assertThat(result.isClassified(), is(false));
		assertThat(result.code(), is(FailureCode.OTHER));
	}

	@Test
	void shouldFallBackToTheRequestErrorMessage() {
		final var request = requestInError(
			"Polaris refused the hold: the patron has reached its request limit for this material type, or its patron type may not request it");

		final var result = classifier.classify(request, List.of(entry(CONFIRMED, ERROR, FAILED, "x", Map.of())));

		assertThat(result.cause().key(), is("polaris-request-limit"));
		assertThat(result.code(), is(FailureCode.LIBRARY_LIMIT_REACHED));
	}

	@Test
	void shouldReadIntoAResponseBodyHeldAsJsonText() {
		final var request = requestInError("Unexpected response");

		final var body = "{\"errors\":[{\"message\":\"This requester already has an open request for this item\"}]}";

		final var result = classifier.classify(request,
			List.of(entry(CONFIRMED, ERROR, FAILED, "Unexpected response", Map.of("responseBody", body))));

		assertThat(result.cause().key(), is("already-has-request-for-item"));
	}

	@Test
	void shouldRecogniseAFolioInternalServerErrorWhoeverHostsTheFolio() {
		final var request = requestInError("Unexpected response");

		final var body = """
			HTTP 500 Internal Server Error.
			If the issue persists, please report it to your FOLIO hosting provider.
			""";

		final var result = classifier.classify(request,
			List.of(entry(CONFIRMED, ERROR, FAILED, "Unexpected response", Map.of("responseBody", body))));

		assertThat(result.cause().key(), is("folio-internal-server-error"));
		assertThat(result.code(), is(FailureCode.LIBRARY_SYSTEM_UNAVAILABLE));
	}

	// Koha's reason for refusing a hold, as the workflow writes it into the audit of the request's move to Error
	@ParameterizedTest(name = "{0}")
	@CsvSource({
		"hold_limit, koha-hold-limit-reached, LIBRARY_LIMIT_REACHED",
		"tooManyReserves, koha-circulation-rules-refuse-the-hold, OTHER",
		"notReservable, koha-circulation-rules-refuse-the-hold, OTHER",
		"noReservesAllowed, koha-circulation-rules-refuse-the-hold, OTHER",
		"cannotReserveFromOtherBranches, koha-circulation-rules-refuse-the-hold, OTHER",
		"ageRestricted, koha-circulation-rules-refuse-the-hold, OTHER",
		"pickupNotInHoldGroup, koha-circulation-rules-refuse-the-hold, OTHER",
		"branchNotInHoldGroup, koha-circulation-rules-refuse-the-hold, OTHER",
		"libraryNotPickupLocation, koha-circulation-rules-refuse-the-hold, OTHER",
		"debt_limit, koha-patron-blocked, OTHER",
		"expired, koha-patron-blocked, OTHER",
		"restricted, koha-patron-blocked, OTHER",
		"card_lost, koha-patron-blocked, OTHER",
		"bad_address, koha-patron-blocked, OTHER",
		"itemAlreadyOnHold, koha-patron-already-holds-or-has-the-item, OTHER",
		"alreadypossession, koha-patron-already-holds-or-has-the-item, OTHER"
	})
	void shouldRecogniseEachReasonKohaGivesForRefusingAHold(String reason, String key, FailureCode code) {
		final var request = requestInError("Koha refused the hold");

		final var result = classifier.classify(request, List.of(entry(CONFIRMED, ERROR, FAILED, "Koha refused the hold",
			Map.of("reason", reason, "hostLmsCode", "westbrook-koha"))));

		assertThat(result.cause().key(), is(key));
		assertThat(result.code(), is(code));
	}

	@Test
	void shouldNotClassifyARequestThatIsNotInError() {
		final var request = PatronRequest.builder().id(UUID.randomUUID()).status(CONFIRMED).build();

		assertThat(classifier.classify(request).blockOptional().isPresent(), is(false));
	}

	// Every rule in the resource, from an entry built from its own first atom
	@ParameterizedTest(name = "{0}")
	@MethodSource("everyRule")
	void shouldMatchEachRuleFromItsOwnPattern(String key, String source, List<String> path, String op, String value) {
		final var text = "like".equals(op) ? value.replace("%", "sample").replace("_", "x") : value;

		final var request = requestInError("Not matched by anything here");

		final List<PatronRequestAudit> entries = new ArrayList<>();

		if ("audit".equals(source)) {
			entries.add(auditAt(path, text));
		} else {
			request.setErrorMessage(text);
		}

		assertThat(classifier.classify(request, entries).cause().key(), is(key));
	}

	static Stream<Arguments> everyRule() throws IOException {
		final var mapper = ObjectMapper.getDefault();

		try (InputStream stream = FailureClassifierTests.class.getResourceAsStream("/failure/failure-causes.json")) {
			final var rules = mapper.readValue(stream, FailureRules.RuleSet.class);

			return Stream.concat(
				rules.audit().stream().map(rule -> arguments(rule, "audit")),
				rules.request().stream().map(rule -> arguments(rule, "request")));
		}
	}

	private static Arguments arguments(FailureRules.Rule rule, String source) {
		final var atom = rule.any().getFirst();
		return Arguments.of(rule.key(), source, atom.path(), atom.op(), atom.value());
	}

	@SuppressWarnings("unchecked")
	private static PatronRequestAudit auditAt(List<String> path, String text) {
		if ("briefDescription".equals(path.getFirst())) {
			return entry(CONFIRMED, ERROR, FAILED, text, Map.of());
		}

		// Builds auditData down the path; a numeric step is a list index
		final Map<String, Object> auditData = new HashMap<>();
		Object container = auditData;

		final var steps = path.subList(1, path.size());

		for (int i = 0; i < steps.size(); i++) {
			final var step = steps.get(i);
			final var last = i == steps.size() - 1;
			final var nextIsIndex = !last && steps.get(i + 1).chars().allMatch(Character::isDigit);
			final Object child = last ? text : nextIsIndex ? new ArrayList<Object>() : new HashMap<String, Object>();

			if (container instanceof Map<?, ?> map) {
				((Map<String, Object>) map).put(step, child);
			} else {
				((List<Object>) container).add(child);
			}

			container = child;
		}

		return entry(CONFIRMED, ERROR, FAILED, "Unexpected response", auditData);
	}

	private static PatronRequest requestInError(String errorMessage) {
		return PatronRequest.builder()
			.id(UUID.randomUUID())
			.status(ERROR)
			.errorMessage(errorMessage)
			.build();
	}

	private static PatronRequestAudit entry(Status from, Status to, Instant at, String description,
		Map<String, Object> auditData) {

		return PatronRequestAudit.builder()
			.id(UUID.randomUUID())
			.fromStatus(from)
			.toStatus(to)
			.auditDate(at)
			.briefDescription(description)
			.auditData(auditData)
			.build();
	}
}
