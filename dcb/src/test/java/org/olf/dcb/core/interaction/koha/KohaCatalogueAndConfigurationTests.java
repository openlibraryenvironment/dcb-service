package org.olf.dcb.core.interaction.koha;

import static java.util.UUID.randomUUID;
import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.allOf;
import static org.hamcrest.Matchers.contains;
import static org.hamcrest.Matchers.containsInAnyOrder;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.empty;
import static org.hamcrest.Matchers.hasEntry;
import static org.hamcrest.Matchers.hasItem;
import static org.hamcrest.Matchers.hasKey;
import static org.hamcrest.Matchers.hasSize;
import static org.hamcrest.Matchers.instanceOf;
import static org.hamcrest.Matchers.is;
import static org.hamcrest.Matchers.not;
import static org.hamcrest.Matchers.notNullValue;
import static org.hamcrest.Matchers.nullValue;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockserver.model.HttpRequest.request;
import static org.mockserver.model.HttpResponse.response;
import static org.mockserver.model.MediaType.TEXT_XML;
import static org.olf.dcb.core.interaction.HostLmsItem.ITEM_AVAILABLE;
import static org.olf.dcb.core.interaction.HostLmsItem.ITEM_LOANED;
import static org.olf.dcb.core.interaction.HostLmsItem.ITEM_MISSING;
import static org.olf.dcb.core.interaction.HostLmsItem.ITEM_ON_HOLDSHELF;
import static org.olf.dcb.core.interaction.HostLmsItem.ITEM_TRANSIT;
import static org.olf.dcb.core.interaction.HostLmsItem.LIBRARY_USE_ONLY;
import static org.olf.dcb.core.interaction.MappingVocabulary.LOCATION;
import static org.olf.dcb.test.MockServerCommonResponses.okJson;
import static org.olf.dcb.test.PublisherUtils.manyValuesFrom;
import static org.olf.dcb.test.PublisherUtils.singleValueFrom;
import static org.olf.dcb.test.matchers.ItemMatchers.hasAgencyCode;
import static org.olf.dcb.test.matchers.ItemMatchers.hasCanonicalItemType;
import static org.olf.dcb.test.matchers.ItemMatchers.hasLocalItemTypeCode;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import io.micrometer.core.instrument.MeterRegistry;
import jakarta.inject.Inject;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Function;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.mockserver.client.MockServerClient;
import org.mockserver.mock.action.ExpectationResponseCallback;
import org.mockserver.model.HttpRequest;
import org.mockserver.model.HttpResponse;
import org.mockserver.verify.VerificationTimes;
import org.olf.dcb.core.interaction.ConfigurationReport;
import org.olf.dcb.core.interaction.CreateItemCommand;
import org.olf.dcb.core.interaction.HostLmsClient;
import org.olf.dcb.core.interaction.HostLmsItem;
import org.olf.dcb.core.interaction.MappingValueCheck.Result;
import org.olf.dcb.core.interaction.MappingVocabulary;
import org.olf.dcb.core.interaction.Patron;
import org.olf.dcb.core.interaction.PingFailure;
import org.olf.dcb.core.interaction.PingResponse;
import org.olf.dcb.core.interaction.PlaceHoldRequestParameters;
import org.olf.dcb.core.interaction.koha.dto.KohaCheckout;
import org.olf.dcb.core.interaction.koha.dto.KohaHoldResponse;
import org.olf.dcb.core.interaction.koha.dto.KohaItem;
import org.olf.dcb.core.interaction.koha.dto.KohaItemType;
import org.olf.dcb.core.interaction.koha.dto.KohaLibrary;
import org.olf.dcb.core.interaction.koha.dto.KohaPatron;
import org.olf.dcb.core.interaction.koha.dto.KohaPatronAuthResponse;
import org.olf.dcb.core.interaction.koha.dto.KohaPatronCategory;
import org.olf.dcb.core.interaction.koha.dto.KohaTransfer;
import org.olf.dcb.core.interaction.shared.NoPatronTypeMappingFoundException;
import org.olf.dcb.core.model.BibRecord;
import org.olf.dcb.core.model.DataAgency;
import org.olf.dcb.core.model.Item;
import org.olf.dcb.core.model.ItemStatusCode;
import org.olf.dcb.core.model.Location;
import org.olf.dcb.core.model.PatronIdentity;
import org.olf.dcb.dataimport.job.model.SourceRecord;
import org.olf.dcb.test.AgencyFixture;
import org.olf.dcb.test.HostLmsFixture;
import org.olf.dcb.test.ReferenceValueMappingFixture;
import org.slf4j.LoggerFactory;
import org.zalando.problem.ThrowableProblem;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import reactor.test.StepVerifier;
import services.k_int.test.mockserver.MockServerMicronautTest;

/**
 * The Koha adapter's catalogue, mapping and configuration calls against MockServer: items,
 * mappings, the OAI sweep, OPAC visibility, the configuration report, ping, tokens and credentials
 * in logs. One class, so one application context.
 */
@MockServerMicronautTest
class KohaCatalogueAndConfigurationTests {
	/**
	 * How a Koha item's state reaches the tracker.
	 * <p>
	 * Koha has no item status column: lost and withdrawn are flags on the item, and on loan,
	 * in transit and on the hold shelf exist only as a checkout, a transfer and a waiting hold.
	 * The tracker's transitions fire on LOANED, TRANSIT, HOLDSHELF and AVAILABLE, so each
	 * has to be read from the object that carries it.
	 */
	@Nested
	class KohaGetItemTests {
		private static final String KOHA_HOST_LMS_CODE = "koha-host-lms";
		private static final String KOHA_HOST = "fake-koha";
		private static final String BIBLIO_ID = "4001";
		private static final String ITEM_ID = "55";
		private static final String DCB_HOLD_ID = "601";
		private static final long VIRTUAL_PATRON_ID = 90L;
		private static final long ANONYMOUS_PATRON_ID = 1L;

		@Inject
		private HostLmsFixture hostLmsFixture;

		private MockKohaFixture mockKohaFixture;
		private HostLmsClient client;

		@BeforeEach
		void beforeEach(MockServerClient mockServerClient) {
			mockServerClient.reset();
			hostLmsFixture.deleteAll();

			hostLmsFixture.createKohaHostLms(KOHA_HOST_LMS_CODE, "https://" + KOHA_HOST);
			mockKohaFixture = new MockKohaFixture(mockServerClient, KOHA_HOST);
			client = hostLmsFixture.createClient(KOHA_HOST_LMS_CODE);
		}

		@Test
		void shouldReportAnItemOnTheShelfAsAvailable() {
			mockKohaFixture.mockItemCirculation(BIBLIO_ID, ITEM_ID, item().build());

			final var item = getItem();

			assertThat(item.getStatus(), is(ITEM_AVAILABLE));
			assertThat(item.getBarcode(), is("item-barcode"));
			assertThat(item.getBibId(), is(BIBLIO_ID));
			assertThat(item.getDueDate(), is(nullValue()));

			mockKohaFixture.verifyItemCirculationRead(BIBLIO_ID, ITEM_ID);
		}

		@Test
		void shouldReportAnItemOnLoanWithItsDueDateAndRenewals() {
			// SupplierRenewalTransition fires when the borrower's renewal count rises, and the
			// count lives on the checkout since Koha 23.11, not on the item
			mockKohaFixture.mockItemCirculation(BIBLIO_ID, ITEM_ID, item()
				.checkedOutDate("2026-10-01")
				.checkout(KohaCheckout.builder()
					.checkoutId(7L)
					.dueDate("2026-10-29T23:59:00Z")
					.renewalsCount(2)
					.build())
				.build());

			final var item = getItem();

			assertThat(item.getStatus(), is(ITEM_LOANED));
			assertThat(item.getDueDate(), is(Instant.parse("2026-10-29T23:59:00Z")));
			assertThat(item.getRenewalCount(), is(2));
		}

		@Test
		void shouldNotCountKohasLifetimeHoldTallyAsAHold() {
			// holds_count is how many times the item has ever been held, which the virtual
			// patron's own hold is part of; counting it stopped renewals on every Koha loan
			mockKohaFixture.mockItemCirculation(BIBLIO_ID, ITEM_ID, item()
				.holdCount(3)
				.checkedOutDate("2026-10-01")
				.checkout(KohaCheckout.builder().checkoutId(7L).dueDate("2026-10-29T23:59:00Z").build())
				.build());

			assertThat(getItem().getHoldCount(), is(0));
		}

		@Test
		void shouldCountAFirstHoldOnALentItemAsSomeoneWaiting() {
			mockKohaFixture.mockItemCirculation(BIBLIO_ID, ITEM_ID, item()
				.holdCount(3)
				.checkedOutDate("2026-10-01")
				.checkout(KohaCheckout.builder().checkoutId(7L).dueDate("2026-10-29T23:59:00Z").build())
				.firstHold(KohaHoldResponse.builder().holdId(602L).patronId(13L).build())
				.build());

			assertThat(getItem().getHoldCount(), is(1));
		}

		@Test
		void shouldReportAnItemSentToAnotherBranchAsInTransit() {
			mockKohaFixture.mockItemCirculation(BIBLIO_ID, ITEM_ID, item()
				.transfer(KohaTransfer.builder()
					.fromLibraryId("BRANCH-N")
					.toLibraryId("DCB-SHARING")
					.dateSent("2026-10-20T09:00:00Z")
					.build())
				.build());

			assertThat(getItem().getStatus(), is(ITEM_TRANSIT));
		}

		@Test
		void shouldNotReportAnArrivedTransferAsInTransit() {
			mockKohaFixture.mockItemCirculation(BIBLIO_ID, ITEM_ID, item()
				.transfer(KohaTransfer.builder()
					.dateSent("2026-10-20T09:00:00Z")
					.dateArrived("2026-10-21T09:00:00Z")
					.build())
				.build());

			assertThat(getItem().getStatus(), is(ITEM_AVAILABLE));
		}

		@Test
		void shouldNotReportARequestedButUnsentTransferAsInTransit() {
			mockKohaFixture.mockItemCirculation(BIBLIO_ID, ITEM_ID, item()
				.transfer(KohaTransfer.builder().toLibraryId("DCB-SHARING").build())
				.build());

			assertThat(getItem().getStatus(), is(ITEM_AVAILABLE));
		}

		@Test
		void shouldReportAnItemWithAWaitingHoldAsOnTheHoldShelf() {
			// HandleBorrowerItemOnHoldShelf waits for this: staff checked the virtual item in
			// at the pickup branch and Koha trapped the patron's hold
			mockKohaFixture.mockItemCirculation(BIBLIO_ID, ITEM_ID, item()
				.firstHold(KohaHoldResponse.builder().holdId(77L).status("W").build())
				.build());

			assertThat(getItem().getStatus(), is(ITEM_ON_HOLDSHELF));
		}

		@Test
		void shouldReportALostItemAsMissing() {
			mockKohaFixture.mockItemCirculation(BIBLIO_ID, ITEM_ID, item().lostStatus(1).build());

			assertThat(getItem().getStatus(), is(ITEM_MISSING));
		}

		@Test
		void shouldReportAWithdrawnItemAsMissing() {
			mockKohaFixture.mockItemCirculation(BIBLIO_ID, ITEM_ID, item().withdrawn(1).build());

			assertThat(getItem().getStatus(), is(ITEM_MISSING));
		}

		@Test
		void shouldReportANotForLoanItemAsLibraryUseOnlyRatherThanMissing() {
			// MISSING would strand a request in LOANED once the patron returned the item, as
			// the renewal-prevention path found
			mockKohaFixture.mockItemCirculation(BIBLIO_ID, ITEM_ID, item()
				.effectiveNotForLoanStatus(1)
				.build());

			assertThat(getItem().getStatus(), is(LIBRARY_USE_ONLY));
		}

		@Test
		void shouldReportAnItemKohaNoLongerHasAsMissing() {
			mockKohaFixture.mockItemCirculation(BIBLIO_ID, ITEM_ID);

			final var item = getItem();

			assertThat(item.getStatus(), is(ITEM_MISSING));
			assertThat(item.getLocalId(), is(ITEM_ID));
		}

		@Test
		void shouldFindTheBiblioWhenTheCallerDoesNotKnowIt() {
			mockKohaFixture.mockItem(item().build());
			mockKohaFixture.mockItemCirculation(BIBLIO_ID, ITEM_ID, item()
				.checkout(KohaCheckout.builder().dueDate("2026-10-29T23:59:00Z").build())
				.build());

			final var item = client.getItem(HostLmsItem.builder().localId(ITEM_ID).build()).block();

			assertThat(item.getStatus(), is(ITEM_LOANED));
			mockKohaFixture.verifyItemCirculationRead(BIBLIO_ID, ITEM_ID);
		}

		@Test
		void shouldReadADueDateCarryingAnOffset() {
			// Koha renders dates in the library's zone; the instant is what the tracker compares
			mockKohaFixture.mockItemCirculation(BIBLIO_ID, ITEM_ID, item()
				.checkout(KohaCheckout.builder().dueDate("2026-10-29T23:59:00+01:00").build())
				.build());

			final var item = getItem();

			assertThat(item.getStatus(), is(ITEM_LOANED));
			assertThat(item.getDueDate(), is(Instant.parse("2026-10-29T22:59:00Z")));
		}

		@Test
		void aLentCopyNowOnLoanToAnotherPatronIsBackWithItsOwner() {
			// Home and out again before tracking saw it on the shelf: RETURN_TRANSIT completes only
			// on an available copy, and this one would never have read so
			mockKohaFixture.mockItemCirculation(BIBLIO_ID, ITEM_ID, item()
				.checkedOutDate("2026-11-20")
				.checkout(KohaCheckout.builder().checkoutId(8L).patronId(13L).dueDate("2026-12-11T23:59:00Z").build())
				.build());
			dcbHoldEnded(VIRTUAL_PATRON_ID);

			final var item = getItemForDcbHold();

			assertThat(item.getStatus(), is(ITEM_AVAILABLE));
			assertThat(item.getRawStatus(), is("BACK_WITH_OWNER"));
		}

		@Test
		void aCopyOnLoanToAnotherPatronIsStillReadWhenDcbsHoldCannotBe() {
			// Whether DCB's hold ended only refines the answer: a failed hold read must not fail the item
			mockKohaFixture.mockItemCirculation(BIBLIO_ID, ITEM_ID, item()
				.checkedOutDate("2026-11-20")
				.checkout(KohaCheckout.builder().checkoutId(8L).patronId(13L).dueDate("2026-12-11T23:59:00Z").build())
				.build());
			mockKohaFixture.mockHoldServerError(DCB_HOLD_ID);

			final var item = getItemForDcbHold();

			assertThat(item.getStatus(), is(ITEM_LOANED));
		}

		@Test
		void aLentCopyWaitingForAnotherPatronIsBackWithItsOwner() {
			mockKohaFixture.mockItemCirculation(BIBLIO_ID, ITEM_ID, item()
				.firstHold(KohaHoldResponse.builder().holdId(602L).patronId(13L).status("W").build())
				.build());
			dcbHoldEnded(VIRTUAL_PATRON_ID);

			assertThat(getItemForDcbHold().getStatus(), is(ITEM_AVAILABLE));
		}

		@Test
		void aCopyOnLoanToDcbsVirtualPatronStaysOnLoanWhenKohaHasAnonymisedTheHold() {
			// A patron whose privacy is "never", or batch_anonymise.pl, gives a finished hold to
			// AnonymousPatron: the copy is still in transit to its owner
			mockKohaFixture.mockItemCirculation(BIBLIO_ID, ITEM_ID, item()
				.checkedOutDate("2026-10-29")
				.checkout(KohaCheckout.builder().checkoutId(7L).patronId(VIRTUAL_PATRON_ID).dueDate("2026-11-19T23:59:00Z").build())
				.build());
			dcbHoldEnded(ANONYMOUS_PATRON_ID);

			assertThat(getItemForDcbHold().getStatus(), is(ITEM_LOANED));
		}

		@Test
		void withoutDcbsVirtualPatronTheCopyReadsAsItIs() {
			mockKohaFixture.mockItemCirculation(BIBLIO_ID, ITEM_ID, item()
				.checkedOutDate("2026-11-20")
				.checkout(KohaCheckout.builder().checkoutId(8L).patronId(13L).dueDate("2026-12-11T23:59:00Z").build())
				.build());
			dcbHoldEnded(VIRTUAL_PATRON_ID);

			final var item = client.getItem(HostLmsItem.builder()
					.localId(ITEM_ID)
					.bibId(BIBLIO_ID)
					.localRequestId(DCB_HOLD_ID)
					.build())
				.block();

			assertThat(item.getStatus(), is(ITEM_LOANED));
		}

		@Test
		void whileDcbsHoldIsOpenTheCopyReadsAsItIs() {
			// A copy a local patron borrowed before staff pulled DCB's hold is not "back"
			mockKohaFixture.mockItemCirculation(BIBLIO_ID, ITEM_ID, item()
				.checkedOutDate("2026-10-20")
				.checkout(KohaCheckout.builder().checkoutId(8L).patronId(13L).dueDate("2026-11-10T23:59:00Z").build())
				.build());
			mockKohaFixture.mockHold(KohaHoldResponse.builder().holdId(Long.valueOf(DCB_HOLD_ID))
				.patronId(VIRTUAL_PATRON_ID).itemId(Long.valueOf(ITEM_ID)).build());

			assertThat(getItemForDcbHold().getStatus(), is(ITEM_LOANED));
		}

		private void dcbHoldEnded(long patronId) {
			mockKohaFixture.replaceHoldWithOldHold(KohaHoldResponse.builder()
				.holdId(Long.valueOf(DCB_HOLD_ID)).patronId(patronId).itemId(Long.valueOf(ITEM_ID)).status("F").build());
		}

		private HostLmsItem getItemForDcbHold() {
			return client.getItem(HostLmsItem.builder()
					.localId(ITEM_ID)
					.bibId(BIBLIO_ID)
					.localRequestId(DCB_HOLD_ID)
					.localPatronId(String.valueOf(VIRTUAL_PATRON_ID))
					.build())
				.block();
		}

		private HostLmsItem getItem() {
			return client.getItem(HostLmsItem.builder()
					.localId(ITEM_ID)
					.bibId(BIBLIO_ID)
					.build())
				.block();
		}

		private static KohaItem.KohaItemBuilder item() {
			return KohaItem.builder()
				.itemId(Long.valueOf(ITEM_ID))
				.biblioId(Long.valueOf(BIBLIO_ID))
				.externalId("item-barcode")
				.homeLibraryId("BRANCH-N")
				.holdingLibraryId("BRANCH-N")
				.notForLoanStatus(0)
				.effectiveNotForLoanStatus(0)
				.lostStatus(0)
				.withdrawn(0);
		}
	}

	/**
	 * Availability for a title with many copies. Koha answers RESTdefaultPageSize rows (20 by
	 * default) unless asked for a page, so a title held at every branch of a shared Koha was
	 * reported with twenty copies. The read now pages, and stops at a bound.
	 */
	@Nested
	class KohaGetItemsPagingTests {
		private static final String KOHA_HOST_LMS_CODE = "koha-host-lms";
		private static final String KOHA_HOST = "fake-koha";
		private static final String BIBLIO_ID = "4001";

		@Inject
		private HostLmsFixture hostLmsFixture;

		private MockKohaFixture mockKohaFixture;
		private HostLmsClient client;

		@BeforeEach
		void beforeEach(MockServerClient mockServerClient) {
			mockServerClient.reset();
			hostLmsFixture.deleteAll();

			hostLmsFixture.createKohaHostLms(KOHA_HOST_LMS_CODE, "https://" + KOHA_HOST);
			hostLmsFixture.clearRulesetNamesAsTheAdminUiDoes(KOHA_HOST_LMS_CODE);
			mockKohaFixture = new MockKohaFixture(mockServerClient, KOHA_HOST);
			client = hostLmsFixture.createClient(KOHA_HOST_LMS_CODE);
			mockKohaFixture.mockNoActiveHolds();
		}

		@Test
		void shouldReadEveryPageOfATitleHeldAtManyBranches() {
			mockKohaFixture.mockItemsPage(BIBLIO_ID, 1, items(1, 100));
			mockKohaFixture.mockItemsPage(BIBLIO_ID, 2, items(101, 200));
			mockKohaFixture.mockItemsPage(BIBLIO_ID, 3, items(201, 230));

			final var items = client.getItems(bibRecord()).block();

			assertThat(items, hasSize(230));
		}

		@Test
		void shouldStopAtAShortPageWithoutAskingForAnother() {
			mockKohaFixture.mockItemsPage(BIBLIO_ID, 1, items(1, 3));

			assertThat(client.getItems(bibRecord()).block(), hasSize(3));
		}

		@Test
		void shouldStopAtAnEmptyPage() {
			mockKohaFixture.mockItemsPage(BIBLIO_ID, 1, items(1, 100));
			mockKohaFixture.mockItemsPage(BIBLIO_ID, 2);

			assertThat(client.getItems(bibRecord()).block(), hasSize(100));
		}

		@Test
		void shouldStopAtTheBoundRatherThanReadATitleWithoutEnd() {
			for (int page = 1; page <= 6; page++) {
				mockKohaFixture.mockItemsPage(BIBLIO_ID, page, items((page - 1) * 100 + 1, page * 100));
			}

			assertThat(client.getItems(bibRecord()).block(), hasSize(500));
		}

		private static KohaItem[] items(int from, int to) {
			return IntStream.rangeClosed(from, to)
				.mapToObj(number -> KohaItem.builder()
					.itemId((long) number)
					.biblioId(Long.valueOf(BIBLIO_ID))
					.externalId("barcode-" + number)
					.homeLibraryId("BRANCH-" + (number % 60))
					.notForLoanStatus(0)
					.build())
				.toArray(KohaItem[]::new);
		}

		private static BibRecord bibRecord() {
			return BibRecord.builder()
				.id(randomUUID())
				.sourceRecordId(BIBLIO_ID)
				.build();
		}
	}

	/**
	 * How Koha records become DCB records.
	 * <p>
	 * On a shared Koha the branch is the only thing that tells one participating
	 * library from another, so anything that loses it collapses every co-tenant onto
	 * one agency.
	 */
	@Nested
	class KohaMappingTests {
		private static final String KOHA_HOST_LMS_CODE = "koha-mapping";
		private static final String KOHA_HOST = "fake-koha-mapping";
		private static final String BIBLIO_ID = "42";

		@Inject
		private HostLmsFixture hostLmsFixture;
		@Inject
		private AgencyFixture agencyFixture;
		@Inject
		private ReferenceValueMappingFixture referenceValueMappingFixture;

		private MockKohaFixture koha;
		private HostLmsClient client;

		@BeforeEach
		void beforeEach(MockServerClient mockServerClient) {
			mockServerClient.reset();
			agencyFixture.deleteAll();
			referenceValueMappingFixture.deleteAll();
			hostLmsFixture.deleteAll();

			hostLmsFixture.createKohaHostLms(KOHA_HOST_LMS_CODE, "https://" + KOHA_HOST);
			koha = new MockKohaFixture(mockServerClient, KOHA_HOST);
			client = hostLmsFixture.createClient(KOHA_HOST_LMS_CODE);
		}

		@Test
		void shouldMapThePatronsHomeLibrary() {
			// library_id was modelled and used when creating a patron, but never read back.
			// Every Koha patron therefore arrived with no home library code, fell through to
			// the default agency, and on a 60-library Koha every one of them belonged to
			// whichever library happened to be configured there.
			koha.mockPatron(patron().libraryId("BRANCH-NORTH").build());

			final var patron = client.getPatronByLocalId("1234").block();

			assertThat(patron.getLocalHomeLibraryCode(), is("BRANCH-NORTH"));
		}

		@Test
		void shouldReadAPatronWithNoFirstName() {
			koha.mockPatron(patron().firstname(null).surname("Lovelace").build());

			final var patron = client.getPatronByLocalId("1234").block();

			assertThat(patron.getLocalNames(), contains("Lovelace"));
		}

		@Test
		void shouldTolerateAPatronWithNoHomeLibrary() {
			koha.mockPatron(patron().build());

			final var patron = client.getPatronByLocalId("1234").block();

			assertThat(patron.getLocalHomeLibraryCode(), is(nullValue()));
			assertThat(patron.getLocalPatronType(), is("ADULT"));
		}

		@Test
		void shouldReportAnItemKohaHasCheckedOutAsLoaned() {
			final var onLoan = KohaItem.builder()
				.itemId(99L)
				.biblioId(42L)
				.externalId("ITEM-BARCODE")
				.checkedOutDate("2026-09-01T10:00:00Z")
				.build();

			koha.mockItemByBarcode(onLoan);
			koha.mockItem(onLoan);
			koha.mockItemCirculation(BIBLIO_ID, "99", onLoan);

			// Koha leaves every status field at "available" while an item is on loan
			assertThat(client.getItemByBarcode("ITEM-BARCODE").block().getStatus(), is(HostLmsItem.ITEM_LOANED));
			assertThat(client.getItem(HostLmsItem.builder().localId("99").build()).block().getStatus(),
				is(HostLmsItem.ITEM_LOANED));
		}

		@Test
		void shouldOfferAnItemNothingIsHappeningTo() {
			givenItem(item().build());

			final var item = firstItem();

			assertThat(item.getStatus().getCode(), is(ItemStatusCode.AVAILABLE));
			assertThat(item.getIsRequestable(), is(true));
		}

		@Test
		void shouldNotOfferAnItemInTransit() {
			givenItem(item()
				.transfer(KohaTransfer.builder().toLibraryId("BRANCH-SOUTH").dateSent("2026-10-21T09:00:00Z").build())
				.build());

			assertNotRequestable(firstItem());
		}

		@Test
		void shouldNotOfferAnItemWaitingOnTheHoldShelfForAnotherPatron() {
			givenItem(item()
				.firstHold(KohaHoldResponse.builder().holdId(5L).status("W").build())
				.build());

			assertNotRequestable(firstItem());
		}

		@Test
		void shouldNotOfferAnItemWhoseItemTypeIsNotForLoan() {
			// The item's own flag is clear; the item type's is what Koha enforces
			givenItem(item().notForLoanStatus(0).effectiveNotForLoanStatus(1).build());

			assertNotRequestable(firstItem());
		}

		@Test
		void shouldOfferAnItemWithARestrictionKohaStillLends() {
			// Koha refuses a checkout for restricted 1 only
			givenItem(item().restrictedStatus(2).build());

			assertThat(firstItem().getStatus().getCode(), is(ItemStatusCode.AVAILABLE));
		}

		@Test
		void shouldNotOfferAnItemKohaWillNotLendForItsRestriction() {
			givenItem(item().restrictedStatus(1).build());

			assertNotRequestable(firstItem());
		}

		private static void assertNotRequestable(Item item) {
			assertThat(item.getStatus().getCode(), is(ItemStatusCode.UNAVAILABLE));
			assertThat(item.getIsRequestable(), is(false));
		}

		@Test
		void shouldMapTheOwningBranchAsTheItemLocation() {
			// Koha's "location" is a shelving classifier that every branch shares, so using
			// it as the location made location-to-agency mapping impossible on a shared
			// server: either no branch could be identified, or all of them mapped to one.
			givenItem(item()
				.homeLibraryId("BRANCH-NORTH")
				.holdingLibraryId("BRANCH-SOUTH")
				.location("STACKS")
				.build());

			final var item = firstItem();

			assertThat("Location is the owning branch", item.getLocationCode(), is("BRANCH-NORTH"));
			assertThat("Koha's location is the shelving location",
				item.getShelvingLocation(), is("STACKS"));
		}

		@Test
		void shouldFallBackToTheHoldingBranchWhenThereIsNoHomeBranch() {
			givenItem(item()
				.holdingLibraryId("BRANCH-SOUTH")
				.location("STACKS")
				.build());

			assertThat(firstItem().getLocationCode(), is("BRANCH-SOUTH"));
		}

		@Test
		void shouldTolerateAnItemWithNoBranchAtAll() {
			// No branch means no agency, and live availability drops agency-less items. It
			// must not take the rest of the bib's items down with it.
			givenItem(item().location("STACKS").build());

			final var item = firstItem();

			assertThat(item.getLocation(), is(nullValue()));
			assertThat(item.getShelvingLocation(), is("STACKS"));
		}

		@Test
		void shouldTakeTheVolumeFromTheSerialEnumeration() {
			givenItem(item()
				.homeLibraryId("BRANCH-NORTH")
				.serialIssueNumber("Vol. 2")
				.build());

			final var item = firstItem();

			assertThat(item.getRawVolumeStatement(), is("Vol. 2"));
			assertThat(item.getParsedVolumeStatement(), is("v2"));
		}

		@Test
		void shouldCreateTheVirtualItemAtTheBorrowingBranch() {
			// virtual-item-library-code is one value on the Host LMS. On a Koha serving
			// sixty libraries that would land every library's incoming loans at whichever
			// branch was configured, where no patron could collect them.
			createVirtualItem("BRANCH-NORTH");

			koha.verifyCreateItem(BIBLIO_ID,
				"{\"home_library_id\": \"BRANCH-NORTH\", \"holding_library_id\": \"BRANCH-NORTH\"}");
		}

		@Test
		void shouldNameTheLendingLibraryOnTheVirtualItem() {
			// Staff checking the returned copy in have to know where to send it
			referenceValueMappingFixture.defineCanonicalToLocalItemTypeMapping(KOHA_HOST_LMS_CODE, "BKM", "BK");
			koha.mockCreateItem(BIBLIO_ID, KohaItem.builder().itemId(99L).build());

			client.createItem(CreateItemCommand.builder()
				.bibId(BIBLIO_ID)
				.barcode("6565750674")
				.canonicalItemType("BKM")
				.locationCode("LENDING-AGENCY")
				.patronHomeLocation("BRANCH-NORTH")
				.build()).block();

			koha.verifyCreateItem(BIBLIO_ID,
				"{\"internal_notes\": \"Virtual item = created by DCB. Return to LENDING-AGENCY\"}");
		}

		@Test
		void shouldFallBackToTheConfiguredVirtualItemLibrary() {
			// A Host LMS serving one library has nothing per-request to go on
			createVirtualItem(null);

			koha.verifyCreateItem(BIBLIO_ID, "{\"home_library_id\": \"DCB-VIRTUAL\"}");
		}

		@Test
		void shouldCreateTheVirtualPatronAtTheSharingLibrary() {
			// A virtual patron stands for a borrower outside this Koha, which is what the
			// sharing library represents. It used to read default-agency-code, which names
			// one of the co-tenant libraries and bypassed the shared-system guard.
			koha.mockCreatePatron(KohaPatron.builder().patronId(77L).build());

			client.createPatron(Patron.builder()
				.uniqueIds(List.of("unique-id"))
				.localNames(List.of("Ada", "Lovelace"))
				.localPatronType("DCB")
				.localHomeLibraryCode("SOMEWHERE-ELSE")
				.build()).block();

			koha.verifyPatronCreated("{\"library_id\": \"DCB-SHARING\"}");
		}

		@Test
		void shouldGiveTheVirtualPatronTheUniqueIdAsUseridAndNoCard() {
			// Koha caps cardnumber at 32 characters and userid at 75
			final var uniqueId = "1234567890@" + "a".repeat(29);
			koha.mockCreatePatron(KohaPatron.builder().patronId(77L).build());

			client.createPatron(Patron.builder()
				.uniqueIds(List.of(uniqueId))
				.localNames(List.of("Ada", "Lovelace"))
				.localPatronType("DCB")
				.build()).block();

			final var sent = koha.patronCreationSent();
			assertThat(sent, hasEntry("userid", uniqueId));
			assertThat(sent, not(hasKey("cardnumber")));
		}

		@Test
		void shouldCarryTheHomeBarcodeWhereTheStaffSearchFindsItAndNotAsACard() {
			// A pickup desk scans the card the patron carries. As a card number it would also let
			// BASIC/BARCODE+NAME sign in as the virtual patron
			koha.mockCreatePatron(KohaPatron.builder().patronId(77L).build());

			client.createPatron(Patron.builder()
				.uniqueIds(List.of("unique-id"))
				.localNames(List.of("Ada", "Lovelace"))
				.localBarcodes(List.of("2100045", "2100046"))
				.localPatronType("DCB")
				.build()).block();

			final var sent = koha.patronCreationSent();
			assertThat(sent, hasEntry("other_name", "2100045"));
			assertThat(sent, not(hasKey("cardnumber")));
		}

		@Test
		void shouldFindTheVirtualPatronByUserid() {
			final var uniqueId = "1234567890@" + "a".repeat(29);
			koha.mockPatronsByUserid(uniqueId, KohaPatron.builder()
				.patronId(77L)
				.userid(uniqueId)
				.firstname("Borrowing")
				.surname("Patron")
				.libraryId("DCB-SHARING")
				.categoryId("DCB")
				.build());

			final var found = client.findVirtualPatron(org.olf.dcb.core.model.Patron.builder()
				.id(randomUUID())
				.patronIdentities(List.of(PatronIdentity.builder()
					.localId("1234567890")
					.resolvedAgency(DataAgency.builder().code("a".repeat(29)).build())
					.homeIdentity(true)
					.build()))
				.build()).block();

			assertThat(found.getLocalId(), contains("77"));
		}

		@Test
		void shouldReadTheHoldsOfEveryHoldingInOneCall() {
			// A read per copy made a title held at sixty branches of a shared Koha sixty calls to
			// one server, per availability check, per user
			final var holdings = 60;

			koha.mockItemsForBiblio(BIBLIO_ID, IntStream.range(0, holdings)
				.mapToObj(index -> KohaItem.builder()
					.itemId((long) index)
					.biblioId(42L)
					.externalId("barcode-" + index)
					.homeLibraryId("BRANCH-%02d".formatted(index))
					.build())
				.toArray(KohaItem[]::new));

			ActiveHoldsProbe.reset();
			koha.mockActiveHoldsAnsweredBy(ActiveHoldsProbe.class);

			final var items = client.getItems(BibRecord.builder().sourceRecordId(BIBLIO_ID).build()).block();

			assertThat("Every holding is still mapped", items, hasSize(holdings));
			assertThat("One holds read for the title", ActiveHoldsProbe.calls.get(), is(1));
		}

		@Test
		void shouldCountATitleLevelHoldOnEveryCopy() {
			// Koha's patrons mostly hold the title, and any copy may fill it
			koha.mockItemsForBiblio(BIBLIO_ID, copy(1L), copy(2L));
			koha.mockActiveHoldsForBiblio(BIBLIO_ID, KohaHoldResponse.builder().holdId(9L).patronId(13L).build());

			final var items = client.getItems(BibRecord.builder().sourceRecordId(BIBLIO_ID).build()).block();

			assertThat(items.stream().map(Item::getHoldCount).toList(), contains(1, 1));
		}

		@Test
		void shouldCountACopysOwnHoldOnThatCopyAlone() {
			koha.mockItemsForBiblio(BIBLIO_ID, copy(1L), copy(2L));
			koha.mockActiveHoldsForBiblio(BIBLIO_ID, KohaHoldResponse.builder().holdId(9L).patronId(13L).itemId(2L).build());

			final var items = client.getItems(BibRecord.builder().sourceRecordId(BIBLIO_ID).build()).block();

			assertThat(items.stream().filter(item -> item.getLocalId().equals("1")).findFirst().orElseThrow().getHoldCount(), is(0));
			assertThat(items.stream().filter(item -> item.getLocalId().equals("2")).findFirst().orElseThrow().getHoldCount(), is(1));
		}

		@Test
		void shouldFailTheCheckWhenKohaWillNotListHolds() {
			// A copy cannot be shown free of holds that were not read; it used to read as none
			koha.mockItemsForBiblio(BIBLIO_ID, copy(1L));
			koha.mockActiveHoldsUnreadable();

			final var problem = assertThrows(ThrowableProblem.class,
				() -> client.getItems(BibRecord.builder().sourceRecordId(BIBLIO_ID).build()).block());

			assertThat(problem.getTitle(), is("Koha would not say which copies have holds"));
		}

		private static KohaItem copy(long itemId) {
			return KohaItem.builder()
				.itemId(itemId)
				.biblioId(Long.valueOf(BIBLIO_ID))
				.externalId("barcode-" + itemId)
				.homeLibraryId("BRANCH-N")
				.build();
		}

		/** Runs inside the mock server, one invocation per holds read. */
		public static class ActiveHoldsProbe implements ExpectationResponseCallback {
			static final AtomicInteger calls = new AtomicInteger();

			static void reset() {
				calls.set(0);
			}

			@Override
			public HttpResponse handle(HttpRequest request) {
				calls.incrementAndGet();

				return okJson(new Object[0]);
			}
		}

		private void createVirtualItem(String patronHomeLocation) {
			referenceValueMappingFixture.defineCanonicalToLocalItemTypeMapping(KOHA_HOST_LMS_CODE, "BKM", "BK");
			koha.mockCreateItem(BIBLIO_ID, KohaItem.builder().itemId(99L).build());

			client.createItem(CreateItemCommand.builder()
				.bibId(BIBLIO_ID)
				.barcode("6565750674")
				.canonicalItemType("BKM")
				.patronHomeLocation(patronHomeLocation)
				.build()).block();
		}

		private Item firstItem() {
			final var items = client.getItems(BibRecord.builder()
				.sourceRecordId(BIBLIO_ID)
				.build()).block();

			assertThat("Expected exactly one item", items.size(), is(1));

			return items.get(0);
		}

		private void givenItem(KohaItem kohaItem) {
			koha.mockItemsForBiblio(BIBLIO_ID, kohaItem);
			koha.mockNoActiveHolds();
		}

		private static KohaItem.KohaItemBuilder item() {
			return KohaItem.builder()
				.itemId(99L)
				.biblioId(42L)
				.externalId("6565750674");
		}

		private static KohaPatron.KohaPatronBuilder patron() {
			return KohaPatron.builder()
				.patronId(1234L)
				.cardnumber("6747664")
				.firstname("Ada")
				.surname("Lovelace")
				.categoryId("ADULT");
		}
	}

	/**
	 * The configuration a Koha library sets up in DCB Admin before it can lend or borrow:
	 * item type mappings, patron type mappings, location mappings, and pickup locations.
	 * <p>
	 * Unlike {@link KohaMappingTests}, which mocks the mapping services to isolate what the
	 * Koha field mapper produces, this exercises the real reference value mapping lookups
	 * against the database. That is the part a library's own configuration lands in, so it
	 * is the part worth proving: the mappings are keyed by category, context and value, and
	 * a Koha client that asks with the wrong key finds nothing and fails a request with no
	 * indication that the mapping the library carefully entered was simply never consulted.
	 */
	@Nested
	class KohaMappingAndPickupLocationTests {
		private static final String KOHA_HOST_LMS_CODE = "koha-host-lms";
		private static final String KOHA_HOST = "fake-koha";

		private static final String BIBLIO_ID = "4001";

		@Inject
		private HostLmsFixture hostLmsFixture;
		@Inject
		private ReferenceValueMappingFixture referenceValueMappingFixture;
		@Inject
		private AgencyFixture agencyFixture;

		private MockKohaFixture mockKohaFixture;
		private HostLmsClient client;

		@BeforeEach
		void beforeEach(MockServerClient mockServerClient) {
			mockServerClient.reset();

			agencyFixture.deleteAll();
			referenceValueMappingFixture.deleteAll();
			hostLmsFixture.deleteAll();

			hostLmsFixture.createKohaHostLms(KOHA_HOST_LMS_CODE, "https://" + KOHA_HOST);

			mockKohaFixture = new MockKohaFixture(mockServerClient, KOHA_HOST);
			mockKohaFixture.mockNoHoldsUnlessMocked();

			client = hostLmsFixture.createClient(KOHA_HOST_LMS_CODE);
		}

		/**
		 * Item types, Koha to DCB. The mapping is keyed on the Koha itemtype code, and
		 * effective_item_type_id is what Koha resolves for the item, so that is the value
		 * the library's mapping has to be entered against.
		 */
		@Test
		void shouldMapAKohaItemTypeToACanonicalItemType() {
			// Arrange
			referenceValueMappingFixture.defineLocalToCanonicalItemTypeMapping(
				KOHA_HOST_LMS_CODE, "BK", "CIRC");

			mockKohaFixture.mockNoActiveHolds();
			mockKohaFixture.mockItemsForBiblio(BIBLIO_ID, KohaItem.builder()
				.itemId(1L)
				.biblioId(Long.valueOf(BIBLIO_ID))
				.externalId("item-barcode")
				.effectiveItemTypeId("BK")
				.homeLibraryId("BRANCH-N")
				.build());

			// Act
			final var items = singleValueFrom(client.getItems(bibRecord()));

			// Assert
			assertThat(items, contains(allOf(
				hasLocalItemTypeCode("BK"),
				hasCanonicalItemType("CIRC")
			)));
		}

		/**
		 * Item types, DCB to Koha. A virtual item cannot be created without one, so an
		 * unmapped canonical type has to say which mapping is missing rather than fail
		 * somewhere inside Koha.
		 */
		@Test
		void shouldMapACanonicalItemTypeToAKohaItemTypeWhenCreatingAVirtualItem() {
			// Arrange
			referenceValueMappingFixture.defineCanonicalToLocalItemTypeMapping(
				KOHA_HOST_LMS_CODE, "CIRC", "DCB_VIRTUAL");

			mockKohaFixture.mockCreateItem(BIBLIO_ID, KohaItem.builder()
				.itemId(77L)
				.biblioId(Long.valueOf(BIBLIO_ID))
				.externalId("virtual-barcode")
				.itemTypeId("DCB_VIRTUAL")
				.build());

			// Act
			final var item = singleValueFrom(client.createItem(CreateItemCommand.builder()
				.bibId(BIBLIO_ID)
				.barcode("virtual-barcode")
				.canonicalItemType("CIRC")
				.patronHomeLocation("BRANCH-S")
				.build()));

			// Assert
			assertThat("The item Koha created comes back", item.getLocalId(), is("77"));

			mockKohaFixture.verifyCreateItem(BIBLIO_ID, "{\"item_type_id\": \"DCB_VIRTUAL\"}");
		}

		@Test
		void shouldFailToCreateAVirtualItemWhenTheItemTypeIsNotMapped() {
			final var problem = assertThrows(ThrowableProblem.class,
				() -> singleValueFrom(client.createItem(CreateItemCommand.builder()
					.bibId(BIBLIO_ID)
					.barcode("virtual-barcode")
					.canonicalItemType("CIRC")
					.patronHomeLocation("BRANCH-S")
					.build())));

			assertThat("The operator is told which direction of mapping is absent",
				problem.getTitle(),
				is("Unable to find item type mapping from DCB to " + KOHA_HOST_LMS_CODE));
		}

		/**
		 * Patron types, Koha to DCB. Koha patron categories are short codes, not numbers,
		 * so these are reference value mappings - a Koha library that follows Sierra's
		 * numeric range guidance ends up with mappings nothing consults.
		 */
		@Test
		void shouldMapAKohaPatronCategoryToACanonicalPatronType() {
			referenceValueMappingFixture.definePatronTypeMapping(
				KOHA_HOST_LMS_CODE, "AD", "DCB", "ADULT");

			assertThat(singleValueFrom(client.findCanonicalPatronType("AD", "1234")),
				is("ADULT"));
		}

		@Test
		void shouldMapACanonicalPatronTypeToAKohaPatronCategory() {
			referenceValueMappingFixture.definePatronTypeMapping(
				"DCB", "ADULT", KOHA_HOST_LMS_CODE, "AD");

			assertThat(singleValueFrom(client.findLocalPatronType("ADULT")), is("AD"));
		}

		@Test
		void shouldFailWhenAKohaPatronCategoryIsNotMapped() {
			final var error = assertThrows(NoPatronTypeMappingFoundException.class,
				() -> singleValueFrom(client.findCanonicalPatronType("AD", "1234")));

			assertThat(error.getMessage(), allOf(
				containsString("Unable to map patron type \"AD\""),
				containsString(KOHA_HOST_LMS_CODE)));
		}

		/**
		 * Locations to agencies. The Koha value is the <em>branch</em> - home_library_id -
		 * and not Koha's "location", which is a shelving classifier every branch on a
		 * shared server shares. Mapping the shelving location instead produces an item
		 * that either resolves to the wrong library or to none.
		 */
		@Test
		void shouldMapAKohaBranchToAnAgency() {
			// Arrange
			agencyFixture.defineAgency("north-agency", "North Agency",
				hostLmsFixture.findByCode(KOHA_HOST_LMS_CODE));

			referenceValueMappingFixture.defineLocationToAgencyMapping(
				KOHA_HOST_LMS_CODE, "BRANCH-N", "north-agency");

			mockKohaFixture.mockNoActiveHolds();
			mockKohaFixture.mockItemsForBiblio(BIBLIO_ID, KohaItem.builder()
				.itemId(1L)
				.biblioId(Long.valueOf(BIBLIO_ID))
				.externalId("item-barcode")
				.homeLibraryId("BRANCH-N")
				// The shelving location, which must not be what the mapping is keyed on
				.location("STACKS")
				.build());

			// Act
			final var items = singleValueFrom(client.getItems(bibRecord()));

			// Assert
			assertThat(items, contains(hasAgencyCode("north-agency")));
		}

		@Test
		void shouldLeaveAnItemWithoutAnAgencyWhenItsBranchIsNotMapped() {
			mockKohaFixture.mockNoActiveHolds();
			mockKohaFixture.mockItemsForBiblio(BIBLIO_ID, KohaItem.builder()
				.itemId(1L)
				.biblioId(Long.valueOf(BIBLIO_ID))
				.externalId("item-barcode")
				.homeLibraryId("BRANCH-UNMAPPED")
				.build());

			final var items = singleValueFrom(client.getItems(bibRecord()));

			assertThat("An unmapped branch has to leave the item unresolved rather than "
					+ "attribute it to some other library",
				items.get(0).getAgency(), is((Object) null));
		}

		/**
		 * Pickup locations. A pickup location's localId is the Koha branch code, and it is
		 * the only field that carries one - pickupLocationCode holds the pickup Location's
		 * UUID, which Koha's library_id (10 characters) cannot hold.
		 */
		@Test
		void shouldPlaceAHoldAtTheKohaBranchTheLocationNames() {
			// Arrange
			mockKohaFixture.mockPlaceHold(KohaHoldResponse.builder()
				.holdId(501L)
				.itemId(1L)
				.status("placed")
				.pickupLibraryId("BRANCH-N")
				.build());

			final var pickupLocation = Location.builder()
				.id(randomUUID())
				.code("PICKUP-NORTH")
				.name("North Branch")
				.localId("BRANCH-N")
				.build();

			// Act
			final var localRequest = singleValueFrom(client.placeHoldRequestAtPickupAgency(
				holdParameters(pickupLocation)));

			// Assert
			assertThat(localRequest.getLocalId(), is("501"));

			mockKohaFixture.verifyHoldPlaced("{\"pickup_library_id\": \"BRANCH-N\"}");
		}

		@Test
		void shouldReportTheHeldItemsBarcodeKohaDoesNotEcho() {
			// Koha's POST /holds answers with a bare hold - the operation takes no
			// x-koha-embed - so there is no item on the response to read a barcode from.
			// Reading through it failed every Koha hold placement, pickup location or not.
			mockKohaFixture.mockPlaceHold(KohaHoldResponse.builder()
				.holdId(503L)
				.itemId(1L)
				.status("placed")
				.build());

			final var localRequest = singleValueFrom(client.placeHoldRequestAtPickupAgency(
				PlaceHoldRequestParameters.builder()
					.localPatronId("1234")
					.localBibId(BIBLIO_ID)
					.localItemId("1")
					.localItemBarcode("held-item-barcode")
					.pickupLocation(Location.builder()
						.id(randomUUID())
						.code("PICKUP-NORTH")
						.name("North Branch")
						.localId("BRANCH-N")
						.build())
					.patronRequestId(randomUUID().toString())
					.build()));

			assertThat("Downstream tracking needs the barcode, and DCB already knows it",
				localRequest.getRequestedItemBarcode(), is("held-item-barcode"));
		}

		@Test
		void shouldRefuseAPickupLocationWithNoKohaBranch() {
			// Neither the location's UUID, which Koha can only reject, nor the sharing library,
			// where the patron would never find the copy
			mockKohaFixture.mockPlaceHold(KohaHoldResponse.builder()
				.holdId(502L)
				.itemId(1L)
				.status("placed")
				.build());

			final var pickupLocationWithNoLocalId = Location.builder()
				.id(randomUUID())
				.code("PICKUP-NORTH")
				.name("North Branch")
				.build();

			final var problem = assertThrows(ThrowableProblem.class, () -> singleValueFrom(
				client.placeHoldRequestAtPickupAgency(holdParameters(pickupLocationWithNoLocalId))));

			assertThat(problem.getTitle(), is("Pickup location has no Koha branch"));
			assertThat(problem.getDetail(), containsString("PICKUP-NORTH"));
			mockKohaFixture.verifyNoHoldPlaced();
		}

		private PlaceHoldRequestParameters holdParameters(Location pickupLocation) {
			return PlaceHoldRequestParameters.builder()
				.localPatronId("1234")
				.localBibId(BIBLIO_ID)
				.localItemId("1")
				.pickupLocation(pickupLocation)
				// Deliberately the Location's UUID, which is what the request actually carries
				.pickupLocationCode(pickupLocation.getId().toString())
				.patronRequestId(randomUUID().toString())
				.build();
		}

		private BibRecord bibRecord() {
			return BibRecord.builder()
				.id(randomUUID())
				.sourceRecordId(BIBLIO_ID)
				.build();
		}
	}

	@Nested
	class KohaMappingValueCheckTests {
		private static final String KOHA_HOST_LMS_CODE = "koha-mapping-value";
		private static final String KOHA_HOST = "fake-koha-mapping-value";

		@Inject
		private HostLmsFixture hostLmsFixture;

		private MockKohaFixture koha;
		private HostLmsClient client;

		@BeforeEach
		void beforeEach(MockServerClient mockServerClient) {
			mockServerClient.reset();
			hostLmsFixture.deleteAll();

			hostLmsFixture.createKohaHostLms(KOHA_HOST_LMS_CODE, "https://" + KOHA_HOST);
			koha = new MockKohaFixture(mockServerClient, KOHA_HOST);
			client = hostLmsFixture.createClient(KOHA_HOST_LMS_CODE);
		}

		@Test
		void shouldAskKohaForEveryLibraryRatherThanItsDefaultPageOfTwenty() {
			// The expectation answers only a read that asks for every entry
			koha.mockLibraries(KohaLibrary.builder().libraryId("CPL").name("Centerville").build());

			final var check = client.checkMappingValue(LOCATION, "CPL").block();

			assertThat(check.result(), is(Result.PRESENT));
		}

		@Test
		void shouldReportWhyAVocabularyCouldNotBeRead() {
			koha.mockLibrariesUnreadable();

			final var check = client.checkMappingValue(LOCATION, "CPL").block();

			assertThat(check.result(), is(Result.UNKNOWN));
			assertThat(check.detail(), containsString("Could not read LOCATION from " + KOHA_HOST_LMS_CODE));
			assertThat(check.detail(), containsString("Koha API Error"));
		}
	}

	/**
	 * Koha decides each record's status as it lists it, so a change to OpacSuppression,
	 * OpacHiddenItems or OpacHiddenItemsHidesRecord shows in ListIdentifiers without moving any
	 * timestamp an incremental harvest would see.
	 */
	@Nested
	class KohaOaiSweepTests {
		private static final String KOHA_HOST_LMS_CODE = "koha-oai-sweep";
		private static final String KOHA_OPAC_HOST = "fake-koha-opac-sweep";
		private static final String OAI_PATH = "/cgi-bin/koha/oai.pl";

		@Inject
		private HostLmsFixture hostLmsFixture;

		private MockServerClient mockServerClient;
		private KohaOaiPmhIngestSource source;

		@BeforeEach
		void beforeEach(MockServerClient mockServerClient) {
			this.mockServerClient = mockServerClient;
			mockServerClient.reset();
			hostLmsFixture.deleteAll();

			hostLmsFixture.createHarvestingKohaHostLms(KOHA_HOST_LMS_CODE,
				"https://fake-koha-staff-sweep", "https://" + KOHA_OPAC_HOST);
			source = (KohaOaiPmhIngestSource) hostLmsFixture.getIngestSource(KOHA_HOST_LMS_CODE);
		}

		@Test
		void shouldFindHeldBibsKohaNowWithholds() {
			// 4 is listed as deleted: hidden by a preference changed after it was harvested
			mockIdentifiers("1", "2", "3", "deleted:4");

			// 5 is not listed at all
			final var found = singleValueFrom(source.findVanishedRecords(
				Flux.just("1", "2", "4", "5"),
				Flux.just("KOHA-OAI-TEST:1", "KOHA-OAI-TEST:4", "KOHA-OAI-TEST:5")));

			assertThat(found.held(), is(4L));
			assertThat(found.vanished(), is(2L));
			assertThat(found.sample(), containsInAnyOrder("4", "5"));

			final var deletions = manyValuesFrom(found.deletions());

			assertThat(deletions.stream().map(SourceRecord::getRemoteId).toList(),
				containsInAnyOrder("KOHA-OAI-TEST:4", "KOHA-OAI-TEST:5"));
		}

		@Test
		void shouldRemoveTheSameBibTheHarvestCreated() {
			mockIdentifiers("1");

			final var found = singleValueFrom(source.findVanishedRecords(
				Flux.just("4"), Flux.just("KOHA-OAI-TEST:4")));

			final var deletion = singleValueFrom(found.deletions()
				.concatMap(source::convertSourceToIngestRecord));

			assertThat(deletion.getDeleted(), is(true));
			assertThat(deletion.getSourceRecordId(), is("4"));
		}

		@Test
		void shouldFetchOnlyRecordsKohaShowsThatDcbLacks() {
			// 2 is live again after a preference change, and DCB dropped it while it was hidden
			mockIdentifiers("1", "2", "3", "deleted:4");
			mockGetRecord("KOHA-OAI-TEST:2");

			final var recovered = manyValuesFrom(source.findMissingRecords(
				Flux.just("KOHA-OAI-TEST:1", "KOHA-OAI-TEST:3")));

			assertThat(recovered.stream().map(SourceRecord::getRemoteId).toList(),
				containsInAnyOrder("KOHA-OAI-TEST:2"));

			mockServerClient.verify(request().withHeader("host", KOHA_OPAC_HOST)
				.withQueryStringParameter("verb", "GetRecord"), VerificationTimes.once());
		}

		@Test
		void shouldReadTheBiblionumberFromEitherShapeOfId() {
			assertThat(KohaOaiPmhIngestSource.biblionumberOf("KOHA-OAI-TEST:12345").getAsInt(), is(12345));
			assertThat(KohaOaiPmhIngestSource.biblionumberOf("12345").getAsInt(), is(12345));
			assertThat(KohaOaiPmhIngestSource.biblionumberOf("KOHA-OAI-TEST:abc").isPresent(), is(false));
		}

		// An id written "deleted:4" is listed with status="deleted"
		private void mockIdentifiers(String... ids) {
			final var headers = Arrays.stream(ids)
				.map(id -> id.startsWith("deleted:")
					? "<header status=\"deleted\"><identifier>KOHA-OAI-TEST:%s</identifier><datestamp>2026-10-01T00:00:00Z</datestamp></header>"
						.formatted(id.substring("deleted:".length()))
					: "<header><identifier>KOHA-OAI-TEST:%s</identifier><datestamp>2026-10-01T00:00:00Z</datestamp></header>"
						.formatted(id))
				.collect(Collectors.joining());

			mockServerClient
				.when(request().withMethod("GET")
					.withPath(OAI_PATH)
					.withHeader("host", KOHA_OPAC_HOST)
					.withQueryStringParameter("verb", "ListIdentifiers")
					.withQueryStringParameter("metadataPrefix", "marcxml"))
				.respond(response().withStatusCode(200).withBody(
					oaiResponse("ListIdentifiers", "<ListIdentifiers>%s</ListIdentifiers>".formatted(headers)), TEXT_XML));
		}

		private void mockGetRecord(String identifier) {
			mockServerClient
				.when(request().withMethod("GET")
					.withPath(OAI_PATH)
					.withHeader("host", KOHA_OPAC_HOST)
					.withQueryStringParameter("verb", "GetRecord")
					.withQueryStringParameter("identifier", identifier)
					.withQueryStringParameter("metadataPrefix", "marcxml"))
				.respond(response().withStatusCode(200).withBody(oaiResponse("GetRecord", """
					<GetRecord><record><header><identifier>%s</identifier><datestamp>2026-10-01T00:00:00Z</datestamp></header>
					<metadata><record xmlns="http://www.loc.gov/MARC21/slim">
					<leader>00242nam a22000857a 4500</leader>
					<datafield tag="245" ind1=" " ind2=" "><subfield code="a">Visible again</subfield></datafield>
					</record></metadata></record></GetRecord>""".formatted(identifier)), TEXT_XML));
		}

		private static String oaiResponse(String verb, String body) {
			return """
				<?xml version="1.0" encoding="UTF-8"?>
				<OAI-PMH xmlns="http://www.openarchives.org/OAI/2.0/">
				<responseDate>2026-10-22T00:00:00Z</responseDate>
				<request verb="%s" metadataPrefix="marcxml">https://fake-koha-opac-sweep/cgi-bin/koha/oai.pl</request>
				%s
				</OAI-PMH>""".formatted(verb, body);
		}
	}

	/**
	 * A copy the library hides from its own OPAC with OpacHiddenItems is not offered to the
	 * consortium. Koha applies the rules itself on its anonymous public item list.
	 */
	@Nested
	class KohaOpacVisibilityTests {
		private static final String KOHA_HOST_LMS_CODE = "koha-opac-visibility";
		private static final String KOHA_HOST = "fake-koha-opac-visibility";
		private static final String BIBLIO_ID = "77";
		private static final KohaItem SHELVED = item(701L);
		private static final KohaItem HIDDEN = item(702L);

		@Inject
		private HostLmsFixture hostLmsFixture;
		@Inject
		private MeterRegistry meterRegistry;

		private MockKohaFixture koha;

		@BeforeEach
		void beforeEach(MockServerClient mockServerClient) {
			mockServerClient.reset();
			hostLmsFixture.deleteAll();

			koha = new MockKohaFixture(mockServerClient, KOHA_HOST);
			koha.mockItemsForBiblio(BIBLIO_ID, SHELVED, HIDDEN);
			koha.mockNoActiveHolds();
		}

		@Test
		void shouldNotOfferACopyTheOpacHides() {
			koha.replaceOpacVisibleItems(BIBLIO_ID, SHELVED);

			final var items = itemsById(client(Map.of()));

			assertThat(items.get("701").getSuppressed(), is(false));
			assertThat(items.get("702").getSuppressed(), is(true));
		}

		@Test
		void shouldAskAsAnAnonymousOpacUser() {
			// A token would be the API patron, whose category may be exempt from the rules
			final var client = client(Map.of());
			meterRegistry.find("http.client.requests").tag("serviceId", KOHA_HOST)
				.meters().forEach(meterRegistry::remove);

			// Different bibliography IDs must share timers, not accumulate one timer per record.
			for (var biblioId : List.of("78", "79")) {
				final var visible = item(701L);
				visible.setBiblioId(Long.valueOf(biblioId));
				koha.mockItemsForBiblio(biblioId, visible);

				assertThat(client.getItems(BibRecord.builder().sourceRecordId(biblioId).build()).block(), hasSize(1));
				koha.verifyOpacVisibleItemsReadWithoutAToken(biblioId);
			}

			final var timers = meterRegistry.find("http.client.requests").tag("serviceId", KOHA_HOST).timers();
			assertThat(timers.stream().map(timer -> timer.getId().getTag("uri")).distinct().toList(),
				containsInAnyOrder("UNKNOWN", "/api/v1/public/biblios/{biblioId}/items", "/api/v1/biblios/{biblioId}/items"));
			for (var template : List.of("/api/v1/public/biblios/{biblioId}/items", "/api/v1/biblios/{biblioId}/items")) {
				final var operationTimers = timers.stream().filter(timer -> template.equals(timer.getId().getTag("uri"))).toList();
				assertThat(operationTimers, hasSize(1));
				assertThat(operationTimers.getFirst().count(), is(2L));
			}
		}

		@Test
		void shouldFailTheCheckRatherThanOfferCopiesItCannotSeeAreHidden() {
			koha.replaceOpacVisibleItemsRefused(BIBLIO_ID);

			final var client = client(Map.of());
			final var problem = assertThrows(ThrowableProblem.class, () -> itemsById(client));

			assertThat(problem.getTitle(), is("Koha would not say which copies its OPAC hides"));
		}

		@Test
		void shouldOfferEveryCopyWhenTheHostLmsDoesNotHonourOpacHiddenItems() {
			koha.replaceOpacVisibleItems(BIBLIO_ID, SHELVED);

			final var items = itemsById(client(Map.of("honour-opac-hidden-items", "false")));

			assertThat(items.get("702").getSuppressed(), is(false));
			koha.verifyOpacVisibleItemsNeverRead(BIBLIO_ID);
		}

		@Test
		void shouldReportARefusedPublicApiAtSetup() {
			koha.mockItemTypes();
			koha.mockPatronCategories();
			koha.mockLibraries(KohaLibrary.builder().libraryId("DCB-SHARING").pickupLocation(true).build());
			koha.mockNoSystemPreferencesRoute();
			koha.mockPublicLibrariesRefused();

			final var check = check(client(Map.of()).checkConfiguration().block());

			assertThat(check.result(), is(ConfigurationReport.CheckResult.MISSING));
		}

		@Test
		void shouldReportAnOpenPublicApiAtSetup() {
			koha.mockConfigurationLists(KohaLibrary.builder().libraryId("DCB-SHARING").pickupLocation(true).build());

			final var check = check(client(Map.of()).checkConfiguration().block());

			assertThat(check.result(), is(ConfigurationReport.CheckResult.PRESENT));
		}

		private HostLmsClient client(Map<String, Object> extraConfig) {
			hostLmsFixture.createKohaHostLms(KOHA_HOST_LMS_CODE, "https://" + KOHA_HOST, extraConfig);

			return hostLmsFixture.createClient(KOHA_HOST_LMS_CODE);
		}

		private static Map<String, Item> itemsById(HostLmsClient client) {
			final List<Item> items = client.getItems(BibRecord.builder().sourceRecordId(BIBLIO_ID).build()).block();

			return items.stream().collect(Collectors.toMap(Item::getLocalId, Function.identity()));
		}

		private static ConfigurationReport.Check check(ConfigurationReport report) {
			return report.checks().stream()
				.filter(check -> check.setting().equals("honour-opac-hidden-items"))
				.findFirst()
				.orElseThrow();
		}

		private static KohaItem item(long itemId) {
			return KohaItem.builder()
				.itemId(itemId)
				.biblioId(Long.valueOf(BIBLIO_ID))
				.externalId("barcode-" + itemId)
				.homeLibraryId("BRANCH-N")
				.build();
		}
	}

	/**
	 * What the configuration check tells an implementer about a Koha. A pickup location's
	 * localId has to be a branch Koha allows collection from, and the sharing branch is one
	 * such branch, so the report says which branches those are and checks the setting
	 * against them rather than against every branch.
	 */
	@Nested
	class KohaConfigurationReportTests {
		private static final String KOHA_HOST_LMS_CODE = "koha-configuration-report";
		private static final String KOHA_HOST = "fake-koha-configuration-report";
		private static final List<String> PREFERENCES = List.of("AllowHoldPolicyOverride", "IndependentBranches",
			"canreservefromotherbranches", "ItemsDeniedRenewal", "OpacSuppression", "ReservesNeedReturns");

		@Inject
		private HostLmsFixture hostLmsFixture;

		private MockKohaFixture koha;

		@BeforeEach
		void beforeEach(MockServerClient mockServerClient) {
			mockServerClient.reset();
			hostLmsFixture.deleteAll();

			koha = new MockKohaFixture(mockServerClient, KOHA_HOST);
			givenKohaLists();
		}

		@Test
		void shouldListTheBranchesKohaAllowsCollectionFrom() {
			givenPreferences(Map.of());

			final var report = client("DCB-SHARING").checkConfiguration().block();

			assertThat(report.status(), is(ConfigurationReport.Status.CHECKED));
			assertThat(vocabulary(report, "Libraries").entries(), contains(
				entry("BRANCH-N", "North Branch"), entry("BRANCH-S", "South Branch"),
				entry("DCB-SHARING", "Consortium")));
			assertThat(vocabulary(report, "Pickup libraries").entries(), contains(
				entry("BRANCH-N", "North Branch"), entry("DCB-SHARING", "Consortium")));
		}

		@Test
		void shouldAcceptASharingBranchKohaAllowsCollectionFrom() {
			givenPreferences(Map.of());

			final var report = client("DCB-SHARING").checkConfiguration().block();

			assertThat(check(report, "sharing-library-code").result(),
				is(ConfigurationReport.CheckResult.PRESENT));
		}

		@Test
		void shouldReportASharingBranchKohaDoesNotAllowCollectionFrom() {
			// Every supplier hold names the sharing branch as its pickup branch; Koha refuses
			// a hold at a branch that is not a pickup location, so the setting is wrong
			givenPreferences(Map.of());

			final var report = client("BRANCH-S").checkConfiguration().block();

			assertThat(check(report, "sharing-library-code").result(),
				is(ConfigurationReport.CheckResult.MISSING));
		}

		@Test
		void shouldAcceptThePreferencesWhenTheySayWhatDcbNeeds() {
			givenPreferences(Map.of(
				"AllowHoldPolicyOverride", "1", "IndependentBranches", "0", "canreservefromotherbranches", "0",
				"ItemsDeniedRenewal", "ccode: [DCB_NO_RENEW]", "OpacSuppression", "1", "ReservesNeedReturns", "1"));

			final var report = client("DCB-SHARING").checkConfiguration().block();

			for (String name : PREFERENCES) {
				assertThat(name, check(report, name).result(), is(ConfigurationReport.CheckResult.PRESENT));
			}
		}

		@Test
		void shouldReportIndependentBranchesWithoutHoldsFromOtherBranches() {
			// Together these refuse every supplier hold and every co-tenant local request
			givenPreferences(Map.of("IndependentBranches", "1", "canreservefromotherbranches", "0",
				"AllowHoldPolicyOverride", "0", "ItemsDeniedRenewal", "", "OpacSuppression", "0", "ReservesNeedReturns", "0"));

			final var report = client("DCB-SHARING").checkConfiguration().block();

			assertThat(check(report, "IndependentBranches").result(), is(ConfigurationReport.CheckResult.MISSING));
			assertThat(check(report, "canreservefromotherbranches").result(), is(ConfigurationReport.CheckResult.MISSING));
			assertThat(check(report, "AllowHoldPolicyOverride").result(), is(ConfigurationReport.CheckResult.MISSING));
			assertThat(check(report, "ItemsDeniedRenewal").result(), is(ConfigurationReport.CheckResult.MISSING));
			assertThat(check(report, "ReservesNeedReturns").result(), is(ConfigurationReport.CheckResult.MISSING));
		}

		@Test
		void shouldSayWhenAKohaCannotBeAskedForItsPreferences() {
			// Before 26.05 there is no route; on 26.05 the API patron may lack manage_sysprefs
			koha.mockNoSystemPreferencesRoute();

			final var report = client("DCB-SHARING").checkConfiguration().block();

			assertThat(check(report, "IndependentBranches").result(), is(ConfigurationReport.CheckResult.UNKNOWN));
			assertThat(report.status(), is(ConfigurationReport.Status.CHECKED));
		}

		/** A Koha 26.05 answering each preference DCB asks about: its value, or no value. */
		private void givenPreferences(Map<String, String> preferences) {
			for (String name : PREFERENCES) {
				if (preferences.containsKey(name)) {
					koha.mockSystemPreference(name, preferences.get(name));
				} else {
					koha.mockSystemPreferenceUnset(name);
				}
			}
		}

		private void givenKohaLists() {
			koha.mockItemTypes(KohaItemType.builder().itemTypeId("BK").description("Book").build());
			koha.mockPatronCategories(KohaPatronCategory.builder().patronCategoryId("DCB").name("Consortium patron").build());
			koha.mockLibraries(
				KohaLibrary.builder().libraryId("BRANCH-N").name("North Branch").pickupLocation(true).build(),
				KohaLibrary.builder().libraryId("BRANCH-S").name("South Branch").pickupLocation(false).build(),
				KohaLibrary.builder().libraryId("DCB-SHARING").name("Consortium").pickupLocation(true).build());
		}

		private static ConfigurationReport.Vocabulary vocabulary(ConfigurationReport report, String name) {
			return report.vocabularies().stream()
				.filter(vocabulary -> vocabulary.name().equals(name))
				.findFirst()
				.orElseThrow();
		}

		private static ConfigurationReport.Check check(ConfigurationReport report, String setting) {
			return report.checks().stream()
				.filter(check -> check.setting().equals(setting))
				.findFirst()
				.orElseThrow();
		}

		private static ConfigurationReport.Entry entry(String code, String description) {
			return new ConfigurationReport.Entry(code, description);
		}

		private HostLmsClient client(String sharingLibraryCode) {
			hostLmsFixture.createKohaHostLms(KOHA_HOST_LMS_CODE, "https://" + KOHA_HOST, Map.of(
				"sharing-library-code", sharingLibraryCode,
				"virtual-item-library-code", "BRANCH-N"));

			return hostLmsFixture.createClient(KOHA_HOST_LMS_CODE);
		}
	}

	/**
	 * What a Koha patron sign-in leaves in the log and in the error it raises. The password,
	 * the card number, the name and the access token are credentials, at every level, and a
	 * refused validation, or a refused virtual patron, must not carry the request body into the
	 * problem it reports.
	 */
	@Nested
	class KohaCredentialLoggingTests {
		private static final String KOHA_HOST_LMS_CODE = "koha-credential-logging";
		private static final String KOHA_HOST = "fake-koha-logging";
		private static final String CARDNUMBER = "card-16180";
		private static final String PASSWORD = "password-27182";
		private static final String NAME = "Lovelace";
		private static final String TOKEN = "koha-access-token";

		@Inject
		private HostLmsFixture hostLmsFixture;

		private final Logger logger = (Logger) LoggerFactory.getLogger("org.olf.dcb.core.interaction.koha");
		private final ListAppender<ILoggingEvent> captured = new ListAppender<>();
		private Level previousLevel;

		private MockKohaFixture mockKohaFixture;

		@BeforeEach
		void beforeEach(MockServerClient mockServerClient) {
			mockServerClient.reset();
			hostLmsFixture.deleteAll();
			hostLmsFixture.createKohaHostLms(KOHA_HOST_LMS_CODE, "https://" + KOHA_HOST);
			mockKohaFixture = new MockKohaFixture(mockServerClient, KOHA_HOST);

			// Every level: the rule is about what reaches any log, not only what reaches ERROR
			captured.list.clear();
			captured.start();
			previousLevel = logger.getLevel();
			logger.setLevel(Level.TRACE);
			logger.addAppender(captured);
		}

		@AfterEach
		void afterEach() {
			logger.detachAppender(captured);
			logger.setLevel(previousLevel);
		}

		@Test
		void shouldNotLogThePasswordCardNumberOrTokenWhenAPatronSignsIn() {
			mockKohaFixture.mockPasswordAccepted(CARDNUMBER, PASSWORD,
				KohaPatronAuthResponse.builder().patronId(12L).cardnumber(CARDNUMBER).build());
			mockKohaFixture.mockPatron(patron());

			assertThat(patronAuth("BASIC/BARCODE+PASSWORD", PASSWORD), is(notNullValue()));
			assertNothingSecretLogged(PASSWORD);
		}

		@Test
		void shouldNotLogThePasswordOrCardNumberWhenKohaRefusesIt() {
			mockKohaFixture.mockPasswordRefused(CARDNUMBER, PASSWORD, 401);

			assertThat(patronAuth("BASIC/BARCODE+PASSWORD", PASSWORD), is(nullValue()));
			assertNothingSecretLogged(PASSWORD);
		}

		@Test
		void shouldNotCarryThePasswordIntoTheErrorWhenKohaFails() {
			mockKohaFixture.mockPasswordRefused(CARDNUMBER, PASSWORD, 500);

			final var error = Mono.from(hostLmsFixture.createClient(KOHA_HOST_LMS_CODE)
					.patronAuth("BASIC/BARCODE+PASSWORD", CARDNUMBER, PASSWORD))
				.map(patron -> (Throwable) null)
				.onErrorResume(Mono::just)
				.block();

			assertThat(error, is(notNullValue()));
			assertThat(error.toString(), not(containsString(PASSWORD)));
			assertThat(error.toString(), not(containsString(CARDNUMBER)));
			assertNothingSecretLogged(PASSWORD);
		}

		@Test
		void shouldNotLogTheNameOrCardNumberWhenAPatronSignsInByName() {
			mockKohaFixture.mockPatronsByCardnumber(CARDNUMBER, patron());

			assertThat(patronAuth("BASIC/BARCODE+NAME", NAME), is(notNullValue()));
			assertNothingSecretLogged(NAME);
		}

		@Test
		void shouldNotCarryAPatronsDetailsIntoTheProblemWhenKohaRefusesTheVirtualPatron() {
			// Every parameter of the problem is copied into the patron request's audit record
			mockKohaFixture.mockCreatePatronRefused();

			final var error = Mono.from(hostLmsFixture.createClient(KOHA_HOST_LMS_CODE)
					.createPatron(Patron.builder()
						.uniqueIds(List.of(CARDNUMBER + "@borrowing-agency"))
						.localNames(List.of("Ada", NAME))
						.build()))
				.map(created -> (Throwable) null)
				.onErrorResume(Mono::just)
				.block();

			assertThat(error, is(instanceOf(ThrowableProblem.class)));
			assertThat(((ThrowableProblem) error).getParameters(), not(hasKey("Request Body")));
			assertThat(error.toString(), not(containsString(NAME)));
			assertThat(error.toString(), not(containsString(CARDNUMBER)));
			assertNothingSecretLogged(NAME);
		}

		private Object patronAuth(String authProfile, String secret) {
			return Mono.from(hostLmsFixture.createClient(KOHA_HOST_LMS_CODE)
					.patronAuth(authProfile, CARDNUMBER, secret))
				.onErrorResume(error -> Mono.empty())
				.block();
		}

		private void assertNothingSecretLogged(String secret) {
			final var logged = captured.list.stream()
				.map(ILoggingEvent::getFormattedMessage)
				.toList();

			assertThat(logged, not(hasItem(containsString(secret))));
			assertThat(logged, not(hasItem(containsString(CARDNUMBER))));
			assertThat(logged, not(hasItem(containsString(TOKEN))));
		}

		private static KohaPatron patron() {
			return KohaPatron.builder()
				.patronId(12L)
				.cardnumber(CARDNUMBER)
				.surname(NAME)
				.firstname("Ada")
				.libraryId("BRANCH-N")
				.categoryId("AD")
				.expiryDate("2099-12-31")
				.build();
		}
	}

	/**
	 * The ping is one authenticated library read: it proves the client credentials mint a
	 * token and that the token carries the catalogue permission every other read needs.
	 */
	@Nested
	class KohaPingTests {
		private static final String KOHA_HOST_LMS_CODE = "koha-ping";
		private static final String KOHA_HOST = "fake-koha-ping";

		@Inject
		private HostLmsFixture hostLmsFixture;
		@Inject
		private KohaTokenCache tokenCache;

		private MockKohaFixture koha;
		private HostLmsClient client;

		@BeforeEach
		void beforeEach(MockServerClient mockServerClient) {
			mockServerClient.reset();
			hostLmsFixture.deleteAll();
			tokenCache.invalidate(KOHA_HOST_LMS_CODE);

			hostLmsFixture.createKohaHostLms(KOHA_HOST_LMS_CODE, "https://" + KOHA_HOST);
			koha = new MockKohaFixture(mockServerClient, KOHA_HOST);
			client = hostLmsFixture.createClient(KOHA_HOST_LMS_CODE);
		}

		@Test
		void shouldBeOkWhenOneLibraryCanBeRead() {
			// The expectation answers only a read of one library, not a read of the whole list
			koha.mockOneLibrary(KohaLibrary.builder().libraryId("CPL").build());

			final var response = client.ping().block();

			assertThat(response.getStatus(), is(PingResponse.OK));
			assertThat(response.getVersionInfo(), is("KOHA REST API v1"));
		}

		@Test
		void shouldFailWhenKohaRefusesTheClientCredentials() {
			koha.mockLibrariesForbidden();

			final var response = client.ping().block();

			assertThat(response.getStatus(), is(PingResponse.ERROR));
			assertThat(response.getAdditional(), containsString("Koha API Error"));
		}

		@Test
		void shouldNameTheTokenRequestAndTheServerThatRefusedIt() {
			koha.mockTokenRefusedByCdn("8f1c2d3e4f5a6b7c-DEN");

			final var response = client.ping().block();

			assertThat(response.getFailure(), is(PingFailure.REFUSED));
			assertThat(response.getAdditional(), allOf(
				containsString("POST /api/v1/oauth/token: HTTP 403"),
				containsString("server: cloudflare"),
				containsString("cf-ray: 8f1c2d3e4f5a6b7c-DEN"),
				containsString("cf-mitigated: challenge")));
		}

		@Test
		void shouldNameTheLibraryReadWhenOnlyItIsRefused() {
			koha.mockLibrariesRefusedByCdn("8f1c2d3e4f5a6b7d-DEN");

			final var response = client.ping().block();

			assertThat(response.getFailure(), is(PingFailure.REFUSED));
			assertThat(response.getAdditional(), allOf(
				containsString("GET /api/v1/libraries: HTTP 403"),
				containsString("cf-ray: 8f1c2d3e4f5a6b7d-DEN")));
		}
	}

	/**
	 * Koha keeps every token it issues as a row until its nightly cleanup, so DCB holds one
	 * per Host LMS rather than one per client, and fetches another only when Koha refuses it.
	 */
	@Nested
	class KohaTokenCacheTests {
		private static final String KOHA_HOST_LMS_CODE = "koha-token-cache";
		private static final String KOHA_HOST = "fake-koha-token-cache";
		private static final KohaLibrary LIBRARY = KohaLibrary.builder().libraryId("CPL").build();

		@Inject
		private HostLmsFixture hostLmsFixture;
		@Inject
		private KohaTokenCache tokenCache;

		private MockKohaFixture koha;

		@BeforeEach
		void beforeEach(MockServerClient mockServerClient) {
			mockServerClient.reset();
			hostLmsFixture.deleteAll();
			tokenCache.invalidate(KOHA_HOST_LMS_CODE);

			hostLmsFixture.createKohaHostLms(KOHA_HOST_LMS_CODE, "https://" + KOHA_HOST);
			koha = new MockKohaFixture(mockServerClient, KOHA_HOST);
		}

		@Test
		void shouldShareOneTokenBetweenClientsForOneHostLms() {
			koha.mockOneLibrary(LIBRARY);

			ping();
			ping();

			koha.verifyTokenRequested(1);
		}

		@Test
		void shouldFetchANewTokenOnceWhenKohaRefusesTheCachedOne() {
			koha.mockOneLibraryRefusingTheTokenOnce(LIBRARY);

			assertThat(ping(), is(PingResponse.OK));

			koha.verifyTokenRequested(2);
		}

		@Test
		void shouldNotRetryAWrongPassword() {
			// The validation's 401 is the patron's wrong password: a retry would count as a
			// second failed attempt against Koha's lockout
			koha.mockPasswordRefused("CARD-0001", "wrong", 401);

			StepVerifier.create(hostLmsFixture.createClient(KOHA_HOST_LMS_CODE)
					.patronAuth("BASIC/BARCODE+PASSWORD", "CARD-0001", "wrong"))
				.verifyComplete();

			koha.verifyPasswordValidated("CARD-0001", "wrong", 1);
			koha.verifyTokenRequested(1);
		}

		private String ping() {
			return hostLmsFixture.createClient(KOHA_HOST_LMS_CODE).ping().block().getStatus();
		}
	}

	/**
	 * The vocabularies a mapping is built from. A Koha older than a list's route answers 404,
	 * which is an empty list and not a failure; a Koha that fails still fails.
	 */
	@Nested
	class KohaVocabularyTests {
		private static final String KOHA_HOST_LMS_CODE = "koha-vocabulary";
		private static final String KOHA_HOST = "fake-koha-vocabulary";

		@Inject
		private HostLmsFixture hostLmsFixture;

		private MockKohaFixture koha;
		private HostLmsClient client;

		@BeforeEach
		void beforeEach(MockServerClient mockServerClient) {
			mockServerClient.reset();
			hostLmsFixture.deleteAll();

			hostLmsFixture.createKohaHostLms(KOHA_HOST_LMS_CODE, "https://" + KOHA_HOST);
			koha = new MockKohaFixture(mockServerClient, KOHA_HOST);
			client = hostLmsFixture.createClient(KOHA_HOST_LMS_CODE);
		}

		@Test
		void shouldAnswerEmptyWhenThisKohaHasNoSuchList() {
			koha.mockPatronCategoriesNotFound();

			assertThat(client.fetchVocabulary(MappingVocabulary.PATRON_TYPE).block(), is(empty()));
		}

		@Test
		void shouldStillFailWhenKohaFails() {
			koha.mockPatronCategoriesUnavailable();

			StepVerifier.create(client.fetchVocabulary(MappingVocabulary.PATRON_TYPE))
				.expectError()
				.verify();
		}

		@Test
		void shouldReportTheOtherListsWhenOneAnswersWithNoBody() {
			koha.mockItemTypesWithNoBody();
			koha.mockPatronCategories(new KohaPatronCategory("PT", "Patron"));
			koha.mockLibraries();
			koha.mockNoSystemPreferencesRoute();

			final var report = client.checkConfiguration().block();

			assertThat(report.status(), is(ConfigurationReport.Status.CHECKED));
			assertThat(report.vocabularies().get(1).entries(),
				is(List.of(new ConfigurationReport.Entry("PT", "Patron"))));
		}
	}
}
