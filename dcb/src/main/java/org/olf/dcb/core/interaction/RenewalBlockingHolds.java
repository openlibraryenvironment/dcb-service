package org.olf.dcb.core.interaction;

import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.Set;
import java.util.stream.Collectors;

import io.micronaut.core.annotation.Nullable;

/**
 * The lending library's setting for which of its holds stop a consortial borrower renewing its copy:
 * item (the default), the holds on that copy; title, which adds every title-level hold; title-unfilled,
 * which adds only the title-level holds the library's free copies on the shelf cannot fill; or
 * title-per-copy, which adds only the title-level holds beyond {@link #PER_COPY_KEY} for each copy the
 * library has. Read by the Sierra and Polaris adapters.
 */
public final class RenewalBlockingHolds {
	public static final String KEY = "renewal-blocking-holds";
	public static final String ITEM = "item";
	public static final String TITLE = "title";
	public static final String TITLE_UNFILLED = "title-unfilled";
	public static final String TITLE_PER_COPY = "title-per-copy";
	public static final List<String> VALUES = List.of(ITEM, TITLE, TITLE_UNFILLED, TITLE_PER_COPY);

	/** How many title holds each copy takes before the next one blocks a renewal; only with title-per-copy. */
	public static final String PER_COPY_KEY = "renewal-blocking-title-holds-per-copy";
	public static final int MIN_PER_COPY = 1;
	public static final int MAX_PER_COPY = 20;

	/**
	 * With title-per-copy, the statuses of the copies that count: Sierra item status codes, Polaris status
	 * names. When set, it replaces the adapter's own list.
	 */
	public static final String COPY_STATUSES_KEY = "renewal-blocking-copy-statuses";
	public static final int MAX_COPY_STATUSES = 50;
	public static final int MAX_COPY_STATUS_LENGTH = 40;

	private RenewalBlockingHolds() { }

	/** The configured holds per copy, when it is a whole number in range; empty otherwise. */
	public static OptionalInt titleHoldsPerCopy(@Nullable Map<String, Object> config) {
		return titleHoldsPerCopyFrom(config == null ? null : config.get(PER_COPY_KEY));
	}

	public static OptionalInt titleHoldsPerCopyFrom(@Nullable Object value) {
		final Integer perCopy = switch (value) {
			case Integer number -> number;
			case String text when isSmallWholeNumber(text.strip()) -> Integer.valueOf(text.strip());
			case null, default -> null;
		};

		return perCopy != null && perCopy >= MIN_PER_COPY && perCopy <= MAX_PER_COPY
			? OptionalInt.of(perCopy)
			: OptionalInt.empty();
	}

	/**
	 * The statuses configured under {@link #COPY_STATUSES_KEY}, or {@code defaults} when there are none; empty
	 * when the value is not a list {@link #isCopyStatusList} accepts.
	 */
	public static Optional<Set<String>> copyStatusesFrom(@Nullable Object value, Set<String> defaults) {
		if (value == null) {
			return Optional.of(defaults);
		}

		return isCopyStatusList(value)
			? Optional.of(((List<?>) value).stream()
				.map(status -> ((String) status).strip())
				.collect(Collectors.toUnmodifiableSet()))
			: Optional.empty();
	}

	/** 1 to 50 different statuses, each a non-blank string of at most 40 characters. */
	public static boolean isCopyStatusList(@Nullable Object value) {
		if (!(value instanceof List<?> statuses) || statuses.isEmpty() || statuses.size() > MAX_COPY_STATUSES) {
			return false;
		}

		final var seen = new HashSet<String>();

		for (final Object status : statuses) {
			if (!(status instanceof String text) || text.isBlank() || text.strip().length() > MAX_COPY_STATUS_LENGTH
				|| !seen.add(text.strip())) {

				return false;
			}
		}

		return true;
	}

	private static boolean isSmallWholeNumber(String text) {
		return !text.isEmpty() && text.length() <= 3 && text.chars().allMatch(Character::isDigit);
	}
}
