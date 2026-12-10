package org.olf.dcb.dataimport.job;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.time.Duration;
import java.util.Optional;
import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.olf.dcb.dataimport.SourceImportProperties;

import io.micronaut.json.tree.JsonNode;
import reactor.core.publisher.Mono;
import reactor.test.StepVerifier;
import services.k_int.jobs.ReactiveJobRunnerService;

@TestInstance(TestInstance.Lifecycle.PER_METHOD)
class StalledCheckpointWatchdogTests {
	private static final UUID JOB_ID = UUID.randomUUID();

	private final ReactiveJobRunnerService jobService = mock(ReactiveJobRunnerService.class);
	private final SourceRecordDataSource datasource = mock(SourceRecordDataSource.class);
	private final SourceRecordImportJob job = mock(SourceRecordImportJob.class);
	private final SourceRecordService service = new SourceRecordService(null, null, jobService, null, null, null,
		new SourceImportProperties(), null);

	private final JsonNode checkpoint = JsonNode.createStringNode("checkpoint");

	@Test
	void aCheckpointThatIsNotStalledIsNotReportedAsNudged() {
		givenACheckpoint();
		when(datasource.nudgeStalledCheckpoint(eq(checkpoint), any(Duration.class))).thenReturn(Optional.empty());

		StepVerifier.create(service.nudgeIfStalled(job)).verifyComplete();
	}

	@Test
	void aNudgedCheckpointIsReported() {
		final var nudged = JsonNode.createStringNode("nudged");

		givenACheckpoint();
		when(datasource.nudgeStalledCheckpoint(eq(checkpoint), any(Duration.class))).thenReturn(Optional.of(nudged));
		when(jobService.replaceCheckpoint(JOB_ID, nudged)).thenReturn(Mono.just(nudged));

		StepVerifier.create(service.nudgeIfStalled(job)).expectNext(JOB_ID).verifyComplete();
	}

	private void givenACheckpoint() {
		when(job.getId()).thenReturn(JOB_ID);
		when(job.getDatasource()).thenReturn(datasource);
		when(jobService.findCheckpoint(JOB_ID)).thenReturn(Mono.just(checkpoint));
	}
}
