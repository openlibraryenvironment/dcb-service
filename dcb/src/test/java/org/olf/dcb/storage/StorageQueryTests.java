package org.olf.dcb.storage;

import static java.util.UUID.randomUUID;
import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.closeTo;
import static org.hamcrest.Matchers.contains;
import static org.hamcrest.Matchers.containsInAnyOrder;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.empty;
import static org.hamcrest.Matchers.equalTo;
import static org.hamcrest.Matchers.hasItem;
import static org.hamcrest.Matchers.hasItems;
import static org.hamcrest.Matchers.hasSize;
import static org.hamcrest.Matchers.is;
import static org.hamcrest.Matchers.not;
import static org.hamcrest.Matchers.notNullValue;
import static org.hamcrest.Matchers.nullValue;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.TestInstance.Lifecycle.PER_CLASS;
import static org.olf.dcb.core.model.PatronRequest.Status.CANCELLED;
import static org.olf.dcb.core.model.PatronRequest.Status.CONFIRMED;
import static org.olf.dcb.core.model.PatronRequest.Status.ERROR;
import static org.olf.dcb.core.model.PatronRequest.Status.FINALISED;
import static org.olf.dcb.core.model.PatronRequest.Status.LOANED;
import static org.olf.dcb.core.model.PatronRequest.Status.NO_ITEMS_SELECTABLE_AT_ANY_AGENCY;
import static org.olf.dcb.core.model.PatronRequest.Status.PICKUP_TRANSIT;
import static org.olf.dcb.core.model.PatronRequest.Status.RECEIVED_AT_PICKUP;
import static org.olf.dcb.core.model.PatronRequest.Status.REQUEST_PLACED_AT_SUPPLYING_AGENCY;
import static org.olf.dcb.core.model.PatronRequest.Status.RESOLVED;
import static org.olf.dcb.core.model.PatronRequest.Status.SUBMITTED_TO_DCB;
import static org.olf.dcb.core.model.WorkflowConstants.LOCAL_WORKFLOW;
import static org.olf.dcb.core.model.WorkflowConstants.STANDARD_WORKFLOW;
import static org.olf.dcb.test.PublisherUtils.manyValuesFrom;
import static org.olf.dcb.test.PublisherUtils.singleValueFrom;

import io.micronaut.data.model.Pageable;
import io.micronaut.data.model.Sort;
import io.micronaut.data.r2dbc.operations.R2dbcOperations;
import jakarta.inject.Inject;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.TimeZone;
import java.util.UUID;
import java.util.stream.Collectors;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.olf.dcb.core.api.serde.ClusterSizeStat;
import org.olf.dcb.core.api.serde.CollectionBalanceStat;
import org.olf.dcb.core.api.serde.CollectionOverlapStat;
import org.olf.dcb.core.api.serde.CollectionProfileStat;
import org.olf.dcb.core.api.serde.ConsortialLifelineStat;
import org.olf.dcb.core.api.serde.DemandHeatCell;
import org.olf.dcb.core.api.serde.FailureReasonStat;
import org.olf.dcb.core.api.serde.LentWithHoldsRow;
import org.olf.dcb.core.api.serde.LibraryBreakdownStat;
import org.olf.dcb.core.api.serde.NetFlowStat;
import org.olf.dcb.core.api.serde.PartnerStat;
import org.olf.dcb.core.api.serde.PeerBenchmarkStat;
import org.olf.dcb.core.api.serde.SourceFormatStat;
import org.olf.dcb.core.api.serde.StatusDwellStat;
import org.olf.dcb.core.api.serde.SupplierReliabilityStat;
import org.olf.dcb.core.api.serde.SupplierResponseStat;
import org.olf.dcb.core.api.serde.TimeSeriesPoint;
import org.olf.dcb.core.api.serde.TopClusterStat;
import org.olf.dcb.core.api.serde.TradingPartnerStat;
import org.olf.dcb.core.api.serde.TrendPoint;
import org.olf.dcb.core.api.serde.TurnaroundStat;
import org.olf.dcb.core.clustering.model.ClusterRecord;
import org.olf.dcb.core.model.Announcement;
import org.olf.dcb.core.model.DataAgency;
import org.olf.dcb.core.model.DataHostLms;
import org.olf.dcb.core.model.Library;
import org.olf.dcb.core.model.Location;
import org.olf.dcb.core.model.LocationCreationSource;
import org.olf.dcb.core.model.PatronRequest;
import org.olf.dcb.core.model.PatronRequest.Status;
import org.olf.dcb.core.model.PatronRequestAudit;
import org.olf.dcb.core.model.ScopeLevel;
import org.olf.dcb.core.model.SupplierRequest;
import org.olf.dcb.core.svc.CollectionAnalysisService;
import org.olf.dcb.core.svc.CollectionSnapshot;
import org.olf.dcb.core.svc.LocationService;
import org.olf.dcb.storage.postgres.PostgresAgencyRepository;
import org.olf.dcb.storage.postgres.PostgresPatronRequestRepository;
import org.olf.dcb.test.AgencyFixture;
import org.olf.dcb.test.BibRecordFixture;
import org.olf.dcb.test.ClusterRecordFixture;
import org.olf.dcb.test.DataAccess;
import org.olf.dcb.test.DcbTest;
import org.olf.dcb.test.HostLmsFixture;
import org.olf.dcb.test.LibraryFixture;
import org.olf.dcb.test.LocationFixture;
import org.olf.dcb.test.PatronFixture;
import org.olf.dcb.test.PatronRequestsFixture;
import org.olf.dcb.test.SupplierRequestsFixture;
import reactor.core.publisher.Flux;
import services.k_int.data.querying.QueryService;

/**
 * DCB's own queries and the indexes they rely on: statistics, Insights, collection analysis, filters,
 * announcements, discovered locations and scheduled request checks. One class, so one application
 * context.
 */
@DcbTest
class StorageQueryTests {
	/**
	 * Covers the filter syntax DCB Admin sends to the GraphQL agencies query, which had no
	 * test coverage at all.
	 *
	 * <p>Filtering on an association -- {@code hostLms: <uuid>} -- previously compared the
	 * association path itself against the text, which asks the framework to turn a UUID into a
	 * DataHostLms and fails with "Invalid bean [<uuid>] for type: class ...DataHostLms". The
	 * whole agencies query failed as a result.
	 */
	@Nested
	class AgencyQueryFilterTests {

		@Inject
		private PostgresAgencyRepository agencyRepository;

		@Inject
		private QueryService queryService;

		@Inject
		private AgencyFixture agencyFixture;

		@Inject
		private HostLmsFixture hostLmsFixture;

		@BeforeEach
		void beforeEach() {
			hostLmsFixture.deleteAll();
			agencyFixture.deleteAll();
		}

		@Test
		void shouldFilterAgenciesByHostLmsIdentifier() throws Exception {
			// Arrange
			final var wantedHostLms = hostLmsFixture.createSierraHostLms("wanted-host-lms");
			final var otherHostLms = hostLmsFixture.createSierraHostLms("other-host-lms");

			defineAgency("wanted-agency", wantedHostLms);
			defineAgency("other-agency", otherHostLms);

			// Act
			final var specification = queryService.evaluate(
				"hostLms: " + wantedHostLms.getId(), DataAgency.class);

			final var agencies = manyValuesFrom(
				agencyRepository.findAll(specification, Pageable.from(0, 10)));

			// Assert
			assertThat(agencies, hasSize(1));
			assertThat(agencies.get(0).getContent().stream().map(DataAgency::getCode).toList(),
				contains("wanted-agency"));
		}

		@Test
		void shouldStillFilterAgenciesByAScalarField() throws Exception {
			// Guards against the association handling breaking ordinary field filters.
			final var hostLms = hostLmsFixture.createSierraHostLms("some-host-lms");

			defineAgency("findable-agency", hostLms);
			defineAgency("ignorable-agency", hostLms);

			final var specification = queryService.evaluate("code: findable-agency", DataAgency.class);

			final var agencies = manyValuesFrom(
				agencyRepository.findAll(specification, Pageable.from(0, 10)));

			assertThat(agencies, hasSize(1));
			assertThat(agencies.get(0).getContent().stream().map(DataAgency::getCode).toList(),
				contains("findable-agency"));
		}

		@Test
		void shouldReportAnInvalidIdentifierClearlyRatherThanFailingInsideTheFramework() throws Exception {
			final var specification = queryService.evaluate("hostLms: not-a-uuid", DataAgency.class);

			final var problem = assertThrows(Exception.class,
				() -> manyValuesFrom(agencyRepository.findAll(specification, Pageable.from(0, 10))));

			assertThat(causalChainMessagesOf(problem), containsString("not a valid identifier"));
		}

		/**
		 * The whole chain, not just the root cause: the useful message is the one added on the
		 * way out, and the root cause is only the JDK's "Invalid UUID string".
		 */
		private static String causalChainMessagesOf(Throwable problem) {
			final var messages = new StringBuilder();

			for (Throwable current = problem; current != null && current != current.getCause();
					current = current.getCause()) {

				messages.append(current.getMessage()).append('\n');
			}

			return messages.toString();
		}

		private void defineAgency(String code, org.olf.dcb.core.model.DataHostLms hostLms) {
			agencyFixture.defineAgency(DataAgency.builder()
				.id(randomUUID())
				.code(code)
				.name(code)
				.hostLms(hostLms)
				.build());
		}
	}

	/**
	 * Guards V9_0_005__analytics_indexes.sql. Nothing else would notice if it stopped applying -
	 * indexes only affect speed, so every other test would still pass while Insights went back to
	 * sequentially scanning the two largest tables in the system.
	 */
	@Nested
	class AnalyticsIndexTests {

		@Test
		void shouldHaveExactlyOneIndexOnAuditDate() {
			// IF NOT EXISTS matches on NAME, not definition, so a differently-named copy would be
			// built and maintained alongside this one at ~850 MB apiece on a 40M-row table. The
			// Audit Explorer migration wanted its own; this fails if one ever appears.
			assertThat(query("""
				SELECT indexname FROM pg_indexes
				WHERE tablename = 'patron_request_audit'
				  AND indexdef LIKE '%%(audit_date)'
				"""), contains("pra_audit_date_idx"));
		}

		@Test
		void shouldHaveAppliedTheAuditIndexes() {
			assertThat(indexNamesOn("patron_request_audit"), hasItems(
				"pra_audit_date_idx",
				"pra_to_status_idx"));
		}

		@Test
		void shouldHaveAppliedTheRequestStatisticsIndexes() {
			assertThat(indexNamesOn("patron_request"), hasItems(
				"pr_stats_borrower_idx",
				"pr_stats_cluster_idx",
				"pr_stats_pickup_idx",
				"pr_stats_supplier_idx"));
		}

		@Inject
		private R2dbcOperations r2dbcOperations;

		private List<String> indexNamesOn(String table) {
			return query("SELECT indexname FROM pg_indexes WHERE tablename = '%s' ORDER BY 1"
				.formatted(table));
		}

		private List<String> query(String sql) {
			return Flux.from(r2dbcOperations.withConnection(connection ->
					Flux.from(connection.createStatement(sql).execute())
						.flatMap(result -> result.map((row, metadata) -> String.valueOf(row.get(0))))))
				.collectList()
				.block(Duration.ofMinutes(2));
		}
	}

	@TestInstance(PER_CLASS)
	@Nested
	class AnnouncementRepositoryTests {
		private static final Instant NOW = Instant.parse("2026-10-30T12:00:00Z");

		@Inject
		private AnnouncementRepository announcements;

		private final DataAccess dataAccess = new DataAccess();

		@BeforeEach
		void beforeEach() {
			clearAnnouncements();
		}

		@AfterAll
		void afterAll() {
			clearAnnouncements();
		}

		@Test
		void anAdministratorSeesNothingForAScopeWithNoAnnouncements() {
			assertThat(manyValuesFrom(announcements.findForAdministration(ScopeLevel.LIBRARY.name(), randomUUID())),
				empty());
		}

		@Test
		void anAdministratorSeesEveryAnnouncementForTheScopeNewestFirst() {
			final var library = randomUUID();
			save(library, "older", NOW.minus(Duration.ofDays(2)));
			save(library, "newer", NOW.minus(Duration.ofDays(1)));
			save(randomUUID(), "another library's", NOW);

			final var listed = manyValuesFrom(announcements.findForAdministration(ScopeLevel.LIBRARY.name(), library));

			assertThat(listed.stream().map(Announcement::getHeadline).toList(), contains("newer", "older"));
		}

		private void save(UUID scopeId, String headline, Instant startsAt) {
			singleValueFrom(announcements.save(Announcement.builder()
				.id(randomUUID())
				.scopeType(ScopeLevel.LIBRARY)
				.scopeId(scopeId)
				.headline(headline)
				.body("Body of " + headline)
				.urgent(false)
				.dismissible(true)
				.startsAt(startsAt)
				.expiresAt(NOW.plus(Duration.ofDays(30)))
				.build()));
		}

		private void clearAnnouncements() {
			dataAccess.deleteAll(announcements.queryAll(), a -> announcements.delete(a.getId()));
		}
	}

	@Nested
	class CollectionAnalysisQueriesTests {
		@Inject
		private BibRecordFixture bibRecordFixture;

		@Inject
		private ClusterRecordFixture clusterRecordFixture;

		@Inject
		private HostLmsFixture hostLmsFixture;

		@Inject
		private BibRepository bibRepository;

		@Inject
		private CollectionAnalysisService collectionAnalysisService;

		private DataHostLms libA;
		private DataHostLms libB;
		private DataHostLms libC;

		@BeforeEach
		void beforeEach() {
			clusterRecordFixture.deleteAll();
			hostLmsFixture.deleteAll();

			// The collection analysis queries report host LMS code. HostLmsFixture names every host
			// LMS "Test Host LMS", so asserting on name could never distinguish these three - but
			// code is the right thing to report anyway, so the queries changed rather than the
			// fixture.
			libA = hostLmsFixture.createDummyHostLms("LIB_A");
			libB = hostLmsFixture.createDummyHostLms("LIB_B");
			libC = hostLmsFixture.createDummyHostLms("LIB_C");
		}

		private ClusterRecord cluster() {
			return clusterRecordFixture.createClusterRecord(UUID.randomUUID(), UUID.randomUUID());
		}

		private ClusterRecord deletedCluster() {
			return clusterRecordFixture.createClusterRecord(
				ClusterRecord.builder()
					.id(UUID.randomUUID())
					.title("Withdrawn")
					.selectedBib(UUID.randomUUID())
					.isDeleted(true)
					.build());
		}

		// Ingest leaves is_deleted null on every live cluster; the fixture's cluster() sets false.
		private ClusterRecord ingestedCluster() {
			return clusterRecordFixture.createClusterRecord(
				ClusterRecord.builder()
					.id(UUID.randomUUID())
					.title("Ingested")
					.selectedBib(UUID.randomUUID())
					.build());
		}

		private void bib(DataHostLms source, ClusterRecord cluster) {
			bibRecordFixture.createBibRecord(UUID.randomUUID(), source.getId(),
				"src-" + UUID.randomUUID(), cluster);
		}

		private void bibWithoutDerivedType(DataHostLms source, ClusterRecord cluster) {
			bibRecordFixture.createBibRecord(UUID.randomUUID(), source.getId(),
				"src-" + UUID.randomUUID(), cluster, null);
		}

		private CollectionSnapshot snapshot() {
			return CollectionSnapshot.from(manyValuesFrom(bibRepository.getCollectionSnapshot()));
		}

		private CollectionProfileStat profileFor(List<CollectionProfileStat> all, DataHostLms lms) {
			return all.stream()
				.filter(stat -> stat.sourceSystemId().equals(lms.getId()))
				.findFirst()
				.orElseThrow(() -> new AssertionError("No profile for " + lms.getCode()));
		}

		private SourceFormatStat formatFor(List<SourceFormatStat> all, DataHostLms lms) {
			return all.stream()
				.filter(stat -> stat.sourceSystemId().equals(lms.getId()))
				.findFirst()
				.orElseThrow(() -> new AssertionError("No format profile for " + lms.getCode()));
		}

		@Test
		void uniqueHoldingsAreClustersNoOtherSourceContributesTo() {
			// Held by A only - a genuine unique holding.
			final var soloCluster = cluster();
			bib(libA, soloCluster);

			// Held by A and B - unique to neither.
			final var sharedCluster = cluster();
			bib(libA, sharedCluster);
			bib(libB, sharedCluster);

			// Held by B only.
			final var bOnlyCluster = cluster();
			bib(libB, bOnlyCluster);

			final var profiles = snapshot().profile();

			final var aProfile = profileFor(profiles, libA);
			assertThat(aProfile.clusterCount(), equalTo(2L));
			assertThat(aProfile.uniqueTitleCount(), equalTo(1L));

			final var bProfile = profileFor(profiles, libB);
			assertThat(bProfile.clusterCount(), equalTo(2L));
			assertThat(bProfile.uniqueTitleCount(), equalTo(1L));

			// C ingested nothing, so it must not appear at all rather than appear as a zero.
			assertThat(profiles, hasSize(2));
		}

		@Test
		void multipleBibsFromOneSourceInAClusterCountAsOneWork() {
			// The duplicate-bib case: without DISTINCT on (cluster, source) this reads as two works,
			// and the cluster looks multiply-held so the unique count silently drops to zero.
			final var singleCluster = cluster();
			bib(libA, singleCluster);
			bib(libA, singleCluster);
			bib(libA, singleCluster);

			final var profiles = snapshot().profile();

			final var aProfile = profileFor(profiles, libA);
			assertThat(aProfile.clusterCount(), equalTo(1L));
			assertThat(aProfile.uniqueTitleCount(), equalTo(1L));
		}

		@Test
		void deletedClustersAreExcludedFromTheProfile() {
			final var liveCluster = cluster();
			bib(libA, liveCluster);

			bib(libA, deletedCluster());

			final var profiles = snapshot().profile();

			assertThat(profileFor(profiles, libA).clusterCount(), equalTo(1L));
		}

		@Test
		void clustersWhoseDeletedFlagWasNeverSetAreLive() {
			final var ingested = ingestedCluster();
			bib(libA, ingested);
			bib(libB, ingested);

			bib(libA, deletedCluster());

			final var snapshot = snapshot();
			assertThat(snapshot.totals().distinctTitles(), equalTo(1L));
			assertThat(profileFor(snapshot.profile(), libA).clusterCount(), equalTo(1L));
			assertThat(formatFor(snapshot.formats(), libA).titleCount(), equalTo(1L));

			final var overlaps = manyValuesFrom(
				bibRepository.getCollectionOverlapForLibrary("LIB_A"));
			assertThat(overlaps, hasSize(1));
			assertThat(overlaps.get(0).sharedTitleCount(), equalTo(1L));
		}

		@Test
		void overlapReportsOneRowPerPeerHoldingTheCallersWorks() {
			// One work held by all three.
			final var everyone = cluster();
			bib(libA, everyone);
			bib(libB, everyone);
			bib(libC, everyone);

			// A second work held by A and B only, so B should show 2 shared works and C only 1.
			final var aAndB = cluster();
			bib(libA, aAndB);
			bib(libB, aAndB);

			final var overlaps = manyValuesFrom(
				bibRepository.getCollectionOverlapForLibrary("LIB_A"));

			// One row per peer, never a matrix: B and C, and B first because it shares more.
			assertThat(overlaps, hasSize(2));
			assertThat(overlaps.get(0).rightSystemCode(), equalTo("LIB_B"));
			assertThat(overlaps.get(0).sharedTitleCount(), equalTo(2L));
			assertThat(overlaps.get(1).rightSystemCode(), equalTo("LIB_C"));
			assertThat(overlaps.get(1).sharedTitleCount(), equalTo(1L));

			// The caller is always the left side, and never paired with itself - the B/C pair that
			// the full matrix emitted is not this caller's business and doubles the work.
			assertThat(overlaps.stream().map(CollectionOverlapStat::leftSystemCode).distinct().toList(),
				contains("LIB_A"));
		}

		@Test
		void overlapCoversEveryLibraryAMultiLibraryCallerAdministers() {
			// The comma-separated shape every scoped query uses. Somebody running a shared Koha for
			// two of its tenants must see both, each against its own peers.
			final var shared = cluster();
			bib(libA, shared);
			bib(libB, shared);
			bib(libC, shared);

			final var overlaps = manyValuesFrom(
				bibRepository.getCollectionOverlapForLibrary("LIB_A,LIB_B"));

			// A->B, A->C, B->A, B->C. Still no self-pairing.
			assertThat(overlaps, hasSize(4));
			assertThat(overlaps.stream().map(CollectionOverlapStat::leftSystemCode).distinct().sorted().toList(),
				contains("LIB_A", "LIB_B"));
			assertThat(overlaps.stream()
				.noneMatch(o -> o.leftSystemCode().equals(o.rightSystemCode())), equalTo(true));
		}

		@Test
		void clusterSizeDistributionCountsHoldersPerWork() {
			final var singlyHeld = cluster();
			bib(libA, singlyHeld);

			final var alsoSinglyHeld = cluster();
			bib(libB, alsoSinglyHeld);

			final var doublyHeld = cluster();
			bib(libA, doublyHeld);
			bib(libB, doublyHeld);

			final var distribution = snapshot().clusterSizes();

			assertThat(distribution, hasSize(2));

			final ClusterSizeStat ones = distribution.get(0);
			assertThat(ones.holderCount(), equalTo(1));
			assertThat(ones.clusterCount(), equalTo(2L));

			final ClusterSizeStat twos = distribution.get(1);
			assertThat(twos.holderCount(), equalTo(2));
			assertThat(twos.clusterCount(), equalTo(1L));
		}

		@Test
		void formatProfileCountsWorksNotRecords() {
			// A catalogues the same work three times and also holds a second work; B holds the first
			// work once. Counting bib_record rows reads A as four Books, which is the number that
			// would not reconcile against its cluster count of two.
			final var shared = cluster();
			bib(libA, shared);
			bib(libA, shared);
			bib(libA, shared);
			bib(libB, shared);

			final var aOnly = cluster();
			bib(libA, aOnly);

			final var formats = snapshot().formats();

			assertThat(formats, hasSize(2));
			assertThat(formatFor(formats, libA).titleCount(), equalTo(2L));
			assertThat(formatFor(formats, libB).titleCount(), equalTo(1L));

			// Same number the collection profile reports, which is the whole point of the change.
			final var profiles = snapshot().profile();
			assertThat(profileFor(profiles, libA).clusterCount(), equalTo(2L));
		}

		@Test
		void formatProfileExcludesDeletedClusters() {
			final var liveCluster = cluster();
			bib(libA, liveCluster);

			final var deletedCluster = deletedCluster();
			bib(libA, deletedCluster);

			final var formats = snapshot().formats();

			assertThat(formatFor(formats, libA).titleCount(), equalTo(1L));
		}

		@Test
		void formatProfileReportsWorksWithNoDerivedTypeRatherThanDroppingThem() {
			// derived_type is varchar(32) with no NOT NULL, so an ingest that could not derive one
			// leaves it null. Dropping those rows would make the format mix disagree with the
			// collection profile; a non-null record component would fail to deserialise them.
			final var typed = cluster();
			bib(libA, typed);

			final var untyped = cluster();
			bibWithoutDerivedType(libA, untyped);

			final var formats = snapshot().formats();

			assertThat(formats, hasSize(2));
			assertThat(formats.stream().map(SourceFormatStat::derivedType).toList(),
				containsInAnyOrder("Book", null));
		}

		@Test
		void collectionTotalsCountEachWorkOnceHoweverManySourcesHoldIt() {
			// Held by all three. Summing the per-source cluster_count would report this work three
			// times - that sum is holdings, and conflating the two is the mistake this query exists
			// to make impossible.
			final var everyone = cluster();
			bib(libA, everyone);
			bib(libB, everyone);
			bib(libC, everyone);

			// A second work held by A alone, catalogued twice.
			final var aOnly = cluster();
			bib(libA, aOnly);
			bib(libA, aOnly);

			final var totals = snapshot().totals();

			assertThat(totals.distinctTitles(), equalTo(2L));
			assertThat(totals.singlyHeldTitles(), equalTo(1L));
			// (everyone x 3 sources) + (aOnly x 1 source) - the duplicate bib collapses.
			assertThat(totals.holdings(), equalTo(4L));
			assertThat(totals.contributingSources(), equalTo(3L));
		}

		@Test
		void collectionTotalsIgnoreDeletedClustersAndUnclusteredBibs() {
			final var live = cluster();
			bib(libA, live);

			bib(libA, deletedCluster());

			final var totals = snapshot().totals();

			assertThat(totals.distinctTitles(), equalTo(1L));
			assertThat(totals.holdings(), equalTo(1L));
		}

		@Test
		void overlapIgnoresWorksInDeletedClusters() {
			final var live = cluster();
			bib(libA, live);
			bib(libB, live);

			final var withdrawn = deletedCluster();
			bib(libA, withdrawn);
			bib(libC, withdrawn);

			final var overlaps = manyValuesFrom(
				bibRepository.getCollectionOverlapForLibrary("LIB_A"));

			assertThat(overlaps, hasSize(1));
			assertThat(overlaps.get(0).rightSystemCode(), equalTo("LIB_B"));
		}

		@Test
		void theServiceAnswersThroughItsBoundedTransaction() {
			// The wired path: set_config for the statement timeout, then the snapshot, on one
			// connection. A mocked repository cannot show that the two statements run together.
			final var shared = cluster();
			bib(libA, shared);
			bib(libB, shared);

			assertThat(collectionAnalysisService.totals().block(), equalTo(snapshot().totals()));
		}

		@Test
		void overlapIsEmptyWhenNoWorkIsSharedButProfilesStillReport() {
			final var aOnly = cluster();
			bib(libA, aOnly);

			final var bOnly = cluster();
			bib(libB, bOnly);

			assertThat(manyValuesFrom(bibRepository.getCollectionOverlapForLibrary("LIB_A")),
				hasSize(0));

			final var profiles = snapshot().profile();
			assertThat(profileFor(profiles, libA).uniqueTitleCount(), equalTo(1L));
			assertThat(profileFor(profiles, libB).uniqueTitleCount(), equalTo(1L));
		}
	}

	/**
	 * Two libraries on one shared system, each borrowing from and lending to another system. With
	 * agencies named, a library's figures are its own: its patrons' requests on the borrowing side,
	 * the requests it supplied on the lending side. Without, the system's as before.
	 */
	@Nested
	class InsightsPerAgencyQueriesTests {
		@Inject
		private PatronRequestRepository requests;
		@Inject
		private PatronRequestsFixture patronRequestsFixture;
		@Inject
		private PatronFixture patronFixture;
		@Inject
		private AgencyFixture agencyFixture;
		@Inject
		private HostLmsFixture hostLmsFixture;

		@BeforeEach
		void beforeEach() {
			clearAll();

			final var shared = hostLmsFixture.createDummyHostLms("SHARED");
			final var other = hostLmsFixture.createDummyHostLms("OTHER");
			final var pine = agencyFixture.defineAgency("PINE", "Pine", shared);
			final var oak = agencyFixture.defineAgency("OAK", "Oak", shared);
			agencyFixture.defineAgency("ELM", "Elm", other);

			borrowedBy(shared, pine, "pine-patron", 2);
			borrowedBy(shared, oak, "oak-patron", 1);
			suppliedBy("PINE", 1);
			suppliedBy("OAK", 3);
		}

		@AfterEach
		void afterEach() {
			clearAll();
		}

		private void clearAll() {
			patronRequestsFixture.deleteAll();
			patronFixture.deleteAllPatrons();
			agencyFixture.deleteAll();
			hostLmsFixture.deleteAll();
		}

		private void borrowedBy(DataHostLms system, DataAgency library, String patronId, int count) {
			final var patron = patronFixture.savePatron(library.getCode());
			final var identity = patronFixture.saveIdentityAndReturn(patron, system, patronId, true, "ADULT",
				library.getCode(), library);

			for (int index = 0; index < count; index++) {
				patronRequestsFixture.savePatronRequest(PatronRequest.builder()
					.id(UUID.randomUUID())
					.status(LOANED)
					.activeWorkflow(STANDARD_WORKFLOW)
					.patronHostlmsCode(system.getCode())
					.requestingIdentity(identity)
					.localItemHostlmsCode("OTHER")
					.localItemAgencyCode("ELM")
					.build());
			}
		}

		private void suppliedBy(String library, int count) {
			for (int index = 0; index < count; index++) {
				patronRequestsFixture.savePatronRequest(PatronRequest.builder()
					.id(UUID.randomUUID())
					.status(LOANED)
					.activeWorkflow(STANDARD_WORKFLOW)
					.patronHostlmsCode("OTHER")
					.localItemHostlmsCode("SHARED")
					.localItemAgencyCode(library)
					.build());
			}
		}

		@Test
		void eachLibrarysBorrowingIsItsPatronsOwnAndTheSystemIsTheirSum() {
			assertThat(singleValueFrom(requests.countBorrowedForLibrary("SHARED", null, null, null)), equalTo(3L));
			assertThat(singleValueFrom(requests.countBorrowedForLibrary("SHARED", "PINE", null, null)), equalTo(2L));
			assertThat(singleValueFrom(requests.countBorrowedForLibrary("SHARED", "OAK", null, null)), equalTo(1L));
			assertThat(singleValueFrom(requests.countBorrowedForLibrary("SHARED", "PINE,OAK", null, null)), equalTo(3L));
		}

		@Test
		void eachLibrarysLendingIsWhatItSupplied() {
			assertThat(singleValueFrom(requests.countSuppliedForLibrary("SHARED", null, null, null)), equalTo(4L));
			assertThat(singleValueFrom(requests.countSuppliedForLibrary("SHARED", "PINE", null, null)), equalTo(1L));
			assertThat(singleValueFrom(requests.countSuppliedForLibrary("SHARED", "OAK", null, null)), equalTo(3L));
		}

		@Test
		void theDemandHeatmapCountsOneLibrarysPatrons() {
			final var cells = manyValuesFrom(requests.findDemandHeatmap("SHARED", "OAK", null, null));

			assertThat(cells.stream().mapToLong(cell -> cell.requestCount()).sum(), equalTo(1L));
		}

		@Test
		void netFlowNarrowsBothArmsToTheLibrary() {
			final var rows = manyValuesFrom(requests.findNetFlow("SHARED", "PINE", null, null));

			assertThat(rows.stream().map(NetFlowStat::libraryCode).toList(), containsInAnyOrder("SHARED"));
			assertThat(rows.get(0).borrowedCount(), equalTo(2L));
			assertThat(rows.get(0).suppliedCount(), equalTo(1L));
		}

		@Test
		void fillRateIsThePatronsLibrarysOwn() {
			final var oak = singleValueFrom(requests.getBorrowerFulfillmentStats("SHARED", "OAK", null, null));

			assertThat(oak.successfulCount() + oak.failedCount(), equalTo(1L));
		}
	}

	@Nested
	class LentWithHoldsWaitingTests {
		@Inject
		private PatronRequestRepository patronRequestRepository;
		@Inject
		private PatronRequestsFixture patronRequestsFixture;
		@Inject
		private SupplierRequestsFixture supplierRequestsFixture;

		@BeforeEach
		void beforeEach() {
			patronRequestsFixture.deleteAll();
		}

		@Test
		void shouldListOnlyTheLendersLoansWithHoldsWaitingMostHoldsFirst() {
			final var oneHold = lent(LOANED, "WESTBROOK", 1);
			final var threeHolds = lent(LOANED, "WESTBROOK", 3);
			lent(LOANED, "WESTBROOK", 0);
			lent(CONFIRMED, "WESTBROOK", 2);
			lent(LOANED, "NORTHFIELD", 5);

			final var page = singleValueFrom(patronRequestRepository.findLentWithHoldsWaiting("WESTBROOK", Pageable.from(0, 100)));

			assertThat(page.getContent().stream().map(LentWithHoldsRow::id).toList(), contains(threeHolds.getId(), oneHold.getId()));
			assertThat(page.getTotalSize(), is(2L));
			assertThat(page.getContent().getFirst().holdCount(), is(3));
		}

		@Test
		void shouldPage() {
			for (int i = 0; i < 3; i++) {
				lent(LOANED, "WESTBROOK", 1);
			}

			final var page = singleValueFrom(patronRequestRepository.findLentWithHoldsWaiting(null, Pageable.from(1, 2)));

			assertThat(page.getContent().size(), is(1));
			assertThat(page.getTotalSize(), is(3L));
		}

		private PatronRequest lent(PatronRequest.Status status, String lender, int holdCount) {
			final var patronRequest = PatronRequest.builder().id(randomUUID()).status(status).build();
			patronRequestsFixture.savePatronRequest(patronRequest);

			supplierRequestsFixture.saveSupplierRequest(SupplierRequest.builder()
				.id(randomUUID())
				.patronRequest(patronRequest)
				.localItemId("item-" + randomUUID())
				.localBibId("bib")
				.hostLmsCode("LENDER-LMS")
				.localAgency(lender)
				.localHoldCount(holdCount)
				.isActive(true)
				.build());

			return patronRequest;
		}
	}

	@Nested
	class LocationDiscoveryPersistenceTests {
		@Inject
		private LocationService locationService;

		@Inject
		private LocationRepository locationRepository;

		@Inject
		private HostLmsFixture hostLmsFixture;

		@Inject
		private LocationFixture locationFixture;

		@BeforeEach
		void beforeEach() {
			locationFixture.deleteAll();
		}

		@Test
		void availabilityDiscoveredLocationRetainsItsProvenance() {
			final var host = hostLmsFixture.createKohaHostLms(
				"location-discovery-provenance", "https://koha.example");

			final var created = singleValueFrom(locationService.memoize(
				Location.builder().code("BRANCH-NORTH").name("North Branch").build(),
				null,
				host));

			assertThat(created, is(notNullValue()));
			assertThat(created.getCreationSource(), is(LocationCreationSource.AVAILABILITY_DISCOVERY));

			final var persisted = singleValueFrom(
				locationRepository.findOneByHostSystemAndCode(host, "BRANCH-NORTH"));

			assertThat(persisted, is(notNullValue()));
			assertThat(persisted.getCreationSource(), is(LocationCreationSource.AVAILABILITY_DISCOVERY));
		}
	}

	/**
	 * The filter syntax a drill-down link sends to the patron requests query.
	 *
	 * <p>Insights panels link into the request grid with a composed filter, and the frontend
	 * cannot tell a filter the parser rejects from one that legitimately matches nothing - both
	 * arrive as an empty grid. Every field a panel composes on is therefore asserted here
	 * rather than assumed, and the one that needed the fix is {@code bibClusterId}: a plain
	 * {@code UUID} column, compared by {@link services.k_int.data.querying.lucene
	 * .LuceneFieldQueryNodeBuilder} against the query's TEXT. Nothing converts it, so the
	 * comparison is UUID against String.
	 */
	@Nested
	class PatronRequestQueryFilterTests {

		@Inject
		private PostgresPatronRequestRepository patronRequestRepository;

		@Inject
		private QueryService queryService;

		@Inject
		private PatronRequestsFixture patronRequestsFixture;

		@BeforeEach
		void beforeEach() {
			patronRequestsFixture.deleteAll();
		}

		@Test
		void shouldFilterByBibClusterIdentifier() throws Exception {
			// Arrange
			final var wantedCluster = randomUUID();

			define(wantedCluster, "wanted", PatronRequest.Status.SUBMITTED_TO_DCB);
			define(randomUUID(), "other", PatronRequest.Status.SUBMITTED_TO_DCB);

			// Act
			final var found = evaluate("bibClusterId: " + wantedCluster);

			// Assert
			assertThat(found, contains("wanted"));
		}

		@Test
		void shouldFilterByStatus() throws Exception {
			define(randomUUID(), "errored", PatronRequest.Status.ERROR);
			define(randomUUID(), "fine", PatronRequest.Status.SUBMITTED_TO_DCB);

			assertThat(evaluate("status: \"ERROR\""), contains("errored"));
		}

		@Test
		void shouldFilterByPatronHostLmsCode() throws Exception {
			define(randomUUID(), "wanted", PatronRequest.Status.SUBMITTED_TO_DCB, "wanted-lms");
			define(randomUUID(), "other", PatronRequest.Status.SUBMITTED_TO_DCB, "other-lms");

			assertThat(evaluate("patronHostlmsCode: \"wanted-lms\""), contains("wanted"));
		}

		/**
		 * The composition a drill-down actually sends: the tab's own preset, ANDed with the
		 * panel's filter. A parser that accepts each half separately can still reject the pair.
		 */
		@Test
		void shouldFilterByAPresetComposedWithAPanelFilter() throws Exception {
			final var wantedCluster = randomUUID();

			define(wantedCluster, "wanted", PatronRequest.Status.ERROR);
			define(wantedCluster, "wrong-status", PatronRequest.Status.SUBMITTED_TO_DCB);
			define(randomUUID(), "wrong-cluster", PatronRequest.Status.ERROR);

			final var found = evaluate(
				"status: \"ERROR\" AND (bibClusterId: %s)".formatted(wantedCluster));

			assertThat(found, hasSize(1));
			assertThat(found, contains("wanted"));
		}

		private void define(UUID clusterId, String description, PatronRequest.Status status) {
			define(clusterId, description, status, "a-host-lms");
		}

		private void define(UUID clusterId, String description, PatronRequest.Status status,
			String patronHostLmsCode) {

			patronRequestsFixture.savePatronRequest(PatronRequest.builder()
				.id(randomUUID())
				.bibClusterId(clusterId)
				.description(description)
				.status(status)
				.patronHostlmsCode(patronHostLmsCode)
				.build());
		}

		private java.util.List<String> evaluate(String query) throws Exception {
			final var specification = queryService.evaluate(query, PatronRequest.class);

			final var page = manyValuesFrom(
				patronRequestRepository.findAll(specification, Pageable.from(0, 100)));

			return page.get(0).getContent().stream()
				.map(PatronRequest::getDescription)
				.toList();
		}
	}

	@Nested
	class PatronRequestRepositoryTests {
		@Inject
		private PatronRequestRepository patronRequestRepository;

		@Inject
		private PatronFixture patronFixture;

		@Inject
		private PatronRequestsFixture patronRequestsFixture;

		@BeforeEach
		void beforeEach() {
			patronFixture.deleteAllPatrons();
		}

		@Test
		void scheduledChecksOnlySelectRequestsWithDueNextScheduledPoll() {
			final var patron = patronFixture.savePatron("home-library");
			final var dueRequest = patronRequestsFixture.savePatronRequest(
				PatronRequest.builder()
					.id(randomUUID())
					.patron(patron)
					.status(REQUEST_PLACED_AT_SUPPLYING_AGENCY)
					.nextScheduledPoll(Instant.now().minusSeconds(60))
					.build());

			patronRequestsFixture.savePatronRequest(
				PatronRequest.builder()
					.id(randomUUID())
					.patron(patron)
					.status(REQUEST_PLACED_AT_SUPPLYING_AGENCY)
					.nextScheduledPoll(null)
					.build());

			final var scheduledRequestIds = manyValuesFrom(
				patronRequestRepository.findScheduledChecks())
					.stream()
					.map(PatronRequestRepository.ScheduledTrackingRecord::id)
					.toList();

			assertThat(scheduledRequestIds, contains(dueRequest.getId()));
		}

		@Test
		void scheduledChecksSkipParkedRequestsAndSelectResumedOnes() {
			// Clearing is_too_long is what brings a request back into automatic tracking; this is the query
			// that decides it.
			final var patron = patronFixture.savePatron("home-library");

			patronRequestsFixture.savePatronRequest(
				PatronRequest.builder()
					.id(randomUUID())
					.patron(patron)
					.status(REQUEST_PLACED_AT_SUPPLYING_AGENCY)
					.nextScheduledPoll(Instant.now().minusSeconds(60))
					.isTooLong(true)
					.build());

			final var resumedRequest = patronRequestsFixture.savePatronRequest(
				PatronRequest.builder()
					.id(randomUUID())
					.patron(patron)
					.status(REQUEST_PLACED_AT_SUPPLYING_AGENCY)
					.nextScheduledPoll(Instant.now().minusSeconds(60))
					.isTooLong(false)
					.trackingResumedAt(Instant.now())
					.build());

			final var scheduledRequestIds = manyValuesFrom(
				patronRequestRepository.findScheduledChecks())
					.stream()
					.map(PatronRequestRepository.ScheduledTrackingRecord::id)
					.toList();

			assertThat(scheduledRequestIds, contains(resumedRequest.getId()));
		}

		@Test
		void persistsRequestOutcomeIndependentlyFromStatus() {
			final var patron = patronFixture.savePatron("home-library");
			final var request = patronRequestsFixture.savePatronRequest(
				PatronRequest.builder()
					.id(randomUUID())
					.patron(patron)
					.status(PatronRequest.Status.FINALISED)
					.outcome(PatronRequest.Outcome.NOT_SUPPLIED)
					.build());

			final var reloaded = singleValueFrom(patronRequestRepository.findById(request.getId()));

			assertThat(reloaded.getStatus(), is(PatronRequest.Status.FINALISED));
			assertThat(reloaded.getOutcome(), is(PatronRequest.Outcome.NOT_SUPPLIED));
		}
	}

	@Nested
	class StatsQueriesTests {
		@Inject
		private PatronRequestsFixture patronRequestsFixture;

		@Inject
		private PatronRequestRepository patronRequestRepository;

		@Inject
		private PatronRequestAuditRepository patronRequestAuditRepository;

		@Inject
		private R2dbcOperations r2dbcOperations;

		@Inject
		private LibraryFixture libraryFixture;

		@Inject
		private AgencyFixture agencyFixture;

		@Inject
		private HostLmsFixture hostLmsFixture;

		@Inject
		private ClusterRecordFixture clusterRecordFixture;

		@Inject
		private BibRecordFixture bibRecordFixture;

		@BeforeEach
		void beforeEach() {
			clearAll();
		}

		/**
		 * Also AFTER each: this class is the only one here that writes cluster_record and
		 * bib_record, and a row left behind is read by whichever class runs next against the
		 * shared container. @BeforeEach protects a class from itself only.
		 */
		@AfterEach
		void afterEach() {
			clearAll();
		}

		private void clearAll() {
			patronRequestsFixture.deleteAll();
			clusterRecordFixture.deleteAll();
			libraryFixture.deleteAll();
			agencyFixture.deleteAll();
			hostLmsFixture.deleteAll();
		}

		/** What InsightsController applies when the caller names no sort. */
		private static final Sort RANKED_BY_TOTAL = Sort.of(Sort.Order.desc("total_count"));

		private List<TradingPartnerStat> tradingPartners(String libraryCode, Sort sort) {
			return singleValueFrom(patronRequestRepository.findTopTradingPartners(
				libraryCode, null, null, null, Pageable.from(0, 25, sort))).getContent();
		}

		/**
		 * A Host LMS onboarded as a named library, which is what the name resolution walks:
		 * host_lms.code -> agency.host_lms_id -> library.agency_code -> library.full_name.
		 */
		private void onboard(String hostLmsCode, String agencyCode, String fullName) {
			final var hostLms = hostLmsFixture.createDummyHostLms(hostLmsCode);

			agencyFixture.defineAgency(agencyCode, agencyCode, hostLms);

			libraryFixture.saveLibrary(Library.builder()
				.id(UUID.randomUUID())
				.agencyCode(agencyCode)
				.fullName(fullName)
				.shortName(fullName)
				.abbreviatedName(fullName)
				.build());
		}

		// --- helpers -------------------------------------------------------------

		private PatronRequest saveRequest(Status status, String borrower, String supplier,
				Status previousStatus, String workflow) {
			return patronRequestsFixture.savePatronRequest(PatronRequest.builder()
				.id(UUID.randomUUID())
				.status(status)
				.patronHostlmsCode(borrower)
				.localItemHostlmsCode(supplier)
				.previousStatus(previousStatus)
				.activeWorkflow(workflow)
				.build());
		}

		/**
		 * audit_date is {@code @DateCreated}, so the builder value is overwritten with "now" on
		 * insert - this helper used to accept an auditDate and silently ignore it, which is why the
		 * flow time-series could only ever be asserted over an unbounded window. Setting it back
		 * with an UPDATE is the only way to place an audit at a chosen instant.
		 */
		/** Companion to {@link #saveAudit}: date_created is @DateCreated and equally unwritable. */
		private void setDateCreated(PatronRequest pr, Instant dateCreated) {
			singleValueFrom(r2dbcOperations.withConnection(connection ->
				Flux.from(connection.createStatement(
						"UPDATE patron_request SET date_created = $1 WHERE id = $2")
					.bind("$1", LocalDateTime.ofInstant(dateCreated, ZoneOffset.UTC))
					.bind("$2", pr.getId())
					.execute())
				.flatMap(result -> result.getRowsUpdated())));
		}

		private void saveAudit(PatronRequest pr, Status toStatus, Instant auditDate) {
			final var id = UUID.randomUUID();

			singleValueFrom(patronRequestAuditRepository.save(PatronRequestAudit.builder()
				.id(id)
				.patronRequest(pr)
				.toStatus(toStatus)
				.build()));

			singleValueFrom(r2dbcOperations.withConnection(connection ->
				Flux.from(connection.createStatement(
						"UPDATE patron_request_audit SET audit_date = $1 WHERE id = $2")
					.bind("$1", LocalDateTime.ofInstant(auditDate, ZoneOffset.UTC))
					.bind("$2", id)
					.execute())
				.flatMap(result -> result.getRowsUpdated())));
		}

		/** saveAudit with a from_status, which the dwell measures read through LAG. */
		private void saveAudit(PatronRequest pr, Status fromStatus, Status toStatus,
			Instant auditDate) {

			final var id = UUID.randomUUID();

			singleValueFrom(patronRequestAuditRepository.save(PatronRequestAudit.builder()
				.id(id)
				.patronRequest(pr)
				.fromStatus(fromStatus)
				.toStatus(toStatus)
				.build()));

			singleValueFrom(r2dbcOperations.withConnection(connection ->
				Flux.from(connection.createStatement(
						"UPDATE patron_request_audit SET audit_date = $1 WHERE id = $2")
					.bind("$1", LocalDateTime.ofInstant(auditDate, ZoneOffset.UTC))
					.bind("$2", id)
					.execute())
				.flatMap(result -> result.getRowsUpdated())));
		}

		/** A cluster with one member's bib record contributing to it. */
		private UUID clusterHeldBy(String... hostLmsCodes) {
			final var clusterId = UUID.randomUUID();
			final var cluster = clusterRecordFixture.createClusterRecord(clusterId, null);

			for (final var code : hostLmsCodes) {
				bibRecordFixture.createBibRecord(UUID.randomUUID(),
					hostLmsFixture.findByCode(code).getId(), "src-" + code + "-" + clusterId,
					cluster);
			}

			return clusterId;
		}

		private PatronRequest saveSupply(String borrower, String supplier, UUID clusterId) {
			return patronRequestsFixture.savePatronRequest(PatronRequest.builder()
				.id(UUID.randomUUID())
				.status(LOANED)
				.patronHostlmsCode(borrower)
				.localItemHostlmsCode(supplier)
				.bibClusterId(clusterId)
				.activeWorkflow(STANDARD_WORKFLOW)
				.build());
		}

		/**
		 * A cluster as the clustering service builds one rather than through the shared fixture:
		 * the title queries filter `cr.is_deleted IS NULL`, and a live cluster leaves the flag
		 * unset - only a merged-away one sets it. The fixture writes FALSE, which the filter
		 * excludes, so a cluster made that way is invisible to them.
		 */
		private UUID saveLiveCluster(String title) {
			final var id = UUID.randomUUID();
			clusterRecordFixture.createClusterRecord(ClusterRecord.builder()
				.id(id)
				.title(title)
				.bibs(java.util.Set.of())
				.dateCreated(java.time.Instant.now())
				.dateUpdated(java.time.Instant.now())
				.build());
			return id;
		}

		private PatronRequest saveRequestForCluster(Status status, String borrower, UUID clusterId) {
			return patronRequestsFixture.savePatronRequest(PatronRequest.builder()
				.id(UUID.randomUUID())
				.status(status)
				.patronHostlmsCode(borrower)
				.bibClusterId(clusterId)
				.activeWorkflow(STANDARD_WORKFLOW)
				.build());
		}

		// auditDate is @DateCreated (auto-now); ordering follows insertion order.
		private void saveTransition(PatronRequest pr, Status fromStatus, Status toStatus) {
			singleValueFrom(patronRequestAuditRepository.save(PatronRequestAudit.builder()
				.id(UUID.randomUUID())
				.patronRequest(pr)
				.fromStatus(fromStatus)
				.toStatus(toStatus)
				.build()));
		}

		// --- the in-flight set is a domain constant, not a DB flag ----------------

		@Test
		void activeStateSetIsTheExpectedElevenInFlightStatuses() {
			assertThat(PatronRequest.Status.ACTIVE_STATE_CODES, containsInAnyOrder(
				"SUBMITTED_TO_DCB", "PATRON_VERIFIED", "RESOLVED",
				"REQUEST_PLACED_AT_SUPPLYING_AGENCY", "REQUEST_PLACED_AT_BORROWING_AGENCY",
				"REQUEST_PLACED_AT_PICKUP_AGENCY", "CONFIRMED", "PICKUP_TRANSIT",
				"RECEIVED_AT_PICKUP", "READY_FOR_PICKUP", "LOANED"));
		}

		// --- flow time-series (audit-derived) ------------------------------------

		@Test
		void flowTimeSeriesCountsTransitionsIntoEachStatusPerBucket() {
			final var pr = saveRequest(LOANED, "LIB_A", "SUP_A", null, STANDARD_WORKFLOW);
			final var sameDay = Instant.parse("2025-01-15T10:00:00Z");

			saveAudit(pr, LOANED, sameDay);
			saveAudit(pr, LOANED, sameDay.plusSeconds(3600));
			saveAudit(pr, ERROR, sameDay.plusSeconds(7200));

			final var points = manyValuesFrom(patronRequestRepository.findStatusFlowTimeSeries(
				"day", null, null, utc("2025-01-15T00:00:00Z"), utc("2025-01-16T00:00:00Z"), 1001));

			// All three audits fall in one day bucket: LOANED x2, ERROR x1.
			final var bySeries = points.stream()
				.collect(Collectors.toMap(TimeSeriesPoint::series, TimeSeriesPoint::count));

			assertThat(bySeries.get("LOANED"), equalTo(2L));
			assertThat(bySeries.get("ERROR"), equalTo(1L));
		}

		@Test
		void flowTimeSeriesFillsQuietBucketsWithZeroRatherThanOmittingThem() {
			// The contract on TimeBucket: an omitted bucket compresses the axis and makes a quiet
			// day look like it did not happen. It must come back as a zero.
			final var pr = saveRequest(LOANED, "LIB_A", "SUP_A", null, STANDARD_WORKFLOW);

			saveAudit(pr, LOANED, Instant.parse("2025-03-01T10:00:00Z"));
			saveAudit(pr, LOANED, Instant.parse("2025-03-03T10:00:00Z"));

			final var counts = manyValuesFrom(patronRequestRepository.findStatusFlowTimeSeries(
					"day", null, null, utc("2025-03-01T00:00:00Z"), utc("2025-03-04T00:00:00Z"), 1001))
				.stream()
				.filter(point -> "LOANED".equals(point.series()))
				.collect(Collectors.toMap(TimeSeriesPoint::bucket, TimeSeriesPoint::count));

			assertThat(counts.get(Instant.parse("2025-03-01T00:00:00Z")), equalTo(1L));
			assertThat(counts.get(Instant.parse("2025-03-02T00:00:00Z")), equalTo(0L));
			assertThat(counts.get(Instant.parse("2025-03-03T00:00:00Z")), equalTo(1L));
		}

		@Test
		void flowTimeSeriesTreatsTheEndOfTheWindowAsExclusive() {
			// Half-open windows tile without double counting. An audit landing exactly on the upper
			// bound belongs to the NEXT window, not this one.
			final var pr = saveRequest(LOANED, "LIB_A", "SUP_A", null, STANDARD_WORKFLOW);

			saveAudit(pr, LOANED, Instant.parse("2025-04-02T00:00:00Z"));

			final var points = manyValuesFrom(patronRequestRepository.findStatusFlowTimeSeries(
				"day", null, null, utc("2025-04-01T00:00:00Z"), utc("2025-04-02T00:00:00Z"), 1001));

			assertThat(points.stream().map(TimeSeriesPoint::series).toList(), not(hasItem("LOANED")));
		}

		@Test
		void flowTimeSeriesCapsTheGeneratedSeriesSoAnOverLongWindowCanBeRejected() {
			// The SQL caps the generated grid; the controller compares the distinct bucket count
			// against MAX_BUCKETS and rejects rather than returning a silently clipped chart.
			final var pr = saveRequest(LOANED, "LIB_A", "SUP_A", null, STANDARD_WORKFLOW);

			saveAudit(pr, LOANED, Instant.parse("2025-05-01T10:00:00Z"));

			final var buckets = manyValuesFrom(patronRequestRepository.findStatusFlowTimeSeries(
					"day", null, null, utc("2025-05-01T00:00:00Z"), utc("2025-05-10T00:00:00Z"), 3))
				.stream()
				.map(TimeSeriesPoint::bucket)
				.distinct()
				.toList();

			assertThat(buckets, hasSize(3));
		}

		@Test
		void flowTimeSeriesBucketsAreTheSameInstantsWhateverTheJvmZone() {
			// date_trunc returns `timestamp WITHOUT time zone`, so turning a bucket into an
			// Instant needs a zone from somewhere. Left implicit it comes from the JVM default -
			// the DEPLOYMENT's zone, not the column's - and every bucket shifts by that offset.
			// A service running anywhere but UTC labels its Insights charts a day out, and this
			// suite passes on a UTC CI runner while failing on a developer's machine in Berlin.
			//
			// A fixed non-UTC zone rather than the ambient one, so this fails everywhere without
			// the fix instead of only where somebody happens to be sitting.
			final var original = TimeZone.getDefault();
			TimeZone.setDefault(TimeZone.getTimeZone("America/New_York"));

			try {
				final var pr = saveRequest(LOANED, "LIB_A", "SUP_A", null, STANDARD_WORKFLOW);

				saveAudit(pr, LOANED, Instant.parse("2025-07-01T10:00:00Z"));

				final var buckets = manyValuesFrom(patronRequestRepository.findStatusFlowTimeSeries(
						"day", null, null, utc("2025-07-01T00:00:00Z"), utc("2025-07-02T00:00:00Z"), 1001))
					.stream()
					.map(TimeSeriesPoint::bucket)
					.distinct()
					.toList();

				assertThat(buckets, contains(Instant.parse("2025-07-01T00:00:00Z")));
			}
			finally {
				TimeZone.setDefault(original);
			}
		}

		@Test
		void flowTimeSeriesDoesNotCountAMessageOnlyAuditAsAChange() {
			// "Tracking failed" and the like are written with the current status as both from and to
			final var pr = saveRequest(LOANED, "LIB_A", "SUP_A", null, STANDARD_WORKFLOW);

			saveAudit(pr, CONFIRMED, LOANED, Instant.parse("2025-01-20T10:00:00Z"));
			saveAudit(pr, LOANED, LOANED, Instant.parse("2025-01-20T11:00:00Z"));

			final var bySeries = flowCountsBySeries(
				null, utc("2025-01-20T00:00:00Z"), utc("2025-01-21T00:00:00Z"));

			assertThat(bySeries.get("LOANED"), equalTo(1L));
		}

		@Test
		void flowTimeSeriesCountsEachRequestCreatedInTheWindowOnceAsSubmitted() {
			final var audited = saveRequest(RESOLVED, "LIB_A", "SUP_A", null, STANDARD_WORKFLOW);
			setDateCreated(audited, Instant.parse("2025-02-10T09:00:00Z"));
			saveAudit(audited, null, SUBMITTED_TO_DCB, Instant.parse("2025-02-10T09:00:00Z"));
			saveAudit(audited, SUBMITTED_TO_DCB, SUBMITTED_TO_DCB, Instant.parse("2025-02-10T09:05:00Z"));

			final var unaudited = saveRequest(RESOLVED, "LIB_A", "SUP_A", null, STANDARD_WORKFLOW);
			setDateCreated(unaudited, Instant.parse("2025-02-10T12:00:00Z"));

			// Created the day before, audited inside the window: not a submission in this window
			final var earlier = saveRequest(RESOLVED, "LIB_A", "SUP_A", null, STANDARD_WORKFLOW);
			setDateCreated(earlier, Instant.parse("2025-02-09T23:59:59Z"));
			saveAudit(earlier, SUBMITTED_TO_DCB, SUBMITTED_TO_DCB, Instant.parse("2025-02-10T08:00:00Z"));

			final var bySeries = flowCountsBySeries(
				null, utc("2025-02-10T00:00:00Z"), utc("2025-02-11T00:00:00Z"));

			assertThat(bySeries.get("SUBMITTED_TO_DCB"), equalTo(2L));
		}

		@Test
		void flowTimeSeriesDoesNotCountARequestCreatedOutsideTheWindow() {
			final var before = saveRequest(RESOLVED, "LIB_A", "SUP_A", null, STANDARD_WORKFLOW);
			setDateCreated(before, Instant.parse("2025-02-14T23:59:59Z"));

			final var atTheEnd = saveRequest(RESOLVED, "LIB_A", "SUP_A", null, STANDARD_WORKFLOW);
			setDateCreated(atTheEnd, Instant.parse("2025-02-16T00:00:00Z"));

			final var points = manyValuesFrom(patronRequestRepository.findStatusFlowTimeSeries(
				"day", null, null, utc("2025-02-15T00:00:00Z"), utc("2025-02-16T00:00:00Z"), 1001));

			assertThat(points.stream().map(TimeSeriesPoint::series).toList(),
				not(hasItem("SUBMITTED_TO_DCB")));
		}

		@Test
		void flowTimeSeriesNarrowsSubmissionsToTheLibrarySet() {
			final var mine = saveRequest(RESOLVED, "LIB_A", "SUP_A", null, STANDARD_WORKFLOW);
			setDateCreated(mine, Instant.parse("2025-02-20T10:00:00Z"));

			final var theirs = saveRequest(RESOLVED, "LIB_Z", "SUP_A", null, STANDARD_WORKFLOW);
			setDateCreated(theirs, Instant.parse("2025-02-20T10:00:00Z"));

			final var bySeries = flowCountsBySeries(
				"LIB_A,LIB_B", utc("2025-02-20T00:00:00Z"), utc("2025-02-21T00:00:00Z"));

			assertThat(bySeries.get("SUBMITTED_TO_DCB"), equalTo(1L));
		}

		@Test
		void flowTimeSeriesFillsQuietBucketsInTheSubmittedSeries() {
			final var first = saveRequest(RESOLVED, "LIB_A", "SUP_A", null, STANDARD_WORKFLOW);
			setDateCreated(first, Instant.parse("2025-03-10T10:00:00Z"));

			final var second = saveRequest(RESOLVED, "LIB_A", "SUP_A", null, STANDARD_WORKFLOW);
			setDateCreated(second, Instant.parse("2025-03-12T10:00:00Z"));

			final var counts = manyValuesFrom(patronRequestRepository.findStatusFlowTimeSeries(
					"day", null, null, utc("2025-03-10T00:00:00Z"), utc("2025-03-13T00:00:00Z"), 1001))
				.stream()
				.filter(point -> "SUBMITTED_TO_DCB".equals(point.series()))
				.collect(Collectors.toMap(TimeSeriesPoint::bucket, TimeSeriesPoint::count));

			assertThat(counts.get(Instant.parse("2025-03-10T00:00:00Z")), equalTo(1L));
			assertThat(counts.get(Instant.parse("2025-03-11T00:00:00Z")), equalTo(0L));
			assertThat(counts.get(Instant.parse("2025-03-12T00:00:00Z")), equalTo(1L));
		}

		@Test
		void flowTimeSeriesBucketsCreationAndAuditInTheSameFrame() {
			// A non-UTC JVM zone, so a half read in the JVM's zone would move a day
			final var original = TimeZone.getDefault();
			TimeZone.setDefault(TimeZone.getTimeZone("America/New_York"));

			try {
				final var pr = saveRequest(LOANED, "LIB_A", "SUP_A", null, STANDARD_WORKFLOW);
				setDateCreated(pr, Instant.parse("2025-07-01T23:30:00Z"));
				saveAudit(pr, CONFIRMED, LOANED, Instant.parse("2025-07-01T23:30:00Z"));

				final var bucketBySeries = manyValuesFrom(patronRequestRepository.findStatusFlowTimeSeries(
						"day", null, null, utc("2025-07-01T00:00:00Z"), utc("2025-07-03T00:00:00Z"), 1001))
					.stream()
					.filter(point -> point.count() > 0)
					.collect(Collectors.toMap(TimeSeriesPoint::series, TimeSeriesPoint::bucket));

				assertThat(bucketBySeries.get("SUBMITTED_TO_DCB"),
					equalTo(Instant.parse("2025-07-01T00:00:00Z")));
				assertThat(bucketBySeries.get("LOANED"), equalTo(Instant.parse("2025-07-01T00:00:00Z")));
			}
			finally {
				TimeZone.setDefault(original);
			}
		}

		private Map<String, Long> flowCountsBySeries(String libraryCode,
			LocalDateTime start, LocalDateTime end) {

			return manyValuesFrom(patronRequestRepository.findStatusFlowTimeSeries(
					"day", libraryCode, null, start, end, 1001))
				.stream()
				.collect(Collectors.toMap(TimeSeriesPoint::series, TimeSeriesPoint::count));
		}

		private static LocalDateTime utc(String isoInstant) {
			return LocalDateTime.ofInstant(Instant.parse(isoInstant), ZoneOffset.UTC);
		}

		// --- percentile turnaround (not AVG) -------------------------------------

		@Test
		void turnaroundReportsOrderedNonNegativePercentiles() {
			// saveAudit now really does place the audit at the instant it is given, so this can
			// assert an actual turnaround rather than merely that the percentile query executes.
			//
			// Both ends are pinned explicitly rather than deriving the audit from
			// pr.getDateCreated(). date_created is written by the framework in the JVM's default
			// zone into a timestamp WITHOUT time zone column, so mixing it with a UTC-written
			// audit_date makes the measured gap depend on the build machine's offset - under BST
			// that showed up as a turnaround of exactly -3600 seconds.
			final var placed = Instant.parse("2025-06-01T09:00:00Z");

			for (var minutes : List.of(10L, 20L, 30L)) {
				final var pr = saveRequest(LOANED, "LIB_A", "SUP_A", null, STANDARD_WORKFLOW);
				setDateCreated(pr, placed);
				saveAudit(pr, LOANED, placed.plusSeconds(minutes * 60));
			}

			final var turnaround = singleValueFrom(
				patronRequestRepository.findTurnaroundToStatus(null, null, "LOANED", null, null));

			assertThat(turnaround.p50Seconds(), closeTo(1200.0, 1.0));
			assertThat(turnaround.p95Seconds() >= turnaround.p50Seconds(), equalTo(true));
		}

		@Test
		void turnaroundExcludesLocalWorkflowRequests() {
			final var local = saveRequest(LOANED, "LIB_A", "SUP_A", null, LOCAL_WORKFLOW);
			saveAudit(local, LOANED, local.getDateCreated().plusSeconds(100));

			final var turnaround = singleValueFrom(
				patronRequestRepository.findTurnaroundToStatus(null, null, "LOANED", null, null));

			// Only RET-LOCAL rows exist, so the window is effectively empty -> COALESCE to 0.
			assertThat(turnaround.p50Seconds(), equalTo(0.0));
			assertThat(turnaround.p95Seconds(), equalTo(0.0));
		}

		// --- failure taxonomy ----------------------------------------------------

		@Test
		void failureTaxonomyBucketsByDerivedReason() {
			saveRequest(CANCELLED, "LIB_A", "SUP_A", null, STANDARD_WORKFLOW);
			saveRequest(ERROR, "LIB_A", "SUP_A", REQUEST_PLACED_AT_SUPPLYING_AGENCY, STANDARD_WORKFLOW);
			saveRequest(CONFIRMED, "LIB_A", "SUP_A", NO_ITEMS_SELECTABLE_AT_ANY_AGENCY, STANDARD_WORKFLOW);

			final var taxonomy = manyValuesFrom(
				patronRequestRepository.findFailureTaxonomy(null, null, null, null));

			final var byReason = taxonomy.stream()
				.collect(Collectors.toMap(FailureReasonStat::reason, FailureReasonStat::count));

			assertThat(byReason.get("CANCELLED"), equalTo(1L));
			assertThat(byReason.get("ERROR_AT_REQUEST_PLACED_AT_SUPPLYING_AGENCY"), equalTo(1L));
			assertThat(byReason.get("NO_ITEMS_SELECTABLE"), equalTo(1L));
		}

		// --- supplier reliability ------------------------------------------------

		@Test
		void supplierReliabilitySplitsFulfilledFromFailed() {
			saveRequest(LOANED, "LIB_A", "SUP_A", null, STANDARD_WORKFLOW);
			saveRequest(FINALISED, "LIB_B", "SUP_A", null, STANDARD_WORKFLOW);
			saveRequest(ERROR, "LIB_A", "SUP_A", REQUEST_PLACED_AT_SUPPLYING_AGENCY, STANDARD_WORKFLOW);

			final var reliability = manyValuesFrom(
				patronRequestRepository.findSupplierReliability("SUP_A", null, null, null));

			assertThat(reliability, hasSize(1));
			final var supA = reliability.get(0);
			assertThat(supA.supplierCode(), equalTo("SUP_A"));
			assertThat(supA.fulfilledCount(), equalTo(2L));
			assertThat(supA.failedCount(), equalTo(1L));
		}

		// --- net flow / reciprocity ----------------------------------------------

		@Test
		void netFlowReportsBorrowedVersusSuppliedPerLibrary() {
			// LIB_A borrows twice (as patron) and supplies once (as item owner).
			saveRequest(LOANED, "LIB_A", "SUP_X", null, STANDARD_WORKFLOW);
			saveRequest(LOANED, "LIB_A", "SUP_Y", null, STANDARD_WORKFLOW);
			saveRequest(LOANED, "LIB_B", "LIB_A", null, STANDARD_WORKFLOW);

			final var netFlow = manyValuesFrom(
				patronRequestRepository.findNetFlow("LIB_A", null, null, null));

			assertThat(netFlow, hasSize(1));
			final var libA = netFlow.get(0);
			assertThat(libA.libraryCode(), equalTo("LIB_A"));
			assertThat(libA.borrowedCount(), equalTo(2L));
			assertThat(libA.suppliedCount(), equalTo(1L));
		}

		// --- time-in-status / bottleneck -----------------------------------------

		@Test
		void timeInStatusReportsMedianDwellPerFromStatus() {
			final var pr = saveRequest(LOANED, "LIB_A", "SUP_A", null, STANDARD_WORKFLOW);
			// A chain of transitions; dwell is attributed to each transition's from_status.
			// The entry row (from = null) is excluded, as is the first row (no LAG predecessor).
			saveTransition(pr, null, SUBMITTED_TO_DCB);
			saveTransition(pr, SUBMITTED_TO_DCB, RESOLVED);
			saveTransition(pr, RESOLVED, LOANED);

			final var dwell = manyValuesFrom(
				patronRequestRepository.findTimeInStatus(null, null, null, null));
			final var byStatus = dwell.stream()
				.collect(Collectors.toMap(StatusDwellStat::status, s -> s));

			assertThat(
				byStatus.keySet(), containsInAnyOrder("SUBMITTED_TO_DCB", "RESOLVED"));
			assertThat(byStatus.get("SUBMITTED_TO_DCB").sampleCount(), equalTo(1L));
			assertThat(
				byStatus.get("SUBMITTED_TO_DCB").medianDwellSeconds(), notNullValue());
		}

		@Test
		void timeInStatusMeasuresAStayAcrossAMessageOnlyRow() {
			final var pr = saveRequest(RECEIVED_AT_PICKUP, "LIB_A", "SUP_A", null, STANDARD_WORKFLOW);
			saveAudit(pr, CONFIRMED, PICKUP_TRANSIT, Instant.parse("2025-06-02T00:00:00Z"));
			saveAudit(pr, PICKUP_TRANSIT, PICKUP_TRANSIT, Instant.parse("2025-06-02T12:00:00Z"));
			saveAudit(pr, PICKUP_TRANSIT, RECEIVED_AT_PICKUP, Instant.parse("2025-06-03T00:00:00Z"));

			final var transit = manyValuesFrom(patronRequestRepository.findTimeInStatus(null, null, null, null))
				.stream()
				.filter(stat -> "PICKUP_TRANSIT".equals(stat.status()))
				.toList();

			assertThat(transit, hasSize(1));
			assertThat(transit.get(0).sampleCount(), equalTo(1L));
			assertThat(transit.get(0).medianDwellSeconds(), closeTo(86400.0, 1.0));
		}

		// --- supplier-response SLA -----------------------------------------------

		@Test
		void supplierResponseSlaMeasuresPlacedToConfirmed() {
			final var pr = saveRequest(CONFIRMED, "LIB_A", "SUP_A", null, STANDARD_WORKFLOW);
			saveTransition(pr, RESOLVED, REQUEST_PLACED_AT_SUPPLYING_AGENCY);
			saveTransition(pr, REQUEST_PLACED_AT_SUPPLYING_AGENCY, CONFIRMED);

			final var sla = manyValuesFrom(
				patronRequestRepository.findSupplierResponseSla("SUP_A", null, null, null));

			assertThat(sla, hasSize(1));
			assertThat(sla.get(0).supplierCode(), equalTo("SUP_A"));
			assertThat(sla.get(0).sampleCount(), equalTo(1L));
			// Confirmed was recorded after placed, so the SLA is non-negative.
			assertThat(sla.get(0).medianResponseSeconds() >= 0.0, equalTo(true));
		}

		// --- demand heatmap ------------------------------------------------------

		@Test
		void demandHeatmapBucketsByDayOfWeekAndHour() {
			saveRequest(LOANED, "LIB_A", "SUP_A", null, STANDARD_WORKFLOW);
			saveRequest(LOANED, "LIB_A", "SUP_A", null, STANDARD_WORKFLOW);
			saveRequest(CONFIRMED, "LIB_A", "SUP_A", null, STANDARD_WORKFLOW);

			final var cells = manyValuesFrom(
				patronRequestRepository.findDemandHeatmap(null, null, null, null));

			final long total = cells.stream()
				.mapToLong(DemandHeatCell::requestCount)
				.sum();
			assertThat(total, equalTo(3L));
			for (final var cell : cells) {
				assertThat(cell.dayOfWeek() >= 0 && cell.dayOfWeek() <= 6, equalTo(true));
				assertThat(cell.hourOfDay() >= 0 && cell.hourOfDay() <= 23, equalTo(true));
			}
		}

		// --- checkout rate -------------------------------------------------------

		@Test
		void checkoutRateCountsRequestsThatEverReachedLoaned() {
			final var reached = saveRequest(LOANED, "LIB_A", "SUP_A", null, STANDARD_WORKFLOW);
			saveTransition(reached, CONFIRMED, LOANED); // audit shows it hit the shelf
			saveRequest(CONFIRMED, "LIB_A", "SUP_A", null, STANDARD_WORKFLOW); // never loaned

			final var rate = singleValueFrom(
				patronRequestRepository.findCheckoutRate(null, null, null, null));

			assertThat(rate.totalCount(), equalTo(2L));
			assertThat(rate.reachedCount(), equalTo(1L));
		}

		// --- collection summary (unique titles) ----------------------------------

		@Test
		void collectionSummaryCountsDistinctRequestedTitles() {
			final var titleX = UUID.randomUUID();
			final var titleY = UUID.randomUUID();
			saveRequestForCluster(LOANED, "LIB_A", titleX);
			saveRequestForCluster(LOANED, "LIB_A", titleX); // same title requested again
			saveRequestForCluster(LOANED, "LIB_A", titleY);

			final var summary = singleValueFrom(
				patronRequestRepository.findCollectionSummary(null, null, null, null));

			assertThat(summary.totalRequests(), equalTo(3L));
			assertThat(summary.uniqueTitlesRequested(), equalTo(2L));
		}

		/**
		 * The cluster on every row, which is what lets a client link the title to the requests
		 * behind it. The query already grouped by it; not selecting it meant the most-requested
		 * list was the one panel with no way through to its own evidence.
		 */
		@Test
		void mostRequestedTitlesCarriesTheClusterItCounted() {
			final var wanted = saveLiveCluster("Brain of the Firm");

			saveRequestForCluster(LOANED, "LIB_A", wanted);
			saveRequestForCluster(LOANED, "LIB_A", wanted);

			final var page = singleValueFrom(patronRequestRepository
				.findMostRequestedTitles(null, null, null, null, Pageable.from(0, 10)));

			assertThat(page.getContent(), hasSize(1));
			assertThat(page.getContent().get(0).getClusterId(), equalTo(wanted));
			assertThat(page.getContent().get(0).getRequestCount(), equalTo(2));
		}

		@Test
		void mostRequestedTitlesAreTheMostRequestedFirst() {
			// Saved least-requested first, so the order they were written is the wrong answer
			final var clusters = new java.util.ArrayList<UUID>();
			for (int requests = 1; requests <= 5; requests++) {
				final var cluster = saveLiveCluster("Requested " + requests + " times");
				clusters.add(cluster);
				for (int i = 0; i < requests; i++) {
					saveRequestForCluster(LOANED, "LIB_A", cluster);
				}
			}

			final var page = singleValueFrom(patronRequestRepository
				.findMostRequestedTitles(null, null, null, null, Pageable.from(0, 2)));

			assertThat(page.getContent(), hasSize(2));
			assertThat(page.getContent().get(0).getClusterId(), equalTo(clusters.get(4)));
			assertThat(page.getContent().get(0).getRequestCount(), equalTo(5));
			assertThat(page.getContent().get(1).getClusterId(), equalTo(clusters.get(3)));
			assertThat(page.getContent().get(1).getRequestCount(), equalTo(4));
		}

		// --- turnaround for library / consortium / combinations ------------------

		@Test
		void turnaroundAcceptsSingleConsortiumAndCombinationScopes() {
			final var a = saveRequest(LOANED, "LIB_A", "SUP_A", null, STANDARD_WORKFLOW);
			saveTransition(a, CONFIRMED, LOANED);
			final var b = saveRequest(LOANED, "LIB_B", "SUP_A", null, STANDARD_WORKFLOW);
			saveTransition(b, CONFIRMED, LOANED);

			// Single library, consortium (null) and a combination all execute and return a stat.
			assertThat(
				singleValueFrom(patronRequestRepository.findTurnaroundToStatus("LIB_A", null, "LOANED", null, null)).p50Seconds(),
				notNullValue());
			assertThat(
				singleValueFrom(patronRequestRepository.findTurnaroundToStatus(null, null, "LOANED", null, null)).p50Seconds(),
				notNullValue());
			assertThat(
				singleValueFrom(patronRequestRepository.findTurnaroundToStatus("LIB_A,LIB_B", null, "LOANED", null, null)).p50Seconds(),
				notNullValue());
			// A code that matches nothing yields the COALESCE(0) fallback - proves the CSV
			// membership filter actually excludes.
			final var none = singleValueFrom(
				patronRequestRepository.findTurnaroundToStatus("NO_SUCH_LIB", null, "LOANED", null, null));
			assertThat(none.p50Seconds(), equalTo(0.0));
			assertThat(none.p95Seconds(), equalTo(0.0));
		}

		// --- peer benchmarking ---------------------------------------------------

		@Test
		void peerBenchmarksReportPerLibraryCountsForComparison() {
			final var loaned = saveRequest(LOANED, "LIB_A", "SUP_A", null, STANDARD_WORKFLOW);
			saveTransition(loaned, CONFIRMED, LOANED); // reached the shelf + success
			saveRequest(ERROR, "LIB_A", "SUP_A", REQUEST_PLACED_AT_SUPPLYING_AGENCY, STANDARD_WORKFLOW); // failed
			saveRequest(LOANED, "LIB_B", "SUP_A", null, STANDARD_WORKFLOW); // different library

			final var benchmarks = manyValuesFrom(
				patronRequestRepository.findPeerBenchmarks(null, null));
			final var byLib = benchmarks.stream()
				.collect(Collectors.toMap(PeerBenchmarkStat::libraryCode, b -> b));

			assertThat(byLib.get("LIB_A").totalRequests(), equalTo(2L));
			assertThat(byLib.get("LIB_A").checkoutCount(), equalTo(1L));
			assertThat(byLib.get("LIB_A").successCount(), equalTo(1L));
			assertThat(byLib.get("LIB_A").failedCount(), equalTo(1L));
			assertThat(byLib.get("LIB_B").totalRequests(), equalTo(1L));
		}

		// --- multi-library scope: a group is a set, not a code ---------------------

		@Test
		void collectionBalanceCountsEveryLibraryInTheSet() {
			saveRequest(LOANED, "LIB_A", "SUP_A", null, STANDARD_WORKFLOW);
			saveRequest(LOANED, "LIB_B", "SUP_A", null, STANDARD_WORKFLOW);
			saveRequest(LOANED, "LIB_C", "LIB_A", null, STANDARD_WORKFLOW);

			assertThat(singleValueFrom(
				patronRequestRepository.countBorrowedForLibrary("LIB_A,LIB_B", null, null, null)),
				equalTo(2L));

			assertThat(singleValueFrom(
				patronRequestRepository.countSuppliedForLibrary("LIB_A,LIB_B", null, null, null)),
				equalTo(1L));

			// One code still means exactly what it meant before.
			assertThat(singleValueFrom(
				patronRequestRepository.countBorrowedForLibrary("LIB_A", null, null, null)),
				equalTo(1L));
		}

		@Test
		void unmetLocalDemandAsksWhetherAnyoneInTheSetHoldsIt() {
			onboard("LIB_A", "AG_A", "Library A");
			onboard("LIB_B", "AG_B", "Library B");

			final var heldByBOnly = clusterHeldBy("LIB_B");
			saveRequestForCluster(LOANED, "LIB_A", heldByBOnly);

			// Library A alone does not hold it, so it is unmet demand for library A.
			assertThat(manyValuesFrom(patronRequestRepository
				.findUnmetLocalDemandForLibrary("LIB_A", null, null, null)), hasSize(1));

			// The group holds it, so the group has no gap - the acquisition question changes
			// with the boundary, which is the whole point of scoping it to a set.
			assertThat(manyValuesFrom(patronRequestRepository
				.findUnmetLocalDemandForLibrary("LIB_A,LIB_B", null, null, null)), hasSize(0));
		}

		@Test
		void uniqueContributionsAskWhetherAnyoneOutsideTheSetHoldsIt() {
			onboard("LIB_A", "AG_A", "Library A");
			onboard("LIB_B", "AG_B", "Library B");
			onboard("OUTSIDE", "AG_O", "Outside Library");

			final var insideOnly = clusterHeldBy("LIB_A", "LIB_B");
			final var alsoOutside = clusterHeldBy("LIB_A", "OUTSIDE");

			saveSupply("LIB_C", "LIB_A", insideOnly);
			saveSupply("LIB_C", "LIB_A", alsoOutside);

			final var forTheGroup = manyValuesFrom(patronRequestRepository
				.findUniqueContributions("LIB_A,LIB_B", null, null, null));

			assertThat(forTheGroup, hasSize(1));
			assertThat(forTheGroup.get(0).clusterId(), equalTo(insideOnly));

			// For library A alone, both clusters have another holder, so neither is unique.
			assertThat(manyValuesFrom(patronRequestRepository
				.findUniqueContributions("LIB_A", null, null, null)), hasSize(0));
		}

		@Test
		void consortialLifelineCreditsTheSupplyingMemberOnce() {
			onboard("LIB_A", "AG_A", "Library A");
			onboard("LIB_B", "AG_B", "Library B");

			// Both members hold the title; each supplies it once.
			final var shared = clusterHeldBy("LIB_A", "LIB_B");
			saveSupply("LIB_C", "LIB_A", shared);
			saveSupply("LIB_C", "LIB_B", shared);

			final var rows = manyValuesFrom(patronRequestRepository
				.findConsortialLifelineForLibrary("LIB_A,LIB_B", null, null, null));

			// One row per supplying member, each counting its own request. Joining host_lms on
			// the requested SET instead of the supplying code pairs every request with every
			// member's bib record and doubles both.
			assertThat(rows, hasSize(2));
			assertThat(rows.stream().map(ConsortialLifelineStat::supplyCount).toList(),
				containsInAnyOrder(1L, 1L));
		}

		@Test
		void newAcquisitionsPerformanceCoversEveryLibraryInTheSet() {
			onboard("LIB_A", "AG_A", "Library A");
			onboard("LIB_B", "AG_B", "Library B");

			saveSupply("LIB_C", "LIB_A", clusterHeldBy("LIB_A"));
			saveSupply("LIB_C", "LIB_B", clusterHeldBy("LIB_B"));

			final var acquiredSince = Instant.now().minus(Duration.ofDays(365));

			assertThat(manyValuesFrom(patronRequestRepository
				.findNewAcquisitionsPerformance("LIB_A,LIB_B", acquiredSince, null, null)),
				hasSize(2));

			assertThat(manyValuesFrom(patronRequestRepository
				.findNewAcquisitionsPerformance("LIB_A", acquiredSince, null, null)),
				hasSize(1));
		}

		// --- percentile trends ----------------------------------------------------

		@Test
		void turnaroundTrendBucketsOnWhenTheRequestWasLoaned() {
			final var first = saveRequest(LOANED, "LIB_A", "SUP_A", null, STANDARD_WORKFLOW);
			setDateCreated(first, Instant.parse("2025-02-03T00:00:00Z"));
			saveAudit(first, LOANED, Instant.parse("2025-02-04T00:00:00Z"));

			final var second = saveRequest(LOANED, "LIB_A", "SUP_A", null, STANDARD_WORKFLOW);
			setDateCreated(second, Instant.parse("2025-02-10T00:00:00Z"));
			saveAudit(second, LOANED, Instant.parse("2025-02-12T00:00:00Z"));

			final var points = manyValuesFrom(patronRequestRepository.findTurnaroundTrend(
				"week", "LOANED", null, null,
				utc("2025-02-01T00:00:00Z"), utc("2025-03-01T00:00:00Z"), 1001));

			assertThat(points, hasSize(2));
			assertThat(points.get(0).p50Seconds(), closeTo(86400.0, 1.0));
			assertThat(points.get(1).p50Seconds(), closeTo(172800.0, 1.0));
			assertThat(points.get(0).sampleCount(), equalTo(1L));
		}

		@Test
		void turnaroundCountsARepeatedStatusOnce() {
			// Tracking can write a second audit into the same status. Both the trend and the
			// headline take MIN(audit_date) per request, so the two cannot disagree.
			final var pr = saveRequest(LOANED, "LIB_A", "SUP_A", null, STANDARD_WORKFLOW);
			setDateCreated(pr, Instant.parse("2025-04-01T00:00:00Z"));
			saveAudit(pr, LOANED, Instant.parse("2025-04-02T00:00:00Z"));
			saveAudit(pr, LOANED, Instant.parse("2025-04-09T00:00:00Z"));

			final var points = manyValuesFrom(patronRequestRepository.findTurnaroundTrend(
				"month", "LOANED", null, null,
				utc("2025-04-01T00:00:00Z"), utc("2025-05-01T00:00:00Z"), 1001));

			assertThat(points, hasSize(1));
			assertThat(points.get(0).sampleCount(), equalTo(1L));
			assertThat(points.get(0).p50Seconds(), closeTo(86400.0, 1.0));

			assertThat(singleValueFrom(patronRequestRepository
					.findTurnaroundToStatus(null, null, "LOANED", null, null)).p50Seconds(),
				closeTo(86400.0, 1.0));
		}

		@Test
		void aTrendExcludesARequestThatArrivedBeforeTheWindow() {
			// The CTE is bounded by the window for scale, so MIN() inside it is the earliest
			// arrival IN the window, not the first ever. A request that reached the status before
			// the window and was re-audited inside it would otherwise appear as a fresh, fast one.
			final var early = saveRequest(LOANED, "LIB_A", "SUP_A", null, STANDARD_WORKFLOW);
			setDateCreated(early, Instant.parse("2025-08-01T00:00:00Z"));
			saveAudit(early, LOANED, Instant.parse("2025-08-02T00:00:00Z"));
			saveAudit(early, LOANED, Instant.parse("2025-09-10T00:00:00Z"));

			final var inside = saveRequest(LOANED, "LIB_A", "SUP_A", null, STANDARD_WORKFLOW);
			setDateCreated(inside, Instant.parse("2025-09-05T00:00:00Z"));
			saveAudit(inside, LOANED, Instant.parse("2025-09-06T00:00:00Z"));

			final var points = manyValuesFrom(patronRequestRepository.findTurnaroundTrend(
				"month", "LOANED", null, null,
				utc("2025-09-01T00:00:00Z"), utc("2025-10-01T00:00:00Z"), 1001));

			assertThat(points, hasSize(1));
			assertThat(points.get(0).sampleCount(), equalTo(1L));
			assertThat(points.get(0).p50Seconds(), closeTo(86400.0, 1.0));
		}

		@Test
		void supplierResponseTrendMeasuresPlacedToConfirmed() {
			final var pr = saveRequest(CONFIRMED, "LIB_A", "SUP_A", null, STANDARD_WORKFLOW);
			setDateCreated(pr, Instant.parse("2025-05-01T00:00:00Z"));
			saveAudit(pr, REQUEST_PLACED_AT_SUPPLYING_AGENCY, Instant.parse("2025-05-02T00:00:00Z"));
			saveAudit(pr, CONFIRMED, Instant.parse("2025-05-02T06:00:00Z"));

			final var points = manyValuesFrom(patronRequestRepository.findSupplierResponseTrend(
				"month", "SUP_A", null, utc("2025-05-01T00:00:00Z"), utc("2025-06-01T00:00:00Z"), 1001));

			// Six hours from placed to confirmed, NOT the day and a half since creation.
			assertThat(points, hasSize(1));
			assertThat(points.get(0).p50Seconds(), closeTo(21600.0, 1.0));
		}

		@Test
		void statusDwellTrendMeasuresTimeInTransit() {
			final var pr = saveRequest(LOANED, "LIB_A", "SUP_A", null, STANDARD_WORKFLOW);
			saveAudit(pr, CONFIRMED, PICKUP_TRANSIT, Instant.parse("2025-06-02T00:00:00Z"));
			saveAudit(pr, PICKUP_TRANSIT, RECEIVED_AT_PICKUP, Instant.parse("2025-06-03T00:00:00Z"));

			final var transit = manyValuesFrom(patronRequestRepository.findStatusDwellTrend(
				"month", "PICKUP_TRANSIT", null, null,
				utc("2025-06-01T00:00:00Z"), utc("2025-07-01T00:00:00Z"), 1001));

			assertThat(transit, hasSize(1));
			assertThat(transit.get(0).p50Seconds(), closeTo(86400.0, 1.0));
			assertThat(transit.get(0).sampleCount(), equalTo(1L));

			// A status nothing dwelled in returns no bucket at all, rather than a zero that
			// would read as instant.
			assertThat(manyValuesFrom(patronRequestRepository.findStatusDwellTrend(
				"month", "RETURN_TRANSIT", null, null,
				utc("2025-06-01T00:00:00Z"), utc("2025-07-01T00:00:00Z"), 1001)), hasSize(0));
		}

		@Test
		void statusDwellTrendMeasuresAStayAcrossAMessageOnlyRow() {
			final var pr = saveRequest(RECEIVED_AT_PICKUP, "LIB_A", "SUP_A", null, STANDARD_WORKFLOW);
			saveAudit(pr, CONFIRMED, PICKUP_TRANSIT, Instant.parse("2025-06-02T00:00:00Z"));
			saveAudit(pr, PICKUP_TRANSIT, PICKUP_TRANSIT, Instant.parse("2025-06-02T12:00:00Z"));
			saveAudit(pr, PICKUP_TRANSIT, RECEIVED_AT_PICKUP, Instant.parse("2025-06-03T00:00:00Z"));

			final var transit = manyValuesFrom(patronRequestRepository.findStatusDwellTrend(
				"month", "PICKUP_TRANSIT", null, null,
				utc("2025-06-01T00:00:00Z"), utc("2025-07-01T00:00:00Z"), 1001));

			assertThat(transit, hasSize(1));
			assertThat(transit.get(0).sampleCount(), equalTo(1L));
			assertThat(transit.get(0).p50Seconds(), closeTo(86400.0, 1.0));
		}

		@Test
		void trendsNarrowToTheLibrarySet() {
			final var mine = saveRequest(LOANED, "LIB_A", "SUP_A", null, STANDARD_WORKFLOW);
			setDateCreated(mine, Instant.parse("2025-07-01T00:00:00Z"));
			saveAudit(mine, LOANED, Instant.parse("2025-07-02T00:00:00Z"));

			final var theirs = saveRequest(LOANED, "LIB_Z", "SUP_A", null, STANDARD_WORKFLOW);
			setDateCreated(theirs, Instant.parse("2025-07-01T00:00:00Z"));
			saveAudit(theirs, LOANED, Instant.parse("2025-07-03T00:00:00Z"));

			final var scoped = manyValuesFrom(patronRequestRepository.findTurnaroundTrend(
				"month", "LOANED", "LIB_A,LIB_B", null,
				utc("2025-07-01T00:00:00Z"), utc("2025-08-01T00:00:00Z"), 1001));

			assertThat(scoped, hasSize(1));
			assertThat(scoped.get(0).sampleCount(), equalTo(1L));
		}

		// --- per-library breakdown ---------------------------------------------

		@Test
		void theLibraryBreakdownSplitsWalkUpFromShipped() {
			// The courier saving from walk-up is an assertion until it is counted. A
			// request collected in person at the supplying library moved no van; a shipped one
			// did. These are the two numbers that turn the claim into evidence.
			saveWalkUp("LIB_A", "SUP_A");
			saveWalkUp("LIB_A", "SUP_A");
			saveRequest(LOANED, "LIB_A", "SUP_A", null, STANDARD_WORKFLOW);
			saveRequest(LOANED, "LIB_B", "SUP_A", null, STANDARD_WORKFLOW);

			final var byLibrary = manyValuesFrom(
				patronRequestRepository.findLibraryBreakdown(null, null, null, null)).stream()
				.collect(Collectors.toMap(LibraryBreakdownStat::libraryCode, row -> row));

			assertThat(byLibrary.get("LIB_A").totalRequests(), equalTo(3L));
			assertThat(byLibrary.get("LIB_A").walkUpRequests(), equalTo(2L));
			assertThat(byLibrary.get("LIB_A").shippedRequests(), equalTo(1L));

			assertThat(byLibrary.get("LIB_B").walkUpRequests(), equalTo(0L));
			assertThat(byLibrary.get("LIB_B").shippedRequests(), equalTo(1L));
		}

		@Test
		void theTwoCountsAlwaysSumToTheTotal() {
			// is_expedited_checkout is nullable. Counting "false" rather than "not true" would
			// drop every request written before V8_23_0_002's default applied, and the two halves
			// would silently stop adding up to the total shown beside them.
			final var nullFlagged = saveRequest(LOANED, "LIB_A", "SUP_A", null, STANDARD_WORKFLOW);
			assertThat(patronRequestsFixture.findById(nullFlagged.getId()).getIsExpeditedCheckout(),
				nullValue());

			saveWalkUp("LIB_A", "SUP_A");

			final var row = manyValuesFrom(
				patronRequestRepository.findLibraryBreakdown("LIB_A", null, null, null)).get(0);

			assertThat(row.walkUpRequests() + row.shippedRequests(), equalTo(row.totalRequests()));
			assertThat(row.shippedRequests(), equalTo(1L));
		}

		@Test
		void theLibraryBreakdownNarrowsToTheCallersOwnLibrary() {
			// Unlike peer benchmarking beside it, this one is scoped: it answers "what did MY
			// library do", and a library-level caller must not read a neighbour's volume from it.
			saveRequest(LOANED, "LIB_A", "SUP_A", null, STANDARD_WORKFLOW);
			saveRequest(LOANED, "LIB_B", "SUP_A", null, STANDARD_WORKFLOW);

			final var scoped = manyValuesFrom(
				patronRequestRepository.findLibraryBreakdown("LIB_A", null, null, null));

			assertThat(scoped, hasSize(1));
			assertThat(scoped.get(0).libraryCode(), equalTo("LIB_A"));
		}

		@Test
		void theLibraryBreakdownNamesTheLibraryWhereThereIsOne() {
			// Degrade honestly where there are no libraries rather than reporting zero. A
			// Host LMS with requests that is not onboarded has a null name and the caller shows
			// the code - it is a fact about the configuration, not an empty row.
			onboard("LIB_A", "AG_LIB_A", "Riverside Public Library");

			saveRequest(LOANED, "LIB_A", "SUP_A", null, STANDARD_WORKFLOW);
			saveRequest(LOANED, "LIB_UNKNOWN", "SUP_A", null, STANDARD_WORKFLOW);

			final var byLibrary = manyValuesFrom(
				patronRequestRepository.findLibraryBreakdown(null, null, null, null)).stream()
				.collect(Collectors.toMap(LibraryBreakdownStat::libraryCode, row -> row));

			assertThat(byLibrary.get("LIB_A").libraryName(), equalTo("Riverside Public Library"));
			assertThat(byLibrary.get("LIB_UNKNOWN").libraryName(), nullValue());
		}

		private PatronRequest saveWalkUp(String borrower, String supplier) {
			return patronRequestsFixture.savePatronRequest(PatronRequest.builder()
				.id(UUID.randomUUID())
				.status(LOANED)
				.patronHostlmsCode(borrower)
				.localItemHostlmsCode(supplier)
				.activeWorkflow(STANDARD_WORKFLOW)
				.isExpeditedCheckout(true)
				.build());
		}

		// --- trading partners ----------------------------------------------------

		@Test
		void topPartnersAreDirectionalAndNamed() {
			onboard("SUP_A", "AG_SUP_A", "Northern University Library");
			onboard("LIB_B", "AG_LIB_B", "Riverside Public Library");

			// LIB_A borrows twice from SUP_A, and supplies LIB_B once.
			saveRequest(LOANED, "LIB_A", "SUP_A", null, STANDARD_WORKFLOW);
			saveRequest(LOANED, "LIB_A", "SUP_A", null, STANDARD_WORKFLOW);
			saveRequest(LOANED, "LIB_B", "LIB_A", null, STANDARD_WORKFLOW);

			final var suppliers = manyValuesFrom(
				patronRequestRepository.findTopSuppliersForLibrary("LIB_A", null, null, null));

			assertThat(suppliers, hasSize(1));
			assertThat(suppliers.get(0).partnerCode(), equalTo("SUP_A"));
			assertThat(suppliers.get(0).partnerName(), equalTo("Northern University Library"));
			assertThat(suppliers.get(0).requestCount(), equalTo(2L));

			// The mirror. Who borrowed FROM us is a different question, and the two lists must not
			// be derivable from one another - LIB_B appears here and nowhere above.
			final var borrowers = manyValuesFrom(
				patronRequestRepository.findTopBorrowersFromLibrary("LIB_A", null, null, null));

			assertThat(borrowers, hasSize(1));
			assertThat(borrowers.get(0).partnerCode(), equalTo("LIB_B"));
			assertThat(borrowers.get(0).partnerName(), equalTo("Riverside Public Library"));
			assertThat(borrowers.get(0).requestCount(), equalTo(1L));
		}

		@Test
		void topPartnersReportANullNameForAHostLmsThatIsNotAnOnboardedLibrary() {
			// A Host LMS can ingest requests without a library row - the case that made
			// PeerBenchmarkStat.libraryName nullable, and it reaches this constructor identically.
			// Without @Nullable the query fails to deserialise rather than returning a bare code.
			saveRequest(LOANED, "LIB_A", "SUP_UNKNOWN", null, STANDARD_WORKFLOW);

			final var suppliers = manyValuesFrom(
				patronRequestRepository.findTopSuppliersForLibrary("LIB_A", null, null, null));

			assertThat(suppliers, hasSize(1));
			assertThat(suppliers.get(0).partnerCode(), equalTo("SUP_UNKNOWN"));
			assertThat(suppliers.get(0).partnerName(), nullValue());
		}

		@Test
		void topPartnersIgnoreLocalFulfilmentAndErrors() {
			// A local return is not a partnership, and an errored request is not traffic either.
			saveRequest(LOANED, "LIB_A", "SUP_A", null, LOCAL_WORKFLOW);
			saveRequest(ERROR, "LIB_A", "SUP_A", REQUEST_PLACED_AT_SUPPLYING_AGENCY,
				STANDARD_WORKFLOW);

			assertThat(manyValuesFrom(
				patronRequestRepository.findTopSuppliersForLibrary("LIB_A", null, null, null)), hasSize(0));
		}

		@Test
		void consortialLifelineAcceptsAnOpenEndedWindow() {
			// The window is optional on /insights/consortial-lifeline and the SQL already reads a
			// NULL bound as "no limit", but Micronaut Data refuses to bind a null to a parameter
			// that is not @Nullable before the query is ever sent.
			saveRequest(LOANED, "LIB_A", "SUP_A", null, STANDARD_WORKFLOW);

			assertThat(manyValuesFrom(patronRequestRepository
				.findConsortialLifelineForLibrary("SUP_A", null, null, null)), hasSize(0));
		}

		@Test
		void topPartnersRankTheWholeConsortiumWhenNoLibraryIsNamed() {
			// StatsScopeGuard hands a consortium-level caller a NULL library code and
			// /insights/dashboard-metrics passes it to both partner queries, which is every
			// Insights page load with no library selected.
			saveRequest(LOANED, "LIB_A", "SUP_A", null, STANDARD_WORKFLOW);
			saveRequest(LOANED, "LIB_A", "SUP_A", null, STANDARD_WORKFLOW);
			saveRequest(LOANED, "LIB_B", "SUP_A", null, STANDARD_WORKFLOW);

			final var suppliers = manyValuesFrom(
				patronRequestRepository.findTopSuppliersForLibrary(null, null, null, null));

			// No "we" to exclude, so every supplier counts and the three requests land together.
			assertThat(suppliers, hasSize(1));
			assertThat(suppliers.get(0).partnerCode(), equalTo("SUP_A"));
			assertThat(suppliers.get(0).requestCount(), equalTo(3L));

			final var borrowers = manyValuesFrom(
				patronRequestRepository.findTopBorrowersFromLibrary(null, null, null, null));

			assertThat(borrowers.stream().map(PartnerStat::partnerCode).toList(),
				containsInAnyOrder("LIB_A", "LIB_B"));
		}

		@Test
		void topPartnersFindTheLibraryOfAMultiLibraryCaller() {
			// StatsScopeGuard hands these queries a COMMA-SEPARATED set for somebody who
			// administers several libraries. Scalar equality matched none of it and returned an
			// empty panel that read as "no activity", while turnaround in the same response worked.
			saveRequest(LOANED, "LIB_A", "SUP_A", null, STANDARD_WORKFLOW);
			saveRequest(LOANED, "LIB_B", "SUP_A", null, STANDARD_WORKFLOW);

			final var suppliers = manyValuesFrom(
				patronRequestRepository.findTopSuppliersForLibrary("LIB_A,LIB_B", null, null, null));

			assertThat(suppliers, hasSize(1));
			assertThat(suppliers.get(0).requestCount(), equalTo(2L));
		}

		@Test
		void tradingPartnersRankOnBothDirectionsAndKeepTheSplit() {
			onboard("PEER_X", "AG_X", "Northern University Library");

			// PEER_X: one borrow, two supplies - three in total.
			saveRequest(LOANED, "LIB_A", "PEER_X", null, STANDARD_WORKFLOW);
			saveRequest(LOANED, "PEER_X", "LIB_A", null, STANDARD_WORKFLOW);
			saveRequest(LOANED, "PEER_X", "LIB_A", null, STANDARD_WORKFLOW);

			// PEER_Y: two borrows and nothing else - fewer in total, but more borrowing.
			saveRequest(LOANED, "LIB_A", "PEER_Y", null, STANDARD_WORKFLOW);
			saveRequest(LOANED, "LIB_A", "PEER_Y", null, STANDARD_WORKFLOW);

			final var partners = tradingPartners("LIB_A", RANKED_BY_TOTAL);

			assertThat(partners, hasSize(2));

			// Ranked on the TOTAL, which is the whole point - PEER_Y leads the borrow-only list
			// but trades less overall.
			final var top = partners.get(0);
			assertThat(top.partnerCode(), equalTo("PEER_X"));
			assertThat(top.partnerName(), equalTo("Northern University Library"));
			assertThat(top.borrowedFromCount(), equalTo(1L));
			assertThat(top.suppliedToCount(), equalTo(2L));
			assertThat(top.totalCount(), equalTo(3L));

			// The split survives, so an uneven relationship is still visible in the ranking.
			final var second = partners.get(1);
			assertThat(second.partnerCode(), equalTo("PEER_Y"));
			assertThat(second.borrowedFromCount(), equalTo(2L));
			assertThat(second.suppliedToCount(), equalTo(0L));
			assertThat(second.partnerName(), nullValue());
		}

		@Test
		void tradingPartnersExcludeTrafficInsideTheCallersOwnGroup() {
			// LIB_A and LIB_B are both the caller's. Traffic between them is internal, and counting
			// it once under each end would invent a partner out of the caller itself.
			saveRequest(LOANED, "LIB_A", "LIB_B", null, STANDARD_WORKFLOW);
			saveRequest(LOANED, "LIB_B", "LIB_A", null, STANDARD_WORKFLOW);
			saveRequest(LOANED, "LIB_A", "PEER_X", null, STANDARD_WORKFLOW);

			final var partners = tradingPartners("LIB_A,LIB_B", RANKED_BY_TOTAL);

			assertThat(partners, hasSize(1));
			assertThat(partners.get(0).partnerCode(), equalTo("PEER_X"));
			assertThat(partners.get(0).totalCount(), equalTo(1L));
		}

		@Test
		void tradingPartnersPageThroughTheWholeRankingRatherThanACappedTop() {
			// Three partners with distinct totals, so paging is observable rather than incidental.
			saveRequest(LOANED, "LIB_A", "PEER_X", null, STANDARD_WORKFLOW);
			saveRequest(LOANED, "LIB_A", "PEER_X", null, STANDARD_WORKFLOW);
			saveRequest(LOANED, "LIB_A", "PEER_X", null, STANDARD_WORKFLOW);
			saveRequest(LOANED, "LIB_A", "PEER_Y", null, STANDARD_WORKFLOW);
			saveRequest(LOANED, "LIB_A", "PEER_Y", null, STANDARD_WORKFLOW);
			saveRequest(LOANED, "LIB_A", "PEER_Z", null, STANDARD_WORKFLOW);

			final var firstPage = singleValueFrom(patronRequestRepository.findTopTradingPartners(
				"LIB_A", null, null, null, Pageable.from(0, 2, RANKED_BY_TOTAL)));

			// totalSize counts PARTNERS, not requests - the count query groups the union the same
			// way the page does. Six requests, three partners.
			assertThat(firstPage.getTotalSize(), equalTo(3L));
			assertThat(firstPage.getContent(), hasSize(2));
			assertThat(firstPage.getContent().get(0).partnerCode(), equalTo("PEER_X"));
			assertThat(firstPage.getContent().get(1).partnerCode(), equalTo("PEER_Y"));

			// The tail a fixed top-N would have hidden.
			final var secondPage = singleValueFrom(patronRequestRepository.findTopTradingPartners(
				"LIB_A", null, null, null, Pageable.from(1, 2, RANKED_BY_TOTAL)));

			assertThat(secondPage.getContent(), hasSize(1));
			assertThat(secondPage.getContent().get(0).partnerCode(), equalTo("PEER_Z"));
			assertThat(secondPage.getContent().get(0).totalCount(), equalTo(1L));
		}

		// --- combined-dashboard lend/borrow totals -------------------------------

		@Test
		void lendBorrowTotalsCountBothSidesForAScope() {
			saveRequest(LOANED, "LIB_A", "SUP_A", null, STANDARD_WORKFLOW); // LIB_A borrows
			saveRequest(LOANED, "LIB_B", "LIB_A", null, STANDARD_WORKFLOW); // LIB_A supplies

			final CollectionBalanceStat scoped = singleValueFrom(
				patronRequestRepository.findLendBorrowTotals("LIB_A", null, null, null));
			assertThat(scoped.borrowedCount(), equalTo(1L));
			assertThat(scoped.suppliedCount(), equalTo(1L));

			final CollectionBalanceStat consortium = singleValueFrom(
				patronRequestRepository.findLendBorrowTotals(null, null, null, null));
			assertThat(consortium.borrowedCount(), equalTo(2L));
			assertThat(consortium.suppliedCount(), equalTo(2L));
		}
	}

	/** Guards the supplier_request_item_index migration: an index changes only speed, so nothing else would notice it missing. */
	@Nested
	class SupplierRequestItemIndexTests {
		@Inject
		private R2dbcOperations r2dbcOperations;

		@Test
		void shouldIndexActiveSupplierRequestsBySupplierCopy() {
			assertThat(query("""
				SELECT indexdef FROM pg_indexes
				WHERE tablename = 'supplier_request' AND indexname = 'idx_supplier_request_item'
				"""), contains(
					"CREATE INDEX idx_supplier_request_item ON public.supplier_request USING btree (host_lms_code, local_item_id) WHERE is_active"));
		}

		private List<String> query(String sql) {
			return Flux.from(r2dbcOperations.withConnection(connection ->
					Flux.from(connection.createStatement(sql).execute())
						.flatMap(result -> result.map((row, metadata) -> String.valueOf(row.get(0))))))
				.collectList()
				.block(Duration.ofMinutes(2));
		}
	}
}
