package org.olf.dcb.storage;

import io.micronaut.core.annotation.Vetoed;
import java.util.Collection;
import java.util.UUID;

import org.olf.dcb.core.model.DataHostLms;
import org.olf.dcb.core.model.Location;
import org.olf.dcb.core.model.DataAgency;
import org.reactivestreams.Publisher;

import io.micronaut.core.annotation.Introspected;
import io.micronaut.core.annotation.NonNull;
import io.micronaut.core.async.annotation.SingleResult;
import io.micronaut.data.model.Page;
import io.micronaut.data.model.Pageable;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import io.micronaut.data.annotation.Query;
import reactor.core.publisher.Mono;

public interface LocationRepository {

	@NonNull
	@SingleResult
	Publisher<? extends Location> save(@Valid @NotNull @NonNull Location location);

	@NonNull
	@SingleResult
	Publisher<? extends Location> update(@Valid @NotNull @NonNull Location location);

	@NonNull
	@SingleResult
	Publisher<Location> findById(@NotNull @NonNull UUID id);

	@NonNull
	@SingleResult
	Publisher<Boolean> existsById(@NotNull @NonNull UUID id);

	@NonNull
	@SingleResult
	Publisher<Page<Location>> queryAll(Pageable page);

	@NonNull
	@SingleResult
	Publisher<Page<Location>> queryAllByType(String type, Pageable page);

	@NonNull
	Publisher<Location> queryAll();

	@NonNull
	@SingleResult
	Publisher<Location> findOneByCode(@NotNull @NonNull String code);

	/**
	 * A location code is only unique within the system it came from: two Host LMS can
	 * both have a "MAIN", and sixty branches of one shared Koha all have a "STACKS".
	 * Anything looking a location up by the code an ILS reported must scope the lookup
	 * by that system, or it will find whichever row happened to be inserted first.
	 * <p>
	 * There is no index behind this. The location table carries no index but its
	 * primary key, so {@link #findOneByCode} and {@link #existsByCode} already scan it
	 * the same way, and the table holds branches rather than anything that grows with
	 * traffic. LocationService caches the answer, so this runs once per location rather
	 * than once per item.
	 */
	@NonNull
	@SingleResult
	Publisher<Location> findOneByHostSystemAndCode(@NotNull @NonNull DataHostLms hostSystem,
		@NotNull @NonNull String code);

	/**
	 * Whether this agency already has a location with this code.
	 * <p>
	 * Agency-scoped rather than global, because that is the scope the identity actually
	 * has: a location's generated id is derived from (agency code, location code), so
	 * two locations can only collide when both parts match. A global check refused
	 * codes that were free - a shared system's sixty branches cannot all be prevented
	 * from having a "MAIN" because one library elsewhere in the consortium got there
	 * first.
	 */
	@NonNull
	@SingleResult
	Publisher<Long> countByAgencyId(@NonNull UUID agencyId);

	@NonNull
	@SingleResult
	Publisher<Boolean> existsByCodeAndAgency(@NotNull @NonNull String code,
		@NotNull @NonNull DataAgency agency);

	Publisher<Void> delete(UUID id);

	@NonNull
	@SingleResult
	Publisher<Location> queryAllByAgency(@NotNull DataAgency agency);

	@Query(value = "SELECT l.*, CASE WHEN a.code=:agency THEN 1 ELSE 0 END AS is_local from location l, agency a where l.agency_fk = a.id and is_pickup = true order by is_local desc, a.name, l.name", nativeQuery = true)
	Publisher<Location> getSortedPickupLocations(String agency);
	
	@Query(value = "SELECT * from location where code = :agency and is_pickup = true order by name", nativeQuery = true)
	Publisher<Location> getPickupLocationsByAgencyCode(String agency);
	
	@Query(value = "SELECT * from location where agency_fk = :agencyId and is_pickup = true order by name", nativeQuery = true)
	Publisher<Location> getPickupLocations(UUID agencyId);

	/**
	 * The pickup locations a patron of {@code agencyId} may choose: that agency's own, or,
	 * when pickup-anywhere applies, every agency's locations enabled for it. The same rule
	 * as the staff route GET /agencies/{id}/pickupLocations, in one query rather than one
	 * per agency.
	 */
	@Query(value = """
		SELECT l.id AS id, l.code AS code, l.name AS name,
		       a.code AS agency_code, a.name AS agency_name
		FROM location l
		JOIN agency a ON l.agency_fk = a.id
		WHERE l.is_pickup = true
		  AND ((:pickupAnywhere = true AND l.is_enabled_for_pickup_anywhere = true)
		    OR (:pickupAnywhere = false AND l.agency_fk = :agencyId))
		ORDER BY a.name, l.name, l.id
		LIMIT :limit OFFSET :offset
		""", nativeQuery = true)
	Publisher<PickupLocationEntry> findPickupLocationsForPatronAgency(UUID agencyId,
		boolean pickupAnywhere, int limit, long offset);

	/** Exactly the columns findPickupLocationsForPatronAgency selects. */
	@Introspected
	record PickupLocationEntry(UUID id, String code, String name, String agencyCode,
		String agencyName) {
	}
	
	@Query(value = "SELECT * from location where host_system_id in (:hostLmsIds) order by name", nativeQuery = true)
	Publisher<Location> findByHostLmsIds(@NonNull Collection<UUID> hostLmsIds);
	
	@Query(value = "delete from location where host_system_id = :hostLmsId", nativeQuery = true)
	Publisher<Void> deleteByHostLmsId(@NonNull UUID hostLmsId);

	Publisher<Long> deleteByHostSystem(DataHostLms hostSystem);


	@NonNull
	@SingleResult
	Publisher<Boolean> existsByLocalIdAndHostSystem(@NotNull String localId, @NotNull DataHostLms hostSystem);

	@NonNull
	@SingleResult
	Publisher<Boolean> existsByCode(@NotNull String code);

	@SingleResult
	@NonNull
	default Publisher<Location> saveOrUpdate(@Valid @NotNull @NonNull Location location) {
		return Mono.from(this.existsById(location.getId()))
			.flux().concatMap(update -> Mono.from(update ? this.update(location) : this.save(location)));
	}

	/** Puts these of the agency's locations on or off the pickup list. */
	@Vetoed
	@NonNull
	@SingleResult
	Publisher<Long> setPickup(@NonNull UUID agencyId, @NonNull Collection<UUID> ids, boolean pickup);

	/** Deletes these of the agency's locations. */
	@Vetoed
	@NonNull
	@SingleResult
	Publisher<Long> deleteAgencyLocations(@NonNull UUID agencyId, @NonNull Collection<UUID> ids);

	/** Deletes these of the locations the Host LMS's availability recorded with no agency. */
	@Vetoed
	@NonNull
	@SingleResult
	Publisher<Long> deleteHostLmsOnlyLocations(@NonNull UUID hostLmsId, @NonNull Collection<UUID> ids);
}
