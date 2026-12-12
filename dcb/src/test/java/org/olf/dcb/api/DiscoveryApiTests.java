package org.olf.dcb.api;

import static java.util.UUID.randomUUID;
import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.contains;
import static org.hamcrest.Matchers.containsInAnyOrder;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.hasSize;
import static org.hamcrest.Matchers.is;
import static org.hamcrest.Matchers.not;
import static org.hamcrest.Matchers.nullValue;
import static org.hamcrest.Matchers.oneOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.TestInstance.Lifecycle.PER_CLASS;
import static org.olf.dcb.core.model.FunctionalSettingType.PICKUP_ANYWHERE;
import static org.olf.dcb.security.RoleNames.ADMINISTRATOR;
import static org.olf.dcb.security.RoleNames.CONSORTIUM_ADMIN;
import static org.olf.dcb.security.RoleNames.DISCOVERY_SERVICE;
import static org.olf.dcb.security.RoleNames.INTERNAL_API;
import static org.olf.dcb.security.RoleNames.LIBRARY_ADMIN;
import static org.olf.dcb.security.RoleNames.LIBRARY_READ_ONLY;
import static org.olf.dcb.test.PublisherUtils.singleValueFrom;

import io.micronaut.core.type.Argument;
import io.micronaut.http.HttpRequest;
import io.micronaut.http.HttpStatus;
import io.micronaut.http.client.HttpClient;
import io.micronaut.http.client.annotation.Client;
import io.micronaut.http.client.exceptions.HttpClientResponseException;
import jakarta.inject.Inject;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import lombok.extern.slf4j.Slf4j;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.olf.dcb.core.api.DiscoveryAnnouncementsController.AnnouncementView;
import org.olf.dcb.core.api.DiscoveryConsortiumController.ConsortiumBrand;
import org.olf.dcb.core.api.DiscoveryLibrariesController.LibraryGeo;
import org.olf.dcb.core.api.discovery.DiscoveryPickupLocationsController.PickupLocation;
import org.olf.dcb.core.api.discovery.DiscoveryPickupLocationsController.PickupLocations;
import org.olf.dcb.core.model.Announcement;
import org.olf.dcb.core.model.Consortium;
import org.olf.dcb.core.model.DataAgency;
import org.olf.dcb.core.model.DataHostLms;
import org.olf.dcb.core.model.Library;
import org.olf.dcb.core.model.LibraryGroupMember;
import org.olf.dcb.core.model.Location;
import org.olf.dcb.core.model.ScopeLevel;
import org.olf.dcb.core.svc.LocationService;
import org.olf.dcb.security.TestStaticTokenValidator;
import org.olf.dcb.storage.AnnouncementRepository;
import org.olf.dcb.storage.LibraryGroupMemberRepository;
import org.olf.dcb.storage.LocationRepository;
import org.olf.dcb.test.AgencyFixture;
import org.olf.dcb.test.ConsortiumFixture;
import org.olf.dcb.test.DataAccess;
import org.olf.dcb.test.DcbTest;
import org.olf.dcb.test.HostLmsFixture;
import org.olf.dcb.test.LibraryFixture;
import org.olf.dcb.test.LocationFixture;

/**
 * The discovery API a library's discovery service calls: its security, the consortium, libraries,
 * pickup locations and announcements. One class, so one application context.
 */
@Slf4j
@DcbTest
class DiscoveryApiTests {
	/**
	 * The anonymous announcements route.
	 *
	 * {@link org.olf.dcb.core.AnnouncementServiceTests} covers the precedence rules. What is
	 * asserted here is the part that only exists at the HTTP boundary: which library a code
	 * selects, and what the view is allowed to carry.
	 */
	@TestInstance(PER_CLASS)
	@Nested
	class DiscoveryAnnouncementsApiTests {

		@Inject
		@Client("/")
		private HttpClient client;

		@Inject
		private AnnouncementRepository announcements;

		@Inject
		private ConsortiumFixture consortiumFixture;

		@Inject
		private LibraryFixture libraryFixture;

		private final DataAccess dataAccess = new DataAccess();

		private Consortium consortium;

		@BeforeEach
		void beforeEach() {
			clearEverything();
			consortium = consortiumFixture.createConsortium();
		}

		@AfterAll
		void afterAll() {
			clearEverything();
		}

		@Test
		@DisplayName("a code selects one library's notice out of many")
		void aCodeSelectsOneLibraryOutOfMany() {
			// Several libraries present, one of them speaking
			final var mine = library("SELECT-MINE");
			library("SELECT-OTHER-A");
			library("SELECT-OTHER-B");

			announcement(ScopeLevel.LIBRARY, mine.getId(), "Our lift is broken");

			assertThat(headlines("SELECT-MINE"), contains("Our lift is broken"));
			assertThat(headlines("SELECT-OTHER-A"), hasSize(0));
		}

		@Test
		@DisplayName("the code is matched whatever case it arrives in")
		void theCodeIsMatchedCaseInsensitively() {
			// It reaches us from a URL a patron may have typed or a bookmark they may have
			// edited. A case mismatch answering about the CONSORTIUM instead would be a wrong
			// answer that looks exactly like a right one.
			final var library = library("CASE-TEST");
			announcement(ScopeLevel.LIBRARY, library.getId(), "We close at four");

			assertThat(headlines("case-test"), contains("We close at four"));
			assertThat(headlines("Case-Test"), contains("We close at four"));
		}

		@Test
		@DisplayName("an unknown code answers the consortium's, never a 404")
		void anUnknownCodeAnswersTheConsortiums() {
			// A patron with a stale bookmark should see the notice, not an error page. It also
			// means the route cannot be used to discover which libraries exist.
			announcement(ScopeLevel.CONSORTIUM, consortium.getId(), "Requesting is paused");

			assertThat(headlines("NO-SUCH-LIBRARY"), contains("Requesting is paused"));
			assertThat(headlines(null), contains("Requesting is paused"));
		}

		@Test
		@DisplayName("the view carries no staff field")
		void theViewCarriesNoStaffField() {
			// lastEditedBy, reason and changeReferenceUrl name a member of staff and an internal
			// ticket. This route is anonymous, so the projection is the boundary.
			final var library = library("STAFF-FIELDS");
			singleValueFrom(announcements.save(Announcement.builder()
				.id(randomUUID())
				.scopeType(ScopeLevel.LIBRARY)
				.scopeId(library.getId())
				.headline("Visible headline")
				.body("Visible body")
				.urgent(false)
				.dismissible(true)
				.startsAt(Instant.now().minus(1, ChronoUnit.DAYS))
				.expiresAt(Instant.now().plus(30, ChronoUnit.DAYS))
				.lastEditedBy("a.librarian@example.org")
				.reason("Ticket DCB-1234")
				.changeReferenceUrl("https://tickets.example.org/DCB-1234")
				.build()));

			final var body = client.toBlocking().retrieve(
				HttpRequest.GET("/discovery/announcements?libraryCode=STAFF-FIELDS"));

			assertThat(body.contains("Visible headline"), is(true));
			assertThat(body.contains("a.librarian@example.org"), is(false));
			assertThat(body.contains("DCB-1234"), is(false));
		}

		private List<String> headlines(String libraryCode) {
			final var uri = libraryCode == null
				? "/discovery/announcements"
				: "/discovery/announcements?libraryCode=" + libraryCode;

			return client.toBlocking()
				.retrieve(HttpRequest.GET(uri), Argument.listOf(AnnouncementView.class))
				.stream()
				.map(AnnouncementView::headline)
				.toList();
		}

		private Library library(String agencyCode) {
			return libraryFixture.defineLibrary(agencyCode, null, null);
		}

		private void announcement(ScopeLevel scopeType, UUID scopeId, String headline) {
			singleValueFrom(announcements.save(Announcement.builder()
				.id(randomUUID())
				.scopeType(scopeType)
				.scopeId(scopeId)
				.headline(headline)
				.body("Body of " + headline)
				.urgent(true)
				.dismissible(true)
				.startsAt(Instant.now().minus(1, ChronoUnit.DAYS))
				.expiresAt(Instant.now().plus(30, ChronoUnit.DAYS))
				.build()));
		}

		private void clearEverything() {
			dataAccess.deleteAll(announcements.queryAll(), a -> announcements.delete(a.getId()));
			consortiumFixture.deleteAll();
			libraryFixture.deleteAll();
		}
	}

	/**
	 * The authorisation boundary between a discovery service and the staff request API.
	 *
	 * This replaces PatronRequestListApiTests, which proved that the PATRON role was
	 * self-scoping on ONE endpoint. That was true and beside the point: the role sat on a
	 * controller whose class default was IS_AUTHENTICATED, so it also reached request
	 * placement, expedited checkout and state-machine rollback. The role is gone; these
	 * tests exist so it cannot come back by accident, in either direction.
	 */
	@TestInstance(PER_CLASS)
	@Nested
	class DiscoveryApiSecurityTests {

		private static final String DISCOVERY_TOKEN = "discovery-service-token";
		private static final String ADMIN_TOKEN = "discovery-tests-admin-token";
		private static final String ROLELESS_TOKEN = "discovery-tests-roleless-token";
		private static final String READ_ONLY_TOKEN = "discovery-tests-read-only-token";
		private static final String CONSORTIUM_ADMIN_TOKEN = "discovery-tests-consortium-admin-token";
		private static final String LIBRARY_ADMIN_TOKEN = "discovery-tests-library-admin-token";
		private static final String INTERNAL_API_TOKEN = "discovery-tests-internal-api-token";

		private static final UUID SOME_REQUEST_ID = randomUUID();

		/**
		 * Every route on the staff request API that a discovery credential must not reach.
		 * If any of these ever answers 2xx, a discovery service — or anything else holding
		 * a realm credential — can place requests as arbitrary patrons and rewrite request
		 * state.
		 *
		 * expeditedCheckout stays on this list: a discovery service checks out through
		 * /discovery/requests/place/expedited, where the borrower comes from a verified
		 * assertion. THIS route takes the borrower from the body, which is the difference.
		 */
		private static final List<String> STAFF_ONLY_MUTATIONS = List.of(
			"/patrons/requests/place",
			"/patrons/requests/place/walkup",
			"/patrons/requests/place/expeditedCheckout",
			"/patrons/requests/" + SOME_REQUEST_ID + "/rollback",
			"/patrons/requests/" + SOME_REQUEST_ID + "/update",
			"/patrons/requests/" + SOME_REQUEST_ID + "/transition/cleanup");

		@Inject
		@Client("/")
		private HttpClient client;

		@BeforeAll
		void beforeAll() {
			TestStaticTokenValidator.add(DISCOVERY_TOKEN, "a-discovery-service", List.of(DISCOVERY_SERVICE));
			TestStaticTokenValidator.add(ADMIN_TOKEN, "an-admin", List.of(ADMINISTRATOR));
			TestStaticTokenValidator.add(ROLELESS_TOKEN, "nobody", List.of());
			TestStaticTokenValidator.add(READ_ONLY_TOKEN, "front-desk", List.of(LIBRARY_READ_ONLY));
			TestStaticTokenValidator.add(CONSORTIUM_ADMIN_TOKEN, "a-consortium-admin",
				List.of(CONSORTIUM_ADMIN));
			TestStaticTokenValidator.add(LIBRARY_ADMIN_TOKEN, "a-library-admin", List.of(LIBRARY_ADMIN));
			TestStaticTokenValidator.add(INTERNAL_API_TOKEN, "an-internal-caller", List.of(INTERNAL_API));
		}

		/**
		 * LIBRARY_READ_ONLY means read-only CONFIGURATION, not read-only circulation.
		 * dcb-admin-for-libraries confines those users to /requesting/*, which is exactly
		 * where staff requesting, walk-ups and expedited checkout live, so front-desk staff
		 * hold this role and place requests all day. Tightening the controller default
		 * without these three explicit grants 403s them, which is a regression this pins.
		 *
		 * A 400/404 here is fine and expected: it means authorisation PASSED and the empty
		 * body then failed validation. What must never come back is 401 or 403.
		 */
		@Test
		void readOnlyLibraryStaffCanStillReachThePlacementRoutes() {
			for (final var uri : List.of(
					"/patrons/requests/place",
					"/patrons/requests/place/walkup",
					"/patrons/requests/place/expeditedCheckout")) {

				final var status = statusOfRejectedPost(uri, READ_ONLY_TOKEN);

				assertThat(uri + " must remain reachable for front-desk staff", status,
					is(not(oneOf(HttpStatus.UNAUTHORIZED, HttpStatus.FORBIDDEN))));
			}
		}

		/** ...but they must not be able to rewrite request state. */
		@Test
		void readOnlyLibraryStaffCannotMutateRequestState() {
			for (final var uri : List.of(
					"/patrons/requests/" + SOME_REQUEST_ID + "/rollback",
					"/patrons/requests/" + SOME_REQUEST_ID + "/transition/cleanup")) {

				assertThat(uri, statusOfRejectedPost(uri, READ_ONLY_TOKEN),
					is(oneOf(HttpStatus.UNAUTHORIZED, HttpStatus.FORBIDDEN)));
			}
		}

		/**
		 * POSTs an empty body and reports the status. Every route here rejects an empty body,
		 * so a non-auth failure (400/404) is the signal that authorisation PASSED -- which is
		 * exactly what the read-only tests below need to distinguish from a 401/403.
		 */
		private HttpStatus statusOfRejectedPost(String uri, String token) {
			final var exception = assertThrows(HttpClientResponseException.class,
				() -> client.toBlocking().exchange(
					HttpRequest.POST(uri, Map.of()).bearerAuth(token)),
				uri + " unexpectedly succeeded with an empty body");

			return exception.getStatus();
		}

		// ---- a discovery credential must not reach the staff surface ----

		@Test
		void aDiscoveryCredentialCannotReachTheStaffRequestApi() {
			for (final var uri : STAFF_ONLY_MUTATIONS) {
				assertThat(uri, statusOfRejectedPost(uri, DISCOVERY_TOKEN),
					is(oneOf(HttpStatus.UNAUTHORIZED, HttpStatus.FORBIDDEN)));
			}
		}

		@Test
		void aDiscoveryCredentialCannotReadRequestsByBarcode() {
			// PII-bearing staff search. A discovery service gets its patron's own requests
			// through /discovery/requests and nothing else.
			final var exception = assertThrows(HttpClientResponseException.class,
				() -> client.toBlocking().retrieve(
					HttpRequest.GET("/patrons/requests/some-host-lms?barcode=1234")
						.bearerAuth(DISCOVERY_TOKEN)));

			assertThat(exception.getStatus(), is(oneOf(HttpStatus.UNAUTHORIZED, HttpStatus.FORBIDDEN)));
		}

		@Test
		void aDiscoveryCredentialCannotReachTheStatsEndpoints() {
			final var exception = assertThrows(HttpClientResponseException.class,
				() -> client.toBlocking().retrieve(
					HttpRequest.GET("/patrons/requests/stats/top-requestors").bearerAuth(DISCOVERY_TOKEN)));

			assertThat(exception.getStatus(), is(oneOf(HttpStatus.UNAUTHORIZED, HttpStatus.FORBIDDEN)));
		}

		@Test
		void aRolelessCredentialCannotReachTheStaffRequestApiEither() {
			// The point of default-deny: "authenticated" is not a permission.
			for (final var uri : STAFF_ONLY_MUTATIONS) {
				assertThat(uri, statusOfRejectedPost(uri, ROLELESS_TOKEN),
					is(oneOf(HttpStatus.UNAUTHORIZED, HttpStatus.FORBIDDEN)));
			}
		}

		// ---- and staff credentials must not reach the discovery surface ----

		@Test
		void aStaffCredentialCannotReachTheDiscoveryPatronSurface() {
			// Separation both ways: /discovery/** is for DISCOVERY_SERVICE only, so an
			// admin token cannot be used to read a patron's list without an assertion.
			final var exception = assertThrows(HttpClientResponseException.class,
				() -> client.toBlocking().retrieve(
					HttpRequest.GET("/discovery/requests").bearerAuth(ADMIN_TOKEN)));

			assertThat(exception.getStatus(), is(oneOf(HttpStatus.UNAUTHORIZED, HttpStatus.FORBIDDEN)));
		}

		// ---- the discovery surface fails closed without a verified patron assertion ----

		@Test
		void theDiscoveryListRequiresAPatronAssertion() {
			// The DISCOVERY_SERVICE role proves WHO is calling, never WHICH PATRON. Without
			// a verified assertion there is no patron to scope to, so this must not fall
			// back to "all requests" — it must refuse.
			final var exception = assertThrows(HttpClientResponseException.class,
				() -> client.toBlocking().retrieve(
					HttpRequest.GET("/discovery/requests").bearerAuth(DISCOVERY_TOKEN)));

			assertThat(exception.getStatus(), is(HttpStatus.UNAUTHORIZED));
		}

		@Test
		void theLoansListRequiresAPatronAssertion() {
			// The one endpoint that spends a member library's API budget: each loan it returns is
			// one live item read. Without a patron there is nobody to read loans for, and a fan-out
			// with no patron behind it is the amplification this must never allow.
			final var exception = assertThrows(HttpClientResponseException.class,
				() -> client.toBlocking().retrieve(
					HttpRequest.GET("/discovery/loans").bearerAuth(DISCOVERY_TOKEN)));

			assertThat(exception.getStatus(), is(HttpStatus.UNAUTHORIZED));
		}

		@Test
		void aStaffCredentialCannotReadAPatronsLoans() {
			final var exception = assertThrows(HttpClientResponseException.class,
				() -> client.toBlocking().retrieve(
					HttpRequest.GET("/discovery/loans").bearerAuth(ADMIN_TOKEN)));

			assertThat(exception.getStatus(), is(oneOf(HttpStatus.UNAUTHORIZED, HttpStatus.FORBIDDEN)));
		}

		@Test
		void theLocalAccountRequiresAPatronAssertion() {
			// This one reaches into the patron's own library for their loans and their debts.
			// A caller credential says who is asking, never whose account.
			final var exception = assertThrows(HttpClientResponseException.class,
				() -> client.toBlocking().retrieve(
					HttpRequest.GET("/discovery/account").bearerAuth(DISCOVERY_TOKEN)));

			assertThat(exception.getStatus(), is(HttpStatus.UNAUTHORIZED));
		}

		@Test
		void aStaffCredentialCannotReadAPatronsLocalAccount() {
			final var exception = assertThrows(HttpClientResponseException.class,
				() -> client.toBlocking().retrieve(
					HttpRequest.GET("/discovery/account").bearerAuth(ADMIN_TOKEN)));

			assertThat(exception.getStatus(), is(oneOf(HttpStatus.UNAUTHORIZED, HttpStatus.FORBIDDEN)));
		}

		@Test
		void discoveryCancellationRequiresAPatronAssertion() {
			final var exception = assertThrows(HttpClientResponseException.class,
				() -> client.toBlocking().exchange(HttpRequest.POST(
					"/discovery/requests/" + SOME_REQUEST_ID + "/cancel", Map.of())
						.bearerAuth(DISCOVERY_TOKEN)));

			assertThat(exception.getStatus(), is(HttpStatus.UNAUTHORIZED));
		}

		@Test
		void discoveryWalkUpCheckoutRequiresAPatronAssertion() {
			// The one that creates a LOAN, so this is
			// the route where "the role proves WHO is calling, never WHICH PATRON" stops being
			// an abstraction: without a verified assertion there is no borrower, and lending to
			// a defaulted or absent one is the failure that must not be possible.
			//
			// A COMPLETE body, deliberately. An empty one comes back 400 because Micronaut runs
			// bean validation on @Body before the method body executes, and a test that accepted
			// that would be asserting the record has required fields rather than that the
			// assertion is required. This is the case that matters: everything the caller could
			// legitimately supply is present, and it is still refused.
			final var exception = assertThrows(HttpClientResponseException.class,
				() -> client.toBlocking().exchange(
					HttpRequest.POST("/discovery/requests/place/expedited", Map.of(
							"bibClusterId", randomUUID().toString(),
							"pickupLocationCode", "SOME_LOCATION",
							"itemLocalId", "item-1",
							"itemHostLmsCode", "SOME_LMS"))
						.bearerAuth(DISCOVERY_TOKEN)));

			assertThat(exception.getStatus(), is(HttpStatus.UNAUTHORIZED));
		}

		@Test
		void aStaffCredentialCannotReachTheDiscoveryWalkUpCheckout() {
			// Separation both ways, on the route that lends. A staff token has no assertion to
			// present, and this surface must not fall back to trusting the body for a borrower.
			final var exception = assertThrows(HttpClientResponseException.class,
				() -> client.toBlocking().exchange(
					HttpRequest.POST("/discovery/requests/place/expedited", Map.of(
							"bibClusterId", randomUUID().toString(),
							"pickupLocationCode", "SOME_LOCATION",
							"itemLocalId", "item-1",
							"itemHostLmsCode", "SOME_LMS"))
						.bearerAuth(ADMIN_TOKEN)));

			assertThat(exception.getStatus(), is(oneOf(HttpStatus.UNAUTHORIZED, HttpStatus.FORBIDDEN)));
		}

		@Test
		void anUnsignedPatronAssertionIsNotAccepted() {
			// Belt for the obvious attempt: a caller cannot simply name a patron in the
			// header and be believed.
			final var exception = assertThrows(HttpClientResponseException.class,
				() -> client.toBlocking().retrieve(HttpRequest.GET("/discovery/requests")
					.bearerAuth(DISCOVERY_TOKEN)
					.header("X-OpenRS-Patron-Assertion", "home-lms:patron-1")));

			assertThat(exception.getStatus(), is(HttpStatus.UNAUTHORIZED));
		}

		// ---- the legacy EBSCO Locate surface must keep working ----

		/**
		 * EBSCO Locate is an existing production integration holding an ADMIN service
		 * credential. It is closed-source and outside this workspace, so the compatibility
		 * audit that cleared the admin UIs could not see it, and the barcode route was
		 * renamed underneath it. Both URIs are served; this pins the legacy one, because a
		 * "tidy up the duplicate path" commit would take a live integration down and nothing
		 * else in the build would notice.
		 */
		@Test
		void theLegacyLocateBarcodeRouteIsStillServed() {
			final var response = client.toBlocking().exchange(
				HttpRequest.GET("/patrons/requests/patrons/some-host-lms/requests?barcode=1234")
					.bearerAuth(ADMIN_TOKEN));

			assertThat(response.getStatus(), is(HttpStatus.OK));
		}

		@Test
		void theCurrentBarcodeRouteIsServedToo() {
			final var response = client.toBlocking().exchange(
				HttpRequest.GET("/patrons/requests/some-host-lms?barcode=1234").bearerAuth(ADMIN_TOKEN));

			assertThat(response.getStatus(), is(HttpStatus.OK));
		}

		/**
		 * The legacy claims-scoped browse endpoint, also retained for Locate. What matters
		 * is that ADMIN still gets past authorisation: an empty result for a credential
		 * carrying no patron claims is the pre-existing behaviour and is not a regression.
		 */
		@Test
		void theLegacyBrowseRouteStillAuthorisesAnAdminCredential() {
			final var status = statusOfGet("/patrons/requests", ADMIN_TOKEN);

			assertThat(status, is(not(oneOf(HttpStatus.UNAUTHORIZED, HttpStatus.FORBIDDEN))));
		}

		/** Locate's ADMIN grant is the exception; it does not extend to anything else. */
		@Test
		void theLegacyRoutesAreNotOpenToADiscoveryCredential() {
			for (final var uri : List.of(
					"/patrons/requests/patrons/some-host-lms/requests?barcode=1234",
					"/patrons/requests")) {

				assertThat(uri, statusOfGet(uri, DISCOVERY_TOKEN),
					is(oneOf(HttpStatus.UNAUTHORIZED, HttpStatus.FORBIDDEN)));
			}
		}

		/** The legacy browse route admits ADMINISTRATOR and nothing else, not even CONSORTIUM_ADMIN. */
		@Test
		void theLegacyBrowseRouteIsAdminOnly() {
			assertThat(statusOfGet("/patrons/requests", CONSORTIUM_ADMIN_TOKEN),
				is(oneOf(HttpStatus.UNAUTHORIZED, HttpStatus.FORBIDDEN)));
		}

		/** The legacy barcode route keeps 8.71.0's roles: CONSORTIUM_ADMIN as well as ADMINISTRATOR. */
		@Test
		void theLegacyBarcodeRouteIsOpenToConsortiumAdmins() {
			final var response = client.toBlocking().exchange(
				HttpRequest.GET("/patrons/requests/patrons/some-host-lms/requests?barcode=1234")
					.bearerAuth(CONSORTIUM_ADMIN_TOKEN));

			assertThat(response.getStatus(), is(HttpStatus.OK));
		}

		@Test
		void neitherBarcodeRouteAdmitsALibraryAdminOrAnInternalCaller() {
			for (final var uri : List.of(
					"/patrons/requests/patrons/some-host-lms/requests?barcode=1234",
					"/patrons/requests/some-host-lms?barcode=1234")) {

				assertThat(uri, statusOfGet(uri, LIBRARY_ADMIN_TOKEN),
					is(oneOf(HttpStatus.UNAUTHORIZED, HttpStatus.FORBIDDEN)));
				assertThat(uri, statusOfGet(uri, INTERNAL_API_TOKEN),
					is(oneOf(HttpStatus.UNAUTHORIZED, HttpStatus.FORBIDDEN)));
			}
		}

		/** ...while the current barcode path keeps the role set it has always had. */
		@Test
		void theCurrentBarcodeRouteIsStillOpenToConsortiumAdmins() {
			final var response = client.toBlocking().exchange(
				HttpRequest.GET("/patrons/requests/some-host-lms?barcode=1234")
					.bearerAuth(CONSORTIUM_ADMIN_TOKEN));

			assertThat(response.getStatus(), is(HttpStatus.OK));
		}

		/** Reports the status of a GET whether it succeeded or failed. */
		private HttpStatus statusOfGet(String uri, String token) {
			try {
				return client.toBlocking().exchange(HttpRequest.GET(uri).bearerAuth(token)).getStatus();
			} catch (HttpClientResponseException e) {
				return e.getStatus();
			}
		}

		// ---- the anonymous directory stays anonymous ----

		@Test
		void theLibraryDirectoryNeedsNoCredential() {
			final var response = client.toBlocking().exchange(HttpRequest.GET("/discovery/libraries"));

			assertThat(response.getStatus(), is(HttpStatus.OK));
		}

		@Test
		void resolvingASignInIsRefusedWhileDiscoveryIsOff() {
			// With discovery off the route does not exist, and security refuses a route it has no rule for
			final var exception = assertThrows(HttpClientResponseException.class,
				() -> client.toBlocking().retrieve(
					HttpRequest.POST("/discovery/patrons/resolve",
						Map.of("agencyCode", "ab6", "principal", "someone")).bearerAuth(DISCOVERY_TOKEN)));

			assertThat(exception.getStatus(), is(HttpStatus.UNAUTHORIZED));
		}

		@Test
		void aStaffCredentialCannotResolveASignIn() {
			final var exception = assertThrows(HttpClientResponseException.class,
				() -> client.toBlocking().retrieve(
					HttpRequest.POST("/discovery/patrons/resolve",
						Map.of("agencyCode", "ab6", "principal", "someone")).bearerAuth(ADMIN_TOKEN)));

			assertThat(exception.getStatus(), is(oneOf(HttpStatus.UNAUTHORIZED, HttpStatus.FORBIDDEN)));
		}
	}

	/**
	 * The consortium level of the brand chain (N-1.1).
	 *
	 * DCB is the system of record for it, so that a discovery deployment does not keep a
	 * second hand-edited copy of the consortium's name that diverges from this one.
	 */
	@TestInstance(PER_CLASS)
	@Nested
	class DiscoveryConsortiumApiTests {

		@Inject
		@Client("/")
		private HttpClient client;

		@Inject
		private ConsortiumFixture consortiumFixture;

		@BeforeEach
		void beforeEach() {
			consortiumFixture.deleteAll();
		}

		@Test
		void shouldReturnTheConsortiumBrand() {
			// Arrange
			consortiumFixture.createConsortiumWithBrand("NORTHFIELD",
				"https://example.com/northfield.svg", "NORTHFIELD consortium",
				"Search every NORTHFIELD library at once.", "kInt");

			// Act
			final var brand = getBrand();

			// Assert
			assertThat(brand.name(), is("NORTHFIELD"));
			assertThat(brand.logoUrl(), is("https://example.com/northfield.svg"));
			assertThat(brand.logoAlt(), is("NORTHFIELD consortium"));
			assertThat(brand.welcome(), is("Search every NORTHFIELD library at once."));
			assertThat(brand.themeName(), is("kInt"));
		}

		/**
		 * A consortium that has uploaded nothing is not an error and must not be reported as
		 * one: its NAME is a complete brand level on its own, and a consumer renders that
		 * rather than substituting a logo belonging to somebody else.
		 */
		@Test
		void shouldReturnTheNameAloneWhenNothingElseIsConfigured() {
			// Arrange
			consortiumFixture.createConsortiumWithBrand("NORTHFIELD", null, null, null, null);

			// Act
			final var brand = getBrand();

			// Assert
			assertThat(brand.name(), is("NORTHFIELD"));
			assertThat(brand.logoUrl(), is(nullValue()));
			assertThat(brand.logoAlt(), is(nullValue()));
			assertThat(brand.welcome(), is(nullValue()));
			assertThat(brand.themeName(), is(nullValue()));
			assertThat(brand.headerIconUrl(), is(nullValue()));
			assertThat(brand.backgroundImageUrl(), is(nullValue()));
		}

		/**
		 * R-17d. The header icon is a separate field from the logo rather than a size of it:
		 * a lockup put in a 32px box is a squashed lockup, and a consumer that only has the
		 * logo should render nothing in the icon slot rather than the wrong thing.
		 *
		 * The background is decorative and carries no alt text, deliberately — there is no
		 * backgroundAlt here and there should not be. A mark identifies an organisation; a
		 * canvas does not, and labelling one gives a screen reader something to read out that
		 * means nothing.
		 */
		@Test
		void shouldReturnTheHeaderIconAndBackgroundSeparatelyFromTheLogo() {
			// Arrange
			consortiumFixture.createConsortiumWithBrandImages("NORTHFIELD",
				"https://example.com/northfield-lockup.png",
				"https://example.com/northfield-icon.png",
				"/discovery/brand-assets/" + "c".repeat(64) + ".jpg");

			// Act
			final var brand = getBrand();

			// Assert
			assertThat(brand.logoUrl(), is("https://example.com/northfield-lockup.png"));
			assertThat(brand.headerIconUrl(), is("https://example.com/northfield-icon.png"));
			assertThat(brand.backgroundImageUrl(),
				is("/discovery/brand-assets/" + "c".repeat(64) + ".jpg"));
		}

		/**
		 * An <img> with no alt text is an unlabelled image to a screen reader, and the
		 * consortium's name is always available to label it with. An administrator who
		 * uploads a mark and leaves the alt field blank must not be able to ship that.
		 */
		@Test
		void shouldNameTheLogoByTheConsortiumWhenNoAltTextIsConfigured() {
			// Arrange
			consortiumFixture.createConsortiumWithBrand("NORTHFIELD",
				"https://example.com/northfield.svg", null, null, null);

			// Act
			final var brand = getBrand();

			// Assert
			assertThat(brand.logoAlt(), is("NORTHFIELD"));
		}

		/**
		 * A standalone DCB has no consortium, and "there is no consortium here" is a
		 * different fact from "the consortium has filled nothing in". A consumer falls back
		 * to its own configuration on a 404 and renders a one-level chain, which is complete
		 * and correct rather than degraded.
		 */
		/**
		 * Discovery is not the consortium's website and must not pretend to be. A patron
		 * who arrived from a search engine needs a route back to opening hours, branches and
		 * joining — none of which this software holds.
		 */
		@Test
		void shouldReturnTheConsortiumWebsiteWhenItHasOne() {
			// Arrange
			consortiumFixture.createConsortiumWithWebsite("NORTHFIELD", "https://northfield.example.org",
				"https://support.northfield.example.org");

			// Act
			final var brand = getBrand();

			// Assert
			assertThat(brand.websiteUrl(), is("https://northfield.example.org"));
			assertThat(brand.supportUrl(), is("https://support.northfield.example.org"));
		}

		@Test
		void shouldReturnNoWebsiteOrSupportDeskWhenTheConsortiumHasNotSetThem() {
			// Arrange
			consortiumFixture.createConsortiumWithBrand("NORTHFIELD", null, null, null, null);

			// Act
			final var brand = getBrand();

			// Assert
			assertThat(brand.websiteUrl(), is(nullValue()));
			assertThat(brand.supportUrl(), is(nullValue()));
		}

		@Test
		void shouldReturnNotFoundWhenThereIsNoConsortium() {
			// Act
			final var exception = assertThrows(HttpClientResponseException.class, this::getBrand);

			// Assert
			assertThat(exception.getStatus(), is(HttpStatus.NOT_FOUND));
		}

		private ConsortiumBrand getBrand() {
			return client.toBlocking().retrieve(
				HttpRequest.GET("/discovery/consortium"), ConsortiumBrand.class);
		}
	}

	/**
	 * A library that is not enabled for borrowing cannot have a request placed
	 * through it — ResolvePatronPreflightCheck rejects it — so discovery must not
	 * offer it in the institution picker by default.
	 *
	 * The brand tests below (N-1.3) guard the join rather than the columns: the
	 * directory reaches `library` from `agency` across an FK with no unique
	 * constraint, and getting that wrong duplicates or drops entries in the login
	 * picker rather than merely losing a logo.
	 */
	@TestInstance(PER_CLASS)
	@Nested
	class DiscoveryLibrariesApiTests {
		private static final String HOST_LMS_CODE = "discovery-libraries-host-lms";

		@Inject
		@Client("/")
		private HttpClient client;

		@Inject
		private AgencyFixture agencyFixture;
		@Inject
		private HostLmsFixture hostLmsFixture;
		@Inject
		private LibraryFixture libraryFixture;

		@BeforeAll
		void beforeAll() {
			hostLmsFixture.deleteAll();
			hostLmsFixture.createSierraHostLms(HOST_LMS_CODE);
		}

		@BeforeEach
		void beforeEach() {
			// Libraries first: library.agency_id references agency(id).
			libraryFixture.deleteAll();
			agencyFixture.deleteAll();
		}

		/**
		 * Leave no library row behind.
		 *
		 * Rows left here outlive the class, and the next class to call agencyFixture.deleteAll()
		 * dies on library_agency_id_fkey, depending on which test JUnit ran last.
		 */
		@AfterAll
		void afterAll() {
			libraryFixture.deleteAll();
			agencyFixture.deleteAll();
		}

		@Test
		void shouldOnlyReturnLibrariesEnabledForBorrowingByDefault() {
			// Arrange
			defineAgency("borrowing-agency", true);
			defineAgency("non-borrowing-agency", false);
			defineAgency("unknown-borrowing-agency", null);

			// Act
			final var libraries = listLibraries("/discovery/libraries");

			// Assert
			assertThat(libraries.stream().map(LibraryGeo::code).toList(),
				contains("borrowing-agency"));
		}

		@Test
		void shouldReturnEveryLibraryWhenIncludeAllIsRequested() {
			// Arrange
			defineAgency("borrowing-agency", true);
			defineAgency("non-borrowing-agency", false);
			defineAgency("unknown-borrowing-agency", null);

			// Act
			final var libraries = listLibraries("/discovery/libraries?includeAll=true");

			// Assert
			assertThat(libraries.stream().map(LibraryGeo::code).toList(),
				containsInAnyOrder("borrowing-agency", "non-borrowing-agency", "unknown-borrowing-agency"));
		}

		@Test
		void shouldReturnTheLibrarysBrandWhenItHasOne() {
			// Arrange
			final var agency = defineAgency("branded-agency", true);
			defineLibraryFor(agency, "https://example.com/branded.svg", "Branded Library", "kInt");

			// Act
			final var libraries = listLibraries("/discovery/libraries");

			// Assert
			assertThat(libraries, hasSize(1));

			final var library = libraries.get(0);
			assertThat(library.brandLogoUrl(), is("https://example.com/branded.svg"));
			assertThat(library.brandLogoAlt(), is("Branded Library"));
			assertThat(library.defaultThemeName(), is("kInt"));
		}

		/**
		 * The common case on every deployment that has not filled the fields in, and the
		 * one a plain INNER JOIN would silently break: an agency with no library row must
		 * stay in the directory, unbranded, or the login picker loses most of its entries
		 * the day the brand columns ship.
		 */
		@Test
		void shouldReturnAnAgencyWithNoLibraryRowUnbranded() {
			// Arrange
			defineAgency("agency-with-no-library", true);

			// Act
			final var libraries = listLibraries("/discovery/libraries");

			// Assert
			assertThat(libraries, hasSize(1));

			final var library = libraries.get(0);
			assertThat(library.code(), is("agency-with-no-library"));
			assertThat(library.name(), is("agency-with-no-library"));
			assertThat(library.brandLogoUrl(), is(nullValue()));
			assertThat(library.brandLogoAlt(), is(nullValue()));
			assertThat(library.defaultThemeName(), is(nullValue()));
		}

		@Test
		void shouldNameTheLibraryByItsFullNameRatherThanItsAgencyName() {
			// Arrange
			final var agency = defineAgency("WESTBROOK_UNIVERSITY_ALMA", true);
			libraryFixture.saveLibrary(libraryFor(agency)
				.fullName("Westbrook University Library")
				.build());

			// Act
			final var libraries = listLibraries("/discovery/libraries");

			// Assert
			assertThat(libraries.get(0).name(), is("Westbrook University Library"));
		}

		@Test
		void shouldFallBackToTheAgencyNameWhenTheLibraryFullNameIsBlank() {
			// Arrange
			final var agency = defineAgency("agency-with-blank-library-name", true);
			libraryFixture.saveLibrary(libraryFor(agency).fullName("  ").build());

			// Act
			final var libraries = listLibraries("/discovery/libraries");

			// Assert
			assertThat(libraries.get(0).name(), is("agency-with-blank-library-name"));
		}

		@Test
		void shouldOrderTheDirectoryByTheNameItReturns() {
			// Arrange
			libraryFixture.saveLibrary(libraryFor(defineAgency("a-agency", true))
				.fullName("Zeta Library")
				.build());
			libraryFixture.saveLibrary(libraryFor(defineAgency("b-agency", true))
				.fullName("Alpha Library")
				.build());

			// Act
			final var libraries = listLibraries("/discovery/libraries");

			// Assert
			assertThat(libraries.stream().map(LibraryGeo::code).toList(),
				contains("b-agency", "a-agency"));
		}

		/**
		 * library.agency_id carries no unique constraint, so nothing in the schema stops a
		 * second library row pointing at one agency. Under a plain LEFT JOIN that agency
		 * would appear TWICE in the directory — one library rendered as two institutions in
		 * the picker, and a duplicate entry in every consumer that caches this list. The
		 * LATERAL ... LIMIT 1 is what makes one agency one row, and this is the test that
		 * fails if somebody simplifies it away.
		 */
		@Test
		void shouldReturnOneEntryPerAgencyEvenWithSeveralLibraryRows() {
			// Arrange
			final var agency = defineAgency("agency-with-two-libraries", true);
			defineLibraryFor(agency, "https://example.com/one.svg", "One", "openRS");
			defineLibraryFor(agency, "https://example.com/two.svg", "Two", "kInt");

			// Act
			final var libraries = listLibraries("/discovery/libraries");

			// Assert
			assertThat(libraries.stream().map(LibraryGeo::code).toList(),
				contains("agency-with-two-libraries"));
		}

		/**
		 * The credential labels and the library's own site.
		 *
		 * A library whose members have a *borrower number* and a *password* must not be shown
		 * "Library card number" and "PIN" on the one screen where wrong words stop a sign-in.
		 */
		@Test
		void shouldReturnTheLibrarysOwnCredentialWordsAndSite() {
			// Arrange
			final var agency = defineAgency("labelled-agency", true);
			libraryFixture.saveLibrary(libraryFor(agency)
				.principalLabel("Borrower number")
				.secretLabel("Password")
				.patronWebsite("https://library.example.org")
				.supportUrl("https://library.example.org/help")
				.build());

			// Act
			final var libraries = listLibraries("/discovery/libraries");

			// Assert
			assertThat(libraries, hasSize(1));

			final var library = libraries.get(0);
			assertThat(library.principalLabel(), is("Borrower number"));
			assertThat(library.secretLabel(), is("Password"));
			assertThat(library.patronWebsite(), is("https://library.example.org"));

			// A DIFFERENT destination from the website: "your search is broken" and "when do
			// you open" are not the same question and rarely the same desk.
			assertThat(library.supportUrl(), is("https://library.example.org/help"));
		}

		/**
		 * Null is the common case and means "use your own default wording", never a blank
		 * label. A consumer that rendered these unconditionally would show an empty caption
		 * above the card field on most libraries in a consortium.
		 */
		@Test
		void shouldReturnNullCredentialWordsWhenTheLibraryHasNotSetThem() {
			// Arrange
			final var agency = defineAgency("unlabelled-agency", true);
			libraryFixture.saveLibrary(libraryFor(agency).build());

			// Act
			final var libraries = listLibraries("/discovery/libraries");

			// Assert
			final var library = libraries.get(0);
			assertThat(library.principalLabel(), is(nullValue()));
			assertThat(library.secretLabel(), is(nullValue()));
			assertThat(library.patronWebsite(), is(nullValue()));
			assertThat(library.supportUrl(), is(nullValue()));
		}

		/**
		 * The scheme decides WHICH sort key shelf browse walks, and the index carries
		 * one per scheme — so a discovery service that cannot read it cannot order the sequence
		 * at all, and guessing would walk the wrong one and look entirely ordinary doing it.
		 */
		@Test
		void shouldReturnTheClassificationSchemeTheLibraryShelvesBy() {
			// Arrange
			final var agency = defineAgency("classified-agency", true);
			libraryFixture.saveLibrary(libraryFor(agency)
				.classificationScheme("DEWEY")
				.build());

			// Act
			final var libraries = listLibraries("/discovery/libraries");

			// Assert
			assertThat(libraries.get(0).classificationScheme(), is("DEWEY"));
		}

		@Test
		void shouldReturnNullWhenTheLibraryHasNotSaidWhichSchemeItShelvesBy() {
			// The common case, and it must stay distinguishable from a scheme: shelf browse is
			// withheld rather than guessed.
			final var agency = defineAgency("unclassified-agency", true);
			libraryFixture.saveLibrary(libraryFor(agency).build());

			assertThat(listLibraries("/discovery/libraries").get(0).classificationScheme(),
				is(nullValue()));
		}

		private DataAgency defineAgency(String code, Boolean isBorrowingAgency) {
			return defineAgency(code, isBorrowingAgency, null);
		}

		private DataAgency defineAgency(String code, Boolean isBorrowingAgency, String authProfile) {
			return agencyFixture.defineAgency(DataAgency.builder()
				.id(randomUUID())
				.code(code)
				.name(code)
				.isSupplyingAgency(true)
				.isBorrowingAgency(isBorrowingAgency)
				.authProfile(authProfile)
				.hostLms(hostLmsFixture.findByCode(HOST_LMS_CODE))
				.build());
		}

		/**
		 * A discovery service offers sign-in with a library account only where the agency has
		 * an authProfile. Offering it elsewhere sends the patron to a check the Host LMS
		 * refuses, which reads to them as a wrong password.
		 */
		@Test
		void shouldSayWhetherALibraryAcceptsALibraryCard() {
			// Arrange
			defineAgency("card-agency", true, "BASIC/BARCODE+PASSWORD");
			defineAgency("sso-only-agency", true, null);
			defineAgency("saml-agency", true, "saml");

			// Act
			final var libraries = listLibraries("/discovery/libraries");

			// Assert
			assertThat(libraries.stream()
				.filter(library -> library.code().equals("card-agency"))
				.findFirst().orElseThrow().acceptsLibraryCard(), is(true));

			assertThat(libraries.stream()
				.filter(library -> library.code().equals("sso-only-agency"))
				.findFirst().orElseThrow().acceptsLibraryCard(), is(false));

			assertThat("a SAML library signs its patrons in at their institution", libraries.stream()
				.filter(library -> library.code().equals("saml-agency"))
				.findFirst().orElseThrow().acceptsLibraryCard(), is(false));

			// Asserted on the wire, not only through the typed record: a boolean component reads
			// false whether the field was sent or omitted
			final var body = client.toBlocking().retrieve(HttpRequest.GET("/discovery/libraries"));

			assertThat(body, containsString("\"acceptsLibraryCard\":true"));
			assertThat(body, containsString("\"acceptsLibraryCard\":false"));
		}

		@Test
		void shouldSayWhetherALibraryChecksAPinOrAPassword() {
			// Arrange
			defineAgency("pin-agency", true, "BASIC/BARCODE+PIN");
			defineAgency("password-agency", true, "BASIC/BARCODE+PASSWORD");
			defineAgency("surname-agency", true, "BASIC/UNIQUE-ID+NAME");
			defineAgency("no-card-agency", true, null);

			// Act
			final var libraries = listLibraries("/discovery/libraries");

			// Assert
			assertThat(secretKindOf(libraries, "pin-agency"), is("PIN"));
			assertThat(secretKindOf(libraries, "password-agency"), is("PASSWORD"));
			assertThat(secretKindOf(libraries, "surname-agency"), is("NAME"));
			assertThat(secretKindOf(libraries, "no-card-agency"), is(nullValue()));
		}

		private static String secretKindOf(List<LibraryGeo> libraries, String code) {
			return libraries.stream()
				.filter(library -> library.code().equals(code))
				.findFirst().orElseThrow().secretKind();
		}

		private void defineLibraryFor(DataAgency agency, String logoUrl, String logoAlt,
			String themeName) {

			libraryFixture.saveLibrary(libraryFor(agency)
				.brandLogoUrl(logoUrl)
				.brandLogoAlt(logoAlt)
				.defaultThemeName(themeName)
				.build());
		}

		private Library.LibraryBuilder libraryFor(DataAgency agency) {
			return Library.builder()
				.id(randomUUID())
				.agencyCode(agency.getCode())
				.agency(agency)
				.fullName(agency.getCode())
				.shortName(agency.getCode())
				.abbreviatedName(agency.getCode());
		}

		private List<LibraryGeo> listLibraries(String uri) {
			return client.toBlocking().retrieve(HttpRequest.GET(uri),
				Argument.listOf(LibraryGeo.class));
		}
	}

	@TestInstance(PER_CLASS)
	@Nested
	class DiscoveryPickupLocationsApiTests {

		private static final String HOST_LMS_CODE = "discovery-pickup-host-lms";

		@Inject
		@Client("/")
		private HttpClient client;

		@Inject private HostLmsFixture hostLmsFixture;
		@Inject private AgencyFixture agencyFixture;
		@Inject private LocationFixture locationFixture;
		@Inject private LibraryFixture libraryFixture;
		@Inject private ConsortiumFixture consortiumFixture;
		private final DataAccess dataAccess = new DataAccess();
		@Inject private LibraryGroupMemberRepository groupMembers;
		@Inject private LocationRepository locationRepository;
		@Inject private LocationService locationService;

		private DataHostLms hostLms;

		@BeforeAll
		void beforeAll() {
			hostLmsFixture.deleteAll();
			hostLms = hostLmsFixture.createSierraHostLms(HOST_LMS_CODE);
		}

		@BeforeEach
		void beforeEach() {
			deleteEverythingThisClassWrites();
		}

		@AfterAll
		void afterAll() {
			deleteEverythingThisClassWrites();
		}

		// Members reference libraries and groups, libraries and locations reference agencies
		private void deleteEverythingThisClassWrites() {
			dataAccess.deleteAll(groupMembers.queryAll(), member -> groupMembers.delete(member.getId()));
			consortiumFixture.deleteAll();
			locationFixture.deleteAll();
			libraryFixture.deleteAll();
			agencyFixture.deleteAll();
		}

		@Test
		void anAgencyWithoutPickupAnywhereOffersOnlyItsOwnPickupLocations() {
			final var home = agencyFixture.defineAgency("pickup-home", "Home Library", hostLms);
			final var other = agencyFixture.defineAgency("pickup-other", "Other Library", hostLms);

			final var main = location(home, "Main desk", "home-main", true, false);
			final var branch = location(home, "Branch desk", "home-branch", true, false);
			location(home, "Stacks", "home-stacks", false, false);
			location(other, "Other desk", "other-desk", true, true);

			final var result = list("/discovery/pickup-locations?agencyCode=pickup-home");

			assertThat(result.locations(), containsInAnyOrder(
				new PickupLocation(main.getId(), "home-main", "Main desk", "pickup-home", "Home Library"),
				new PickupLocation(branch.getId(), "home-branch", "Branch desk", "pickup-home",
					"Home Library")));
			assertThat(result.hasMore(), is(false));
		}

		@Test
		void pickupAnywhereOffersEveryLibrarysLocationsEnabledForIt() {
			final var home = agencyFixture.defineAgency("pickup-home", "Home Library", hostLms);
			final var other = agencyFixture.defineAgency("pickup-other", "Other Library", hostLms);

			enablePickupAnywhereFor(home);

			final var homeEnabled = location(home, "Main desk", "home-main", true, true);
			location(home, "Branch desk", "home-branch", true, false);
			final var otherEnabled = location(other, "Other desk", "other-desk", true, true);
			location(other, "Other stacks", "other-stacks", false, true);

			final var result = list("/discovery/pickup-locations?agencyCode=pickup-home");

			assertThat(result.locations().stream().map(PickupLocation::id).toList(),
				containsInAnyOrder(homeEnabled.getId(), otherEnabled.getId()));
		}

		@Test
		void theIdReturnedIsTheOnePlacementResolvesAsThePickupLocation() {
			final var home = agencyFixture.defineAgency("pickup-home", "Home Library", hostLms);
			final var desk = location(home, "Main desk", "home-main", true, false);

			final var offered = list("/discovery/pickup-locations?agencyCode=pickup-home")
				.locations().get(0);

			// RequestWorkflowContextHelper.resolvePickupLocationAgency resolves the placed
			// pickupLocationCode through exactly this lookup
			final var resolved = singleValueFrom(locationService.findById(offered.id().toString()));

			assertThat(resolved.getId(), is(desk.getId()));
		}

		@Test
		void pagesAreBoundedAndSayWhetherMoreFollow() {
			final var home = agencyFixture.defineAgency("pickup-home", "Home Library", hostLms);

			location(home, "A desk", "home-a", true, false);
			location(home, "B desk", "home-b", true, false);

			final var first = list("/discovery/pickup-locations?agencyCode=pickup-home&size=1");
			final var second = list("/discovery/pickup-locations?agencyCode=pickup-home&size=1&page=1");

			assertThat(first.locations().stream().map(PickupLocation::code).toList(), contains("home-a"));
			assertThat(first.hasMore(), is(true));
			assertThat(second.locations().stream().map(PickupLocation::code).toList(), contains("home-b"));
			assertThat(second.hasMore(), is(false));

			final var oversized = list("/discovery/pickup-locations?agencyCode=pickup-home&size=5000");
			assertThat(oversized.size(), is(100));
			assertThat(oversized.locations(), hasSize(2));
		}

		@Test
		void anUnknownLibraryIsNotFound() {
			final var failure = assertThrows(HttpClientResponseException.class,
				() -> client.toBlocking().exchange(
					HttpRequest.GET("/discovery/pickup-locations?agencyCode=no-such-library")));

			assertThat(failure.getStatus(), is(HttpStatus.NOT_FOUND));
		}

		// No bearer: the route is as public as the library directory
		private PickupLocations list(String uri) {
			return client.toBlocking().retrieve(HttpRequest.GET(uri), PickupLocations.class);
		}

		private Location location(DataAgency agency, String name, String code, boolean isPickup,
			boolean enabledForPickupAnywhere) {

			return singleValueFrom(locationRepository.save(Location.builder()
				.id(randomUUID())
				.name(name)
				.code(code)
				.type("PICKUP")
				.isPickup(isPickup)
				.isEnabledForPickupAnywhere(enabledForPickupAnywhere)
				.isShelving(false)
				.isSupplyingLocation(false)
				.agency(agency)
				.build()));
		}

		private void enablePickupAnywhereFor(DataAgency agency) {
			final var consortium = consortiumFixture.createConsortium();
			consortiumFixture.enableSetting(consortium, PICKUP_ANYWHERE);

			final var library = libraryFixture.defineLibrary(agency.getCode(), null, null);

			singleValueFrom(groupMembers.save(LibraryGroupMember.builder()
				.id(randomUUID())
				.library(library)
				.libraryGroup(consortium.getLibraryGroup())
				.build()));
		}
	}
}
