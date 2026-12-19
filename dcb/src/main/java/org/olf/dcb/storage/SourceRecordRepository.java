package org.olf.dcb.storage;

import java.util.Collection;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

import org.olf.dcb.core.model.HostLmsProcessingStateCount;
import org.olf.dcb.dataimport.job.model.SourceRecord;
import org.olf.dcb.dataimport.job.model.SourceRecord.ProcessingStatus;
import org.reactivestreams.Publisher;

import io.micronaut.core.annotation.NonNull;
import io.micronaut.core.annotation.Nullable;
import io.micronaut.core.annotation.Vetoed;
import io.micronaut.core.async.annotation.SingleResult;
import io.micronaut.data.model.Page;
import io.micronaut.data.model.Pageable;
import io.micronaut.json.tree.JsonNode;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import reactor.core.publisher.Mono;

public interface SourceRecordRepository {
	@NonNull
	@SingleResult
	Publisher<? extends SourceRecord> save(@Valid @NotNull @NonNull SourceRecord rawSource);

	@NonNull
	@SingleResult
	Publisher<? extends SourceRecord> update(@Valid @NotNull @NonNull SourceRecord rawSource);
	
	@SingleResult
	@NonNull
	default Publisher<SourceRecord> saveOrUpdate(@Valid @NotNull SourceRecord rawSource) {
		return saveOrUpdate(rawSource, false);
	}

	@SingleResult
	@NonNull
	default Publisher<SourceRecord> saveOrUpdate(@Valid @NotNull SourceRecord rawSource, boolean skipUnchanged) {
		return Mono.defer(() -> Mono.from(existsById(rawSource.getId())))
			.flatMap(exists -> {
				if (!exists) return Mono.from(save(rawSource)).then();
				if (!skipUnchanged) return Mono.from(update(rawSource)).then();

				return Mono.from(updateForHarvestUnlessUnchanged(rawSource.getId(), rawSource.getHostLmsId(),
					rawSource.getLastFetched(), rawSource.getSourceRecordData())).then();
			})
			.thenReturn(rawSource);
	}

	/** Stages a refetched record unless its payload already has a successful outcome. */
	@Vetoed
	@SingleResult
	@NonNull
	Publisher<Integer> updateForHarvestUnlessUnchanged(@NonNull UUID id, @NonNull UUID hostLmsId,
		@NonNull Instant lastFetched, @Nullable JsonNode sourceRecordData);

	@NonNull
	@SingleResult
	Publisher<SourceRecord> getById( @NonNull UUID id );
	
	@NonNull
	@SingleResult
	Publisher<Boolean> existsById( @NonNull UUID id );
	
	@NonNull
	Publisher<SourceRecord> findAllByProcessingState (@NonNull SourceRecord.ProcessingStatus processingState, @NonNull Pageable pageable);
	
	@SingleResult
	@NonNull
	Publisher<Page<SourceRecord>> findAllByDateUpdatedAfter (@NonNull Instant since, @NonNull Pageable pageable);
	
	@SingleResult
	@NonNull
	Publisher<Integer> updateById (@NonNull UUID id, @NonNull Instant lastProcessed, @NonNull ProcessingStatus processingState, @Nullable String processingInformation);

	/**
	 * Records the outcome of processing the version of a source record fetched at {@code lastFetched}.
	 * Updates nothing, and answers 0, when a newer version has been harvested since.
	 */
	@Vetoed
	@SingleResult
	@NonNull
	Publisher<Integer> updateProcessingIfNotRefetched(@NonNull UUID id, @NonNull Instant lastFetched,
		@NonNull Instant lastProcessed, @NonNull String processingState, @Nullable String processingInformation);

	/** The stored {@code last_fetched}, read under a row lock that holds until the transaction ends. */
	@Vetoed
	@SingleResult
	Publisher<Instant> lockLastFetched(@NonNull UUID id);

	@SingleResult
	@NonNull
	Publisher<Integer> updateProcessingStateById (@NonNull UUID id, @NonNull ProcessingStatus processingState);
	
	@Vetoed
	public Publisher<HostLmsProcessingStateCount> getProcessingStateCountsByHostLms();

	@Vetoed
	public Publisher<HostLmsProcessingStateCount> getProcessingStateCountsForHostLms(UUID hostLmsId);

	@NonNull
	Publisher<SourceRecord> findByHostLmsIdAndRemoteIdLike(@NonNull UUID hostLmsId, @NonNull String remoteId);

	/**
	 * Streams every remote id held for a Host LMS. Deliberately not @SingleResult and deliberately
	 * not a List - a large catalogue is millions of rows, and reconciliation only needs to fold them
	 * into a bounded membership structure, never hold them all as objects.
	 */
	@Vetoed
	@NonNull
	Publisher<String> findRemoteIdsByHostLmsId(@NonNull UUID hostLmsId);

  @SingleResult
  @NonNull
  Publisher<Integer> deleteAllByHostLmsId( UUID hostLmsId );

	/** Deletes up to {@code limit} of the Host LMS's source records. */
	@Vetoed
	@NonNull
	@SingleResult
	Publisher<Long> deleteSomeOfHostLms(@NonNull UUID hostLmsId, int limit);
}
