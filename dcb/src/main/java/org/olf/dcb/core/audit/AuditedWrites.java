package org.olf.dcb.core.audit;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import java.util.function.Supplier;

import org.reactivestreams.Publisher;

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
