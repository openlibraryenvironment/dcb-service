package org.olf.dcb.core.audit;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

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

	/** Whether a change may be undone, and if not, why; with how many entries it would reverse. */
	public record Check(boolean possible, String reason, int entries, Instant availableUntil) {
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
					status -> apply(status.getConnection(), entries).then(Mono.<Check>error(new TrialSucceeded(entries.size()))))
				.next()
				.onErrorResume(TrialSucceeded.class, trial ->
					Mono.just(new Check(true, null, trial.entries, entries.get(0).logged().plus(WINDOW)))))
			.onErrorResume(Refused.class, refused -> Mono.just(new Check(false, refused.getMessage(), 0, null)));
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
			.switchIfEmpty(Mono.error(() -> new Refused("No such change.")))
			.flatMap(entry -> {
				if (entry.operation() == null) {
					return Mono.error(new Refused("This change was recorded before changes could be undone."));
				}
				if (entry.logged().plus(WINDOW).isBefore(Instant.now(clock))) {
					return Mono.error(new Refused("Changes can be undone for %d days, and this one is older."
						.formatted(WINDOW.toDays())));
				}

				return undone(entry.operation())
					.flatMap(already -> already
						? Mono.<List<Entry>>error(new Refused("This change has already been undone."))
						: operationEntries(entry.operation()));
			})
			.flatMap(entries -> {
				if (entries.size() > MAX_ENTRIES) {
					return Mono.error(new Refused(("This action changed more than %d records, too many to undo here. "
						+ "Re-import the earlier data instead.").formatted(MAX_ENTRIES)));
				}

				for (var entry : entries) {
					final var refusal = refusal(entry);
					if (refusal.isPresent()) {
						return Mono.error(new Refused(refusal.get()));
					}
				}

				return Mono.just(entries);
			});
	}

	static Optional<String> refusal(Entry entry) {
		final var rule = RULES.get(entry.entityType());

		if (rule == null) {
			return Optional.of("A change to %s cannot be undone here.".formatted(readable(entry.entityType())));
		}
		if (!rule.actions().contains(entry.action())) {
			return Optional.of("%s cannot be undone here.".formatted(withArticle(readable(entry.entityType()) + " " + past(entry.action()))));
		}

		return rule.protectedColumns().stream()
			.filter(column -> entry.changes() != null && entry.changes().contains("\"" + column + "\""))
			.findFirst()
			.map(column -> "This change includes %s, which cannot be undone here.".formatted(readable(column)));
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
		final var marker = message.indexOf("undo refused: ");

		if (marker >= 0) {
			final var reason = message.substring(marker + "undo refused: ".length());
			return new Refused(Character.toUpperCase(reason.charAt(0)) + reason.substring(1) + ".");
		}
		if ("23503".equals(failure.getSqlState())) {
			return new Refused("Other records now depend on this one, so it cannot be undone.");
		}

		return failure;
	}

	private Mono<Entry> entry(UUID id) {
		return entries("""
			select id, entity_type, action_info, timestamp_logged, operation_id, changes::text
			from data_change_log where id = $1""", id).next();
	}

	private Mono<List<Entry>> operationEntries(UUID operation) {
		return entries("""
			select id, entity_type, action_info, timestamp_logged, operation_id, changes::text
			from data_change_log where operation_id = $1 and action_info in ('INSERT', 'UPDATE', 'DELETE')
			order by sequence desc limit %d""".formatted(MAX_ENTRIES + 1), operation).collectList();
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

	/** A refusal staff can read. */
	public static final class Refused extends RuntimeException {
		Refused(String message) {
			super(message, null, false, false);
		}
	}

	private static final class TrialSucceeded extends RuntimeException {
		private final int entries;

		TrialSucceeded(int entries) {
			super(null, null, false, false);
			this.entries = entries;
		}
	}
}
