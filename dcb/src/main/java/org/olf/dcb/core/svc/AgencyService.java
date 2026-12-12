package org.olf.dcb.core.svc;

import lombok.experimental.NonFinal;
import io.micronaut.transaction.TransactionDefinition.Propagation;
import io.micronaut.transaction.annotation.Transactional;
import java.util.Collection;
import static org.olf.dcb.utils.PropertyAccessUtils.getValueOrNull;
import static services.k_int.utils.ReactorUtils.fetchRelatedRecord;

import java.util.UUID;

import org.olf.dcb.core.HostLmsService;
import org.olf.dcb.core.audit.AuditContext;
import org.olf.dcb.core.audit.AuditedWrites;
import org.olf.dcb.core.model.Agency;
import org.olf.dcb.core.model.DataAgency;
import org.olf.dcb.core.model.DataHostLms;
import org.olf.dcb.core.model.HostLms;
import org.olf.dcb.storage.AgencyRepository;

import jakarta.inject.Singleton;
import lombok.Value;
import lombok.extern.slf4j.Slf4j;
import reactor.core.publisher.Mono;

@Slf4j
// Not final, as @Value would make it: its transactional methods are intercepted by a subclass
@Value
@NonFinal
@Singleton
public class AgencyService {
	AgencyRepository agencyRepository;
	HostLmsService hostLmsService;
	AuditedWrites auditedWrites;

	public Mono<DataAgency> findByCode(String code) {
		return Mono.from(agencyRepository.findOneByCode(code))
			.doOnSuccess(agency -> log.debug("Found agency: {}", agency))
			.flatMap(this::enrichWithHostLms);
	}

	public Mono<DataAgency> findById(UUID id) {
		log.debug("findById({})", id);

		return Mono.from(agencyRepository.findById(id));
	}

	private Mono<DataAgency> enrichWithHostLms(DataAgency agency) {
		return fetchRelatedRecord(agency, this::findHostLms, DataAgency::setHostLms);
	}

	private Mono<DataHostLms> findHostLms(DataAgency agency) {
		final var hostLmsId = getValueOrNull(agency, Agency::getHostLms, HostLms::getId);

		if (hostLmsId == null) {
			return Mono.empty();
		}

		return hostLmsService.findById(hostLmsId);
	}

	/** Sets whether the agency supplies and borrows, in the transaction already open, as {@code audit}. */
	@Transactional(propagation = Propagation.MANDATORY)
	public Mono<Long> setParticipation(UUID agencyId, boolean supplying, boolean borrowing, AuditContext audit) {
		return auditedWrites.run(audit, () -> agencyRepository.setParticipation(agencyId, supplying, borrowing));
	}

	/** Deletes the agency, in the transaction already open, as {@code audit}. */
	@Transactional(propagation = Propagation.MANDATORY)
	public Mono<Long> deleteAgency(UUID agencyId, AuditContext audit) {
		return auditedWrites.run(audit, () -> Mono.from(agencyRepository.delete(agencyId)).thenReturn(1L));
	}
}
