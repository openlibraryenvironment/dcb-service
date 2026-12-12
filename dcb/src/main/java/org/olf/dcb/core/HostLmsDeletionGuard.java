package org.olf.dcb.core;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

import org.olf.dcb.core.DeletionRefusal.Blocker;
import org.olf.dcb.request.lifecycle.ncip.profile.persistence.DcbProfileMembershipRepository;
import org.olf.dcb.storage.AgencyRepository;
import org.olf.dcb.storage.LibraryRepository;
import org.olf.dcb.storage.PatronIdentityRepository;

import jakarta.inject.Singleton;
import reactor.core.publisher.Mono;
import reactor.util.function.Tuple4;

/**
 * Refuses to delete a Host LMS that an agency, a patron identity, a library or a DCB profile
 * membership still references. Each of those holds a foreign key to the Host LMS row, so its
 * deletion would fail only after the catalogue had already been removed.
 */
@Singleton
public class HostLmsDeletionGuard {
	private final AgencyRepository agencyRepository;
	private final PatronIdentityRepository patronIdentityRepository;
	private final LibraryRepository libraryRepository;
	private final DcbProfileMembershipRepository membershipRepository;

	public HostLmsDeletionGuard(AgencyRepository agencyRepository,
		PatronIdentityRepository patronIdentityRepository, LibraryRepository libraryRepository,
		DcbProfileMembershipRepository membershipRepository) {

		this.agencyRepository = agencyRepository;
		this.patronIdentityRepository = patronIdentityRepository;
		this.libraryRepository = libraryRepository;
		this.membershipRepository = membershipRepository;
	}

	/** @return why the Host LMS may not be deleted, or empty when nothing references it */
	public Mono<Optional<String>> refusalFor(UUID hostLmsId) {
		return counts(hostLmsId)
			.map(counts -> DeletionRefusal.of("This Host LMS was not deleted because it is still used by: ", List.of(
				new Blocker(counts.getT1(), "agency", "agencies"),
				new Blocker(counts.getT2(), "patron identity", "patron identities"),
				new Blocker(counts.getT3(), "library", "libraries"),
				new Blocker(counts.getT4(), "DCB profile membership", "DCB profile memberships"))));
	}

	/** How many agencies, patron identities, libraries and DCB profile memberships reference the Host LMS. */
	public Mono<Long> referenceCount(UUID hostLmsId) {
		return counts(hostLmsId).map(counts -> counts.getT1() + counts.getT2() + counts.getT3() + counts.getT4());
	}

	private Mono<Tuple4<Long, Long, Long, Long>> counts(UUID hostLmsId) {
		return Mono.zip(
			Mono.from(agencyRepository.countByHostLmsId(hostLmsId)),
			Mono.from(patronIdentityRepository.countByHostLmsId(hostLmsId)),
			Mono.from(libraryRepository.countUsingHostLms(hostLmsId)),
			Mono.from(membershipRepository.countByHostLmsId(hostLmsId)));
	}
}
