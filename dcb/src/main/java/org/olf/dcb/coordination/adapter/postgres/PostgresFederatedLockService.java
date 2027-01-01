package org.olf.dcb.coordination.adapter.postgres;

import java.time.Duration;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;

import org.olf.dcb.coordination.FederatedLockService;
import org.olf.dcb.storage.postgres.PostgresJobLockStore;
import org.reactivestreams.Publisher;

import io.micronaut.context.annotation.Requires;
import io.r2dbc.spi.Connection;
import jakarta.annotation.PreDestroy;
import jakarta.inject.Named;
import jakarta.inject.Singleton;
import lombok.extern.slf4j.Slf4j;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import reactor.core.publisher.Sinks;
import reactor.core.scheduler.Schedulers;

@Singleton
@Named("postgres")
@Requires(property = "dcb.federation.lock-provider", value = "postgres")
@Slf4j
class PostgresFederatedLockService implements FederatedLockService {

	// These assignments are part of the coordination protocol across replicas and releases.
	private static final Map<String, Integer> KEYS = Map.of(
		"tracking-service", 1,
		"checkpoint-watchdog", 2,
		"import-job", 3,
		"ingest-job", 4,
		"availability-job", 5,
		"cluster-housekeeping", 6,
		"indexing-job", 7);
	private static final long CHECK_INTERVAL_SECONDS = 5;

	private static final class Lease {
		final int key;
		final String name;
		final Sinks.One<Boolean> lost = Sinks.one();
		volatile IllegalStateException loss;
		boolean finished;

		Lease(int key, String name) {
			this.key = key;
			this.name = name;
		}

		void lose(Throwable cause) {
			loss = new IllegalStateException("PostgreSQL job lock lost for " + name, cause);
			lost.tryEmitValue(true);
		}
	}

	private final PostgresJobLockStore store;
	private final Map<Integer, Lease> admitted = new ConcurrentHashMap<>();
	private final ScheduledExecutorService worker = Executors.newSingleThreadScheduledExecutor(
		Thread.ofPlatform().daemon(true).name("postgres-job-locks").factory());
	private final ScheduledFuture<?> ownershipCheck;
	private volatile boolean stopping;

	// Only the session worker accesses these fields and Lease.finished.
	private final Map<Integer, Lease> held = new HashMap<>();
	private Connection connection;
	private boolean discardRequired;

	PostgresFederatedLockService(PostgresJobLockStore store) {
		this.store = store;
		ownershipCheck = worker.scheduleWithFixedDelay(this::checkOwnership,
			CHECK_INTERVAL_SECONDS, CHECK_INTERVAL_SECONDS, TimeUnit.SECONDS);
	}

	@Override
	public <T> Flux<T> runIfAcquired(String lockName, Publisher<T> work) {
		var key = KEYS.get(lockName);
		if (key == null) {
			return Flux.error(new IllegalArgumentException("No PostgreSQL job lock key for " + lockName));
		}

		return Flux.usingWhen(
			Mono.fromSupplier(() -> reserve(key, lockName)),
			lease -> onWorker(() -> acquire(lease)).flatMapMany(acquired ->
				acquired ? protectedWork(lease, work) : Flux.empty()),
			lease -> Mono.defer(() -> stopping ? Mono.empty() : onWorker(() -> release(lease)).then()));
	}

	private Lease reserve(int key, String name) {
		var lease = new Lease(key, name);
		// A PostgreSQL session can reacquire a lock it already holds. Admit each key once
		// per replica, including while its acquisition or release is queued.
		return admitted.putIfAbsent(key, lease) == null ? lease : null;
	}

	private <T> Flux<T> protectedWork(Lease lease, Publisher<T> work) {
		return Flux.<T>defer(() -> {
			var loss = lease.loss;
			return loss == null ? Flux.from(work) : Flux.error(loss);
		})
			// Signal loss as a value so takeUntilOther cancels the source before we report the failure.
			.takeUntilOther(lease.lost.asMono().publishOn(Schedulers.boundedElastic()))
			.concatWith(Mono.defer(() -> lease.loss == null ? Mono.empty() : Mono.error(lease.loss)));
	}

	private boolean acquire(Lease lease) {
		if (lease.finished) {
			return false;
		}
		if (stopping) {
			throw new IllegalStateException("PostgreSQL job lock service is stopping");
		}
		if (discardRequired) {
			closeConnection();
		}
		try {
			if (connection == null) {
				connection = store.openSession().block();
			}
			var acquired = Boolean.TRUE.equals(store.tryAcquire(connection, lease.key).block());
			if (acquired) {
				held.put(lease.key, lease);
			}
			return acquired;
		} catch (RuntimeException error) {
			discard(error);
			throw new IllegalStateException("Unable to acquire PostgreSQL job lock for " + lease.name, error);
		}
	}

	private Boolean release(Lease lease) {
		lease.finished = true;
		try {
			if (held.get(lease.key) == lease) {
				if (!Boolean.TRUE.equals(store.release(connection, lease.key).block())) {
					throw new IllegalStateException("PostgreSQL session no longer holds job lock for " + lease.name);
				}
				held.remove(lease.key);
			}
			return true;
		} catch (RuntimeException error) {
			discard(error);
			throw error;
		} finally {
			admitted.remove(lease.key, lease);
		}
	}

	private void checkOwnership() {
		if (held.isEmpty()) {
			return;
		}
		try {
			var keys = store.heldKeys(connection).block();
			if (keys == null || !keys.containsAll(held.keySet())) {
				throw new IllegalStateException("PostgreSQL session no longer holds its job locks");
			}
		} catch (RuntimeException error) {
			log.warn("PostgreSQL job lock ownership check failed", error);
			discard(error);
		}
	}

	private void discard(Throwable cause) {
		for (var lease : held.values()) {
			lease.lose(cause);
		}
		held.clear();
		discardRequired = connection != null;
		try {
			closeConnection();
		} catch (RuntimeException error) {
			// Keep the failed connection marked for disposal. Never open a second session
			// until the previous physical session has closed.
			log.warn("Unable to close PostgreSQL job lock session", error);
		}
	}

	private void closeConnection() {
		if (connection != null) {
			store.closeSession(connection).block();
			connection = null;
		}
		discardRequired = false;
	}

	private <T> Mono<T> onWorker(Supplier<T> command) {
		// Once queued, a command completes even if its subscriber cancels. Cleanup queues
		// after it and can release a lock granted while cancellation was in flight.
		return Mono.<T>create(sink -> worker.execute(() -> {
			try {
				sink.success(command.get());
			} catch (RuntimeException error) {
				sink.error(error);
			}
		})).publishOn(Schedulers.boundedElastic());
	}

	@PreDestroy
	void shutdown() {
		stopping = true;
		ownershipCheck.cancel(false);
		try {
			onWorker(() -> {
				discard(new IllegalStateException("PostgreSQL job lock service stopped"));
				return true;
			}).block(Duration.ofSeconds(20));
		} finally {
			worker.shutdown();
		}
	}
}
