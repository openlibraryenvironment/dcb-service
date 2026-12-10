package org.olf.dcb.storage;

import java.time.Instant;
import java.util.UUID;

import org.olf.dcb.core.model.PatronRequest;
import org.olf.dcb.core.model.PatronRequestAudit;
import org.reactivestreams.Publisher;

import io.micronaut.core.annotation.NonNull;
import io.micronaut.core.async.annotation.SingleResult;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;

public interface PatronRequestAuditRepository {

	@NonNull
	@SingleResult
	Publisher<? extends PatronRequestAudit> save(@Valid @NotNull @NonNull PatronRequestAudit patronRequestAudit);

	Publisher<PatronRequestAudit> findByPatronRequest(@NotNull @NonNull PatronRequest patronRequest);

	Publisher<PatronRequestAudit> findAllByPatronRequest(@NotNull @NonNull PatronRequest patronRequest);

	Publisher<PatronRequestAudit> findAllByPatronRequestOrderByAuditDate(@NotNull @NonNull PatronRequest patronRequest);

	// At most 20 rows by construction: enough to reach the failure behind a request's Error
	Publisher<PatronRequestAudit> findTop20ByPatronRequestOrderByAuditDateDesc(@NotNull @NonNull PatronRequest patronRequest);

	Publisher<PatronRequestAudit> findAllByPatronRequestAndAuditDateGreaterThanEqualsOrderByAuditDate(
		@NotNull @NonNull PatronRequest patronRequest, @NotNull @NonNull Instant auditDate);

	@NonNull
	Publisher<PatronRequestAudit> queryAll();

	@SingleResult
	Publisher<Void> delete(UUID id);
}
