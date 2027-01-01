package org.olf.dcb.coordination.adapter.local;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.locks.ReentrantLock;

import org.olf.dcb.coordination.FederatedLockService;
import org.olf.dcb.coordination.adapter.ThreadOwnedLock;
import org.reactivestreams.Publisher;

import io.micronaut.context.annotation.Requires;
import jakarta.inject.Named;
import jakarta.inject.Singleton;
import reactor.core.publisher.Flux;

@Singleton
@Named("local")
@Requires(property = "dcb.federation.lock-provider", value = "local")
class LocalFederatedLockService implements FederatedLockService {

	private static final Map<String, ReentrantLock> LOCKS = new ConcurrentHashMap<>();

	@Override
	public <T> Flux<T> runIfAcquired(String lockName, Publisher<T> work) {
		return ThreadOwnedLock.run(lockName, () -> LOCKS.computeIfAbsent(lockName, ignored -> new ReentrantLock()), work);
	}
}
