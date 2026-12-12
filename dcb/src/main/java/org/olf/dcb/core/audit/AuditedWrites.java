package org.olf.dcb.core.audit;

import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import java.util.function.Supplier;

import org.reactivestreams.Publisher;

import io.micronaut.core.annotation.Nullable;
import io.micronaut.data.r2dbc.operations.R2dbcOperations;
import io.micronaut.transaction.reactive.ReactiveTransactionOperations.TransactionalCallback;
import io.r2dbc.spi.Connection;
import jakarta.inject.Singleton;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

/**
 * The only way to write a table audit_trigger() watches: the work runs in a transaction that
 * first tells the trigger who is acting and why. DataChangeLogWriterArchitectureTests fails
 * any class that writes one of those tables without it.
 * <p>
 * A nested call joins the outer transaction and keeps its operation id, so everything one
 * action writes shares it.
 */
@Singleton
public class AuditedWrites {
	// Matched by the trigger's own limits, so a long value cannot fail the change it describes
	private static final int MAX_NAME = 100;
	private static final int MAX_CATEGORY = 200;
	private static final int MAX_REFERENCE_URL = 200;

	private final R2dbcOperations operations;

	public AuditedWrites(R2dbcOperations operations) {
		this.operations = operations;
	}

	/** {@link R2dbcOperations#withTransaction(TransactionalCallback)}, telling the trigger who acted first. */
	public <T> Flux<T> inTransaction(AuditContext context, TransactionalCallback<Connection, T> work) {
		return inTransaction(context, null, work);
	}

	/** As {@link #inTransaction(AuditContext, TransactionalCallback)}, recording that it undoes an earlier operation. */
	public <T> Flux<T> undoing(AuditContext context, UUID operation, TransactionalCallback<Connection, T> work) {
		return inTransaction(context, operation, work);
	}

	private <T> Flux<T> inTransaction(AuditContext context, UUID undoes, TransactionalCallback<Connection, T> work) {
		return Flux.from(operations.withTransaction(status ->
			describe(status.getConnection(), context, undoes)
				.thenMany(Flux.defer(() -> work.doInTransaction(status)))));
	}

	/**
	 * One write, or one chain of writes, in an audited transaction: its last value, emitted once
	 * the transaction has committed.
	 */
	public <T> Mono<T> run(AuditContext context, Supplier<? extends Publisher<T>> work) {
		// Not next(): that takes the value and cancels before the commit, so a read straight after can miss it
		return inTransaction(context, status -> work.get()).reduce((earlier, later) -> later);
	}

	/**
	 * Records, in the audited transaction {@code connection} belongs to, an action no trigger sees
	 * as a row change, such as an anonymisation: its entity type, action and {@code changes} JSON,
	 * with who acted and why from the transaction. {@code changes} never carries a removed value.
	 */
	public Mono<Void> recordAction(Connection connection, String entityType, @Nullable UUID entityId, String action,
		String changes) {

		final var statement = connection.createStatement("""
			insert into data_change_log (id, entity_id, entity_type, action_info, changes, timestamp_logged,
				last_edited_by, actor_issuer, actor_subject, actor_system, reason, change_category, operation_id)
			values (gen_random_uuid(), $1, $2, $3, cast($4 as jsonb), current_timestamp,
				nullif(current_setting('dcb.actor_name', true), ''),
				nullif(current_setting('dcb.actor_issuer', true), ''),
				nullif(current_setting('dcb.actor_subject', true), ''),
				nullif(current_setting('dcb.actor_system', true), ''),
				nullif(current_setting('dcb.change_reason', true), ''),
				nullif(current_setting('dcb.change_category', true), ''),
				nullif(current_setting('dcb.operation_id', true), '')::uuid)""");

		if (entityId == null) {
			statement.bindNull("$1", UUID.class);
		}
		else {
			statement.bind("$1", entityId);
		}

		return Flux.from(statement
				.bind("$2", entityType)
				.bind("$3", action)
				.bind("$4", changes)
				.execute())
			.concatMap(result -> result.getRowsUpdated())
			.then();
	}

	/** Who recorded an action with {@link #recordAction}, and why, as the log holds it. */
	public record RecordedAction(UUID operation, @Nullable String issuer, @Nullable String subject,
		@Nullable String name, @Nullable String reason, @Nullable String category) {

		/** The person who recorded it, acting again in the same operation, by {@code system}. */
		public AuditContext context(String system) {
			return new AuditContext(issuer, subject, name, system, reason, category, null, operation);
		}
	}

	/**
	 * The entries {@link #recordAction} wrote with {@code action} in each of {@code operationIds},
	 * served by idx_data_change_log_operation.
	 */
	public Flux<RecordedAction> recorded(Collection<UUID> operationIds, String action) {
		if (operationIds.isEmpty()) {
			return Flux.empty();
		}

		return Flux.from(operations.withTransaction(status -> Flux.from(status.getConnection().createStatement("""
					select operation_id, actor_issuer, actor_subject, last_edited_by, reason, change_category
					from data_change_log where operation_id = any($1) and action_info = $2""")
				.bind("$1", operationIds.toArray(new UUID[0]))
				.bind("$2", action)
				.execute())
			.concatMap(result -> result.map((row, metadata) -> new RecordedAction(
				row.get("operation_id", UUID.class),
				row.get("actor_issuer", String.class),
				row.get("actor_subject", String.class),
				row.get("last_edited_by", String.class),
				row.get("reason", String.class),
				row.get("change_category", String.class))))));
	}

	private static Mono<Void> describe(Connection connection, AuditContext context, UUID undoes) {
		final var settings = new LinkedHashMap<String, String>();
		put(settings, "dcb.actor_issuer", context.issuer(), 512);
		put(settings, "dcb.actor_subject", context.subject(), 255);
		put(settings, "dcb.actor_name", context.name(), MAX_NAME);
		put(settings, "dcb.actor_system", context.system(), MAX_NAME);
		put(settings, "dcb.change_reason", context.reason(), Integer.MAX_VALUE);
		put(settings, "dcb.change_category", context.category(), MAX_CATEGORY);
		put(settings, "dcb.change_reference_url", context.referenceUrl(), MAX_REFERENCE_URL);
		put(settings, "dcb.undoes_operation", undoes == null ? null : undoes.toString(), Integer.MAX_VALUE);

		final var operation = (context.operation() != null ? context.operation() : UUID.randomUUID()).toString();

		return Flux.fromIterable(settings.entrySet())
			.concatMap(setting -> set(connection, setting.getKey(), setting.getValue()))
			// An outer audited transaction's operation id stands
			.thenMany(Flux.from(connection.createStatement(
					"select set_config('dcb.operation_id', coalesce(nullif(current_setting('dcb.operation_id', true), ''), $1), true)")
				.bind("$1", operation)
				.execute())
				.concatMap(result -> result.map((row, metadata) -> row.get(0, String.class))))
			.then();
	}

	private static Flux<String> set(Connection connection, String name, String value) {
		return Flux.from(connection.createStatement("select set_config($1, $2, true)")
				.bind("$1", name)
				.bind("$2", value)
				.execute())
			.concatMap(result -> result.map((row, metadata) -> row.get(0, String.class)));
	}

	private static void put(Map<String, String> settings, String name, String value, int limit) {
		if (value != null && !value.isBlank()) {
			settings.put(name, value.length() > limit ? value.substring(0, limit) : value);
		}
	}
}
