package org.olf.dcb.graphql;

import static org.olf.dcb.security.RoleNames.ADMINISTRATOR;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.time.format.DateTimeParseException;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

import org.olf.dcb.core.audit.DataChangeLogPurgeService;
import org.olf.dcb.core.audit.DataChangeUndoService;

import graphql.schema.DataFetcher;
import graphql.schema.DataFetchingEnvironment;
import io.micronaut.http.HttpStatus;
import io.micronaut.http.exceptions.HttpStatusException;
import jakarta.inject.Singleton;

/** Undo and purge for the data change log. */
@Singleton
public class DataChangeLogDataFetchers {
	private final DataChangeUndoService undoService;
	private final DataChangeLogPurgeService purgeService;
	private final Clock clock;

	public DataChangeLogDataFetchers(DataChangeUndoService undoService, DataChangeLogPurgeService purgeService) {
		this.undoService = undoService;
		this.purgeService = purgeService;
		this.clock = Clock.systemUTC();
	}

	/** Whether a change could be undone now, and why not. Tried and rolled back, so the answer is exact. */
	public DataFetcher<CompletableFuture<Map<String, Object>>> dataChangeUndoCheck() {
		return env -> {
			GraphQLRoles.require(env, "dataChangeUndoCheck", GraphQLRoles.CONSORTIUM);

			return undoService.check(id(env.getArgument("id")), GraphQLAudit.from(env))
				.map(check -> Map.<String, Object>of(
					"possible", check.possible(),
					"reason", Optional.ofNullable(check.reason()).orElse(""),
					"reasonCode", check.refusal() == null ? "" : check.refusal().name(),
					"entries", check.entries(),
					"availableUntil", check.availableUntil() == null ? "" : check.availableUntil().toString()))
				.map(DataChangeLogDataFetchers::blankToNull)
				.toFuture();
		};
	}

	public DataFetcher<CompletableFuture<Map<String, Object>>> undoDataChange() {
		return env -> {
			GraphQLRoles.require(env, "undoDataChange", GraphQLRoles.CONSORTIUM);

			final Map<String, Object> input = env.getArgument("input");
			final var reason = requiredText(input, "reason");
			final var context = GraphQLAudit.from(env).because(reason, "Undo", null);

			return undoService.undo(id(input.get("id")), context)
				.map(undone -> Map.<String, Object>of("undone", undone))
				.onErrorMap(DataChangeUndoService.Refused.class, DataChangeUndoRefusedError::new)
				.toFuture();
		};
	}

	/** ADMIN only: deletes every entry before a date, which cannot itself be undone. */
	public DataFetcher<CompletableFuture<Map<String, Object>>> purgeDataChangeLog() {
		return env -> {
			GraphQLRoles.require(env, "purgeDataChangeLog", Set.of(ADMINISTRATOR));

			final Map<String, Object> input = env.getArgument("input");
			final var reason = requiredText(input, "reason");
			final var before = startOf(requiredText(input, "before"));

			if (!before.isBefore(clock.instant())) {
				throw new HttpStatusException(HttpStatus.BAD_REQUEST, "The purge date must be in the past.");
			}

			return purgeService.purgeBefore(before, GraphQLAudit.from(env).because(reason, "Purge", null))
				.map(result -> Map.<String, Object>of("deleted", result.deleted(), "more", result.more()))
				.toFuture();
		};
	}

	private static Instant startOf(String date) {
		try {
			return LocalDate.parse(date).atStartOfDay(ZoneOffset.UTC).toInstant();
		}
		catch (DateTimeParseException e) {
			throw new HttpStatusException(HttpStatus.BAD_REQUEST, "The purge date must be a date, such as 2026-01-31.");
		}
	}

	private static UUID id(Object value) {
		try {
			return UUID.fromString(String.valueOf(value));
		}
		catch (IllegalArgumentException e) {
			throw new HttpStatusException(HttpStatus.BAD_REQUEST, "Not a change id.");
		}
	}

	private static String requiredText(Map<String, Object> input, String name) {
		return Optional.ofNullable(input.get(name))
			.map(Object::toString)
			.map(String::strip)
			.filter(text -> !text.isEmpty())
			.orElseThrow(() -> new HttpStatusException(HttpStatus.BAD_REQUEST, "'" + name + "' is required."));
	}

	private static Map<String, Object> blankToNull(Map<String, Object> fields) {
		final var result = new java.util.HashMap<String, Object>(fields);
		result.replaceAll((name, value) -> "".equals(value) ? null : value);
		return result;
	}
}
