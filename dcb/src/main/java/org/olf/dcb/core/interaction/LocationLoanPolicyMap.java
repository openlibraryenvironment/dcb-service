package org.olf.dcb.core.interaction;

import static org.olf.dcb.core.model.DerivedLoanPolicy.UNKNOWN;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.UnaryOperator;

import org.olf.dcb.core.interaction.ConfigurationReport.Check;
import org.olf.dcb.core.interaction.ConfigurationReport.CheckResult;
import org.olf.dcb.core.model.DerivedLoanPolicy;

import io.micronaut.core.annotation.Nullable;

/**
 * A Host LMS setting that maps each of the system's location codes to the {@link DerivedLoanPolicy}
 * its copies lend under. One check of a stored or submitted value, for every adapter that has
 * such a setting: saving refuses what it finds, and the configuration report lists it.
 * <p>
 * {@code matchingKey} is how the adapter compares a configured code with an item's, so that two
 * codes it would treat as one location are reported rather than one silently winning.
 */
public final class LocationLoanPolicyMap {
	/** UNKNOWN is what DCB derives when it cannot tell, so it is not a policy anyone can choose. */
	public static final List<DerivedLoanPolicy> ALLOWED = Arrays.stream(DerivedLoanPolicy.values())
		.filter(policy -> policy != UNKNOWN)
		.toList();

	private LocationLoanPolicyMap() { }

	public static Optional<DerivedLoanPolicy> allowedPolicy(@Nullable Object configuredValue) {
		return ALLOWED.stream()
			.filter(policy -> policy.name().equals(configuredValue))
			.findFirst();
	}

	/** Why the setting cannot be applied as stored; empty when it is absent or every entry can be. */
	public static Optional<String> problem(String settingName, @Nullable Object setting,
		UnaryOperator<String> matchingKey) {

		return findProblem(settingName, setting, matchingKey).map(Problem::detail);
	}

	public static Check check(String settingName, @Nullable Object setting,
		UnaryOperator<String> matchingKey) {

		if (setting == null) {
			return new Check(settingName, null, CheckResult.NOT_CONFIGURED,
				"No value set in DCB: every location's copies lend under GENERAL");
		}

		return findProblem(settingName, setting, matchingKey)
			.map(problem -> new Check(settingName, problem.configuredValue(), CheckResult.MISSING, problem.detail()))
			.orElseGet(() -> new Check(settingName, ((Map<?, ?>) setting).size() + " locations",
				CheckResult.PRESENT, null));
	}

	private record Problem(String configuredValue, String detail) { }

	private static Optional<Problem> findProblem(String settingName, @Nullable Object setting,
		UnaryOperator<String> matchingKey) {

		if (setting == null) {
			return Optional.empty();
		}

		if (!(setting instanceof Map<?, ?> map)) {
			return Optional.of(new Problem(String.valueOf(setting),
				"'%s' must be an object mapping location codes to loan policies.".formatted(settingName)));
		}

		final var invalid = invalidEntries(map, matchingKey);

		return invalid.isEmpty()
			? Optional.empty()
			: Optional.of(new Problem(String.join(", ", invalid),
				"'%s' has entries that are not a location code and a loan policy: %s. Allowed values: %s"
					.formatted(settingName, invalid, ALLOWED)));
	}

	private static List<String> invalidEntries(Map<?, ?> map, UnaryOperator<String> matchingKey) {
		final var firstCodeForLocation = new HashMap<String, String>();
		final var invalid = new ArrayList<String>();

		map.forEach((location, policy) -> {
			if (!(location instanceof String code) || code.isBlank() || allowedPolicy(policy).isEmpty()) {
				invalid.add(location + "=" + policy);
				return;
			}

			final var earlier = firstCodeForLocation.putIfAbsent(matchingKey.apply(code), code);
			if (earlier != null) {
				invalid.add(code + "=" + policy + " (the same location as '" + earlier + "')");
			}
		});

		return invalid;
	}
}
