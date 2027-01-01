package org.olf.dcb.coordination.adapter.postgres;

import static org.awaitility.Awaitility.await;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.Test;
import org.olf.dcb.coordination.FederatedLockService;
import org.olf.dcb.coordination.NodePresenceRegistry;
import org.olf.dcb.storage.postgres.PostgresJobLockStore;
import org.olf.dcb.storage.postgres.PostgresNodePresenceStore;
import org.olf.dcb.test.DcbTest;
import org.olf.dcb.test.TransactionSql;

import io.micronaut.context.annotation.Property;
import io.micronaut.context.env.Environment;
import io.micronaut.core.type.Argument;
import io.micronaut.http.HttpRequest;
import io.micronaut.http.client.HttpClient;
import io.micronaut.http.client.annotation.Client;
import jakarta.inject.Inject;
import reactor.core.Disposable;
import reactor.core.publisher.Mono;
import reactor.core.publisher.Sinks;
import reactor.test.StepVerifier;

@DcbTest
@Property(name = "dcb.federation.lock-provider", value = "postgres")
@Property(name = "dcb.federation.presence-provider", value = "postgres")
@Property(name = "dcb.scheduled-tasks.enabled", value = "false")
class PostgresCoordinationTests {

	private static final String JOB = "tracking-service";
	private static final String OTHER_JOB = "availability-job";
	private static final Duration WAIT = Duration.ofSeconds(15);

	@Inject FederatedLockService locks;
	@Inject PostgresJobLockStore lockStore;
	@Inject NodePresenceRegistry registry;
	@Inject PostgresNodePresenceStore presenceStore;
	@Inject TransactionSql sql;
	@Inject Environment environment;
	@Inject @Client("/") HttpClient client;

	@Test
	void jobsShareOneSessionAndStopTogetherIfItIsLost() throws InterruptedException {
		assertInstanceOf(PostgresFederatedLockService.class, locks);
		var peer = new PostgresFederatedLockService(lockStore);
		try (var first = hold(JOB); var other = hold(OTHER_JOB)) {
			var pid = holderPids(1).getFirst();
			assertEquals(List.of(pid), holderPids(5));
			var mustNotRun = Mono.error(new AssertionError("Contending work ran"));
			StepVerifier.create(locks.runIfAcquired(JOB, mustNotRun)).expectComplete().verify(WAIT);
			StepVerifier.create(peer.runIfAcquired(JOB, mustNotRun)).expectComplete().verify(WAIT);

			first.close();
			await().atMost(WAIT).until(() -> holderPids(1).isEmpty());
			assertEquals(List.of(pid), holderPids(5));

			var workError = new IllegalStateException("work failed");
			StepVerifier.create(peer.runIfAcquired(JOB, Mono.error(workError)))
				.expectErrorMatches(error -> error == workError).verify(WAIT);
			assertTrue(holderPids(1).isEmpty());

			try (var restarted = hold(JOB)) {
				assertEquals(List.of(pid), holderPids(1));
				assertEquals(List.of(true), sql.column("select pg_terminate_backend($1)", Boolean.class, pid));
				assertStopped(restarted, JOB);
				assertStopped(other, OTHER_JOB);
			}
		} finally {
			peer.shutdown();
		}

		assertEquals("recovered", locks.runIfAcquired(JOB, Mono.just("recovered")).single().block(WAIT));
		assertTrue(holderPids(1).isEmpty());
		assertTrue(holderPids(5).isEmpty());
	}

	private record RunningJob(Disposable subscription, CountDownLatch cancelled, Sinks.One<Throwable> failure)
		implements AutoCloseable {
		@Override
		public void close() {
			subscription.dispose();
		}
	}

	private RunningJob hold(String key) throws InterruptedException {
		var started = new CountDownLatch(1);
		var cancelled = new CountDownLatch(1);
		var failure = Sinks.<Throwable>one();
		var subscription = locks.runIfAcquired(key, Mono.never()
			.doOnSubscribe(ignored -> started.countDown())
			.doOnCancel(cancelled::countDown))
			.subscribe(ignored -> { }, failure::tryEmitValue);
		if (!started.await(WAIT.toMillis(), TimeUnit.MILLISECONDS)) {
			subscription.dispose();
			throw new AssertionError("Job did not acquire lock for " + key);
		}
		return new RunningJob(subscription, cancelled, failure);
	}

	private static void assertStopped(RunningJob job, String key) throws InterruptedException {
		assertTrue(job.failure().asMono().block(WAIT).getMessage().contains(key));
		assertTrue(job.cancelled().await(WAIT.toMillis(), TimeUnit.MILLISECONDS));
	}

	@Test
	void infoShowsLiveReplicasAndHeartbeatsCanRestoreAPrunedNode() {
		assertInstanceOf(PostgresNodePresenceRegistry.class, registry);
		var local = registry.listNodes().single().block(WAIT);
		assertFalse(local.scheduledTasks());
		var peer = new PostgresNodePresenceRegistry(presenceStore, environment);
		try {
			peer.registerLocalNode(true);
			var remote = registry.listNodes().filter(node -> !node.id().equals(local.id())).single().block(WAIT);
			var remoteId = remote.id().toString();
			assertEquals(Map.of("name", remote.name(), "nodeStart", remote.nodeStart(), "scheduledTasks", "true"),
				infoNodes().get(remoteId));

			sql.run(Map.of(), "update dcb_node_presence set expires_at = now() where node_id = '%s'".formatted(remote.id()));
			assertFalse(infoNodes().containsKey(remoteId));
			registry.heartbeatLocalNode();
			assertEquals(List.of(0L), sql.column("select count(*) from dcb_node_presence where node_id = $1",
				Long.class, remote.id()));

			peer.heartbeatLocalNode();
			var heartbeat = registry.listNodes().filter(node -> node.id().equals(remote.id())).single().block(WAIT);
			assertTrue(heartbeat.lastHeartbeat().isPresent());
			assertEquals(Map.of("name", remote.name(), "nodeStart", remote.nodeStart(), "scheduledTasks", "true",
				"lastHeartbeat", Long.toString(heartbeat.lastHeartbeat().orElseThrow().toEpochMilli())),
				infoNodes().get(remoteId));
			assertEquals(List.of(true), sql.column("""
				select expires_at - last_heartbeat_at = interval '15 minutes'
				from dcb_node_presence where node_id = $1
				""", Boolean.class, remote.id()));
		} finally {
			peer.deregisterLocalNode();
		}
		assertEquals(List.of(local.id()), registry.listNodes().map(node -> node.id()).collectList().block(WAIT));
	}

	private List<Integer> holderPids(int key) {
		return sql.column("""
			select pid from pg_locks
			where locktype = 'advisory' and classid = cast($1 as oid) and objid = cast($2 as oid) and objsubid = 2 and granted
			""", Integer.class, 0x4443424A, key);
	}

	private Map<?, ?> infoNodes() {
		return assertInstanceOf(Map.class, client.toBlocking()
			.retrieve(HttpRequest.GET("/info"), Argument.mapOf(String.class, Object.class)).get("dcbNodes"));
	}
}
