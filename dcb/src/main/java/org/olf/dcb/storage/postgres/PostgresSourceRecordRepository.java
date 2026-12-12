package org.olf.dcb.storage.postgres;

import io.micronaut.core.annotation.NonNull;
import java.util.Collection;
import java.time.Instant;
import java.util.UUID;

import org.olf.dcb.core.model.HostLmsProcessingStateCount;
import org.olf.dcb.dataimport.job.model.SourceRecord;
import org.olf.dcb.storage.SourceRecordRepository;
import org.reactivestreams.Publisher;

import io.micronaut.core.annotation.Nullable;
import io.micronaut.core.async.annotation.SingleResult;
import io.micronaut.data.annotation.Query;
import io.micronaut.data.model.query.builder.sql.Dialect;
import io.micronaut.data.r2dbc.annotation.R2dbcRepository;
import io.micronaut.data.repository.reactive.ReactiveStreamsPageableRepository;
import jakarta.inject.Singleton;
import jakarta.transaction.Transactional;

@SuppressWarnings("unchecked")
@Singleton
@R2dbcRepository(dialect = Dialect.POSTGRES)
@Transactional
public interface PostgresSourceRecordRepository extends ReactiveStreamsPageableRepository<SourceRecord, UUID>, SourceRecordRepository {
	
	@Query(value = "select host_lms_id, processing_state as value, count(*) as count from source_record group by host_lms_id, processing_state", nativeQuery = true)
	public Publisher<HostLmsProcessingStateCount> getProcessingStateCountsByHostLms();

	@Query(value = "select host_lms_id, processing_state as value, count(*) as count from source_record where host_lms_id = :hostLmsId group by host_lms_id, processing_state", nativeQuery = true)
	public Publisher<HostLmsProcessingStateCount> getProcessingStateCountsForHostLms(UUID hostLmsId);

	@Query(value = "select remote_id from source_record where host_lms_id = :hostLmsId", nativeQuery = true)
	public Publisher<String> findRemoteIdsByHostLmsId(UUID hostLmsId);

	@SingleResult
	@Query(value = """
		update source_record set last_processed = :lastProcessed, processing_state = :processingState,
			processing_information = :processingInformation
		where id = :id and last_fetched = :lastFetched""", nativeQuery = true)
	public Publisher<Integer> updateProcessingIfNotRefetched(UUID id, Instant lastFetched, Instant lastProcessed,
		String processingState, @Nullable String processingInformation);

	@SingleResult
	@Query(value = "select last_fetched from source_record where id = :id for update", nativeQuery = true)
	public Publisher<Instant> lockLastFetched(UUID id);

//	@NonNull
//	@SingleResult
//	@Query("SELECT * FROM source_record WHERE host_lms_id = :hostLmsId AND remote_id LIKE :remoteId")
//	Publisher<SourceRecord> findByHostLmsIdAndRemoteIdLike(@NonNull UUID hostLmsId, @NonNull String remoteId);

	// host_lms_id is the partition key, so only the Host LMS's own child table is read
	@Override
	@NonNull
	@SingleResult
	@Query(value = "DELETE FROM source_record WHERE host_lms_id = :hostLmsId AND id IN (SELECT s.id FROM source_record s WHERE s.host_lms_id = :hostLmsId LIMIT :limit)", nativeQuery = true)
	Publisher<Long> deleteSomeOfHostLms(@NonNull UUID hostLmsId, int limit);
}
