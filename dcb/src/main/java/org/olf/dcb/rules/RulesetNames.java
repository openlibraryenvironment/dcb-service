package org.olf.dcb.rules;

import io.micronaut.core.annotation.Nullable;

public final class RulesetNames {
	private RulesetNames() {
	}

	/**
	 * The rule set a Host LMS names, or null where it names none. Blank counts as none: the admin UI
	 * stores "" when the field is cleared, and {@link ObjectRulesService#findByName} rejects "", which
	 * fails every record of that Host LMS's harvest.
	 */
	@Nullable
	public static String named(@Nullable String configured) {
		if (configured == null) {
			return null;
		}

		final var trimmed = configured.strip();

		return trimmed.isEmpty() ? null : trimmed;
	}
}
