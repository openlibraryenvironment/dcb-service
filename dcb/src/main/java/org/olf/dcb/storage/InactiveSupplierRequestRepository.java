package org.olf.dcb.storage;

import io.micronaut.core.annotation.Vetoed;
import java.util.Collection;
import io.micronaut.core.annotation.NonNull;
import io.micronaut.core.async.annotation.SingleResult;
import io.micronaut.data.annotation.Query;
import io.micronaut.transaction.annotation.Transactional;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import org.olf.dcb.core.model.InactiveSupplierRequest;
import org.olf.dcb.core.model.PatronRequest;
import org.olf.dcb.core.model.SupplierRequest;
import org.reactivestreams.Publisher;
import java.util.UUID;


public interface InactiveSupplierRequestRepository {
	@NonNull
	@SingleResult
	Publisher<? extends InactiveSupplierRequest> save(@Valid @NotNull InactiveSupplierRequest inactiveSupplierRequest);

	@NonNull
	@SingleResult
	Publisher<InactiveSupplierRequest> findById(@NotNull UUID id);

	@NonNull
	Publisher<InactiveSupplierRequest> findAllByPatronRequest(@NotNull PatronRequest pr);

	@NonNull
	Publisher<InactiveSupplierRequest> findByPatronRequest(@NotNull PatronRequest pr);

	@NonNull
	Publisher<InactiveSupplierRequest> queryAll();

	@Transactional
	Publisher<Void> delete(UUID id);

	// No index on virtual_identity_id: one scan of the table, for a staff action that is rate limited
	@NonNull
	@SingleResult
	@Query(value = "UPDATE inactive_supplier_request SET virtual_identity_id = NULL WHERE virtual_identity_id = :virtualIdentityId", nativeQuery = true)
	Publisher<Long> updateClearVirtualIdentity(@NonNull UUID virtualIdentityId);

	@NonNull
	@SingleResult
	Publisher<Boolean> existsById(@NonNull UUID id);

	@SingleResult
	@NonNull
	Publisher<PatronRequest> findPatronRequestById(UUID inactiveSupplierRequestId);

	/** Keeps the inactive supplier requests made for these identities, without the link to them. */
	@Vetoed
	@NonNull
	@SingleResult
	Publisher<Long> unlinkVirtualIdentities(@NonNull Collection<UUID> identityIds);
}
