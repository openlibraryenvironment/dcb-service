package org.olf.dcb.core.interaction.koha;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.comparesEqualTo;
import static org.hamcrest.Matchers.contains;
import static org.hamcrest.Matchers.hasEntry;
import static org.hamcrest.Matchers.hasItem;
import static org.hamcrest.Matchers.hasKey;
import static org.hamcrest.Matchers.hasSize;
import static org.hamcrest.Matchers.is;
import static org.hamcrest.Matchers.lessThan;
import static org.hamcrest.Matchers.not;
import static org.hamcrest.Matchers.nullValue;
import static org.olf.dcb.core.model.FunctionalSettingType.VIRTUAL_PATRON_NAMES_VISIBLE;

import jakarta.inject.Inject;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.Date;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.mockserver.client.MockServerClient;
import org.olf.dcb.core.interaction.ConfigurationReport;
import org.olf.dcb.core.interaction.HostLmsClient;
import org.olf.dcb.core.interaction.LocalPatronAccount;
import org.olf.dcb.core.interaction.Patron;
import org.olf.dcb.core.interaction.koha.dto.KohaAccountLine;
import org.olf.dcb.core.interaction.koha.dto.KohaBiblio;
import org.olf.dcb.core.interaction.koha.dto.KohaCheckout;
import org.olf.dcb.core.interaction.koha.dto.KohaItem;
import org.olf.dcb.core.interaction.koha.dto.KohaPatron;
import org.olf.dcb.core.interaction.koha.dto.KohaPatronBalance;
import org.olf.dcb.core.interaction.koha.dto.KohaPatronCategory;
import org.olf.dcb.test.ConsortiumFixture;
import org.olf.dcb.test.HostLmsFixture;
import reactor.test.StepVerifier;
import services.k_int.test.mockserver.MockServerMicronautTest;

/**
 * The Koha adapter's patron calls against MockServer: accounts, eligibility, updates and the
 * virtual patrons DCB makes. One class, so one application context. Sign-in tests that need their own
 * name-match settings stay in classes of their own.
 */
@MockServerMicronautTest
class KohaPatronTests {
	/**
	 * The loans and charges a Koha patron sees on the discovery account page. The balance
	 * needs a permission the library may withhold, in which case the loans still come and
	 * the charges are unknown, not zero.
	 */
	@Nested
	class KohaPatronAccountTests {
		private static final String KOHA_HOST_LMS_CODE = "koha-host-lms";
		private static final String KOHA_HOST = "fake-koha";
		private static final String PATRON_ID = "12";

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
		void shouldListTheLoansWithTheirTitlesAndDueDates() {
			mockKohaFixture.mockPatronCheckouts(PATRON_ID,
				checkout(7L, 55L, "A title", "2099-01-31T23:59:00Z"),
				checkout(8L, 56L, "Overdue title", "2026-01-31T23:59:00Z"));
			mockKohaFixture.mockPatronBalance(PATRON_ID, balance(BigDecimal.ZERO, List.of()));

			final var account = getAccount();

			assertThat(account.getTotalLoans(), is(2));
			final var loan = account.getLoans().get(0);
			assertThat(loan.getTitle(), is("A title"));
			assertThat(loan.getAuthor(), is("An author"));
			assertThat(loan.getLocalBibId(), is("4001"));
			assertThat(loan.getLocalItemId(), is("55"));
			assertThat(loan.getDueDate(), is(Instant.parse("2099-01-31T23:59:00Z")));
			assertThat(loan.isOverdue(), is(false));
			assertThat(account.getLoans().get(1).isOverdue(), is(true));
		}

		@Test
		void shouldListTheOutstandingChargesAndTheBalance() {
			mockKohaFixture.mockPatronCheckouts(PATRON_ID);
			mockKohaFixture.mockPatronBalance(PATRON_ID, balance(new BigDecimal("3.50"), List.of(
				KohaAccountLine.builder()
					.amount(new BigDecimal("5.00"))
					.amountOutstanding(new BigDecimal("3.50"))
					.debitType("OVERDUE")
					.description("Overdue fine")
					.status("UNRETURNED")
					.date("2026-09-01T10:00:00Z")
					.build())));

			final var account = getAccount();

			assertThat(account.getAmountOwed(), comparesEqualTo(new BigDecimal("3.50")));
			assertThat(account.getTotalCharges(), is(1));
			final var charge = account.getCharges().get(0);
			assertThat(charge.getDescription(), is("Overdue fine"));
			assertThat(charge.getReason(), is("OVERDUE"));
			assertThat(charge.getAmount(), comparesEqualTo(new BigDecimal("3.50")));
			assertThat(charge.getAccrualDate(), is(Instant.parse("2026-09-01T10:00:00Z")));
		}

		@Test
		void shouldStillAnswerTheLoansWhenTheBalanceIsForbidden() {
			mockKohaFixture.mockPatronCheckouts(PATRON_ID, checkout(7L, 55L, "A title", "2099-01-31T23:59:00Z"));
			mockKohaFixture.mockPatronBalanceForbidden(PATRON_ID);

			final var account = getAccount();

			assertThat(account.getLoans(), hasSize(1));
			assertThat("Unknown, not zero", account.getCharges(), is(nullValue()));
			assertThat(account.getAmountOwed(), is(nullValue()));
		}

		private LocalPatronAccount getAccount() {
			return client.getLocalPatronAccount(PATRON_ID, 20).block();
		}

		private static KohaCheckout checkout(long checkoutId, long itemId, String title, String dueDate) {
			return KohaCheckout.builder()
				.checkoutId(checkoutId)
				.patronId(Long.valueOf(PATRON_ID))
				.itemId(itemId)
				.checkoutDate("2026-10-01T10:00:00Z")
				.dueDate(dueDate)
				.item(KohaItem.builder()
					.itemId(itemId)
					.biblioId(4001L)
					.biblio(KohaBiblio.builder()
						.biblioId(4001)
						.title(title)
						.author("An author")
						.build())
					.build())
				.build();
		}

		private static KohaPatronBalance balance(BigDecimal balance, List<KohaAccountLine> debits) {
			return KohaPatronBalance.builder()
				.balance(balance)
				.outstandingDebits(KohaPatronBalance.Outstanding.builder()
					.total(balance)
					.lines(debits)
					.build())
				.build();
		}
	}

	/**
	 * What DCB's preflight learns about a Koha patron: who they are, and whether Koha itself
	 * would stop them. Koha's blocks are its own flags on the patron, not a status, and its
	 * expiry is a date; debt is left to Koha, which refuses the hold and says so.
	 */
	@Nested
	class KohaPatronEligibilityTests {
		private static final String KOHA_HOST_LMS_CODE = "koha-host-lms";
		private static final String KOHA_HOST = "fake-koha";
		private static final String PATRON_ID = "12";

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
		void shouldFindAPatronByTheirKohaIdNotTheirCardNumber() {
			// ResolvePatronPreflightCheck passes the patron id DCB holds; searching it as a card
			// number found whichever card number contained those digits, or nobody
			mockKohaFixture.mockPatron(patron().build());

			final var patron = getPatronByIdentifier();

			assertThat(patron.getLocalId(), contains(PATRON_ID));
			assertThat(patron.getLocalBarcodes(), contains("CARD-0001"));
			assertThat(patron.getLocalPatronType(), is("AD"));
			assertThat(patron.getLocalHomeLibraryCode(), is("BRANCH-N"));
		}

		@Test
		void shouldAdmitAPatronKohaHasNoComplaintAbout() {
			mockKohaFixture.mockPatron(patron().build());

			final var patron = getPatronByIdentifier();

			assertThat(patron.getIsBlocked(), is(false));
			assertThat(patron.getIsActive(), is(true));
			assertThat("An expiry in the future must not read as expired",
				patron.getExpiryDate().after(new Date()), is(true));
		}

		@Test
		void shouldBlockARestrictedPatron() {
			mockKohaFixture.mockPatron(patron().restricted(true).build());

			assertThat(getPatronByIdentifier().getIsBlocked(), is(true));
		}

		@Test
		void shouldBlockAPatronWhoseCardIsLost() {
			mockKohaFixture.mockPatron(patron().patronCardLost(true).build());

			assertThat(getPatronByIdentifier().getIsBlocked(), is(true));
		}

		@Test
		void shouldCarryAnExpiryInThePast() {
			mockKohaFixture.mockPatron(patron().expiryDate("2026-01-31").expired(true).build());

			final var patron = getPatronByIdentifier();

			assertThat(patron.getExpiryDate(), is(lessThan(new Date())));
		}

		@Test
		void shouldNotTreatAnUnreadableExpiryAsExpired() {
			mockKohaFixture.mockPatron(patron().expiryDate("never").build());

			assertThat(getPatronByIdentifier().getExpiryDate(), is(nullValue()));
		}

		@Test
		void shouldAnswerEmptyForAPatronKohaDoesNotHave() {
			mockKohaFixture.mockPatronNotFound(PATRON_ID);

			StepVerifier.create(client.getPatronByIdentifier(PATRON_ID))
				.verifyComplete();
		}

		private Patron getPatronByIdentifier() {
			return client.getPatronByIdentifier(PATRON_ID).block();
		}

		private static KohaPatron.KohaPatronBuilder patron() {
			return KohaPatron.builder()
				.patronId(Long.valueOf(PATRON_ID))
				.cardnumber("CARD-0001")
				.surname("Example")
				.firstname("Grace")
				.libraryId("BRANCH-N")
				.categoryId("AD")
				.expiryDate("2099-12-31")
				.expired(false)
				.restricted(false)
				.patronCardLost(false);
		}
	}

	/**
	 * A visiting patron's category follows their mapped patron type. Koha's patron schema
	 * refuses a PUT carrying any property it marks read-only.
	 */
	@Nested
	class KohaUpdatePatronTests {
		private static final String KOHA_HOST_LMS_CODE = "koha-update-patron";
		private static final String KOHA_HOST = "fake-koha-update-patron";
		private static final String PATRON_ID = "90";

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
		void shouldSendTheNewCategoryWithoutKohasReadOnlyFlags() {
			koha.mockPatron(virtualPatron().categoryId("DCB").build());
			koha.mockUpdatePatron(virtualPatron().categoryId("DCB-STAFF").build());

			client.updatePatron(PATRON_ID, "DCB-STAFF").block();

			final var sent = koha.patronUpdateSent(PATRON_ID);
			assertThat(sent, hasEntry("category_id", "DCB-STAFF"));
			assertThat(sent, not(hasKey("expired")));
			assertThat(sent, not(hasKey("restricted")));
		}

		private static KohaPatron.KohaPatronBuilder virtualPatron() {
			return KohaPatron.builder()
				.patronId(Long.valueOf(PATRON_ID))
				.userid("872321@borrowing-agency")
				.surname("Patron")
				.firstname("Borrowing")
				.libraryId("DCB-SHARING")
				.expiryDate("2099-12-31")
				.expired(false)
				.restricted(false);
		}
	}

	/**
	 * The category a visiting patron is created in when their patron type has no mapping
	 * yet, and the mailbox they are given: both are this Koha's settings, not DCB's.
	 */
	@Nested
	class KohaVirtualPatronCategoryTests {
		private static final String KOHA_HOST_LMS_CODE = "koha-virtual-patron";
		private static final String KOHA_HOST = "fake-koha-virtual-patron";

		@Inject
		private HostLmsFixture hostLmsFixture;

		private MockKohaFixture koha;

		@BeforeEach
		void beforeEach(MockServerClient mockServerClient) {
			mockServerClient.reset();
			hostLmsFixture.deleteAll();

			koha = new MockKohaFixture(mockServerClient, KOHA_HOST);
		}

		@Test
		void shouldCreateAnUnmappedPatronInTheConfiguredCategory() {
			createPatronWithNoMappedType(Map.of("virtual-patron-category", "ILL"));

			koha.verifyPatronCreated("{\"category_id\": \"ILL\"}");
		}

		@Test
		void shouldDefaultToTheCategoryKohaSitesWereToldToCreate() {
			createPatronWithNoMappedType(Map.of());

			koha.verifyPatronCreated("{\"category_id\": \"DCB\"}");
		}

		@Test
		void shouldCreateTheVirtualPatronWithTheConsortiumMailbox() {
			createPatronWithNoMappedType(Map.of("virtual-patron-email", "ill-notices@consortium.example.org"));

			koha.verifyPatronCreated("{\"email\": \"ill-notices@consortium.example.org\"}");
		}

		@Test
		void shouldReportACategoryKohaDoesNotHave() {
			koha.mockItemTypes();
			koha.mockPatronCategories(new KohaPatronCategory("PT", "Patron"), new KohaPatronCategory("ST", "Staff"));
			koha.mockLibraries();
			koha.mockNoSystemPreferencesRoute();

			final var report = clientWith(Map.of()).checkConfiguration().block();

			assertThat(report.checks(), hasItem(new ConfigurationReport.Check("virtual-patron-category",
				"DCB", ConfigurationReport.CheckResult.MISSING, "Not found in Koha")));
		}

		private void createPatronWithNoMappedType(Map<String, Object> extraConfig) {
			koha.mockCreatePatron(KohaPatron.builder().patronId(77L).build());

			clientWith(extraConfig).createPatron(Patron.builder()
				.uniqueIds(List.of("unique-id"))
				.localNames(List.of("Ada", "Lovelace"))
				.build()).block();
		}

		private HostLmsClient clientWith(Map<String, Object> extraConfig) {
			hostLmsFixture.createKohaHostLms(KOHA_HOST_LMS_CODE, "https://" + KOHA_HOST, extraConfig);

			return hostLmsFixture.createClient(KOHA_HOST_LMS_CODE);
		}
	}

	/**
	 * A virtual patron carries the borrower's names only when the consortium's
	 * VIRTUAL_PATRON_NAMES_VISIBLE setting is on.
	 */
	@Nested
	class KohaVirtualPatronNamesTests {
		private static final String KOHA_HOST_LMS_CODE = "koha-virtual-patron-names";
		private static final String KOHA_HOST = "fake-koha-virtual-patron-names";

		@Inject
		private HostLmsFixture hostLmsFixture;
		@Inject
		private ConsortiumFixture consortiumFixture;

		private MockKohaFixture koha;
		private HostLmsClient client;

		@BeforeEach
		void beforeEach(MockServerClient mockServerClient) {
			mockServerClient.reset();
			consortiumFixture.deleteAll();
			hostLmsFixture.deleteAll();

			hostLmsFixture.createKohaHostLms(KOHA_HOST_LMS_CODE, "https://" + KOHA_HOST);
			koha = new MockKohaFixture(mockServerClient, KOHA_HOST);
			client = hostLmsFixture.createClient(KOHA_HOST_LMS_CODE);
			koha.mockCreatePatron(KohaPatron.builder().patronId(77L).build());
		}

		@Test
		void shouldNameTheVirtualPatronAfterTheBorrowerWhenNamesAreVisible() {
			consortiumFixture.enableSetting(VIRTUAL_PATRON_NAMES_VISIBLE);

			createVirtualPatron();

			final var sent = koha.patronCreationSent();
			assertThat(sent, hasEntry("firstname", "Ada"));
			assertThat(sent, hasEntry("surname", "Lovelace"));
		}

		@Test
		void shouldNotNameTheVirtualPatronAfterTheBorrowerWhenNamesAreHidden() {
			consortiumFixture.disableSetting(VIRTUAL_PATRON_NAMES_VISIBLE);

			createVirtualPatron();

			final var sent = koha.patronCreationSent();
			assertThat(sent, hasEntry("firstname", "DCB"));
			assertThat(sent, hasEntry("surname", "VPATRON"));
		}

		@Test
		void shouldNotNameTheVirtualPatronAfterTheBorrowerWithoutAConsortium() {
			createVirtualPatron();

			final var sent = koha.patronCreationSent();
			assertThat(sent, hasEntry("firstname", "DCB"));
			assertThat(sent, hasEntry("surname", "VPATRON"));
		}

		@Test
		void shouldStillCarryTheHomeBarcodeForThePickupDeskWhenNamesAreHidden() {
			consortiumFixture.disableSetting(VIRTUAL_PATRON_NAMES_VISIBLE);

			createVirtualPatron();

			assertThat(koha.patronCreationSent(), hasEntry("other_name", "2100045"));
		}

		private void createVirtualPatron() {
			client.createPatron(Patron.builder()
				.uniqueIds(List.of("unique-id"))
				.localNames(List.of("Ada", "Lovelace"))
				.localBarcodes(List.of("2100045"))
				.localPatronType("DCB")
				.build()).block();
		}
	}
}
