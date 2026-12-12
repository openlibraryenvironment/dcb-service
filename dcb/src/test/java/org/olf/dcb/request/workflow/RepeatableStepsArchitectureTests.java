package org.olf.dcb.request.workflow;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.is;
import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;

import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

import org.junit.jupiter.api.Test;
import org.olf.dcb.test.DcbTest;

import jakarta.inject.Inject;

/**
 * Every step marked repeatable names a twice-run test for each library system it can run against, and
 * every named test exists. Adding a repeatable step without them fails here.
 */
@DcbTest
class RepeatableStepsArchitectureTests {
	// Each entry is a test showing that a second run, after a first whose answer never came, ends where one run does
	static final Map<String, List<String>> TWICE_RUN_TESTS = Map.of(
		"HandleSupplierInTransit", List.of(
			"org.olf.dcb.core.interaction.sierra.SierraHostLmsClientTests$SierraInTransitTwiceTests#shouldSetTheSameStatusTwiceAndAddNothing",
			"org.olf.dcb.core.interaction.polaris.PolarisHostLmsClientTests$PolarisLmsClientTests#shouldNotCheckInAgainAnItemAlreadyInTransit",
			"org.olf.dcb.core.interaction.folio.ConsortialFolioHostLmsClientTests$ConsortialFolioHostLmsClientInTransitTwiceTests#shouldTreatATransactionAlreadyOpenAsMarkedInTransit",
			"org.olf.dcb.core.interaction.alma.AlmaHostLmsClientUpdateItemStatusTests#shouldNotScanInAgainAnItemAlreadyInTransit",
			"org.olf.dcb.core.interaction.koha.KohaCirculationTests$KohaUpdateItemStatusTests#shouldAcknowledgeEveryStateWithoutCallingKoha"));

	@Inject
	private List<PatronRequestStateTransition> transitions;

	@Test
	void everyRepeatableStepHasItsTwiceRunTestsAndOnlyThose() {
		final var repeatable = transitions.stream()
			.filter(PatronRequestStateTransition::isRepeatable)
			.map(PatronRequestStateTransition::getName)
			.collect(Collectors.toSet());

		assertThat(repeatable, is(TWICE_RUN_TESTS.keySet()));
	}

	@Test
	void everyNamedTwiceRunTestExists() {
		TWICE_RUN_TESTS.values().stream().flatMap(List::stream).forEach(reference -> {
			final var parts = reference.split("#");

			assertDoesNotThrow(() -> Class.forName(parts[0]).getDeclaredMethod(parts[1], methodParameters(parts[0], parts[1])),
				reference);
		});
	}

	// A parameterised test takes arguments, so it is found by name alone
	private static Class<?>[] methodParameters(String className, String methodName) throws ClassNotFoundException {
		for (final var method : Class.forName(className).getDeclaredMethods()) {
			if (method.getName().equals(methodName)) {
				return method.getParameterTypes();
			}
		}

		return new Class<?>[0];
	}
}
