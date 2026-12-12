package org.olf.dcb.storage.postgres;

import io.micronaut.core.annotation.NonNull;
import io.micronaut.core.async.annotation.SingleResult;
import io.micronaut.data.annotation.Query;
import org.reactivestreams.Publisher;
import java.util.Collection;
import java.util.UUID;

import org.olf.dcb.core.model.DataHostLms;
import org.olf.dcb.storage.HostLmsRepository;

import io.micronaut.data.model.query.builder.sql.Dialect;
import io.micronaut.data.r2dbc.annotation.R2dbcRepository;
import io.micronaut.data.repository.jpa.reactive.ReactiveStreamsJpaSpecificationExecutor;
import io.micronaut.data.repository.reactive.ReactiveStreamsPageableRepository;
import jakarta.inject.Singleton;
import jakarta.transaction.Transactional;

@Singleton
@R2dbcRepository(dialect = Dialect.POSTGRES)
@Transactional
public interface PostgresHostLmsRepository extends HostLmsRepository,
																									 ReactiveStreamsPageableRepository<DataHostLms, UUID>, 
                                                   ReactiveStreamsJpaSpecificationExecutor<DataHostLms>{
	

	@Override
	@NonNull
	@SingleResult
	@Query(value = "DELETE FROM host_lms h WHERE h.id = :id AND NOT EXISTS (SELECT 1 FROM bib_record b WHERE b.source_system_id = :id) AND NOT EXISTS (SELECT 1 FROM source_record s WHERE s.host_lms_id = :id) AND NOT EXISTS (SELECT 1 FROM raw_source r WHERE r.host_lms_id = :id)", nativeQuery = true)
	Publisher<Long> deleteIfUnreferenced(@NonNull UUID id);
}
