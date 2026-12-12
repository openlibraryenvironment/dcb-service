package org.olf.dcb.storage.postgres;

import io.micronaut.core.annotation.NonNull;
import io.micronaut.core.async.annotation.SingleResult;
import io.micronaut.data.annotation.Query;
import org.reactivestreams.Publisher;
import java.util.Collection;
import java.util.UUID;

import jakarta.transaction.Transactional;

import org.olf.dcb.core.audit.*;
import org.olf.dcb.core.model.ReferenceValueMapping;
import org.olf.dcb.storage.ReferenceValueMappingRepository;

import io.micronaut.data.model.query.builder.sql.Dialect;
import io.micronaut.data.r2dbc.annotation.R2dbcRepository;
import io.micronaut.data.repository.reactive.ReactiveStreamsPageableRepository;
import jakarta.inject.Singleton;
import io.micronaut.data.repository.jpa.reactive.ReactiveStreamsJpaSpecificationExecutor;


@Singleton
//@Audit
@R2dbcRepository(dialect = Dialect.POSTGRES)
@Transactional
public interface PostgresReferenceValueMappingRepository extends 
        ReactiveStreamsPageableRepository<ReferenceValueMapping, UUID>, 
        ReactiveStreamsJpaSpecificationExecutor<ReferenceValueMapping>,
        ReferenceValueMappingRepository {

	@Override
	@NonNull
	@SingleResult
	@Query(value = "DELETE FROM reference_value_mapping WHERE id IN (:ids) AND to_category = 'AGENCY' AND to_value = :agencyCode", nativeQuery = true)
	Publisher<Long> deleteLocationToAgencyMappings(@NonNull String agencyCode, @NonNull Collection<UUID> ids);

	@Override
	@NonNull
	@SingleResult
	@Query(value = "DELETE FROM reference_value_mapping WHERE id IN (:ids) AND (from_context = :hostLmsCode OR to_context = :hostLmsCode)", nativeQuery = true)
	Publisher<Long> deleteHostLmsMappings(@NonNull String hostLmsCode, @NonNull Collection<UUID> ids);
}
