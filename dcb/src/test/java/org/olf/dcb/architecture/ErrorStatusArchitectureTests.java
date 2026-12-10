package org.olf.dcb.architecture;

import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.codeUnits;
import static org.hamcrest.MatcherAssert.assertThat;

import java.util.Set;
import java.util.stream.Collectors;

import org.junit.jupiter.api.Test;
import org.olf.dcb.core.model.PatronRequest;
import org.olf.dcb.core.model.PatronRequest.Status;

import com.tngtech.archunit.core.domain.JavaCodeUnit;
import com.tngtech.archunit.core.domain.JavaFieldAccess;
import com.tngtech.archunit.core.importer.ClassFileImporter;
import com.tngtech.archunit.core.importer.ImportOption;
import com.tngtech.archunit.lang.ArchCondition;
import com.tngtech.archunit.lang.ConditionEvents;
import com.tngtech.archunit.lang.SimpleConditionEvent;

/**
 * A request goes into ERROR only through {@link PatronRequest#moveIntoError()}, so that one method is
 * where anything recorded about a failure is kept. A call that sets a request's status on the same
 * line as it reads {@code Status.ERROR} fails here.
 */
class ErrorStatusArchitectureTests {
	private static final Set<String> STATUS_OWNERS = Set.of(PatronRequest.class.getName(),
		PatronRequest.PatronRequestBuilder.class.getName());

	private static final Set<String> STATUS_SETTERS = Set.of("setStatus", "status");

	@Test
	void onlyPatronRequestSetsARequestsStatusToError() {
		final var classes = new ClassFileImporter()
			.withImportOption(ImportOption.Predefined.DO_NOT_INCLUDE_TESTS)
			.importPackages("org.olf.dcb");

		// ArchUnit skips a class file newer than it can read with only a log warning
		assertThat("ArchUnit did not import PatronRequestWorkflowService",
			classes.contain("org.olf.dcb.request.workflow.PatronRequestWorkflowService"));

		codeUnits().that().areDeclaredInClassesThat().doNotBelongToAnyOf(PatronRequest.class)
			.should(notSetAStatusToError())
			.check(classes);
	}

	private static ArchCondition<JavaCodeUnit> notSetAStatusToError() {
		return new ArchCondition<>("not set a patron request's status to ERROR other than by moveIntoError()") {
			@Override
			public void check(JavaCodeUnit unit, ConditionEvents events) {
				final var linesReadingError = unit.getFieldAccesses().stream()
					.filter(access -> access.getTarget().getOwner().isEquivalentTo(Status.class)
						&& access.getTarget().getName().equals(Status.ERROR.name()))
					.map(JavaFieldAccess::getLineNumber)
					.collect(Collectors.toSet());

				unit.getMethodCallsFromSelf().stream()
					.filter(call -> STATUS_OWNERS.contains(call.getTarget().getOwner().getName())
						&& STATUS_SETTERS.contains(call.getTarget().getName())
						&& linesReadingError.contains(call.getLineNumber()))
					.forEach(call -> events.add(SimpleConditionEvent.violated(unit,
						call.getDescription() + " sets a request's status to ERROR: use PatronRequest.moveIntoError()")));
			}
		};
	}
}
