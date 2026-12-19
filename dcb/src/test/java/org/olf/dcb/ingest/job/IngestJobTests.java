package org.olf.dcb.ingest.job;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.TestInstance.Lifecycle.PER_CLASS;

import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Map;
import java.util.UUID;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.marc4j.marc.MarcFactory;
import org.olf.dcb.core.audit.ProcessAuditService;
import org.olf.dcb.core.interaction.koha.KohaHostLmsClient;
import org.olf.dcb.core.interaction.koha.KohaOaiPmhIngestSource;
import org.olf.dcb.core.model.DataHostLms;
import org.olf.dcb.dataimport.SourceImportProperties;
import org.olf.dcb.dataimport.job.SourceRecordImportChunk;
import org.olf.dcb.dataimport.job.SourceRecordService;
import org.olf.dcb.dataimport.job.model.SourceRecord;
import org.olf.dcb.dataimport.job.model.SourceRecord.ProcessingStatus;
import org.olf.dcb.storage.HostLmsRepository;
import org.olf.dcb.test.DcbTestContainerContextBuilder;

import io.micrometer.core.instrument.MeterRegistry;
import io.micronaut.data.r2dbc.transaction.R2dbcReactorTransactionOperations;
import io.micronaut.json.tree.JsonNode;
import io.micronaut.serde.ObjectMapper;
import io.micronaut.test.extensions.junit5.annotation.MicronautTest;
import io.micronaut.test.support.TestPropertyProvider;
import jakarta.inject.Inject;
import reactor.core.publisher.Mono;
import services.k_int.interaction.oaipmh.OaiRecord;

@MicronautTest(transactional = false, startApplication = false,
	environments = "ingest-job-integration", deduceEnvironment = false,
	contextBuilder = IngestJobTests.ContextBuilder.class)
@TestInstance(PER_CLASS)
class IngestJobTests implements TestPropertyProvider {
	private static final Duration TIMEOUT = Duration.ofSeconds(30);

	@Inject private IngestJob ingestJob;
	@Inject private SourceRecordService sources;
	@Inject private SourceImportProperties sourceImportProperties;
	@Inject private HostLmsRepository hosts;
	@Inject private R2dbcReactorTransactionOperations transactions;
	@Inject private ObjectMapper objectMapper;
	@Inject private MeterRegistry meterRegistry;

	// The ingest job is left out of the test environment; this context has it, with no scheduled runs
	public static class ContextBuilder extends DcbTestContainerContextBuilder {
		public ContextBuilder() {
			deduceEnvironment(false);
		}
	}

	@Override
	public Map<String, String> getProperties() {
		return Map.of("dcb.scheduled-tasks.enabled", "false");
	}

	@AfterEach
	void resetSourceImportSettings() {
		sourceImportProperties.setSkipUnchangedRecords(false);
	}

	@Test
	void aRecordHarvestedAgainWhileItIsIngestedIsStillToBeIngested() throws Exception {
		sourceImportProperties.setSkipUnchangedRecords(true);
		final var host = createHost();
		final var firstVersion = source(host.getId(), "1", "First title", Instant.now().minus(1, ChronoUnit.HOURS));

		save(firstVersion);

		// The ingest reads the first version
		final var operation = ingestJob.createOperation(read(firstVersion)).block(TIMEOUT);

		// The harvest stores a second version before the ingest has finished with the first
		final var secondVersion = source(host.getId(), "1", "Second title", Instant.now());
		importPage(secondVersion, true);

		final var committed = meterRegistry.get("dcb.ingest.records.committed").counter();
		final double previous = committed.count();
		process(operation);

		final var stored = read(secondVersion);

		assertEquals(ProcessingStatus.PROCESSING_REQUIRED, stored.getProcessingState(),
			"The second version has not been ingested, so it must not be marked processed");
		assertTrue(stored.getLastFetched().isAfter(firstVersion.getLastFetched()),
			"The second version is the one stored");
		assertEquals(secondVersion.getSourceRecordData(), stored.getSourceRecordData());
		assertEquals(previous, committed.count(), "The pending version has no committed outcome");
	}

	@Test
	void anIdenticalDeltaKeepsTheSuccessfulOutcomeAndVersion() throws Exception {
		sourceImportProperties.setSkipUnchangedRecords(true);
		final var original = importAndIngestRecord();
		final var refetched = refetch(original);

		importPage(refetched, true);

		final var stored = read(original);
		assertEquals(ProcessingStatus.SUCCESS, stored.getProcessingState());
		assertEquals(original.getLastProcessed(), stored.getLastProcessed());
		assertEquals(original.getLastFetched(), stored.getLastFetched());
		assertFalse(ingestJob.fetchPage().block(TIMEOUT).stream()
			.anyMatch(record -> record.getId().equals(original.getId())));
	}

	@Test
	void aDeltaQueuesAnIdenticalRecordWhenSkippingIsDisabled() throws Exception {
		assertFalse(sourceImportProperties.isSkipUnchangedRecords());
		final var original = importAndIngestRecord();
		final var refetched = refetch(original);

		importPage(refetched, true);

		assertEquals(ProcessingStatus.PROCESSING_REQUIRED, read(original).getProcessingState());
	}

	@Test
	void aFullHarvestQueuesAnIdenticalRecordEvenWithSkippingEnabled() throws Exception {
		sourceImportProperties.setSkipUnchangedRecords(true);
		final var original = importAndIngestRecord();
		final var refetched = refetch(original);

		importPage(refetched, false);

		assertEquals(ProcessingStatus.PROCESSING_REQUIRED, read(original).getProcessingState());
	}

	@Test
	void aDeltaQueuesADeletionAndRetriesAnIdenticalFailedRecord() throws Exception {
		sourceImportProperties.setSkipUnchangedRecords(true);
		final var original = importAndIngestRecord();
		final var deletion = new OaiRecord(
			new OaiRecord.Header(original.getRemoteId(), original.getLastFetched(), null, "deleted"), null);
		final var deleted = refetch(original).toBuilder()
			.sourceRecordData(objectMapper.writeValueToTree(deletion)).build();

		importPage(deleted, true);

		final var queued = read(original);
		assertEquals(ProcessingStatus.PROCESSING_REQUIRED, queued.getProcessingState());
		assertEquals("deleted", queued.getSourceRecordData().get("header").get("status").getStringValue());
		transactions.withTransactionMono(status -> sources.updateProcessingInformation(
			queued.getId(), Instant.now(), ProcessingStatus.FAILURE, "Transient failure")).block(TIMEOUT);

		importPage(refetch(deleted), true);

		final var retried = read(original);
		assertEquals(ProcessingStatus.PROCESSING_REQUIRED, retried.getProcessingState());
		assertNull(retried.getLastProcessed());
		assertNull(retried.getProcessingInformation());
	}

	@Test
	void aRecordNotHarvestedAgainIsMarkedProcessed() throws Exception {
		final var host = createHost();
		final var onlyVersion = source(host.getId(), "2", "Only title", Instant.now());

		save(onlyVersion);

		final var pending = meterRegistry.get("dcb.ingest.pending.at.poll").gauge();
		final var page = ingestJob.fetchPage().block(TIMEOUT);
		assertTrue(page.stream().anyMatch(record -> record.getId().equals(onlyVersion.getId())));
		assertEquals((double) page.size(), pending.value());

		final var operation = ingestJob.createOperation(read(onlyVersion)).block(TIMEOUT);

		final var committed = meterRegistry.get("dcb.ingest.records.committed").counter();
		final double previous = committed.count();
		process(operation);

		assertEquals(ProcessingStatus.SUCCESS, read(onlyVersion).getProcessingState());
		assertEquals(previous + 1, committed.count());
	}

	private void process(IngestOperation operation) {
		final var chunk = IngestJobChunk.builder()
			.jobId(ingestJob.getId())
			.lastChunk(true)
			.checkpoint(JsonNode.createObjectNode(Map.of()))
			.dataEntry(operation)
			.build();

		transactions.withTransactionMono(status -> Mono.from(ingestJob.processChunk(chunk)).then())
			.transform(ProcessAuditService.withNewProcessAudit("ingest"))
			.block(TIMEOUT);
	}

	private void save(SourceRecord source) {
		transactions.withTransactionMono(status -> sources.save(source)).block(TIMEOUT);
	}

	private SourceRecord importAndIngestRecord() throws Exception {
		final var original = source(createHost().getId(), "1", "Original title", Instant.now().minusSeconds(60));
		importPage(original, true);
		process(ingestJob.createOperation(read(original)).block(TIMEOUT));
		return read(original);
	}

	private SourceRecord refetch(SourceRecord stored) {
		return SourceRecord.builder()
			.id(stored.getId())
			.hostLmsId(stored.getHostLmsId())
			.remoteId(stored.getRemoteId())
			.lastFetched(Instant.now())
			.sourceRecordData(stored.getSourceRecordData())
			.build();
	}

	private void importPage(SourceRecord source, boolean incremental) {
		final var chunk = SourceRecordImportChunk.builder()
			.jobId(UUID.randomUUID())
			.lastChunk(true)
			.incremental(incremental)
			.checkpoint(JsonNode.createObjectNode(Map.of()))
			.dataEntry(source)
			.build();
		transactions.withTransactionMono(status -> sources.processChunk(chunk)).block(TIMEOUT);
	}

	private SourceRecord read(SourceRecord source) {
		return transactions.withTransactionMono(status -> sources.getByLocalId(source.getId())).block(TIMEOUT);
	}

	private DataHostLms createHost() {
		return Mono.from(hosts.save(DataHostLms.builder()
			.id(UUID.randomUUID())
			.code("ingest-job-" + UUID.randomUUID().toString().substring(0, 8))
			.name("Ingest job test")
			.lmsClientClass(KohaHostLmsClient.class.getName())
			.ingestSourceClass(KohaOaiPmhIngestSource.class.getName())
			.clientConfig("base-url", "https://ingest-job.invalid")
			.clientConfig("metadata-prefix", "marcxml")
			.build())).block(TIMEOUT);
	}

	private SourceRecord source(UUID hostId, String bibNumber, String title, Instant fetchedAt) throws Exception {
		final var marc = MarcFactory.newInstance();
		final var record = marc.newRecord("00000nam a2200000 a 4500");
		record.addVariableField(marc.newControlField("001", bibNumber));
		record.addVariableField(marc.newDataField("245", '0', '0', "a", title));

		final var remoteId = "oai:ingest-job.invalid:" + hostId + ":" + bibNumber;
		final var oai = new OaiRecord(new OaiRecord.Header(remoteId, fetchedAt, null, null),
			new OaiRecord.Metadata(record));

		return SourceRecord.builder()
			.id(SourceRecord.generateSourceRecordId(hostId, remoteId))
			.hostLmsId(hostId)
			.remoteId(remoteId)
			.lastFetched(fetchedAt)
			.sourceRecordData(objectMapper.writeValueToTree(oai))
			.build();
	}
}
