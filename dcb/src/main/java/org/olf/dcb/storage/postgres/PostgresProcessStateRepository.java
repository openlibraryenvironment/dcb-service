package org.olf.dcb.storage.postgres;

import io.micronaut.core.annotation.NonNull;
import io.micronaut.core.async.annotation.SingleResult;
import io.micronaut.data.annotation.Query;
import org.reactivestreams.Publisher;
import java.util.Collection;
import java.util.UUID;

import jakarta.transaction.Transactional;

import org.olf.dcb.core.model.ProcessState;
import org.olf.dcb.storage.ProcessStateRepository;

import io.micronaut.data.model.query.builder.sql.Dialect;
import io.micronaut.data.r2dbc.annotation.R2dbcRepository;
import io.micronaut.data.repository.reactive.ReactiveStreamsPageableRepository;
import jakarta.inject.Singleton;
import io.micronaut.data.repository.jpa.reactive.ReactiveStreamsJpaSpecificationExecutor;

@SuppressWarnings("unchecked")
@Singleton
@R2dbcRepository(dialect = Dialect.POSTGRES)
@Transactional
public interface PostgresProcessStateRepository extends ReactiveStreamsPageableRepository<ProcessState, UUID>, 
							ReactiveStreamsJpaSpecificationExecutor<ProcessState>,
							ProcessStateRepository {

	// No index on context; a Host LMS has a row or two
	@Override
	@NonNull
	@SingleResult
	@Query(value = "DELETE FROM process_state WHERE id IN (SELECT p.id FROM process_state p WHERE p.context = :context LIMIT :limit)", nativeQuery = true)
	Publisher<Long> deleteSomeOfContext(@NonNull UUID context, int limit);
}
