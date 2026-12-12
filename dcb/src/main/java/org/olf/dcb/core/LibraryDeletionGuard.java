package org.olf.dcb.core;

import static org.olf.dcb.utils.PropertyAccessUtils.getValueOrNull;

import java.util.List;
import java.util.Optional;

import org.olf.dcb.core.DeletionRefusal.Blocker;
import org.olf.dcb.core.model.DataAgency;
import org.olf.dcb.core.model.Library;
import org.olf.dcb.storage.AgencyRepository;
import org.olf.dcb.storage.LibraryUserAccountRepository;
import org.olf.dcb.storage.LocationRepository;
import org.olf.dcb.storage.PatronIdentityRepository;
import org.olf.dcb.storage.PatronRequestRepository;

import jakarta.inject.Singleton;
import reactor.core.publisher.Mono;

/**
 * Refuses to delete a library while its agency still has locations, patron identities or patron
 * requests, or the library still has staff accounts. Deleting the library row alone would leave
 * that agency lending and borrowing with no library.
 */
@Singleton
public class LibraryDeletionGuard {
	private final AgencyRepository agencyRepository;
	private final LocationRepository locationRepository;
	private final PatronIdentityRepository patronIdentityRepository;
	private final PatronRequestRepository patronRequestRepository;
	private final LibraryUserAccountRepository libraryUserAccountRepository;

	public LibraryDeletionGuard(AgencyRepository agencyRepository,
		LocationRepository locationRepository, PatronIdentityRepository patronIdentityRepository,
		PatronRequestRepository patronRequestRepository,
		LibraryUserAccountRepository libraryUserAccountRepository) {

		this.agencyRepository = agencyRepository;
		this.locationRepository = locationRepository;
		this.patronIdentityRepository = patronIdentityRepository;
		this.patronRequestRepository = patronRequestRepository;
		this.libraryUserAccountRepository = libraryUserAccountRepository;
	}

	/** @return why the library may not be deleted, or empty when nothing is attached to it */
	public Mono<Optional<String>> refusalFor(Library library) {
		final Mono<DataAgency> agency = agencyOf(library).cache();

		return Mono.zip(
				agency.flatMap(a -> Mono.from(locationRepository.countByAgencyId(a.getId())))
					.defaultIfEmpty(0L),
				agency.flatMap(a -> Mono.from(patronIdentityRepository.countByResolvedAgencyId(a.getId())))
					.defaultIfEmpty(0L),
				agency.flatMap(a -> Mono.from(patronRequestRepository.countInvolvingAgency(a.getId(), a.getCode())))
					.defaultIfEmpty(0L),
				Mono.from(libraryUserAccountRepository.countByLibraryId(library.getId())))
			.map(counts -> DeletionRefusal.of("This library was not deleted because it still has: ", List.of(
				new Blocker(counts.getT1(), "location", "locations"),
				new Blocker(counts.getT2(), "patron identity", "patron identities"),
				new Blocker(counts.getT3(), "patron request as borrower, supplier or pickup library",
					"patron requests as borrower, supplier or pickup library"),
				new Blocker(counts.getT4(), "staff account", "staff accounts"))));
	}

	/**
	 * The library's agency. {@code library.agency_id} is nullable and {@code agency_code} is not, so a
	 * library never linked by id is matched by code.
	 */
	public Mono<DataAgency> agencyOf(Library library) {
		final var agencyId = getValueOrNull(library, Library::getAgency, DataAgency::getId);

		return agencyId != null
			? Mono.from(agencyRepository.findById(agencyId))
			: Mono.from(agencyRepository.findOneByCode(library.getAgencyCode()));
	}
}
