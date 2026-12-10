package org.olf.dcb.dataimport.job;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.olf.dcb.dataimport.job.model.SourceRecord.ProcessingStatus.SUCCESS;

import java.time.Instant;
import java.util.UUID;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.olf.dcb.core.model.Alarm;
import org.olf.dcb.core.svc.AlarmsService;
import org.olf.dcb.dataimport.SourceImportProperties;
import org.olf.dcb.storage.SourceRecordRepository;

import reactor.core.publisher.Mono;

/**
 * What ingest does when its version check in SQL matches no row. A database cannot be made to
 * disagree with itself on demand, so the repository answers are given here.
 */
// A fresh instance per test, so one test's mock calls are not seen by the next
@TestInstance(TestInstance.Lifecycle.PER_METHOD)
class SourceRecordVersionCheckFallbackTests {
	private static final UUID ID = UUID.randomUUID();
	private static final Instant PROCESSED_VERSION = Instant.parse("2026-11-01T06:30:00Z");

	private final SourceRecordRepository sourceRecords = mock(SourceRecordRepository.class);
	private final AlarmsService alarms = mock(AlarmsService.class);
	private final SourceRecordService service = new SourceRecordService(null, sourceRecords, null, null, null, null,
		new SourceImportProperties(), alarms);

	@BeforeEach
	void beforeEach() {
		when(sourceRecords.updateProcessingIfNotRefetched(any(), any(), any(), anyString(), any())).thenReturn(Mono.just(0));
		when(sourceRecords.updateById(any(), any(), any(), any())).thenReturn(Mono.just(1));
		when(alarms.raiseAccumulating(any(), anyString(), anyString())).thenReturn(Mono.empty());
	}

	@Test
	void theSameVersionTheSqlCheckCalledUnequalIsRecordedAndAlarmed() {
		when(sourceRecords.lockLastFetched(ID)).thenReturn(Mono.just(PROCESSED_VERSION));

		record();

		verify(sourceRecords).updateById(eq(ID), any(), eq(SUCCESS), any());
		verify(alarms).raiseAccumulating(any(Alarm.class), eq("sourceRecords"), anyString());
	}

	@Test
	void aNewerVersionHarvestedMeanwhileIsLeftWithNoAlarm() {
		when(sourceRecords.lockLastFetched(ID)).thenReturn(Mono.just(PROCESSED_VERSION.plusSeconds(60)));

		record();

		verify(sourceRecords, never()).updateById(any(), any(), any(), any());
		verify(alarms, never()).raiseAccumulating(any(), anyString(), anyString());
	}

	@Test
	void aStoredVersionOlderThanTheOneProcessedIsAlarmedAndNotRecorded() {
		when(sourceRecords.lockLastFetched(ID)).thenReturn(Mono.just(PROCESSED_VERSION.minusSeconds(60)));

		record();

		verify(sourceRecords, never()).updateById(any(), any(), any(), any());
		verify(alarms).raiseAccumulating(any(Alarm.class), eq("sourceRecords"), anyString());
	}

	@Test
	void aRecordDeletedMeanwhileIsLeftWithNoAlarm() {
		when(sourceRecords.lockLastFetched(ID)).thenReturn(Mono.empty());

		record();

		verify(sourceRecords, never()).updateById(any(), any(), any(), any());
		verify(alarms, never()).raiseAccumulating(any(), anyString(), anyString());
	}

	private void record() {
		service.updateProcessingInformationUnlessRefetched(ID, PROCESSED_VERSION, Instant.now(), SUCCESS, null).block();
	}
}
