package org.olf.dcb.coordination;

import org.reactivestreams.Publisher;

import reactor.core.publisher.Flux;

public interface FederatedLockService {

	/**
	 * On subscription, run work while holding the named lock. A busy lock completes empty
	 * without subscribing to work. Acquisition failures propagate as errors.
	 */
	<T> Flux<T> runIfAcquired(String lockName, Publisher<T> work);
}
