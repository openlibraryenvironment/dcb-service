package org.olf.dcb.coordination.adapter;

import java.util.concurrent.locks.Lock;
import java.util.function.Supplier;

import org.reactivestreams.Publisher;

import lombok.extern.slf4j.Slf4j;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Scheduler;
import reactor.core.scheduler.Schedulers;

/** Runs the thread-owned lock operations for the Hazelcast and local adapters. */
@Slf4j
public final class ThreadOwnedLock {

	private final String name;
	private final Scheduler owner = Schedulers.newSingle("federation-task-manager");

	private Lock lock;
	private boolean acquired;

	private ThreadOwnedLock(String name) {
		this.name = name;
	}

	public static <T> Flux<T> run(String name, Supplier<? extends Lock> lockSupplier, Publisher<T> work) {
		return Flux.usingWhen(
			Mono.fromSupplier(() -> new ThreadOwnedLock(name)),
			scope -> scope.tryAcquire(lockSupplier).flatMapMany(acquired -> acquired ? Flux.from(work) : Flux.empty()),
			ThreadOwnedLock::release);
	}

	private Mono<Boolean> tryAcquire(Supplier<? extends Lock> lockSupplier) {
		return Mono.fromCallable(() -> {
			lock = lockSupplier.get();
			acquired = lock.tryLock();
			return acquired;
		}).subscribeOn(owner);
	}

	private Mono<Void> release() {
		// Cancellation may arrive on another thread. Queue cleanup on the acquiring thread
		// and dispose it after cleanup, even if acquisition failed or the lock was busy.
		return Mono.<Void>fromRunnable(() -> {
			if (acquired) {
				try {
					lock.unlock();
					log.info("Relinquished lock [{}]", name);
				} catch (RuntimeException error) {
					log.error("Failed to relinquish lock [{}]", name, error);
				}
			}
		}).subscribeOn(owner).doFinally(signal -> owner.dispose());
	}
}
