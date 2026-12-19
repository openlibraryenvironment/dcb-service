package org.olf.dcb.core.clustering;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Duration;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.olf.dcb.core.audit.ProcessAuditService;
import org.olf.dcb.core.audit.model.ProcessAuditLogEntry;
import org.olf.dcb.core.clustering.matching.MatchpointService;
import org.olf.dcb.core.clustering.model.ClusterRecord;
import org.olf.dcb.core.clustering.model.MatchPoint;
import org.olf.dcb.core.model.BibIdentifier;
import org.olf.dcb.core.model.BibRecord;
import org.olf.dcb.ingest.IngestService;
import org.olf.dcb.storage.BibIdentifierRepository;
import org.olf.dcb.storage.BibRepository;
import org.olf.dcb.storage.ClusterRecordRepository;
import org.olf.dcb.test.DcbTestContainerContextBuilder;
import org.olf.dcb.test.TransactionSql;

import io.micrometer.core.instrument.MeterRegistry;
import io.micronaut.data.r2dbc.transaction.R2dbcReactorTransactionOperations;
import io.micronaut.test.extensions.junit5.annotation.MicronautTest;
import jakarta.inject.Inject;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

@MicronautTest(transactional = false, startApplication = false,
	contextBuilder = DcbTestContainerContextBuilder.class)
class LowConfidenceClusteringIntegrationTests {
	private static final Duration TIMEOUT = Duration.ofSeconds(30);

	@Inject private DefaultRecordClusteringService clustering;
	@Inject private MatchpointService matchpoints;
	@Inject private BibRepository bibs;
	@Inject private BibIdentifierRepository identifiers;
	@Inject private ClusterRecordRepository clusters;
	@Inject private R2dbcReactorTransactionOperations transactions;
	@Inject private ProcessAuditService audit;
	@Inject private TransactionSql sql;
	@Inject private MeterRegistry meterRegistry;

	@Test
	void joinsAPeerClusterWhenOnlyLowConfidencePointsMatch() {
		var title = "The missing candidate lookup";
		var isbn = "9780140328721";
		var peer = createBib(title, isbn, newCluster(title));
		var incoming = createBib(title, isbn, null);

		var ownPoints = transactions.withTransactionMono(status ->
			clustering.generateMatchPoints(incoming).collectList()).block(TIMEOUT);
		assertEquals(Set.of("ISBN-N", "BLOCKING_TITLE"), ownPoints.stream()
			.map(MatchPoint::getDomain).collect(Collectors.toSet()));
		assertEquals(Set.of(incoming.getId()), bibIds(ownPoints));
		assertEquals(Set.of(peer.getId()), bibIds(peerHits(incoming, ownPoints)));

		var savedCluster = cluster(incoming);

		assertEquals(peer.getContributesTo().getId(), savedCluster,
			"The normal clustering path must join the peer's cluster using the two low-confidence hits");
	}

	@Test
	void oneLowConfidenceMatchWithoutTitleEvidenceKeepsBibsSeparate() {
		assertSeparateWithoutTitle(List.of("9780374533557"));
	}

	@Test
	void threeLowConfidenceMatchesWithoutTitleEvidenceKeepBibsSeparate() {
		assertSeparateWithoutTitle(List.of("9780062316097", "9780140449136", "9780140449143"));
	}

	@Test
	void auditsEachLowConfidenceCandidateOnceAcrossMatchPages() {
		// Three hits per bib split candidates across 500-row pages. Distinct titles keep
		// every comparison in play, so each batch must write its audit on the same connection.
		var isbns = List.of("9780261102354", "9780261102361", "9780261102378");
		var peer = createBib("Quantum mechanics", isbns, newCluster("Quantum mechanics"));
		copies(peer, 499, false, IngestService.getProcessVersion());
		var incoming = createBib("Gardening with roses", isbns, null);

		assertNotEquals(peer.getContributesTo().getId(), cluster(incoming));
		var comparisons = audits(incoming, "One or more low confidence matches with bib");
		assertEquals(500, comparisons.size());
		assertEquals(500, Set.copyOf(comparisons).size());
	}

	private void assertSeparateWithoutTitle(List<String> isbns) {
		var peerTitle = "Quantum mechanics " + isbns.size();
		var peerCluster = newCluster(peerTitle);
		var peer = createBib(peerTitle, isbns, peerCluster);
		var incoming = createBib("Gardening with roses " + isbns.size(), isbns, null);

		var ownPoints = transactions.withTransactionMono(status ->
			clustering.generateMatchPoints(incoming).collectList()).block(TIMEOUT);
		var hits = peerHits(incoming, ownPoints);
		assertEquals(Set.of(peer.getId()), bibIds(hits));
		assertEquals(Set.of("ISBN-N"), hits.stream().map(MatchPoint::getDomain).collect(Collectors.toSet()));
		assertEquals(isbns.size(), hits.stream().map(MatchPoint::getValue).distinct().count());
		assertNotEquals(peerCluster.getId(), cluster(incoming));
	}

	@Test
	void secondaryComparisonSkipsTheAlreadyMatchedClusterAndReturnsAllOtherPeers() {
		var title = "The inverted secondary filter";
		var isbn = "9780307476463";
		var alreadyMatched = newCluster(title);
		var firstUnmatched = newCluster(title);
		var secondUnmatched = newCluster(title);
		var matchedPeer = createBib(title, isbn, alreadyMatched);
		var firstUnmatchedPeer = createBib(title, isbn, firstUnmatched);
		var secondUnmatchedPeer = createBib(title, isbn, secondUnmatched);
		var incoming = createBib(title, isbn, null);

		var ownPoints = transactions.withTransactionMono(status ->
			clustering.generateMatchPoints(incoming).collectList()).block(TIMEOUT);
		var hits = peerHits(incoming, ownPoints);
		for (var peer : List.of(matchedPeer, firstUnmatchedPeer, secondUnmatchedPeer)) {
			assertEquals(Set.of("ISBN-N", "BLOCKING_TITLE"), hits.stream()
				.filter(hit -> hit.getBibId().equals(peer.getId()))
				.map(MatchPoint::getDomain).collect(Collectors.toSet()));
		}

		// Feed real hits directly to exercise exclusion and multi-bib loading independently of the lookup.
		var matches = secondaryMatches(incoming, hits, List.of(alreadyMatched));
		assertEquals(2, matches.size());
		assertEquals(Set.of(firstUnmatched.getId(), secondUnmatched.getId()), Set.copyOf(matches));
	}

	// Streaming straight into audit inserts on the same connection stalled at 448 rows.
	// createBib persists the incoming bib's own point too, so the query returns one more row than peers.
	@ParameterizedTest
	@ValueSource(ints = {446, 447, 448, 449, 1_000, 10_000})
	void joinsThePeerClusterWhenManyBibsShareAHighConfidenceIdentifier(int peers) {
		var lccn = "many-" + UUID.randomUUID();
		var peer = createBib("Widely shared serial", "LCCN", List.of(lccn), newCluster("Widely shared serial"));
		copies(peer, peers - 1, false, IngestService.getProcessVersion());
		var incoming = createBib("Widely shared serial newcomer", "LCCN", List.of(lccn), null);

		var matchPages = meterRegistry.get("dcb.clustering.match.page.rows").tag("trigger", "ingest").summary();
		long previousPages = matchPages.count();
		double previousRows = matchPages.totalAmount();
		assertEquals(peer.getContributesTo().getId(), cluster(incoming));
		assertTrue(matchPages.count() - previousPages >= Math.ceilDiv((long) peers, 500));
		assertTrue(matchPages.totalAmount() - previousRows >= peers);
		var expected = sql.column("select id from bib_record where source_system_id = $1", UUID.class,
			peer.getSourceSystemId()).stream().map(id -> matchMessage(id, lccn)).sorted().toList();
		assertEquals(peers, expected.size());
		// The query returns bib IDs in order. The audit API orders by timestamp, which can tie at
		// PostgreSQL's microsecond precision, so compare equal timestamps in message order.
		var entries = audit.getProcessAudits(incoming.getId())
			.sort(Comparator.comparing(ProcessAuditLogEntry::getTimestamp).thenComparing(ProcessAuditLogEntry::getMessage))
			.collectList().block(TIMEOUT);
		assertEquals(1, entries.stream().map(ProcessAuditLogEntry::getProcessId).distinct().count());
		assertEquals("Matched single cluster [%s]".formatted(peer.getContributesTo().getId()), entries.getLast().getMessage());
		assertEquals(expected, entries.stream().limit(entries.size() - 1).map(ProcessAuditLogEntry::getMessage).toList());

		// PostgreSQL's xmin identifies the transaction and cmin the command within it.
		var commands = sql.column("""
			select count(distinct cmin::text) filter (where message like 'High confidence match%')
			from process_audit_log_entry where subject_id = $1 group by xmin::text""", Long.class, incoming.getId());
		assertEquals(List.of(Math.ceilDiv((long) peers, 500)), commands);
	}

	@ParameterizedTest
	@ValueSource(ints = {100, 1_000})
	void ignoresManyOutdatedClustersAndJoinsTheCurrentOne(int count) {
		var lccn = "outdated-" + UUID.randomUUID();
		var peer = createBib("Outdated serial", "LCCN", List.of(lccn), newCluster("Outdated serial"));
		copies(peer, count, true, IngestService.getProcessVersion() - 1);
		var incoming = createBib("Outdated serial newcomer", "LCCN", List.of(lccn), null);

		assertEquals(peer.getContributesTo().getId(), cluster(incoming));
		var expected = sql.column("select contributes_to from bib_record where source_system_id = $1 and id <> $2",
			UUID.class, peer.getSourceSystemId(), peer.getId()).stream()
			.map(id -> "Cluster [%s] contains outdated bibs, flag for reprocessing and ignore match at this time".formatted(id))
			.sorted().toList();
		assertEquals(count, expected.size());
		assertEquals(expected, audits(incoming, "Cluster ["));
	}

	@Test
	void mergesManyCurrentClustersIntoTheOneWithMostMatchingBibs() {
		var lccn = "merge-" + UUID.randomUUID();
		var peer = createBib("Serial to keep", "LCCN", List.of(lccn), newCluster("Serial to keep"));
		copies(peer, 1, false, IngestService.getProcessVersion());
		copies(peer, 500, true, IngestService.getProcessVersion());
		var incoming = createBib("New serial", "LCCN", List.of(lccn), null);

		assertEquals(peer.getContributesTo().getId(), cluster(incoming));
		assertEquals(502, audits(incoming, "High confidence match").size());
		assertEquals(List.of(peer.getContributesTo().getId()), sql.column(
			"select distinct contributes_to from bib_record where source_system_id = $1",
			UUID.class, peer.getSourceSystemId()));
	}

	@Test
	void auditsBothIdentifiersOfOneBibButCountsItOnlyOnceInClusterSelection() {
		var first = "first-" + UUID.randomUUID();
		var second = "second-" + UUID.randomUUID();
		var peer = createBib("Two identifiers", "LCCN", List.of(first, second), newCluster("Two identifiers"));
		var current = newCluster("Current");
		var other = createBib("One identifier", "LCCN", List.of(first), current);
		var incoming = createBib("New edition", "LCCN", List.of(first, second), current);

		// Each cluster has one matching bib, so the current cluster wins the tie.
		assertEquals(current.getId(), cluster(incoming));
		assertEquals(List.of(matchMessage(peer.getId(), first), matchMessage(peer.getId(), second),
			matchMessage(other.getId(), first)).stream().sorted().toList(), audits(incoming, "High confidence match"));
	}

	@Test
	void rollingBackClusteringRestoresThePreviousAuditAndDiscardsAllNewMatches() {
		var lccn = "rollback-" + UUID.randomUUID();
		var peer = createBib("Serial", "LCCN", List.of(lccn), newCluster("Serial"));
		copies(peer, 999, false, IngestService.getProcessVersion());
		var incoming = createBib("New serial", "LCCN", List.of(lccn), null);
		transactions.withTransactionMono(status -> audit.auditMessage("Previous audit")
			.transform(ProcessAuditService.withNewProcessAudit("low-match-test",
				context -> context.processSubject(incoming.getId())))).block(TIMEOUT);

		var failure = new IllegalStateException("Failed after clustering");
		var attempt = transactions.withTransactionMono(status -> clustering.clusterBib(incoming)
			.transform(ProcessAuditService.withNewProcessAudit("low-match-test"))
			.flatMap(bib -> audit.getProcessAudits(bib.getId()).collectList())
			.doOnNext(entries -> {
				assertEquals(1_001, entries.size());
				assertTrue(entries.stream().noneMatch(entry -> entry.getMessage().equals("Previous audit")));
			})
			.then(Mono.error(failure)));
		assertSame(failure, assertThrows(IllegalStateException.class, () -> attempt.block(TIMEOUT)));

		assertEquals(List.of("Previous audit"), audits(incoming, ""));
		assertNull(Mono.from(bibs.findContributesToById(incoming.getId())).block(TIMEOUT));
	}

	private List<UUID> secondaryMatches(BibRecord incoming, List<MatchPoint> hits, List<ClusterRecord> alreadyMatched) {
		return transactions.withTransactionMono(status -> clustering.doExtraProcessing(incoming, hits, alreadyMatched)
			.transform(ProcessAuditService.withNewProcessAudit("low-match-test",
				context -> context.processSubject(incoming.getId())))
			.map(ClusterRecord::getId).collectList()).block(TIMEOUT);
	}

	private UUID cluster(BibRecord incoming) {
		var savedCluster = transactions.withTransactionMono(status ->
			Mono.from(clustering.clusterBib(incoming)
				.transform(ProcessAuditService.withNewProcessAudit("low-match-test")))
				.map(bib -> bib.getContributesTo().getId())).block(TIMEOUT);
		assertNotNull(savedCluster);
		assertEquals(savedCluster, Mono.from(bibs.findContributesToById(incoming.getId()))
			.map(ClusterRecord::getId).block(TIMEOUT));
		return savedCluster;
	}

	private List<MatchPoint> peerHits(BibRecord incoming, List<MatchPoint> ownPoints) {
		var values = ownPoints.stream().map(MatchPoint::getValue).toList();
		return transactions.withTransactionMono(status ->
			matchpoints.getAllCandidateMatchpointHits(incoming, values).collectList()).block(TIMEOUT);
	}

	private Set<UUID> bibIds(List<MatchPoint> points) {
		return points.stream().map(MatchPoint::getBibId).collect(Collectors.toSet());
	}

	private ClusterRecord newCluster(String title) {
		return Mono.from(clusters.save(ClusterRecord.builder().id(UUID.randomUUID()).title(title).build()))
			.block(TIMEOUT);
	}

	private BibRecord createBib(String title, String isbn, ClusterRecord cluster) {
		return createBib(title, List.of(isbn), cluster);
	}

	private BibRecord createBib(String title, List<String> isbns, ClusterRecord cluster) {
		return createBib(title, "ISBN-N", isbns, cluster);
	}

	private BibRecord createBib(String title, String namespace, List<String> values, ClusterRecord cluster) {
		var id = UUID.randomUUID();
		var bib = BibRecord.builder().id(id).sourceSystemId(UUID.randomUUID()).sourceRecordId(id.toString())
			.title(title).blockingTitle(title).derivedType("BOOK").contributesTo(cluster)
			.processVersion(IngestService.getProcessVersion()).build();
		return transactions.withTransactionMono(status -> Mono.<BibRecord>from(bibs.save(bib))
			.flatMap(saved -> Flux.concat(
				Flux.fromIterable(values).concatMap(value -> identifiers.save(identifier(saved, namespace, value))),
				identifiers.save(identifier(saved, "BLOCKING_TITLE", title)))
				.then(Mono.just(saved)))
			.flatMap(saved -> clustering.generateMatchPoints(saved).collectList()
				.flatMap(points -> matchpoints.reconcileMatchPoints(points, saved))
				.thenReturn(saved))).block(TIMEOUT);
	}

	/**
	 * Create {@code count} more bibs with the peer's match points using one insert per table.
	 * Each copy joins the peer's cluster or gets its own cluster at the requested bib process version.
	 */
	private void copies(BibRecord peer, int count, boolean inOwnClusters, int version) {
		sql.run(Map.of(), """
			with copies as (select gen_random_uuid() as bib, gen_random_uuid() as cluster, n from generate_series(1, %d) n),
			clusters as (
				insert into cluster_record (id, title, selected_bib, date_created, date_updated)
				select cluster, 'Copy ' || n, bib, now(), now() from copies where %s),
			bibs as (
				insert into bib_record (id, source_system_id, source_record_id, title, blocking_title, derived_type,
					contributes_to, process_version, date_created, date_updated)
				select c.bib, p.source_system_id, c.bib::text, p.title || ' copy ' || c.n, p.blocking_title || ' copy ' || c.n,
					p.derived_type, %s, %d, now(), now()
				from copies c, bib_record p where p.id = '%s')
			insert into match_point (id, value, bib_id, domain)
			select gen_random_uuid(), m.value, c.bib, m.domain from copies c, match_point m where m.bib_id = '%s'"""
			.formatted(count, inOwnClusters, inOwnClusters ? "c.cluster" : "p.contributes_to",
				version, peer.getId(), peer.getId()));
	}

	private String matchMessage(UUID bibId, String lccn) {
		return "High confidence match with Bib [%s] on [LCCN] = [id:LCCN:%s]".formatted(bibId, lccn);
	}

	private List<String> audits(BibRecord bib, String starting) {
		return audit.getProcessAudits(bib.getId()).map(ProcessAuditLogEntry::getMessage)
			.filter(message -> message.startsWith(starting)).sort().collectList().block(TIMEOUT);
	}

	private BibIdentifier identifier(BibRecord bib, String namespace, String value) {
		return BibIdentifier.builder().id(UUID.randomUUID()).owner(bib).namespace(namespace).value(value).build();
	}
}
