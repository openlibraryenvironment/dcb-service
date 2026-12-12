package org.olf.dcb.core.deletion;

import static org.olf.dcb.core.deletion.DeletionCategory.AGENCY_AND_LOCATIONS;
import static org.olf.dcb.core.deletion.DeletionCategory.CATALOGUE;
import static org.olf.dcb.core.deletion.DeletionCategory.FINISHED_REQUESTS;
import static org.olf.dcb.core.deletion.DeletionCategory.HOST_LMS;
import static org.olf.dcb.core.deletion.DeletionCategory.LIBRARY_PROFILE;
import static org.olf.dcb.core.deletion.DeletionCategory.PATRONS;
import static org.olf.dcb.core.deletion.DeletionCategory.STAFF_ACCOUNTS;
import static org.olf.dcb.core.deletion.DeletionCategory.STATISTICS;
import static org.olf.dcb.core.deletion.DeletionChunks.LOCK_TIMEOUT;
import static org.olf.dcb.core.deletion.DeletionChunks.LOCK_TIMEOUT;
import static org.olf.dcb.core.deletion.DeletionChunks.STATEMENT_TIMEOUT;
import static org.olf.dcb.core.deletion.FinishedRequestHandling.ANONYMISE;
import static org.olf.dcb.core.deletion.FinishedRequestHandling.KEEP;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import org.olf.dcb.core.HostLmsDeletionGuard;
import org.olf.dcb.core.LibraryDeletionGuard;
import org.olf.dcb.core.model.DataAgency;
import org.olf.dcb.core.model.DataHostLms;
import org.olf.dcb.core.model.Library;
import org.olf.dcb.core.svc.BibRecordService;
import org.olf.dcb.storage.AgencyRepository;
import org.olf.dcb.storage.DeletionBatchRepository;
import org.olf.dcb.storage.DeletionBatchRepository.Batch;
import org.olf.dcb.storage.DeletionBatchRepository.Keys;
import org.olf.dcb.storage.DeletionJobStore;
import org.olf.dcb.storage.HostLmsRepository;
import org.olf.dcb.storage.LibraryRepository;

import io.micronaut.core.annotation.Nullable;
import io.micronaut.data.r2dbc.operations.R2dbcOperations;
import io.micronaut.http.HttpStatus;
import io.micronaut.http.exceptions.HttpStatusException;
import io.micronaut.serde.ObjectMapper;
import jakarta.inject.Singleton;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

/**
 * Turns what staff ask for into the plan that runs: which categories it includes, which of them
 * staff may leave out, how many rows each changes, what blocks it, and the token a start presents
 * to show it confirmed this plan. One count per category, each read by the index
 * {@code PostgresDeletionBatchRepository} names for its batch.
 */
@Singleton
public class DeletionPlanner {
	static final String ALWAYS = "Included unless the library's profile is kept";
	static final String STAFF_BELONG = "Staff accounts belong to the library";
	static final String PATRONS_FOLLOW = "Patrons follow the finished requests choice";
	static final String HOST_LMS_NEEDS = "Required when the Host LMS is deleted";
	static final String PROFILE_FOLLOWS = "Follows the library profile";
	static final String HOST_LMS_SCOPE = "The scope deletes the Host LMS";
	static final String CATALOGUE_SCOPE = "The scope deletes the Host LMS's catalogue";

	private static final Set<DeletionCategory> HOST_LMS_CATEGORIES = EnumSet.complementOf(EnumSet.of(CATALOGUE));
	private static final Set<DeletionScope> PROFILE_SCOPES = EnumSet.of(DeletionScope.LIBRARY, DeletionScope.CUSTOM,
		DeletionScope.LIBRARY_AND_HOST_LMS);
	private static final Set<DeletionCategory> LIBRARY_CATEGORIES = EnumSet.complementOf(EnumSet.of(HOST_LMS, CATALOGUE));

	/** The plan, and what the job needs to run it. */
	record Planned(DeletionPlan plan, String targetKey, String confirmName, @Nullable UUID libraryId,
		@Nullable UUID hostLmsId, Set<DeletionCategory> included,
		FinishedRequestHandling finishedRequests, boolean disableSignIn, List<DeletionStep> steps,
		Optional<StoredJob> latest) {
	}

	record StoredJob(UUID id, DeletionCheckpoint checkpoint) {
	}

	/** {@code offered} is what the preview lists, included or not. */
	private record Choice(Set<DeletionCategory> offered, Set<DeletionCategory> included,
		FinishedRequestHandling finishedRequests, Map<DeletionCategory, String> required) {
	}

	private final R2dbcOperations operations;
	private final DeletionJobStore store;
	private final DeletionBatchRepository batches;
	private final LibraryRepository libraries;
	private final LibraryDeletionGuard libraryGuard;
	private final DeletionBlockers blockers;
	private final ObjectMapper mapper;
	private final HostLmsRepository hostLmsRepository;
	private final AgencyRepository agencies;
	private final HostLmsDeletionGuard hostLmsGuard;
	private final BibRecordService bibRecordService;

	DeletionPlanner(R2dbcOperations operations, DeletionJobStore store, DeletionBatchRepository batches,
		LibraryRepository libraries, LibraryDeletionGuard libraryGuard, DeletionBlockers blockers, ObjectMapper mapper,
		HostLmsRepository hostLmsRepository, AgencyRepository agencies, HostLmsDeletionGuard hostLmsGuard,
		BibRecordService bibRecordService) {

		this.hostLmsRepository = hostLmsRepository;
		this.agencies = agencies;
		this.hostLmsGuard = hostLmsGuard;
		this.bibRecordService = bibRecordService;
		this.operations = operations;
		this.store = store;
		this.batches = batches;
		this.libraries = libraries;
		this.libraryGuard = libraryGuard;
		this.blockers = blockers;
		this.mapper = mapper;
	}

	Mono<Planned> plan(DeletionRequest request) {
		if (request.scope() == null) {
			return Mono.error(badRequest("A deletion needs a scope"));
		}
		if (keepProfiles(request) && !PROFILE_SCOPES.contains(request.scope())) {
			return Mono.error(badRequest("A Host LMS deletion without its libraries has no library profile to keep"));
		}

		return switch (request.scope()) {
			case LIBRARY, CUSTOM -> planLibrary(request);
			case LIBRARY_AND_HOST_LMS, HOST_LMS -> planHostLms(request);
			case HOST_LMS_CATALOGUE -> planCatalogue(request);
		};
	}

	private Mono<Planned> planLibrary(DeletionRequest request) {
		if (request.libraryId() == null || request.hostLmsId() != null) {
			return Mono.error(badRequest("A library deletion names the library, and no Host LMS"));
		}

		final Choice choice;
		try {
			choice = chooseForLibrary(request);
		}
		catch (HttpStatusException refused) {
			return Mono.error(refused);
		}

		return Mono.from(libraries.findById(request.libraryId()))
			.switchIfEmpty(Mono.error(() -> new HttpStatusException(HttpStatus.NOT_FOUND, "No library with that id")))
			.flatMap(library -> libraryGuard.agencyOf(library)
				.map(Optional::of)
				.defaultIfEmpty(Optional.empty())
				.flatMap(agency -> planLibrary(request, choice, library, agency.orElse(null))));
	}

	private Mono<Planned> planLibrary(DeletionRequest request, Choice choice, Library library,
		@Nullable DataAgency agency) {

		final var hostLmsId = Optional.ofNullable(agency).map(DataAgency::getHostLms).map(DataHostLms::getId).orElse(null);
		final var target = new DeletionTarget(library.getId(),
			agency == null ? null : agency.getId(),
			agency == null ? library.getAgencyCode() : agency.getCode(),
			hostLmsId, null, null);
		final var targetKey = "library:" + library.getId();
		final Mono<Optional<StoredJob>> hostJob = hostLmsId == null ? Mono.just(Optional.empty()) : latest(hostKey(hostLmsId));

		return Mono.zip(
				counts(target),
				agency == null ? Mono.just(List.<DeletionBlocker>of()) : blockers.unsettledRequests(agency),
				latest(targetKey),
				hostJob)
			.map(found -> {
				final var blocking = new ArrayList<DeletionBlocker>();
				running(found.getT3()).ifPresent(blocking::add);
				running(found.getT4()).ifPresent(blocking::add);
				blocking.addAll(found.getT2());

				return planned(request, choice, target, library.getFullName(), library.getFullName(), targetKey,
					library.getId(), null, found.getT1(), List.of(), blocking,
					DeletionSteps.forLibrary(target, choice.included(), choice.finishedRequests()), found.getT3());
			});
	}

	/**
	 * LIBRARY includes everything the library owns. CUSTOM includes what staff chose, with the
	 * profile and staff accounts in unless the profile is kept, and patrons following the finished
	 * requests choice. A kept profile keeps the staff accounts and statistics, and needs the agency
	 * deleted.
	 */
	private static Choice chooseForLibrary(DeletionRequest request) {
		final var requested = request.scope() == DeletionScope.LIBRARY
			? EnumSet.of(AGENCY_AND_LOCATIONS, FINISHED_REQUESTS, STATISTICS)
			: requestedCategories(request);
		final var keepProfile = keepProfiles(request);

		if (requested.contains(HOST_LMS)) {
			throw badRequest("A Host LMS is deleted with the LIBRARY_AND_HOST_LMS or HOST_LMS scope");
		}
		if (keepProfile && !requested.contains(AGENCY_AND_LOCATIONS)) {
			throw badRequest("A library keeps its profile only when its agency and locations are deleted");
		}

		final var handling = request.finishedRequests() == null ? ANONYMISE : request.finishedRequests();
		final var included = keepProfile ? EnumSet.noneOf(DeletionCategory.class) : EnumSet.of(LIBRARY_PROFILE, STAFF_ACCOUNTS);
		final var required = new EnumMap<DeletionCategory, String>(DeletionCategory.class);
		if (!keepProfile) {
			required.put(LIBRARY_PROFILE, ALWAYS);
		}
		required.put(STAFF_ACCOUNTS, STAFF_BELONG);
		required.put(PATRONS, PATRONS_FOLLOW);
		if (keepProfile) {
			required.put(STATISTICS, PROFILE_FOLLOWS);
		}

		for (var optional : List.of(AGENCY_AND_LOCATIONS, FINISHED_REQUESTS, STATISTICS)) {
			if (requested.contains(optional) && !required.containsKey(optional)) {
				included.add(optional);
			}
		}

		final var finished = included.contains(FINISHED_REQUESTS) ? handling : KEEP;
		if (finished == ANONYMISE) {
			included.add(PATRONS);
		}

		return new Choice(LIBRARY_CATEGORIES, included, finished, required);
	}

	private static boolean keepProfiles(DeletionRequest request) {
		return Boolean.TRUE.equals(request.keepLibraryProfiles());
	}

	private static EnumSet<DeletionCategory> requestedCategories(DeletionRequest request) {
		final var requested = EnumSet.noneOf(DeletionCategory.class);
		Optional.ofNullable(request.categories()).ifPresent(requested::addAll);
		return requested;
	}

	/**
	 * Both Host LMS scopes include everything the Host LMS needs gone. LIBRARY_AND_HOST_LMS may keep
	 * each library's profile, and with it the staff accounts and statistics that belong to the library;
	 * HOST_LMS has no library, and refuses to keep one.
	 */
	private static Choice chooseForHostLms(DeletionRequest request) {
		if (request.finishedRequests() == KEEP) {
			throw badRequest("Deleting a Host LMS anonymises finished requests: their patron identities name it");
		}

		final var keepProfile = keepProfiles(request);
		final var required = new EnumMap<DeletionCategory, String>(DeletionCategory.class);
		if (!keepProfile) {
			required.put(LIBRARY_PROFILE, ALWAYS);
		}
		required.put(STAFF_ACCOUNTS, STAFF_BELONG);
		required.put(PATRONS, PATRONS_FOLLOW);
		required.put(AGENCY_AND_LOCATIONS, HOST_LMS_NEEDS);
		required.put(FINISHED_REQUESTS, HOST_LMS_NEEDS);
		required.put(STATISTICS, PROFILE_FOLLOWS);
		required.put(HOST_LMS, HOST_LMS_SCOPE);

		final var included = EnumSet.copyOf(HOST_LMS_CATEGORIES);
		if (keepProfile) {
			included.removeAll(EnumSet.of(LIBRARY_PROFILE, STAFF_ACCOUNTS, STATISTICS));
		}

		return new Choice(HOST_LMS_CATEGORIES, included, ANONYMISE, required);
	}

	private Mono<Planned> planHostLms(DeletionRequest request) {
		if (request.hostLmsId() == null || request.libraryId() != null) {
			return Mono.error(badRequest("A Host LMS deletion names the Host LMS, and no library"));
		}

		final Choice choice;
		try {
			choice = chooseForHostLms(request);
		}
		catch (HttpStatusException refused) {
			return Mono.error(refused);
		}

		return Mono.from(hostLmsRepository.findById(request.hostLmsId()))
			.switchIfEmpty(Mono.error(() -> new HttpStatusException(HttpStatus.NOT_FOUND, "No Host LMS with that id")))
			.flatMap(host -> request.scope() == DeletionScope.HOST_LMS
				? planHostLmsAlone(request, choice, host)
				: planHostLmsAndLibraries(request, choice, host));
	}

	private Mono<Planned> planHostLmsAlone(DeletionRequest request, Choice choice, DataHostLms host) {
		final var hostTarget = hostTarget(host);
		final var targetKey = hostKey(host.getId());

		return Mono.zip(hostLmsGuard.referenceCount(host.getId()), bibs(host.getId()), latest(targetKey))
			.map(found -> {
				final var blocking = new ArrayList<DeletionBlocker>();
				running(found.getT3()).ifPresent(blocking::add);
				if (found.getT1() > 0) {
					blocking.add(new DeletionBlocker(DeletionBlockerCode.HOST_LMS_IN_USE, found.getT1(), List.of(), null, null,
						null));
				}

				return planned(request, choice, hostTarget, host.getName(), host.getCode(), targetKey, null, host.getId(),
					Map.of(HOST_LMS, found.getT2()), List.of(), blocking, DeletionSteps.forHostLms(hostTarget), found.getT3());
			});
	}

	/**
	 * Every agency on the Host LMS, with its library if it has one, each as a library deletion;
	 * each library holding the Host LMS as its second system, unlinked; then the Host LMS. All or
	 * nothing: any member's blocker refuses the whole.
	 */
	private Mono<Planned> planHostLmsAndLibraries(DeletionRequest request, Choice choice, DataHostLms host) {
		final var hostTarget = hostTarget(host);
		final var targetKey = hostKey(host.getId());

		return Flux.from(agencies.findByHostLmsIds(List.of(host.getId())))
			.collectList()
			.flatMap(onHost -> Flux.from(onHost.isEmpty()
					? Flux.<Library>empty()
					: libraries.findByAgencyCodes(onHost.stream().map(DataAgency::getCode).toList()))
				.collectList()
				.zipWith(Flux.from(libraries.findBySecondHostLmsId(host.getId())).collectList())
				.flatMap(found -> {
					final var members = members(onHost, found.getT1(), host);
					final var deleted = members.stream().map(DeletionTarget::libraryId).filter(Objects::nonNull)
						.collect(Collectors.toSet());
					final var unlinkedLibraries = found.getT2().stream()
						.filter(library -> !deleted.contains(library.getId()))
						.toList();
					final var unlinked = unlinkedLibraries.stream()
						.map(library -> new DeletionTarget(library.getId(), null, null, null, null, library.getFullName()))
						.toList();
					final var listed = new ArrayList<DeletionPlanLibrary>();
					final var kept = !choice.included().contains(LIBRARY_PROFILE);
					members.forEach(member -> listed.add(new DeletionPlanLibrary(member.libraryId(), member.agencyCode(),
						member.label(), kept && member.libraryId() != null)));
					unlinkedLibraries.forEach(library -> listed.add(
						new DeletionPlanLibrary(library.getId(), library.getAgencyCode(), library.getFullName(), true)));

					return Flux.fromIterable(members)
						.concatMap(member -> Mono.zip(counts(member), memberBlockers(member)))
						.collectList()
						.zipWith(Mono.zip(bibs(host.getId()), latest(targetKey)))
						.map(counted -> {
							final var rows = new EnumMap<DeletionCategory, Long>(DeletionCategory.class);
							final var blocking = new ArrayList<DeletionBlocker>();
							final var latest = counted.getT2().getT2();
							running(latest).ifPresent(blocking::add);
							counted.getT1().forEach(member -> {
								member.getT1().forEach((category, count) -> rows.merge(category, count, Long::sum));
								blocking.addAll(member.getT2());
							});
							rows.put(HOST_LMS, counted.getT2().getT1());

							final var steps = new ArrayList<DeletionStep>();
							members.forEach(member -> steps.addAll(
								DeletionSteps.forLibrary(member, choice.included(), choice.finishedRequests())));
							unlinked.forEach(library -> steps.addAll(DeletionSteps.unlinkSecondHostLms(library)));
							steps.addAll(DeletionSteps.forHostLms(hostTarget));

							return planned(request, choice, hostTarget, host.getName(), host.getCode(), targetKey, null,
								host.getId(), rows, listed, blocking, steps, latest);
						});
				}));
	}

	/**
	 * Refused while an agency using the Host LMS supplies or borrows, or has a request not yet
	 * settled: a request placed again reads its cluster's selected bib, which may be one this deletes.
	 */
	private Mono<Planned> planCatalogue(DeletionRequest request) {
		if (request.hostLmsId() == null || request.libraryId() != null) {
			return Mono.error(badRequest("A Host LMS deletion names the Host LMS, and no library"));
		}

		final var choice = new Choice(EnumSet.of(CATALOGUE), EnumSet.of(CATALOGUE), KEEP, Map.of(CATALOGUE, CATALOGUE_SCOPE));

		return Mono.from(hostLmsRepository.findById(request.hostLmsId()))
			.switchIfEmpty(Mono.error(() -> new HttpStatusException(HttpStatus.NOT_FOUND, "No Host LMS with that id")))
			.flatMap(host -> agenciesUsing(host).flatMap(using -> planCatalogue(request, choice, host, using)));
	}

	private Mono<Planned> planCatalogue(DeletionRequest request, Choice choice, DataHostLms host, List<DataAgency> using) {
		final var hostTarget = hostTarget(host);
		final var targetKey = hostKey(host.getId());
		final var participating = using.stream()
			.filter(agency -> Boolean.TRUE.equals(agency.getIsSupplyingAgency())
				|| Boolean.TRUE.equals(agency.getIsBorrowingAgency()))
			.map(DataAgency::getId)
			.collect(Collectors.toSet());

		return Flux.from(using.isEmpty()
				? Flux.<Library>empty()
				: libraries.findByAgencyCodes(using.stream().map(DataAgency::getCode).toList()))
			.collectList()
			.map(withAgencies -> members(using, withAgencies, host))
			.flatMap(members -> Flux.fromIterable(members)
				.concatMap(this::memberBlockers)
				.collectList()
				.zipWith(Mono.zip(bibs(host.getId()), latest(targetKey)))
				.map(found -> {
					final var latest = found.getT2().getT2();
					final var blocking = new ArrayList<DeletionBlocker>();
					running(latest).ifPresent(blocking::add);
					members.stream()
						.filter(member -> participating.contains(member.agencyId()))
						.map(member -> new DeletionBlocker(DeletionBlockerCode.HOST_LMS_PARTICIPATING, 1, List.of(), null, null,
							member.label()))
						.forEach(blocking::add);
					found.getT1().forEach(blocking::addAll);

					return planned(request, choice, hostTarget, host.getName(), host.getCode(), targetKey, null, host.getId(),
						Map.of(CATALOGUE, found.getT2().getT1()), List.of(), blocking,
						DeletionSteps.forHostLmsCatalogue(hostTarget), latest);
				}));
	}

	/** The agencies on the Host LMS, and those of the libraries that hold it as their second system. */
	private Mono<List<DataAgency>> agenciesUsing(DataHostLms host) {
		return Flux.from(agencies.findByHostLmsIds(List.of(host.getId())))
			.collectList()
			.zipWith(Flux.from(libraries.findBySecondHostLmsId(host.getId()))
				.mapNotNull(Library::getAgencyCode)
				.collectList())
			.flatMap(found -> found.getT2().isEmpty()
				? Mono.just(found.getT1())
				: Flux.from(agencies.findByCodeIn(found.getT2()))
					.collectList()
					.map(second -> Stream.concat(found.getT1().stream(), second.stream())
						.collect(Collectors.toMap(DataAgency::getId, agency -> agency, (first, again) -> first,
							LinkedHashMap::new))
						.values().stream().toList()));
	}

	/** Each agency on the Host LMS, with the library that has its code, by library name. */
	private static List<DeletionTarget> members(List<DataAgency> onHost, List<Library> withAgencies, DataHostLms host) {
		final var byCode = withAgencies.stream()
			.collect(Collectors.toMap(Library::getAgencyCode, library -> library, (first, second) -> first));

		return onHost.stream()
			.map(agency -> {
				final var library = byCode.get(agency.getCode());
				return new DeletionTarget(library == null ? null : library.getId(), agency.getId(), agency.getCode(),
					host.getId(), host.getCode(), library == null ? agency.getName() : library.getFullName());
			})
			.sorted(Comparator.comparing(DeletionTarget::label, Comparator.nullsLast(String::compareTo)))
			.toList();
	}

	/** A member's unsettled requests, and any deletion of its library already in progress. */
	private Mono<List<DeletionBlocker>> memberBlockers(DeletionTarget member) {
		final var agency = DataAgency.builder().id(member.agencyId()).code(member.agencyCode()).build();
		final Mono<Optional<StoredJob>> libraryJob = member.libraryId() == null
			? Mono.just(Optional.empty())
			: latest("library:" + member.libraryId());

		return Mono.zip(blockers.unsettledRequests(agency), libraryJob)
			.map(found -> {
				final var blocking = new ArrayList<DeletionBlocker>();
				running(found.getT2()).ifPresent(blocking::add);
				blocking.addAll(found.getT1());
				return blocking.stream().map(blocker -> blocker.of(member.label())).toList();
			});
	}

	private Planned planned(DeletionRequest request, Choice choice, DeletionTarget target, String targetName,
		String confirmName, String targetKey, @Nullable UUID libraryId, @Nullable UUID hostLmsId,
		Map<DeletionCategory, Long> rows, List<DeletionPlanLibrary> libraries, List<DeletionBlocker> blocking,
		List<DeletionStep> steps, Optional<StoredJob> latest) {

		final var disableSignIn = request.disableSignIn() == null || request.disableSignIn();
		final var categories = EnumSet.allOf(DeletionCategory.class).stream()
			.filter(category -> choice.offered().contains(category))
			.map(category -> new DeletionCategoryPlan(category, choice.included().contains(category),
				choice.required().containsKey(category), choice.required().get(category),
				choice.included().contains(category) ? rows.getOrDefault(category, 0L) : 0L))
			.toList();

		final var plan = new DeletionPlan(request.scope(), targetName, categories, libraries, blocking, blocking.isEmpty(),
			token(request.scope(), target, choice, disableSignIn, categories, libraries));

		return new Planned(plan, targetKey, confirmName, libraryId, hostLmsId, choice.included(),
			choice.finishedRequests(), disableSignIn, steps, latest);
	}

	private static Optional<DeletionBlocker> running(Optional<StoredJob> latest) {
		return latest.filter(job -> DeletionJobState.IN_PROGRESS.contains(job.checkpoint().state()))
			.map(job -> DeletionBlocker.running(job.id()));
	}

	private static DeletionTarget hostTarget(DataHostLms host) {
		return new DeletionTarget(null, null, null, host.getId(), host.getCode(), host.getCode());
	}

	static String hostKey(UUID hostLmsId) {
		return "hostlms:" + hostLmsId;
	}

	private Mono<Long> bibs(UUID hostLmsId) {
		return Flux.from(operations.withTransaction(status ->
				store.limitStatements(status.getConnection(), STATEMENT_TIMEOUT, LOCK_TIMEOUT)
					.then(bibRecordService.countHostLmsBibs(hostLmsId))))
			.reduce((earlier, later) -> later)
			.defaultIfEmpty(0L);
	}

	private Mono<Map<DeletionCategory, Long>> counts(DeletionTarget target) {
		final var keys = target.keys();
		final var hasAgency = target.agencyId() != null;

		return Flux.from(operations.withTransaction(status -> {
				final var connection = status.getConnection();

				return store.limitStatements(connection, STATEMENT_TIMEOUT, LOCK_TIMEOUT)
					.then(Mono.zip(
						batches.countContacts(connection, target.libraryId())
							.zipWith(batches.count(connection, Batch.LIBRARY_GROUP_MEMBERS, keys), (contacts, groups) -> 1 + contacts + groups),
						batches.count(connection, Batch.STAFF_ACCOUNTS, keys),
						hasAgency ? batches.count(connection, Batch.LOCATIONS, keys).map(locations -> 1 + locations) : Mono.just(0L),
						hasAgency ? blockers.requestsInvolving(target.agencyId(), target.agencyCode()) : Mono.just(0L),
						hasAgency ? batches.count(connection, Batch.PATRONS_ANONYMISED, keys) : Mono.just(0L),
						target.agencyCode() != null ? batches.count(connection, Batch.STATISTICS, keys) : Mono.just(0L)))
					.map(counted -> {
						final var rows = new EnumMap<DeletionCategory, Long>(DeletionCategory.class);
						rows.put(LIBRARY_PROFILE, counted.getT1());
						rows.put(STAFF_ACCOUNTS, counted.getT2());
						rows.put(AGENCY_AND_LOCATIONS, counted.getT3());
						rows.put(FINISHED_REQUESTS, counted.getT4());
						rows.put(PATRONS, counted.getT5());
						rows.put(STATISTICS, counted.getT6());
						return (Map<DeletionCategory, Long>) rows;
					});
			}))
			.reduce((earlier, later) -> later);
	}

	/** The newest run of a deletion of this target, if any. */
	Mono<Optional<StoredJob>> latest(String targetKey) {
		return Flux.from(operations.withTransaction(status ->
				store.findByTarget(status.getConnection(), DeletionCheckpoint.KIND, targetKey)))
			.collectList()
			.map(runs -> runs.isEmpty()
				? Optional.<StoredJob>empty()
				: Optional.of(read(runs.get(0))).map(checkpoint -> new StoredJob(DeletionJobService.idOf(checkpoint), checkpoint)));
	}

	/**
	 * What staff confirmed, as a hash: the scope, the target, what is included, each category's
	 * row count to its order of magnitude, and every library a Host LMS deletion lists, so a start
	 * runs only the plan previewed, though a few rows more or fewer do not refuse it.
	 */
	static String token(DeletionScope scope, DeletionTarget target, Choice choice, boolean disableSignIn,
		List<DeletionCategoryPlan> categories, List<DeletionPlanLibrary> libraries) {

		final var canonical = String.join("|",
			scope.name(),
			String.valueOf(target.libraryId()),
			String.valueOf(target.hostLmsId()),
			choice.finishedRequests().name(),
			String.valueOf(disableSignIn),
			categories.stream()
				.map(category -> category.category().name() + ":" + category.included() + ":" + magnitude(category.rows()))
				.collect(Collectors.joining(",")),
			libraries.stream().map(DeletionPlanLibrary::canonical).sorted().collect(Collectors.joining(",")));

		try {
			return Base64.getUrlEncoder().withoutPadding().encodeToString(
				MessageDigest.getInstance("SHA-256").digest(canonical.getBytes(StandardCharsets.UTF_8)));
		}
		catch (NoSuchAlgorithmException e) {
			throw new IllegalStateException("SHA-256 is missing from this JVM", e);
		}
	}

	private static int magnitude(long rows) {
		return rows == 0 ? 0 : String.valueOf(rows).length();
	}

	private DeletionCheckpoint read(String json) {
		try {
			return mapper.readValue(json, DeletionCheckpoint.class);
		}
		catch (IOException e) {
			throw new IllegalStateException("Cannot read a deletion checkpoint", e);
		}
	}

	static HttpStatusException badRequest(String message) {
		return new HttpStatusException(HttpStatus.BAD_REQUEST, message);
	}
}
