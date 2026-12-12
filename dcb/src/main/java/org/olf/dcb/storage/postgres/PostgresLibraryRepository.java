package org.olf.dcb.storage.postgres;

import java.util.UUID;

import jakarta.transaction.Transactional;

import org.olf.dcb.core.model.Library;
import org.olf.dcb.storage.LibraryRepository;

import io.micronaut.data.annotation.Query;
import io.micronaut.data.model.query.builder.sql.Dialect;
import io.micronaut.data.r2dbc.annotation.R2dbcRepository;
import io.micronaut.data.repository.reactive.ReactiveStreamsPageableRepository;
import jakarta.inject.Singleton;
import io.micronaut.data.repository.jpa.reactive.ReactorJpaSpecificationExecutor;

import io.micronaut.core.annotation.NonNull;
import io.micronaut.core.async.annotation.SingleResult;
import org.reactivestreams.Publisher;
import jakarta.validation.constraints.NotNull;


@SuppressWarnings("unchecked")
@Singleton
@R2dbcRepository(dialect = Dialect.POSTGRES)
@Transactional
public interface PostgresLibraryRepository extends ReactiveStreamsPageableRepository<Library, UUID>,
	ReactorJpaSpecificationExecutor<Library>,
	LibraryRepository {
	@NonNull
	@SingleResult
	Publisher<Library> findById(@NotNull UUID id);

	@Override
	@NonNull
	@SingleResult
	@Query(value = """
		SELECT count(*) FROM library l
		WHERE l.second_host_lms_id = :hostLmsId
		   OR l.agency_id IN (SELECT a.id FROM agency a WHERE a.host_lms_id = :hostLmsId)
		   OR l.agency_code IN (SELECT a.code FROM agency a WHERE a.host_lms_id = :hostLmsId)
		""", nativeQuery = true)
	Publisher<Long> countUsingHostLms(@NonNull UUID hostLmsId);

}
