package org.olf.dcb.core.audit;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.empty;
import static org.hamcrest.Matchers.hasItems;
import static org.hamcrest.Matchers.is;

import java.util.List;
import java.util.stream.Stream;

import org.junit.jupiter.api.Test;
import org.olf.dcb.test.DcbTest;
import org.olf.dcb.test.TransactionSql;

import jakarta.inject.Inject;

/**
 * Every table that carries last_edited_by is audited on insert, update and delete, read from
 * the migrated database itself, so the next table to forget a trigger fails here.
 */
@DcbTest
class DataChangeLogCoverageTests {
	// pg_trigger.tgtype bits
	private static final int INSERT = 4;
	private static final int DELETE = 8;
	private static final int UPDATE = 16;

	@Inject
	TransactionSql sql;

	@Test
	void everyEditableTableIsAuditedOnInsertUpdateAndDelete() {
		final var editable = sql.column("""
			select table_name::text from information_schema.columns
			where table_schema = current_schema() and column_name = 'last_edited_by'
				and table_name <> 'data_change_log'
			order by table_name""", String.class);

		final var gaps = editable.stream()
			.flatMap(table -> Stream.of(INSERT, UPDATE, DELETE)
				.filter(event -> !audited(table, event))
				.map(event -> table + " " + name(event)))
			.toList();

		assertThat("found the tables at all", editable, hasItems("agency", "host_lms", "location"));
		assertThat("tables with an unaudited event", gaps, is(empty()));
	}

	private boolean audited(String table, int event) {
		final List<Long> triggers = sql.column("""
			select count(*) from pg_trigger t
			join pg_proc p on p.oid = t.tgfoid
			join pg_class c on c.oid = t.tgrelid
			where c.relname = $1 and p.proname = 'audit_trigger' and not t.tgisinternal
				and (t.tgtype::int & $2) <> 0""", Long.class, table, event);

		return triggers.get(0) > 0;
	}

	private static String name(int event) {
		return switch (event) {
			case INSERT -> "insert";
			case UPDATE -> "update";
			default -> "delete";
		};
	}
}
