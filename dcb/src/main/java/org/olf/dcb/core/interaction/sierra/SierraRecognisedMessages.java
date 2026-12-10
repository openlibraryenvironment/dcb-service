package org.olf.dcb.core.interaction.sierra;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.stream.Stream;

/**
 * Phrases in Sierra's error descriptions that DCB acts on, where Sierra's codes do not tell the cases
 * apart. Each list is a built-in phrase plus any the Host LMS adds under {@value #SETTING}, because a
 * library can reword the messages its patrons see. A description matches when it contains a phrase,
 * ignoring case.
 */
public record SierraRecognisedMessages(List<String> tooSoonToRenew, List<String> patronRecordProblem) {
	public static final String SETTING = "recognised-messages";
	public static final String TOO_SOON_TO_RENEW = "too-soon-to-renew";
	public static final String PATRON_RECORD_PROBLEM = "patron-record-problem";
	public static final List<String> NAMES = List.of(TOO_SOON_TO_RENEW, PATRON_RECORD_PROBLEM);
	public static final int MAX_PHRASES = 10;
	public static final int MAX_PHRASE_LENGTH = 100;

	// A renewal refused as too soon is temporary: blocking renewal for the rest of the loan would refuse
	// what the lender later allows
	private static final String BUILT_IN_TOO_SOON_TO_RENEW = "too soon to renew";
	private static final String BUILT_IN_PATRON_RECORD_PROBLEM = "problem with your library record";

	public static final SierraRecognisedMessages BUILT_IN = new SierraRecognisedMessages(
		List.of(BUILT_IN_TOO_SOON_TO_RENEW), List.of(BUILT_IN_PATRON_RECORD_PROBLEM));

	// The save check refuses a malformed setting, so whatever of one is unreadable here is ignored
	public static SierraRecognisedMessages from(Map<String, Object> clientConfig) {
		if (clientConfig == null || !(clientConfig.get(SETTING) instanceof Map<?, ?> configured)) {
			return BUILT_IN;
		}

		return new SierraRecognisedMessages(
			withConfigured(BUILT_IN_TOO_SOON_TO_RENEW, configured.get(TOO_SOON_TO_RENEW)),
			withConfigured(BUILT_IN_PATRON_RECORD_PROBLEM, configured.get(PATRON_RECORD_PROBLEM)));
	}

	private static List<String> withConfigured(String builtIn, Object configured) {
		final var phrases = configured instanceof List<?> list ? list.stream() : Stream.empty();

		return Stream.concat(Stream.of(builtIn), phrases
				.filter(String.class::isInstance)
				.map(phrase -> ((String) phrase).strip().toLowerCase(Locale.ROOT))
				.filter(phrase -> !phrase.isEmpty()))
			.distinct()
			.toList();
	}

	public static boolean describedBy(String description, List<String> phrases) {
		if (description == null) {
			return false;
		}

		final var lowerCase = description.toLowerCase(Locale.ROOT);

		return phrases.stream().anyMatch(lowerCase::contains);
	}

	/**
	 * Why a value of {@value #SETTING} would be refused on save: an object whose keys are among
	 * {@link #NAMES}, each a list of at most {@value #MAX_PHRASES} phrases of at most
	 * {@value #MAX_PHRASE_LENGTH} characters, none blank. Empty when the value is acceptable.
	 */
	public static List<String> problems(Object value) {
		if (!(value instanceof Map<?, ?> configured)) {
			return List.of("must be an object whose keys are among " + NAMES);
		}

		final var problems = new ArrayList<String>();

		configured.forEach((name, phrases) -> {
			if (!NAMES.contains(name)) {
				problems.add("'%s' is not one of %s".formatted(name, NAMES));
			}
			else if (!(phrases instanceof List<?> list)) {
				problems.add("'%s' must be a list of phrases".formatted(name));
			}
			else if (list.size() > MAX_PHRASES) {
				problems.add("'%s' has %d phrases; at most %d are allowed".formatted(name, list.size(), MAX_PHRASES));
			}
			else if (!list.stream().allMatch(SierraRecognisedMessages::isPhrase)) {
				problems.add("'%s' must hold only phrases of 1 to %d characters, none blank"
					.formatted(name, MAX_PHRASE_LENGTH));
			}
		});

		return problems;
	}

	private static boolean isPhrase(Object phrase) {
		return phrase instanceof String text && !text.isBlank() && text.strip().length() <= MAX_PHRASE_LENGTH;
	}
}
