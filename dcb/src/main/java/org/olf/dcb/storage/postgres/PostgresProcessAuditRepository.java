package org.olf.dcb.storage.postgres;

import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.List;
import java.util.UUID;

import org.olf.dcb.core.audit.model.ProcessAuditLogEntry;
import org.olf.dcb.storage.ProcessAuditRepository;

import io.micronaut.data.model.query.builder.sql.Dialect;
import io.micronaut.data.r2dbc.annotation.R2dbcRepository;
import io.micronaut.data.repository.reactive.ReactiveStreamsCrudRepository;
import io.micronaut.transaction.TransactionDefinition.Propagation;
import io.micronaut.transaction.annotation.Transactional;
import io.r2dbc.spi.Connection;
import io.r2dbc.spi.Result;
import jakarta.inject.Singleton;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

@Singleton
@R2dbcRepository(dialect = Dialect.POSTGRES)
@Transactional(propagation = Propagation.MANDATORY)
public interface PostgresProcessAuditRepository extends ReactiveStreamsCrudRepository<ProcessAuditLogEntry, UUID>, ProcessAuditRepository {

	@Override
	default Mono<Long> insertBatch(Connection connection, List<ProcessAuditLogEntry> entries) {
		// Use the same conversion as Micronaut's R2dbcQueryStatement for timestamp without time zone.
		var zone = ZoneId.systemDefault();
		var statement = connection.createStatement("""
			INSERT INTO process_audit_log_entry (id, process_type, process_id, subject_id, message, "timestamp")
			SELECT * FROM unnest($1, $2, $3, $4, $5, $6)
			""")
			.bind(0, entries.stream().map(ProcessAuditLogEntry::getId).toArray(UUID[]::new))
			.bind(1, entries.stream().map(ProcessAuditLogEntry::getProcessType).toArray(String[]::new))
			.bind(2, entries.stream().map(ProcessAuditLogEntry::getProcessId).toArray(UUID[]::new))
			.bind(3, entries.stream().map(ProcessAuditLogEntry::getSubjectId).toArray(UUID[]::new))
			.bind(4, entries.stream().map(ProcessAuditLogEntry::getMessage).toArray(String[]::new))
			.bind(5, entries.stream().map(entry -> LocalDateTime.ofInstant(entry.getTimestamp(), zone))
				.toArray(LocalDateTime[]::new));
		return Flux.from(statement.execute()).concatMap(Result::getRowsUpdated).single();
	}
}
