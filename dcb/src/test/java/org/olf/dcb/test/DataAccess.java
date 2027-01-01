package org.olf.dcb.test;

import java.time.Duration;
import java.util.function.Function;

import org.reactivestreams.Publisher;

import jakarta.inject.Singleton;
import lombok.extern.slf4j.Slf4j;
import reactor.core.publisher.Flux;

@Singleton
@Slf4j
public class DataAccess {
	// queryAll retains one test R2DBC connection while it streams rows. Keep the
	// delete on the second connection and do not create a queued delete fan-out.
	private static final int DELETE_CONCURRENCY = 1;
	private static final int DELETE_BATCH_SIZE = 500;
	private static final Duration SLOW_DELETE_THRESHOLD = Duration.ofSeconds(10);

	public <T> void deleteAll(Publisher<T> allRecords,
		Function<T, Publisher<Void>> deleteFunction) {

		timeDelete(() -> Flux.from(allRecords)
			.flatMap(deleteFunction, DELETE_CONCURRENCY)
			.then()
			.block());
	}

	void deleteAllInBatches(TransactionSql sql, String table) {
		// The catalogue reset can inherit thousands of rows from earlier tests.
		// Select and delete a bounded set in PostgreSQL to avoid holding a streaming
		// read connection and sending a separate delete for every row.
		final var query = """
			with deleted as (
				delete from %1$s
				where id = any (array(select id from %1$s order by id limit $1))
				returning 1
			)
			select count(*) from deleted
			""".formatted(table);

		timeDelete(() -> {
			long deleted;
			do {
				deleted = sql.column(query, Long.class, DELETE_BATCH_SIZE).getFirst();
			} while (deleted > 0);
		});
	}

	private static void timeDelete(Runnable cleanup) {
		final var start = System.nanoTime();
		try {
			cleanup.run();
		}
		finally {
			final var elapsed = Duration.ofNanos(System.nanoTime() - start);
			if (elapsed.compareTo(SLOW_DELETE_THRESHOLD) > 0) {
				final var caller = StackWalker.getInstance().walk(frames -> frames
					.dropWhile(frame -> frame.getClassName().equals(DataAccess.class.getName()))
					.findFirst()
					.map(StackWalker.StackFrame::toString)
					.orElse("unknown caller"));
				log.warn("Fixture cleanup took {} ms at {}", elapsed.toMillis(), caller);
			}
		}
	}
}
