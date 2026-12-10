package org.olf.dcb.core.audit;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.empty;
import static org.hamcrest.Matchers.hasSize;
import static org.hamcrest.Matchers.is;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.regex.Pattern;

import org.junit.jupiter.api.Test;
import org.olf.dcb.core.audit.DataChangeUndoService.Refusal;

/**
 * Every refusal data_change_undo_apply raises reaches DCB Admin as a code of its own, not the
 * catch-all: a new refusal in the function without a pattern in the service fails here.
 */
class DataChangeUndoRefusalCodesTests {
	private static final String FUNCTION = "db/migration/V9_4_003__data_change_log_actor_and_coverage.sql";
	private static final Pattern RAISED = Pattern.compile("raise exception 'undo refused: ([^']+)'");

	@Test
	void everyRefusalTheFunctionRaisesHasACode() throws IOException {
		final var raised = RAISED.matcher(function()).results()
			.map(match -> match.group(1).replace("%", "first name"))
			.toList();

		assertThat(raised, hasSize(15));
		assertThat(raised.stream().filter(reason -> DataChangeUndoService.refusalFor(reason) == Refusal.NOT_POSSIBLE).toList(),
			is(empty()));
	}

	@Test
	void theFunctionsRefusalsAreTold() {
		assertThat(DataChangeUndoService.refusalFor("the first name has changed since"), is(Refusal.FIELD_CHANGED));
		assertThat(DataChangeUndoService.refusalFor("the record has changed since"), is(Refusal.RECORD_CHANGED));
		assertThat(DataChangeUndoService.refusalFor("its library no longer exists"), is(Refusal.LIBRARY_DELETED));
		assertThat(DataChangeUndoService.refusalFor("its library system no longer exists"), is(Refusal.HOST_LMS_DELETED));
		assertThat(DataChangeUndoService.refusalFor("location no longer exists"), is(Refusal.TYPE_NOT_UNDOABLE));
		assertThat(DataChangeUndoService.refusalFor("something new"), is(Refusal.NOT_POSSIBLE));
	}

	private static String function() throws IOException {
		try (InputStream sql = DataChangeUndoRefusalCodesTests.class.getClassLoader().getResourceAsStream(FUNCTION)) {
			return new String(sql.readAllBytes(), StandardCharsets.UTF_8);
		}
	}
}
