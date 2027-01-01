package org.olf.dcb.coordination.adapter.hazelcast;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.time.Duration;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.locks.ReentrantLock;

import org.junit.jupiter.api.Test;
import org.olf.dcb.coordination.FederatedLockService;
import org.olf.dcb.coordination.NodePresenceRegistry;
import org.olf.dcb.core.AppConfig;
import org.olf.dcb.info.DcbInfoSource;
import org.olf.dcb.ingest.IngestSourcesProvider;

import com.hazelcast.core.HazelcastInstance;
import com.hazelcast.cp.CPSubsystem;
import com.hazelcast.cp.lock.FencedLock;
import com.hazelcast.map.IMap;

import io.micronaut.context.ApplicationContext;
import io.micronaut.context.env.Environment;
import io.micronaut.inject.qualifiers.Qualifiers;
import io.micronaut.management.endpoint.info.InfoSource;
import io.micronaut.management.endpoint.info.impl.ReactiveInfoAggregator;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Schedulers;
import reactor.test.StepVerifier;

class CoordinationAdapterTests {

	private static final String JOB = "tracking-service";
	private static final Duration WAIT = Duration.ofSeconds(5);

	private HazelcastFederatedLockService locks;
	private FencedLock lock;
	private CountDownLatch released;
	private ReentrantLock ownerCheckedLock;

	private void setUpLocks() {
		var hazelcast = mock(HazelcastInstance.class);
		var cpSubsystem = mock(CPSubsystem.class);
		lock = mock(FencedLock.class);
		released = new CountDownLatch(1);
		ownerCheckedLock = new ReentrantLock();

		when(hazelcast.getCPSubsystem()).thenReturn(cpSubsystem);
		when(cpSubsystem.getLock(JOB)).thenReturn(lock);
		when(lock.tryLock()).thenAnswer(call -> ownerCheckedLock.tryLock());
		doAnswer(call -> {
			ownerCheckedLock.unlock();
			released.countDown();
			return null;
		}).when(lock).unlock();
		locks = new HazelcastFederatedLockService(hazelcast);
	}

	@Test
	void skipsContendingWorkAndReleasesAfterCancellationAndErrors() throws InterruptedException {
		setUpLocks();
		var started = new CountDownLatch(1);
		var blockingJob = locks.runIfAcquired(JOB, Mono.<String>never()
			.doOnSubscribe(subscription -> started.countDown())).subscribe();

		try {
			assertTrue(started.await(WAIT.toMillis(), TimeUnit.MILLISECONDS));
			StepVerifier.create(locks.runIfAcquired(JOB, Mono.error(new AssertionError("Busy job subscribed"))))
				.expectComplete()
				.verify(WAIT);
		} finally {
			blockingJob.dispose();
		}

		assertTrue(released.await(WAIT.toMillis(), TimeUnit.MILLISECONDS));

		var workError = new IllegalStateException("work failed");
		StepVerifier.create(locks.runIfAcquired(JOB, Mono.error(workError).publishOn(Schedulers.parallel())))
			.expectErrorMatches(failure -> failure == workError)
			.verify(WAIT);

		StepVerifier.create(locks.runIfAcquired(JOB, Mono.just("next run")))
			.expectNext("next run")
			.expectComplete()
			.verify(WAIT);

		var backendError = new IllegalStateException("lock backend failed");
		doThrow(backendError).when(lock).tryLock();
		StepVerifier.create(locks.runIfAcquired(JOB, Mono.error(new AssertionError("Job subscribed"))))
			.expectErrorMatches(failure -> failure == backendError)
			.verify(WAIT);
	}

	@Test
	void releasesALockGrantedDuringCancellation() throws InterruptedException {
		setUpLocks();
		var acquiring = new CountDownLatch(1);
		var grant = new Semaphore(0);
		var started = new AtomicBoolean();
		doAnswer(call -> {
			acquiring.countDown();
			grant.acquireUninterruptibly();
			return ownerCheckedLock.tryLock();
		}).when(lock).tryLock();

		var job = locks.runIfAcquired(JOB, Mono.never()
			.doOnSubscribe(subscription -> started.set(true))).subscribe();
		try {
			assertTrue(acquiring.await(WAIT.toMillis(), TimeUnit.MILLISECONDS));
		} finally {
			job.dispose();
			grant.release();
		}

		assertTrue(released.await(WAIT.toMillis(), TimeUnit.MILLISECONDS));
		assertFalse(started.get());
	}

	@Test
	void localLocksKeepTheHazelcastRosterLifecycleAndInfoShape() {
		try (var context = ApplicationContext.builder()
			.environments(Environment.TEST)
			.environmentPropertySource(false)
			.eventsEnabled(false)
			.eagerBeansEnabled(false)
			.properties(Map.of("dcb.federation.lock-provider", "local"))
			.start()) {
			assertSame(context.getBean(FederatedLockService.class, Qualifiers.byName("local")),
				context.getBean(FederatedLockService.class));
			var registry = assertInstanceOf(HazelcastNodePresenceRegistry.class, context.getBean(NodePresenceRegistry.class));
			var hazelcast = context.getBean(HazelcastInstance.class, Qualifiers.byName("hazelcastInstance"));
			IMap<String, Map<String, String>> nodes = hazelcast.getMap("DCBNodes");
			var infoSource = new DcbInfoSource(new IngestSourcesProvider[0], new AppConfig(), registry);

			registry.registerLocalNode(false);
			var registered = registry.listNodes().single().block(WAIT);
			var nodeId = registered.id().toString();
			var fields = Map.of("name", registered.name(), "nodeStart", registered.nodeStart(),
				"scheduledTasks", "false");
			assertEquals(fields, nodes.get(nodeId));
			assertEquals(Map.of(nodeId, fields), infoNodes(infoSource));

			// The surviving member evicts the departed entry on the next heartbeat.
			nodes.put(UUID.randomUUID().toString(), nodes.get(nodeId));
			registry.heartbeatLocalNode();
			var heartbeat = registry.listNodes().single().block(WAIT);
			assertEquals(registered.id(), heartbeat.id());
			assertTrue(heartbeat.lastHeartbeat().isPresent());

			registry.deregisterLocalNode();
			assertEquals(Map.of(), infoNodes(infoSource));
		}
	}

	private Object infoNodes(DcbInfoSource infoSource) {
		return Mono.from(new ReactiveInfoAggregator().aggregate(new InfoSource[] {infoSource}))
			.block(WAIT).get("dcbNodes");
	}
}
