package org.olf.dcb.test;

import static org.olf.dcb.test.PublisherUtils.singleValueFrom;

import java.util.List;
import java.util.Map;
import java.util.Optional;

import io.micronaut.data.r2dbc.operations.R2dbcOperations;
import io.r2dbc.spi.Connection;
import jakarta.inject.Singleton;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

/**
 * Plain SQL in one transaction, after setting transaction-local settings with set_config: how
 * a test reaches what a trigger sees, without going through a repository.
 */
@Singleton
public class TransactionSql {
	private final R2dbcOperations operations;

	public TransactionSql(R2dbcOperations operations) {
		this.operations = operations;
	}

	/** Runs each statement in order, in one transaction, after the settings. */
	public void run(Map<String, String> settings, String... statements) {
		// Flux, not Mono.from: the value is wanted once the transaction has committed, not before
		singleValueFrom(Flux.from(operations.withTransaction(status ->
			applySettings(status.getConnection(), settings)
				.thenMany(Flux.fromArray(statements)
					.concatMap(sql -> Mono.from(status.getConnection().createStatement(sql).execute())
						.flatMap(result -> Mono.from(result.getRowsUpdated()))))
				.then(Mono.just(true)))).reduce((earlier, later) -> later));
	}

	/** The first column of each row a query returns. */
	public <T> List<T> column(String sql, Class<T> type, Object... binds) {
		return singleValueFrom(Flux.from(operations.withTransaction(status -> {
			final var statement = status.getConnection().createStatement(sql);

			for (int index = 0; index < binds.length; index++) {
				statement.bind("$" + (index + 1), binds[index]);
			}

			// Reactor carries no nulls, and a NULL column is an answer here
			return Flux.from(statement.execute())
				.concatMap(result -> result.map((row, metadata) -> Optional.ofNullable(row.get(0, type))))
				.collectList()
				.map(values -> values.stream().map(value -> value.orElse(null)).toList());
		})).reduce((earlier, later) -> later));
	}

	private static Mono<Void> applySettings(Connection connection, Map<String, String> settings) {
		return Flux.fromIterable(settings.entrySet())
			.concatMap(setting -> Mono.from(connection.createStatement("select set_config($1, $2, true)")
					.bind("$1", setting.getKey())
					.bind("$2", setting.getValue())
					.execute())
				.flatMapMany(result -> result.map((row, metadata) -> row.get(0, String.class))))
			.then();
	}
}
