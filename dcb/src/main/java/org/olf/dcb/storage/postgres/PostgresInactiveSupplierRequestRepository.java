package org.olf.dcb.storage.postgres;

import io.micronaut.core.annotation.NonNull;
import io.micronaut.core.async.annotation.SingleResult;
import io.micronaut.data.annotation.Query;
import org.reactivestreams.Publisher;
import java.util.Collection;
import io.micronaut.data.model.query.builder.sql.Dialect;
import io.micronaut.data.r2dbc.annotation.R2dbcRepository;
import io.micronaut.data.repository.jpa.reactive.ReactiveStreamsJpaSpecificationExecutor;
import io.micronaut.data.repository.reactive.ReactiveStreamsPageableRepository;
import jakarta.inject.Singleton;
import jakarta.transaction.Transactional;
import org.olf.dcb.core.model.InactiveSupplierRequest;
import org.olf.dcb.storage.InactiveSupplierRequestRepository;

import java.util.UUID;


@SuppressWarnings("unchecked")
@Singleton
@R2dbcRepository(dialect = Dialect.POSTGRES)
@Transactional
public interface PostgresInactiveSupplierRequestRepository extends
	ReactiveStreamsPageableRepository<InactiveSupplierRequest, UUID>,
	ReactiveStreamsJpaSpecificationExecutor<InactiveSupplierRequest>,
	InactiveSupplierRequestRepository {

	// No index on virtual_identity_id: one read of the table for each batch of identities
	@Override
	@NonNull
	@SingleResult
	@Query(value = "UPDATE inactive_supplier_request SET virtual_identity_id = NULL WHERE virtual_identity_id IN (:identityIds)", nativeQuery = true)
	Publisher<Long> unlinkVirtualIdentities(@NonNull Collection<UUID> identityIds);
}
