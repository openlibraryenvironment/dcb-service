package services.k_int.interaction.sierra;

import static java.util.stream.Collectors.joining;
import static org.hamcrest.CoreMatchers.is;
import static org.hamcrest.CoreMatchers.notNullValue;
import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.contains;
import static org.hamcrest.Matchers.containsInAnyOrder;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.hasItem;
import static org.hamcrest.Matchers.hasSize;
import static org.hamcrest.Matchers.nullValue;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.TestInstance.Lifecycle.PER_CLASS;
import static org.mockserver.model.HttpRequest.request;
import static org.mockserver.model.HttpResponse.response;
import static org.mockserver.model.JsonBody.json;
import static org.mockserver.model.MediaType.APPLICATION_JSON;
import static org.olf.dcb.test.IdentifierGenerator.generateNumericLocalIdAsString;
import static org.olf.dcb.test.PublisherUtils.singleValueFrom;

import java.io.IOException;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.stream.IntStream;
import java.util.stream.Stream;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.mockserver.client.MockServerClient;
import org.mockserver.model.HttpResponse;
import org.olf.dcb.core.interaction.Bib;
import org.olf.dcb.core.interaction.HostLmsClient;
import org.olf.dcb.core.interaction.sierra.SierraApiFixtureProvider;
import org.olf.dcb.core.interaction.sierra.SierraBibsAPIFixture;
import org.olf.dcb.core.interaction.sierra.SierraLmsClient;
import org.olf.dcb.core.interaction.sierra.SierraRecordOnHoldProblem;
import org.olf.dcb.dataimport.job.SourceRecordImportChunk;
import org.olf.dcb.dataimport.job.model.SourceRecord;
import org.olf.dcb.storage.AlarmRepository;
import org.olf.dcb.test.HostLmsFixture;

import io.micronaut.json.tree.JsonNode;
import io.micronaut.serde.ObjectMapper;
import jakarta.inject.Inject;
import jakarta.validation.constraints.NotEmpty;
import lombok.extern.slf4j.Slf4j;
import services.k_int.interaction.sierra.SierraTestUtils.MockSierraV6Host;
import services.k_int.interaction.sierra.bibs.BibParams;
import services.k_int.interaction.sierra.bibs.BibPatch;
import services.k_int.interaction.sierra.bibs.BibResult;
import services.k_int.interaction.sierra.bibs.BibResultSet;
import services.k_int.test.mockserver.MockServerMicronautTest;
import services.k_int.utils.UUIDUtils;

@Slf4j
@MockServerMicronautTest
@TestInstance(PER_CLASS)
class SierraApiBibTests {
	private static final String HOST_LMS_CODE = "sierra-bib-api-tests";

	private static final String HARVEST_HOST_LMS_CODE = "sierra-harvest-chunk";
	private static final String HARVEST_HOST = "sierra-harvest-chunk-tests.com";
	private static final String HARVEST_KEY = "harvest-key";
	private static final String HARVEST_SECRET = "harvest-secret";
	private static final String BIBS_PATH = "/iii/sierra-api/v6/bibs";

	// getChunk asks for 500 bibs a page whatever the Host LMS says
	private static final int PAGE_SIZE = 500;

	private static final String UNSTAGED_ALARM = "ILS." + HARVEST_HOST_LMS_CODE + ".SIERRA_HARVEST_UNSTAGED";
	private static final String PAGE_SKIPPED_ALARM = "ILS." + HARVEST_HOST_LMS_CODE + ".SIERRA_HARVEST_PAGE_SKIPPED";
	private static final String ID_RANGE_IGNORED_ALARM = "ILS." + HARVEST_HOST_LMS_CODE + ".SIERRA_HARVEST_ID_RANGE_IGNORED";

	private static final String VIRTUAL_RECORDS_HOST_LMS_CODE = "sierra-virtual-records";
	private static final String VIRTUAL_RECORDS_HOST = "sierra-virtual-records.com";
	private static final String VIRTUAL_RECORDS_KEY = "virtual-records-key";
	private static final String VIRTUAL_RECORDS_SECRET = "virtual-records-secret";

	@Inject
	private SierraApiFixtureProvider sierraApiFixtureProvider;

	@Inject
	private HostLmsFixture hostLmsFixture;
	@Inject
	private ObjectMapper objectMapper;
	@Inject
	private AlarmRepository alarmRepository;

	private SierraBibsAPIFixture sierraBibsAPIFixture;
	private SierraBibsAPIFixture harvestBibsAPIFixture;
	private SierraBibsAPIFixture virtualBibsAPIFixture;
	private MockServerClient mockServerClient;
	private MockSierraV6Host harvestSierra;

	@BeforeAll
	void beforeAll(MockServerClient mockServerClient) {
		final var host = "bib-api-tests.com";
		final var token = "test-token";
		final var baseUrl = "https://" + host;
		final var key = "bib-key";
		final var secret = "bib-secret";

		SierraTestUtils.mockFor(mockServerClient, baseUrl)
			.setValidCredentials(key, secret, token, 3600);

		sierraBibsAPIFixture = sierraApiFixtureProvider.bibs(mockServerClient, host);

		hostLmsFixture.deleteAll();

		hostLmsFixture.createSierraHostLms(HOST_LMS_CODE, key, secret, baseUrl, "item");

		this.mockServerClient = mockServerClient;
		harvestBibsAPIFixture = sierraApiFixtureProvider.bibs(mockServerClient, HARVEST_HOST);

		hostLmsFixture.createSierraHostLms(HARVEST_HOST_LMS_CODE, Map.of("key", HARVEST_KEY,
			"secret", HARVEST_SECRET, "base-url", "https://" + HARVEST_HOST, "ingest", "false"));

		SierraTestUtils.mockFor(mockServerClient, "https://" + VIRTUAL_RECORDS_HOST)
			.setValidCredentials(VIRTUAL_RECORDS_KEY, VIRTUAL_RECORDS_SECRET, "virtual-records-token", 3600);

		virtualBibsAPIFixture = sierraApiFixtureProvider.bibs(mockServerClient, VIRTUAL_RECORDS_HOST);

		hostLmsFixture.createSierraHostLms(VIRTUAL_RECORDS_HOST_LMS_CODE, Map.of("key", VIRTUAL_RECORDS_KEY,
			"secret", VIRTUAL_RECORDS_SECRET, "base-url", "https://" + VIRTUAL_RECORDS_HOST));
	}

	@Test
	void shouldGetSinglePageOfBibs() {
		// Arrange
		final var firstBibId = generateNumericLocalIdAsString();
		final var secondBibId = generateNumericLocalIdAsString();
		final var thirdBibId = generateNumericLocalIdAsString();

		sierraBibsAPIFixture.createGetBibsMockWithQueryStringParameters(
			BibResult.builder()
				.id(firstBibId)
				.build(),
			BibResult.builder()
				.id(secondBibId)
				.build(),
			BibResult.builder()
				.id(thirdBibId)
				.build());

		final var sierraApiClient = hostLmsFixture.createLowLevelSierraClient(HOST_LMS_CODE);

		// Act
		final var response = singleValueFrom(sierraApiClient.bibs(3, 1, "null",
			"null", null, false, null, false,
			List.of("a")));

		// Assert
		assertThat(response, is(notNullValue()));
		assertThat(response.getClass(), is(BibResultSet.class));
		assertThat(response.total(), is(3));

		final var bibIds = response.entries().stream().map(BibResult::id).toList();

		assertThat(bibIds, contains(firstBibId, secondBibId, thirdBibId));
	}

	@Test
	void resumesDeltaHarvestAfterTheLastBibReadWithOriginalDateFilter() {
		final var since = "2026-11-20T10:00:35";
		final var checkpoint = JsonNode.from(Map.of("offset", 0, "updatedDate", Map.of("fromDate", since)));
		final var firstPageIds = IntStream.rangeClosed(1, 500).mapToObj(Integer::toString).toList();
		sierraBibsAPIFixture.mockHarvestPage(since, null, firstPageIds);
		sierraBibsAPIFixture.mockHarvestPage(since, 500L, List.of("501"));

		final var client = (SierraLmsClient) hostLmsFixture.createClient(HOST_LMS_CODE);
		final var first = singleValueFrom(client.getChunk(Optional.of(checkpoint)));
		final var next = singleValueFrom(client.getChunk(Optional.of(first.getCheckpoint())));

		assertThat(next.getData().stream().map(SourceRecord::getRemoteId).toList(), contains("501"));
	}

	@Test
	void shouldCreateBib() {
		// Arrange
		final var fixedFields = Map.of(31, FixedField.builder().label("suppress").value("n").build());

		final var bibPatch = BibPatch.builder()
			.fixedFields(fixedFields)
			.authors(List.of("John Smith"))
			.titles(List.of("The Book of John"))
			.build();

		sierraBibsAPIFixture.createPostBibsMock(bibPatch, 7916922);

		final var sierraApiClient = hostLmsFixture.createLowLevelSierraClient(HOST_LMS_CODE);

		// Act
		var response = singleValueFrom(sierraApiClient.bibs(bibPatch));

		// Assert
		assertThat(response, is(notNullValue()));
		assertThat(response.getClass(), is(LinkResult.class));
		assertThat(response.getLink(), is("https://sandbox.iii.com/iii/sierra-api/v6/bibs/7916922"));
	}

	@Test
	void aWalkCarriesOnFromWhereItsLastPageEnded() {
		// Arrange
		final var harvestClient = resetHarvestSierra();
		mockPage(0, bibs(1, PAGE_SIZE));
		mockPageAfter(PAGE_SIZE, bibs(PAGE_SIZE + 1, 10));

		// Act
		final var first = singleValueFrom(harvestClient.getChunk(Optional.empty()));
		final var last = singleValueFrom(harvestClient.getChunk(Optional.of(first.getCheckpoint())));

		// Assert
		assertThat(first.isLastChunk(), is(false));
		assertThat(last.isLastChunk(), is(true));
		assertThat(last.getData().size(), is(10));
	}

	@Test
	void aDeltaRunAsksSierraOnlyForBibsChangedSinceItsWindowOpened() {
		// Arrange
		final var harvestClient = resetHarvestSierra();
		final var deltaCheckpoint = jsonNode("""
			{ "updatedDate": { "fromDate": "2026-11-20T10:00:00" } }""");

		harvestSierra.whenRequest(req -> req.withPath(BIBS_PATH)
				.withQueryStringParameter("updatedDate", "\\[2026-11-20T10:00.*"))
			.respond(bibs(1, 10));

		// Act
		final var chunk = singleValueFrom(harvestClient.getChunk(Optional.of(deltaCheckpoint)));

		// Assert
		assertThat(chunk.getData().size(), is(10));
	}

	@Test
	void aDeltaRunAsksSierraForBibsChangedOnLaterDaysToo() {
		// Arrange
		final var harvestClient = resetHarvestSierra();
		final var deltaCheckpoint = jsonNode("""
			{ "updatedDate": { "fromDate": "2026-11-20T10:00:00" } }""");

		harvestSierra.whenRequest(req -> req.withPath(BIBS_PATH)
				.withQueryStringParameter("updatedDate", "\\[2026-11-20T10:00:00Z,\\]"))
			.respond(bibs(1, 10));

		// Act
		final var chunk = singleValueFrom(harvestClient.getChunk(Optional.of(deltaCheckpoint)));

		// Assert
		assertThat(chunk.getData().size(), is(10));
	}

	@Test
	void aBibEditedDuringAWalkIsInTheNextDeltaWindow() {
		// Arrange
		final var harvestClient = resetHarvestSierra();
		mockPage(0, bibs(1, PAGE_SIZE));
		mockPageAfter(PAGE_SIZE, bibs(PAGE_SIZE + 1, 10));

		// Act - a bib on the first page is edited before the walk reaches its last page
		final var first = singleValueFrom(harvestClient.getChunk(Optional.empty()));
		final var editedDuringWalk = Instant.now();
		final var last = singleValueFrom(harvestClient.getChunk(Optional.of(first.getCheckpoint())));

		// Assert
		assertThat(first.isLastChunk(), is(false));
		assertThat(last.isLastChunk(), is(true));

		final var walkStartedAt = checkpointOf(first).getWalkStartedAt();
		final var nextWindow = windowStartOf(last);

		assertThat(walkStartedAt, is(notNullValue()));
		assertThat("The next delta must include a bib edited after the walk began",
			nextWindow.isBefore(editedDuringWalk), is(true));
		assertThat("The next window opens ten minutes before the walk began",
			nextWindow, is(walkStartedAt.minus(Duration.ofMinutes(10))));
	}

	@Test
	void aDeltaWalkResumedFromAnOlderCheckpointReReadsItsWindow() {
		final var harvestClient = resetHarvestSierra();

		// Arrange - as releases before walkStartedAt wrote it, part way through a delta
		final var olderCheckpoint = jsonNode("""
			{ "limit": 500, "offset": 500, "fields": [ "id", "updatedDate" ],
			  "updatedDate": { "fromDate": "2026-11-20T10:00:00" } }""");

		mockPage(PAGE_SIZE, bibs(PAGE_SIZE + 1, 10));

		// Act
		final var last = singleValueFrom(harvestClient.getChunk(Optional.of(olderCheckpoint)));

		// Assert
		assertThat(last.isLastChunk(), is(true));
		assertThat(last.getData().size(), is(10));
		assertThat("The walk began no earlier than its window, so the next delta re-reads it",
			windowStartOf(last), is(LocalDateTime.of(2026, 11, 20, 9, 50).toInstant(ZoneOffset.UTC)));
	}

	@Test
	void aHarvestThatEndsOnAFullPageSavesTheNextDeltaWindow() {
		final var harvestClient = resetHarvestSierra();

		// Arrange - the catalogue ends exactly on a page boundary, so Sierra answers 107 next
		mockPage(0, bibs(1, PAGE_SIZE));
		harvestBibsAPIFixture.mockNoBibsAfterId(PAGE_SIZE);

		// Act
		final var first = singleValueFrom(harvestClient.getChunk(Optional.empty()));
		final var last = singleValueFrom(harvestClient.getChunk(Optional.of(first.getCheckpoint())));

		// Assert - the job runner saves the checkpoint of every chunk emitted, and only those
		assertThat("An empty page must still emit a chunk carrying a checkpoint", last, is(notNullValue()));
		assertThat(last.isLastChunk(), is(true));
		assertThat(last.getData().size(), is(0));

		final var next = checkpointOf(last);

		assertThat("The next run starts a delta rather than asking for the same page again",
			next.getUpdatedDate(), is(notNullValue()));
		assertThat(next.getOffset(), is(nullValue()));
	}

	@Test
	void aBibWithoutAnIdRaisesAnAlarmForTheHostLms() {
		// Arrange
		final var harvestClient = resetHarvestSierra();
		mockPage(0, okJson("""
			{ "total": 3, "start": 0, "entries": [
			  { "id": "1", "deleted": false }, { "deleted": false }, { "id": "3", "deleted": false } ] }"""));

		// Act
		final var chunk = singleValueFrom(harvestClient.getChunk(Optional.empty()));

		// Assert
		assertThat(chunk.getData().stream().map(SourceRecord::getRemoteId).toList(), contains("1", "3"));

		final var alarm = singleValueFrom(alarmRepository.findByCode(UNSTAGED_ALARM));

		assertThat("The bib the walk moved past must be reported", alarm, is(notNullValue()));
		assertThat(alarm.getAlarmDetails().get("bibsWithoutId"),
			is(List.of("1 at offset 0 of the full harvest")));
	}

	@Test
	void aPageSierraKeepsAnsweringWithoutEntriesIsSkippedOnTheThirdRunWithAnAlarm() {
		// Arrange
		final var harvestClient = resetHarvestSierra();
		mockPage(0, okJson("""
			{ "total": 500, "start": 0 }"""));
		mockPage(PAGE_SIZE, bibs(PAGE_SIZE + 1, 10));

		// Act - one call per scheduled run
		final var firstRun = singleValueFrom(harvestClient.getChunk(Optional.empty()));
		final var secondRun = singleValueFrom(harvestClient.getChunk(Optional.of(firstRun.getCheckpoint())));
		final var thirdRun = singleValueFrom(harvestClient.getChunk(Optional.of(secondRun.getCheckpoint())));
		final var afterSkip = singleValueFrom(harvestClient.getChunk(Optional.of(thirdRun.getCheckpoint())));

		// Assert
		assertThat("Each failed run saves a checkpoint and ends", firstRun.isLastChunk(), is(true));
		assertThat(checkpointOf(firstRun).getOffset(), is(0));
		assertThat(checkpointOf(secondRun).getOffset(), is(0));
		assertThat(firstRun.getData().size(), is(0));

		assertThat("The third failure moves past the page", checkpointOf(thirdRun).getOffset(), is(PAGE_SIZE));
		assertThat(afterSkip.getData().size(), is(10));

		final var alarm = singleValueFrom(alarmRepository.findByCode(PAGE_SKIPPED_ALARM));

		assertThat(alarm, is(notNullValue()));
		assertThat(alarm.getAlarmDetails().get("skippedPages"),
			is(List.of("500 bibs at offset 0 of the full harvest")));
	}

	@Test
	void aBibAddedBelowTheCursorBetweenPagesIsNotHarvestedTwice() {
		final var harvestClient = resetHarvestSierra();

		// Arrange - after the first page, a new bib pushes every later bib one place down the list
		mockPage(0, bibs(1, PAGE_SIZE));
		mockPage(PAGE_SIZE, bibs(PAGE_SIZE, 10));
		mockPageAfter(PAGE_SIZE, bibs(PAGE_SIZE + 1, 10));

		// Act
		final var harvested = walk(harvestClient);

		// Assert
		assertThat(harvested, hasSize(PAGE_SIZE + 10));
		assertThat("No bib is harvested twice", Set.copyOf(harvested), hasSize(harvested.size()));
	}

	@Test
	void aBibLeavingTheListBetweenPagesDoesNotHideTheBibAfterIt() {
		final var harvestClient = resetHarvestSierra();

		// Arrange - after the first page, a bib on it leaves the list and every later bib moves up one place
		mockPage(0, bibs(1, PAGE_SIZE));
		mockPage(PAGE_SIZE, bibs(PAGE_SIZE + 2, 10));
		mockPageAfter(PAGE_SIZE, bibs(PAGE_SIZE + 1, 10));

		// Act
		final var harvested = walk(harvestClient);

		// Assert
		assertThat(harvested, hasItem(String.valueOf(PAGE_SIZE + 1)));
		assertThat(harvested, hasSize(PAGE_SIZE + 10));
	}

	@Test
	void aDeltaPageAsksForItsWindowAndOnlyTheBibsAfterTheLastOneRead() {
		final var harvestClient = resetHarvestSierra();

		// Arrange - Sierra applies both filters: bibs changed in the window whose id is past the cursor
		final var deltaCheckpoint = jsonNode("""
			{ "limit": 500, "lastId": 700, "walkStartedAt": "2026-11-20T10:05:00Z",
			  "updatedDate": { "fromDate": "2026-11-20T10:00:00" } }""");

		harvestSierra.whenRequest(req -> req.withPath(BIBS_PATH)
				.withQueryStringParameter("updatedDate", "\\[2026-11-20T10:00:00Z,\\]")
				.withQueryStringParameter("id", "\\[701,\\]"))
			.respond(bibs(701, 10));

		// Act
		final var chunk = singleValueFrom(harvestClient.getChunk(Optional.of(deltaCheckpoint)));

		// Assert
		assertThat(chunk.getData().size(), is(10));
		assertThat(chunk.isLastChunk(), is(true));
	}

	@Test
	void aWalkResumedFromAnOffsetCheckpointCarriesOnByIdAfterOnePage() {
		final var harvestClient = resetHarvestSierra();

		// Arrange - as releases before keyset paging wrote it, part way through a full harvest
		final var offsetCheckpoint = jsonNode("""
			{ "limit": 500, "offset": 500, "walkStartedAt": "2026-11-20T10:00:00Z" }""");

		mockPage(PAGE_SIZE, bibs(PAGE_SIZE + 1, PAGE_SIZE));
		mockPageAfter(2 * PAGE_SIZE, bibs(2 * PAGE_SIZE + 1, 10));

		// Act
		final var resumed = singleValueFrom(harvestClient.getChunk(Optional.of(offsetCheckpoint)));
		final var last = singleValueFrom(harvestClient.getChunk(Optional.of(resumed.getCheckpoint())));

		// Assert
		assertThat(checkpointOf(resumed).getOffset(), is(nullValue()));
		assertThat(checkpointOf(resumed).getLastId(), is((long) 2 * PAGE_SIZE));
		assertThat(last.getData().size(), is(10));
	}

	@Test
	void aVirtualBibIsUsedOnceSierraCanReadItBack() {
		final var title = "Readable virtual bib";

		virtualBibsAPIFixture.createPostBibsMock(bibPatch(title), 7_300_101);

		final var bibId = singleValueFrom(virtualRecordsClient().createBib(bib(title)));

		assertThat(bibId, is("7300101"));
	}

	@Test
	void aVirtualBibTheKeyMayNotReadIsUsedUnconfirmed() {
		final var title = "Virtual bib the key may not read";

		virtualBibsAPIFixture.createPostBibsMockThatTheKeyMayNotRead(bibPatch(title), 7_300_103);

		final var bibId = singleValueFrom(virtualRecordsClient().createBib(bib(title)));

		assertThat(bibId, is("7300103"));
	}

	@Test
	void aSierraThatIgnoresTheIdRangeIsWalkedByOffsetAgainAndAlarmed() {
		final var harvestClient = resetHarvestSierra();

		// Arrange - asked for the bibs after the first page, this Sierra answers the first page again
		mockPage(0, bibs(1, PAGE_SIZE));
		mockPageAfter(PAGE_SIZE, bibs(1, PAGE_SIZE));
		mockPage(PAGE_SIZE, bibs(PAGE_SIZE + 1, 10));

		// Act
		final var first = singleValueFrom(harvestClient.getChunk(Optional.empty()));
		final var repeated = singleValueFrom(harvestClient.getChunk(Optional.of(first.getCheckpoint())));
		final var last = singleValueFrom(harvestClient.getChunk(Optional.of(repeated.getCheckpoint())));

		// Assert
		assertThat(checkpointOf(repeated).getLastId(), is(nullValue()));
		assertThat(checkpointOf(repeated).getOffset(), is(PAGE_SIZE));
		assertThat(last.getData().size(), is(10));
		assertThat(singleValueFrom(alarmRepository.findByCode(ID_RANGE_IGNORED_ALARM)), is(notNullValue()));
	}

	@Test
	void aSierraThatIgnoresTheIdRangeIsWalkedByOffsetToTheEnd() {
		final var harvestClient = resetHarvestSierra();

		// Arrange - asked for any id range, this Sierra answers the first page
		mockPage(0, bibs(1, PAGE_SIZE));
		mockPage(PAGE_SIZE, bibs(PAGE_SIZE + 1, PAGE_SIZE));
		mockPage(2 * PAGE_SIZE, bibs(2 * PAGE_SIZE + 1, 10));
		harvestSierra.whenRequest(req -> req.withPath(BIBS_PATH)
				.withQueryStringParameter("id", "\\[\\d+,\\]"))
			.respond(bibs(1, PAGE_SIZE));

		// Act - bounded, so a walk that never ends fails rather than hangs
		final var chunks = new ArrayList<SourceRecordImportChunk>();
		Optional<JsonNode> checkpoint = Optional.empty();

		while (chunks.size() < 8 && (chunks.isEmpty() || !chunks.getLast().isLastChunk())) {
			final var chunk = singleValueFrom(harvestClient.getChunk(checkpoint));
			chunks.add(chunk);
			checkpoint = Optional.of(chunk.getCheckpoint());
		}

		// Assert - the first page, the first page again, then offset pages to the end
		assertThat("The walk reaches the last, short page", chunks.getLast().isLastChunk(), is(true));
		assertThat(chunks.getLast().getData().size(), is(10));
		assertThat(chunks.size(), is(4));

		final var afterFirstOffsetPage = checkpointOf(chunks.get(2));

		assertThat(afterFirstOffsetPage.getLastId(), is(nullValue()));
		assertThat(afterFirstOffsetPage.getOffset(), is(2 * PAGE_SIZE));
	}

	@Test
	void aVirtualBibSierraCannotReadBackFailsBeforeAnyItemIsAttachedToIt() {
		final var title = "Unreadable virtual bib";

		virtualBibsAPIFixture.createPostBibsMockThatNeverReadsBack(bibPatch(title), 7_300_102);

		final var error = assertThrows(RuntimeException.class,
			() -> singleValueFrom(virtualRecordsClient().createBib(bib(title))));

		assertThat(error.getMessage(), containsString("created bib 7300102 but it could not be read back"));
	}

	@Test
	void aBibCreateAnsweredWithALinkThatIsNotABibFails() {
		final var title = "Virtual bib with a strange link";

		virtualBibsAPIFixture.createPostBibsMockReturningLink(bibPatch(title),
			"https://sandbox.iii.com/iii/sierra-api/v6/bibs/not-a-bib");

		final var error = assertThrows(RuntimeException.class,
			() -> singleValueFrom(virtualRecordsClient().createBib(bib(title))));

		assertThat(error.getMessage(), containsString("\"not-a-bib\", which is not a bib id"));
		virtualBibsAPIFixture.verifyGetBibNeverMade("not-a-bib");
	}

	@Test
	void cleanupSucceedsForAVirtualBibSierraNoLongerHas() {
		virtualBibsAPIFixture.mockDeleteBibAlreadyDeleted("7300201");

		assertThat(singleValueFrom(virtualRecordsClient().deleteBib("7300201")), is("OK"));
	}

	@Test
	void aVirtualBibSierraWillNotDeleteBecauseOfAHoldSaysSoAndWhatToDo() {
		virtualBibsAPIFixture.mockDeleteBibRefusedBecauseOnHold("7300202");
		virtualBibsAPIFixture.mockGetBibHoldCount("7300202", 2);

		final var refusal = assertThrows(SierraRecordOnHoldProblem.class,
			() -> singleValueFrom(virtualRecordsClient().deleteBib("7300202")));

		assertThat(refusal.getTitle(), is("The library's Sierra system (%s) refused to delete bib 7300202 "
			.formatted(VIRTUAL_RECORDS_HOST_LMS_CODE) + "because a hold is still on it (Sierra counts 2 holds on it)"));
		assertThat(refusal.getDetail(), is("In Sierra, find and cancel the hold on bib 7300202, then run "
			+ "this request's cleanup again. Or delete bib 7300202 in Sierra by hand."));
	}

	// MockServer is shared by the class, so a harvest test clears only the harvest Sierra's expectations
	private SierraLmsClient resetHarvestSierra() {
		mockServerClient.clear(request().withHeader("host", HARVEST_HOST));

		harvestSierra = SierraTestUtils.mockFor(mockServerClient, "https://" + HARVEST_HOST)
			.setValidCredentials(HARVEST_KEY, HARVEST_SECRET, "harvest-token", 3600);

		singleValueFrom(alarmRepository.delete(UUIDUtils.generateAlarmId(UNSTAGED_ALARM)));
		singleValueFrom(alarmRepository.delete(UUIDUtils.generateAlarmId(PAGE_SKIPPED_ALARM)));
		singleValueFrom(alarmRepository.delete(UUIDUtils.generateAlarmId(ID_RANGE_IGNORED_ALARM)));

		return (SierraLmsClient) hostLmsFixture.createClient(HARVEST_HOST_LMS_CODE);
	}

	private List<String> walk(SierraLmsClient harvestClient) {
		final var first = singleValueFrom(harvestClient.getChunk(Optional.empty()));
		final var second = singleValueFrom(harvestClient.getChunk(Optional.of(first.getCheckpoint())));

		return Stream.concat(first.getData().stream(), second.getData().stream())
			.map(SourceRecord::getRemoteId)
			.toList();
	}

	private void mockPageAfter(int lastId, HttpResponse response) {
		harvestSierra.whenRequest(req -> req.withPath(BIBS_PATH)
				.withQueryStringParameter("id", "\\[%d,\\]".formatted(lastId + 1)))
			.respond(response);
	}

	private void mockPage(int offset, HttpResponse response) {
		harvestSierra.whenRequest(req -> req.withPath(BIBS_PATH)
				.withQueryStringParameter("offset", String.valueOf(offset)))
			.respond(response);
	}

	private static HttpResponse bibs(int firstId, int count) {
		final var entries = IntStream.range(firstId, firstId + count)
			.mapToObj(id -> """
				{ "id": "%d", "updatedDate": "2026-11-20T10:00:00Z", "deleted": false, "suppressed": false }"""
				.formatted(id))
			.collect(joining(","));

		return okJson("""
			{ "total": %d, "start": 0, "entries": [%s] }""".formatted(count, entries));
	}

	private static HttpResponse okJson(String body) {
		return response().withStatusCode(200).withBody(json(body, APPLICATION_JSON));
	}

	private Instant windowStartOf(SourceRecordImportChunk chunk) {
		return checkpointOf(chunk).getUpdatedDate().getFromDate().toInstant(ZoneOffset.UTC);
	}

	private BibParams checkpointOf(SourceRecordImportChunk chunk) {
		try {
			return objectMapper.readValueFromTree(chunk.getCheckpoint(), BibParams.class);
		}
		catch (IOException e) {
			throw new IllegalStateException("Could not read checkpoint", e);
		}
	}

	private JsonNode jsonNode(String json) {
		try {
			return objectMapper.readValue(json, JsonNode.class);
		}
		catch (IOException e) {
			throw new IllegalStateException("Could not parse " + json, e);
		}
	}

	private HostLmsClient virtualRecordsClient() {
		return hostLmsFixture.createClient(VIRTUAL_RECORDS_HOST_LMS_CODE);
	}

	private static Bib bib(String title) {
		return Bib.builder().title(title).author("Virtual Author").build();
	}

	private static BibPatch bibPatch(String title) {
		return BibPatch.builder()
			.authors(List.of("Virtual Author"))
			.titles(List.of(title))
			.fixedFields(Map.of(31, FixedField.builder().label("suppress").value("n").build()))
			.build();
	}
}
