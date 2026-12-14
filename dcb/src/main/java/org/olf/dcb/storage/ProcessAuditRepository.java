package org.olf.dcb.storage;

import java.util.List;
import java.util.UUID;

import org.olf.dcb.core.audit.model.ProcessAuditLogEntry;
import org.reactivestreams.Publisher;

import io.micronaut.core.annotation.NonNull;
import io.micronaut.core.annotation.Vetoed;
import io.micronaut.core.async.annotation.SingleResult;
import io.r2dbc.spi.Connection;
import jakarta.validation.Valid;
import reactor.core.publisher.Mono;

public interface ProcessAuditRepository {

	@NonNull
	Publisher<ProcessAuditLogEntry> findAllBySubjectId(@NonNull UUID subjectId);
	
	
	@NonNull
	@SingleResult
	@SuppressWarnings("all")
	<S extends ProcessAuditLogEntry> Publisher<S> save(@NonNull @Valid S entity);

	@Vetoed
	Mono<Long> insertBatch(Connection connection, List<ProcessAuditLogEntry> entries);
	
	@NonNull
	@SingleResult
	Publisher<Long> deleteAllBySubjectIdAndProcessTypeAndProcessIdNot(@NonNull UUID subjectId, @NonNull String auditProcessType, @NonNull UUID auditProcessId);
	
}
