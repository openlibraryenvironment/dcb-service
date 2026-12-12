package org.olf.dcb.storage.postgres;

import io.micronaut.core.annotation.NonNull;
import io.micronaut.core.async.annotation.SingleResult;
import io.micronaut.data.annotation.Query;
import org.reactivestreams.Publisher;
import java.util.Collection;
import java.util.UUID;

import jakarta.transaction.Transactional;

import org.olf.dcb.core.model.SupplierRequest;
import org.olf.dcb.storage.SupplierRequestRepository;

import io.micronaut.data.model.query.builder.sql.Dialect;
import io.micronaut.data.r2dbc.annotation.R2dbcRepository;
import io.micronaut.data.repository.reactive.ReactiveStreamsPageableRepository;
import jakarta.inject.Singleton;

import io.micronaut.data.repository.jpa.reactive.ReactiveStreamsJpaSpecificationExecutor;



@SuppressWarnings("unchecked")
@Singleton
@R2dbcRepository(dialect = Dialect.POSTGRES)
@Transactional
public interface PostgresSupplierRequestRepository extends 
        ReactiveStreamsPageableRepository<SupplierRequest, UUID>, 
        ReactiveStreamsJpaSpecificationExecutor<SupplierRequest>,
        SupplierRequestRepository {

	// No index on virtual_identity_id: one read of the table for each batch of identities
	@Override
	@NonNull
	@SingleResult
	@Query(value = "UPDATE supplier_request SET virtual_identity_id = NULL WHERE virtual_identity_id IN (:identityIds)", nativeQuery = true)
	Publisher<Long> unlinkVirtualIdentities(@NonNull Collection<UUID> identityIds);
}
