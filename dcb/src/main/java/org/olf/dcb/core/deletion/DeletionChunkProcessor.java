package org.olf.dcb.core.deletion;

import org.olf.dcb.core.ProcessStateService;
import org.olf.dcb.core.svc.AgencyService;
import org.olf.dcb.core.svc.LocationService;
import org.olf.dcb.core.svc.ReferenceValueMappingService;
import org.olf.dcb.request.fulfilment.PatronRequestService;
import org.olf.dcb.request.resolution.SupplierRequestService;
import org.olf.dcb.request.lifecycle.ncip.profile.application.DcbProfileRegistrationService;
import org.olf.dcb.security.provisioning.LibraryUserProvisioningService;
import static org.olf.dcb.core.deletion.DeletionChunks.LOCK_TIMEOUT;
import static org.olf.dcb.core.deletion.DeletionChunks.STATEMENT_TIMEOUT;

import java.io.IOException;
import java.util.LinkedHashMap;
import java.util.UUID;

import org.olf.dcb.core.audit.AuditedWrites;
import org.olf.dcb.core.HostLmsService;
import org.olf.dcb.core.svc.AlarmsService;
import org.olf.dcb.core.svc.BibRecordService;
import org.olf.dcb.storage.DeletionBatchRepository;
import org.olf.dcb.storage.DeletionBatchRepository.Batch;
import org.olf.dcb.storage.DeletionBatchRepository.Keys;
import org.olf.dcb.storage.DeletionJobStore;
import org.reactivestreams.Publisher;

import io.micronaut.serde.ObjectMapper;
import io.micronaut.transaction.TransactionDefinition.Propagation;
import io.micronaut.transaction.annotation.Transactional;
import io.r2dbc.spi.Connection;
import lombok.extern.slf4j.Slf4j;
import reactor.core.publisher.Mono;
import services.k_int.jobs.JobChunk;
import services.k_int.jobs.JobChunkProcessor;
import services.k_int.jobs.JobChunkProcessor.ApplicableChunkTypes;
import services.k_int.jobs.ReactiveJobRunnerService;

/**
 * Runs one deletion batch in the transaction the job runner commits its checkpoint in, behind
 * the fence: the job's row locked without waiting, its {@code seq} still the one this runner
 * resumed from, and one of the batch slots free. Otherwise the transaction rolls back and this
 * runner stops.
 */
@Slf4j
@ApplicableChunkTypes(DeletionJobChunk.class)
public class DeletionChunkProcessor implements JobChunkProcessor {
	static final String ANONYMISE = "ANONYMISE";
	static final String PURGE = "PURGE";

	private final AuditedWrites auditedWrites;
	private final DeletionJobStore store;
	private final DeletionBatchRepository batches;
	private final DeletionConfig config;
	private final ObjectMapper mapper;
	private final BibRecordService bibRecordService;
	private final HostLmsService hostLmsService;
	private final AlarmsService alarmsService;
	private final ReactiveJobRunnerService runner;
	private final AgencyService agencyService;
	private final LocationService locationService;
	private final LibraryUserProvisioningService provisioning;
	private final SupplierRequestService supplierRequests;
	private final ReferenceValueMappingService mappings;
	private final ProcessStateService processStates;
	private final PatronRequestService patronRequests;
	private final DcbProfileRegistrationService profiles;

	DeletionChunkProcessor(AuditedWrites auditedWrites, DeletionJobStore store, DeletionBatchRepository batches,
		DeletionConfig config, ObjectMapper mapper, BibRecordService bibRecordService, HostLmsService hostLmsService,
		AlarmsService alarmsService, ReactiveJobRunnerService runner, AgencyService agencyService,
		LocationService locationService, LibraryUserProvisioningService provisioning, PatronRequestService patronRequests,
		SupplierRequestService supplierRequests, ReferenceValueMappingService mappings, ProcessStateService processStates,
		DcbProfileRegistrationService profiles) {

		this.auditedWrites = auditedWrites;
		this.store = store;
		this.batches = batches;
		this.config = config;
		log.info("Deletion runs up to {} batches at once", config.maxConcurrentBatches());
		this.mapper = mapper;
		this.bibRecordService = bibRecordService;
		this.hostLmsService = hostLmsService;
		this.alarmsService = alarmsService;
		this.runner = runner;
		this.agencyService = agencyService;
		this.locationService = locationService;
		this.provisioning = provisioning;
		this.patronRequests = patronRequests;
		this.supplierRequests = supplierRequests;
		this.mappings = mappings;
		this.processStates = processStates;
		this.profiles = profiles;
	}

	@Override
	@Transactional(propagation = Propagation.MANDATORY)
	public <T> Publisher<JobChunk<T>> processChunk(JobChunk<T> chunk) {
		final var batch = (DeletionJobChunk) chunk;

		return auditedWrites.inTransaction(batch.audit(), status -> {
				final var connection = status.getConnection();

				return store.limitStatements(connection, STATEMENT_TIMEOUT, LOCK_TIMEOUT)
					.then(fence(connection, batch))
					.flatMap(checkpoint -> slot(connection, batch).then(change(connection, batch, checkpoint)));
			})
			.then(Mono.just(chunk))
			.onErrorMap(failure -> DeletionStop.of(batch.expectedSeq(), failure, DeletionStop.Failed.UNEXPECTED));
	}

	private Mono<DeletionCheckpoint> fence(Connection connection, DeletionJobChunk batch) {
		return store.lockNowait(connection, batch.jobId())
			.onErrorMap(DeletionJobStore.Busy.class, busy -> new DeletionStop.FenceLost(batch.expectedSeq()))
			.switchIfEmpty(Mono.error(() -> new DeletionStop.FenceLost(batch.expectedSeq())))
			.flatMap(stored -> {
				final var checkpoint = read(stored, batch.expectedSeq());

				if (checkpoint.seq() != batch.expectedSeq() || checkpoint.state() != DeletionJobState.RUNNING) {
					log.debug("Deletion job {} moved on to seq {} ({}); this runner, at {}, stops",
						batch.jobId(), checkpoint.seq(), checkpoint.state(), batch.expectedSeq());

					return Mono.error(new DeletionStop.FenceLost(batch.expectedSeq()));
				}

				return Mono.just(checkpoint);
			});
	}

	private Mono<Void> slot(Connection connection, DeletionJobChunk batch) {
		if (batch.step() == null) {
			return Mono.empty();
		}

		return store.takeBatchSlot(connection, config.maxConcurrentBatches())
			.flatMap(taken -> taken
				? Mono.<Void>empty()
				: Mono.error(new DeletionStop.NoBatchSlot(batch.expectedSeq())));
	}

	// Each table with an owning service is written through that service, which joins this transaction
	private Mono<Long> change(Connection connection, DeletionJobChunk batch, DeletionCheckpoint checkpoint) {
		final var step = batch.step();

		if (step == null) {
			return Mono.just(0L);
		}

		final var target = batch.target();
		final var ids = batch.ids();

		return switch (step) {
			case SWITCH_OFF_AGENCY -> agencyService.setParticipation(target.agencyId(), false, false, batch.audit());
			case PICKUP_OFF -> locationService.setPickup(target.agencyId(), ids, false);
			case SIGN_IN_OFF -> (checkpoint.disableSignIn()
					? provisioning.disableSignIn(ids).onErrorMap(failure ->
						new DeletionStop.Failed(batch.expectedSeq(), DeletionStop.Failed.IDENTITY_PROVIDER, failure))
					: Mono.just(0L))
				.then(provisioning.markDisabled(target.libraryId(), ids));
			case STAFF_ACCOUNTS -> provisioning.deleteLibraryAccounts(target.libraryId(), batch.limit());
			case REQUESTS_ANONYMISED -> patronRequests.clearRequesterNotes(ids)
				.flatMap(rows -> recordAnonymised(connection, batch, step.batch()).thenReturn(rows));
			case PATRONS_ANONYMISED -> batches.apply(connection, step.batch(), target.keys(), ids, batch.limit())
				.flatMap(rows -> recordAnonymised(connection, batch, step.batch()).thenReturn(rows));
			case LOCATION_MAPPINGS -> mappings.deleteLocationToAgencyMappings(target.agencyCode(), ids, batch.audit());
			case LOCATIONS -> locationService.deleteAgencyLocations(target.agencyId(), ids);
			case LIBRARY_CONTACTS -> batches.deleteLibraryContacts(connection, target.libraryId());
			case LIBRARY -> batches.deleteLibrary(connection, target.libraryId());
			case AGENCY -> agencyService.deleteAgency(target.agencyId(), batch.audit());
			case LIBRARY_UNLINK -> batches.unlinkAgency(connection, target.libraryId(), target.hostLmsId());
			case SECOND_HOST_UNLINK -> batches.unlinkSecondHostLms(connection, target.libraryId());
			case HOST_INGEST_OFF -> hostLmsService.setIngest(target.hostLmsId(), false);
			case HOST_SOURCE_RECORDS -> hostLmsService.deleteSourceRecords(target.hostLmsId(), batch.limit());
			case HOST_BIBS -> bibRecordService.deleteHostLmsBibs(target.hostLmsId(), batch.limit())
				.flatMap(bibs -> batches.deleteAvailabilityCounts(connection, bibs).thenReturn((long) bibs.size()));
			case HOST_PATRON_IDENTITIES -> patronRequests.unlinkRequestingIdentities(ids)
				.then(supplierRequests.unlinkVirtualIdentities(ids))
				.then(batches.apply(connection, step.batch(), target.keys(), ids, batch.limit()))
				.flatMap(rows -> recordPurged(connection, batch, "patron_identity").thenReturn(rows));
			case HOST_MAPPINGS -> mappings.deleteHostLmsMappings(target.hostLmsCode(), ids, batch.audit());
			case HOST_LOCATIONS -> locationService.deleteHostLmsOnlyLocations(target.hostLmsId(), ids);
			case HOST_PROCESS_STATE -> processStates.deleteForContext(target.hostLmsId(), batch.limit());
			case HOST_ALARMS -> alarmsService.deleteHostLmsAlarms(target.hostLmsCode(), batch.limit());
			case HOST_IMPORT_CHECKPOINT -> hostLmsService.importJobId(target.hostLmsId())
				.flatMap(runner::discardCheckpoint)
				.defaultIfEmpty(0L);
			case HOST_PROFILE_MEMBERSHIP -> profiles.deleteHostLmsMemberships(target.hostLmsId());
			case HOST_LMS -> hostLmsService.deleteIfUnreferenced(target.hostLmsId())
				.flatMap(deleted -> deleted == 0
					? Mono.<Long>error(new DeletionStop.Failed(batch.expectedSeq(), DeletionStop.Failed.STILL_REFERENCED, null))
					: Mono.just(deleted));
			case RECHECK -> Mono.just(0L);
			default -> batches.apply(connection, step.batch(), target.keys(), ids, batch.limit());
		};
	}

	// One entry per batch: the ids and what was cleared from them, never the values
	private Mono<Void> recordAnonymised(Connection connection, DeletionJobChunk batch, Batch anonymised) {
		final var changes = new LinkedHashMap<String, Object>();
		changes.put("jobId", batch.jobId().toString());
		changes.put("ids", batch.ids().stream().map(UUID::toString).toList());
		changes.put("fieldsCleared", anonymised.fieldsCleared());

		return auditedWrites.recordAction(connection, entityType(anonymised), null, ANONYMISE, text(changes));
	}

	// One entry per batch of patron data removed: the ids, never the rows
	private Mono<Void> recordPurged(Connection connection, DeletionJobChunk batch, String entityType) {
		final var changes = new LinkedHashMap<String, Object>();
		changes.put("jobId", batch.jobId().toString());
		changes.put("ids", batch.ids().stream().map(UUID::toString).toList());

		return auditedWrites.recordAction(connection, entityType, null, PURGE, text(changes));
	}

	static String entityType(Batch anonymised) {
		return anonymised == Batch.REQUESTS_ANONYMISED ? "patron_request" : "patron_identity";
	}

	private DeletionCheckpoint read(String json, long expectedSeq) {
		try {
			return mapper.readValue(json, DeletionCheckpoint.class);
		}
		catch (IOException e) {
			throw new DeletionStop.Failed(expectedSeq, DeletionStop.Failed.CHECKPOINT_VERSION, e);
		}
	}

	private String text(Object value) {
		try {
			return mapper.writeValueAsString(value);
		}
		catch (IOException e) {
			throw new IllegalStateException("Cannot write a data change log entry", e);
		}
	}
}
