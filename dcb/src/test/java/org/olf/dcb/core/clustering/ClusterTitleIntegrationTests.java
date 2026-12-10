package org.olf.dcb.core.clustering;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.time.Duration;
import java.util.Optional;
import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.olf.dcb.core.audit.ProcessAuditService;
import org.olf.dcb.core.clustering.matching.MatchpointService;
import org.olf.dcb.core.clustering.model.ClusterRecord;
import org.olf.dcb.core.model.BibIdentifier;
import org.olf.dcb.core.model.BibRecord;
import org.olf.dcb.ingest.IngestService;
import org.olf.dcb.storage.BibIdentifierRepository;
import org.olf.dcb.storage.BibRepository;
import org.olf.dcb.storage.ClusterRecordRepository;
import org.olf.dcb.test.DcbTestContainerContextBuilder;

import io.micronaut.data.r2dbc.transaction.R2dbcReactorTransactionOperations;
import io.micronaut.test.extensions.junit5.annotation.MicronautTest;
import jakarta.inject.Inject;
import reactor.core.publisher.Mono;

/**
 * A cluster shows its chosen record's title: set when the record is chosen, and again whenever that record
 * is harvested with a new title. Clusters made before this kept their first record's title for good.
 */
@MicronautTest(transactional = false, startApplication = false,
	contextBuilder = DcbTestContainerContextBuilder.class)
class ClusterTitleIntegrationTests {
	private static final Duration TIMEOUT = Duration.ofSeconds(30);
	private static final String SHORT = "Lighthouses of the northern coast / A. Writer.";
	private static final String FULL = "Lighthouses of the northern coast : a field guide / A. Writer.";

	@Inject private DefaultRecordClusteringService clustering;
	@Inject private MatchpointService matchpoints;
	@Inject private BibRepository bibs;
	@Inject private BibIdentifierRepository identifiers;
	@Inject private ClusterRecordRepository clusters;
	@Inject private R2dbcReactorTransactionOperations transactions;

	@Test
	void shouldTakeTheTitleOfTheRecordItChooses() {
		final var cluster = Mono.from(clusters.save(ClusterRecord.builder().id(UUID.randomUUID()).title(SHORT).build()))
			.block(TIMEOUT);
		final var chosen = createBib(FULL, "9780000000019", cluster);

		transactions.withTransactionMono(status -> clustering.electSelectedBib(cluster, Optional.empty())).block(TIMEOUT);

		final var elected = Mono.from(clusters.findById(cluster.getId())).block(TIMEOUT);

		assertEquals(chosen.getId(), elected.getSelectedBib());
		assertEquals(FULL, elected.getTitle());
	}

	@Test
	void shouldFollowTheChosenRecordWhenItIsHarvestedWithANewTitle() {
		final var bib = createBib(SHORT, "9780000000026", null);
		final var clusterId = cluster(bib);

		assertEquals(SHORT, Mono.from(clusters.findById(clusterId)).block(TIMEOUT).getTitle());

		final var reharvested = Mono.from(bibs.findById(bib.getId())).block(TIMEOUT);
		reharvested.setTitle(FULL);
		Mono.from(bibs.update(reharvested)).block(TIMEOUT);

		assertEquals(clusterId, cluster(reharvested));
		assertEquals(FULL, Mono.from(clusters.findById(clusterId)).block(TIMEOUT).getTitle());
	}

	private UUID cluster(BibRecord bib) {
		return transactions.withTransactionMono(status ->
			Mono.from(clustering.clusterBib(bib).transform(ProcessAuditService.withNewProcessAudit("title-test")))
				.map(clustered -> clustered.getContributesTo().getId())).block(TIMEOUT);
	}

	private BibRecord createBib(String title, String isbn, ClusterRecord cluster) {
		final var id = UUID.randomUUID();
		final var bib = BibRecord.builder().id(id).sourceSystemId(UUID.randomUUID()).sourceRecordId(id.toString())
			.title(title).blockingTitle("lighthouses northern coast").derivedType("BOOK").contributesTo(cluster)
			.processVersion(IngestService.getProcessVersion()).build();

		return transactions.withTransactionMono(status -> Mono.<BibRecord>from(bibs.save(bib))
			.flatMap(saved -> Mono.from(identifiers.save(BibIdentifier.builder().id(UUID.randomUUID()).owner(saved)
					.namespace("ISBN-N").value(isbn).build()))
				.thenReturn(saved))
			.flatMap(saved -> clustering.generateMatchPoints(saved).collectList()
				.flatMap(points -> matchpoints.reconcileMatchPoints(points, saved))
				.thenReturn(saved))).block(TIMEOUT);
	}
}
