package org.olf.dcb.core.audit;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;

import io.micronaut.data.r2dbc.operations.R2dbcOperations;
import io.r2dbc.spi.Connection;
import io.r2dbc.spi.R2dbcException;
import jakarta.inject.Singleton;
import lombok.extern.slf4j.Slf4j;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

/**
 * Undoes one action recorded in the data change log: every entry its operation wrote, newest
 * first, in one transaction that is itself recorded. Offered only for the record types below,
 * whose whole effect is the row: nothing outside the database changes with them, so restoring
 * the row restores the state.
 * <p>
 * Never offered for library systems (their credentials are masked in the log), library user
 * accounts (they live at the identity provider), roles, or an agency's participation, which
 * changes live request routing.
 */
@Slf4j
@Singleton
public class DataChangeUndoService {
	public static final Duration WINDOW = Duration.ofDays(30);
	public static final int MAX_ENTRIES = 2_500;
	private static final String REFUSED = "undo refused: ";
	private static final Set<String> UNDOABLE_ACTIONS = Set.of("INSERT", "UPDATE", "DELETE");

	/** How a record type may be undone: which actions, how a new one is removed, and which columns never. */
	record Rule(Set<String> actions, String removal, Set<String> protectedColumns) {
		static Rule all(String removal) {
			return new Rule(Set.of("INSERT", "UPDATE", "DELETE"), removal, Set.of());
		}

		static Rule updatesAndDeletes() {
			return new Rule(Set.of("UPDATE", "DELETE"), "refuse", Set.of());
		}

		static Rule updatesOnly(Set<String> protectedColumns) {
			return new Rule(Set.of("UPDATE"), "refuse", protectedColumns);
		}
	}

	static final Map<String, Rule> RULES = Map.ofEntries(
		Map.entry("reference_value_mapping", Rule.all("soft_delete")),
		Map.entry("numeric_range_mapping", Rule.all("soft_delete")),
		// Removing a location is the delete route's decision: it checks for live requests first
		Map.entry("location", Rule.updatesAndDeletes()),
		Map.entry("library", Rule.updatesOnly(Set.of())),
		Map.entry("agency", Rule.updatesOnly(Set.of("is_supplying_agency", "is_borrowing_agency"))),
		Map.entry("library_contact", Rule.all("delete")),
		Map.entry("consortium_contact", Rule.all("delete")),
		Map.entry("person", Rule.all("delete")),
		Map.entry("functional_setting", Rule.updatesOnly(Set.of())),
		Map.entry("consortium_functional_setting", Rule.all("delete")),
		Map.entry("announcement", Rule.all("delete")));

	/**
	 * Why an undo is refused: the fixed vocabulary DCB Admin translates. A value is never
	 * renamed or removed once released, as a client may hold a translation for it.
	 */
	public enum Refusal {
		NOT_FOUND,
		RECORDED_BEFORE_UNDO,
		OUTSIDE_WINDOW,
		ALREADY_UNDONE,
		TOO_MANY_CHANGES,
		TYPE_NOT_UNDOABLE,
		ACTION_NOT_UNDOABLE,
		PROTECTED_FIELD,
		RECORD_DELETED,
		RECORD_CHANGED,
		FIELD_CHANGED,
		RECORD_EXISTS,
		AGENCY_DELETED,
		HOST_LMS_DELETED,
		LIBRARY_DELETED,
		DEPENDENT_RECORDS,
		/** A refusal from data_change_undo_apply that no pattern below names. */
		NOT_POSSIBLE
	}

	/**
	 * data_change_undo_apply's refusals, after "undo refused: ", in the order they are tried.
	 * DataChangeUndoRefusalCodesTests holds every refusal the function raises to one of these.
	 */
	private static final List<Map.Entry<Pattern, Refusal>> FUNCTION_REFUSALS = List.of(
		Map.entry(Pattern.compile("no such change"), Refusal.NOT_FOUND),
		Map.entry(Pattern.compile("the changed record has no id"), Refusal.ACTION_NOT_UNDOABLE),
		Map.entry(Pattern.compile("its agency no longer exists"), Refusal.AGENCY_DELETED),
		Map.entry(Pattern.compile("its library system no longer exists"), Refusal.HOST_LMS_DELETED),
		Map.entry(Pattern.compile("its library no longer exists"), Refusal.LIBRARY_DELETED),
		Map.entry(Pattern.compile("the record has since been deleted"), Refusal.RECORD_DELETED),
		Map.entry(Pattern.compile("the record has changed since"), Refusal.RECORD_CHANGED),
		Map.entry(Pattern.compile("the record exists again"), Refusal.RECORD_EXISTS),
		Map.entry(Pattern.compile("the .+ has changed since"), Refusal.FIELD_CHANGED),
		Map.entry(Pattern.compile("a new .+ cannot be removed by undo"), Refusal.ACTION_NOT_UNDOABLE),
		Map.entry(Pattern.compile(".+ no longer exists"), Refusal.TYPE_NOT_UNDOABLE),
		Map.entry(Pattern.compile(".+ cannot be undone"), Refusal.ACTION_NOT_UNDOABLE));

	/**
	 * Whether a change may be undone, and if not, why: the code to translate, and the reason in
	 * English; with how many entries it would reverse.
	 */
	public record Check(boolean possible, Refusal refusal, String reason, int entries, Instant availableUntil) {
	}

	record Entry(UUID id, String entityType, String action, Instant logged, UUID operation, String changes) {
	}

	private final R2dbcOperations operations;
	private final AuditedWrites auditedWrites;
	private final Clock clock;

	public DataChangeUndoService(R2dbcOperations operations, AuditedWrites auditedWrites) {
		this(operations, auditedWrites, Clock.systemUTC());
	}

	DataChangeUndoService(R2dbcOperations operations, AuditedWrites auditedWrites, Clock clock) {
		this.operations = operations;
		this.auditedWrites = auditedWrites;
		this.clock = clock;
	}

	/** Tries the undo and rolls it back, so the answer is exactly what an undo would do. */
	public Mono<Check> check(UUID entryId, AuditContext context) {
		return plan(entryId)
			.flatMap(entries -> auditedWrites.undoing(context, entries.get(0).operation(),
					status -> {
						// A cancelled transaction here commits, so the trial rolls back however it ends
						status.setRollbackOnly();
						return apply(status.getConnection(), entries).thenReturn(entries.size());
					})
				.reduce((earlier, later) -> later)
				.map(count -> new Check(true, null, null, count, entries.get(0).logged().plus(WINDOW))))
			.onErrorResume(Refused.class, refused ->
				Mono.just(new Check(false, refused.refusal(), refused.getMessage(), 0, null)));
	}

	/** Undoes the entry's whole operation, or refuses with the reason. Returns the entries reversed. */
	public Mono<Integer> undo(UUID entryId, AuditContext context) {
		return plan(entryId)
			.flatMap(entries -> auditedWrites.undoing(context, entries.get(0).operation(),
					status -> apply(status.getConnection(), entries).thenReturn(entries.size()))
				.reduce((earlier, later) -> later)
				.doOnSuccess(count -> log.info("Undid operation {}: {} change(s) by {}",
					entries.get(0).operation(), count, context.loggableActor())));
	}

	/** The entries to reverse, newest first, or a refusal. */
	private Mono<List<Entry>> plan(UUID entryId) {
		return entry(entryId)
			.switchIfEmpty(Mono.error(() -> new Refused(Refusal.NOT_FOUND, "No such change.")))
			.flatMap(entry -> {
				if (entry.operation() == null) {
					return Mono.error(new Refused(Refusal.RECORDED_BEFORE_UNDO,
						"This change was recorded before changes could be undone."));
				}
				if (!UNDOABLE_ACTIONS.contains(entry.action())) {
					return Mono.error(new Refused(Refusal.ACTION_NOT_UNDOABLE,
						"%s cannot be undone.".formatted(withArticle(entry.action().toLowerCase(Locale.ROOT)))));
				}
				if (entry.logged().plus(WINDOW).isBefore(Instant.now(clock))) {
					return Mono.error(new Refused(Refusal.OUTSIDE_WINDOW,
						"Changes can be undone for %d days, and this one is older.".formatted(WINDOW.toDays())));
				}

				return undone(entry.operation())
					.flatMap(already -> already
						? Mono.<Boolean>error(new Refused(Refusal.ALREADY_UNDONE, "This change has already been undone."))
						: recordsMoreThanRowChanges(entry.operation()))
					.flatMap(more -> more
						? Mono.<List<Entry>>error(new Refused(Refusal.ACTION_NOT_UNDOABLE,
							"This change was part of an action that also anonymised or removed records in bulk, so it cannot be undone."))
						: operationEntries(entry.operation()));
			})
			.flatMap(entries -> {
				if (entries.size() > MAX_ENTRIES) {
					return Mono.error(new Refused(Refusal.TOO_MANY_CHANGES,
						("This action changed more than %d records, too many to undo here. "
							+ "Re-import the earlier data instead.").formatted(MAX_ENTRIES)));
				}

				for (var entry : entries) {
					final var refusal = refusal(entry);
					if (refusal.isPresent()) {
						return Mono.error(refusal.get());
					}
				}

				return Mono.just(entries);
			});
	}

	static Optional<Refused> refusal(Entry entry) {
		final var rule = RULES.get(entry.entityType());

		if (rule == null) {
			return Optional.of(new Refused(Refusal.TYPE_NOT_UNDOABLE,
				"A change to %s cannot be undone here.".formatted(readable(entry.entityType()))));
		}
		if (!rule.actions().contains(entry.action())) {
			return Optional.of(new Refused(Refusal.ACTION_NOT_UNDOABLE, "%s cannot be undone here."
				.formatted(withArticle(readable(entry.entityType()) + " " + past(entry.action())))));
		}

		return rule.protectedColumns().stream()
			.filter(column -> entry.changes() != null && entry.changes().contains("\"" + column + "\""))
			.findFirst()
			.map(column -> new Refused(Refusal.PROTECTED_FIELD,
				"This change includes %s, which cannot be undone here.".formatted(readable(column))));
	}

	private static Mono<Void> apply(Connection connection, List<Entry> entries) {
		return Flux.fromIterable(entries)
			.concatMap(entry -> Flux.from(connection.createStatement("select data_change_undo_apply($1, $2)::text")
					.bind("$1", entry.id())
					.bind("$2", RULES.get(entry.entityType()).removal())
					.execute())
				.concatMap(result -> result.map((row, metadata) -> 1)))
			.onErrorMap(R2dbcException.class, DataChangeUndoService::asRefusal)
			.then();
	}

	// The function refuses in words meant for staff; anything else is not a refusal
	private static Throwable asRefusal(R2dbcException failure) {
		final var message = Optional.ofNullable(failure.getMessage()).orElse("");
		final var marker = message.indexOf(REFUSED);

		if (marker >= 0) {
			final var reason = message.substring(marker + REFUSED.length());
			return new Refused(refusalFor(reason), Character.toUpperCase(reason.charAt(0)) + reason.substring(1) + ".");
		}
		if ("23503".equals(failure.getSqlState())) {
			return new Refused(Refusal.DEPENDENT_RECORDS, "Other records now depend on this one, so it cannot be undone.");
		}

		return failure;
	}

	/** The code for one of data_change_undo_apply's refusals, given its text after "undo refused: ". */
	static Refusal refusalFor(String reason) {
		return FUNCTION_REFUSALS.stream()
			.filter(known -> known.getKey().matcher(reason).matches())
			.map(Map.Entry::getValue)
			.findFirst()
			.orElse(Refusal.NOT_POSSIBLE);
	}

	private Mono<Entry> entry(UUID id) {
		return entries("""
			select id, entity_type, action_info, timestamp_logged, operation_id, changes::text
			from data_change_log where id = $1""", id).next();
	}

	private Mono<List<Entry>> operationEntries(UUID operation) {
		return entries("""
			select id, entity_type, action_info, timestamp_logged, operation_id, changes::text
			from data_change_log where operation_id = $1
			order by sequence desc limit %d""".formatted(MAX_ENTRIES + 1), operation).collectList();
	}

	// An action recorded as well as its row changes, such as ANONYMISE, is one restoring rows cannot reverse
	private Mono<Boolean> recordsMoreThanRowChanges(UUID operation) {
		return Mono.from(operations.withTransaction(status ->
			Flux.from(status.getConnection()
					.createStatement("""
						select exists (select 1 from data_change_log
						where operation_id = $1 and action_info not in ('INSERT', 'UPDATE', 'DELETE'))""")
					.bind("$1", operation)
					.execute())
				.concatMap(result -> result.map((row, metadata) -> Boolean.TRUE.equals(row.get(0, Boolean.class))))));
	}

	private Mono<Boolean> undone(UUID operation) {
		return Mono.from(operations.withTransaction(status ->
			Flux.from(status.getConnection()
					.createStatement("select exists (select 1 from data_change_log where undoes_operation_id = $1)")
					.bind("$1", operation)
					.execute())
				.concatMap(result -> result.map((row, metadata) -> Boolean.TRUE.equals(row.get(0, Boolean.class))))));
	}

	private Flux<Entry> entries(String sql, UUID parameter) {
		return Flux.from(operations.withTransaction(status ->
			Flux.from(status.getConnection().createStatement(sql).bind("$1", parameter).execute())
				.concatMap(result -> result.map((row, metadata) -> new Entry(
					row.get("id", UUID.class),
					row.get("entity_type", String.class),
					row.get("action_info", String.class),
					row.get("timestamp_logged", OffsetDateTime.class).toInstant(),
					row.get("operation_id", UUID.class),
					row.get("changes", String.class))))));
	}

	private static String readable(String name) {
		return name.replace('_', ' ');
	}

	private static String withArticle(String phrase) {
		return ("aeiou".indexOf(phrase.charAt(0)) >= 0 ? "An " : "A ") + phrase;
	}

	private static String past(String action) {
		return switch (action) {
			case "INSERT" -> "creation";
			case "DELETE" -> "deletion";
			default -> "change";
		};
	}

	/** A refusal: its code, and the reason in English as the message. */
	public static final class Refused extends RuntimeException {
		private final Refusal refusal;

		Refused(Refusal refusal, String message) {
			super(message, null, false, false);
			this.refusal = refusal;
		}

		public Refusal refusal() {
			return refusal;
		}
	}
}
