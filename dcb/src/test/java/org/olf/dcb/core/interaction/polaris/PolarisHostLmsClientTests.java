package org.olf.dcb.core.interaction.polaris;

import static java.lang.Integer.parseInt;
import static java.lang.Long.parseLong;
import static java.time.ZoneOffset.UTC;
import static java.time.format.DateTimeFormatter.RFC_1123_DATE_TIME;
import static java.util.Collections.emptyList;
import static java.util.Locale.ENGLISH;
import static java.util.UUID.randomUUID;
import static org.hamcrest.CoreMatchers.allOf;
import static org.hamcrest.CoreMatchers.instanceOf;
import static org.hamcrest.CoreMatchers.notNullValue;
import static org.hamcrest.CoreMatchers.nullValue;
import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.contains;
import static org.hamcrest.Matchers.containsInAnyOrder;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.empty;
import static org.hamcrest.Matchers.equalTo;
import static org.hamcrest.Matchers.everyItem;
import static org.hamcrest.Matchers.hasEntry;
import static org.hamcrest.Matchers.hasItem;
import static org.hamcrest.Matchers.hasKey;
import static org.hamcrest.Matchers.hasProperty;
import static org.hamcrest.Matchers.hasSize;
import static org.hamcrest.Matchers.is;
import static org.hamcrest.Matchers.not;
import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.TestInstance.Lifecycle.PER_CLASS;
import static org.mockserver.model.HttpRequest.request;
import static org.mockserver.model.HttpResponse.response;
import static org.mockserver.model.MediaType.TEXT_XML;
import static org.mockserver.verify.VerificationTimes.exactly;
import static org.mockserver.verify.VerificationTimes.once;
import static org.olf.dcb.core.interaction.HostLmsClient.CanonicalItemState.AVAILABLE;
import static org.olf.dcb.core.interaction.HostLmsRequest.HOLD_CANCELLED;
import static org.olf.dcb.core.interaction.HostLmsRequest.HOLD_CONFIRMED;
import static org.olf.dcb.core.interaction.HostLmsRequest.HOLD_MISSING;
import static org.olf.dcb.core.interaction.HostLmsRequest.HOLD_READY;
import static org.olf.dcb.core.interaction.polaris.ApplicationServicesClient.ERR0210;
import static org.olf.dcb.core.interaction.polaris.ApplicationServicesClient.InformationMessage;
import static org.olf.dcb.core.interaction.polaris.ApplicationServicesClient.Prompt.ConfirmBibRecordDelete;
import static org.olf.dcb.core.interaction.polaris.ApplicationServicesClient.Prompt.ConfirmItemRecordDelete;
import static org.olf.dcb.core.interaction.polaris.ApplicationServicesClient.Prompt.DuplicateHoldRequests;
import static org.olf.dcb.core.interaction.polaris.ApplicationServicesClient.Prompt.ExceededTotalRequestLimit;
import static org.olf.dcb.core.interaction.polaris.ApplicationServicesClient.Prompt.LastCopyOrRecordOptions;
import static org.olf.dcb.core.interaction.polaris.ApplicationServicesClient.Prompt.NoDisplayInPAC;
import static org.olf.dcb.core.interaction.polaris.ApplicationServicesClient.Prompt.RequestLimitReached;
import static org.olf.dcb.core.interaction.polaris.ApplicationServicesClient.WorkflowResponse.InputRequired;
import static org.olf.dcb.core.interaction.polaris.PolarisConstants.VIRTUAL_PATRON_ADDRESS_CHECK_FALLBACK_YEARS;
import static org.olf.dcb.core.interaction.polaris.PolarisConstants.VIRTUAL_PATRON_ADDRESS_CHECK_YEARS;
import static org.olf.dcb.core.model.ItemStatusCode.CHECKED_OUT;
import static org.olf.dcb.core.model.WorkflowConstants.PICKUP_ANYWHERE_WORKFLOW;
import static org.olf.dcb.core.model.WorkflowConstants.STANDARD_WORKFLOW;
import static org.olf.dcb.test.IdentifierGenerator.generateBarcode;
import static org.olf.dcb.test.IdentifierGenerator.generateNumericLocalId;
import static org.olf.dcb.test.IdentifierGenerator.generateNumericLocalIdAsString;
import static org.olf.dcb.test.PublisherUtils.manyValuesFrom;
import static org.olf.dcb.test.PublisherUtils.singleValueFrom;
import static org.olf.dcb.test.matchers.HostLmsRequestMatchers.hasRawStatus;
import static org.olf.dcb.test.matchers.HostLmsRequestMatchers.hasStatus;
import static org.olf.dcb.test.matchers.ItemMatchers.hasAgencyCode;
import static org.olf.dcb.test.matchers.ItemMatchers.hasAgencyName;
import static org.olf.dcb.test.matchers.ItemMatchers.hasBarcode;
import static org.olf.dcb.test.matchers.ItemMatchers.hasCallNumber;
import static org.olf.dcb.test.matchers.ItemMatchers.hasCanonicalItemType;
import static org.olf.dcb.test.matchers.ItemMatchers.hasDueDate;
import static org.olf.dcb.test.matchers.ItemMatchers.hasHostLmsCode;
import static org.olf.dcb.test.matchers.ItemMatchers.hasLocalBibId;
import static org.olf.dcb.test.matchers.ItemMatchers.hasLocalItemType;
import static org.olf.dcb.test.matchers.ItemMatchers.hasLocalItemTypeCode;
import static org.olf.dcb.test.matchers.ItemMatchers.hasLocation;
import static org.olf.dcb.test.matchers.ItemMatchers.hasNoAgency;
import static org.olf.dcb.test.matchers.ItemMatchers.hasNoHostLmsCode;
import static org.olf.dcb.test.matchers.ItemMatchers.hasNoLocation;
import static org.olf.dcb.test.matchers.ItemMatchers.hasOwningContext;
import static org.olf.dcb.test.matchers.ItemMatchers.hasSourceHostLmsCode;
import static org.olf.dcb.test.matchers.ItemMatchers.hasStatus;
import static org.olf.dcb.test.matchers.ItemMatchers.hasZeroHoldCount;
import static org.olf.dcb.test.matchers.ItemMatchers.isNotSuppressed;
import static org.olf.dcb.test.matchers.LocalRequestMatchers.hasLocalId;
import static org.olf.dcb.test.matchers.LocalRequestMatchers.hasLocalStatus;
import static org.olf.dcb.test.matchers.LocalRequestMatchers.hasRawLocalStatus;
import static org.olf.dcb.test.matchers.LocalRequestMatchers.hasRequestedItemBarcode;
import static org.olf.dcb.test.matchers.LocalRequestMatchers.hasRequestedItemId;
import static org.olf.dcb.test.matchers.ThrowableMatchers.hasMessage;
import static org.olf.dcb.test.matchers.ThrowableMatchers.messageContains;
import static org.olf.dcb.test.matchers.ThrowableProblemMatchers.hasParameters;
import static org.olf.dcb.test.matchers.interaction.HttpResponseProblemMatchers.hasMessageForHostLms;
import static org.olf.dcb.test.matchers.interaction.HttpResponseProblemMatchers.hasNoRequestBody;
import static org.olf.dcb.test.matchers.interaction.HttpResponseProblemMatchers.hasRequestMethod;
import static org.olf.dcb.test.matchers.interaction.HttpResponseProblemMatchers.hasRequestUrl;
import static org.olf.dcb.test.matchers.interaction.HttpResponseProblemMatchers.hasResponseStatusCode;
import static org.olf.dcb.test.matchers.interaction.HttpResponseProblemMatchers.hasTextResponseBody;
import static org.olf.dcb.test.matchers.interaction.PatronMatchers.hasCanonicalPatronType;
import static org.olf.dcb.test.matchers.interaction.PatronMatchers.hasHomeLibraryCode;
import static org.olf.dcb.test.matchers.interaction.PatronMatchers.hasLocalBarcodes;
import static org.olf.dcb.test.matchers.interaction.PatronMatchers.hasLocalIds;
import static org.olf.dcb.test.matchers.interaction.PatronMatchers.hasLocalPatronType;
import static org.olf.dcb.test.matchers.interaction.PatronMatchers.hasNoLocalNames;
import static org.olf.dcb.test.matchers.interaction.PatronMatchers.isActive;
import static org.olf.dcb.test.matchers.interaction.PatronMatchers.isBlocked;
import static org.olf.dcb.test.matchers.interaction.PatronMatchers.isNotBlocked;
import static org.olf.dcb.test.matchers.interaction.PatronMatchers.isNotDeleted;
import static services.k_int.utils.StringUtils.convertIntegerToString;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.classic.spi.IThrowableProxy;
import ch.qos.logback.core.read.ListAppender;
import io.micronaut.http.client.exceptions.HttpClientResponseException;
import io.micronaut.json.tree.JsonNode;
import io.micrometer.core.instrument.MeterRegistry;
import jakarta.inject.Inject;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import org.hamcrest.Matcher;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockserver.client.MockServerClient;
import org.mockserver.verify.VerificationTimes;
import org.olf.dcb.core.HostLmsService;
import org.olf.dcb.core.interaction.Bib;
import org.olf.dcb.core.interaction.CancelHoldRequestParameters;
import org.olf.dcb.core.interaction.CheckoutItemCommand;
import org.olf.dcb.core.interaction.ConfigurationReport;
import org.olf.dcb.core.interaction.ConfigurationReport.CheckResult;
import org.olf.dcb.core.interaction.CreateItemCommand;
import org.olf.dcb.core.interaction.DeleteCommand;
import org.olf.dcb.core.interaction.HostLmsClient;
import org.olf.dcb.core.interaction.HostLmsClient.CanonicalItemState;
import org.olf.dcb.core.interaction.HostLmsItem;
import org.olf.dcb.core.interaction.HostLmsRenewal;
import org.olf.dcb.core.interaction.HostLmsRequest;
import org.olf.dcb.core.interaction.LocalRequest;
import org.olf.dcb.core.interaction.MappingValueCheck;
import org.olf.dcb.core.interaction.MappingVocabulary;
import org.olf.dcb.core.interaction.MultipleVirtualPatronsFound;
import org.olf.dcb.core.interaction.NotDcbsVirtualPatronException;
import org.olf.dcb.core.interaction.Patron;
import org.olf.dcb.core.interaction.PatronStatusUncheckedException;
import org.olf.dcb.core.interaction.PingResponse;
import org.olf.dcb.core.interaction.PlaceHoldRequestParameters;
import org.olf.dcb.core.interaction.PreventRenewalCommand;
import org.olf.dcb.core.interaction.VirtualPatronNotFound;
import org.olf.dcb.core.interaction.polaris.ApplicationServicesClient.AnswerData;
import org.olf.dcb.core.interaction.polaris.ApplicationServicesClient.AnswerExtension;
import org.olf.dcb.core.interaction.polaris.ApplicationServicesClient.BibInfo;
import org.olf.dcb.core.interaction.polaris.ApplicationServicesClient.BibliographicRecord;
import org.olf.dcb.core.interaction.polaris.ApplicationServicesClient.CirculationData;
import org.olf.dcb.core.interaction.polaris.ApplicationServicesClient.ItemRecord;
import org.olf.dcb.core.interaction.polaris.ApplicationServicesClient.ItemRecordFull;
import org.olf.dcb.core.interaction.polaris.ApplicationServicesClient.LibraryHold;
import org.olf.dcb.core.interaction.polaris.ApplicationServicesClient.MaterialType;
import org.olf.dcb.core.interaction.polaris.ApplicationServicesClient.PatronData;
import org.olf.dcb.core.interaction.polaris.ApplicationServicesClient.Prompt;
import org.olf.dcb.core.interaction.polaris.ApplicationServicesClient.RequestExtensionData;
import org.olf.dcb.core.interaction.polaris.ApplicationServicesClient.SysHoldRequest;
import org.olf.dcb.core.interaction.polaris.ApplicationServicesClient.WorkflowResponse;
import org.olf.dcb.core.interaction.polaris.PAPIAuthFilter.PatronAuthToken;
import org.olf.dcb.core.interaction.polaris.PAPIClient.ItemGetRow;
import org.olf.dcb.core.interaction.polaris.PAPIClient.ItemOperationResult;
import org.olf.dcb.core.interaction.polaris.PAPIClient.PatronCirculationBlocksResult;
import org.olf.dcb.core.interaction.polaris.PAPIClient.PatronRegistrationCreateResult;
import org.olf.dcb.core.interaction.polaris.PAPIClient.PatronValidateResult;
import org.olf.dcb.core.interaction.polaris.exceptions.FindVirtualPatronException;
import org.olf.dcb.core.interaction.polaris.exceptions.PolarisConfigurationException;
import org.olf.dcb.core.interaction.polaris.exceptions.PolarisWorkflowException;
import org.olf.dcb.core.interaction.shared.NoPatronTypeMappingFoundException;
import org.olf.dcb.core.model.BibRecord;
import org.olf.dcb.core.model.DataAgency;
import org.olf.dcb.core.model.DataHostLms;
import org.olf.dcb.core.model.Item;
import org.olf.dcb.core.model.ItemStatusCode;
import org.olf.dcb.core.model.Location;
import org.olf.dcb.core.model.PatronIdentity;
import org.olf.dcb.core.svc.AlarmsService;
import org.olf.dcb.dataimport.SourceImportProperties;
import org.olf.dcb.dataimport.job.SourceRecordService;
import org.olf.dcb.dataimport.job.model.SourceRecord;
import org.olf.dcb.dataimport.job.model.SourceRecord.ProcessingStatus;
import org.olf.dcb.ingest.model.IngestRecord;
import org.olf.dcb.storage.AlarmRepository;
import org.olf.dcb.storage.BibRepository;
import org.olf.dcb.storage.HostLmsRepository;
import org.olf.dcb.storage.SourceRecordRepository;
import org.olf.dcb.test.AgencyFixture;
import org.olf.dcb.test.BibRecordFixture;
import org.olf.dcb.test.HostLmsFixture;
import org.olf.dcb.test.ReferenceValueMappingFixture;
import org.olf.dcb.test.TestResourceLoaderProvider;
import org.olf.dcb.test.matchers.HostLmsRequestMatchers;
import org.olf.dcb.test.matchers.ItemMatchers;
import org.olf.dcb.test.matchers.interaction.HostLmsItemMatchers;
import org.olf.dcb.test.matchers.interaction.PatronMatchers;
import org.slf4j.LoggerFactory;
import org.zalando.problem.ThrowableProblem;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import services.k_int.test.mockserver.MockServerMicronautTest;

/**
 * The Polaris adapter's calls against MockServer. One class, so one application context. Classes that
 * need settings of their own stay apart.
 */
@MockServerMicronautTest
class PolarisHostLmsClientTests {
	/**
	 * Proves the token cache is actually wired into the Polaris auth filters, by counting
	 * the authentication requests Polaris receives.
	 *
	 * Each test uses its own Host LMS code because the cache is a singleton keyed by that code - a
	 * shared code would let one test inherit another's cached token.
	 */
	@TestInstance(PER_CLASS)
	@Nested
	class PolarisAuthTokenCachingTests {
		private static final String HOST = "polaris-token-caching-tests.com";
		private static final String BASE_URL = "https://" + HOST;

		@Inject
		private TestResourceLoaderProvider testResourceLoaderProvider;

		@Inject
		private HostLmsFixture hostLmsFixture;

		private MockPolarisFixture mockPolarisFixture;
		private MockServerClient mockServerClient;

		@BeforeAll
		void beforeAll(MockServerClient mockServerClient) {
			this.mockServerClient = mockServerClient;

			mockPolarisFixture = new MockPolarisFixture(HOST, mockServerClient,
				testResourceLoaderProvider);
		}

		@BeforeEach
		void beforeEach() {
			// Requests accumulate for the lifetime of the mock server, so counting them only means
			// anything if each test starts from a clean slate.
			mockServerClient.reset();
			hostLmsFixture.deleteAll();

			mockPolarisFixture.mockAppServicesStaffAuthentication();
			mockPolarisFixture.mockGetHoldRequestDefaults(5);
			mockPapi();
		}

		@Test
		void shouldOnlyAuthenticateOnceAcrossSeparateRequests() {
			final var hostLmsCode = "polaris-token-cache-enabled";

			createPolarisHostLms(hostLmsCode, "900");

			// A fresh client each time, exactly as HostLmsService hands one out per operation. This is
			// the case that used to cost two round trips to Polaris for every single call.
			callPolaris(hostLmsCode);
			callPolaris(hostLmsCode);

			mockPolarisFixture.verifyAppServicesStaffAuthentication(once());
		}

		@Test
		void shouldAuthenticateForEveryRequestWhenCachingIsDisabled() {
			final var hostLmsCode = "polaris-token-cache-disabled";

			createPolarisHostLms(hostLmsCode, "0");

			callPolaris(hostLmsCode);
			callPolaris(hostLmsCode);

			// The contrast that stops the test above passing for the wrong reason: with caching off
			// the handshake really does happen once per request.
			mockPolarisFixture.verifyAppServicesStaffAuthentication(exactly(2));
		}

		@Test
		void shouldRecoverTransparentlyWhenPolarisRejectsACachedToken() {
			final var hostLmsCode = "polaris-token-cache-invalidation";

			createPolarisHostLms(hostLmsCode, "900");

			mockServerClient.reset();
			mockPolarisFixture.mockAppServicesStaffAuthentication();
			// Registered first so it wins for the first request only
			mockPolarisFixture.mockGetHoldRequestDefaultsUnauthorisedOnce();
			mockPolarisFixture.mockGetHoldRequestDefaults(5);
			mockPapi();

			// The caller should never see the 401 - this is the whole point of the change. Before the
			// retry existed this call failed, and in the workflow that meant a terminal ERROR status.
			final var response = singleValueFrom(hostLmsFixture.createClient(hostLmsCode).ping());

			assertThat("Rejected token should have been recovered from", response.getStatus(), is("OK"));

			// Once for the token that was rejected, once for its replacement.
			mockPolarisFixture.verifyAppServicesStaffAuthentication(exactly(2));
			// The operation itself was genuinely re-sent rather than the error being swallowed.
			mockPolarisFixture.verifyGetHoldRequestDefaults(exactly(2));
		}

		@Test
		void shouldRetryOnlyOnceAndSurfaceTheOriginalProblem() {
			final var hostLmsCode = "polaris-permanent-401";

			createPolarisHostLms(hostLmsCode, "900");

			mockServerClient.reset();
			mockPolarisFixture.mockAppServicesStaffAuthentication();
			mockPolarisFixture.mockGetHoldRequestDefaultsAlwaysUnauthorised();

			// ping() reports failure rather than throwing, so a failed call surfaces as ERROR
			final var response = singleValueFrom(hostLmsFixture.createClient(hostLmsCode).ping());

			assertThat("A permanent 401 should still fail", response.getStatus(), is("ERROR"));
			// Exactly two attempts - retried once, then gave up. Not a loop.
			mockPolarisFixture.verifyGetHoldRequestDefaults(exactly(2));
		}

		@Test
		void shouldNotRetryWhenTheCredentialsThemselvesAreRejected() {
			final var hostLmsCode = "polaris-bad-credentials";

			createPolarisHostLms(hostLmsCode, "900");

			mockServerClient.reset();
			// A wrong staff password, not a stale token. Retrying would double the auth load at
			// exactly the moment authentication is failing.
			mockPolarisFixture.mockAppServicesStaffAuthenticationAlwaysUnauthorised();
			mockPolarisFixture.mockGetHoldRequestDefaults(5);

			final var response = singleValueFrom(hostLmsFixture.createClient(hostLmsCode).ping());

			assertThat(response.getStatus(), is("ERROR"));
			mockPolarisFixture.verifyAppServicesStaffAuthentication(once());
		}

		@Test
		void shouldSignInOnceMoreWhenTheFirstSignInIsNotAnswered() {
			final var hostLmsCode = "polaris-sign-in-timeout-once";

			// The limit applies to every call, the resent sign-in and the call behind it included, so it
			// must leave a busy test runner room to answer those: 1 second failed in CI
			createPolarisHostLms(hostLmsCode, "900", 3);

			mockServerClient.reset();
			// Registered first so it wins for the first sign-in only
			mockPolarisFixture.mockAppServicesStaffAuthenticationAnsweringAfterOnce(6000);
			mockPolarisFixture.mockAppServicesStaffAuthentication();
			mockPolarisFixture.mockGetHoldRequestDefaults(5);

			callPolaris(hostLmsCode);

			mockPolarisFixture.verifyAppServicesStaffAuthentication(exactly(2));
		}

		@Test
		void shouldSignInOnlyOnceMoreWhenPolarisNeverAnswers() {
			final var hostLmsCode = "polaris-sign-in-timeout-always";

			createPolarisHostLms(hostLmsCode, "900", 1);

			mockServerClient.reset();
			mockPolarisFixture.mockAppServicesStaffAuthenticationAlwaysAnsweringAfter(2000);
			mockPolarisFixture.mockGetHoldRequestDefaults(5);

			final var client = (PolarisLmsClient) hostLmsFixture.createClient(hostLmsCode);

			// The method's own fallback: the sign-in failed, so the defaults were never asked for
			assertThat(singleValueFrom(client.applicationServices().getHoldRequestDefaults()), is(999));

			mockPolarisFixture.verifyAppServicesStaffAuthentication(exactly(2));
			mockPolarisFixture.verifyGetHoldRequestDefaults(exactly(0));
		}

		// ping() also checks the PAPI key and reads the PAPI version; neither touches staff auth
		private void mockPapi() {
			mockPolarisFixture.mockPapiApiKeyAccepted();
			mockPolarisFixture.mockPapiApiVersion("7.6.1234");
		}

		@Test
		void shouldAuthenticateAgainAfterAStaffAuthThatReportedAnError() {
			final var hostLmsCode = "polaris-papi-staff-auth-error";

			createPolarisHostLms(hostLmsCode, "900");

			mockServerClient.reset();
			// Registered first so it wins for the first request only
			mockPolarisFixture.mockPapiStaffAuthenticationErrorOnce(-1);
			mockPolarisFixture.mockPapiStaffAuthentication();
			mockPolarisFixture.mockGetMaxBibId(
				"{ \"PAPIErrorCode\": 0, \"BibIDListRows\": [ { \"BibliographicRecordID\": 3 } ] }");

			assertThrows(RuntimeException.class, () -> findMissingRecords(hostLmsCode));

			final var recovered = assertDoesNotThrow(() -> findMissingRecords(hostLmsCode),
				"The refused staff auth should not have been reused");

			assertThat(recovered, is(empty()));
			mockPolarisFixture.verifyPapiStaffAuthentication(exactly(2));
		}

		private void createPolarisHostLms(String hostLmsCode, String tokenCacheTtlSeconds) {
			createPolarisHostLms(hostLmsCode, Map.of("token-cache-ttl-seconds", tokenCacheTtlSeconds));
		}

		private void createPolarisHostLms(String hostLmsCode, String tokenCacheTtlSeconds, int responseTimeoutSeconds) {
			createPolarisHostLms(hostLmsCode, Map.of("token-cache-ttl-seconds", tokenCacheTtlSeconds,
				"response-timeout-seconds", responseTimeoutSeconds));
		}

		private void createPolarisHostLms(String hostLmsCode, Map<String, Object> config) {
			final var key = "polaris-token-caching-key";
			final var secret = "polaris-token-caching-secret";

			hostLmsFixture.createPolarisHostLms(hostLmsCode, key, secret, BASE_URL, "TEST",
				key, secret, null, 73, config);
		}

		/**
		 * One GET behind the staff auth filter, the least entangled call available for counting
		 * authentication requests. Not ping(), which deliberately logs in afresh every time.
		 */
		private void callPolaris(String hostLmsCode) {
			final var client = (PolarisLmsClient) hostLmsFixture.createClient(hostLmsCode);

			// The mock answers 5 and the method's own fallback is 999, so a failed call cannot pass as a cache hit
			assertThat(singleValueFrom(client.applicationServices().getHoldRequestDefaults()), is(5));
		}

		/**
		 * Every bib up to the max id is already held, so the max id probe is the only call made: a
		 * single PAPI staff request.
		 */
		private List<SourceRecord> findMissingRecords(String hostLmsCode) {
			final var client = (PolarisLmsClient) hostLmsFixture.createClient(hostLmsCode);

			return manyValuesFrom(client.findMissingRecords(Flux.just("1", "2", "3")));
		}
	}

	@TestInstance(PER_CLASS)
	@Nested
	class PolarisConfigurationReportTests {
		private static final String HOST_LMS_CODE = "polaris-configuration";
		// HostLmsFixture sets logon-branch-id to 73
		private static final int ILL_LOCATION_ID = 50;

		@Inject
		private TestResourceLoaderProvider testResourceLoaderProvider;

		@Inject
		private HostLmsFixture hostLmsFixture;

		private MockPolarisFixture mockPolarisFixture;
		private MockServerClient mockServerClient;

		@BeforeAll
		void beforeAll(MockServerClient mockServerClient) {
			this.mockServerClient = mockServerClient;

			final var host = "polaris-configuration-tests.com";

			hostLmsFixture.deleteAll();

			hostLmsFixture.createPolarisHostLms(HOST_LMS_CODE, "key", "secret", "https://" + host,
				"TEST", "key", "secret", "default-agency-code", ILL_LOCATION_ID);

			mockPolarisFixture = new MockPolarisFixture(host, mockServerClient, testResourceLoaderProvider);
		}

		@BeforeEach
		void beforeEach() {
			mockServerClient.reset();

			mockPolarisFixture.mockPapiStaffAuthentication();
			mockPolarisFixture.mockAppServicesStaffAuthentication();

			mockPolarisFixture.mockListBranches(PAPIClient.OrganizationsGetResult.builder()
				.papiErrorCode(2)
				.organizationsGetRows(List.of(
					PAPIClient.OrganizationsGetRow.builder().organizationID(73).name("Central").build(),
					PAPIClient.OrganizationsGetRow.builder().organizationID(12).name("Eastside").build()))
				.build());

			mockPolarisFixture.mockListPatronCodes(PAPIClient.PatronCodesGetResult.builder()
				.papiErrorCode(1)
				.patronCodesRows(List.of(
					PAPIClient.PatronCodesRow.builder().patronCodeID(3).description("Adult").build()))
				.build());

			mockPolarisFixture.mockGetMaterialTypes(List.of(
				ApplicationServicesClient.MaterialType.builder().materialTypeID(1).description("Book").build()));
		}

		@Test
		void shouldCheckTheBranchSettingsAgainstPolarisBranches() {
			final var report = client().checkConfiguration().block();

			assertThat(report.status(), is(ConfigurationReport.Status.CHECKED));
			assertThat(resultOf(report, "logon-branch-id"), is(CheckResult.PRESENT));

			// 50 is configured as the ILL location, and Polaris has no such branch
			assertThat(resultOf(report, "item.ill-location-id"), is(CheckResult.MISSING));
		}

		@Test
		void shouldCheckEachVocabularyByTheIdDcbMapsOn() {
			final var client = client();

			assertThat(resultOf(client, MappingVocabulary.LOCATION, "12"), is(MappingValueCheck.Result.PRESENT));
			assertThat(resultOf(client, MappingVocabulary.ITEM_TYPE, "1"), is(MappingValueCheck.Result.PRESENT));
			assertThat(resultOf(client, MappingVocabulary.PATRON_TYPE, "3"), is(MappingValueCheck.Result.PRESENT));
			assertThat(resultOf(client, MappingVocabulary.PATRON_TYPE, "4"), is(MappingValueCheck.Result.MISSING));
		}

		@Test
		void shouldReportAnUnreadableListAsUnknownRatherThanMissing() {
			mockPolarisFixture.mockListPatronCodesServerError();

			final var check = client().checkMappingValue(MappingVocabulary.PATRON_TYPE, "3").block();

			assertThat(check.result(), is(MappingValueCheck.Result.UNKNOWN));
			assertThat(check.detail(), containsString("Could not read PATRON_TYPE"));
		}

		private HostLmsClient client() {
			return hostLmsFixture.createClient(HOST_LMS_CODE);
		}

		private static MappingValueCheck.Result resultOf(HostLmsClient client, MappingVocabulary vocabulary,
			String value) {

			return client.checkMappingValue(vocabulary, value).block().result();
		}

		private static CheckResult resultOf(ConfigurationReport report, String setting) {
			return report.checks().stream()
				.filter(check -> setting.equals(check.setting()))
				.findFirst()
				.orElseThrow(() -> new AssertionError("No check for " + setting))
				.result();
		}
	}

	/**
	 * What a failed Polaris request leaves in the log. Staff authentication sends the staff password
	 * in a reversible Basic header, and patron authentication sends the PIN in its body.
	 */
	@TestInstance(PER_CLASS)
	@Nested
	class PolarisFailureLoggingTests {
		private static final String HOST = "polaris-failure-logging-tests.com";
		private static final String BASE_URL = "https://" + HOST;

		private static final String DOMAIN = "TEST";
		private static final String STAFF_USERNAME = "staff-user";
		private static final String STAFF_PASSWORD = "staff-secret-8472";
		private static final String ACCESS_KEY = "access-secret-5519";
		private static final String PATRON_BARCODE = "barcode-27182";
		private static final String PATRON_PIN = "pin-31415";

		@Inject
		private TestResourceLoaderProvider testResourceLoaderProvider;

		@Inject
		private HostLmsFixture hostLmsFixture;

		private MockPolarisFixture mockPolarisFixture;
		private MockServerClient mockServerClient;

		private final Logger polarisLogger = (Logger) LoggerFactory.getLogger("org.olf.dcb.core.interaction.polaris");
		private final ListAppender<ILoggingEvent> captured = new ListAppender<>();
		private Level previousLevel;

		@BeforeAll
		void beforeAll(MockServerClient mockServerClient) {
			this.mockServerClient = mockServerClient;

			mockPolarisFixture = new MockPolarisFixture(HOST, mockServerClient, testResourceLoaderProvider);
		}

		@BeforeEach
		void beforeEach() {
			mockServerClient.reset();
			hostLmsFixture.deleteAll();

			hostLmsFixture.createPolarisHostLms("polaris-failure-logging", STAFF_USERNAME, STAFF_PASSWORD,
				BASE_URL, DOMAIN, "access-id", ACCESS_KEY, null, 73, Map.of("token-cache-ttl-seconds", "0"));

			// Every level: the rule is about what reaches any log, not only what reaches ERROR
			previousLevel = polarisLogger.getLevel();
			polarisLogger.setLevel(Level.TRACE);
			captured.list.clear();
			captured.start();
			polarisLogger.addAppender(captured);
		}

		@AfterEach
		void afterEach() {
			polarisLogger.detachAppender(captured);
			polarisLogger.setLevel(previousLevel);
		}

		@Test
		void shouldNotLogTheStaffCredentialWhenStaffAuthenticationFails() {
			mockPolarisFixture.mockAppServicesStaffAuthenticationAlwaysUnauthorised();

			final var response = singleValueFrom(hostLmsFixture.createClient("polaris-failure-logging").ping());

			assertThat(response.getStatus(), is("ERROR"));

			final var logged = loggedText();
			final var basicCredential = Base64.getEncoder().encodeToString(
				(DOMAIN + "\\" + STAFF_USERNAME + ":" + STAFF_PASSWORD).getBytes(StandardCharsets.UTF_8));

			assertThat(logged, hasItem(containsString("Polaris request failed")));
			assertThat(logged, not(hasItem(containsString(basicCredential))));
			assertThat(logged, not(hasItem(containsString(STAFF_PASSWORD))));
			assertThat(logged, not(hasItem(containsString(ACCESS_KEY))));
		}

		@Test
		void shouldNotLogThePatronsPinOrBarcodeWhenPatronAuthenticationFails() {
			mockPolarisFixture.mockPatronAuthenticationServerError();

			Mono.from(hostLmsFixture.createClient("polaris-failure-logging")
					.patronAuth("BASIC/BARCODE+PASSWORD", PATRON_BARCODE, PATRON_PIN))
				.onErrorResume(error -> Mono.empty())
				.block();

			final var logged = loggedText();

			assertThat(logged, hasItem(containsString("Polaris request failed")));
			assertThat(logged, not(hasItem(containsString(PATRON_PIN))));
			assertThat(logged, not(hasItem(containsString(PATRON_BARCODE))));
		}

		@Test
		void shouldRedactTheBarcodeInAPapiPath() {
			assertThat(PolarisLmsClient.redactedPath(
					"/PAPIService/REST/public/v1/1033/100/1/patron/" + PATRON_BARCODE + "/itemsout?x=1"),
				is("/PAPIService/REST/public/v1/1033/100/1/patron/{redacted}/itemsout"));
		}

		private List<String> loggedText() {
			final var text = new ArrayList<String>();

			for (ILoggingEvent event : captured.list) {
				text.add(event.getFormattedMessage());

				for (IThrowableProxy cause = event.getThrowableProxy(); cause != null; cause = cause.getCause()) {
					text.add(String.valueOf(cause.getMessage()));
				}
			}

			return text;
		}
	}

	@TestInstance(PER_CLASS)
	@Nested
	class PolarisLmsClientGetPatronTests {
		private static final String HOST_LMS_CODE = "polaris-get-patron";

		private static final String HOST = "polaris-hostlms-tests.com";
		private static final String BASE_URL = "https://" + HOST;

		@Inject
		private TestResourceLoaderProvider testResourceLoaderProvider;

		@Inject
		private HostLmsFixture hostLmsFixture;
		@Inject
		private ReferenceValueMappingFixture referenceValueMappingFixture;
		@Inject
		private AgencyFixture agencyFixture;

		private MockPolarisFixture mockPolarisFixture;

		@BeforeAll
		void beforeAll(MockServerClient mockServerClient) {
			agencyFixture.deleteAll();
			hostLmsFixture.deleteAll();

			final var key = "polaris-hostlms-test-key";
			final var secret = "polaris-hostlms-test-secret";
			final var domain = "TEST";

			hostLmsFixture.createPolarisHostLms(HOST_LMS_CODE, key,
				secret, BASE_URL, domain, key, secret);

			mockPolarisFixture = new MockPolarisFixture(HOST, mockServerClient,
				testResourceLoaderProvider);
		}

		@BeforeEach
		void beforeEach() {
			mockPolarisFixture.mockPapiStaffAuthentication();
			mockPolarisFixture.mockAppServicesStaffAuthentication();

			referenceValueMappingFixture.deleteAll();
		}

		@Test
		void shouldBeAbleToFindPatronById() {
			// Arrange
			final var localId = "5736265";
			final var barcode = "963856255";
			final var organisationId = "39";
			final var patronCode = "3";

			mockPolarisFixture.mockGetPatron(localId,
				PatronData.builder()
					.patronID((parseInt(localId)))
					.patronCodeID(parseInt(patronCode))
					.barcode(barcode)
					.organizationID(parseInt(organisationId))
					.build());

			mockPolarisFixture.mockGetPatronCirculationBlocks(barcode, circulationBlock(true));

			final var canonicalPatronType = "UNDERGRADUATE";

			definePatronTypeMapping(patronCode, canonicalPatronType);

			// Act
			final var patron = getPatronByIdentifier(localId);

			// Assert
			assertThat(patron, allOf(
				notNullValue(),
				hasLocalIds(localId),
				hasLocalPatronType(patronCode),
				hasCanonicalPatronType(canonicalPatronType),
				hasLocalBarcodes(barcode),
				hasHomeLibraryCode(organisationId),
				isActive(),
				isNotBlocked(),
				isNotDeleted()
			));
		}

		@Test
		void shouldBeAbleToFindBlockedPatronById() {
			// Arrange
			final var localId = "673663";
			final var barcode = "71282756";
			final var organisationId = "39";
			final var patronCodeId = "3";

			mockPolarisFixture.mockGetPatron(localId,
				PatronData.builder()
					.patronID((parseInt(localId)))
					.patronCodeID(parseInt(patronCodeId))
					.barcode(barcode)
					.organizationID(parseInt(organisationId))
					.build());

			mockPolarisFixture.mockGetPatronCirculationBlocks(barcode, circulationBlock(false));

			definePatronTypeMapping(patronCodeId, "UNDERGRADUATE");

			// Act
			final var patron = getPatron(localId);

			// Assert
			assertThat(patron, allOf(
				notNullValue(),
				isBlocked()
			));
		}

		@Test
		void shouldFailWhenCirculationBlocksDoNotSayWhetherThePatronCanCirculate() {
			final var localId = "8264569";
			final var barcode = "936525732";
			final var organisationId = "39";
			final var patronCodeId = "3";

			mockPolarisFixture.mockGetPatron(localId,
				PatronData.builder()
					.patronID((parseInt(localId)))
					.patronCodeID(parseInt(patronCodeId))
					.barcode(barcode)
					.organizationID(parseInt(organisationId))
					.build());

			mockPolarisFixture.mockGetPatronCirculationBlocks(barcode, circulationBlock(null));

			definePatronTypeMapping(patronCodeId, "UNDERGRADUATE");

			final var problem = assertThrows(PatronStatusUncheckedException.class,
				() -> getPatron(localId));

			assertThat(problem, isStatusUncheckedFor(localId));
			assertThat(problem.getCause(), allOf(instanceOf(CannotGetPatronBlocksProblem.class),
				hasMessage("Circulation blocks endpoint did not say whether the patron can circulate")));
		}

		@Test
		void shouldFailWhenCirculationBlocksEndpointReturnsError() {
			// Arrange
			final var localId = "2769363";
			final var barcode = "096285231";
			final var organisationId = "39";
			final var patronCodeId = "3";

			mockPolarisFixture.mockGetPatron(localId,
				PatronData.builder()
					.patronID((parseInt(localId)))
					.patronCodeID(parseInt(patronCodeId))
					.barcode(barcode)
					.organizationID(parseInt(organisationId))
					.build());

			mockPolarisFixture.mockGetPatronCirculationBlocks(barcode,
				PatronCirculationBlocksResult.builder()
					.papiErrorCode(-50)
					.errorMessage("Something went wrong")
					.build());

			definePatronTypeMapping(patronCodeId, "UNDERGRADUATE");

			// Act
			final var problem = assertThrows(PatronStatusUncheckedException.class,
				() -> getPatron(localId));

			// Assert
			assertThat(problem, isStatusUncheckedFor(localId));
			assertThat(problem.getCause(), allOf(instanceOf(CannotGetPatronBlocksProblem.class),
				hasMessage("Circulation blocks endpoint returned error code [%d] with message: %s"
					.formatted(-50, "Something went wrong"))));
		}

		@Test
		void shouldFailWhenCirculationBlocksEndpointReturnsGeneralFailure() {
			// Read as "not blocked" before: a -1 carries no CanPatronCirculate
			final var localId = "2769364";
			final var barcode = "096285232";
			final var patronCodeId = "3";

			mockPolarisFixture.mockGetPatron(localId,
				PatronData.builder()
					.patronID((parseInt(localId)))
					.patronCodeID(parseInt(patronCodeId))
					.barcode(barcode)
					.organizationID(39)
					.build());

			mockPolarisFixture.mockGetPatronCirculationBlocks(barcode,
				PatronCirculationBlocksResult.builder()
					.papiErrorCode(-1)
					.errorMessage("General Failure")
					.build());

			definePatronTypeMapping(patronCodeId, "UNDERGRADUATE");

			final var problem = assertThrows(PatronStatusUncheckedException.class,
				() -> getPatron(localId));

			assertThat(problem, isStatusUncheckedFor(localId));
			assertThat(problem.getCause(), allOf(instanceOf(CannotGetPatronBlocksProblem.class),
				hasMessage("Circulation blocks endpoint returned error code [-1] with message: General Failure")));
		}

		private static Matcher<Throwable> isStatusUncheckedFor(String localId) {
			return hasMessage("Could not check whether patron \"%s\" may borrow in \"%s\"".formatted(localId, HOST_LMS_CODE));
		}

		@Test
		void shouldFailWhenLocalPatronTypeCannotBeMappedToCanonical() {
			// Arrange
			final var localId = "1255193";
			final var barcode = "48275635";
			final var organisationId = "39";
			final var patronCodeId = "3";

			mockPolarisFixture.mockGetPatron(localId,
				PatronData.builder()
					.patronID((parseInt(localId)))
					.patronCodeID(parseInt(patronCodeId))
					.barcode(barcode)
					.organizationID(parseInt(organisationId))
					.build());

			// Act
			final var problem = assertThrows(NoPatronTypeMappingFoundException.class,
				() -> getPatron(localId));

			// Assert
			assertThat(problem, allOf(
				notNullValue(),
				hasMessage("Unable to map patronType %s:%s To DCB context"
					.formatted(HOST_LMS_CODE, patronCodeId))
			));
		}

		@Test
		void shouldFailToFindPatronByIdWhenServerErrorResponseIsReturned() {
			// Arrange
			final var localId = "6483613";

			mockPolarisFixture.mockGetPatronServerErrorResponse(localId);

			// Act
			final var problem = assertThrows(ThrowableProblem.class, () -> getPatron(localId));

			// Assert
			assertThat(problem, allOf(
				notNullValue(),
				hasMessageForHostLms(HOST_LMS_CODE),
				hasResponseStatusCode(500),
				hasTextResponseBody("Something went wrong"),
				hasRequestMethod("GET"),
				hasNoRequestBody(),
				hasRequestUrl(patronUrl(localId))
			));
		}

		private Patron getPatron(String localId) {
			final var client = hostLmsFixture.createClient(HOST_LMS_CODE);

			return singleValueFrom(client.getPatronByLocalId(localId));
		}

		private Patron getPatronByIdentifier(String localId) {
			final var client = hostLmsFixture.createClient(HOST_LMS_CODE);

			return singleValueFrom(client.getPatronByIdentifier(localId));
		}

		private static String patronUrl(String patronId) {
			return "%s/polaris.applicationservices/api/v1/eng/20/polaris/73/1/patrons/%s"
				.formatted(BASE_URL, patronId);
		}

		private static PatronCirculationBlocksResult circulationBlock(Boolean canPatronCirculate) {
			return PatronCirculationBlocksResult.builder()
				.canPatronCirculate(canPatronCirculate)
				.build();
		}

		private void definePatronTypeMapping(String patronCode, String canonicalValue) {
			referenceValueMappingFixture.defineNumericPatronTypeRangeMapping(HOST_LMS_CODE,
				parseLong(patronCode), parseLong(patronCode), "DCB", canonicalValue);
		}
	}

	@TestInstance(PER_CLASS)
	@Nested
	class PolarisLmsClientTests {
		@Inject
		private MeterRegistry meterRegistry;

		private static final String CATALOGUING_HOST_LMS_CODE = "polaris-cataloguing";
		private static final String TITLE_HOLDS_HOST_LMS_CODE = "polaris-title-holds";
		private static final String TITLE_UNFILLED_HOST_LMS_CODE = "polaris-title-unfilled";
		private static final String TITLE_PER_COPY_HOST_LMS_CODE = "polaris-title-per-copy";
		private static final String TITLE_PER_COPY_LISTED_HOST_LMS_CODE = "polaris-title-per-copy-listed";

		// Polaris block type raised by a lapsed address check date (verify patron data)
		private static final int VERIFY_PATRON_DATA_BLOCK = 3;
		// Polaris block type raised when the patron's registration has expired
		private static final int REGISTRATION_HAS_EXPIRED_BLOCK = 100;
		private static final String CIRCULATING_HOST_LMS_CODE = "polaris-circulating";
		private static final int ILL_LOCATION_ID = 50;
		// Saved without the validator, as REST and the configuration import do
		private static final String ILL_FLOW_HOST_LMS_CODE = "polaris-ill-flow";
		private static final String NO_CHECKOUT_OVERRIDE_HOST_LMS_CODE = "polaris-no-override";

		@Inject
		private TestResourceLoaderProvider testResourceLoaderProvider;

		@Inject
		private HostLmsFixture hostLmsFixture;
		@Inject
		private ReferenceValueMappingFixture referenceValueMappingFixture;
		@Inject
		private AgencyFixture agencyFixture;
		@Inject
		private AlarmRepository alarmRepository;
		@Inject
		private PolarisReferenceDataCache referenceDataCache;

		private MockPolarisFixture mockPolarisFixture;

		@BeforeAll
		void beforeAll(MockServerClient mockServerClient) {
			final var host = "polaris-hostlms-tests.com";
			final var baseUrl = "https://" + host;
			final var key = "test-key";
			final var secret = "test-secret";
			final var domain = "TEST";

			agencyFixture.deleteAll();
			hostLmsFixture.deleteAll();

			hostLmsFixture.createPolarisHostLms(CATALOGUING_HOST_LMS_CODE, key,
				secret, baseUrl, domain, key, secret, "default-agency-code",
				ILL_LOCATION_ID, Map.of("virtual-patron-email", "ill-notices@consortium.example.org"));

			hostLmsFixture.createPolarisHostLms(CIRCULATING_HOST_LMS_CODE, key,
				secret, baseUrl, domain, key, secret);
			hostLmsFixture.clearRulesetNamesAsTheAdminUiDoes(CATALOGUING_HOST_LMS_CODE);
			hostLmsFixture.clearRulesetNamesAsTheAdminUiDoes(CIRCULATING_HOST_LMS_CODE);

			hostLmsFixture.createPolarisHostLms(ILL_FLOW_HOST_LMS_CODE, key,
				secret, baseUrl, domain, key, secret, "default-agency-code",
				ILL_LOCATION_ID, Map.of("borrower-lending-flow", "ILL"));

			hostLmsFixture.createPolarisHostLms(NO_CHECKOUT_OVERRIDE_HOST_LMS_CODE, key,
				secret, baseUrl, domain, key, secret, "default-agency-code",
				ILL_LOCATION_ID, Map.of("override-blocks-at-checkout", false));

			hostLmsFixture.createPolarisHostLms(TITLE_HOLDS_HOST_LMS_CODE, key,
				secret, baseUrl, domain, key, secret, "default-agency-code",
				ILL_LOCATION_ID, Map.of("renewal-blocking-holds", "title"));

			hostLmsFixture.createPolarisHostLms(TITLE_UNFILLED_HOST_LMS_CODE, key,
				secret, baseUrl, domain, key, secret, "default-agency-code",
				ILL_LOCATION_ID, Map.of("renewal-blocking-holds", "title-unfilled"));

			hostLmsFixture.createPolarisHostLms(TITLE_PER_COPY_HOST_LMS_CODE, key,
				secret, baseUrl, domain, key, secret, "default-agency-code",
				ILL_LOCATION_ID, Map.of("renewal-blocking-holds", "title-per-copy", "renewal-blocking-title-holds-per-copy", 2));

			hostLmsFixture.createPolarisHostLms(TITLE_PER_COPY_LISTED_HOST_LMS_CODE, key,
				secret, baseUrl, domain, key, secret, "default-agency-code",
				ILL_LOCATION_ID, Map.of("renewal-blocking-holds", "title-per-copy", "renewal-blocking-title-holds-per-copy", 2,
					"renewal-blocking-copy-statuses", List.of("In", "Out", "Held", "Transferred", "In-Transit", "Shelving",
						"Routed", "EContent External Loan")));

			mockPolarisFixture = new MockPolarisFixture(host,
				mockServerClient, testResourceLoaderProvider);
		}

		@BeforeEach
		void beforeEach() {
			mockPolarisFixture.mockPapiStaffAuthentication();
			mockPolarisFixture.mockAppServicesStaffAuthentication();
			mockPolarisFixture.mockNoLocalHoldsUnlessMocked();

			referenceValueMappingFixture.deleteAll();

			// Tests mock different status lists for the same hosts
			List.of(CATALOGUING_HOST_LMS_CODE, CIRCULATING_HOST_LMS_CODE, ILL_FLOW_HOST_LMS_CODE,
				NO_CHECKOUT_OVERRIDE_HOST_LMS_CODE, TITLE_HOLDS_HOST_LMS_CODE, TITLE_UNFILLED_HOST_LMS_CODE,
				TITLE_PER_COPY_HOST_LMS_CODE, TITLE_PER_COPY_LISTED_HOST_LMS_CODE).forEach(referenceDataCache::invalidate);
		}

		@Test
		void shouldAnswerEmptyForABarcodePolarisDoesNotKnow() {
			// Either spelling of the path: the point is that a space makes a request at all
			mockPolarisFixture.mockGetItemRecordNotFound("NO%20SUCH-BARCODE");
			mockPolarisFixture.mockGetItemRecordNotFound("NO SUCH-BARCODE");

			final var client = hostLmsFixture.createClient(CIRCULATING_HOST_LMS_CODE);

			// Not a substituted MISSING item, which a walk-up read as "not available"
			assertThat(client.getItemByBarcode("NO SUCH-BARCODE").blockOptional().isPresent(), is(false));
		}

		@Test
		void shouldBeAbleToGetItemsByBibIdWithDefaultAgency() {
			// Arrange
			defineItemTypeRangeMapping();

			agencyFixture.defineAgency("default-agency-code", "Default Agency",
				hostLmsFixture.findByCode(CIRCULATING_HOST_LMS_CODE));

			mockPolarisFixture.mockGetMaterialTypes(List.of(bookMaterialType()));
			mockPolarisFixture.mockGetItemStatuses(List.of(checkedOutStatus()));

			meterRegistry.find("http.client.requests").tag("serviceId", "polaris-hostlms-tests.com")
				.meters().forEach(meterRegistry::remove);

			// Different record IDs must share the same operation timer.
			for (var bibId : List.of(generateNumericLocalId(), generateNumericLocalId())) {
				final var itemId = generateNumericLocalId();
				final var barcode = generateBarcode();
				final var dueDate = generateDueDate(7);
				final var callNumber = "E Bellini Mario";

				mockPolarisFixture.mockGetItemsForBib(bibId, List.of(
					ItemGetRow.builder()
						.ItemRecordID(itemId)
						.BibliographicRecordID(bibId)
						.Barcode(barcode)
						.MaterialType("Book")
						.IsDisplayInPAC(true)
						.CircStatus(checkedOutCirculationStatus())
						.DueDate(formatDueDate(dueDate))
						.LocationID(15)
						.CallNumber(callNumber)
						.build()));

				// Act
				final var items = getItems(bibId, CATALOGUING_HOST_LMS_CODE);

				// Assert
				assertThat(items, hasSize(1));

				assertThat(items.get(0), allOf(
					ItemMatchers.hasLocalId(itemId),
					hasStatus(CHECKED_OUT),
					hasDueDate(dueDate),
					hasNoLocation(),
					hasBarcode(barcode),
					hasCallNumber(callNumber),
					hasLocalBibId(bibId),
					hasLocalItemType("Book"),
					hasLocalItemTypeCode("3"),
					hasCanonicalItemType("loanable-item"),
					hasZeroHoldCount(),
					isNotSuppressed(),
					ItemMatchers.isNotDeleted(),
					hasAgencyCode("default-agency-code"),
					hasAgencyName("Default Agency"),
					hasHostLmsCode(CIRCULATING_HOST_LMS_CODE),
					hasSourceHostLmsCode(CATALOGUING_HOST_LMS_CODE),
					hasOwningContext(CIRCULATING_HOST_LMS_CODE)
				));
			}

			final var timers = meterRegistry.find("http.client.requests").tag("serviceId", "polaris-hostlms-tests.com")
				.tag("uri", "/PAPIService/REST/protected/{version}/{language}/{appId}/{orgId}/{token}/synch/items/bibid/{bibId}").timers();
			assertThat(timers, hasSize(1));
			assertThat(timers.iterator().next().count(), is(2L));
		}

		@Test
		void shouldBeAbleToGetItemsByBibIdWithShelfLocationMapping() {
			// Arrange
			defineItemTypeRangeMapping();

			agencyFixture.defineAgency("mapped-agency-code", "Mapped Agency",
				hostLmsFixture.findByCode(CIRCULATING_HOST_LMS_CODE));

			final var locationId = 15;

			referenceValueMappingFixture.defineLocationToAgencyMapping(CIRCULATING_HOST_LMS_CODE,
				convertIntegerToString(locationId), "mapped-agency-code");

			final var bibId = generateNumericLocalId();
			final var itemId = generateNumericLocalId();
			final var barcode = generateBarcode();
			final var dueDate = generateDueDate(14);
			final var callNumber = "E Bellini Mario";

			mockPolarisFixture.mockGetItemsForBib(bibId, List.of(
				ItemGetRow.builder()
					.ItemRecordID(itemId)
					.BibliographicRecordID(bibId)
					.Barcode(barcode)
					.MaterialType("Book")
					.IsDisplayInPAC(true)
					.CircStatus(checkedOutCirculationStatus())
					.DueDate(formatDueDate(dueDate))
					.LocationID(locationId)
					.ShelfLocation("Bestseller")
					.CallNumber(callNumber)
					.build()));

			mockPolarisFixture.mockGetMaterialTypes(List.of(bookMaterialType()));
			mockPolarisFixture.mockGetItemStatuses(List.of(checkedOutStatus()));

			// Act
			final var items = getItems(bibId, CIRCULATING_HOST_LMS_CODE);

			// Assert
			assertThat(items, hasSize(1));

			assertThat(items.get(0),
				allOf(
					ItemMatchers.hasLocalId(itemId),
					hasStatus(CHECKED_OUT),
					hasDueDate(dueDate),
					hasLocation("Bestseller", "15"),
					hasBarcode(barcode),
					hasCallNumber(callNumber),
					hasLocalBibId(bibId),
					hasLocalItemType("Book"),
					hasLocalItemTypeCode("3"),
					hasCanonicalItemType("loanable-item"),
					hasZeroHoldCount(),
					isNotSuppressed(),
					ItemMatchers.isNotDeleted(),
					hasAgencyCode("mapped-agency-code"),
					hasAgencyName("Mapped Agency"),
					hasHostLmsCode(CIRCULATING_HOST_LMS_CODE),
					hasSourceHostLmsCode(CIRCULATING_HOST_LMS_CODE),
					hasOwningContext(CIRCULATING_HOST_LMS_CODE)
			));
		}

		@Test
		void shouldBeAbleToGetItemsByBibIdWithNoAgency() {
			// Arrange
			final var bibId = generateNumericLocalId();
			final var itemId = generateNumericLocalId();
			final var barcode = generateBarcode();
			final var dueDate = generateDueDate(14);
			final var callNumber = "E Bellini Mario";

			mockPolarisFixture.mockGetItemsForBib(bibId, List.of(
				ItemGetRow.builder()
					.ItemRecordID(itemId)
					.BibliographicRecordID(bibId)
					.Barcode(barcode)
					.MaterialType("Book")
					.IsDisplayInPAC(true)
					.CircStatus(checkedOutCirculationStatus())
					.DueDate(formatDueDate(dueDate))
					.CallNumber(callNumber)
					.build()));

			mockPolarisFixture.mockGetMaterialTypes(List.of(bookMaterialType()));
			mockPolarisFixture.mockGetItemStatuses(List.of(checkedOutStatus()));

			// Act
			final var items = getItems(bibId, CIRCULATING_HOST_LMS_CODE);

			// Assert
			assertThat(items, hasSize(1));

			assertThat(items.get(0), allOf(
				notNullValue(),
				ItemMatchers.hasLocalId(itemId),
				hasStatus(CHECKED_OUT),
				hasDueDate(dueDate),
				hasNoLocation(),
				hasBarcode(barcode),
				hasCallNumber(callNumber),
				hasLocalBibId(bibId),
				hasLocalItemType("Book"),
				hasLocalItemTypeCode("3"),
				// Note: if there is no agency we cannot use the owning context to get the canonical item type
				hasCanonicalItemType("UNKNOWN - No mapping found"),
				hasZeroHoldCount(),
				isNotSuppressed(),
				ItemMatchers.isNotDeleted(),
				hasNoAgency(),
				hasNoHostLmsCode(),
				hasSourceHostLmsCode(CIRCULATING_HOST_LMS_CODE),
				hasOwningContext(CIRCULATING_HOST_LMS_CODE)
			));
		}

		@Test
		void anItemWithAStatusMissingFromTheLibrarysListIsUnknownAndTheOthersAreRead() {
			final var bibId = generateNumericLocalId();
			final var knownItemId = generateNumericLocalId();
			final var unknownItemId = generateNumericLocalId();

			mockPolarisFixture.mockGetItemsForBib(bibId, List.of(
				ItemGetRow.builder()
					.ItemRecordID(knownItemId)
					.BibliographicRecordID(bibId)
					.Barcode(generateBarcode())
					.MaterialType("Book")
					.IsDisplayInPAC(true)
					.CircStatus(checkedOutCirculationStatus())
					.build(),
				ItemGetRow.builder()
					.ItemRecordID(unknownItemId)
					.BibliographicRecordID(bibId)
					.Barcode(generateBarcode())
					.MaterialType("Book")
					.IsDisplayInPAC(true)
					.CircStatus("A status added after DCB read the list")
					.build()));

			mockPolarisFixture.mockGetMaterialTypes(List.of(bookMaterialType()));
			mockPolarisFixture.mockGetItemStatuses(List.of(checkedOutStatus()));

			final var items = getItems(bibId, CIRCULATING_HOST_LMS_CODE);

			assertThat(items, containsInAnyOrder(
				allOf(ItemMatchers.hasLocalId(knownItemId), hasStatus(CHECKED_OUT)),
				allOf(ItemMatchers.hasLocalId(unknownItemId), hasStatus(ItemStatusCode.UNKNOWN))));
		}

		@Test
		void fetchesPolarisReferenceDataOnceForManyItems() {
			final var bibId = generateNumericLocalId();
			final var itemRows = IntStream.range(0, 12)
				.mapToObj(index -> ItemGetRow.builder()
					.ItemRecordID(generateNumericLocalId())
					.BibliographicRecordID(bibId)
					.Barcode(generateBarcode())
					.MaterialType("Book")
					.IsDisplayInPAC(true)
					.CircStatus(checkedOutCirculationStatus())
					.build())
				.toList();

			mockPolarisFixture.mockGetItemsForBib(bibId, itemRows);
			mockPolarisFixture.mockGetMaterialTypes(List.of(bookMaterialType()));
			mockPolarisFixture.mockGetItemStatuses(List.of(checkedOutStatus()));

			final var items = getItems(bibId, CIRCULATING_HOST_LMS_CODE);
			// A second client for the same library, as the next availability check builds
			getItems(bibId, CIRCULATING_HOST_LMS_CODE);

			assertThat(items, hasSize(itemRows.size()));
			mockPolarisFixture.verifyGetItemStatuses(
				org.mockserver.verify.VerificationTimes.exactly(1));
			mockPolarisFixture.verifyGetMaterialTypes(
				org.mockserver.verify.VerificationTimes.exactly(1));
		}

		@Test
		void shouldBeAbleToAuthenticatePatron() {
			// Arrange
			final var patronId = generateNumericLocalId();
			final var barcode = generateBarcode();
			final var branchId = 39;
			final var patronCodeId = 5;

			// Secret and token taken from hardcoded examples previously used in tests
			mockPolarisFixture.mockPatronAuthentication(PatronAuthToken.builder()
				.accessSecret("$2a$10$0GyinbyF8WfXoi7Rod.jYug2MXs5PWzX.7oavrEZt5tE7RbLeinVe")
				.accessToken("$2a$10$0GyinbyF8WfXoi7Rod.jYug2MXs5PWzX.7oavrEZt5tE7RbLeinVe")
				.patronID(patronId)
				.build());

			mockPolarisFixture.mockGetPatronByBarcode(barcode, PatronValidateResult.builder()
				.PatronID(patronId)
				.Barcode(barcode)
				.AssignedBranchID(branchId)
				.PatronCodeID(patronCodeId)
				.ValidPatron(true)
				.build());

			// Act
			final var client = hostLmsFixture.createClient(CATALOGUING_HOST_LMS_CODE);

			final var patron = singleValueFrom(client.patronAuth(
				"BASIC/BARCODE+PASSWORD", barcode, "password123"));

			// Assert
			assertThat(patron, allOf(
				PatronMatchers.hasLocalIds(convertIntegerToString(patronId)),
				hasLocalBarcodes(barcode),
				hasHomeLibraryCode(convertIntegerToString(branchId)),
				hasNoLocalNames(),
				hasLocalPatronType(patronCodeId)
			));
		}

		@Test
		void shouldBeAbleToFindVirtualPatron() {
			// Arrange
			final var localId = generateNumericLocalId();
			final var barcode = generateBarcode();
			final var organisationId = "39";
			final var patronCodeId = "3";

			mockPolarisFixture.mockPatronSearch(barcode, barcode, localId);

			mockPolarisFixture.mockGetPatron(localId,
				ApplicationServicesClient.PatronData.builder()
					.patronID((localId))
					.patronCodeID(parseInt(patronCodeId))
					.barcode(barcode)
					.organizationID(parseInt(organisationId))
					.build());

			mockPolarisFixture.mockGetPatronCirculationBlocks(barcode,
				PatronCirculationBlocksResult.builder()
					.canPatronCirculate(true)
					.build());

			mockPolarisFixture.mockGetPatronBlocksSummary(localId);

			final var canonicalPatronType = "UNDERGRADUATE";

			referenceValueMappingFixture.defineNumericPatronTypeRangeMapping(CATALOGUING_HOST_LMS_CODE,
				parseLong(patronCodeId), parseLong(patronCodeId), "DCB", canonicalPatronType);

			// Act
			final var client = hostLmsFixture.createClient(CATALOGUING_HOST_LMS_CODE);

			final var patron = org.olf.dcb.core.model.Patron.builder()
				.id(randomUUID())
				.patronIdentities(List.of(
					PatronIdentity.builder()
						.localId(convertIntegerToString(localId))
						.localBarcode(barcodeAsSerialisedList(barcode))
						.resolvedAgency(DataAgency.builder()
							.code("known-agency")
							.build())
						.homeIdentity(true)
						.build()
				))
				.build();

			final var foundPatron = singleValueFrom(client.findVirtualPatron(patron));

			// Assert
			assertThat(foundPatron, allOf(
				notNullValue(),
				hasLocalIds(convertIntegerToString(localId)),
				hasLocalPatronType(patronCodeId),
				hasCanonicalPatronType(canonicalPatronType),
				hasLocalBarcodes(barcode),
				hasHomeLibraryCode(organisationId),
				isNotBlocked()
			));

			// DCB appends a prefix to the barcode used in the generated field for the virtual patron
			mockPolarisFixture.verifyPatronSearch(barcode);
		}

		@Test
		void shouldExpireAVirtualPatronStaffRetire() {
			final var patronId = generateNumericLocalId();
			final var barcode = "DCB-" + generateBarcode();

			mockPolarisFixture.mockGetPatronBarcode(patronId, barcode);
			mockPolarisFixture.mockUpdatePatronDates(barcode, 0);

			final var client = hostLmsFixture.createClient(CATALOGUING_HOST_LMS_CODE);
			singleValueFrom(client.retireVirtualPatron(
				PatronIdentity.builder().localId(convertIntegerToString(patronId)).build()).thenReturn(true));

			mockPolarisFixture.verifyUpdatePatronDatesContains(barcode,
				java.time.LocalDate.now(java.time.ZoneOffset.UTC).minusDays(1).toString());
		}

		@Test
		void shouldRefuseToExpireAPatronThatIsNotDcbsVirtualPatron() {
			final var patronId = generateNumericLocalId();
			final var barcode = generateBarcode();

			mockPolarisFixture.mockGetPatronBarcode(patronId, barcode);
			mockPolarisFixture.mockUpdatePatronDates(barcode, 0);

			final var client = hostLmsFixture.createClient(CATALOGUING_HOST_LMS_CODE);
			final var error = assertThrows(NotDcbsVirtualPatronException.class, () -> singleValueFrom(client.retireVirtualPatron(
				PatronIdentity.builder().localId(convertIntegerToString(patronId)).build())));

			assertThat(error.getMessage(), containsString("is not DCB's virtual patron"));
			mockPolarisFixture.verifyNoUpdatePatronDates(barcode);
		}

		@Test
		void shouldExpireARecordWhoseBarcodeIsTheOneDcbRecordedThoughTheBorrowersHasChanged() {
			final var patronId = generateNumericLocalId();
			final var oldHomeBarcode = generateBarcode();

			mockPolarisFixture.mockGetPatronBarcode(patronId, "DCB-" + oldHomeBarcode);
			mockPolarisFixture.mockUpdatePatronDates("DCB-" + oldHomeBarcode, 0);

			final var client = hostLmsFixture.createClient(CATALOGUING_HOST_LMS_CODE);
			singleValueFrom(client.retireVirtualPatron(PatronIdentity.builder()
				.localId(convertIntegerToString(patronId))
				.localBarcode("[" + oldHomeBarcode + "]")
				.build()).thenReturn(true));

			mockPolarisFixture.verifyUpdatePatronDatesContains("DCB-" + oldHomeBarcode,
				java.time.LocalDate.now(java.time.ZoneOffset.UTC).minusDays(1).toString());
		}

		@Test
		void shouldRefuseToExpireARecordWhoseBarcodeIsNotTheOneDcbRecorded() {
			final var patronId = generateNumericLocalId();
			final var someoneElses = "DCB-" + generateBarcode();

			mockPolarisFixture.mockGetPatronBarcode(patronId, someoneElses);
			mockPolarisFixture.mockUpdatePatronDates(someoneElses, 0);

			final var client = hostLmsFixture.createClient(CATALOGUING_HOST_LMS_CODE);
			assertThrows(NotDcbsVirtualPatronException.class, () -> singleValueFrom(client.retireVirtualPatron(
				PatronIdentity.builder()
					.localId(convertIntegerToString(patronId))
					.localBarcode("[" + generateBarcode() + "]")
					.build())));

			mockPolarisFixture.verifyNoUpdatePatronDates(someoneElses);
		}

		@Test
		void shouldReportAPatronPolarisNoLongerHasAsNotFound() {
			final var patronId = generateNumericLocalId();

			mockPolarisFixture.mockGetPatronBarcodeNotFound(patronId);

			final var client = hostLmsFixture.createClient(CATALOGUING_HOST_LMS_CODE);
			assertThrows(VirtualPatronNotFound.class, () -> singleValueFrom(client.retireVirtualPatron(
				PatronIdentity.builder().localId(convertIntegerToString(patronId)).localBarcode("[1]").build())));
		}

		@Test
		void shouldUseTheVirtualPatronDcbUsedLastWhenSeveralMatch() {
			// Arrange
			final var homeBarcode = generateBarcode();
			final var lastUsedId = generateNumericLocalId();
			final var duplicateId = generateNumericLocalId();

			mockPolarisFixture.mockPatronSearch(homeBarcode, List.of(
				searchRow(duplicateId, "DCB-" + homeBarcode),
				searchRow(lastUsedId, "DCB-" + homeBarcode)));
			mockPolarisFixture.mockGetPatron(lastUsedId, ApplicationServicesClient.PatronData.builder()
				.patronID(lastUsedId).patronCodeID(3).barcode("DCB-" + homeBarcode).organizationID(39).build());
			mockPolarisFixture.mockGetPatronCirculationBlocks("DCB-" + homeBarcode,
				PatronCirculationBlocksResult.builder().canPatronCirculate(true).build());
			mockPolarisFixture.mockGetPatronBlocksSummary(lastUsedId);
			referenceValueMappingFixture.defineNumericPatronTypeRangeMapping(CATALOGUING_HOST_LMS_CODE,
				3L, 3L, "DCB", "UNDERGRADUATE");

			// Act
			final var client = hostLmsFixture.createClient(CATALOGUING_HOST_LMS_CODE);
			final var found = singleValueFrom(client.findVirtualPatron(borrowerWithVirtualIdentity(homeBarcode, lastUsedId)));

			// Assert
			assertThat(found, hasLocalIds(convertIntegerToString(lastUsedId)));
			assertThat(found.getWarnings().toString(), containsString(convertIntegerToString(duplicateId)));
		}

		@Test
		void shouldRefuseWhenARealPatronIsAmongTheMatches() {
			// Arrange
			final var homeBarcode = generateBarcode();
			final var lastUsedId = generateNumericLocalId();

			mockPolarisFixture.mockPatronSearch(homeBarcode, List.of(
				searchRow(lastUsedId, "DCB-" + homeBarcode),
				searchRow(generateNumericLocalId(), homeBarcode)));

			// Act
			final var client = hostLmsFixture.createClient(CATALOGUING_HOST_LMS_CODE);
			final var problem = assertThrows(MultipleVirtualPatronsFound.class, () -> singleValueFrom(
				client.findVirtualPatron(borrowerWithVirtualIdentity(homeBarcode, lastUsedId))));

			// Assert
			assertThat(problem.getDetail(), containsString("not a virtual patron"));
		}

		@Test
		void shouldStillRefuseSeveralVirtualPatronsWhenDcbHasNotUsedAnyOfThem() {
			// Arrange
			final var homeBarcode = generateBarcode();

			mockPolarisFixture.mockPatronSearch(homeBarcode, List.of(
				searchRow(generateNumericLocalId(), "DCB-" + homeBarcode),
				searchRow(generateNumericLocalId(), "DCB-" + homeBarcode)));

			// Act
			final var client = hostLmsFixture.createClient(CATALOGUING_HOST_LMS_CODE);

			// Assert
			assertThrows(MultipleVirtualPatronsFound.class, () -> singleValueFrom(
				client.findVirtualPatron(borrowerWithVirtualIdentity(homeBarcode, generateNumericLocalId()))));
		}

		private static PAPIClient.PatronSearchRow searchRow(Integer patronId, String barcode) {
			return PAPIClient.PatronSearchRow.builder()
				.PatronID(patronId)
				.Barcode(barcode)
				.OrganizationID(18)
				.build();
		}

		private org.olf.dcb.core.model.Patron borrowerWithVirtualIdentity(String homeBarcode, Integer virtualPatronId) {
			return org.olf.dcb.core.model.Patron.builder()
				.id(randomUUID())
				.patronIdentities(List.of(
					PatronIdentity.builder()
						.localId(generateNumericLocalIdAsString())
						.localBarcode(barcodeAsSerialisedList(homeBarcode))
						.homeIdentity(true)
						.build(),
					PatronIdentity.builder()
						.localId(convertIntegerToString(virtualPatronId))
						.hostLms(hostLmsFixture.findByCode(CATALOGUING_HOST_LMS_CODE))
						.homeIdentity(false)
						.build()))
				.build();
		}

		@Test
		void shouldUpdateExpiryByBarcodeWhenFindingAnExpiredVirtualPatron() {
			// Arrange
			final var localId = generateNumericLocalId();
			final var barcode = generateBarcode();
			final var patronCodeId = "3";

			mockPolarisFixture.mockPatronSearch(barcode, barcode, localId);
			mockPolarisFixture.mockGetPatronBlocksSummary(localId);

			// The found virtual patron has already expired, and its address check date is safely in the
			// future so only the expiry needs updating. Dates are expressed as the ISO strings Polaris
			// returns.
			final var expiredIso = LocalDateTime.now(UTC).minusDays(1).format(DateTimeFormatter.ISO_LOCAL_DATE_TIME);
			final var futureAddrCheckIso = LocalDateTime.now(UTC).plusYears(VIRTUAL_PATRON_ADDRESS_CHECK_YEARS)
				.format(DateTimeFormatter.ISO_LOCAL_DATE_TIME);

			mockPolarisFixture.mockGetPatronRawJson(localId, """
				{"PatronID":%d,"PatronCodeID":%s,"Barcode":"%s","OrganizationID":39,
				 "Registration":{"ExpirationDate":"%s","AddrCheckDate":"%s"}}
				""".formatted(localId, patronCodeId, barcode, expiredIso, futureAddrCheckIso));

			// The expiry update must be keyed by barcode (PAPI PUT /patron/{barcode}), not the local id
			mockPolarisFixture.mockUpdatePatronDates(barcode, 0);

			referenceValueMappingFixture.defineNumericPatronTypeRangeMapping(CATALOGUING_HOST_LMS_CODE,
				parseLong(patronCodeId), parseLong(patronCodeId), "DCB", "UNDERGRADUATE");

			final var patron = org.olf.dcb.core.model.Patron.builder()
				.id(randomUUID())
				.patronIdentities(List.of(
					PatronIdentity.builder()
						.localId(convertIntegerToString(localId))
						.localBarcode(barcodeAsSerialisedList(barcode))
						.resolvedAgency(DataAgency.builder().code("known-agency").build())
						.homeIdentity(true)
						.build()
				))
				.build();

			// Act
			final var client = hostLmsFixture.createClient(CATALOGUING_HOST_LMS_CODE);

			final var foundPatron = singleValueFrom(client.findVirtualPatron(patron));

			// Assert
			assertThat(foundPatron, is(notNullValue()));

			// The expiry update went to the barcode endpoint and carried an ExpirationDate
			mockPolarisFixture.verifyUpdatePatronDatesContains(barcode, "\"ExpirationDate\"");
		}

		@Test
		void shouldTolerateNotFoundResponseFromPatronBlocksWhenFindingVirtualPatron() {
			// Arrange
			final var localId = generateNumericLocalId();
			final var barcode = generateBarcode();
			final var organisationId = "39";
			final var patronCodeId = "3";

			mockPolarisFixture.mockPatronSearch(barcode, barcode, localId);

			mockPolarisFixture.mockGetPatron(localId,
				ApplicationServicesClient.PatronData.builder()
					.patronID((localId))
					.patronCodeID(parseInt(patronCodeId))
					.barcode(barcode)
					.organizationID(parseInt(organisationId))
					.build());

			mockPolarisFixture.mockGetPatronBlocksSummaryNotFoundResponse(localId);

			mockPolarisFixture.mockGetPatronCirculationBlocks(barcode,
				PatronCirculationBlocksResult.builder()
					.canPatronCirculate(true)
					.build());

			final var canonicalPatronType = "UNDERGRADUATE";

			referenceValueMappingFixture.defineNumericPatronTypeRangeMapping(CATALOGUING_HOST_LMS_CODE,
				parseLong(patronCodeId), parseLong(patronCodeId), "DCB", canonicalPatronType);

			// Act
			final var client = hostLmsFixture.createClient(CATALOGUING_HOST_LMS_CODE);

			final var patron = org.olf.dcb.core.model.Patron.builder()
				.id(randomUUID())
				.patronIdentities(List.of(
					PatronIdentity.builder()
						.localId(convertIntegerToString(localId))
						.localBarcode(barcodeAsSerialisedList(barcode))
						.resolvedAgency(DataAgency.builder()
							.code("known-agency")
							.build())
						.homeIdentity(true)
						.build()
				))
				.build();

			final var foundPatron = singleValueFrom(client.findVirtualPatron(patron));

			// Assert
			assertThat(foundPatron, allOf(
				notNullValue(),
				hasLocalIds(convertIntegerToString(localId)),
				hasLocalPatronType(patronCodeId),
				hasCanonicalPatronType(canonicalPatronType),
				hasLocalBarcodes(barcode),
				hasHomeLibraryCode(organisationId),
				isNotBlocked()
			));
		}

		@Test
		void shouldFailToFindVirtualPatronWhenPatronBlocksReturnServerError() {
			// Arrange
			final var localId = generateNumericLocalId();
			final var barcode = generateBarcode();

			mockPolarisFixture.mockPatronSearch(barcode, barcode, localId);

			mockPolarisFixture.mockGetPatron(localId,
				ApplicationServicesClient.PatronData.builder()
					.patronID((localId))
					.patronCodeID(7)
					.barcode(barcode)
					.organizationID(25)
					.build());

			mockPolarisFixture.mockGetPatronBlocksSummaryServerErrorResponse(localId);

			// Act
			final var client = hostLmsFixture.createClient(CATALOGUING_HOST_LMS_CODE);

			final var patron = org.olf.dcb.core.model.Patron.builder()
				.id(randomUUID())
				.patronIdentities(List.of(
					PatronIdentity.builder()
						.localId(convertIntegerToString(localId))
						.localBarcode(barcodeAsSerialisedList(barcode))
						.resolvedAgency(DataAgency.builder()
							.code("known-agency")
							.build())
						.homeIdentity(true)
						.build()
				))
				.build();

			final var problem = assertThrows(ThrowableProblem.class,
				() -> singleValueFrom(client.findVirtualPatron(patron)));

			// Assert
			assertThat(problem, allOf(
				notNullValue(),
				hasMessage("Unable to retrieve patron blocks from polaris: Internal Server Error"),
				hasProperty("type", is(ERR0210))
			));
		}

		@Test
		void shouldReadPolarisNoMatchAnswerFromVirtualPatronSearchAsNoMatch() {
			final var barcode = generateBarcode();

			mockPolarisFixture.mockPatronSearchPapiError(barcode, -1, "");

			final var client = hostLmsFixture.createClient(CATALOGUING_HOST_LMS_CODE);

			assertThrows(VirtualPatronNotFound.class,
				() -> singleValueFrom(client.findVirtualPatron(borrowerWithHomeBarcode(barcode))));
		}

		@Test
		void shouldReadAGeneralFailureFromTheVirtualPatronSearchAsNoMatchAndRaiseAnAlarm() {
			final var barcode = generateBarcode();

			mockPolarisFixture.mockPatronSearchPapiError(barcode, -1, "General Failure");

			final var client = hostLmsFixture.createClient(CATALOGUING_HOST_LMS_CODE);

			// No match, as before: refusing every -1 would stop new virtual patrons on a server that words it otherwise
			assertThrows(VirtualPatronNotFound.class,
				() -> singleValueFrom(client.findVirtualPatron(borrowerWithHomeBarcode(barcode))));

			final var alarm = singleValueFrom(alarmRepository.findByCode(
				"ILS." + CATALOGUING_HOST_LMS_CODE + ".POLARIS_UNCONFIRMED_NO_MATCH"));
			assertThat(alarm, is(notNullValue()));
			assertThat(String.valueOf(alarm.getAlarmDetails().get("answers")), containsString("General Failure"));
		}

		private static org.olf.dcb.core.model.Patron borrowerWithHomeBarcode(String barcode) {
			return org.olf.dcb.core.model.Patron.builder()
				.id(randomUUID())
				.patronIdentities(List.of(
					PatronIdentity.builder()
						.localId(generateNumericLocalIdAsString())
						.localBarcode(barcodeAsSerialisedList(barcode))
						.resolvedAgency(DataAgency.builder()
							.code("known-agency")
							.build())
						.homeIdentity(true)
						.build()
				))
				.build();
		}

		@Test
		void shouldFailToFindVirtualPatronWhenFindPatronReturnsPapiErrorCode() {
			// Arrange
			final var barcode = generateBarcode();

			final int errorCode = -5;
			final var errorMessage = "Something went wrong";

			mockPolarisFixture.mockPatronSearchPapiError(barcode, errorCode, errorMessage);

			// Act
			final var client = hostLmsFixture.createClient(CATALOGUING_HOST_LMS_CODE);

			final var patron = org.olf.dcb.core.model.Patron.builder()
				.id(randomUUID())
				.patronIdentities(List.of(
					PatronIdentity.builder()
						.localId(generateNumericLocalIdAsString())
						.localBarcode(barcodeAsSerialisedList(barcode))
						.resolvedAgency(DataAgency.builder()
							.code("known-agency")
							.build())
						.homeIdentity(true)
						.build()
				))
				.build();

			final var exception = assertThrows(FindVirtualPatronException.class,
				() -> singleValueFrom(client.findVirtualPatron(patron)));

			// Assert
			assertThat(exception, allOf(
				notNullValue(),
				hasMessage("PAPIService returned [%d], with message: %s".formatted(errorCode, errorMessage))
			));
		}

		@Test
		void shouldCountLocalHoldsForPatron() {
			// Arrange
			final var patronId = generateNumericLocalId();

			mockPolarisFixture.mockListPatronLocalHolds(patronId, List.of(
				SysHoldRequest.builder()
					.sysHoldRequestID(generateNumericLocalId())
					.build(),
				SysHoldRequest.builder()
					.sysHoldRequestID(generateNumericLocalId())
					.build()));

			// Act
			final var client = hostLmsFixture.createClient(CATALOGUING_HOST_LMS_CODE);

			final var count = singleValueFrom(
				client.countHoldsForPatron(convertIntegerToString(patronId)));

			// Assert
			assertThat(count, is(2));
		}

		@Test
		void shouldReturnEmptyHoldCountWhenHoldsCannotBeFetched() {
			// An unknown count is not a count of zero - the preflight check treats
			// empty as "cannot judge" rather than "under the limit"

			// Arrange
			final var patronId = generateNumericLocalId();

			mockPolarisFixture.mockListPatronLocalHoldsServerErrorResponse(patronId);

			// Act
			final var client = hostLmsFixture.createClient(CATALOGUING_HOST_LMS_CODE);

			final var count = singleValueFrom(
				client.countHoldsForPatron(convertIntegerToString(patronId)));

			// Assert
			assertThat(count, is(nullValue()));
		}

		@Test
		void shouldBeAbleToPlaceRequestAtSupplyingAgency() {
			// Arrange
			final var localItemId = generateNumericLocalId();
			final var localItemBarcode = generateBarcode();
			final var bibId = generateNumericLocalId();

			mockGetItem(localItemId, localItemBarcode, bibId);

			mockGetBibId(bibId);

			WorkflowResponse response = holdPlacedSuccessfully();
			mockPolarisFixture.mockStartWorkflow(response);

			final var patronId = generateNumericLocalId();
			final var localHoldId = generateNumericLocalId();
			final var matchingNote = "DCB Testing PACDisplayNotes";

			mockPolarisFixture.mockListPatronLocalHolds(patronId,
				SysHoldRequest.builder()
					.sysHoldRequestID(localHoldId)
					.bibliographicRecordID(bibId)
					.pacDisplayNotes(matchingNote)
					.build());

			final var localHoldStatus = inProcessingHoldStatus();

			mockPolarisFixture.mockGetHold(localHoldId,
				libraryHold(localItemId, localItemBarcode, localHoldStatus));

			// Act
			final var client = hostLmsFixture.createClient(CATALOGUING_HOST_LMS_CODE);

			final var localRequest = singleValueFrom(client.placeHoldRequestAtSupplyingAgency(
				PlaceHoldRequestParameters.builder()
					.localPatronId(convertIntegerToString(patronId))
					.localBibId(null)
					.localItemId(convertIntegerToString(localItemId))
					.pickupLocationCode(generateNumericLocalIdAsString())
					.note(matchingNote)
					.patronRequestId(randomUUID().toString())
					.build()
			));

			// Assert
			assertThat(localRequest, allOf(
				notNullValue(),
				hasLocalId(localHoldId),
				hasLocalStatus(localHoldStatus),
				hasRequestedItemId(localItemId),
				hasRequestedItemBarcode(localItemBarcode)
			));
		}

		@ParameterizedTest(name = "SysHoldStatusID {0}")
		@ValueSource(ints = { 8, 18 })
		void shouldNotPlaceAnotherHoldWhileTheOneAlreadyPlacedIsUnclaimedOrLocated(int sysHoldStatusId) {
			final var localItemId = generateNumericLocalId();
			final var localItemBarcode = generateBarcode();
			final var bibId = generateNumericLocalId();

			mockGetItem(localItemId, localItemBarcode, bibId);
			mockGetBibId(bibId);

			final var patronId = generateNumericLocalId();
			final var localHoldId = generateNumericLocalId();
			final var note = "DCB Testing hold already placed " + randomUUID();

			mockPolarisFixture.mockListPatronLocalHolds(patronId, SysHoldRequest.builder()
				.sysHoldRequestID(localHoldId)
				.sysHoldStatusID(sysHoldStatusId)
				.bibliographicRecordID(bibId)
				.pacDisplayNotes(note)
				.build());
			mockPolarisFixture.mockGetHold(localHoldId, libraryHold(localItemId, localItemBarcode, "Located"));

			final var client = hostLmsFixture.createClient(CATALOGUING_HOST_LMS_CODE);

			final var localRequest = singleValueFrom(client.placeHoldRequestAtSupplyingAgency(
				PlaceHoldRequestParameters.builder()
					.localPatronId(convertIntegerToString(patronId))
					.localItemId(convertIntegerToString(localItemId))
					.pickupLocationCode(generateNumericLocalIdAsString())
					.note(note)
					.patronRequestId(randomUUID().toString())
					.build()));

			assertThat(localRequest, hasLocalId(localHoldId));
			mockPolarisFixture.verifyNoWorkflowStartedWithBodyContaining(note);
		}

		@Test
		void shouldAnswerHoldPromptsInWhateverOrderPolarisAsksThem() {
			// Arrange - Polaris asks the duplicate-hold prompt before the request-limit one
			final var localItemId = generateNumericLocalId();
			final var localItemBarcode = generateBarcode();
			final var bibId = generateNumericLocalId();

			mockGetItem(localItemId, localItemBarcode, bibId);
			mockGetBibId(bibId);

			final var workflowRequestId = randomUUID().toString();
			mockPolarisFixture.mockStartWorkflow(holdPrompt(workflowRequestId, DuplicateHoldRequests));
			mockPolarisFixture.mockContinueWorkflow(workflowRequestId, holdPrompt(workflowRequestId, ExceededTotalRequestLimit));
			mockPolarisFixture.mockContinueWorkflow(workflowRequestId, holdPlacedSuccessfully());

			final var patronId = generateNumericLocalId();
			final var localHoldId = generateNumericLocalId();
			final var matchingNote = "DCB Testing prompt order";

			mockPolarisFixture.mockListPatronLocalHolds(patronId, SysHoldRequest.builder()
				.sysHoldRequestID(localHoldId)
				.bibliographicRecordID(bibId)
				.pacDisplayNotes(matchingNote)
				.build());
			mockPolarisFixture.mockGetHold(localHoldId, libraryHold(localItemId, localItemBarcode, inProcessingHoldStatus()));

			// Act
			final var client = hostLmsFixture.createClient(CATALOGUING_HOST_LMS_CODE);

			final var localRequest = singleValueFrom(client.placeHoldRequestAtSupplyingAgency(
				PlaceHoldRequestParameters.builder()
					.localPatronId(convertIntegerToString(patronId))
					.localItemId(convertIntegerToString(localItemId))
					.pickupLocationCode(generateNumericLocalIdAsString())
					.note(matchingNote)
					.patronRequestId(randomUUID().toString())
					.build()));

			// Assert
			assertThat(localRequest, hasLocalId(localHoldId));
		}

		@Test
		void shouldNameTheRequestLimitWithoutBlamingEitherSide() {
			// Arrange
			final var localItemId = generateNumericLocalId();
			final var bibId = generateNumericLocalId();

			mockGetItem(localItemId, generateBarcode(), bibId);
			mockGetBibId(bibId);
			mockPolarisFixture.mockStartWorkflow(holdPrompt(randomUUID().toString(), RequestLimitReached));

			// Act
			final var client = hostLmsFixture.createClient(CATALOGUING_HOST_LMS_CODE);

			final var problem = assertThrows(ThrowableProblem.class,
				() -> singleValueFrom(client.placeHoldRequestAtSupplyingAgency(
					PlaceHoldRequestParameters.builder()
						.localPatronId(generateNumericLocalIdAsString())
						.localItemId(convertIntegerToString(localItemId))
						.pickupLocationCode(generateNumericLocalIdAsString())
						.note("DCB Testing request limit")
						.patronRequestId(randomUUID().toString())
						.build())));

			// Assert
			// The same workflow places the borrower's hold for the real patron, so the title names
			// neither library nor the virtual patron
			assertThat(problem.getTitle(),
				is("Polaris refused the hold: the patron has reached its request limit for this material type, or its patron type may not request it"));
		}

		private static WorkflowResponse holdPrompt(String workflowRequestId, Integer promptId) {
			return WorkflowResponse.builder()
				.workflowRequestGuid(workflowRequestId)
				.workflowStatus(InputRequired)
				.prompt(Prompt.builder()
					.WorkflowPromptID(promptId)
					.title("Place hold request")
					.build())
				.build();
		}

		@Test
		void shouldBeAbleToPlaceRequestAtBorrowingAndPickupAgency() {
			// Arrange
			final var localItemId = generateNumericLocalId();
			final var bibId = generateNumericLocalId();

			mockGetItem(localItemId, generateBarcode(), bibId);
			mockGetBibId(bibId);

			WorkflowResponse response = holdPlacedSuccessfully();
			mockPolarisFixture.mockStartWorkflow(response);

			final var holdId = generateNumericLocalId();
			final var matchingNote = "DCB Testing PACDisplayNotes";

			final var patronId = generateNumericLocalId();

			mockPolarisFixture.mockListPatronLocalHolds(patronId,
				SysHoldRequest.builder()
					.sysHoldRequestID(holdId)
					.bibliographicRecordID(bibId)
					.pacDisplayNotes(matchingNote)
					.build());

			final var localItemBarcode = generateBarcode();
			final var localHoldStatus = inProcessingHoldStatus();

			mockPolarisFixture.mockGetHold(holdId,
				libraryHold(localItemId, localItemBarcode, localHoldStatus));

			// Act
			final var client = hostLmsFixture.createClient(CATALOGUING_HOST_LMS_CODE);

			final var pickupBranchId = generateNumericLocalId();

			final var localRequest = singleValueFrom(client.placeHoldRequestAtBorrowingAgency(
				PlaceHoldRequestParameters.builder()
					.localPatronId(convertIntegerToString(patronId))
					.localBibId(convertIntegerToString(bibId))
					.localItemId(convertIntegerToString(localItemId))
					.pickupLocationCode(convertIntegerToString(pickupBranchId))
					.note(matchingNote)
					.patronRequestId(randomUUID().toString())
					.activeWorkflow(STANDARD_WORKFLOW)
					.build()
			));

			// Assert
			assertThat(localRequest, allOf(
				notNullValue(),
				hasLocalId(holdId),
				hasLocalStatus(localHoldStatus),
				hasRequestedItemId(localItemId),
				hasRequestedItemBarcode(localItemBarcode)
			));

			mockPolarisFixture.verifyWorkflow(placeRequestWorkflowRequest(
				RequestExtensionData.builder()
					.itemRecordID(localItemId)
					.patronID(patronId)
					.pickupBranchID(pickupBranchId)
					.origin(2)
					.bibliographicRecordID(bibId)
					.itemLevelHold(true)
					.build()));
		}

		@Test
		void shouldBeAbleToPlaceRequestAtPickupAgency() {
			// Arrange
			final var localItemId = generateNumericLocalId();
			final var patronId = generateNumericLocalId();
			final var localItemBarcode = generateBarcode();

			final var pickupLocationLocalId = generateNumericLocalIdAsString();
			final var pickupLocation = Location.builder()
				.id(randomUUID())
				.localId(pickupLocationLocalId)
				.build();

			final var bibId = generateNumericLocalId();

			mockGetItem(localItemId, localItemBarcode, bibId);

			mockGetBibId(bibId);

			WorkflowResponse response = holdPlacedSuccessfully();
			mockPolarisFixture.mockStartWorkflow(response);

			final var holdId = generateNumericLocalId();
			final var matchingNote = "DCB Testing PACDisplayNotes";

			mockPolarisFixture.mockListPatronLocalHolds(patronId,
				SysHoldRequest.builder()
					.sysHoldRequestID(holdId)
					.bibliographicRecordID(bibId)
					.pacDisplayNotes(matchingNote)
					.build());

			final var localHoldStatus = inProcessingHoldStatus();

			mockPolarisFixture.mockGetHold(holdId,
				libraryHold(localItemId, localItemBarcode, localHoldStatus));

			// Act
			final var client = hostLmsFixture.createClient(CATALOGUING_HOST_LMS_CODE);

			final var localRequest = singleValueFrom(client.placeHoldRequestAtPickupAgency(
				PlaceHoldRequestParameters.builder()
					.localPatronId(convertIntegerToString(patronId))
					.localItemId(convertIntegerToString(localItemId))
					.pickupLocation(pickupLocation)
					.note(matchingNote)
					.patronRequestId(randomUUID().toString())
					.build()
			));

			// Assert
			assertThat(localRequest, allOf(
				notNullValue(),
				hasLocalId(holdId),
				hasLocalStatus(localHoldStatus),
				hasRequestedItemId(localItemId),
				hasRequestedItemBarcode(localItemBarcode)
			));
		}

		@Test
		void shouldBeAbleToPlaceRequestAtBorrowingOnlyAgency() {
			// Arrange
			final Integer itemId = generateNumericLocalId();
			final Integer bibId = generateNumericLocalId();

			mockGetItem(itemId, generateBarcode(), bibId);
			mockGetBibId(bibId);

			WorkflowResponse response = holdPlacedSuccessfully();
			mockPolarisFixture.mockStartWorkflow(response);

			final var localHoldId = generateNumericLocalId();
			final var matchingNote = "DCB Testing PACDisplayNotes";

			final var patronId = generateNumericLocalId();

			mockPolarisFixture.mockListPatronLocalHolds(patronId,
				SysHoldRequest.builder()
					.sysHoldRequestID(localHoldId)
					.bibliographicRecordID(bibId)
					.pacDisplayNotes(matchingNote)
					.build());

			final var itemBarcode = generateBarcode();
			final var localHoldStatus = inProcessingHoldStatus();

			mockPolarisFixture.mockGetHold(convertIntegerToString(localHoldId),
				libraryHold(itemId, itemBarcode, localHoldStatus));

			// Act
			final var client = hostLmsFixture.createClient(CATALOGUING_HOST_LMS_CODE);

			final var localRequest = singleValueFrom(client.placeHoldRequestAtBorrowingAgency(
				PlaceHoldRequestParameters.builder()
					.localPatronId(convertIntegerToString(patronId))
					.localBibId(convertIntegerToString(bibId))
					.localItemId(convertIntegerToString(itemId))
					.pickupLocationCode(generateNumericLocalIdAsString())
					.note(matchingNote)
					.patronRequestId(randomUUID().toString())
					.activeWorkflow(PICKUP_ANYWHERE_WORKFLOW)
					.build()
			));

			// Assert
			assertThat(localRequest, allOf(
				notNullValue(),
				hasLocalId(localHoldId),
				hasLocalStatus(localHoldStatus),
				hasRequestedItemId(itemId.toString()),
				hasRequestedItemBarcode(itemBarcode)
			));

			mockPolarisFixture.verifyWorkflow(placeRequestWorkflowRequest(
				RequestExtensionData.builder()
					.itemRecordID(itemId)
					.patronID(patronId)
					.pickupBranchID(ILL_LOCATION_ID)
					.origin(2)
					.bibliographicRecordID(bibId)
					.itemLevelHold(true)
					.build()));
		}

		@Test
		void shouldChooseTheDcbHoldWhenLocalPatronAlreadyHasANoteLessHoldOnSameBib() {
			// Arrange
			// The local (same library) workflow places a hold for the real patron, who may already hold
			// their own hold on the same bib. That other hold carries no DCB transaction note, and must
			// not be mistaken for ours - doing so previously produced "multiple hold requests found".
			final var itemId = generateNumericLocalId();
			final var bibId = generateNumericLocalId();
			final var patronId = generateNumericLocalId();

			mockGetItem(itemId, generateBarcode(), bibId);
			mockGetBibId(bibId);

			mockPolarisFixture.mockStartWorkflow(holdPlacedSuccessfully());

			final var dcbHoldId = generateNumericLocalId();
			final var patronRequestId = randomUUID().toString();
			final var dcbNote = "Consortial Hold. tno=" + patronRequestId;

			mockPolarisFixture.mockListPatronLocalHolds(patronId, List.of(
				// the patron's own pre-existing hold on the same bib, with no DCB note
				SysHoldRequest.builder()
					.sysHoldRequestID(generateNumericLocalId())
					.bibliographicRecordID(bibId)
					.pacDisplayNotes(null)
					.build(),
				// our DCB hold, identified by its transaction note
				SysHoldRequest.builder()
					.sysHoldRequestID(dcbHoldId)
					.bibliographicRecordID(bibId)
					.pacDisplayNotes(dcbNote)
					.build()));

			final var itemBarcode = generateBarcode();
			final var localHoldStatus = inProcessingHoldStatus();

			mockPolarisFixture.mockGetHold(dcbHoldId,
				libraryHold(itemId, itemBarcode, localHoldStatus));

			// Act
			final var client = hostLmsFixture.createClient(CATALOGUING_HOST_LMS_CODE);

			final var localRequest = singleValueFrom(client.placeHoldRequestAtLocalAgency(
				PlaceHoldRequestParameters.builder()
					.localPatronId(convertIntegerToString(patronId))
					.localBibId(convertIntegerToString(bibId))
					.localItemId(convertIntegerToString(itemId))
					.pickupLocationCode(generateNumericLocalIdAsString())
					.note(dcbNote)
					.patronRequestId(patronRequestId)
					.build()));

			// Assert - the note-less hold is ignored, ours is chosen
			assertThat(localRequest, allOf(
				notNullValue(),
				hasLocalId(dcbHoldId),
				hasLocalStatus(localHoldStatus),
				hasRequestedItemId(itemId.toString()),
				hasRequestedItemBarcode(itemBarcode)
			));
		}

		@Test
		void shouldFailToPlaceRequestAtSupplyingAgencyWhenMatchingHoldIsEmpty() {
			// Arrange
			final var itemId = generateNumericLocalId();
			final var itemBarcode = generateBarcode();
			final var bibId = generateNumericLocalId();

			mockGetItem(itemId, itemBarcode, bibId);

			mockGetBibId(bibId);

			WorkflowResponse response = holdPlacedSuccessfully();
			mockPolarisFixture.mockStartWorkflow(response);

			final var patronId = generateNumericLocalId();

			mockPolarisFixture.mockListPatronLocalHolds(patronId, List.of());

			final var localHoldId = generateNumericLocalIdAsString();

			mockPolarisFixture.mockGetHold(localHoldId,
				libraryHold(generateNumericLocalId(), generateBarcode(),
					inProcessingHoldStatus()));

			// Act
			final var client = hostLmsFixture.createClient(CATALOGUING_HOST_LMS_CODE);

			final var exception = assertThrows(ThrowableProblem.class,
				() -> singleValueFrom(client.placeHoldRequestAtSupplyingAgency(
					PlaceHoldRequestParameters.builder()
						.localPatronId(convertIntegerToString(patronId))
						.localBibId(null)
						.localItemId(convertIntegerToString(itemId))
						.pickupLocationCode(generateNumericLocalIdAsString())
						.note("DCB Testing PACDisplayNotes")
						.patronRequestId(randomUUID().toString())
						.build()
				)));

			// Assert
			assertThat(exception, allOf(
				notNullValue(),
				messageContains("No holds to process for local patron id: %s".formatted(patronId))
			));
		}

		@Test
		void shouldFailToPlaceRequestAtSupplyingAgencyWhenCreatingTheHoldFails() {
			// Arrange
			final var itemId = generateNumericLocalId();
			final var bibId = generateNumericLocalId();

			final var patronId = generateNumericLocalId();

			mockGetItem(itemId, generateBarcode(), bibId);
			mockGetBibId(bibId);

			// Values taken from previously hard coded response
			WorkflowResponse response = WorkflowResponse.builder()
				.workflowRequestGuid(randomUUID().toString())
				.workflowStatus(-3)
				.prompt(Prompt.builder()
					.WorkflowPromptID(94)
					.title("Serial Holds")
					.message(
						"You have selected a serial title. A request placed on the title will trap any available item.\nSelect one of the following:")
					.build())
				.build();
			mockPolarisFixture.mockStartWorkflow(response);

			// Act
			final var client = hostLmsFixture.createClient(CATALOGUING_HOST_LMS_CODE);

			final var parameters = PlaceHoldRequestParameters.builder()
				.localPatronId(convertIntegerToString(patronId))
				.localBibId(null)
				.localItemId(convertIntegerToString(itemId))
				.pickupLocationCode(generateNumericLocalIdAsString())
				.note("No special note")
				.patronRequestId(randomUUID().toString())
				.build();

			final var exception = assertThrows(ThrowableProblem.class,
				() -> singleValueFrom(client.placeHoldRequestAtSupplyingAgency(parameters)));

			// Assert
			assertThat(exception, allOf(
				notNullValue(),
				hasMessage("Polaris refused the hold: Serial Holds")
			));
		}

		@Test
		void shouldDetectRequestHasBeenConfirmed() {
			// Arrange
			final var localHoldId = generateNumericLocalId();
			final var localItemId = generateNumericLocalId();
			final var localItemBarcode = generateBarcode();
			final var localHoldStatus = "Pending";

			mockPolarisFixture.mockGetHold(localHoldId,
				libraryHold(localItemId, localItemBarcode, localHoldStatus));

			// Act
			final var request = getRequest(localHoldId);

			// Assert
			assertThat(request, allOf(
				notNullValue(),
				HostLmsRequestMatchers.hasLocalId(localHoldId),
				hasStatus(HOLD_CONFIRMED),
				hasRawStatus(localHoldStatus),
				HostLmsRequestMatchers.hasRequestedItemId(localItemId),
				HostLmsRequestMatchers.hasRequestedItemBarcode(localItemBarcode)
			));
		}

		@Test
		void shouldDetectRequestHasBeenCancelled() {
			// Arrange
			final var localHoldId = generateNumericLocalId();
			final var localItemId = generateNumericLocalId();
			final var localItemBarcode = generateBarcode();
			final var localHoldStatus = "Cancelled";

			mockPolarisFixture.mockGetHold(localHoldId,
				libraryHold(localItemId, localItemBarcode, localHoldStatus));

			// Act
			final var request = getRequest(localHoldId);

			// Assert
			assertThat(request, allOf(
				notNullValue(),
				HostLmsRequestMatchers.hasLocalId(localHoldId),
				hasStatus(HOLD_CANCELLED),
				hasRawStatus(localHoldStatus),
				HostLmsRequestMatchers.hasRequestedItemId(localItemId),
				HostLmsRequestMatchers.hasRequestedItemBarcode(localItemBarcode)
			));
		}

		@Test
		void shouldHandleHoldRequestNotFound() {
			// Arrange
			final var localHoldId = generateNumericLocalId();

			mockPolarisFixture.mockGetHoldNotFound(localHoldId, PolarisError.builder()
				.errorCode(60028)
				.message("Hold Request with ID 6348612 not found.")
				.build());

			// Act
			final var request = getRequest(localHoldId);

			// Assert
			assertThat(request, allOf(
				notNullValue(),
				HostLmsRequestMatchers.hasLocalId(localHoldId),
				hasStatus(HOLD_MISSING)
			));
		}

		@Test
		void shouldDetectRequestIsReadyForPickup() {
			// Arrange
			final var localHoldId = generateNumericLocalId();
			final var localItemId = generateNumericLocalId();
			final var localItemBarcode = generateBarcode();
			final var localHoldStatus = "Held";

			mockPolarisFixture.mockGetHold(localHoldId,
				libraryHold(localItemId, localItemBarcode, localHoldStatus));

			// Act
			final var request = getRequest(localHoldId);

			// Assert
			assertThat(request, allOf(
				notNullValue(),
				HostLmsRequestMatchers.hasLocalId(localHoldId),
				hasStatus(HOLD_READY),
				hasRawStatus(localHoldStatus),
				HostLmsRequestMatchers.hasRequestedItemId(localItemId),
				HostLmsRequestMatchers.hasRequestedItemBarcode(localItemBarcode)
			));
		}

		@Test
		void shouldDetectRequestIsInTransit() {
			// Arrange
			final var localHoldId = generateNumericLocalId();
			final var localItemId = generateNumericLocalId();
			final var localItemBarcode = generateBarcode();
			final var localHoldStatus = "Shipped";

			mockPolarisFixture.mockGetHold(localHoldId,
				libraryHold(localItemId, localItemBarcode, localHoldStatus));

			// Act
			final var request = getRequest(localHoldId);

			// Assert
			assertThat(request, allOf(
				notNullValue(),
				HostLmsRequestMatchers.hasLocalId(localHoldId),
				hasStatus(HOLD_CONFIRMED),
				hasRawStatus(localHoldStatus),
				HostLmsRequestMatchers.hasRequestedItemId(localItemId),
				HostLmsRequestMatchers.hasRequestedItemBarcode(localItemBarcode)
			));
		}

		@Test
		void shouldDetectRequestIsConfirmedWhenPolarisHasLocatedTheItem() {
			final var localHoldId = generateNumericLocalId();

			mockPolarisFixture.mockGetHold(localHoldId,
				libraryHold(generateNumericLocalId(), generateBarcode(), "Located"));

			assertThat(getRequest(localHoldId), allOf(
				hasStatus(HOLD_CONFIRMED),
				hasRawStatus("Located")
			));
		}

		@Test
		void shouldDetectRequestIsStillReadyForPickupWhenPolarisMarksItUnclaimed() {
			final var localHoldId = generateNumericLocalId();

			mockPolarisFixture.mockGetHold(localHoldId,
				libraryHold(generateNumericLocalId(), generateBarcode(), "Unclaimed"));

			assertThat(getRequest(localHoldId), allOf(
				hasStatus(HOLD_READY),
				hasRawStatus("Unclaimed")
			));
		}

		@Test
		void shouldBeAbleToCreateVirtualPatron() {
			// Arrange
			final var patronId = generateNumericLocalId();
			final var polarisBarcode = generateBarcode();
			final var itemId = generateNumericLocalId();
			final var itemAssignedBranchId = generateNumericLocalId();

			// The virtual patron is registered at the item's assigned branch (fetched from the item record)
			mockPolarisFixture.mockGetItem(itemId,
				ApplicationServicesClient.ItemRecordFull.builder()
					.itemRecordID(itemId)
					.assignedBranchID(itemAssignedBranchId)
					.build());

			mockPolarisFixture.mockCreatePatron(
				PatronRegistrationCreateResult.builder()
					.patronID(patronId)
					.barcode(polarisBarcode)
					.papiErrorCode(0)
					.build());

			// Polaris accepted the future address check date from the create body, so no block is raised
			mockPolarisFixture.mockGetPatronBlocksSummary(patronId);

			final var patron = Patron.builder()
				.uniqueIds(List.of("dcb_unique_Id"))
				.localPatronType("1")
				.localHomeLibraryCode("39")
				.localBarcodes(List.of(generateBarcode()))
				.localItemId(convertIntegerToString(itemId))
				.build();

			// Act
			final var client = hostLmsFixture.createClient(CATALOGUING_HOST_LMS_CODE);

			final var response = singleValueFrom(client.createPatron(patron));

			// Assert
			assertThat(response, is(notNullValue()));
			assertThat(response, is(convertIntegerToString(patronId)));

			// The patron is registered at the branch assigned to the item being requested
			mockPolarisFixture.verifyCreatePatronBodyContains("\"PatronBranchID\":" + itemAssignedBranchId);

			// Notices for the virtual patron go to the consortium's mailbox
			mockPolarisFixture.verifyCreatePatronBodyContains("\"EmailAddress\":\"ill-notices@consortium.example.org\"");

			// The patron is born with the address check date already pushed into the future, so it never
			// carries the block Polaris derives from a past date
			mockPolarisFixture.verifyCreatePatronBodyContains(
				addressCheckDateFragment(VIRTUAL_PATRON_ADDRESS_CHECK_YEARS));

			// Since Polaris raised no block, there is nothing to re-apply and, crucially, nothing to warn about
			mockPolarisFixture.verifyNoUpdatePatronDates(polarisBarcode);
			assertThat(patron.hasWarnings(), is(false));
		}

		@Test
		void shouldFallBackToShorterAddressCheckDateWhenPolarisRefusesTheLongerOne() {
			// Arrange
			final var itemId = generateNumericLocalId();

			mockGetItem(itemId, generateBarcode(), generateNumericLocalId());

			final var patronId = generateNumericLocalId();
			final var polarisBarcode = generateBarcode();

			mockPolarisFixture.mockCreatePatron(
				PatronRegistrationCreateResult.builder()
					.patronID(patronId)
					.barcode(polarisBarcode)
					.papiErrorCode(0)
					.build());

			// Local rules clamped the create date, so Polaris raised the verify-patron-data block
			final var blockId = generateNumericLocalId();
			mockPolarisFixture.mockGetPatronBlocksSummary(patronId, List.of(
				verifyPatronDataBlock(patronId, blockId)));
			mockPolarisFixture.mockDeletePatronBlock(patronId, VERIFY_PATRON_DATA_BLOCK, blockId);

			// Local rules refuse the longer period (error code), but accept the shorter one.
			// The PAPI date update is keyed by barcode, not patron id.
			mockPolarisFixture.mockUpdatePatronDates(polarisBarcode, -1);
			mockPolarisFixture.mockUpdatePatronDates(polarisBarcode, 0);

			final var patron = Patron.builder()
				.uniqueIds(List.of("dcb_unique_Id"))
				.localPatronType("1")
				.localHomeLibraryCode("39")
				.localBarcodes(List.of(generateBarcode()))
				.localItemId(convertIntegerToString(itemId))
				.build();

			// Act
			final var client = hostLmsFixture.createClient(CATALOGUING_HOST_LMS_CODE);

			final var response = singleValueFrom(client.createPatron(patron));

			// Assert
			assertThat(response, is(convertIntegerToString(patronId)));

			mockPolarisFixture.verifyUpdatePatronDatesContains(polarisBarcode,
				addressCheckDateFragment(VIRTUAL_PATRON_ADDRESS_CHECK_YEARS));

			mockPolarisFixture.verifyUpdatePatronDatesContains(polarisBarcode,
				addressCheckDateFragment(VIRTUAL_PATRON_ADDRESS_CHECK_FALLBACK_YEARS));

			// The fallback worked, so there is nothing for library staff to fix
			assertThat(patron.hasWarnings(), is(false));
		}

		@Test
		void shouldWarnWhenPolarisRefusesEveryAddressCheckDate() {
			// Arrange
			final var itemId = generateNumericLocalId();

			mockGetItem(itemId, generateBarcode(), generateNumericLocalId());

			final var patronId = generateNumericLocalId();
			final var polarisBarcode = generateBarcode();

			mockPolarisFixture.mockCreatePatron(
				PatronRegistrationCreateResult.builder()
					.patronID(patronId)
					.barcode(polarisBarcode)
					.papiErrorCode(0)
					.build());

			// Local rules clamped the create date, so Polaris raised the verify-patron-data block
			final var blockId = generateNumericLocalId();
			mockPolarisFixture.mockGetPatronBlocksSummary(patronId, List.of(
				verifyPatronDataBlock(patronId, blockId)));
			mockPolarisFixture.mockDeletePatronBlock(patronId, VERIFY_PATRON_DATA_BLOCK, blockId);

			mockPolarisFixture.mockUpdatePatronDatesAlwaysFails(polarisBarcode);

			final var patron = Patron.builder()
				.uniqueIds(List.of("dcb_unique_Id"))
				.localPatronType("1")
				.localHomeLibraryCode("39")
				.localBarcodes(List.of(generateBarcode()))
				.localItemId(convertIntegerToString(itemId))
				.build();

			// Act
			final var client = hostLmsFixture.createClient(CATALOGUING_HOST_LMS_CODE);

			final var response = singleValueFrom(client.createPatron(patron));

			// Assert
			// The patron is still usable for everything except circulation,
			// so the request continues and library staff are told what to fix
			assertThat(response, is(convertIntegerToString(patronId)));

			assertThat(patron.getWarnings(), contains(
				containsString("Unable to move the address check date for virtual patron " + patronId)));
		}

		private static String addressCheckDateFragment(int yearsAhead) {
			return "\"AddrCheckDate\":\"%d-".formatted(LocalDate.now(UTC).plusYears(yearsAhead).getYear());
		}

		private static ApplicationServicesClient.PatronBlockGetRow verifyPatronDataBlock(
			Integer patronId, Integer blockId) {

			return ApplicationServicesClient.PatronBlockGetRow.builder()
				.patronID(patronId)
				.blockType(VERIFY_PATRON_DATA_BLOCK)
				.blockID(blockId)
				.build();
		}

		@Test
		void shouldFailWhenCreatingVirtualPatronReturnsNonZeroErrorCode() {
			// Arrange
			final var localItemId = generateNumericLocalId();

			mockGetItem(localItemId, generateBarcode(), generateNumericLocalId());

			mockPolarisFixture.mockCreatePatron(PatronRegistrationCreateResult.builder()
				.papiErrorCode(-3505)
				.errorMessage("Duplicate barcode")
				.build());

			final var patronBarcode = generateBarcode();

			final var patron = Patron.builder()
				.uniqueIds(List.of("dcb_unique_Id"))
				.localPatronType("1")
				.localHomeLibraryCode("39")
				.localBarcodes(List.of(patronBarcode))
				.localItemId(convertIntegerToString(localItemId))
				.build();

			// Act
			final var client = hostLmsFixture.createClient(CATALOGUING_HOST_LMS_CODE);

			final var problem = assertThrows(ThrowableProblem.class,
				() -> singleValueFrom(client.createPatron(patron)));

			// Assert
			assertThat(problem, allOf(
				notNullValue(),
				hasMessage("Unable to create virtual patron at polaris - error code: -3505: Duplicate barcode"),
				hasParameters(hasEntry(equalTo("patron"), is(notNullValue()))),
				hasParameters(hasEntry(equalTo("errorCode"), is(-3505))),
				hasParameters(hasEntry(equalTo("errorMessage"), is("Duplicate barcode")))
			));
		}

		@Test
		void shouldBeAbleToUpdateAnExistingPatron() {
			// Arrange
			final var patronId = generateNumericLocalId();
			final var barcode = generateBarcode();
			final var organisationId = "39";
			final var newPatronCodeId = "7";

			mockPolarisFixture.mockGetPatronBarcode(patronId, barcode);
			mockPolarisFixture.mockUpdatePatron(barcode);

			mockPolarisFixture.mockGetPatron(patronId,
				ApplicationServicesClient.PatronData.builder()
					.patronID((patronId))
					.patronCodeID(parseInt(newPatronCodeId))
					.barcode(barcode)
					.organizationID(parseInt(organisationId))
					.build());

			mockPolarisFixture.mockGetPatronCirculationBlocks(barcode,
				PatronCirculationBlocksResult.builder()
					.canPatronCirculate(true)
					.build());

			final var canonicalPatronType = "UNDERGRADUATE";

			referenceValueMappingFixture.defineNumericPatronTypeRangeMapping(CATALOGUING_HOST_LMS_CODE,
				parseLong(newPatronCodeId), parseLong(newPatronCodeId), "DCB", canonicalPatronType);

			// Act
			final var client = hostLmsFixture.createClient(CATALOGUING_HOST_LMS_CODE);

			final var updatedPatron = singleValueFrom(client.updatePatron(
				convertIntegerToString(patronId), newPatronCodeId));

			// Assert
			mockPolarisFixture.verifyUpdatePatron(barcode,
				PAPIClient.PatronRegistration.builder()
					// These values have to line up with the config of the client
					.logonBranchID(73)
					.logonUserID(1)
					.logonWorkstationID(1)
					.patronCode(Integer.valueOf(newPatronCodeId))
					.build());

			assertThat(updatedPatron, allOf(
				notNullValue(),
				hasLocalIds(convertIntegerToString(patronId)),
				hasLocalPatronType(newPatronCodeId),
				hasCanonicalPatronType(canonicalPatronType),
				hasLocalBarcodes(barcode),
				hasHomeLibraryCode(organisationId),
				isNotBlocked()
			));
		}

		@ParameterizedTest
		@EnumSource(value = CanonicalItemState.class, names = {"RECEIVED", "COMPLETED"})
		void shouldDoNothingForItemStatesPolarisCheckInAlreadyHandles(CanonicalItemState state) {
			// Act
			final var client = hostLmsFixture.createClient(CATALOGUING_HOST_LMS_CODE);

			final var itemId = generateNumericLocalId();
			final var response = singleValueFrom(client.updateItemStatus(
				HostLmsItem.builder().localId(convertIntegerToString(itemId)).build(), state));

			// Assert
			assertThat(response, is("OK"));
			mockPolarisFixture.verifyItemNeverRead(itemId);
		}

		@ParameterizedTest
		@EnumSource(value = CanonicalItemState.class, names = {"OFFSITE", "MISSING", "ONHOLDSHELF"})
		void shouldAnswerAndRaiseAnAlarmForItemStatesPolarisCannotSet(CanonicalItemState state) {
			// Act
			final var client = hostLmsFixture.createClient(CATALOGUING_HOST_LMS_CODE);

			final var itemId = generateNumericLocalId();
			final var response = singleValueFrom(client.updateItemStatus(
				HostLmsItem.builder().localId(convertIntegerToString(itemId)).build(), state));

			// Assert - the request carries on; an operator sees the alarm
			assertThat(response, is("OK"));
			mockPolarisFixture.verifyItemNeverRead(itemId);

			final var alarmCode = "ILS." + CATALOGUING_HOST_LMS_CODE + ".POLARIS_UNSUPPORTED_ITEM_STATE";
			final var alarm = singleValueFrom(alarmRepository.findByCode(alarmCode));
			assertThat(alarm, is(notNullValue()));
			assertThat(String.valueOf(alarm.getAlarmDetails().get("itemStates")), containsString(state.name()));
		}

		@Test
		void shouldBeAbleToCheckOutAnItemToPatron() {
			// Arrange
			final var itemId = generateNumericLocalId();
			final var patronId = generateNumericLocalId();
			final var patronBarcode = generateBarcode();

			mockPolarisFixture.mockGetItemStatuses(List.of(availableStatus()));

			final var itemBarcode = generateBarcode();

			mockGetItem(itemId, itemBarcode, generateNumericLocalId());
			mockItemWorkflow(generateNumericLocalId());

			// checkout
			mockPolarisFixture.mockGetPatronBarcode(patronId, patronBarcode);
			mockPolarisFixture.mockGetItemBarcode(itemId, itemBarcode);

			// no blocks, so the proven PAPI checkout path is used
			mockPolarisFixture.mockGetPatronBlocksSummary(patronId);

			mockPolarisFixture.mockItemCheckout(patronBarcode,
				ItemOperationResult.builder()
					.itemRecordID(convertIntegerToString(itemId))
					.papiErrorCode(0)
					.build());

			// Act
			final var client = hostLmsFixture.createClient(CATALOGUING_HOST_LMS_CODE);

			final var command = CheckoutItemCommand.builder()
				.itemId(convertIntegerToString(itemId))
				.patronId(convertIntegerToString(patronId))
				.patronBarcode(patronBarcode)
				.build();

			final var response = singleValueFrom(client.checkOutItemToPatron(command));

			// Assert
			assertThat(response, is(notNullValue()));
			assertThat(response, is("OK"));

			// A patron with no blocks must not go anywhere near the block-override workflow
			mockPolarisFixture.verifyWorkflowBodyNeverContains("IgnorePatronBlocksCheck");
		}

		@Test
		void shouldCheckOutViaWorkflowWithOverrideWhenPatronBlockedOnlyByAddressCheck() {
			// Arrange
			final var itemId = generateNumericLocalId();
			final var patronId = generateNumericLocalId();
			final var patronBarcode = generateBarcode();
			final var itemBarcode = generateBarcode();

			mockPolarisFixture.mockGetItemStatuses(List.of(availableStatus()));
			mockGetItem(itemId, itemBarcode, generateNumericLocalId());
			mockItemWorkflow(generateNumericLocalId());

			mockPolarisFixture.mockGetPatronBarcode(patronId, patronBarcode);
			mockPolarisFixture.mockGetItemBarcode(itemId, itemBarcode);

			// The only thing stopping the patron is the address check (verify-patron-data) block
			mockPolarisFixture.mockGetPatronBlocksSummary(patronId, List.of(
				ApplicationServicesClient.PatronBlockGetRow.builder()
					.patronID(patronId)
					.blockType(VERIFY_PATRON_DATA_BLOCK)
					.blockID(generateNumericLocalId())
					.build()));

			// The checkout workflow POST is the second workflow call (update item status is the first)
			mockPolarisFixture.mockWorkflowResponseOnce(WorkflowResponse.builder()
				.workflowRequestGuid(randomUUID().toString())
				.workflowStatus(1)
				.build());

			// Act
			final var client = hostLmsFixture.createClient(CATALOGUING_HOST_LMS_CODE);

			final var response = singleValueFrom(client.checkOutItemToPatron(CheckoutItemCommand.builder()
				.itemId(convertIntegerToString(itemId))
				.patronId(convertIntegerToString(patronId))
				.patronBarcode(patronBarcode)
				.build()));

			// Assert
			assertThat(response, is("OK"));

			// Checked out via the workflow endpoint with the block override on
			mockPolarisFixture.verifyWorkflowBodyContains("\"IgnorePatronBlocksCheck\":true");
			mockPolarisFixture.verifyWorkflowBodyContains("\"CheckoutTypeID\":6");
			mockPolarisFixture.verifyWorkflowBodyContains("\"PatronBarcode\":\"%s\"".formatted(patronBarcode));

			// and NOT via the PAPI checkout, which cannot override the block
			mockPolarisFixture.verifyNoItemCheckout(patronBarcode);
		}

		@Test
		void shouldCheckOutViaWorkflowWithOverrideWhenVirtualPatronRegistrationHasExpired() {
			// Arrange
			final var itemId = generateNumericLocalId();
			final var patronId = generateNumericLocalId();
			final var patronBarcode = generateBarcode();
			final var itemBarcode = generateBarcode();

			mockPolarisFixture.mockGetItemStatuses(List.of(availableStatus()));
			mockGetItem(itemId, itemBarcode, generateNumericLocalId());
			mockItemWorkflow(generateNumericLocalId());

			mockPolarisFixture.mockGetPatronBarcode(patronId, patronBarcode);
			mockPolarisFixture.mockGetItemBarcode(itemId, itemBarcode);

			// The virtual patron has expired - a self-inflicted block that must not stop the loan
			mockPolarisFixture.mockGetPatronBlocksSummary(patronId, List.of(
				ApplicationServicesClient.PatronBlockGetRow.builder()
					.patronID(patronId)
					.blockType(REGISTRATION_HAS_EXPIRED_BLOCK)
					.blockID(generateNumericLocalId())
					.build()));

			mockPolarisFixture.mockWorkflowResponseOnce(WorkflowResponse.builder()
				.workflowRequestGuid(randomUUID().toString())
				.workflowStatus(1)
				.build());

			// Act
			final var client = hostLmsFixture.createClient(CATALOGUING_HOST_LMS_CODE);

			final var response = singleValueFrom(client.checkOutItemToPatron(CheckoutItemCommand.builder()
				.itemId(convertIntegerToString(itemId))
				.patronId(convertIntegerToString(patronId))
				.patronBarcode(patronBarcode)
				.build()));

			// Assert
			assertThat(response, is("OK"));

			// An expired virtual patron is checked out via the workflow with the block override on
			mockPolarisFixture.verifyWorkflowBodyContains("\"IgnorePatronBlocksCheck\":true");
			mockPolarisFixture.verifyNoItemCheckout(patronBarcode);
		}

		@Test
		void shouldNotOverrideBlocksWhenPatronHasANonAddressBlock() {
			// Arrange
			final var itemId = generateNumericLocalId();
			final var patronId = generateNumericLocalId();
			final var patronBarcode = generateBarcode();
			final var itemBarcode = generateBarcode();

			mockPolarisFixture.mockGetItemStatuses(List.of(availableStatus()));
			mockGetItem(itemId, itemBarcode, generateNumericLocalId());
			mockItemWorkflow(generateNumericLocalId());

			mockPolarisFixture.mockGetPatronBarcode(patronId, patronBarcode);
			mockPolarisFixture.mockGetItemBarcode(itemId, itemBarcode);

			// A non-address block is present, so we must not bypass anything
			final var someOtherBlockType = 5;
			mockPolarisFixture.mockGetPatronBlocksSummary(patronId, List.of(
				ApplicationServicesClient.PatronBlockGetRow.builder()
					.patronID(patronId)
					.blockType(someOtherBlockType)
					.blockID(generateNumericLocalId())
					.build(),
				ApplicationServicesClient.PatronBlockGetRow.builder()
					.patronID(patronId)
					.blockType(VERIFY_PATRON_DATA_BLOCK)
					.blockID(generateNumericLocalId())
					.build()));

			mockPolarisFixture.mockItemCheckout(patronBarcode,
				ItemOperationResult.builder()
					.itemRecordID(convertIntegerToString(itemId))
					.papiErrorCode(0)
					.build());

			// Act
			final var client = hostLmsFixture.createClient(CATALOGUING_HOST_LMS_CODE);

			final var response = singleValueFrom(client.checkOutItemToPatron(CheckoutItemCommand.builder()
				.itemId(convertIntegerToString(itemId))
				.patronId(convertIntegerToString(patronId))
				.patronBarcode(patronBarcode)
				.build()));

			// Assert
			assertThat(response, is("OK"));

			// The real block must reach Polaris via the normal checkout, never be overridden
			mockPolarisFixture.verifyWorkflowBodyNeverContains("IgnorePatronBlocksCheck");
		}

		@Test
		void shouldOverrideACheckoutRefusedForABlockPolarisOnlyRaisesAtCheckout() {
			// Arrange
			final var itemId = generateNumericLocalId();
			final var patronId = generateNumericLocalId();
			final var patronBarcode = generateBarcode();
			final var itemBarcode = generateBarcode();

			mockPolarisFixture.mockGetItemStatuses(List.of(availableStatus()));
			mockGetItem(itemId, itemBarcode, generateNumericLocalId());
			mockItemWorkflow(generateNumericLocalId());

			mockPolarisFixture.mockGetPatronBarcode(patronId, patronBarcode);
			mockPolarisFixture.mockGetItemBarcode(itemId, itemBarcode);

			// Nothing stored on the patron, as seen in production, yet Polaris refuses the PAPI checkout
			mockPolarisFixture.mockGetPatronBlocksSummary(patronId);
			mockPolarisFixture.mockItemCheckout(patronBarcode, patronBlockedCheckout(itemId));
			mockPolarisFixture.mockGetPatronCirculationBlocks(patronBarcode,
				PAPIClient.PatronCirculationBlocksResult.builder()
					.papiErrorCode(0)
					.canPatronCirculate(false)
					.blocks(List.of(new PAPIClient.CirculationBlock("Patron's address needs to be verified")))
					.build());

			mockPolarisFixture.mockWorkflowResponseOnce(WorkflowResponse.builder()
				.workflowRequestGuid(randomUUID().toString())
				.workflowStatus(1)
				.build());

			// Act
			final var client = hostLmsFixture.createClient(CATALOGUING_HOST_LMS_CODE);

			final var response = singleValueFrom(client.checkOutItemToPatron(CheckoutItemCommand.builder()
				.itemId(convertIntegerToString(itemId))
				.patronId(convertIntegerToString(patronId))
				.patronBarcode(patronBarcode)
				.build()));

			// Assert
			assertThat(response, is("OK"));

			mockPolarisFixture.verifyWorkflowBodyContains("\"IgnorePatronBlocksCheck\":true");
			mockPolarisFixture.verifyWorkflowBodyContains("\"PatronBarcode\":\"%s\"".formatted(patronBarcode));
		}

		@Test
		void shouldNotOverrideACheckoutRefusalWhenAPersonPlacedABlock() {
			// Arrange
			final var itemId = generateNumericLocalId();
			final var patronId = generateNumericLocalId();
			final var patronBarcode = generateBarcode();
			final var itemBarcode = generateBarcode();

			mockPolarisFixture.mockGetItemStatuses(List.of(availableStatus()));
			mockGetItem(itemId, itemBarcode, generateNumericLocalId());
			mockItemWorkflow(generateNumericLocalId());

			mockPolarisFixture.mockGetPatronBarcode(patronId, patronBarcode);
			mockPolarisFixture.mockGetItemBarcode(itemId, itemBarcode);

			final var blockAPersonPlaced = 5;
			mockPolarisFixture.mockGetPatronBlocksSummary(patronId, List.of(
				ApplicationServicesClient.PatronBlockGetRow.builder()
					.patronID(patronId)
					.blockType(blockAPersonPlaced)
					.blockID(generateNumericLocalId())
					.build()));
			mockPolarisFixture.mockItemCheckout(patronBarcode, patronBlockedCheckout(itemId));
			mockPolarisFixture.mockGetPatronCirculationBlocks(patronBarcode,
				PAPIClient.PatronCirculationBlocksResult.builder()
					.papiErrorCode(0)
					.canPatronCirculate(false)
					.build());

			// Act
			final var client = hostLmsFixture.createClient(CATALOGUING_HOST_LMS_CODE);

			final var problem = assertThrows(ThrowableProblem.class,
				() -> singleValueFrom(client.checkOutItemToPatron(CheckoutItemCommand.builder()
					.itemId(convertIntegerToString(itemId))
					.patronId(convertIntegerToString(patronId))
					.patronBarcode(patronBarcode)
					.build())));

			// Assert
			assertThat(problem, hasProperty("title", is("Polaris itemCheckoutPost failed")));

			mockPolarisFixture.verifyWorkflowBodyNeverContains("IgnorePatronBlocksCheck");
		}

		@Test
		void shouldNotOverrideACheckoutRefusalWhenTheHostLmsTurnsTheOverrideOff() {
			// Arrange
			final var itemId = generateNumericLocalId();
			final var patronId = generateNumericLocalId();
			final var patronBarcode = generateBarcode();
			final var itemBarcode = generateBarcode();

			mockPolarisFixture.mockGetItemStatuses(List.of(availableStatus()));
			mockGetItem(itemId, itemBarcode, generateNumericLocalId());
			mockItemWorkflow(generateNumericLocalId());

			mockPolarisFixture.mockGetPatronBarcode(patronId, patronBarcode);
			mockPolarisFixture.mockGetItemBarcode(itemId, itemBarcode);

			mockPolarisFixture.mockGetPatronBlocksSummary(patronId);
			mockPolarisFixture.mockItemCheckout(patronBarcode, patronBlockedCheckout(itemId));

			// Act
			final var client = hostLmsFixture.createClient(NO_CHECKOUT_OVERRIDE_HOST_LMS_CODE);

			final var problem = assertThrows(ThrowableProblem.class,
				() -> singleValueFrom(client.checkOutItemToPatron(CheckoutItemCommand.builder()
					.itemId(convertIntegerToString(itemId))
					.patronId(convertIntegerToString(patronId))
					.patronBarcode(patronBarcode)
					.build())));

			// Assert
			assertThat(problem, hasProperty("title", is("Polaris itemCheckoutPost failed")));

			mockPolarisFixture.verifyWorkflowBodyNeverContains("IgnorePatronBlocksCheck");
		}

		private static ItemOperationResult patronBlockedCheckout(Integer itemId) {
			// What a production Polaris answered on 64 refused checkouts between Aug and Oct 2026
			return ItemOperationResult.builder()
				.itemRecordID(convertIntegerToString(itemId))
				.papiErrorCode(-6101)
				.errorMessage("Patron block")
				.patronBlockFlags(512)
				.build();
		}

		@Test
		void shouldCancelAHold() {
			// Arrange
			final var patronId = generateNumericLocalId();
			final var patronBarcode = generateBarcode();
			final var holdId = generateNumericLocalIdAsString();

			mockPolarisFixture.mockGetPatronBarcode(patronId, patronBarcode);
			mockPolarisFixture.mockCancelHold(patronBarcode, holdId,
				"{ \"PAPIErrorCode\": 0, \"ErrorMessage\": null }");

			// Act
			final var client = hostLmsFixture.createClient(CATALOGUING_HOST_LMS_CODE);

			final var cancelled = singleValueFrom(client.cancelHoldRequest(CancelHoldRequestParameters.builder()
				.patronId(convertIntegerToString(patronId))
				.localRequestId(holdId)
				.build()));

			// Assert
			assertThat(cancelled, is(holdId));
		}

		@Test
		void shouldFailToCancelAHoldWhenPolarisSendsNoErrorCode() {
			// Arrange
			final var patronId = generateNumericLocalId();
			final var patronBarcode = generateBarcode();
			final var holdId = generateNumericLocalIdAsString();

			mockPolarisFixture.mockGetPatronBarcode(patronId, patronBarcode);
			mockPolarisFixture.mockCancelHold(patronBarcode, holdId, "{ \"ErrorMessage\": \"Something went wrong\" }");

			// Act
			final var client = hostLmsFixture.createClient(CATALOGUING_HOST_LMS_CODE);

			final var problem = assertThrows(ThrowableProblem.class,
				() -> singleValueFrom(client.cancelHoldRequest(CancelHoldRequestParameters.builder()
					.patronId(convertIntegerToString(patronId))
					.localRequestId(holdId)
					.build())));

			// Assert
			assertThat(problem, hasProperty("title", is("Failed to cancel hold request")));
			assertThat("The patron's barcode is not carried into the audit",
				problem.getParameters().containsKey("PatronBarcode"), is(false));
		}

		@Test
		void shouldBeAbleToRenewItem() {
			// Arrange
			final var localItemId = generateNumericLocalIdAsString();
			final var localPatronId = generateNumericLocalIdAsString();
			final var localItemBarcode = generateBarcode();
			final var localPatronBarcode = generateBarcode();

			final var hostLmsRenewal = HostLmsRenewal.builder()
				.localItemId(localItemId)
				.localPatronId(localPatronId)
				.localItemBarcode(localItemBarcode)
				.localPatronBarcode(localPatronBarcode).build();

			// Polaris prefixes a virtual patron's barcode, so it never matches the one DCB stored
			final var polarisPatronBarcode = "DCB-" + localPatronBarcode;
			mockPolarisFixture.mockGetPatronBarcode(Integer.valueOf(localPatronId), polarisPatronBarcode);

			mockPolarisFixture.mockItemCheckout(polarisPatronBarcode,
				ItemOperationResult.builder()
					.itemRecordID(localItemId)
					.papiErrorCode(0)
					.build());

			// Act
			final var client = hostLmsFixture.createClient(CATALOGUING_HOST_LMS_CODE);

			final var response = singleValueFrom(client.renew(hostLmsRenewal));

			// Assert
			assertThat(response, is(notNullValue()));
			assertThat(response, allOf(
				hasProperty("localItemId", is(localItemId)),
				hasProperty("localPatronId", is(localPatronId)),
				hasProperty("localItemBarcode", is(localItemBarcode)),
				hasProperty("localPatronBarcode", is(localPatronBarcode))
			));
		}

		@Test
		void shouldTranslateRenewalErrorResponses() {
			// Arrange
			final var localItemId = generateNumericLocalIdAsString();
			final var localPatronId = generateNumericLocalIdAsString();
			final var localItemBarcode = generateBarcode();
			final var localPatronBarcode = generateBarcode();

			final var hostLmsRenewal = HostLmsRenewal.builder()
				.localItemId(localItemId)
				.localPatronId(localPatronId)
				.localItemBarcode(localItemBarcode)
				.localPatronBarcode(localPatronBarcode)
				.build();

			final var errorMessage = "The item cannot be checked out because the item is blocked.";

			mockPolarisFixture.mockGetPatronBarcode(Integer.valueOf(localPatronId), localPatronBarcode);
			mockPolarisFixture.mockItemCheckout(localPatronBarcode,
				ItemOperationResult.builder()
					.itemRecordID(localItemId)
					.papiErrorCode(6112)
					.errorMessage(errorMessage)
					.build());

			// Act
			final var client = hostLmsFixture.createClient(CATALOGUING_HOST_LMS_CODE);

			final var problem = assertThrows(ThrowableProblem.class, () -> singleValueFrom(client.renew(hostLmsRenewal)));

			// Assert
			assertThat(problem, allOf(
				hasProperty("title", is("Polaris itemCheckoutPost failed")),
				hasProperty("detail", is(errorMessage))
			));
		}

		@Test
		void shouldBeAbleToCreateBib() {
			// Arrange
			final var bibId = generateNumericLocalId();

			mockPolarisFixture.mockCreateBib(bibId);

			// Act
			final var client = hostLmsFixture.createClient(CATALOGUING_HOST_LMS_CODE);

			final var receivedBibId = singleValueFrom(client.createBib(
				Bib.builder()
					.title("title")
					.build()));

			// Assert
			assertThat(receivedBibId, is(convertIntegerToString(bibId)));
		}

		@Test
		void shouldCreateBibWithMaterialTypeFromSourceRecord() {
			// DCB-2215: a video recording has to reach Polaris with leader position 06 set to 'g',
			// otherwise Polaris types the virtual bib as a book by default
			// Arrange
			final var bibId = generateNumericLocalId();

			mockPolarisFixture.mockCreateBib(bibId);

			// Act
			final var client = hostLmsFixture.createClient(CATALOGUING_HOST_LMS_CODE);

			final var receivedBibId = singleValueFrom(client.createBib(
				Bib.builder()
					.title("title")
					.typeOfRecord("g")
					.build()));

			// Assert
			assertThat(receivedBibId, is(convertIntegerToString(bibId)));

			mockPolarisFixture.verifyCreateBibBodyContains("00000cgm a2200000 a 4500");
		}

		@Test
		void shouldRefuseABibPolarisResolvedOntoARecordThePacDisplays() {
			// Arrange
			final var bibId = generateNumericLocalId();

			mockPolarisFixture.mockCreateBibResolvingOntoDisplayedBib(bibId);

			// Act
			final var client = hostLmsFixture.createClient(CATALOGUING_HOST_LMS_CODE);

			final var problem = assertThrows(ThrowableProblem.class,
				() -> singleValueFrom(client.createBib(Bib.builder().title("title").build())));

			// Assert
			assertThat(problem, hasProperty("title", is("Polaris did not create a hidden virtual bib")));
		}

		@Test
		void shouldKeepABibWhoseReadBackDoesNotSayWhetherThePacDisplaysItAndRaiseAnAlarm() {
			final var bibId = generateNumericLocalId();

			mockPolarisFixture.mockCreateBibWithReadBackSilentOnDisplay(bibId);

			final var client = hostLmsFixture.createClient(CATALOGUING_HOST_LMS_CODE);

			// A missing answer is not evidence of a displayed bib, so the request goes on
			final var receivedBibId = singleValueFrom(client.createBib(Bib.builder().title("title").build()));

			assertThat(receivedBibId, is(convertIntegerToString(bibId)));
			assertUnconfirmedVirtualBibAlarmNames(bibId);
		}

		@Test
		void shouldKeepABibWhoseReadBackFailsAndRaiseAnAlarm() {
			final var bibId = generateNumericLocalId();

			mockPolarisFixture.mockCreateBibWithReadBackFailing(bibId);

			final var client = hostLmsFixture.createClient(CATALOGUING_HOST_LMS_CODE);

			final var receivedBibId = singleValueFrom(client.createBib(Bib.builder().title("title").build()));

			assertThat(receivedBibId, is(convertIntegerToString(bibId)));
			assertUnconfirmedVirtualBibAlarmNames(bibId);
		}

		private void assertUnconfirmedVirtualBibAlarmNames(Integer bibId) {
			final var alarm = singleValueFrom(alarmRepository.findByCode(
				"ILS." + CATALOGUING_HOST_LMS_CODE + ".POLARIS_VIRTUAL_BIB_UNCONFIRMED"));
			assertThat(alarm, is(notNullValue()));
			assertThat(String.valueOf(alarm.getAlarmDetails().get("bibIds")), containsString(String.valueOf(bibId)));
		}

		@Test
		void shouldCreateBibWithBookMaterialTypeWhenSourceTypeIsUnknown() {
			// Arrange
			final var bibId = generateNumericLocalId();

			mockPolarisFixture.mockCreateBib(bibId);

			// Act
			final var client = hostLmsFixture.createClient(CATALOGUING_HOST_LMS_CODE);

			final var receivedBibId = singleValueFrom(client.createBib(
				Bib.builder()
					.title("title")
					.build()));

			// Assert
			assertThat(receivedBibId, is(convertIntegerToString(bibId)));

			mockPolarisFixture.verifyCreateBibBodyContains("00000cam a2200000 a 4500");
		}

		@Test
		void shouldFailWhenUnexpectedResponseReceivedDuringBibCreation() {
			// Arrange
			mockPolarisFixture.mockCreateBibNotAuthorisedResponse();

			// Act
			final var client = hostLmsFixture.createClient(CATALOGUING_HOST_LMS_CODE);

			final var problem = assertThrows(ThrowableProblem.class,
				() -> singleValueFrom(client.createBib(
					Bib.builder()
						.title("title")
						.build())));

			// Assert
			assertThat(problem, allOf(
				hasMessageForHostLms(CATALOGUING_HOST_LMS_CODE),
				hasResponseStatusCode(401),
				hasTextResponseBody("No body"),
				hasRequestUrl("https://polaris-hostlms-tests.com/polaris.applicationservices/api/v1/eng/20/polaris/73/1/bibliographicrecords?type=create")
			));
		}

		@Test
		void shouldBeAbleToDeleteBib() {
			// Arrange
			final var localBibId = generateNumericLocalId();

			final var workflowRequestId = randomUUID().toString();

			mockPolarisFixture.mockStartWorkflow(confirmDeleteBibWorkflowPrompt(workflowRequestId));
			mockPolarisFixture.mockContinueWorkflow(workflowRequestId, defaultWorkflowResponse());

			// Act
			final var client = hostLmsFixture.createClient(CATALOGUING_HOST_LMS_CODE);

			final var response = singleValueFrom(client.deleteBib(convertIntegerToString(localBibId)));

			// Assert
			assertThat(response, is("OK"));
		}

		@Test
		void shouldFailToDeleteAVirtualItemPolarisListsAsBlocked() {
			// Arrange
			final var itemId = generateNumericLocalIdAsString();

			mockPolarisFixture.mockStartWorkflow(WorkflowResponse.builder()
				.workflowRequestGuid(randomUUID().toString())
				.workflowStatus(WorkflowResponse.CompletedSuccessfully)
				.answerExtension(AnswerExtension.builder()
					.answerData(AnswerData.builder()
						.blockedRecordIds(List.of(itemId))
						.deletedRecordIds(List.of())
						.build())
					.build())
				.build());

			// Act
			final var client = hostLmsFixture.createClient(CATALOGUING_HOST_LMS_CODE);

			final var problem = assertThrows(ThrowableProblem.class,
				() -> singleValueFrom(client.deleteItem(DeleteCommand.builder().itemId(itemId).build())));

			// Assert
			assertThat(problem, hasProperty("title", is("Polaris refused to delete the virtual item")));
		}

		@Test
		void shouldBeAbleToCreateVirtualItem() {
			// Arrange
			final var itemId = generateNumericLocalId();

			mockPolarisFixture.mockStartWorkflow(
				WorkflowResponse.builder()
					.workflowRequestGuid(randomUUID().toString())
					.answerExtension(AnswerExtension.builder()
						.answerData(AnswerData.builder()
							.itemRecord(ItemRecord.builder()
								.itemRecordID(itemId)
								.build())
							.build())
						.build())
					.build());

			defineItemTypeMapping("TEST:CIRC");

			// Act
			final var client = hostLmsFixture.createClient(CATALOGUING_HOST_LMS_CODE);

			final var item = singleValueFrom(client.createItem(
				CreateItemCommand.builder()
					.bibId(generateNumericLocalIdAsString())
					.barcode(generateBarcode())
					.patronHomeLocation("37")
					.canonicalItemType("TEST:CIRC")
					.build()));

			// Assert
			assertThat(item, allOf(
				notNullValue(),
				HostLmsItemMatchers.hasLocalId(itemId)
			));
		}

		@Test
		void shouldReportADuplicateBarcodeWhenPolarisRefusesTheVirtualItem() {
			// Arrange
			mockPolarisFixture.mockStartWorkflow(
				WorkflowResponse.builder()
					.workflowRequestGuid(randomUUID().toString())
					.workflowStatus(InputRequired)
					.prompt(Prompt.builder()
						.WorkflowPromptID(Prompt.DuplicateRecords)
						.title("Duplicate barcode detected")
						.message("This record appears to be a duplicate of existing records:")
						.build())
					.build());

			defineItemTypeMapping("TEST:CIRC");

			final var barcode = generateBarcode();

			// Act
			final var client = hostLmsFixture.createClient(CATALOGUING_HOST_LMS_CODE);

			final var problem = assertThrows(ThrowableProblem.class,
				() -> singleValueFrom(client.createItem(
					CreateItemCommand.builder()
						.bibId(generateNumericLocalIdAsString())
						.barcode(barcode)
						.patronHomeLocation("37")
						.canonicalItemType("TEST:CIRC")
						.build())));

			// Assert
			assertThat(problem.getMessage(), containsString(barcode + " already exists in host LMS"));
		}

		@Test
		void shouldFailToCreateVirtualItemIfStartingWorkflowRespondsWithMissingAnswer() {
			// Arrange
			mockPolarisFixture.mockStartWorkflow(
				WorkflowResponse.builder()
					.answerExtension(null)
					.informationMessages(List.of(
						InformationMessage.builder()
						.message("missing answer message")
						.build()))
					.build());

			// Act
			final var client = hostLmsFixture.createClient(CATALOGUING_HOST_LMS_CODE);

			final var problem = assertThrows(ThrowableProblem.class,
				() -> singleValueFrom(client.createItem(
					CreateItemCommand.builder()
						.bibId(generateNumericLocalIdAsString())
						.barcode(generateBarcode())
						.patronHomeLocation("37")
						.build()
				)));

			// Assert
			assertThat(problem, allOf(
				notNullValue(),
				messageContains(
					"Request to map item type was missing required parameters: itemTypeCode=null, hostLmsCode=polaris-cataloguing")
			));
		}

		@Test
		void shouldCountAHoldWhoseDetailCannotBeRead() {
			// Arrange - a hold with no item barcode, whose detail Polaris fails to return
			final var localItemId = generateNumericLocalId();
			final var holdId = generateNumericLocalId();

			mockPolarisFixture.mockGetItem(localItemId,
				ItemRecordFull.builder()
					.itemRecordID(localItemId)
					.barcode(generateBarcode())
					.itemStatusDescription(checkedOutCirculationStatus())
					.circulationData(CirculationData.builder().renewalCount(0).build())
					.bibInfo(BibInfo.builder()
						.bibliographicRecordID(generateNumericLocalId())
						.canItemBeRenewed(true)
						.build())
					.build());
			mockPolarisFixture.mockGetItemStatuses(List.of(checkedOutStatus()));
			mockPolarisFixture.mockGetItemHolds(localItemId, """
				{ "TotalCount": 1, "Offset": 0, "Reservations": [ { "SysHoldRequestID": %d, "SysHoldStatusID": 3 } ] }"""
				.formatted(holdId));
			mockPolarisFixture.mockGetHoldServerError(holdId);

			// Act
			final var localItem = getItem(localItemId);

			// Assert - counted, so a renewal over a possible hold is refused
			assertThat(localItem.getHoldCount(), is(1));
		}

		@Test
		void shouldCountTitleHoldsInTheCopysQueueWhenTheLibraryBlocksRenewalOnThem() {
			final var localItemId = loanedItemWithOneTitleHold();

			final var localItem = singleValueFrom(hostLmsFixture.createClient(TITLE_HOLDS_HOST_LMS_CODE)
				.getItem(HostLmsItem.builder().localId(String.valueOf(localItemId)).build()));

			assertThat(localItem.getHoldCount(), is(1));
			assertThat(localItem.getTitleHoldCount(), is(1));
		}

		@Test
		void shouldNotCountTitleHoldsWhenTheLibraryBlocksRenewalOnItemHoldsOnly() {
			final var localItemId = loanedItemWithOneTitleHold();

			final var localItem = getItem(localItemId);

			assertThat(localItem.getHoldCount(), is(0));
		}

		@Test
		void shouldCountOnlyTitleHoldsBeyondTheLibrarysNumberPerCopyLeavingOutCopiesMissingOrBilled() {
			final var bibId = generateNumericLocalId();
			final var localItemId = loanedItemWithTitleHolds(bibId, 5);

			mockPolarisFixture.mockGetItemsForBib(bibId, List.of(
				copy(localItemId, bibId, checkedOutCirculationStatus()),
				copy(generateNumericLocalId(), bibId, "Available"),
				copy(generateNumericLocalId(), bibId, "Missing"),
				copy(generateNumericLocalId(), bibId, "Billed")));
			mockPolarisFixture.mockGetItemStatuses(List.of(checkedOutStatus(), availableStatus(),
				status(10, "Missing", "Missing"), status(7, "Lost", "Billed")));

			final var localItem = getItem(TITLE_PER_COPY_HOST_LMS_CODE, localItemId);

			assertThat("5 title holds, 2 copies that could fill them at 2 each: 1 beyond", localItem.getHoldCount(), is(1));
			assertThat(localItem.getTitleHoldCount(), is(1));
		}

		@Test
		void shouldCountOnlyTitleHoldsTheShelfCannotFillWhereTheLibraryChoseUnfilled() {
			final var bibId = generateNumericLocalId();
			final var localItemId = loanedItemWithTitleHolds(bibId, 2);

			mockPolarisFixture.mockGetItemsForBib(bibId, List.of(
				copy(localItemId, bibId, checkedOutCirculationStatus()),
				copy(generateNumericLocalId(), bibId, "Available"),
				copy(generateNumericLocalId(), bibId, checkedOutCirculationStatus())));
			mockPolarisFixture.mockGetItemStatuses(List.of(checkedOutStatus(), availableStatus()));

			final var localItem = getItem(TITLE_UNFILLED_HOST_LMS_CODE, localItemId);

			assertThat(localItem.getHoldCount(), is(1));
			assertThat(localItem.getTitleHoldCount(), is(1));
		}

		@Test
		void aCopyWhoseStatusIsNotOneThatCountsDoesNotCount() {
			final var bibId = generateNumericLocalId();
			final var localItemId = loanedItemWithTitleHolds(bibId, 5);

			mockPolarisFixture.mockGetItemsForBib(bibId, List.of(
				copy(localItemId, bibId, checkedOutCirculationStatus()),
				copy(generateNumericLocalId(), bibId, "Mended")));
			mockPolarisFixture.mockGetItemStatuses(List.of(checkedOutStatus(), status(20, "Mended", "Mended")));

			final var localItem = getItem(TITLE_PER_COPY_HOST_LMS_CODE, localItemId);

			assertThat("5 title holds, 1 copy that counts at 2: 3 beyond", localItem.getHoldCount(), is(3));
			assertThat(localItem.getTitleHoldCount(), is(3));
		}

		@Test
		void aCopyWhoseStatusIsNotInTheLibrarysListDoesNotCount() {
			final var bibId = generateNumericLocalId();
			final var localItemId = loanedItemWithTitleHolds(bibId, 5);

			mockPolarisFixture.mockGetItemsForBib(bibId, List.of(
				copy(localItemId, bibId, checkedOutCirculationStatus()),
				copy(generateNumericLocalId(), bibId, "A status the library renamed")));
			mockPolarisFixture.mockGetItemStatuses(List.of(checkedOutStatus()));

			final var localItem = getItem(TITLE_PER_COPY_HOST_LMS_CODE, localItemId);

			assertThat("5 title holds, 1 copy that counts at 2: 3 beyond", localItem.getHoldCount(), is(3));
		}

		@Test
		void copiesOnOrderOrDamagedDoNotCount() {
			final var bibId = generateNumericLocalId();
			final var localItemId = loanedItemWithTitleHolds(bibId, 5);

			mockPolarisFixture.mockGetItemsForBib(bibId, List.of(
				copy(localItemId, bibId, checkedOutCirculationStatus()),
				copy(generateNumericLocalId(), bibId, "On Order"),
				copy(generateNumericLocalId(), bibId, "Damaged")));
			mockPolarisFixture.mockGetItemStatuses(List.of(checkedOutStatus(), status(13, "On-Order", "On Order"),
				status(16, "Damaged", "Damaged")));

			final var localItem = getItem(TITLE_PER_COPY_HOST_LMS_CODE, localItemId);

			assertThat("5 title holds, 1 copy that counts at 2: 3 beyond", localItem.getHoldCount(), is(3));
		}

		@Test
		void copiesHeldOrTransferredCount() {
			final var bibId = generateNumericLocalId();
			final var localItemId = loanedItemWithTitleHolds(bibId, 7);

			mockPolarisFixture.mockGetItemsForBib(bibId, List.of(
				copy(localItemId, bibId, checkedOutCirculationStatus()),
				copy(generateNumericLocalId(), bibId, "On hold shelf"),
				copy(generateNumericLocalId(), bibId, "In transit to pickup")));
			mockPolarisFixture.mockGetItemStatuses(List.of(checkedOutStatus(), status(4, "Held", "On hold shelf"),
				status(5, "Transferred", "In transit to pickup")));

			final var localItem = getItem(TITLE_PER_COPY_HOST_LMS_CODE, localItemId);

			assertThat("7 title holds, 3 copies that count at 2: 1 beyond", localItem.getHoldCount(), is(1));
		}

		@Test
		void aCopyPolarisDoesNotMarkHoldableCountsForNeitherChoice() {
			final var bibId = generateNumericLocalId();
			final var localItemId = loanedItemWithTitleHolds(bibId, 5);

			mockPolarisFixture.mockGetItemsForBib(bibId, List.of(
				copy(localItemId, bibId, checkedOutCirculationStatus()),
				notHoldableCopy(generateNumericLocalId(), bibId, "Available")));
			mockPolarisFixture.mockGetItemStatuses(List.of(checkedOutStatus(), availableStatus()));

			assertThat("title-per-copy: 5 title holds, 1 copy that counts at 2: 3 beyond",
				getItem(TITLE_PER_COPY_HOST_LMS_CODE, localItemId).getHoldCount(), is(3));

			final var otherBibId = generateNumericLocalId();
			final var otherItemId = loanedItemWithTitleHolds(otherBibId, 2);

			mockPolarisFixture.mockGetItemsForBib(otherBibId, List.of(
				copy(otherItemId, otherBibId, checkedOutCirculationStatus()),
				notHoldableCopy(generateNumericLocalId(), otherBibId, "Available")));

			assertThat("title-unfilled: no copy on the shelf can fill either title hold",
				getItem(TITLE_UNFILLED_HOST_LMS_CODE, otherItemId).getHoldCount(), is(2));
		}

		@Test
		void aListTheLibrarySetsReplacesTheStatusesThatCount() {
			final var bibId = generateNumericLocalId();
			final var localItemId = loanedItemWithTitleHolds(bibId, 5);

			mockPolarisFixture.mockGetItemsForBib(bibId, List.of(
				copy(localItemId, bibId, checkedOutCirculationStatus()),
				copy(generateNumericLocalId(), bibId, "In Processing")));
			mockPolarisFixture.mockGetItemStatuses(List.of(checkedOutStatus(), status(15, "In-Process", "In Processing")));

			assertThat("By default In-Process counts: 2 copies at 2, 1 beyond",
				getItem(TITLE_PER_COPY_HOST_LMS_CODE, localItemId).getHoldCount(), is(1));
			assertThat("The library's list leaves In-Process out: 1 copy at 2, 3 beyond",
				getItem(TITLE_PER_COPY_LISTED_HOST_LMS_CODE, localItemId).getHoldCount(), is(3));
		}

		private HostLmsItem getItem(String hostLmsCode, Integer localItemId) {
			return singleValueFrom(hostLmsFixture.createClient(hostLmsCode)
				.getItem(HostLmsItem.builder().localId(String.valueOf(localItemId)).build()));
		}

		private static ItemGetRow copy(Integer itemId, Integer bibId, String circStatus) {
			return ItemGetRow.builder().ItemRecordID(itemId).BibliographicRecordID(bibId).CircStatus(circStatus)
				.Holdable(true).build();
		}

		private static ItemGetRow notHoldableCopy(Integer itemId, Integer bibId, String circStatus) {
			return ItemGetRow.builder().ItemRecordID(itemId).BibliographicRecordID(bibId).CircStatus(circStatus)
				.Holdable(false).build();
		}

		private static PolarisLmsClient.PolarisItemStatus status(int id, String name, String description) {
			return PolarisLmsClient.PolarisItemStatus.builder()
				.itemStatusID(id).name(name).description(description).bannerText(description).build();
		}

		// A copy of the given title on loan, whose queue holds that many active title-level holds
		private Integer loanedItemWithTitleHolds(Integer bibId, int titleHolds) {
			final var localItemId = generateNumericLocalId();
			final var holdIds = java.util.stream.IntStream.range(0, titleHolds).mapToObj(i -> generateNumericLocalId()).toList();

			mockPolarisFixture.mockGetItem(localItemId,
				ItemRecordFull.builder()
					.itemRecordID(localItemId)
					.barcode(generateBarcode())
					.itemStatusDescription(checkedOutCirculationStatus())
					.circulationData(CirculationData.builder().renewalCount(0).build())
					.bibInfo(BibInfo.builder().bibliographicRecordID(bibId).canItemBeRenewed(true).build())
					.build());
			mockPolarisFixture.mockGetItemHolds(localItemId, "{ \"TotalCount\": %d, \"Offset\": 0, \"Reservations\": [ %s ] }"
				.formatted(titleHolds, holdIds.stream()
					.map(id -> "{ \"SysHoldRequestID\": %d, \"SysHoldStatusID\": 3 }".formatted(id))
					.collect(java.util.stream.Collectors.joining(", "))));
			holdIds.forEach(id -> mockPolarisFixture.mockGetHold(id, LibraryHold.builder().sysHoldStatus("Active").build()));

			return localItemId;
		}

		// A copy on loan whose queue holds one title-level hold, which Polaris lists with no item barcode
		private Integer loanedItemWithOneTitleHold() {
			final var localItemId = generateNumericLocalId();
			final var holdId = generateNumericLocalId();

			mockPolarisFixture.mockGetItem(localItemId,
				ItemRecordFull.builder()
					.itemRecordID(localItemId)
					.barcode(generateBarcode())
					.itemStatusDescription(checkedOutCirculationStatus())
					.circulationData(CirculationData.builder().renewalCount(0).build())
					.bibInfo(BibInfo.builder()
						.bibliographicRecordID(generateNumericLocalId())
						.canItemBeRenewed(true)
						.build())
					.build());
			mockPolarisFixture.mockGetItemStatuses(List.of(checkedOutStatus()));
			mockPolarisFixture.mockGetItemHolds(localItemId, """
				{ "TotalCount": 1, "Offset": 0, "Reservations": [ { "SysHoldRequestID": %d, "SysHoldStatusID": 3 } ] }"""
				.formatted(holdId));
			mockPolarisFixture.mockGetHold(holdId, LibraryHold.builder().sysHoldStatus("Active").build());

			return localItemId;
		}

		@Test
		void shouldNotCountAHoldWhoseDetailCannotBeReadWhenReadingAvailability() {
			// Arrange - the same unreadable hold, met while working out what can be lent
			defineItemTypeRangeMapping();

			final var bibId = generateNumericLocalId();
			final var itemId = generateNumericLocalId();
			final var holdId = generateNumericLocalId();

			mockPolarisFixture.mockGetItemsForBib(bibId, List.of(
				ItemGetRow.builder()
					.ItemRecordID(itemId)
					.BibliographicRecordID(bibId)
					.Barcode(generateBarcode())
					.MaterialType("Book")
					.IsDisplayInPAC(true)
					.CircStatus(checkedOutCirculationStatus())
					.DueDate(formatDueDate(generateDueDate(7)))
					.LocationID(15)
					.build()));
			mockPolarisFixture.mockGetMaterialTypes(List.of(bookMaterialType()));
			mockPolarisFixture.mockGetItemStatuses(List.of(checkedOutStatus()));
			mockPolarisFixture.mockGetItemHolds(itemId, """
				{ "TotalCount": 1, "Offset": 0, "Reservations": [ { "SysHoldRequestID": %d, "SysHoldStatusID": 3 } ] }"""
				.formatted(holdId));
			mockPolarisFixture.mockGetHoldServerError(holdId);

			// Act
			final var items = getItems(bibId, CATALOGUING_HOST_LMS_CODE);

			// Assert - a timeout must not make the copy look held and drop it from resolution
			assertThat(items, hasSize(1));
			assertThat(items.get(0), hasZeroHoldCount());
		}

		@Test
		void shouldBeAbleToGetAnItemById() {
			// Arrange
			final var localItemId = generateNumericLocalId();
			final var itemBarcode = generateBarcode();

			mockPolarisFixture.mockGetItem(localItemId,
				ItemRecordFull.builder()
					.itemRecordID(localItemId)
					.barcode(itemBarcode)
					.itemStatusDescription(checkedOutCirculationStatus())
					.circulationData(CirculationData.builder()
						.renewalCount(1)
						.build())
					// Must have some bib info because logic for renewal checks
					// does not tolerate this part of the response not being present
					.bibInfo(BibInfo.builder()
						.bibliographicRecordID(generateNumericLocalId())
						.canItemBeRenewed(false)
						.build())
					.build());

			mockPolarisFixture.mockGetItemStatuses(List.of(checkedOutStatus()));

			// Act
			final var localItem = getItem(localItemId);

			// Assert
			assertThat(localItem, allOf(
				notNullValue(),
				HostLmsItemMatchers.hasLocalId(localItemId),
				HostLmsItemMatchers.hasStatus("LOANED"),
				HostLmsItemMatchers.hasBarcode(itemBarcode),
				HostLmsItemMatchers.hasRenewalCount(1)
			));
		}

		@Test
		void shouldBeAbleToDefaultRenewalCount() {
			// Arrange
			final var localItemId = generateNumericLocalId();
			final var barcode = generateBarcode();

			mockPolarisFixture.mockGetItem(localItemId,
				ItemRecordFull.builder()
					.itemRecordID(localItemId)
					.barcode(barcode)
					.itemStatusDescription(checkedOutCirculationStatus())
					// Must have some bib info because logic for renewal checks
					// does not tolerate this part of the response not being present
					.bibInfo(BibInfo.builder()
						.bibliographicRecordID(generateNumericLocalId())
						.canItemBeRenewed(false)
						.build())
					.build());

			mockPolarisFixture.mockGetItemStatuses(List.of(checkedOutStatus()));

			// Act
			final var localItem = getItem(localItemId);

			// Assert
			assertThat(localItem, allOf(
				notNullValue(),
				HostLmsItemMatchers.hasLocalId(localItemId),
				HostLmsItemMatchers.hasStatus("LOANED"),
				HostLmsItemMatchers.hasBarcode(barcode),
				HostLmsItemMatchers.hasRenewalCount(0)
			));
		}

		@Test
		void shouldFailToGetAnItemWhenUnexpectedResponseReceived() {
			// Arrange
			final var localItemId = generateNumericLocalId();

			mockPolarisFixture.mockGetItemServerErrorResponse(localItemId);

			// Act
			final var client = hostLmsFixture.createClient(CATALOGUING_HOST_LMS_CODE);

			final var hostLmsItem = HostLmsItem.builder()
				.localId(convertIntegerToString(localItemId))
				.build();

			final var problem = assertThrows(ThrowableProblem.class,
				() -> singleValueFrom(client.getItem(hostLmsItem)));

			// Assert
			assertThat(problem, allOf(
				hasMessageForHostLms(CATALOGUING_HOST_LMS_CODE),
				hasResponseStatusCode(500),
				hasTextResponseBody("Something went wrong")
			));
		}

		@Test
		void shouldBeAbleToDeleteAnExistingItem() {
			// Arrange
			final var localItemId = generateNumericLocalId();
			final var workflowRequestId = randomUUID().toString();

			mockPolarisFixture.mockStartWorkflow(confirmItemDeleteWorkflowPrompt(workflowRequestId));
			mockPolarisFixture.mockContinueWorkflow(workflowRequestId,
				lastCopyOptionsWorkflowPrompt(workflowRequestId));
			mockPolarisFixture.mockContinueWorkflow(workflowRequestId, defaultWorkflowResponse());

			// Act
			final var response = deleteItem(localItemId);

			// Assert
			assertThat(response, is("OK"));
		}

		// The second run of the in-transit step: see RepeatableStepsArchitectureTests
		@Test
		void shouldNotCheckInAgainAnItemAlreadyInTransit() {
			// Arrange
			final var localItemId = generateNumericLocalId();
			final var barcode = generateBarcode();

			mockPolarisFixture.mockGetItem(localItemId, ItemRecordFull.builder()
				.itemRecordID(localItemId)
				.barcode(barcode)
				.itemStatusDescription("In-Transit")
				.bibInfo(BibInfo.builder().bibliographicRecordID(generateNumericLocalId()).build())
				.build());
			mockPolarisFixture.mockGetItemStatuses(List.of(PolarisLmsClient.PolarisItemStatus.builder()
				.bannerText("In-Transit")
				.description("In-Transit")
				.itemStatusID(6)
				.name("In-Transit")
				.build()));

			// Act
			final var client = hostLmsFixture.createClient(CATALOGUING_HOST_LMS_CODE);

			final var response = singleValueFrom(client.updateItemStatus(
				HostLmsItem.builder().localId(String.valueOf(localItemId)).build(), CanonicalItemState.TRANSIT));

			// Assert
			assertThat(response, is("OK"));
			// The request log is shared by this class's tests, so only a check-in of this copy counts
			mockPolarisFixture.verifyWorkflowBodyNeverContains(barcode);
		}

		@Test
		void shouldBeAbleToUpdateStatusOfAnExistingItem() {
			// Arrange
			final var localItemId = generateNumericLocalId();

			mockGetItem(localItemId, generateBarcode(), generateNumericLocalId());
			mockItemWorkflow(generateNumericLocalId());
			mockPolarisFixture.mockGetItemStatuses(List.of(availableStatus()));

			// Act
			final var response = updateItemStatus(localItemId);

			// Assert
			assertThat(response, is("OK"));
		}

		@Test
		void shouldPreventRenewalByTakingTheRenewalLimitToZero() {
			// Arrange
			final var localItemId = generateNumericLocalId();
			final var checkedOutStatusId = 2;
			final var assignedBranchId = 92;

			// The item is fetched before the update, and read back afterwards to confirm the new limit
			mockPolarisFixture.mockGetItemOnce(localItemId,
				itemWithRenewalLimit(localItemId, checkedOutStatusId, assignedBranchId, 2));

			mockPolarisFixture.mockGetItemOnce(localItemId,
				itemWithRenewalLimit(localItemId, checkedOutStatusId, assignedBranchId, 0));

			mockItemWorkflow(localItemId);

			mockPolarisFixture.mockPlaceItemBlockingNote(assignedBranchId, localItemId);

			// Act
			preventRenewal(localItemId);

			// Assert
			mockPolarisFixture.verifyWorkflowBodyContains("\"RenewalLimit\":0");

			// The status has to go back unchanged, otherwise the update moves the item
			mockPolarisFixture.verifyWorkflowBodyContains("\"OriginalItemStatusID\":%d".formatted(checkedOutStatusId));

			mockPolarisFixture.verifyItemBlockingNoteContains(assignedBranchId, localItemId,
				"The renewal limit has been set to 0");
		}

		@Test
		void shouldTellStaffNotToRenewWhenPolarisReportsSuccessWithoutChangingTheRenewalLimit() {
			// Arrange
			final var localItemId = generateNumericLocalId();
			final var checkedOutStatusId = 2;
			final var assignedBranchId = 92;

			// Polaris has been seen to accept an item update and leave the renewal limit alone
			mockPolarisFixture.mockGetItem(localItemId,
				itemWithRenewalLimit(localItemId, checkedOutStatusId, assignedBranchId, 2));

			mockItemWorkflow(localItemId);

			mockPolarisFixture.mockPlaceItemBlockingNote(assignedBranchId, localItemId);

			// Act
			final var exception = assertThrows(PolarisWorkflowException.class,
				() -> preventRenewal(localItemId));

			// Assert
			assertThat(exception, messageContains(
				"Renewal limit for item %d in %s is still 2 after being set to 0"
					.formatted(localItemId, CATALOGUING_HOST_LMS_CODE)));

			mockPolarisFixture.verifyItemBlockingNoteContains(assignedBranchId, localItemId,
				"The renewal limit has not been set to 0 because of a failure");
		}

		@Test
		void shouldBeAbleToUpdatePatronRequest() {
			// Arrange
			final var localItemId = generateNumericLocalId();
			final var localItemBarcode = generateBarcode();

			mockGetItem(localItemId, localItemBarcode, generateNumericLocalId());
			mockItemWorkflow(generateNumericLocalId());

			final var localHoldId = generateNumericLocalId();
			final var localHoldStatus = "Pending";

			mockPolarisFixture.mockGetHold(localHoldId,
				libraryHold(localItemId, localItemBarcode, localHoldStatus));

			final var localRequest = LocalRequest.builder()
				.localId(convertIntegerToString(localHoldId))
				.requestedItemId(convertIntegerToString(localItemId))
				.requestedItemBarcode(localItemBarcode)
				.supplyingHostLmsCode("supplyingHostLmsCode")
				.supplyingAgencyCode("supplyingAgencyCode")
				.canonicalItemType("canonicalItemType")
				.requestedItemId(convertIntegerToString(localItemId))
				.build();

			defineItemTypeMapping("canonicalItemType");

			// Act
			final var updatedLocalRequest = updateHoldRequest(localRequest);

			// Assert
			assertThat(updatedLocalRequest, allOf(
				notNullValue(),
				hasLocalId(localHoldId),
				hasRequestedItemId(localItemId),
				hasLocalStatus("CONFIRMED"),
				hasRawLocalStatus(localHoldStatus)
			));
		}

		private String deleteItem(Integer localItemId) {
			final var client = hostLmsFixture.createClient(CATALOGUING_HOST_LMS_CODE);

			final var deleteItemCommand = DeleteCommand.builder()
				.itemId(convertIntegerToString(localItemId))
				.build();

			return singleValueFrom(client.deleteItem(deleteItemCommand));
		}

		private static ItemRecordFull itemWithRenewalLimit(Integer itemId, Integer itemStatusId,
			Integer assignedBranchId, Integer renewalLimit) {

			return ItemRecordFull.builder()
				.itemRecordID(itemId)
				.itemStatusID(itemStatusId)
				.assignedBranchID(assignedBranchId)
				.bibInfo(BibInfo.builder()
					.renewalLimit(renewalLimit)
					.build())
				.build();
		}

		private void preventRenewal(Integer localItemId) {
			final var client = hostLmsFixture.createClient(CATALOGUING_HOST_LMS_CODE);

			singleValueFrom(client.preventRenewalOnLoan(PreventRenewalCommand.builder()
				.itemId(convertIntegerToString(localItemId))
				.build()));
		}

		private String updateItemStatus(Integer localItemId) {
			final var client = hostLmsFixture.createClient(CATALOGUING_HOST_LMS_CODE);

			final var item = HostLmsItem.builder()
				.localId(convertIntegerToString(localItemId))
				.build();

			return singleValueFrom(client.updateItemStatus(item, AVAILABLE));
		}

		private LocalRequest updateHoldRequest(LocalRequest localRequest) {
			final var client = hostLmsFixture.createClient(CATALOGUING_HOST_LMS_CODE);

			return singleValueFrom(client.updateHoldRequest(localRequest));
		}

		private void defineItemTypeMapping(String canonicalItemType) {
			referenceValueMappingFixture.defineMapping("DCB", "ItemType",
				canonicalItemType, CATALOGUING_HOST_LMS_CODE, "ItemType", "007");
		}

		private void defineItemTypeRangeMapping() {
			referenceValueMappingFixture.defineLocalToCanonicalItemTypeRangeMapping(
				CIRCULATING_HOST_LMS_CODE, 3, 3, "loanable-item");
		}

		private List<Item> getItems(Integer bibId, String hostLmsCode) {
			final var client = hostLmsFixture.createClient(hostLmsCode);

			return singleValueFrom(client.getItems(BibRecord.builder()
				.sourceRecordId(convertIntegerToString(bibId))
				.build()));
		}

		private HostLmsItem getItem(Integer localItemId) {
			final var client = hostLmsFixture.createClient(CATALOGUING_HOST_LMS_CODE);

			final var hostLmsItem = HostLmsItem.builder()
				.localId(convertIntegerToString(localItemId))
				.build();

			return singleValueFrom(client.getItem(hostLmsItem));
		}

		private HostLmsRequest getRequest(Integer localHoldId) {
			final var client = hostLmsFixture.createClient(CATALOGUING_HOST_LMS_CODE);

			final var hostLmsRequest = HostLmsRequest.builder()
				.localId(convertIntegerToString(localHoldId))
				.build();

			return singleValueFrom(client.getRequest(hostLmsRequest));
		}

		private static String barcodeAsSerialisedList(String barcode) {
			// Multiple barcodes may be formatted as a serialised list in a string
			return "[%s]".formatted(barcode);
		}

		private static String formatDueDate(Instant dueDate) {
			final var monthFirstFormatter = DateTimeFormatter.ofPattern(
				"MMM d yyyy h:ma", ENGLISH)
				.withZone(ZoneId.of("UTC"));

			return monthFirstFormatter.format(dueDate);
		}

		private static Instant generateDueDate(int daysInFuture) {
			return LocalDate.now(ZoneId.of("UTC"))
				.atStartOfDay()
				.plusDays(daysInFuture)
				// One minute before midnight
				.minusMinutes(1)
				.toInstant(UTC);
		}

		private void mockGetItem(Integer itemId, String itemBarcode, Integer bibId) {
			mockPolarisFixture.mockGetItem(itemId,
				ItemRecordFull.builder()
					.itemRecordID(itemId)
					.barcode(itemBarcode)
					.bibInfo(BibInfo.builder()
						.bibliographicRecordID(bibId)
						.build())
					.build());
		}

		private void mockGetBibId(Integer bibId) {
			mockPolarisFixture.mockGetBib(bibId,
				BibliographicRecord.builder()
					.bibliographicRecordID(bibId)
					.build());
		}

		private void mockItemWorkflow(Integer itemRecordId) {
			final var workflowRequestId = randomUUID().toString();

			mockPolarisFixture.mockStartWorkflow(noDisplayInPacWorkflowPrompt(workflowRequestId));
			mockPolarisFixture.mockContinueWorkflow(workflowRequestId,
				WorkflowResponse.builder()
					.answerExtension(AnswerExtension.builder()
						.answerData(AnswerData.builder()
							.itemRecord(ItemRecord.builder()
								.itemRecordID(itemRecordId)
								.build())
							.build())
						.build())
					.build());
		}

		private static WorkflowResponse noDisplayInPacWorkflowPrompt(String workflowRequestId) {
			return WorkflowResponse.builder()
				.workflowRequestGuid(workflowRequestId)
				.workflowStatus(InputRequired)
				.prompt(Prompt.builder()
					.WorkflowPromptID(NoDisplayInPAC)
					.title("Update item record")
					.message(
						"This item will not display in PAC. Do you want to continue saving?")
					.build())
				.informationMessages(emptyList())
				.build();
		}

		private static WorkflowResponse confirmDeleteBibWorkflowPrompt(String workflowRequestId) {
			return WorkflowResponse.builder()
				.workflowRequestGuid(workflowRequestId)
				.workflowStatus(InputRequired)
				.prompt(Prompt.builder()
					.WorkflowPromptID(ConfirmBibRecordDelete)
					.title("Delete bibliographic record")
					.message(
						"The bibliographic record will be marked for deletion. Do you want to continue?")
					.build())
				.build();
		}

		private static WorkflowResponse confirmItemDeleteWorkflowPrompt(
			String workflowRequestId) {
			return WorkflowResponse.builder()
				.workflowRequestGuid(workflowRequestId)
				.workflowStatus(InputRequired)
				.prompt(Prompt.builder()
					.WorkflowPromptID(ConfirmItemRecordDelete)
					.title("Delete item record")
					.message(
						"The item record will be marked for deletion.  Do you want to continue?")
					.build())
				.build();
		}

		private static WorkflowResponse lastCopyOptionsWorkflowPrompt(String workflowRequestId) {
			return WorkflowResponse.builder()
				.workflowRequestGuid(workflowRequestId)
				.workflowStatus(InputRequired)
				.prompt(Prompt.builder()
					.WorkflowPromptID(LastCopyOrRecordOptions)
					.title("Last copy options")
					.message("The following record options are available:")
					.build())
				.build();
		}

		private static WorkflowResponse defaultWorkflowResponse() {
			return WorkflowResponse.builder().build();
		}

		private static WorkflowResponse holdPlacedSuccessfully() {
			return WorkflowResponse.builder()
				.workflowRequestGuid(randomUUID().toString())
				.workflowStatus(1)
				.informationMessages(List.of(
					InformationMessage.builder()
						.type(1)
						.title("")
						.message("The hold request has been created.")
						.build()))
				.build();
		}

		private static MaterialType bookMaterialType() {
			return MaterialType.builder()
				.materialTypeID(3)
				.description("Book")
				.build();
		}

		private static String checkedOutCirculationStatus() {
			return "Checked Out";
		}

		private static PolarisLmsClient.PolarisItemStatus checkedOutStatus() {
			return PolarisLmsClient.PolarisItemStatus.builder()
				.bannerText(checkedOutCirculationStatus())
				.description(checkedOutCirculationStatus())
				.itemStatusID(2)
				.name("Out")
				.build();
		}

		private static PolarisLmsClient.PolarisItemStatus availableStatus() {
			return PolarisLmsClient.PolarisItemStatus.builder()
				.bannerText("Available")
				.description("Available")
				.itemStatusID(1)
				.name("In")
				.build();
		}

		private static LibraryHold libraryHold(Integer localItemId,
			String localItemBarcode, String status) {

			return LibraryHold.builder()
				.sysHoldStatus(status)
				.itemRecordID(localItemId)
				.itemBarcode(localItemBarcode)
				.build();
		}

		private static String inProcessingHoldStatus() {
			return "In Processing";
		}

		private static ApplicationServicesClient.WorkflowRequest placeRequestWorkflowRequest(
			RequestExtensionData extensionData) {

			return ApplicationServicesClient.WorkflowRequest.builder()
				.workflowRequestType(5)
				.txnBranchID(73)
				.txnUserID(1)
				.txnWorkstationID(1)
				// Cannot match on expiration date and notes because it is generated internally
				.requestExtension(ApplicationServicesClient.RequestExtension.builder()
					.workflowRequestExtensionType(9)
					.data(extensionData)
					.build())
				.build();
		}

		@Test
		void shouldRefuseEveryBorrowingStepWhenTheStoredConfigSetsTheIllFlow() {
			final var client = hostLmsFixture.createClient(ILL_FLOW_HOST_LMS_CODE);

			final var bib = assertThrows(PolarisConfigurationException.class,
				() -> singleValueFrom(client.createBib(Bib.builder().title("Title").build())));
			final var item = assertThrows(PolarisConfigurationException.class,
				() -> singleValueFrom(client.createItem(CreateItemCommand.builder().build())));
			final var hold = assertThrows(PolarisConfigurationException.class,
				() -> singleValueFrom(client.placeHoldRequestAtBorrowingAgency(
					PlaceHoldRequestParameters.builder().localPatronId("1").build())));

			for (final var refusal : List.of(bib, item, hold)) {
				assertThat(refusal.getMessage(), containsString(
					"Host LMS polaris-ill-flow sets borrower-lending-flow ILL, which DCB does not support"));
			}
		}
	}

	/**
	 * The provider here is synthetic and shaped by the OAI-PMH spec, not captured from Polaris. Each
	 * test uses its own host name because expectations outlive a single test.
	 */
	@Nested
	class PolarisOaiSweepTests {
		@Inject
		private HostLmsFixture hostLmsFixture;
		@Inject
		private BibRecordFixture bibRecordFixture;
		@Inject
		private SourceRecordRepository sourceRecordRepository;
		@Inject
		private HostLmsRepository hostLmsRepository;
		@Inject
		private BibRepository bibRepository;
		@Inject
		private HostLmsService hostLmsService;

		private SourceRecordService sourceRecordService;
		@Inject
		private AlarmsService alarmsService;

		@BeforeEach
		void beforeEach() {
			// Built by hand: its package is @Requires(notEnv = TEST), so the context never provides it.
			// The sweep uses neither the job runner, the concurrency groups nor the lock.
			sourceRecordService = serviceAllowingAShareOf(new SourceImportProperties().getVanishedMaxShare());

			cleanUp();
		}

		private SourceRecordService serviceAllowingAShareOf(double vanishedMaxShare) {
			final var properties = new SourceImportProperties();
			properties.setVanishedMaxShare(vanishedMaxShare);

			return new SourceRecordService(hostLmsService, sourceRecordRepository,
				null, null, null, bibRepository, properties, alarmsService);
		}

		@AfterEach
		void afterEach() {
			cleanUp();
		}

		@Test
		void shouldFetchOnlyTheRecordsDcbIsMissing(MockServerClient mockServerClient) {
			// Arrange
			final var host = "polaris-missing";
			mockTwoPagesOfIdentifiers(mockServerClient, host);
			mockGetRecord(mockServerClient, host, "oai:polaris.example.org:polaris:bibliographic/2");
			mockGetRecord(mockServerClient, host, "oai:polaris.example.org:polaris:bibliographic/4");

			final var source = harvestingPolaris(host);

			// Act - one bib held from each harvest, so both remote id shapes count as held
			final var recovered = manyValuesFrom(source.findMissingRecords(Flux.just("oai:polaris.example.org:polaris:bibliographic/1", "3")));

			// Assert
			assertThat(recovered.stream().map(SourceRecord::getRemoteId).toList(),
				containsInAnyOrder("oai:polaris.example.org:polaris:bibliographic/2", "oai:polaris.example.org:polaris:bibliographic/4"));

			mockServerClient.verify(request().withHeader("host", host)
				.withQueryStringParameter("verb", "GetRecord"), VerificationTimes.exactly(2));
		}

		@Test
		void shouldFindHeldBibsTheProviderNoLongerListsAsLive(MockServerClient mockServerClient) {
			// Arrange
			final var host = "polaris-vanished";
			mockTwoPagesOfIdentifiers(mockServerClient, host);

			final var source = harvestingPolaris(host);

			// Act - 5 is listed as deleted, 6 is not listed at all
			final var found = singleValueFrom(source.findVanishedRecords(
				Flux.just("1", "2", "5", "6"),
				Flux.just("oai:polaris.example.org:polaris:bibliographic/1", "oai:polaris.example.org:polaris:bibliographic/5", "5", "oai:polaris.example.org:polaris:bibliographic/6")));

			// Assert
			assertThat(found.held(), is(4L));
			assertThat(found.vanished(), is(2L));
			assertThat(found.sample(), containsInAnyOrder("5", "6"));

			final var deletions = manyValuesFrom(found.deletions());

			assertThat(deletions.stream().map(SourceRecord::getRemoteId).toList(),
				containsInAnyOrder("oai:polaris.example.org:polaris:bibliographic/5", "5", "oai:polaris.example.org:polaris:bibliographic/6"));
		}

		@Test
		void shouldDeleteTheSameBibThePapiHarvestCreated(MockServerClient mockServerClient) {
			// Arrange
			final var host = "polaris-deletion-keys";
			mockTwoPagesOfIdentifiers(mockServerClient, host);

			final var source = harvestingPolaris(host);
			final var papi = (PolarisLmsClient) hostLmsFixture.createClient(host);

			final var found = singleValueFrom(source.findVanishedRecords(
				Flux.just("6"), Flux.just("6", "oai:polaris.example.org:polaris:bibliographic/6")));

			// Act
			final List<IngestRecord> converted = manyValuesFrom(found.deletions()
				.concatMap(source::convertSourceToIngestRecord));

			// Assert
			final var papiBib = papi.initIngestRecordBuilder(PolarisLmsClient.BibsPagedRow.builder()
				.BibliographicRecordID(6)
				.IsDisplayInPAC(true)
				.build()).build();

			// Both stored rows of bib 6, the PAPI one and the OAI one
			assertThat(converted, hasSize(2));
			assertThat(converted.stream().map(IngestRecord::getDeleted).toList(), everyItem(is(true)));
			assertThat(converted.stream().map(IngestRecord::getUuid).toList(), everyItem(is(papiBib.getUuid())));
		}

		@Test
		void shouldFailRatherThanTrustAnIncompleteWalk(MockServerClient mockServerClient) {
			// Arrange
			final var host = "polaris-incomplete";
			mockIdentifiersPage(mockServerClient, host, null, "page-2", "1", "2");

			mockServerClient
				.when(request().withHeader("host", host)
					.withQueryStringParameter("verb", "ListIdentifiers")
					.withQueryStringParameter("resumptionToken", "page-2"))
				.respond(response().withStatusCode(500));

			final var source = harvestingPolaris(host);

			// Act
			final var error = assertThrows(HttpClientResponseException.class,
				() -> singleValueFrom(source.findVanishedRecords(
					Flux.just("1", "2", "3"), Flux.just("oai:polaris.example.org:polaris:bibliographic/3"))));

			// Assert - the first page was read, so it is the second page's failure that stops the sweep
			assertThat(error.getStatus().getCode(), is(500));

			mockServerClient.verify(request().withHeader("host", host)
				.withQueryStringParameter("resumptionToken", "page-2"), VerificationTimes.once());
		}

		@Test
		void shouldOnlyReportWhenNotAskedToApply(MockServerClient mockServerClient) {
			// Arrange
			final var host = "polaris-report-only";
			final var hostLms = tenHeldBibsOfWhichOneHasVanished(mockServerClient, host);

			// Act
			singleValueFrom(sourceRecordService.sweepVanished(harvestingSource(host), hostLms.getId(), false));

			// Assert
			final var report = sourceRecordService.getReconcileStatus();

			assertThat(report.get("held"), is(10L));
			assertThat(report.get("vanished"), is(1L));
			assertThat(report.get("sample"), is(List.of("10")));
			assertThat(report, not(hasKey("deletionsQueued")));

			assertThat(storedRecord(hostLms, "oai:polaris.example.org:polaris:bibliographic/10").getProcessingState(), is(ProcessingStatus.SUCCESS));
		}

		@Test
		void shouldReplaceVanishedRecordsWithDeletionsWhenAskedToApply(MockServerClient mockServerClient) {
			// Arrange
			final var host = "polaris-apply";
			final var hostLms = tenHeldBibsOfWhichOneHasVanished(mockServerClient, host);

			// Act
			singleValueFrom(sourceRecordService.sweepVanished(harvestingSource(host), hostLms.getId(), true));

			// Assert
			assertThat(sourceRecordService.getReconcileStatus().get("deletionsQueued"), is(1L));

			final var replaced = storedRecord(hostLms, "oai:polaris.example.org:polaris:bibliographic/10");

			assertThat(replaced.getProcessingState(), is(ProcessingStatus.PROCESSING_REQUIRED));
			assertThat(replaced.getSourceRecordData().get("header").get("status").getStringValue(), is("deleted"));

			assertThat(storedRecord(hostLms, "oai:polaris.example.org:polaris:bibliographic/9").getProcessingState(), is(ProcessingStatus.SUCCESS));
		}

		@Test
		void shouldRefuseToDeleteMoreThanASmallShareOfAHost(MockServerClient mockServerClient) {
			// Arrange
			final var host = "polaris-refused";
			final var hostLms = heldBibs(host, 10);
			mockIdentifiersPage(mockServerClient, host, null, null, "1", "2", "3", "4", "5");

			// Act
			singleValueFrom(sourceRecordService.sweepVanished(harvestingSource(host), hostLms.getId(), true));

			// Assert
			final var report = sourceRecordService.getReconcileStatus();

			assertThat(report.get("vanished"), is(5L));
			assertThat(report, hasKey("refused"));
			assertThat(report, not(hasKey("deletionsQueued")));

			assertThat(storedRecord(hostLms, "oai:polaris.example.org:polaris:bibliographic/10").getProcessingState(), is(ProcessingStatus.SUCCESS));
		}

		@Test
		void shouldDeleteALargerShareWhenConfiguredToAllowIt(MockServerClient mockServerClient) {
			// Arrange - the same half of the host that the default limit refuses
			final var host = "polaris-raised-limit";
			final var hostLms = heldBibs(host, 10);
			mockIdentifiersPage(mockServerClient, host, null, null, "1", "2", "3", "4", "5");

			final var service = serviceAllowingAShareOf(0.5);

			// Act
			singleValueFrom(service.sweepVanished(harvestingSource(host), hostLms.getId(), true));

			// Assert
			final var report = service.getReconcileStatus();

			assertThat(report, not(hasKey("refused")));
			assertThat(report.get("deletionsQueued"), is(5L));

			assertThat(storedRecord(hostLms, "oai:polaris.example.org:polaris:bibliographic/10").getProcessingState(),
				is(ProcessingStatus.PROCESSING_REQUIRED));
		}

		private DataHostLms tenHeldBibsOfWhichOneHasVanished(MockServerClient mockServerClient, String host) {
			final var hostLms = heldBibs(host, 10);
			mockIdentifiersPage(mockServerClient, host, null, null, "1", "2", "3", "4", "5", "6", "7", "8", "9");
			return hostLms;
		}

		private DataHostLms heldBibs(String host, int count) {
			final var hostLms = hostLmsFixture.createHarvestingPolarisHostLms(host, "https://" + host);

			for (int bibId = 1; bibId <= count; bibId++) {
				bibRecordFixture.createBibRecord(UUID.randomUUID(), hostLms.getId(), String.valueOf(bibId), null);

				singleValueFrom(sourceRecordRepository.save(SourceRecord.builder()
					.hostLmsId(hostLms.getId())
					.remoteId("oai:polaris.example.org:polaris:bibliographic/" + bibId)
					.lastFetched(Instant.now())
					.processingState(ProcessingStatus.SUCCESS)
					.sourceRecordData(JsonNode.createObjectNode(Map.of("header", JsonNode.createObjectNode(
						Map.of("identifier", JsonNode.createStringNode("oai:polaris.example.org:polaris:bibliographic/" + bibId))))))
					.build()));
			}

			return hostLms;
		}

		private SourceRecord storedRecord(DataHostLms hostLms, String remoteId) {
			return singleValueFrom(sourceRecordRepository.getById(SourceRecord.builder()
				.hostLmsId(hostLms.getId())
				.remoteId(remoteId)
				.lastFetched(Instant.now())
				.build()
				.getId()));
		}

		private PolarisOaiPmhIngestSource harvestingPolaris(String host) {
			hostLmsFixture.createHarvestingPolarisHostLms(host, "https://" + host);
			return harvestingSource(host);
		}

		private PolarisOaiPmhIngestSource harvestingSource(String host) {
			return (PolarisOaiPmhIngestSource) hostLmsFixture.getIngestSource(host);
		}

		private void mockTwoPagesOfIdentifiers(MockServerClient mockServerClient, String host) {
			mockIdentifiersPage(mockServerClient, host, null, "page-2", "1", "2", "3");
			mockIdentifiersPage(mockServerClient, host, "page-2", null, "4", "deleted:5");
		}

		// An id written "deleted:5" is listed with status="deleted"
		private void mockIdentifiersPage(MockServerClient mockServerClient, String host,
			String requestedWith, String nextToken, String... ids) {

			final var headers = Arrays.stream(ids)
				.map(id -> id.startsWith("deleted:")
					? "<header status=\"deleted\"><identifier>oai:polaris.example.org:polaris:bibliographic/%s</identifier><datestamp>2026-09-01T00:00:00Z</datestamp></header>"
						.formatted(id.substring("deleted:".length()))
					: "<header><identifier>oai:polaris.example.org:polaris:bibliographic/%s</identifier><datestamp>2026-09-01T00:00:00Z</datestamp></header>"
						.formatted(id))
				.collect(Collectors.joining());

			final var token = nextToken == null
				? "<resumptionToken completeListSize=\"5\" cursor=\"3\"/>"
				: "<resumptionToken completeListSize=\"5\" cursor=\"0\">%s</resumptionToken>".formatted(nextToken);

			final var request = request().withMethod("GET")
				.withPath("/polaris.oaipmh.dataprovider/polaris/bibliographic")
				.withHeader("host", host)
				.withQueryStringParameter("verb", "ListIdentifiers");

			mockServerClient
				.when(requestedWith == null
					? request.withQueryStringParameter("metadataPrefix", "marc21")
					: request.withQueryStringParameter("resumptionToken", requestedWith))
				.respond(response().withStatusCode(200).withBody(
					oaiResponse("ListIdentifiers", "<ListIdentifiers>%s%s</ListIdentifiers>".formatted(headers, token)), TEXT_XML));
		}

		private void mockGetRecord(MockServerClient mockServerClient, String host, String identifier) {
			mockServerClient
				.when(request().withMethod("GET")
					.withPath("/polaris.oaipmh.dataprovider/polaris/bibliographic")
					.withHeader("host", host)
					.withQueryStringParameter("verb", "GetRecord")
					.withQueryStringParameter("identifier", identifier)
					.withQueryStringParameter("metadataPrefix", "marc21"))
				.respond(response().withStatusCode(200).withBody(oaiResponse("GetRecord", """
					<GetRecord><record><header><identifier>%s</identifier><datestamp>2026-09-01T00:00:00Z</datestamp></header>
					<metadata><record xmlns="http://www.loc.gov/MARC21/slim">
					<leader>00242nam a22000857a 4500</leader>
					<datafield tag="245" ind1=" " ind2=" "><subfield code="a">Recovered title</subfield></datafield>
					</record></metadata></record></GetRecord>""".formatted(identifier)), TEXT_XML));
		}

		private static String oaiResponse(String verb, String body) {
			return """
				<?xml version="1.0" encoding="UTF-8"?>
				<OAI-PMH xmlns="http://www.openarchives.org/OAI/2.0/">
				<responseDate>2026-10-01T00:00:00Z</responseDate>
				<request verb="%s" metadataPrefix="marc21">https://polaris.example.org/polaris.oaipmh.dataprovider/polaris/bibliographic</request>
				%s
				</OAI-PMH>""".formatted(verb, body);
		}

		private void cleanUp() {
			bibRecordFixture.deleteAll();
			manyValuesFrom(Flux.from(hostLmsRepository.queryAll())
				.concatMap(hostLms -> sourceRecordRepository.deleteAllByHostLmsId(hostLms.getId())));
			hostLmsFixture.deleteAll();
		}
	}

	/** Both credentials DCB reaches Polaris with are checked, and PAPI's release is reported. */
	@TestInstance(PER_CLASS)
	@Nested
	class PolarisPingTests {
		private static final String HOST = "polaris-ping-tests.com";
		private static final String HOST_LMS_CODE = "polaris-ping";

		@Inject
		private TestResourceLoaderProvider testResourceLoaderProvider;

		@Inject
		private HostLmsFixture hostLmsFixture;

		private MockPolarisFixture mockPolarisFixture;
		private MockServerClient mockServerClient;

		@BeforeAll
		void beforeAll(MockServerClient mockServerClient) {
			this.mockServerClient = mockServerClient;

			mockPolarisFixture = new MockPolarisFixture(HOST, mockServerClient, testResourceLoaderProvider);
		}

		@BeforeEach
		void beforeEach() {
			mockServerClient.reset();
			hostLmsFixture.deleteAll();

			hostLmsFixture.createPolarisHostLms(HOST_LMS_CODE, "staff-user", "staff-password",
				"https://" + HOST, "TEST", "access-id", "access-key", null, 73,
				Map.of("token-cache-ttl-seconds", "0"));

			mockPolarisFixture.mockAppServicesStaffAuthentication();
			mockPolarisFixture.mockGetHoldRequestDefaults(5);
			mockPolarisFixture.mockPapiApiKeyAccepted();
			mockPolarisFixture.mockPapiApiVersion("7.6.1234");
		}

		@Test
		void shouldReportThePapiReleaseWhenBothCredentialsAreAccepted() {
			final var response = ping();

			assertThat(response.getStatus(), is(PingResponse.OK));
			assertThat(response.getVersionInfo(), is("POLARIS PAPI 7.6.1234"));
		}

		@Test
		void shouldFailWhenPolarisRefusesThePapiAccessKey() {
			mockServerClient.reset();
			mockPolarisFixture.mockAppServicesStaffAuthentication();
			mockPolarisFixture.mockGetHoldRequestDefaults(5);
			mockPolarisFixture.mockPapiApiKeyRefused();

			final var response = ping();

			assertThat(response.getStatus(), is(PingResponse.ERROR));
			assertThat(response.getAdditional(), containsString("the PAPI access key"));
		}

		@Test
		void shouldFailWhenPolarisRefusesTheStaffLogin() {
			mockServerClient.reset();
			mockPolarisFixture.mockAppServicesStaffAuthenticationAlwaysUnauthorised();
			mockPolarisFixture.mockPapiApiKeyAccepted();

			final var response = ping();

			assertThat(response.getStatus(), is(PingResponse.ERROR));
			assertThat(response.getAdditional(), containsString("the Application Services staff login"));
			assertThat(response.getAdditional(), containsString("HTTP 401"));
		}

		@Test
		void shouldReportAFailingStaffLoginByItsStatusAndNeverItsBody() {
			mockServerClient.reset();
			mockPolarisFixture.mockAppServicesStaffAuthenticationFailsEchoingHeaders(
				"System.NullReferenceException\r\nHEADERS\r\nAuthorization: Basic c3RhZmYtdXNlcjpzdGFmZi1wYXNzd29yZA==");
			mockPolarisFixture.mockPapiApiKeyAccepted();

			final var response = ping();

			assertThat(response.getStatus(), is(PingResponse.ERROR));
			assertThat(response.getAdditional(), containsString("HTTP 500"));
			assertThat("a Polaris failure is not reported as a refused credential",
				response.getAdditional(), not(containsString("refused")));
			assertThat(response.getAdditional(), not(containsString("Basic")));
		}

		@Test
		void shouldAcceptHoldDefaultsWithNoExpiryPeriod() {
			mockServerClient.reset();
			mockPolarisFixture.mockAppServicesStaffAuthentication();
			mockPolarisFixture.mockGetHoldRequestDefaults(null);
			mockPolarisFixture.mockPapiApiKeyAccepted();
			mockPolarisFixture.mockPapiApiVersion("7.6.1234");

			assertThat(ping().getStatus(), is(PingResponse.OK));
		}

		@Test
		void aLibrarysResponseTimeoutAppliesToItsPolarisOnly() {
			mockServerClient.reset();
			mockPolarisFixture.mockAppServicesStaffAuthentication();
			mockPolarisFixture.mockGetHoldRequestDefaults(5);
			mockPolarisFixture.mockPapiApiKeyAccepted();
			mockPolarisFixture.mockPapiApiVersionAnsweringAfter("7.6.1234", 2000);

			hostLmsFixture.createPolarisHostLms("polaris-ping-impatient", "staff-user", "staff-password",
				"https://" + HOST, "TEST", "access-id", "access-key", null, 73,
				Map.of("token-cache-ttl-seconds", "0", "response-timeout-seconds", 1));

			final var impatient = singleValueFrom(hostLmsFixture.createClient("polaris-ping-impatient").ping());

			assertThat(impatient.getVersionInfo(), is("POLARIS (version unknown)"));
			assertThat("the library without a timeout waits", ping().getVersionInfo(), is("POLARIS PAPI 7.6.1234"));
		}

		private PingResponse ping() {
			return singleValueFrom(hostLmsFixture.createClient(HOST_LMS_CODE).ping());
		}

		@Test
		void shouldLogInAfreshEveryPingRatherThanTrustACachedToken() {
			// Caching on: the fixture disables it, which would make this pass for the wrong reason
			hostLmsFixture.createPolarisHostLms("polaris-ping-cached", "staff-user", "staff-password",
				"https://" + HOST, "TEST", "access-id", "access-key", null, 73,
				Map.of("token-cache-ttl-seconds", "900"));

			singleValueFrom(hostLmsFixture.createClient("polaris-ping-cached").ping());
			singleValueFrom(hostLmsFixture.createClient("polaris-ping-cached").ping());

			mockPolarisFixture.verifyAppServicesStaffAuthentication(VerificationTimes.exactly(2));
		}

		@Test
		void shouldReportHowFarPolarisClockIsFromOurs() {
			mockServerClient.reset();
			mockPolarisFixture.mockAppServicesStaffAuthentication();
			mockPolarisFixture.mockGetHoldRequestDefaultsDated(
				ZonedDateTime.now(ZoneOffset.UTC).minusSeconds(120).format(RFC_1123_DATE_TIME));
			mockPolarisFixture.mockPapiApiKeyAccepted();
			mockPolarisFixture.mockPapiApiVersion("7.6.1234");

			final var facts = ping().getFacts();

			assertThat(facts, hasKey("clockSkewSeconds"));
			assertThat("about two minutes behind", ((Long) facts.get("clockSkewSeconds")) <= -115L, is(true));
		}
	}
}
