package org.olf.dcb.core.clustering;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

import org.junit.jupiter.api.Test;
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

import io.micronaut.data.r2dbc.transaction.R2dbcReactorTransactionOperations;
import io.micronaut.test.extensions.junit5.annotation.MicronautTest;
import jakarta.inject.Inject;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

@MicronautTest(transactional = false, startApplication = false,
	contextBuilder = DcbTestContainerContextBuilder.class)
class LowConfidenceClusteringIntegrationTests {
	private static final Duration TIMEOUT = Duration.ofSeconds(30);
	// Streamed into an audit insert on the same connection, a select of 448 rows or more never finished
	private static final int MANY = 1_000;

	@Inject private DefaultRecordClusteringService clustering;
	@Inject private MatchpointService matchpoints;
	@Inject private BibRepository bibs;
	@Inject private BibIdentifierRepository identifiers;
	@Inject private ClusterRecordRepository clusters;
	@Inject private R2dbcReactorTransactionOperations transactions;
	@Inject private ProcessAuditService audit;
	@Inject private TransactionSql sql;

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

	@Test
	void joinsThePeerClusterWhenManyBibsShareAHighConfidenceIdentifier() {
		var lccn = "many-" + UUID.randomUUID();
		var peer = createBib("Widely shared serial", "LCCN", List.of(lccn), newCluster("Widely shared serial"));
		copies(peer, MANY - 1, false);
		var firstHundred = String.join(", ", idsOfBibsLike(peer).subList(0, 100));
		var incoming = createBib("Widely shared serial newcomer", "LCCN", List.of(lccn), null);

		assertEquals(peer.getContributesTo().getId(), cluster(incoming));
		assertEquals(List.of("High confidence matches on [LCCN] = [id:LCCN:%s] with [%d] bibs, the first 100 by id: [%s]"
			.formatted(lccn, MANY, firstHundred)), audits(incoming, "High confidence match"));
	}

	@Test
	void ignoresManyOutdatedClustersAndJoinsTheCurrentOne() {
		var lccn = "outdated-" + UUID.randomUUID();
		var peer = createBib("Outdated serial", "LCCN", List.of(lccn), newCluster("Outdated serial"));
		copies(peer, MANY, true);
		var incoming = createBib("Outdated serial newcomer", "LCCN", List.of(lccn), null);

		assertEquals(peer.getContributesTo().getId(), cluster(incoming));
		assertEquals(1, audits(incoming, ("[%d] matched clusters contain outdated bibs; flagged for reprocessing and "
			+ "their matches ignored this time, the first 100 by id: [").formatted(MANY)).size());
	}

	@Test
	void auditsEachMatchOnAValueAHundredBibsShareAndOnceForAValueAHundredAndOneShare() {
		var onHundred = "hundred-" + UUID.randomUUID();
		var onHundredAndOne = "hundred-and-one-" + UUID.randomUUID();
		var shared = newCluster("Boundary serial");
		var hundred = createBib("Boundary serial", "LCCN", List.of(onHundred), shared);
		copies(hundred, 99, false);
		var hundredAndOne = createBib("Boundary serial supplement", "LCCN", List.of(onHundredAndOne), shared);
		copies(hundredAndOne, 100, false);
		var incoming = createBib("Boundary serial newcomer", "LCCN", List.of(onHundred, onHundredAndOne), null);

		assertEquals(shared.getId(), cluster(incoming));
		var expected = new ArrayList<>(idsOfBibsLike(hundred).stream()
			.map(id -> "High confidence match with Bib [%s] on [LCCN] = [id:LCCN:%s]".formatted(id, onHundred)).toList());
		expected.add("High confidence matches on [LCCN] = [id:LCCN:%s] with [101] bibs, the first 100 by id: [%s]"
			.formatted(onHundredAndOne, String.join(", ", idsOfBibsLike(hundredAndOne).subList(0, 100))));
		assertEquals(expected.stream().sorted().toList(), audits(incoming, "High confidence match"));
	}

	@Test
	void auditsEachOfAHundredOutdatedClusters() {
		var lccn = "few-outdated-" + UUID.randomUUID();
		var peer = createBib("Briefly outdated serial", "LCCN", List.of(lccn), newCluster("Briefly outdated serial"));
		copies(peer, 100, true);
		var incoming = createBib("Briefly outdated serial newcomer", "LCCN", List.of(lccn), null);

		assertEquals(peer.getContributesTo().getId(), cluster(incoming));
		var outdated = audits(incoming, "Cluster [");
		assertEquals(100, outdated.size());
		assertTrue(outdated.stream().allMatch(message -> message.matches(
			"Cluster \\[[0-9a-f-]{36}] contains outdated bibs, flag for reprocessing and ignore match at this time")));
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
	 * {@code count} more bibs with the peer's match points, in one insert per table: in the peer's cluster, or each
	 * alone in a cluster of its own and one process version behind.
	 */
	private void copies(BibRecord peer, int count, boolean inOwnOutdatedClusters) {
		sql.run(Map.of(), """
			with copies as (select gen_random_uuid() as bib, gen_random_uuid() as cluster, n from generate_series(1, %d) n),
			clusters as (
				insert into cluster_record (id, title, selected_bib, date_created, date_updated)
				select cluster, 'Copy ' || n, bib, now(), now() from copies where %s),
			bibs as (
				insert into bib_record (id, source_system_id, source_record_id, title, blocking_title, derived_type,
					contributes_to, process_version, date_created, date_updated)
				select c.bib, p.source_system_id, c.bib::text, p.title || ' copy ' || c.n, p.blocking_title || ' copy ' || c.n,
					p.derived_type, %s, p.process_version - %d, now(), now()
				from copies c, bib_record p where p.id = '%s')
			insert into match_point (id, value, bib_id, domain)
			select gen_random_uuid(), m.value, c.bib, m.domain from copies c, match_point m where m.bib_id = '%s'"""
			.formatted(count, inOwnOutdatedClusters, inOwnOutdatedClusters ? "c.cluster" : "p.contributes_to",
				inOwnOutdatedClusters ? 1 : 0, peer.getId(), peer.getId()));
	}

	/** The peer and its copies, as text in text order: the order an audit summary names them in. */
	private List<String> idsOfBibsLike(BibRecord peer) {
		return sql.column("select id::text from bib_record where source_system_id = $1", String.class,
			peer.getSourceSystemId()).stream().sorted().toList();
	}

	private List<String> audits(BibRecord bib, String starting) {
		return audit.getProcessAudits(bib.getId()).map(ProcessAuditLogEntry::getMessage)
			.filter(message -> message.startsWith(starting)).sort().collectList().block(TIMEOUT);
	}

	private BibIdentifier identifier(BibRecord bib, String namespace, String value) {
		return BibIdentifier.builder().id(UUID.randomUUID()).owner(bib).namespace(namespace).value(value).build();
	}
}
