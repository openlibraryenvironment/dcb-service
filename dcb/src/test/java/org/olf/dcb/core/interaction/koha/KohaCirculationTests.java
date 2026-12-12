package org.olf.dcb.core.interaction.koha;

import static java.util.UUID.randomUUID;
import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.hasEntry;
import static org.hamcrest.Matchers.hasItem;
import static org.hamcrest.Matchers.hasKey;
import static org.hamcrest.Matchers.is;
import static org.hamcrest.Matchers.not;
import static org.hamcrest.Matchers.nullValue;
import static org.hamcrest.Matchers.startsWith;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.olf.dcb.core.interaction.HostLmsRequest.HOLD_CANCELLED;
import static org.olf.dcb.core.interaction.HostLmsRequest.HOLD_CONFIRMED;
import static org.olf.dcb.core.interaction.HostLmsRequest.HOLD_MISSING;
import static org.olf.dcb.core.interaction.HostLmsRequest.HOLD_PLACED;
import static org.olf.dcb.core.interaction.HostLmsRequest.HOLD_READY;
import static org.olf.dcb.core.interaction.HostLmsRequest.HOLD_TRANSIT;
import static org.olf.dcb.core.interaction.koha.KohaVirtualBibTests.marcInJson;
import static org.olf.dcb.core.interaction.koha.KohaVirtualBibTests.subfield;
import static org.olf.dcb.core.model.WorkflowConstants.EXPEDITED_WORKFLOW;
import static org.olf.dcb.core.model.WorkflowConstants.PICKUP_ANYWHERE_WORKFLOW;
import static org.olf.dcb.core.model.WorkflowConstants.STANDARD_WORKFLOW;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import jakarta.inject.Inject;
import java.util.HashMap;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.mockserver.client.MockServerClient;
import org.olf.dcb.core.interaction.Bib;
import org.olf.dcb.core.interaction.CancelHoldRequestParameters;
import org.olf.dcb.core.interaction.CheckInItemCommand;
import org.olf.dcb.core.interaction.CheckoutItemCommand;
import org.olf.dcb.core.interaction.ConfigurationReport;
import org.olf.dcb.core.interaction.CreateItemCommand;
import org.olf.dcb.core.interaction.DeleteCommand;
import org.olf.dcb.core.interaction.HostLmsClient;
import org.olf.dcb.core.interaction.HostLmsClient.CanonicalItemState;
import org.olf.dcb.core.interaction.HostLmsItem;
import org.olf.dcb.core.interaction.HostLmsRenewal;
import org.olf.dcb.core.interaction.HostLmsRequest;
import org.olf.dcb.core.interaction.LocalRequest;
import org.olf.dcb.core.interaction.PlaceHoldRequestParameters;
import org.olf.dcb.core.interaction.PreventRenewalCommand;
import org.olf.dcb.core.interaction.koha.dto.KohaCheckout;
import org.olf.dcb.core.interaction.koha.dto.KohaHoldResponse;
import org.olf.dcb.core.interaction.koha.dto.KohaItem;
import org.olf.dcb.core.interaction.koha.dto.KohaLibrary;
import org.olf.dcb.core.interaction.koha.dto.KohaRenewability;
import org.olf.dcb.core.model.DataAgency;
import org.olf.dcb.core.model.Location;
import org.olf.dcb.interops.InteropTestService;
import org.olf.dcb.test.AgencyFixture;
import org.olf.dcb.test.HostLmsFixture;
import org.olf.dcb.test.LocationFixture;
import org.olf.dcb.test.ReferenceValueMappingFixture;
import org.slf4j.LoggerFactory;
import org.zalando.problem.ThrowableProblem;
import reactor.core.publisher.Mono;
import reactor.test.StepVerifier;
import services.k_int.test.mockserver.MockServerMicronautTest;

/**
 * The Koha adapter's circulation calls against MockServer: holds, requests, checkouts, check-ins,
 * renewals, item status and the virtual records DCB makes. One class, so one application context.
 */
@MockServerMicronautTest
class KohaCirculationTests {
	/**
	 * Koha's REST API has no check-in. Linking the returned virtual item into DCB's bundle host
	 * item with force_checkin returns it (C4::Circulation::AddReturn), and unlinking leaves it as
	 * it was but checked in.
	 */
	@Nested
	class KohaCheckInTests {
		private static final String KOHA_HOST_LMS_CODE = "koha-check-in";
		private static final String KOHA_HOST = "fake-koha-check-in";
		private static final String HOST_BARCODE = "DCB-BUNDLE-HOST";
		private static final String HOST_ITEM_ID = "900";
		private static final String VIRTUAL_ITEM_ID = "55";
		private static final String VIRTUAL_ITEM_BARCODE = "6565750674";
		private static final String NCIP_TOKEN = "ncip-secret-27182";
		private static final String CHECKED_IN = "<NCIPMessage><CheckInItemResponse><ItemId><ItemIdentifierValue>"
			+ VIRTUAL_ITEM_BARCODE + "</ItemIdentifierValue></ItemId></CheckInItemResponse></NCIPMessage>";
		private static final String NOT_CHECKED_OUT = "<NCIPMessage><CheckInItemResponse><Problem>"
			+ "<ProblemType>Item Not Checked Out</ProblemType>"
			+ "<ProblemDetail>There is no record of the check out of the item.</ProblemDetail>"
			+ "</Problem></CheckInItemResponse></NCIPMessage>";

		@Inject
		private HostLmsFixture hostLmsFixture;

		private MockKohaFixture koha;

		@BeforeEach
		void beforeEach(MockServerClient mockServerClient) {
			mockServerClient.reset();
			hostLmsFixture.deleteAll();

			koha = new MockKohaFixture(mockServerClient, KOHA_HOST);
			koha.mockBundleHost(HOST_BARCODE, Long.parseLong(HOST_ITEM_ID));
			koha.mockItem(virtualItem());
		}

		@Test
		void shouldCheckTheVirtualItemInByBundlingItAndUnlinkingIt() {
			koha.mockAddToBundle(HOST_ITEM_ID, virtualItem());
			koha.mockRemoveFromBundle(HOST_ITEM_ID, VIRTUAL_ITEM_ID);

			assertThat(configuredClient().checkInItem(command()).block(), is("OK"));

			koha.verifyAddedToBundle(HOST_ITEM_ID,
				"{\"external_id\": \"%s\", \"force_checkin\": true, \"ignore_holds\": true}".formatted(VIRTUAL_ITEM_BARCODE));
			koha.verifyRemovedFromBundle(HOST_ITEM_ID, VIRTUAL_ITEM_ID);
		}

		@Test
		void shouldFinishAnEarlierAttemptThatBundledButDidNotUnlink() {
			// already_bundled: the return happened on the earlier attempt
			koha.mockAddToBundleRefused(HOST_ITEM_ID, "already_bundled");
			koha.mockRemoveFromBundle(HOST_ITEM_ID, VIRTUAL_ITEM_ID);

			assertThat(configuredClient().checkInItem(command()).block(), is("OK"));

			koha.verifyRemovedFromBundle(HOST_ITEM_ID, VIRTUAL_ITEM_ID);
		}

		@Test
		void shouldTolerateALinkThatIsAlreadyGone() {
			koha.mockAddToBundle(HOST_ITEM_ID, virtualItem());
			koha.mockRemoveFromBundleGone(HOST_ITEM_ID, VIRTUAL_ITEM_ID);

			assertThat(configuredClient().checkInItem(command()).block(), is("OK"));
		}

		@Test
		void shouldNameTheReasonKohaRefusedTheReturn() {
			koha.mockAddToBundleRefused(HOST_ITEM_ID, "failed_checkin");

			StepVerifier.create(configuredClient().checkInItem(command()))
				.expectErrorSatisfies(error -> {
					final var problem = (ThrowableProblem) error;
					assertThat(problem.getTitle(), is("Koha would not check the item in"));
					assertThat(problem.getParameters().get("reason"), is("failed_checkin"));
				})
				.verify();
		}

		@Test
		void shouldSayTheBundleHostIsOnLoan() {
			koha.mockAddToBundleRefused(HOST_ITEM_ID, "bundle_checked_out");

			StepVerifier.create(configuredClient().checkInItem(command()))
				.expectErrorSatisfies(error -> assertThat(
					String.valueOf(((ThrowableProblem) error).getParameters().get("checkInRemedy")),
					containsString(HOST_BARCODE)))
				.verify();
		}

		@Test
		void shouldRefuseWithoutABundleHostAndCallNothing() {
			final var client = clientWith(Map.of());

			StepVerifier.create(client.checkInItem(command()))
				.expectErrorSatisfies(error -> {
					final var problem = (ThrowableProblem) error;
					assertThat(problem.getTitle(), is("Koha check-in is not configured"));
					assertThat(String.valueOf(problem.getParameters().get("checkInRemedy")),
						containsString("bundle-host-barcode"));
				})
				.verify();

			koha.verifyNeverBundled();
		}

		@Test
		void shouldNameTheSettingWhenNoItemHasTheHostBarcode() {
			final var client = clientWith(Map.of("bundle-host-barcode", "NO-SUCH-BARCODE"));
			koha.mockNoItemWithBarcode("NO-SUCH-BARCODE");

			StepVerifier.create(client.checkInItem(command()))
				.expectErrorSatisfies(error -> assertThat(
					String.valueOf(((ThrowableProblem) error).getParameters().get("checkInRemedy")),
					containsString("bundle-host-barcode")))
				.verify();

			koha.verifyNeverBundled();
		}

		@Test
		void shouldReportTheBundleHostAtSetup() {
			koha.mockConfigurationLists(KohaLibrary.builder().libraryId("DCB-SHARING").pickupLocation(true).build());

			assertThat(bundleHostCheck(configuredClient()).result(), is(ConfigurationReport.CheckResult.PRESENT));
		}

		@Test
		void shouldReportMissingCheckInAtSetup() {
			koha.mockConfigurationLists(KohaLibrary.builder().libraryId("DCB-SHARING").pickupLocation(true).build());

			assertThat(bundleHostCheck(clientWith(Map.of())).result(),
				is(ConfigurationReport.CheckResult.NOT_CONFIGURED));
		}

		@Test
		void shouldNotTryNcipWhenTheBundleRouteWorks() {
			koha.mockAddToBundle(HOST_ITEM_ID, virtualItem());
			koha.mockRemoveFromBundle(HOST_ITEM_ID, VIRTUAL_ITEM_ID);
			koha.mockNcipCheckIn(NCIP_TOKEN, CHECKED_IN);

			assertThat(clientWith(withNcipFallback(true)).checkInItem(command()).block(), is("OK"));

			koha.verifyNoNcipCall();
		}

		@Test
		void shouldCheckInOverNcipWhenTheBundleRouteFails() {
			// The barcode filter case: Koha cannot find the virtual item by the lender's barcode
			koha.mockAddToBundleRefused(HOST_ITEM_ID, "failed_checkin");
			koha.mockNcipCheckIn(NCIP_TOKEN, CHECKED_IN);

			assertThat(clientWith(withNcipFallback(true)).checkInItem(command()).block(), is("OK"));

			koha.verifyNcipCheckIn(NCIP_TOKEN, VIRTUAL_ITEM_BARCODE);
		}

		@Test
		void shouldCheckInOverNcipWhenNoBundleHostIsConfigured() {
			final var config = withNcipFallback(true);
			config.remove("bundle-host-barcode");
			koha.mockNcipCheckIn(NCIP_TOKEN, CHECKED_IN);

			assertThat(clientWith(config).checkInItem(command()).block(), is("OK"));

			koha.verifyNeverBundled();
			koha.verifyNcipCheckIn(NCIP_TOKEN, VIRTUAL_ITEM_BARCODE);
		}

		@Test
		void shouldSendTheBarcodeThePrefixGaveTheVirtualItemOverNcip() {
			final var config = withNcipFallback(true);
			config.remove("bundle-host-barcode");
			config.put("virtual-item-barcode-prefix", "DCB-");
			koha.mockNcipCheckIn(NCIP_TOKEN, CHECKED_IN);

			assertThat(clientWith(config).checkInItem(command()).block(), is("OK"));

			koha.verifyNcipCheckIn(NCIP_TOKEN, "DCB-" + VIRTUAL_ITEM_BARCODE);
		}

		@Test
		void shouldNotFallBackUnlessTheHostLmsEnablesIt() {
			koha.mockAddToBundleRefused(HOST_ITEM_ID, "failed_checkin");
			koha.mockNcipCheckIn(NCIP_TOKEN, CHECKED_IN);

			StepVerifier.create(clientWith(withNcipFallback(false)).checkInItem(command()))
				.expectErrorSatisfies(error -> assertThat(((ThrowableProblem) error).getTitle(),
					is("Koha would not check the item in")))
				.verify();

			koha.verifyNoNcipCall();
		}

		@Test
		void shouldCountAnItemNcipSaysIsNotOnLoanAsCheckedIn() {
			koha.mockAddToBundleRefused(HOST_ITEM_ID, "failed_checkin");
			koha.mockNcipCheckIn(NCIP_TOKEN, NOT_CHECKED_OUT);

			assertThat(clientWith(withNcipFallback(true)).checkInItem(command()).block(), is("OK"));
		}

		@Test
		void shouldNameBothRoutesAndTheTokenWhenNcipRefusesIt() {
			koha.mockAddToBundleRefused(HOST_ITEM_ID, "failed_checkin");
			koha.mockNcipRefusesToken(NCIP_TOKEN);

			StepVerifier.create(clientWith(withNcipFallback(true)).checkInItem(command()))
				.expectErrorSatisfies(error -> {
					final var problem = (ThrowableProblem) error;
					assertThat(problem.getTitle(), is("Koha would not check the item in by either route"));
					assertThat(String.valueOf(problem.getParameters().get("reason")), containsString("failed_checkin"));
					assertThat(String.valueOf(problem.getParameters().get("reason")), containsString("HTTP 403"));
					assertThat(String.valueOf(problem.getParameters().get("checkInRemedy")), containsString("ncip-checkin-token"));
					assertThat(problem.toString(), not(containsString(NCIP_TOKEN)));
				})
				.verify();
		}

		@Test
		void shouldEscapeTheBarcodeItSendsOverNcip() {
			koha.mockAddToBundleRefused(HOST_ITEM_ID, "failed_checkin");
			koha.mockNcipCheckIn(NCIP_TOKEN, CHECKED_IN);

			clientWith(withNcipFallback(true)).checkInItem(command("A&B<1>")).block();

			koha.verifyNcipCheckIn(NCIP_TOKEN, "A&amp;B&lt;1&gt;");
		}

		@Test
		void shouldNotCountANamespacedNcipProblemAsACheckIn() {
			koha.mockAddToBundleRefused(HOST_ITEM_ID, "failed_checkin");
			koha.mockNcipCheckIn(NCIP_TOKEN, """
				<ns1:NCIPMessage xmlns:ns1="http://www.niso.org/2008/ncip"><ns1:CheckInItemResponse><ns1:Problem>
				<ns1:ProblemType>Unknown Item</ns1:ProblemType>
				<ns1:ProblemDetail>Item is not known.</ns1:ProblemDetail>
				</ns1:Problem></ns1:CheckInItemResponse></ns1:NCIPMessage>""");

			StepVerifier.create(clientWith(withNcipFallback(true)).checkInItem(command()))
				.expectErrorSatisfies(error -> assertThat(
					String.valueOf(((ThrowableProblem) error).getParameters().get("reason")),
					containsString("NCIP: Unknown Item: Item is not known.")))
				.verify();
		}

		@Test
		void shouldNotCountAPageThatIsNotNcipAsACheckIn() {
			koha.mockAddToBundleRefused(HOST_ITEM_ID, "failed_checkin");
			// A proxy's sign-in page, answered with 200
			koha.mockNcipCheckIn(NCIP_TOKEN, "<html><body>Please sign in</body></html>");

			StepVerifier.create(clientWith(withNcipFallback(true)).checkInItem(command()))
				.expectErrorSatisfies(error -> assertThat(
					String.valueOf(((ThrowableProblem) error).getParameters().get("reason")),
					containsString("NCIP: Unexpected response")))
				.verify();
		}

		@Test
		void shouldNeverLogTheNcipTokenOrAddress() {
			final var logger = (Logger) LoggerFactory.getLogger("org.olf.dcb");
			final var captured = new ListAppender<ILoggingEvent>();
			final var previousLevel = logger.getLevel();
			captured.start();
			logger.setLevel(Level.TRACE);
			logger.addAppender(captured);

			try {
				koha.mockAddToBundleRefused(HOST_ITEM_ID, "failed_checkin");
				koha.mockNcipRefusesToken(NCIP_TOKEN);
				final var client = clientWith(withNcipFallback(true));

				client.checkInItem(command()).onErrorResume(error -> Mono.empty()).block();
				client.checkConfiguration().onErrorResume(error -> Mono.empty()).block();
			} finally {
				logger.detachAppender(captured);
				logger.setLevel(previousLevel);
			}

			final var logged = captured.list.stream().map(ILoggingEvent::getFormattedMessage).toList();
			assertThat(logged, not(hasItem(containsString(NCIP_TOKEN))));
			assertThat(logged, not(hasItem(containsString(MockKohaFixture.NCIP_PATH))));
		}

		@Test
		void shouldReportAnAnsweringNcipResponderAtSetup() {
			koha.mockConfigurationLists(KohaLibrary.builder().libraryId("DCB-SHARING").pickupLocation(true).build());
			koha.mockNcipCheckIn(NCIP_TOKEN, "<NCIPMessage><LookupVersionResponse/></NCIPMessage>");

			assertThat(check(clientWith(withNcipFallback(true)), "ncip-checkin-fallback").result(),
				is(ConfigurationReport.CheckResult.PRESENT));
		}

		@Test
		void shouldReportARefusedTokenAtSetup() {
			koha.mockConfigurationLists(KohaLibrary.builder().libraryId("DCB-SHARING").pickupLocation(true).build());
			koha.mockNcipRefusesToken(NCIP_TOKEN);

			assertThat(check(clientWith(withNcipFallback(true)), "ncip-checkin-fallback").result(),
				is(ConfigurationReport.CheckResult.MISSING));
		}

		private static Map<String, Object> withNcipFallback(boolean enabled) {
			final Map<String, Object> config = new HashMap<>();
			config.put("bundle-host-barcode", HOST_BARCODE);
			config.put("ncip-checkin-fallback", String.valueOf(enabled));
			config.put("ncip-checkin-url", "https://" + KOHA_HOST + MockKohaFixture.NCIP_PATH);
			config.put("ncip-checkin-token", NCIP_TOKEN);
			return config;
		}

		private static ConfigurationReport.Check check(HostLmsClient client, String setting) {
			return client.checkConfiguration().block().checks().stream()
				.filter(check -> check.setting().equals(setting))
				.findFirst()
				.orElseThrow();
		}

		private HostLmsClient configuredClient() {
			return clientWith(Map.of("bundle-host-barcode", HOST_BARCODE));
		}

		private HostLmsClient clientWith(Map<String, Object> extraConfig) {
			hostLmsFixture.createKohaHostLms(KOHA_HOST_LMS_CODE, "https://" + KOHA_HOST, extraConfig);

			return hostLmsFixture.createClient(KOHA_HOST_LMS_CODE);
		}

		private static ConfigurationReport.Check bundleHostCheck(HostLmsClient client) {
			return client.checkConfiguration().block().checks().stream()
				.filter(check -> check.setting().equals("bundle-host-barcode"))
				.findFirst()
				.orElseThrow();
		}

		private static CheckInItemCommand command() {
			return command(VIRTUAL_ITEM_BARCODE);
		}

		private static CheckInItemCommand command(String barcode) {
			return CheckInItemCommand.builder()
				.itemId(VIRTUAL_ITEM_ID)
				.itemBarcode(barcode)
				.build();
		}

		private static KohaItem virtualItem() {
			return KohaItem.builder()
				.itemId(Long.valueOf(VIRTUAL_ITEM_ID))
				.biblioId(4001L)
				.externalId(VIRTUAL_ITEM_BARCODE)
				.homeLibraryId("BRANCH-N")
				.build();
		}
	}

	/**
	 * Koha lends without a question to the patron a copy is held for. It asks staff to confirm
	 * lending a copy held for someone else, and asks nothing DCB answers yes to: a refusal is
	 * named, and a copy already on loan to the patron is what was asked. The availability
	 * answers below are the shapes Koha's staff API returns (C4::Circulation, Koha::REST::V1::Checkouts).
	 */
	@Nested
	class KohaCheckoutTests {
		private static final String KOHA_HOST_LMS_CODE = "koha-checkout";
		private static final String KOHA_HOST = "fake-koha-checkout";
		private static final String PATRON_ID = "90";
		private static final String ITEM_ID = "71";
		private static final String TOKEN = "confirmation-jwt";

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
		void shouldCheckOutWhenKohaAsksNoQuestion() {
			koha.mockCheckout(checkout());

			assertThat(client.checkOutItemToPatron(command().build()).block(), is("OK"));

			koha.verifyCheckedOut("{\"patron_id\": 90, \"item_id\": 71}");
		}

		@Test
		void shouldRefuseToLendACopyHeldForAnotherPatronAndKeepThatPatronOutOfTheProblem() {
			koha.mockCheckoutNeedsConfirmation();
			koha.mockCheckoutAvailability(PATRON_ID, ITEM_ID,
				"{\"blockers\": {}, \"confirms\": {\"RESERVED\": 1, \"resfirstname\": \"Ann\", \"ressurname\": \"Other\","
					+ " \"rescardnumber\": \"23456789\", \"resborrowernumber\": 13, \"resbranchcode\": \"BRANCH-S\","
					+ " \"resreservedate\": \"2026-10-20\", \"reserve_id\": 602}, \"warnings\": {}, \"confirmation_token\": \"" + TOKEN + "\"}");

			final var problem = assertThrows(ThrowableProblem.class,
				() -> client.checkOutItemToPatron(command().build()).block());

			assertThat(problem.getTitle(), is("Koha wants a confirmation DCB does not give"));
			assertThat(problem.getParameters().get("confirmations"), is(java.util.List.of("RESERVED")));
			assertThat(problem.getDetail(), not(containsString("Ann")));
			assertThat(problem.getDetail(), not(containsString("23456789")));
			koha.verifyCheckoutNeverConfirmed();
		}

		@Test
		void aCopyAlreadyOnLoanToThePatronIsLent() {
			koha.mockCheckoutNeedsConfirmation();
			koha.mockCheckoutAvailability(PATRON_ID, ITEM_ID,
				"{\"blockers\": {}, \"confirms\": {\"RENEW_ISSUE\": 1}, \"warnings\": {}, \"confirmation_token\": \"" + TOKEN + "\"}");

			assertThat(client.checkOutItemToPatron(command().build()).block(), is("OK"));

			koha.verifyCheckoutNeverConfirmed();
		}

		@Test
		void aCopyOnLoanToThePatronWithNoRenewalsLeftIsLent() {
			koha.mockCheckoutNeedsConfirmation();
			koha.mockCheckoutAvailability(PATRON_ID, ITEM_ID,
				"{\"blockers\": {\"NO_MORE_RENEWALS\": 1}, \"confirms\": {}, \"warnings\": {}}");

			assertThat(client.checkOutItemToPatron(command().build()).block(), is("OK"));
		}

		@Test
		void shouldRefuseWhenKohaBlocksTheCheckout() {
			koha.mockCheckoutNeedsConfirmation();
			koha.mockCheckoutAvailability(PATRON_ID, ITEM_ID,
				"{\"blockers\": {\"ITEM_LOST\": 1}, \"confirms\": {\"TRANSFERRED\": 1}, \"warnings\": {}, \"confirmation_token\": \"" + TOKEN + "\"}");

			final var problem = assertThrows(ThrowableProblem.class,
				() -> client.checkOutItemToPatron(command().build()).block());

			assertThat(problem.getTitle(), is("Koha refused the checkout"));
			assertThat(problem.getParameters().get("blocked"), is(java.util.List.of("ITEM_LOST")));
			koha.verifyCheckoutNeverConfirmed();
		}

		@Test
		void shouldNotConfirmWhatAConsortiumLoanDoesNotAnswerFor() {
			// A debt is the library's decision, not DCB's to wave through
			koha.mockCheckoutNeedsConfirmation();
			koha.mockCheckoutAvailability(PATRON_ID, ITEM_ID,
				"{\"blockers\": {}, \"confirms\": {\"TRANSFERRED\": 1, \"DEBT\": 12.5}, \"warnings\": {}, \"confirmation_token\": \"" + TOKEN + "\"}");

			final var problem = assertThrows(ThrowableProblem.class,
				() -> client.checkOutItemToPatron(command().build()).block());

			assertThat(problem.getTitle(), is("Koha wants a confirmation DCB does not give"));
			assertThat(problem.getParameters().get("confirmations"), is(java.util.List.of("DEBT", "TRANSFERRED")));
			koha.verifyCheckoutNeverConfirmed();
		}

		@Test
		void shouldSendTheBarcodeWhenTheItemIdIsUnknown() {
			koha.mockCheckout(checkout());

			client.checkOutItemToPatron(CheckoutItemCommand.builder()
				.patronId(PATRON_ID)
				.itemBarcode("KOHA-0071")
				.build()).block();

			koha.verifyCheckedOut("{\"patron_id\": 90, \"external_id\": \"KOHA-0071\"}");
		}

		private static CheckoutItemCommand.CheckoutItemCommandBuilder command() {
			return CheckoutItemCommand.builder()
				.patronId(PATRON_ID)
				.itemId(ITEM_ID)
				.itemBarcode("KOHA-0071")
				.localRequestId("601");
		}

		private static KohaCheckout checkout() {
			return KohaCheckout.builder()
				.checkoutId(7L)
				.patronId(Long.valueOf(PATRON_ID))
				.itemId(Long.valueOf(ITEM_ID))
				.dueDate("2026-11-19T23:59:00Z")
				.build();
		}
	}

	/**
	 * Which holds override a patron's own blocks. The supplier and pickup holds are for DCB's
	 * virtual patron, whose expiry or debt must not stop a consortium loan; the borrower and
	 * local holds are for a real patron, whose library's blocks stand.
	 */
	@Nested
	class KohaPlaceHoldTests {
		private static final String KOHA_HOST_LMS_CODE = "koha-host-lms";
		private static final String KOHA_HOST = "fake-koha";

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
			mockKohaFixture.mockNoHoldsUnlessMocked();
			client = hostLmsFixture.createClient(KOHA_HOST_LMS_CODE);
		}

		@Test
		void shouldOverrideTheVirtualPatronsBlocksOnASupplierHold() {
			mockKohaFixture.mockPlaceHold(placedHold());

			final var request = client.placeHoldRequestAtSupplyingAgency(parameters()).block();

			assertThat(request.getLocalId(), is("501"));
			assertThat("An item-level hold is confirmed from the start",
				request.getLocalStatus(), is(HOLD_CONFIRMED));
			mockKohaFixture.verifyHoldPlacedOverridingPatronBlocks();
			mockKohaFixture.verifyHoldPlaced("{\"pickup_library_id\": \"DCB-SHARING\"}");
		}

		@Test
		void shouldOverrideTheVirtualPatronsBlocksOnAPickupHold() {
			mockKohaFixture.mockPlaceHold(placedHold());

			client.placeHoldRequestAtPickupAgency(parameters()).block();

			mockKohaFixture.verifyHoldPlacedOverridingPatronBlocks();
		}

		@Test
		void shouldLeaveARealPatronsBlocksStandingOnABorrowerHold() {
			mockKohaFixture.mockPlaceHold(placedHold());

			client.placeHoldRequestAtBorrowingAgency(parameters()).block();

			mockKohaFixture.verifyHoldPlacedWithoutOverride();
			mockKohaFixture.verifyHoldPlaced("{\"pickup_library_id\": \"BRANCH-N\"}");
		}

		@Test
		void shouldHoldAtTheSharingBranchWhenThePatronCollectsElsewhere() {
			mockKohaFixture.mockPlaceHold(placedHold());

			client.placeHoldRequestAtBorrowingAgency(parameters(PICKUP_ANYWHERE_WORKFLOW)).block();

			mockKohaFixture.verifyHoldPlaced("{\"pickup_library_id\": \"DCB-SHARING\"}");
		}

		@Test
		void shouldHoldAtTheSharingBranchForAWalkUpAtAnotherLibrary() {
			// The pickup location is the lender's, a branch this Koha does not have
			mockKohaFixture.mockPlaceHold(placedHold());

			client.placeHoldRequestAtBorrowingAgency(parameters(EXPEDITED_WORKFLOW)).block();

			mockKohaFixture.verifyHoldPlaced("{\"pickup_library_id\": \"DCB-SHARING\"}");
			mockKohaFixture.verifyHoldPlacedWithoutOverride();
		}

		@Test
		void shouldLeaveARealPatronsBlocksStandingOnALocalHold() {
			mockKohaFixture.mockPlaceHold(placedHold());

			client.placeHoldRequestAtLocalAgency(parameters()).block();

			mockKohaFixture.verifyHoldPlacedWithoutOverride();
		}

		@Test
		void shouldReportWhyKohaRefusedAHold() {
			// A refusal by circulation rule is not overridable, and the reason is what staff need
			mockKohaFixture.mockHoldRefused(403, "Hold not allowed");

			StepVerifier.create(client.placeHoldRequestAtBorrowingAgency(parameters()))
				.expectErrorSatisfies(error -> {
					assertThat(error, is(org.hamcrest.Matchers.instanceOf(ThrowableProblem.class)));
					assertThat(error.toString(), containsString("Hold not allowed"));
				})
				.verify();
		}

		@Test
		void shouldNameTheBranchRuleThatRefusedAHold() {
			// IndependentBranches without canreservefromotherbranches: the administrator's action,
			// not the patron's, so the problem says which preference and what to do
			mockKohaFixture.mockHoldRefused(403, "Hold cannot be placed. Reason: cannotReserveFromOtherBranches");

			StepVerifier.create(client.placeHoldRequestAtSupplyingAgency(parameters()))
				.expectErrorSatisfies(error -> {
					final var problem = (ThrowableProblem) error;
					assertThat(problem.getTitle(), is("Koha refused the hold"));
					assertThat(problem.getParameters().get("reason"), is("cannotReserveFromOtherBranches"));
					assertThat(String.valueOf(problem.getParameters().get("remedy")), containsString("IndependentBranches"));
					assertThat(String.valueOf(problem.getParameters().get("remedy")), containsString("AllowHoldPolicyOverride"));
				})
				.verify();
		}

		@Test
		void shouldNameThePatronBlockThatRefusedAHold() {
			mockKohaFixture.mockHoldRefused(409, "Hold cannot be placed. Reason: debt_limit");

			StepVerifier.create(client.placeHoldRequestAtBorrowingAgency(parameters()))
				.expectErrorSatisfies(error -> {
					final var problem = (ThrowableProblem) error;
					assertThat(problem.getParameters().get("reason"), is("debt_limit"));
					assertThat(String.valueOf(problem.getParameters().get("remedy")), containsString("owes"));
				})
				.verify();
		}

		private static KohaHoldResponse placedHold() {
			return KohaHoldResponse.builder()
				.holdId(501L)
				.patronId(12L)
				.biblioId(4001L)
				.itemId(55L)
				.pickupLibraryId("BRANCH-N")
				.build();
		}

		private static PlaceHoldRequestParameters parameters() {
			return parameters(STANDARD_WORKFLOW);
		}

		private static PlaceHoldRequestParameters parameters(String workflow) {
			final var pickupLocation = Location.builder()
				.id(randomUUID())
				.code("PICKUP-NORTH")
				.name("North Branch")
				.localId("BRANCH-N")
				.build();

			return PlaceHoldRequestParameters.builder()
				.localPatronId("12")
				.localBibId("4001")
				.localItemId("55")
				.localItemBarcode("item-barcode")
				.pickupLocation(pickupLocation)
				.pickupLocationCode(pickupLocation.getId().toString())
				.activeWorkflow(workflow)
				.patronRequestId(randomUUID().toString())
				.build();
		}
	}

	/**
	 * The cleanup deletes the supplier hold and a cancellation cancels it. On a Koha that has
	 * lent the item the hold was filled long before, and Koha has nothing to delete: that is
	 * the outcome either wanted, not a failure.
	 */
	@Nested
	class KohaDeleteHoldTests {
		private static final String KOHA_HOST_LMS_CODE = "koha-delete-hold";
		private static final String KOHA_HOST = "fake-koha-delete-hold";
		private static final String HOLD_ID = "601";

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
		void shouldDeleteALiveHold() {
			koha.mockDeleteHold(HOLD_ID);

			assertThat(client.deleteHold(DeleteCommand.builder().requestId(HOLD_ID).build()).block(), is("OK"));

			koha.verifyHoldDeleted(HOLD_ID);
		}

		@Test
		void shouldCountAHoldKohaHasAlreadyFilledAsDeleted() {
			koha.mockDeleteHoldGone(HOLD_ID);

			assertThat(client.deleteHold(DeleteCommand.builder().requestId(HOLD_ID).build()).block(), is("OK"));
		}

		@Test
		void shouldCountCancellingAHoldKohaHasAlreadyFilledAsCancelled() {
			// A borrower cancelling after the lender filled the hold, or a re-resolution after
			// staff cancelled it
			koha.mockDeleteHoldGone(HOLD_ID);

			assertThat(client.cancelHoldRequest(CancelHoldRequestParameters.builder()
				.localRequestId(HOLD_ID)
				.build()).block(), is("OK"));
		}
	}

	/**
	 * Re-resolution on a Koha borrower: the virtual item takes the new supplier's barcode so
	 * the copy that arrives can be checked in against it. Only the changed fields are sent,
	 * and the hold, which is on the item, is left alone.
	 */
	@Nested
	class KohaUpdateHoldRequestTests {
		private static final String KOHA_HOST_LMS_CODE = "koha-host-lms";
		private static final String KOHA_HOST = "fake-koha";
		private static final String BIBLIO_ID = "4001";
		private static final String ITEM_ID = "55";

		@Inject
		private HostLmsFixture hostLmsFixture;
		@Inject
		private ReferenceValueMappingFixture referenceValueMappingFixture;

		private MockKohaFixture mockKohaFixture;
		private HostLmsClient client;

		@BeforeEach
		void beforeEach(MockServerClient mockServerClient) {
			mockServerClient.reset();
			referenceValueMappingFixture.deleteAll();
			hostLmsFixture.deleteAll();

			hostLmsFixture.createKohaHostLms(KOHA_HOST_LMS_CODE, "https://" + KOHA_HOST);
			mockKohaFixture = new MockKohaFixture(mockServerClient, KOHA_HOST);
			client = hostLmsFixture.createClient(KOHA_HOST_LMS_CODE);
			mockKohaFixture.mockUpdateItem(BIBLIO_ID, ITEM_ID, item().externalId("new-barcode").build());
		}

		@Test
		void shouldGiveTheVirtualItemTheNewSuppliersBarcodeAndNothingElse() {
			final var updated = client.updateHoldRequest(request().build()).block();

			assertThat(updated.getRequestedItemBarcode(), is("new-barcode"));
			mockKohaFixture.verifyItemUpdated(BIBLIO_ID, ITEM_ID, "{\"external_id\": \"new-barcode\"}");
		}

		@Test
		void shouldFindTheBiblioWhenTheRequestDoesNotCarryIt() {
			mockKohaFixture.mockItem(item().build());

			client.updateHoldRequest(request().bibId(null).build()).block();

			mockKohaFixture.verifyItemUpdated(BIBLIO_ID, ITEM_ID, "{\"external_id\": \"new-barcode\"}");
		}

		@Test
		void shouldSetTheItemTypeWhenTheNewCopyHasADifferentCanonicalType() {
			referenceValueMappingFixture.defineCanonicalToLocalItemTypeMapping(
				KOHA_HOST_LMS_CODE, "CIRCAV", "DCB_AV");

			client.updateHoldRequest(request().canonicalItemType("CIRCAV").build()).block();

			mockKohaFixture.verifyItemUpdated(BIBLIO_ID, ITEM_ID,
				"{\"external_id\": \"new-barcode\", \"item_type_id\": \"DCB_AV\"}");
		}

		private static LocalRequest.LocalRequestBuilder request() {
			return LocalRequest.builder()
				.localId("501")
				.requestedItemId(ITEM_ID)
				.requestedItemBarcode("new-barcode")
				.bibId(BIBLIO_ID)
				.supplyingAgencyCode("other-supplier");
		}

		private static KohaItem.KohaItemBuilder item() {
			return KohaItem.builder()
				.itemId(Long.valueOf(ITEM_ID))
				.biblioId(Long.valueOf(BIBLIO_ID))
				.externalId("old-barcode")
				.homeLibraryId("BRANCH-N");
		}
	}

	/**
	 * How a Koha hold's state reaches the tracker.
	 * <p>
	 * Koha keeps a live hold in reserves and moves it to old_reserves the moment it is
	 * filled or cancelled, after which the single-hold read answers 404. The tracker's
	 * transitions fire on CONFIRMED, TRANSIT, READY, CANCELLED and MISSING, so each of
	 * Koha's states, including the two it no longer lists, has to come back as one of them.
	 */
	@Nested
	class KohaGetRequestTests {
		private static final String KOHA_HOST_LMS_CODE = "koha-host-lms";
		private static final String KOHA_HOST = "fake-koha";
		private static final String HOLD_ID = "77";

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
		void shouldReportATitleLevelHoldAsPlacedUntilKohaChoosesAnItem() {
			mockKohaFixture.mockHold(hold().itemId(null).status(null).build());

			final var request = getRequest();

			assertThat(request.getStatus(), is(HOLD_PLACED));
			assertThat(request.getRequestedItemId(), is(nullValue()));
		}

		@Test
		void shouldReportAnItemLevelHoldAsConfirmed() {
			// HandleSupplierRequestConfirmed waits for CONFIRMED or TRANSIT; a hold DCB placed on
			// one item has its item from the start, and must not sit at PLACED forever
			mockKohaFixture.mockHold(hold().status(null).build());

			final var request = getRequest();

			assertThat(request.getStatus(), is(HOLD_CONFIRMED));
			assertThat(request.getRequestedItemId(), is("55"));
			assertThat(request.getRawStatus(), is(nullValue()));
		}

		@Test
		void shouldReportAHoldInTransitToThePickupBranch() {
			mockKohaFixture.mockHold(hold().status("T").build());

			assertThat(getRequest().getStatus(), is(HOLD_TRANSIT));
		}

		@Test
		void shouldReportAHoldInProcessingAsStillInTransit() {
			// P is the step between arrival and the shelf: not yet collectable
			mockKohaFixture.mockHold(hold().status("P").build());

			assertThat(getRequest().getStatus(), is(HOLD_TRANSIT));
		}

		@Test
		void shouldReportAWaitingHoldAsReady() {
			mockKohaFixture.mockHold(hold().status("W").build());

			final var request = getRequest();

			assertThat(request.getStatus(), is(HOLD_READY));
			assertThat(request.getRawStatus(), is("W"));
		}

		@Test
		void shouldReportAFilledHoldAsMissing() {
			// Filled, so moved to old_reserves with found = F and no cancellation date
			mockKohaFixture.mockHoldNotFound(HOLD_ID);
			mockKohaFixture.mockOldHold(HOLD_ID, hold().status("F").build());

			final var request = getRequest();

			assertThat(request.getStatus(), is(HOLD_MISSING));
			assertThat(request.getRawStatus(), is("F"));
			assertThat(request.getRequestedItemId(), is("55"));
		}

		@Test
		void shouldReportACancelledHoldAsCancelled() {
			mockKohaFixture.mockHoldNotFound(HOLD_ID);
			mockKohaFixture.mockOldHold(HOLD_ID, hold()
				.status(null)
				.cancellationDate("2026-10-20")
				.cancellationReason("PATRON")
				.build());

			final var request = getRequest();

			assertThat(request.getStatus(), is(HOLD_CANCELLED));
			assertThat(request.getLocalId(), is(HOLD_ID));
		}

		@Test
		void shouldReportAHoldKohaHasNoRecordOfAsMissing() {
			mockKohaFixture.mockHoldNotFound(HOLD_ID);
			mockKohaFixture.mockOldHold(HOLD_ID);

			final var request = getRequest();

			assertThat(request.getStatus(), is(HOLD_MISSING));
			assertThat(request.getLocalId(), is(HOLD_ID));
		}

		@Test
		void shouldNotMistakeAKohaFailureForAMissingHold() {
			// A hold reported MISSING sends the workflow looking for another supplier, so an
			// outage must surface as an error, not as the hold having gone
			mockKohaFixture.mockHoldServerError(HOLD_ID);

			StepVerifier.create(client.getRequest(HostLmsRequest.builder().localId(HOLD_ID).build()))
				.expectError()
				.verify();

			mockKohaFixture.verifyOldHoldNeverRead(HOLD_ID);
		}

		private HostLmsRequest getRequest() {
			return client.getRequest(HostLmsRequest.builder()
					.localId(HOLD_ID)
					.build())
				.block();
		}

		private static KohaHoldResponse.KohaHoldResponseBuilder hold() {
			return KohaHoldResponse.builder()
				.holdId(Long.valueOf(HOLD_ID))
				.patronId(12L)
				.biblioId(4001L)
				.itemId(55L)
				.pickupLibraryId("DCB-SHARING")
				.itemLevel(true);
		}
	}

	/**
	 * A borrower's renewal reflected on the supplying Koha. The workflow identifies the
	 * supplier request by its hold id; Koha renews a checkout, which only the item knows.
	 */
	@Nested
	class KohaRenewTests {
		private static final String KOHA_HOST_LMS_CODE = "koha-renew";
		private static final String KOHA_HOST = "fake-koha-renew";
		private static final String HOLD_ID = "601";
		private static final String ITEM_ID = "71";
		private static final String CHECKOUT_ID = "7";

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
		void shouldRenewTheItemsCurrentLoanAndNotTheHold() {
			koha.mockCheckoutsForItem(ITEM_ID, KohaCheckout.builder()
				.checkoutId(Long.valueOf(CHECKOUT_ID))
				.itemId(Long.valueOf(ITEM_ID))
				.build());
			koha.mockRenewal(CHECKOUT_ID, KohaCheckout.builder()
				.checkoutId(Long.valueOf(CHECKOUT_ID))
				.dueDate("2026-12-10T23:59:00Z")
				.renewalsCount(1)
				.build());

			final var renewed = client.renew(renewal()).block();

			assertThat(renewed.getLocalRequestId(), is(HOLD_ID));
			koha.verifyRenewed(CHECKOUT_ID);
			koha.verifyNeverRenewed(HOLD_ID);
		}

		@Test
		void shouldFailWhenTheItemIsNotOnLoan() {
			koha.mockCheckoutsForItem(ITEM_ID);

			final var problem = assertThrows(ThrowableProblem.class, () -> client.renew(renewal()).block());

			assertThat(problem.getTitle(), is("Koha has no loan to renew"));
		}

		@Test
		void shouldReportKohaRefusingTheRenewal() {
			koha.mockCheckoutsForItem(ITEM_ID, KohaCheckout.builder()
				.checkoutId(Long.valueOf(CHECKOUT_ID))
				.itemId(Long.valueOf(ITEM_ID))
				.build());
			koha.mockRenewalRefused(CHECKOUT_ID);

			final var problem = assertThrows(ThrowableProblem.class, () -> client.renew(renewal()).block());

			assertThat(problem.getTitle(), is("Koha API Error"));
			assertThat(problem.getParameters().get("Koha Error Message"), is("Renewal not allowed"));
		}

		private static HostLmsRenewal renewal() {
			return HostLmsRenewal.builder()
				.localRequestId(HOLD_ID)
				.localItemId(ITEM_ID)
				.localItemBarcode("KOHA-0071")
				.localPatronId("90")
				.build();
		}
	}

	/**
	 * Preventing renewal of a Koha virtual item once the owning library has a hold.
	 * <p>
	 * Koha decides renewability from circulation rules and system preferences DCB cannot see, so what
	 * matters here is that DCB sends a change Koha will accept, and then believes Koha's answer about
	 * whether the renewal is actually blocked, rather than its own.
	 */
	@Nested
	class KohaRenewalPreventionTests {
		private static final String KOHA_HOST_LMS_CODE = "koha-renewal";
		private static final String KOHA_HOST = "fake-koha-renewal";
		private static final String ITEM_ID = "99";
		private static final String BIBLIO_ID = "42";
		private static final String CHECKOUT_ID = "7";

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
		void shouldMarkTheItemAsDeniedRenewalAndTellStaffWhy() {
			givenVirtualItem(virtualItem().internalNotes("Virtual item = created by DCB").build());
			givenTheLoanIsNotRenewable();

			preventRenewal();

			final var update = koha.itemUpdateSent(BIBLIO_ID, ITEM_ID);

			assertThat("The marker is what ItemsDeniedRenewal matches on",
				update, hasEntry("collection_code", "DCB_NO_RENEW"));

			assertThat("Staff are told why the item cannot be renewed",
				update, hasEntry("internal_notes",
					"Virtual item = created by DCB | Hold placed by owning library. Do not renew."));
		}

		@Test
		void shouldSendOnlyTheFieldsBeingChanged() {
			// Koha has no item PATCH, so an update is a PUT of the whole item. Echoing back the item
			// as read overwrites anything changed in Koha since, and sends computed fields such as
			// effective_item_type_id that the update rejects because they are not item columns.
			givenVirtualItem(virtualItem()
				.effectiveItemTypeId("BK")
				.effectiveNotForLoanStatus(0)
				.homeLibraryId("BRANCH-NORTH")
				.build());

			givenTheLoanIsNotRenewable();

			preventRenewal();

			final var update = koha.itemUpdateSent(BIBLIO_ID, ITEM_ID);

			assertThat("Computed fields must not be echoed back", update, not(hasKey("effective_item_type_id")));
			assertThat(update, not(hasKey("effective_not_for_loan_status")));
			assertThat("Identifiers belong in the path, not the body", update, not(hasKey("item_id")));
			assertThat("Unchanged fields must not be rewritten from a stale read",
				update, not(hasKey("home_library_id")));

			// Not for loan blocks checkout rather than renewal, and DCB reads it as MISSING, which
			// would strand the request in LOANED once the patron returned the item
			assertThat("Not for loan is not how renewal is prevented", update, not(hasKey("not_for_loan_status")));
		}

		@Test
		void shouldFailWhenKohaStillAllowsTheLoanToBeRenewed() {
			// The marker only denies renewal if this Koha lists it in ItemsDeniedRenewal, which is
			// deployment state DCB cannot see. Reporting success without checking would leave the
			// owning library expecting a return that never comes.
			givenVirtualItem(virtualItem().build());
			givenTheLoanIsRenewable();

			final var problem = assertThrows(ThrowableProblem.class, this::preventRenewal);

			assertThat(problem.getMessage(), containsString("still allows this loan to be renewed"));

			assertThat("The message has to name the configuration the library is missing",
				problem.getMessage(), containsString("ItemsDeniedRenewal"));

			assertThat(problem.getMessage(), containsString("ccode: [DCB_NO_RENEW]"));
		}

		@Test
		void shouldTreatAnUnansweredRenewabilityCheckAsAFailure() {
			// Fail closed: a missing answer is not a denial
			givenVirtualItem(virtualItem().build());
			givenUpdateSucceeds();
			givenCheckout();
			koha.mockAllowsRenewal(CHECKOUT_ID, KohaRenewability.builder().build());

			assertThrows(ThrowableProblem.class, this::preventRenewal);
		}

		@Test
		void shouldNotGrowTheNoteEachTimeRenewalPreventionRuns() {
			// Renewal prevention can fire more than once for the same request
			givenVirtualItem(virtualItem()
				.internalNotes("Virtual item = created by DCB | Hold placed by owning library. Do not renew.")
				.build());

			givenTheLoanIsNotRenewable();

			preventRenewal();

			assertThat(koha.itemUpdateSent(BIBLIO_ID, ITEM_ID), hasEntry("internal_notes",
				"Virtual item = created by DCB | Hold placed by owning library. Do not renew."));
		}

		@Test
		void shouldRefuseToWriteToAnItemDcbDidNotCreate() {
			givenVirtualItem(KohaItem.builder()
				.itemId(99L)
				.biblioId(42L)
				.callnumber("823.912 JOY")
				.build());

			final var problem = assertThrows(ThrowableProblem.class, this::preventRenewal);

			assertThat(problem.getMessage(), containsString("item DCB did not create"));

			koha.verifyItemNeverUpdated(BIBLIO_ID, ITEM_ID);
		}

		@Test
		void shouldCompleteWhenTheItemIsNoLongerOnLoan() {
			// Nothing to renew, so nothing to prevent - but the marker is left in place
			givenVirtualItem(virtualItem().build());
			givenUpdateSucceeds();
			koha.mockCheckoutsForItem(ITEM_ID);

			preventRenewal();
		}

		@Test
		void shouldUseTheCollectionCodeThisKohaWasConfiguredWith() {
			// The code has to match the library's ItemsDeniedRenewal rule, whatever they chose
			givenVirtualItem(virtualItem().build());
			givenTheLoanIsNotRenewable();

			clientWith(Map.of("no-renew-collection-code", "NO_RENEW_ILL"))
				.preventRenewalOnLoan(PreventRenewalCommand.builder().itemId(ITEM_ID).build())
				.block();

			assertThat(koha.itemUpdateSent(BIBLIO_ID, ITEM_ID), hasEntry("collection_code", "NO_RENEW_ILL"));
		}

		@Test
		void shouldTellStaffInTheWordsThisLibraryConfigured() {
			givenVirtualItem(virtualItem().internalNotes("Créé par le réseau").build());
			givenTheLoanIsNotRenewable();

			clientWith(Map.of("do-not-renew-note", "Réservé par la bibliothèque. Ne pas renouveler."))
				.preventRenewalOnLoan(PreventRenewalCommand.builder().itemId(ITEM_ID).build())
				.block();

			assertThat(koha.itemUpdateSent(BIBLIO_ID, ITEM_ID), hasEntry("internal_notes",
				"Créé par le réseau | Réservé par la bibliothèque. Ne pas renouveler."));
		}

		private void preventRenewal() {
			clientWith(Map.of())
				.preventRenewalOnLoan(PreventRenewalCommand.builder().itemId(ITEM_ID).build())
				.block();
		}

		private static KohaItem.KohaItemBuilder virtualItem() {
			return KohaItem.builder()
				.itemId(99L)
				.biblioId(42L)
				.callnumber("DCB_VIRTUAL_COLLECTION");
		}

		private void givenVirtualItem(KohaItem kohaItem) {
			koha.mockItem(kohaItem);
		}

		private void givenUpdateSucceeds() {
			koha.mockUpdateItem(BIBLIO_ID, ITEM_ID, KohaItem.builder().itemId(99L).build());
		}

		private void givenCheckout() {
			koha.mockCheckoutsForItem(ITEM_ID, KohaCheckout.builder()
				.checkoutId(Long.valueOf(CHECKOUT_ID))
				.itemId(99L)
				.build());
		}

		private void givenTheLoanIsNotRenewable() {
			givenUpdateSucceeds();
			givenCheckout();
			koha.mockAllowsRenewal(CHECKOUT_ID, KohaRenewability.builder()
				.allowsRenewal(false)
				.error("item_denied_renewal")
				.build());
		}

		private void givenTheLoanIsRenewable() {
			givenUpdateSucceeds();
			givenCheckout();
			koha.mockAllowsRenewal(CHECKOUT_ID, KohaRenewability.builder()
				.allowsRenewal(true)
				.maxRenewals(3)
				.currentRenewals(0)
				.build());
		}

		private HostLmsClient clientWith(Map<String, Object> extraConfig) {
			hostLmsFixture.createKohaHostLms(KOHA_HOST_LMS_CODE, "https://" + KOHA_HOST, extraConfig);

			return hostLmsFixture.createClient(KOHA_HOST_LMS_CODE);
		}
	}

	/**
	 * Koha has no item status to write, so the workflow's status changes are acknowledged
	 * without a call. Until this answered, every Koha borrower request failed at
	 * HandleSupplierInTransit with a not-implemented error.
	 */
	@Nested
	class KohaUpdateItemStatusTests {
		private static final String KOHA_HOST_LMS_CODE = "koha-host-lms";
		private static final String KOHA_HOST = "fake-koha";

		@Inject
		private HostLmsFixture hostLmsFixture;

		private MockServerClient mockServerClient;
		private HostLmsClient client;

		@BeforeEach
		void beforeEach(MockServerClient mockServerClient) {
			this.mockServerClient = mockServerClient;
			mockServerClient.reset();
			hostLmsFixture.deleteAll();

			hostLmsFixture.createKohaHostLms(KOHA_HOST_LMS_CODE, "https://" + KOHA_HOST);
			client = hostLmsFixture.createClient(KOHA_HOST_LMS_CODE);
		}

		@ParameterizedTest
		@EnumSource(CanonicalItemState.class)
		void shouldAcknowledgeEveryStateWithoutCallingKoha(CanonicalItemState state) {
			final var result = client.updateItemStatus(HostLmsItem.builder()
					.localId("55")
					.localRequestId("77")
					.build(), state)
				.block();

			assertThat(result, is("OK"));

			// Not even a token: nothing was sent
			mockServerClient.verifyZeroInteractions();
		}
	}

	@Nested
	class KohaCreateVirtualBibTests {
		private static final String KOHA_HOST_LMS_CODE = "koha-create-virtual-bib";
		private static final String KOHA_HOST = "fake-koha-create-virtual-bib";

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
		void shouldUseTheBiblionumberKohaAnswersAndSayTheVirtualBibIsNotADuplicate() {
			koha.mockCreateBib(4001);

			assertThat(client.createBib(bib()).block(), is("4001"));
		}

		@Test
		void shouldSendTheVirtualBibAsMarcInJson() {
			koha.mockCreateBib(4001);

			client.createBib(Bib.builder().title("Tom & Jerry <vol. 1>").author("Hanna, William")
				.typeOfRecord("g").build()).block();

			final var sent = koha.bibCreationSent();
			assertThat(sent.getFirstHeader("Content-Type"), startsWith("application/marc-in-json"));

			final var record = marcInJson(sent.getBodyAsString());
			assertThat(record.getLeader().getTypeOfRecord(), is('g'));
			assertThat(subfield(record, "245", 'a'), is("Tom & Jerry <vol. 1>"));
			assertThat(subfield(record, "100", 'a'), is("Hanna, William"));
			assertThat(subfield(record, "942", 'n'), is("1"));
		}

		@Test
		void shouldRefuseToCarryOnWhenKohaGivesNoBiblionumber() {
			koha.mockCreateBibWithoutId();

			StepVerifier.create(client.createBib(bib()))
				.expectErrorMessage("Koha created the virtual bib but did not say its id")
				.verify();
		}

		private static Bib bib() {
			return Bib.builder().title("And then there were none").author("Agatha Christie").build();
		}
	}

	/**
	 * Finalisation deletes the virtual item and record. An NCIP responder set to delete an item on
	 * check-in may have done it already: gone is the outcome finalisation wanted.
	 */
	@Nested
	class KohaDeleteVirtualRecordsTests {
		private static final String KOHA_HOST_LMS_CODE = "koha-delete-virtual";
		private static final String KOHA_HOST = "fake-koha-delete-virtual";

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
		void shouldCountAVirtualItemAlreadyDeletedAsDeleted() {
			koha.mockDeleteItemGone("55");

			assertThat(client.deleteItem(DeleteCommand.builder().itemId("55").build()).block(), is("OK"));
		}

		@Test
		void shouldCountAVirtualRecordAlreadyDeletedAsDeleted() {
			koha.mockDeleteBibGone("4001");

			assertThat(client.deleteBib("4001").block(), is("OK"));
		}
	}

	/**
	 * The barcode a Koha virtual item carries: the lender's, or the lender's after
	 * virtual-item-barcode-prefix. Koha holds one item per barcode, in at most 20 characters.
	 */
	@Nested
	class KohaVirtualItemBarcodeTests {
		private static final String KOHA_HOST_LMS_CODE = "koha-virtual-barcode";
		private static final String KOHA_HOST = "fake-koha-virtual-barcode";
		private static final String BIBLIO_ID = "4001";
		private static final String ITEM_ID = "55";
		private static final String LENDER_BARCODE = "30000012345678";

		@Inject
		private HostLmsFixture hostLmsFixture;
		@Inject
		private ReferenceValueMappingFixture referenceValueMappingFixture;

		private MockKohaFixture koha;

		@BeforeEach
		void beforeEach(MockServerClient mockServerClient) {
			mockServerClient.reset();
			referenceValueMappingFixture.deleteAll();
			hostLmsFixture.deleteAll();

			koha = new MockKohaFixture(mockServerClient, KOHA_HOST);
			referenceValueMappingFixture.defineCanonicalToLocalItemTypeMapping(KOHA_HOST_LMS_CODE, "BKM", "DCB_VIRTUAL");
		}

		@Test
		void shouldGiveTheVirtualItemTheLendersBarcodeWithoutAPrefix() {
			koha.mockCreateItem(BIBLIO_ID, KohaItem.builder().itemId(Long.valueOf(ITEM_ID)).build());

			clientWith(Map.of()).createItem(createItem(LENDER_BARCODE)).block();

			koha.verifyCreateItem(BIBLIO_ID, "{\"external_id\": \"" + LENDER_BARCODE + "\"}");
		}

		@Test
		void shouldPutThePrefixBeforeTheLendersBarcode() {
			koha.mockCreateItem(BIBLIO_ID, KohaItem.builder().itemId(Long.valueOf(ITEM_ID)).build());

			clientWith(Map.of("virtual-item-barcode-prefix", "DCB-")).createItem(createItem(LENDER_BARCODE)).block();

			koha.verifyCreateItem(BIBLIO_ID, "{\"external_id\": \"DCB-" + LENDER_BARCODE + "\"}");
		}

		@Test
		void shouldRefuseABarcodeKohaCannotHoldWithoutAskingKoha() {
			final var problem = assertThrows(ThrowableProblem.class,
				() -> clientWith(Map.of("virtual-item-barcode-prefix", "CONSORTIUM-"))
					.createItem(createItem(LENDER_BARCODE)).block());

			assertThat(problem.getTitle(), is("The virtual item's barcode is too long for Koha"));
			assertThat(problem.getParameters().get("remedy"), is("Shorten virtual-item-barcode-prefix"));
			koha.verifyNoVirtualRecordsCreated();
		}

		@Test
		void shouldNameADuplicateBarcodeAndSuggestThePrefix() {
			koha.mockCreateItemDuplicateBarcode(BIBLIO_ID);

			final var problem = assertThrows(ThrowableProblem.class,
				() -> clientWith(Map.of()).createItem(createItem(LENDER_BARCODE)).block());

			assertThat(problem.getTitle(), is("Koha already has an item with this barcode"));
			assertThat(problem.getDetail(), containsString(LENDER_BARCODE));
			assertThat(String.valueOf(problem.getParameters().get("remedy")),
				containsString("set virtual-item-barcode-prefix"));
		}

		@Test
		void shouldNameADuplicatePrefixedBarcodeAsAVirtualItemLeftBehind() {
			koha.mockCreateItemDuplicateBarcode(BIBLIO_ID);

			final var problem = assertThrows(ThrowableProblem.class,
				() -> clientWith(Map.of("virtual-item-barcode-prefix", "DCB-"))
					.createItem(createItem(LENDER_BARCODE)).block());

			assertThat(problem.getDetail(), containsString("DCB-" + LENDER_BARCODE));
			assertThat(String.valueOf(problem.getParameters().get("remedy")),
				containsString("A DCB virtual item with this barcode is still in this Koha"));
		}

		@Test
		void shouldPrefixTheNextLendersBarcodeOnReResolution() {
			koha.mockUpdateItem(BIBLIO_ID, ITEM_ID, KohaItem.builder().itemId(Long.valueOf(ITEM_ID)).build());

			clientWith(Map.of("virtual-item-barcode-prefix", "DCB-")).updateHoldRequest(LocalRequest.builder()
				.localId("501")
				.requestedItemId(ITEM_ID)
				.requestedItemBarcode("next-lender-1")
				.bibId(BIBLIO_ID)
				.build()).block();

			koha.verifyItemUpdated(BIBLIO_ID, ITEM_ID, "{\"external_id\": \"DCB-next-lender-1\"}");
		}

		@Test
		void shouldSayWhichBarcodeAVirtualItemForACopyCarries() {
			assertThat(clientWith(Map.of("virtual-item-barcode-prefix", "DCB-")).virtualItemBarcodeFor(LENDER_BARCODE),
				is("DCB-" + LENDER_BARCODE));
			assertThat(clientWith(Map.of()).virtualItemBarcodeFor(LENDER_BARCODE), is(LENDER_BARCODE));
		}

		private static CreateItemCommand createItem(String barcode) {
			return CreateItemCommand.builder()
				.bibId(BIBLIO_ID)
				.barcode(barcode)
				.canonicalItemType("BKM")
				.patronHomeLocation("BRANCH-N")
				.build();
		}

		private HostLmsClient clientWith(Map<String, Object> extraConfig) {
			hostLmsFixture.deleteAll();
			hostLmsFixture.createKohaHostLms(KOHA_HOST_LMS_CODE, "https://" + KOHA_HOST, extraConfig);

			return hostLmsFixture.createClient(KOHA_HOST_LMS_CODE);
		}
	}

	/**
	 * Every pickup location DCB holds for a Koha is judged against the branches that Koha
	 * allows collection from. Until this, a mistyped branch code was found by the first hold
	 * Koha refused.
	 */
	@Nested
	class KohaPickupLocationCrossCheckTests {
		private static final String KOHA_HOST_LMS_CODE = "koha-cross-check";
		private static final String KOHA_HOST = "fake-koha-cross-check";

		@Inject
		private InteropTestService interopTestService;
		@Inject
		private HostLmsFixture hostLmsFixture;
		@Inject
		private AgencyFixture agencyFixture;
		@Inject
		private LocationFixture locationFixture;

		private DataAgency agency;

		@BeforeEach
		void beforeEach(MockServerClient mockServerClient) {
			mockServerClient.reset();
			locationFixture.deleteAll();
			agencyFixture.deleteAll();
			hostLmsFixture.deleteAll();

			final var hostLms = hostLmsFixture.createKohaHostLms(KOHA_HOST_LMS_CODE, "https://" + KOHA_HOST);
			agency = agencyFixture.defineAgency("koha-cross-check-agency", "Koha North", hostLms);

			new MockKohaFixture(mockServerClient, KOHA_HOST).mockConfigurationLists(
				KohaLibrary.builder().libraryId("BRANCH-N").name("North Branch").pickupLocation(true).build(),
				KohaLibrary.builder().libraryId("BRANCH-S").name("South Branch").pickupLocation(false).build(),
				KohaLibrary.builder().libraryId("DCB-SHARING").name("Consortium").pickupLocation(true).build());
		}

		@Test
		void shouldJudgeEachPickupLocationAgainstTheBranchesKohaAllowsCollectionFrom() {
			locationFixture.createPickupLocation(randomUUID(), "North Branch", "PICKUP-NORTH", agency, "BRANCH-N");
			locationFixture.createPickupLocation(randomUUID(), "South Branch", "PICKUP-SOUTH", agency, "BRANCH-S");
			locationFixture.createPickupLocation(randomUUID(), "Typo", "PICKUP-TYPO", agency, "BRANCH-NORTH");

			final var report = interopTestService.checkConfiguration(KOHA_HOST_LMS_CODE).block();

			assertThat(report.status(), is(ConfigurationReport.Status.CHECKED));
			assertThat(check(report, "pickup location PICKUP-NORTH").result(), is(ConfigurationReport.CheckResult.PRESENT));
			assertThat("A branch Koha does not allow collection from",
				check(report, "pickup location PICKUP-SOUTH").result(), is(ConfigurationReport.CheckResult.MISSING));
			assertThat("A branch code Koha has never heard of",
				check(report, "pickup location PICKUP-TYPO").result(), is(ConfigurationReport.CheckResult.MISSING));
		}

		@Test
		void shouldSayWhenAPickupLocationNamesNoBranch() {
			locationFixture.createPickupLocation(randomUUID(), "Nameless", "PICKUP-NONE", agency, null);

			final var report = interopTestService.checkConfiguration(KOHA_HOST_LMS_CODE).block();

			assertThat(check(report, "pickup location PICKUP-NONE").result(),
				is(ConfigurationReport.CheckResult.NOT_CONFIGURED));
		}

		private static ConfigurationReport.Check check(ConfigurationReport report, String setting) {
			return report.checks().stream()
				.filter(check -> check.setting().equals(setting))
				.findFirst()
				.orElseThrow(() -> new AssertionError("No check named " + setting + " in " + report.checks()));
		}
	}
}
