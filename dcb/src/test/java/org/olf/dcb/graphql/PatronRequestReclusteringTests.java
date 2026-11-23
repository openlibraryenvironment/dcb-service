package org.olf.dcb.graphql;

import static java.util.UUID.randomUUID;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.olf.dcb.core.model.PatronRequest.Status.FINALISED;

import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.olf.dcb.core.clustering.RecordClusteringService;
import org.olf.dcb.core.clustering.model.ClusterRecord;
import org.olf.dcb.core.model.BibRecord;
import org.olf.dcb.core.model.PatronRequest;
import org.olf.dcb.core.svc.BibRecordService;
import org.olf.dcb.storage.BibRepository;
import org.olf.dcb.storage.ClusterRecordRepository;
import org.olf.dcb.storage.PatronRequestRepository;
import org.olf.dcb.test.DcbTestContainerContextBuilder;

import graphql.ExecutionInput;
import graphql.GraphQL;
import io.micronaut.data.r2dbc.transaction.R2dbcReactorTransactionOperations;
import io.micronaut.test.extensions.junit5.annotation.MicronautTest;
import jakarta.inject.Inject;
import reactor.core.publisher.Mono;

@MicronautTest(transactional = false, startApplication = false,
	contextBuilder = DcbTestContainerContextBuilder.class)
class PatronRequestReclusteringTests {
	private static final Duration TIMEOUT = Duration.ofSeconds(30);

	private final UUID requestId = randomUUID();
	private final UUID originalClusterId = randomUUID();
	private final UUID replacementClusterId = randomUUID();
	private final UUID originalBibId = randomUUID();
	private final UUID replacementBibId = randomUUID();
	private final UUID sourceSystemId = randomUUID();

	@Inject private GraphQL graphQL;
	@Inject private PatronRequestRepository requests;
	@Inject private ClusterRecordRepository clusters;
	@Inject private BibRecordService bibRecords;
	@Inject private BibRepository bibs;
	@Inject private RecordClusteringService clustering;
	@Inject private R2dbcReactorTransactionOperations transactions;

	@AfterEach
	void deleteTestRecords() {
		Mono.from(requests.delete(requestId))
			.then(Mono.from(bibs.delete(originalBibId)))
			.then(Mono.from(bibs.delete(replacementBibId)))
			.then(Mono.from(clusters.delete(originalClusterId)))
			.then(Mono.from(clusters.delete(replacementClusterId)))
			.block(TIMEOUT);
	}

	@Test
	void servesTheCurrentClusterIdAndTitleAfterTheRequestedClusterIsRetired() {
		final var original = saveCluster(originalClusterId, originalBibId, "The original catalogue title");
		final var replacement = saveCluster(replacementClusterId, replacementBibId, "The revised catalogue title");

		Mono.from(requests.save(PatronRequest.builder()
			.id(requestId)
			.bibClusterId(original.getId())
			.status(FINALISED)
			.build())).block(TIMEOUT);

		transactions.withTransactionMono(status -> bibRecords.moveBetweenClusterRecords(List.of(original), replacement))
			.block(TIMEOUT);
		clustering.disperseAndRecluster(original.getId()).block(TIMEOUT);

		final var result = graphQL.execute(ExecutionInput.newExecutionInput()
			.query("""
				query($requestFilter: String!) {
				  patronRequests(query: $requestFilter) {
				    content { bibClusterId clusterRecord { id title } }
				  }
				}
				""")
			.variables(Map.of("requestFilter", "id:" + requestId))
			.graphQLContext(Map.of("roles", List.of("CONSORTIUM_ADMIN")))
			.build());

		assertTrue(result.getErrors().isEmpty(), () -> result.getErrors().toString());
		final Map<String, Map<String, List<Map<String, Object>>>> data = result.getData();
		assertEquals(List.of(Map.of(
			"bibClusterId", replacement.getId().toString(),
			"clusterRecord", Map.of("id", replacement.getId().toString(), "title", replacement.getTitle()))),
			data.get("patronRequests").get("content"));
	}

	private ClusterRecord saveCluster(UUID clusterId, UUID bibId, String title) {
		final var cluster = Mono.from(clusters.save(ClusterRecord.builder()
			.id(clusterId)
			.selectedBib(bibId)
			.title(title)
			.build())).block(TIMEOUT);
		bibRecords.saveOrUpdate(BibRecord.builder()
			.id(bibId)
			.sourceSystemId(sourceSystemId)
			.sourceRecordId(bibId.toString())
			.title(title)
			.contributesTo(cluster)
			.build()).block(TIMEOUT);
		return cluster;
	}
}
