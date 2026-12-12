package org.olf.dcb.core.deletion;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

import org.olf.dcb.core.model.DataAgency;
import org.olf.dcb.core.model.PatronRequest.Status;
import org.olf.dcb.storage.LocationRepository;
import org.olf.dcb.storage.PatronRequestRepository;
import org.olf.dcb.storage.UnsettledRequestCount;

import jakarta.inject.Singleton;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

/**
 * The rule a deletion obeys: no request involving the library as borrower, supplier or pickup
 * library may be unsettled. Counted by the same involvement the library deletion guard counts.
 */
@Singleton
public class DeletionBlockers {
	static final Duration UNCHANGED = Duration.ofDays(90);
	static final String NO_STATUS = "NONE";

	private final PatronRequestRepository patronRequestRepository;
	private final LocationRepository locationRepository;

	public DeletionBlockers(PatronRequestRepository patronRequestRepository, LocationRepository locationRepository) {
		this.patronRequestRepository = patronRequestRepository;
		this.locationRepository = locationRepository;
	}

	/**
	 * Empty when every request involving the agency is settled. One read of patron_request, and,
	 * when there are blockers, one of the agency's locations for the grid's query.
	 */
	public Mono<List<DeletionBlocker>> unsettledRequests(DataAgency agency) {
		return Flux.from(patronRequestRepository.countUnsettledInvolvingAgencyByStatus(agency.getId(),
				agency.getCode(), Status.SETTLED_STATE_CODES, Instant.now().minus(UNCHANGED)))
			.map(DeletionBlockers::statusCount)
			.collectList()
			.flatMap(byStatus -> byStatus.isEmpty()
				? Mono.just(List.<DeletionBlocker>of())
				: Flux.from(locationRepository.queryAllByAgency(agency))
					.map(location -> location.getId().toString())
					.collectList()
					.map(locations -> List.of(new DeletionBlocker(DeletionBlockerCode.REQUESTS_NOT_FINALISED,
						byStatus.stream().mapToLong(DeletionStatusCount::count).sum(), byStatus,
						DeletionRequestsQuery.unsettledInvolving(agency.getCode(), locations, byStatus.stream()
							.map(DeletionStatusCount::status).filter(status -> !NO_STATUS.equals(status)).toList()),
						null, null))));
	}

	/** Every request the agency is party to, settled or not: the requests a deletion keeps. One read of patron_request. */
	public Mono<Long> requestsInvolving(UUID agencyId, String agencyCode) {
		return Mono.from(patronRequestRepository.countInvolvingAgency(agencyId, agencyCode)).defaultIfEmpty(0L);
	}

	private static DeletionStatusCount statusCount(UnsettledRequestCount count) {
		return new DeletionStatusCount(count.getStatusCode() == null ? NO_STATUS : count.getStatusCode(),
			count.getCount() == null ? 0 : count.getCount(),
			count.getUnchangedCount() == null ? 0 : count.getUnchangedCount());
	}
}
