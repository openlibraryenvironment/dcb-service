package org.olf.dcb.storage.postgres;

import io.micronaut.data.annotation.Query;
import java.util.Collection;
import java.util.UUID;

import jakarta.transaction.Transactional;

import org.olf.dcb.core.model.Location;
import org.olf.dcb.storage.LocationRepository;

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
public interface PostgresLocationRepository extends ReactiveStreamsPageableRepository<Location, UUID>, 
                                                ReactorJpaSpecificationExecutor<Location>,
                                                LocationRepository {
        @NonNull
        @SingleResult
        Publisher<Location> findById(@NotNull UUID id);

	@Override
	@NonNull
	@SingleResult
	@Query(value = "UPDATE location SET is_pickup = :pickup WHERE id IN (:ids) AND agency_fk = :agencyId", nativeQuery = true)
	Publisher<Long> setPickup(@NonNull UUID agencyId, @NonNull Collection<UUID> ids, boolean pickup);

	@Override
	@NonNull
	@SingleResult
	@Query(value = "DELETE FROM location WHERE id IN (:ids) AND agency_fk = :agencyId", nativeQuery = true)
	Publisher<Long> deleteAgencyLocations(@NonNull UUID agencyId, @NonNull Collection<UUID> ids);

	@Override
	@NonNull
	@SingleResult
	@Query(value = "DELETE FROM location WHERE id IN (:ids) AND host_system_id = :hostLmsId AND agency_fk IS NULL", nativeQuery = true)
	Publisher<Long> deleteHostLmsOnlyLocations(@NonNull UUID hostLmsId, @NonNull Collection<UUID> ids);
}
