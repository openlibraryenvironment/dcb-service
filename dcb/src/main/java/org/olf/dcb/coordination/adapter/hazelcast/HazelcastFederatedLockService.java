package org.olf.dcb.coordination.adapter.hazelcast;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

import org.olf.dcb.coordination.FederatedLockService;
import org.olf.dcb.coordination.adapter.ThreadOwnedLock;
import org.reactivestreams.Publisher;

import com.hazelcast.core.HazelcastInstance;
import com.hazelcast.cp.lock.FencedLock;

import io.micronaut.context.annotation.Requires;
import jakarta.inject.Named;
import jakarta.inject.Singleton;
import reactor.core.publisher.Flux;

@Singleton
@Named("hazelcast")
@Requires(property = "dcb.federation.lock-provider", value = "hazelcast", defaultValue = "hazelcast")
class HazelcastFederatedLockService implements FederatedLockService {

	private final HazelcastInstance hazelcast;
	private final Map<String, FencedLock> locks = new ConcurrentHashMap<>();

	HazelcastFederatedLockService(@Named("hazelcastInstance") HazelcastInstance hazelcast) {
		this.hazelcast = hazelcast;
	}

	@Override
	public <T> Flux<T> runIfAcquired(String lockName, Publisher<T> work) {
		return ThreadOwnedLock.run(lockName, () -> locks.computeIfAbsent(lockName, name ->
			hazelcast.getCPSubsystem().getLock(name)), work);
	}
}
