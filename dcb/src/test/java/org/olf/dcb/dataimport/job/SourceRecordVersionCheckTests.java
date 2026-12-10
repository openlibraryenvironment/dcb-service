package org.olf.dcb.dataimport.job;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.is;
import static org.hamcrest.Matchers.nullValue;
import static org.junit.jupiter.api.TestInstance.Lifecycle.PER_CLASS;
import static org.olf.dcb.dataimport.job.SourceRecordService.INGEST_VERSION_CHECK_ALARM;
import static org.olf.dcb.dataimport.job.model.SourceRecord.ProcessingStatus.PROCESSING_REQUIRED;
import static org.olf.dcb.dataimport.job.model.SourceRecord.ProcessingStatus.SUCCESS;

import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.UUID;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.olf.dcb.core.interaction.koha.KohaHostLmsClient;
import org.olf.dcb.core.interaction.koha.KohaOaiPmhIngestSource;
import org.olf.dcb.core.model.DataHostLms;
import org.olf.dcb.dataimport.job.model.SourceRecord;
import org.olf.dcb.dataimport.job.model.SourceRecord.ProcessingStatus;
import org.olf.dcb.storage.AlarmRepository;
import org.olf.dcb.storage.HostLmsRepository;
import org.olf.dcb.storage.SourceRecordRepository;
import org.olf.dcb.test.DcbTestContainerContextBuilder;

import io.micronaut.data.r2dbc.transaction.R2dbcReactorTransactionOperations;
import io.micronaut.test.extensions.junit5.annotation.MicronautTest;
import io.micronaut.test.support.TestPropertyProvider;
import jakarta.inject.Inject;
import reactor.core.publisher.Mono;

// The ingest beans are left out of the test environment; this is the context IngestJobTests uses for them
@MicronautTest(transactional = false, startApplication = false,
	environments = "ingest-job-integration", deduceEnvironment = false,
	contextBuilder = SourceRecordVersionCheckTests.ContextBuilder.class)
@TestInstance(PER_CLASS)
class SourceRecordVersionCheckTests implements TestPropertyProvider {
	private static final Duration TIMEOUT = Duration.ofSeconds(30);
	// 01:30 in Chicago on the night clocks go back, so in the hour that happens twice
	private static final Instant IN_THE_REPEATED_HOUR = Instant.parse("2026-11-01T06:30:00Z");

	@Inject private SourceRecordService sources;
	@Inject private SourceRecordRepository sourceRecords;
	@Inject private HostLmsRepository hosts;
	@Inject private AlarmRepository alarms;
	@Inject private R2dbcReactorTransactionOperations transactions;

	private DataHostLms host;

	public static class ContextBuilder extends DcbTestContainerContextBuilder {
		public ContextBuilder() {
			deduceEnvironment(false);
		}
	}

	@Override
	public Map<String, String> getProperties() {
		return Map.of("dcb.scheduled-tasks.enabled", "false");
	}

	@BeforeEach
	void beforeEach() {
		Mono.from(alarms.deleteByCode(INGEST_VERSION_CHECK_ALARM)).block(TIMEOUT);
		host = Mono.from(hosts.save(DataHostLms.builder()
			.id(UUID.randomUUID())
			.code("version-check-" + UUID.randomUUID().toString().substring(0, 8))
			.name("Version check test")
			.lmsClientClass(KohaHostLmsClient.class.getName())
			.ingestSourceClass(KohaOaiPmhIngestSource.class.getName())
			.clientConfig("base-url", "https://version-check.invalid")
			.build())).block(TIMEOUT);
	}

	@AfterEach
	void afterEach() {
		Mono.from(alarms.deleteByCode(INGEST_VERSION_CHECK_ALARM)).block(TIMEOUT);
		Mono.from(sourceRecords.deleteAllByHostLmsId(host.getId())).block(TIMEOUT);
		Mono.from(hosts.delete(host.getId())).block(TIMEOUT);
	}

	@Test
	void anOutcomeIsRecordedWithNoAlarmInASessionWhoseTimeZoneRepeatsAnHour() {
		// Act
		final var id = processInSession("America/Chicago", null);

		// Assert
		assertThat(processingState(id), is(SUCCESS));
		assertThat(Mono.from(alarms.findByCode(INGEST_VERSION_CHECK_ALARM)).block(TIMEOUT), nullValue());
	}

	@Test
	void anOutcomeIsRecordedWithNoAlarmWhenTheVersionMatches() {
		// Act
		final var id = processInSession("UTC", null);

		// Assert
		assertThat(processingState(id), is(SUCCESS));
		assertThat(Mono.from(alarms.findByCode(INGEST_VERSION_CHECK_ALARM)).block(TIMEOUT), nullValue());
	}

	@Test
	void aRecordHarvestedAgainWhileItWasProcessedIsLeftToProcessWithNoAlarm() {
		// Act: the outcome is for a version fetched before the one now stored
		final var id = processInSession("America/Chicago", IN_THE_REPEATED_HOUR.minus(Duration.ofHours(5)));

		// Assert
		assertThat(processingState(id), is(PROCESSING_REQUIRED));
		assertThat(Mono.from(alarms.findByCode(INGEST_VERSION_CHECK_ALARM)).block(TIMEOUT), nullValue());
	}

	/**
	 * Saves a record fetched in the repeated hour, reads it back and records an outcome, all in one
	 * transaction whose session time zone is {@code timeZone}, as ingest does in production.
	 *
	 * @param processedVersion the version the outcome is for; null for the version read back
	 */
	private UUID processInSession(String timeZone, Instant processedVersion) {
		final var record = SourceRecord.builder()
			.id(UUID.randomUUID())
			.hostLmsId(host.getId())
			.remoteId(UUID.randomUUID().toString())
			.lastFetched(IN_THE_REPEATED_HOUR)
			.processingState(PROCESSING_REQUIRED)
			.build();

		return transactions.withTransactionMono(status ->
			Mono.from(status.getConnection().createStatement("SET LOCAL TIME ZONE '" + timeZone + "'").execute())
				.flatMap(result -> Mono.from(result.getRowsUpdated()))
				.then(sources.save(record))
				.then(sources.getByLocalId(record.getId()))
				.flatMap(read -> sources.updateProcessingInformationUnlessRefetched(read.getId(),
						processedVersion != null ? processedVersion : read.getLastFetched(), Instant.now(), SUCCESS, null)
					.thenReturn(read.getId())))
			.block(TIMEOUT);
	}

	private ProcessingStatus processingState(UUID id) {
		return transactions.withTransactionMono(status -> sources.getByLocalId(id))
			.map(SourceRecord::getProcessingState)
			.block(TIMEOUT);
	}
}
