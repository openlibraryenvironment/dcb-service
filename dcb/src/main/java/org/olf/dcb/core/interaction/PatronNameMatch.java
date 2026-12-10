package org.olf.dcb.core.interaction;

import java.util.List;
import java.util.Locale;
import java.util.Objects;

import io.micrometer.core.instrument.MeterRegistry;
import jakarta.inject.Singleton;

/**
 * Whether the name a patron signs in with matches a name on record. A name with fewer than two
 * letters never does. Under {@link Mode#PREFIX} it must start a name on record; under
 * {@link Mode#WHOLE_SURNAME}, the default, it must be the whole surname. Every accepted name is counted
 * by whether it was the whole surname, so a consortium that sets {@code PREFIX} can see what the
 * default would refuse.
 */
@Singleton
public class PatronNameMatch {
	public enum Mode { PREFIX, WHOLE_SURNAME }

	static final String METRIC = "dcb.patron.auth.name_match";
	private static final int MIN_LETTERS = 2;

	private final PatronNameMatchConfig config;
	private final MeterRegistry meterRegistry;

	public PatronNameMatch(PatronNameMatchConfig config, MeterRegistry meterRegistry) {
		this.config = config;
		this.meterRegistry = meterRegistry;
	}

	public static boolean hasEnoughLetters(String name) {
		return name != null && name.codePoints().filter(Character::isLetter).count() >= MIN_LETTERS;
	}

	/**
	 * @param namesOnRecord the names a prefix may start
	 * @param surnamesOnRecord names whose surname is the part before the first comma, or the whole
	 * name when it has none: a library system that keeps the surname in its own field passes that
	 */
	public boolean accepts(String typed, List<String> namesOnRecord, List<String> surnamesOnRecord) {
		if (!hasEnoughLetters(typed) || namesOnRecord == null || surnamesOnRecord == null) {
			return false;
		}

		final var names = namesOnRecord.stream().filter(Objects::nonNull).toList();
		final var typedSurname = surname(typed);
		final var whole = surnamesOnRecord.stream()
			.filter(Objects::nonNull)
			.anyMatch(name -> surname(name).equals(typedSurname));

		final var accepted = switch (config.getNameMatch()) {
			case WHOLE_SURNAME -> whole;
			case PREFIX -> names.stream().anyMatch(name -> name.toLowerCase().trim().startsWith(typed.toLowerCase().trim()));
		};

		if (accepted) {
			meterRegistry.counter(METRIC, "result", whole ? "whole" : "prefix_only").increment();
		}

		return accepted;
	}

	/** The part before the first comma, or the whole name when it has none: its letters only, lower-cased. */
	static String surname(String name) {
		final var comma = name.indexOf(',');
		final var surname = comma < 0 ? name : name.substring(0, comma);

		return surname.codePoints()
			.filter(Character::isLetter)
			.collect(StringBuilder::new, StringBuilder::appendCodePoint, StringBuilder::append)
			.toString()
			.toLowerCase(Locale.ROOT);
	}
}
