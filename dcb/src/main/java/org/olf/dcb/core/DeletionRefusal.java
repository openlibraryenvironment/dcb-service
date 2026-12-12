package org.olf.dcb.core;

import java.util.List;
import java.util.Optional;

/**
 * The text staff see when a delete is refused: what still uses the record, and how many of each.
 * Counts only, so the text names no patron, barcode or record contents.
 */
final class DeletionRefusal {
	private DeletionRefusal() {
	}

	record Blocker(long count, String singular, String plural) {
		private String describe() {
			return count + " " + (count == 1 ? singular : plural);
		}
	}

	/** @return empty when every count is zero */
	static Optional<String> of(String opening, List<Blocker> blockers) {
		final var present = blockers.stream()
			.filter(blocker -> blocker.count() > 0)
			.map(Blocker::describe)
			.toList();

		return present.isEmpty()
			? Optional.empty()
			: Optional.of(opening + String.join("; ", present) + ". Nothing was changed.");
	}
}
