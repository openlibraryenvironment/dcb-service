package org.olf.dcb.core.interaction.folio;

import static java.util.Collections.emptyList;
import static java.util.UUID.randomUUID;
import static org.hamcrest.CoreMatchers.allOf;
import static org.hamcrest.CoreMatchers.equalToObject;
import static org.hamcrest.CoreMatchers.not;
import static org.hamcrest.CoreMatchers.notNullValue;
import static org.hamcrest.CoreMatchers.nullValue;
import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.comparesEqualTo;
import static org.hamcrest.Matchers.containsInAnyOrder;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.empty;
import static org.hamcrest.Matchers.equalTo;
import static org.hamcrest.Matchers.hasEntry;
import static org.hamcrest.Matchers.hasProperty;
import static org.hamcrest.Matchers.hasSize;
import static org.hamcrest.Matchers.hasToString;
import static org.hamcrest.Matchers.instanceOf;
import static org.hamcrest.Matchers.is;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockserver.model.HttpResponse.response;
import static org.mockserver.model.JsonBody.json;
import static org.olf.dcb.core.interaction.HostLmsRequest.HOLD_CONFIRMED;
import static org.olf.dcb.core.interaction.HostLmsRequest.HOLD_PLACED;
import static org.olf.dcb.core.interaction.folio.ConsortialFolioClientConstants.ITEM_STATUSES;
import static org.olf.dcb.core.interaction.folio.ConsortialFolioClientConstants.RESULT_OK;
import static org.olf.dcb.core.interaction.folio.ConsortialFolioClientConstants.RESULT_OK_CANCELLED;
import static org.olf.dcb.core.interaction.shared.NumericItemTypeMapper.UNKNOWN_NO_MAPPING_FOUND;
import static org.olf.dcb.core.model.ItemStatusCode.AVAILABLE;
import static org.olf.dcb.core.model.ItemStatusCode.CHECKED_OUT;
import static org.olf.dcb.core.model.ItemStatusCode.UNAVAILABLE;
import static org.olf.dcb.core.model.ItemStatusCode.UNKNOWN;
import static org.olf.dcb.core.model.WorkflowConstants.PICKUP_ANYWHERE_WORKFLOW;
import static org.olf.dcb.test.MockServerCommonResponses.badRequest;
import static org.olf.dcb.test.MockServerCommonResponses.okJson;
import static org.olf.dcb.test.PublisherUtils.singleValueFrom;
import static org.olf.dcb.test.matchers.HostLmsRequestMatchers.hasNoRequestedItemBarcode;
import static org.olf.dcb.test.matchers.HostLmsRequestMatchers.hasNoRequestedItemId;
import static org.olf.dcb.test.matchers.ItemMatchers.hasAgencyCode;
import static org.olf.dcb.test.matchers.ItemMatchers.hasAgencyName;
import static org.olf.dcb.test.matchers.ItemMatchers.hasCallNumber;
import static org.olf.dcb.test.matchers.ItemMatchers.hasCanonicalItemType;
import static org.olf.dcb.test.matchers.ItemMatchers.hasDueDate;
import static org.olf.dcb.test.matchers.ItemMatchers.hasHoldCount;
import static org.olf.dcb.test.matchers.ItemMatchers.hasHostLmsCode;
import static org.olf.dcb.test.matchers.ItemMatchers.hasLocalBibId;
import static org.olf.dcb.test.matchers.ItemMatchers.hasLocalItemType;
import static org.olf.dcb.test.matchers.ItemMatchers.hasLocalItemTypeCode;
import static org.olf.dcb.test.matchers.ItemMatchers.hasLocation;
import static org.olf.dcb.test.matchers.ItemMatchers.hasNoAgency;
import static org.olf.dcb.test.matchers.ItemMatchers.hasNoBarcode;
import static org.olf.dcb.test.matchers.ItemMatchers.hasNoDueDate;
import static org.olf.dcb.test.matchers.ItemMatchers.hasNoHostLmsCode;
import static org.olf.dcb.test.matchers.ItemMatchers.hasNoLocalItemType;
import static org.olf.dcb.test.matchers.ItemMatchers.hasNoLocalItemTypeCode;
import static org.olf.dcb.test.matchers.ItemMatchers.hasNoParsedVolumeStatement;
import static org.olf.dcb.test.matchers.ItemMatchers.hasNoRawVolumeStatement;
import static org.olf.dcb.test.matchers.ItemMatchers.hasParsedVolumeStatement;
import static org.olf.dcb.test.matchers.ItemMatchers.hasRawVolumeStatement;
import static org.olf.dcb.test.matchers.ItemMatchers.hasSourceHostLmsCode;
import static org.olf.dcb.test.matchers.ItemMatchers.isNotDeleted;
import static org.olf.dcb.test.matchers.ItemMatchers.isNotSuppressed;
import static org.olf.dcb.test.matchers.ItemMatchers.isSuppressed;
import static org.olf.dcb.test.matchers.LocalRequestMatchers.hasLocalStatus;
import static org.olf.dcb.test.matchers.LocalRequestMatchers.hasRawLocalStatus;
import static org.olf.dcb.test.matchers.ThrowableMatchers.hasMessage;
import static org.olf.dcb.test.matchers.ThrowableProblemMatchers.hasParameters;
import static org.olf.dcb.test.matchers.interaction.HostLmsItemMatchers.hasBarcode;
import static org.olf.dcb.test.matchers.interaction.HostLmsItemMatchers.hasBibId;
import static org.olf.dcb.test.matchers.interaction.HostLmsItemMatchers.hasLocalId;
import static org.olf.dcb.test.matchers.interaction.HostLmsItemMatchers.hasRawStatus;
import static org.olf.dcb.test.matchers.interaction.HostLmsItemMatchers.hasRenewalCount;
import static org.olf.dcb.test.matchers.interaction.HostLmsItemMatchers.hasStatus;
import static org.olf.dcb.test.matchers.interaction.HttpResponseProblemMatchers.hasJsonResponseBodyProperty;
import static org.olf.dcb.test.matchers.interaction.HttpResponseProblemMatchers.hasMessageForHostLms;
import static org.olf.dcb.test.matchers.interaction.HttpResponseProblemMatchers.hasRequestMethod;
import static org.olf.dcb.test.matchers.interaction.HttpResponseProblemMatchers.hasRequestUrl;
import static org.olf.dcb.test.matchers.interaction.HttpResponseProblemMatchers.hasResponseStatusCode;
import static org.olf.dcb.test.matchers.interaction.HttpResponseProblemMatchers.hasTextResponseBody;
import static org.olf.dcb.test.matchers.interaction.PatronMatchers.hasCanonicalPatronType;
import static org.olf.dcb.test.matchers.interaction.PatronMatchers.hasLocalBarcodes;
import static org.olf.dcb.test.matchers.interaction.PatronMatchers.hasLocalIds;
import static org.olf.dcb.test.matchers.interaction.PatronMatchers.hasLocalNames;
import static org.olf.dcb.test.matchers.interaction.PatronMatchers.hasLocalPatronType;
import static org.olf.dcb.test.matchers.interaction.PatronMatchers.hasNoCanonicalPatronType;
import static org.olf.dcb.test.matchers.interaction.PatronMatchers.hasNoHomeLibraryCode;
import static org.olf.dcb.test.matchers.interaction.PatronMatchers.hasNoLocalBarcodes;
import static org.olf.dcb.test.matchers.interaction.PatronMatchers.hasNoLocalIds;
import static org.olf.dcb.test.matchers.interaction.PatronMatchers.hasNoLocalNames;
import static org.olf.dcb.test.matchers.interaction.PatronMatchers.hasNoLocalPatronType;
import static org.olf.dcb.test.matchers.interaction.PatronMatchers.isActive;
import static org.olf.dcb.test.matchers.interaction.PatronMatchers.isNotBlocked;
import static org.olf.dcb.test.matchers.interaction.ProblemMatchers.hasDetail;
import static org.olf.dcb.test.matchers.interaction.ProblemMatchers.hasTitle;
import static services.k_int.utils.UUIDUtils.dnsUUID;

import io.micronaut.core.annotation.Nullable;
import io.micronaut.http.client.exceptions.HttpClientResponseException;
import jakarta.inject.Inject;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Stream;
import lombok.extern.slf4j.Slf4j;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockserver.client.MockServerClient;
import org.mockserver.model.MediaType;
import org.olf.dcb.core.interaction.CannotPlaceRequestProblem;
import org.olf.dcb.core.interaction.DeleteCommand;
import org.olf.dcb.core.interaction.FailedToGetItemsException;
import org.olf.dcb.core.interaction.HostLmsClient;
import org.olf.dcb.core.interaction.HostLmsClient.CanonicalItemState;
import org.olf.dcb.core.interaction.HostLmsItem;
import org.olf.dcb.core.interaction.HostLmsRenewal;
import org.olf.dcb.core.interaction.HostLmsRequest;
import org.olf.dcb.core.interaction.LocalRequest;
import org.olf.dcb.core.interaction.MultipleVirtualPatronsFound;
import org.olf.dcb.core.interaction.PingResponse;
import org.olf.dcb.core.interaction.PlaceHoldRequestParameters;
import org.olf.dcb.core.interaction.SupplierRefusedRequestProblem;
import org.olf.dcb.core.interaction.UnexpectedHttpResponseProblem;
import org.olf.dcb.core.interaction.VirtualPatronNotFound;
import org.olf.dcb.core.interaction.folio.ConsortialFolioHostLmsClient.ValidationError;
import org.olf.dcb.core.interaction.shared.MissingParameterException;
import org.olf.dcb.core.interaction.shared.NoItemTypeMappingFoundException;
import org.olf.dcb.core.interaction.shared.NoPatronTypeMappingFoundException;
import org.olf.dcb.core.model.BibRecord;
import org.olf.dcb.core.model.DataAgency;
import org.olf.dcb.core.model.Item;
import org.olf.dcb.core.model.Library;
import org.olf.dcb.core.model.Location;
import org.olf.dcb.core.model.Patron;
import org.olf.dcb.core.model.PatronIdentity;
import org.olf.dcb.test.AgencyFixture;
import org.olf.dcb.test.HostLmsFixture;
import org.olf.dcb.test.ReferenceValueMappingFixture;
import org.olf.dcb.test.TestResourceLoaderProvider;
import org.olf.dcb.test.matchers.HostLmsRequestMatchers;
import org.olf.dcb.test.matchers.ItemMatchers;
import org.olf.dcb.test.matchers.LocalRequestMatchers;
import org.olf.dcb.test.matchers.interaction.PatronMatchers;
import org.zalando.problem.ThrowableProblem;
import services.k_int.test.mockserver.MockServerMicronautTest;

/**
 * The consortial FOLIO adapter's calls against MockServer. One class, so one application context.
 */
@Slf4j
@MockServerMicronautTest
class ConsortialFolioHostLmsClientTests {
	@Nested
	class ConsortialFolioHostLmsClientDeleteHoldTests {
		private static final String HOST_LMS_CODE = "folio-delete-hold-tests";

		@Inject
		private HostLmsFixture hostLmsFixture;

		private MockFolioFixture mockFolioFixture;

		@BeforeEach
		void beforeEach(MockServerClient mockServerClient) {
			final var API_KEY = "eyJzIjoic2FsdCIsInQiOiJ0ZW5hbnQiLCJ1IjoidXNlciJ9";

			hostLmsFixture.deleteAll();

			hostLmsFixture.createFolioHostLms(HOST_LMS_CODE, "https://fake-folio",
				API_KEY, "", "");

			mockFolioFixture = new MockFolioFixture(mockServerClient, "fake-folio", API_KEY);
		}

		@Test
		void shouldCancelTransactionWhenItCannotBeClosedBecauseItemIsStillOut() {
			// A request cancelled while the item is out leaves the mod-dcb transaction OPEN. mod-dcb refuses to
			// CLOSE it (the item is not back yet), so deleteHold must fall back to CANCELLING it - otherwise the
			// supplier re-captures the returning item on check-in and ships it out to the borrower again.
			final var transactionId = randomUUID().toString();

			mockFolioFixture.mockGetTransactionStatus(transactionId, "OPEN");
			// deleteHold first attempts CLOSE (mod-dcb rejects it while the item is out), then falls back to
			// CANCEL. Match each PUT by its target status: CLOSE is rejected, CANCEL is accepted. Getting
			// RESULT_OK_CANCELLED back proves the CANCEL PUT was made and accepted after CLOSE failed.
			mockFolioFixture.mockUpdateTransactionStatus(transactionId, "CLOSED", response().withStatusCode(422));
			mockFolioFixture.mockUpdateTransactionStatus(transactionId, "CANCELLED",
				okJson(TransactionStatus.builder().status("CANCELLED").build()));

			final var result = singleValueFrom(hostLmsFixture.createClient(HOST_LMS_CODE)
				.deleteHold(DeleteCommand.builder()
					.requestId(transactionId)
					.patronId(randomUUID().toString())
					.build()));

			assertThat(result, is(RESULT_OK_CANCELLED));
		}

		@Test
		void shouldReportOkWithoutMutatingWhenTransactionAlreadyClosed() {
			final var transactionId = randomUUID().toString();

			mockFolioFixture.mockGetTransactionStatus(transactionId, "CLOSED");

			final var result = singleValueFrom(hostLmsFixture.createClient(HOST_LMS_CODE)
				.deleteHold(DeleteCommand.builder()
					.requestId(transactionId)
					.patronId(randomUUID().toString())
					.build()));

			assertThat(result, is(RESULT_OK));
			mockFolioFixture.verifyNoUpdateTransaction(transactionId);
		}

		@ParameterizedTest
		@ValueSource(strings = {"CANCELLED", "ERROR"})
		void shouldReportOkWithoutMutatingWhenTransactionAlreadyTerminal(String terminalStatus) {
			// deleteHold re-runs during finalisation cleanup after we already cancelled the hold at park time.
			// An already-terminal transaction is a no-op - it must not try (and fail) to CLOSE or CANCEL again.
			final var transactionId = randomUUID().toString();

			mockFolioFixture.mockGetTransactionStatus(transactionId, terminalStatus);

			final var result = singleValueFrom(hostLmsFixture.createClient(HOST_LMS_CODE)
				.deleteHold(DeleteCommand.builder()
					.requestId(transactionId)
					.patronId(randomUUID().toString())
					.build()));

			assertThat(result, is(RESULT_OK));
			mockFolioFixture.verifyNoUpdateTransaction(transactionId);
		}
	}

	@Nested
	class ConsortialFolioHostLmsClientGetItemTests {
		private static final String HOST_LMS_CODE = "folio-get-item-tests";

		@Inject
		private HostLmsFixture hostLmsFixture;

		private MockFolioFixture mockFolioFixture;

		@BeforeEach
		void beforeEach(MockServerClient mockServerClient) {
			final var API_KEY = "eyJzIjoic2FsdCIsInQiOiJ0ZW5hbnQiLCJ1IjoidXNlciJ9";

			hostLmsFixture.deleteAll();

			hostLmsFixture.createFolioHostLms(HOST_LMS_CODE, "https://fake-folio",
				API_KEY, "", "");

			mockFolioFixture = new MockFolioFixture(mockServerClient, "fake-folio", API_KEY);
		}

		@Test
		void shouldDetectItemHasBeenReceivedAtThePickupLocation() {
			// Arrange
			final var localRequestId = randomUUID().toString();
			final var localItemId = randomUUID().toString();

			// When the item is checked in at the pickup library
			mockFolioFixture.mockGetTransactionStatus(localRequestId, "AWAITING_PICKUP");

			// Act
			final var localItem = getItem(localItemId, localRequestId);

			// Assert
			assertThat(localItem, allOf(
				notNullValue(),
				hasLocalId(localItemId),
				hasStatus("HOLDSHELF"),
				hasRawStatus("AWAITING_PICKUP"),
				hasRenewalCount(0)
			));
		}

		@Test
		void shouldDetectItemHasBeenBorrowedByPatron() {
			// Arrange
			final var localRequestId = randomUUID().toString();
			final var localItemId = randomUUID().toString();

			// When the item is checked out by the patron
			mockFolioFixture.mockGetTransactionStatus(localRequestId, "ITEM_CHECKED_OUT");

			// Act
			final var localItem = getItem(localItemId, localRequestId);

			// Assert
			assertThat(localItem, allOf(
				notNullValue(),
				hasLocalId(localItemId),
				hasStatus("LOANED"),
				hasRawStatus("ITEM_CHECKED_OUT"),
				hasRenewalCount(0)
			));
		}

		@Test
		void shouldDetectItemHasBeenRenewedByPatron() {
			// Arrange
			final var localRequestId = randomUUID().toString();
			final var localItemId = randomUUID().toString();

			mockFolioFixture.mockGetTransactionStatus(localRequestId, response()
				.withStatusCode(200)
				.withBody(json(TransactionStatus.builder()
					.status("ITEM_CHECKED_OUT")
					.item(TransactionStatus.Item.builder()
						.renewalInfo(TransactionStatus.RenewalInformation.builder()
							.renewalCount(2)
							.build())
						.build())
					.build())));

			// Act
			final var localItem = getItem(localItemId, localRequestId);

			// Assert
			assertThat(localItem, allOf(
				notNullValue(),
				hasLocalId(localItemId),
				hasStatus("LOANED"),
				hasRawStatus("ITEM_CHECKED_OUT"),
				hasRenewalCount(2)
			));
		}

		@Test
		void shouldDetectItemHasBeenReturnedByPatron() {
			// Arrange
			final var localRequestId = randomUUID().toString();
			final var localItemId = randomUUID().toString();

			// When the item is checked in at the pickup agency
			mockFolioFixture.mockGetTransactionStatus(localRequestId, "ITEM_CHECKED_IN");

			// Act
			final var localItem = getItem(localItemId, localRequestId);

			// Assert
			assertThat(localItem, allOf(
				notNullValue(),
				hasLocalId(localItemId),
				hasStatus("TRANSIT"),
				hasRawStatus("ITEM_CHECKED_IN"),
				hasRenewalCount(0)
			));
		}

		@Test
		void shouldDetectItemHasBeenReturnedToSupplier() {
			// Arrange
			final var localRequestId = randomUUID().toString();
			final var localItemId = randomUUID().toString();

			// When the item is checked in at the supplying agency, the DCB transaction is closed
			mockFolioFixture.mockGetTransactionStatus(localRequestId, "CLOSED");

			// Act
			final var localItem = getItem(localItemId, localRequestId);

			// Assert
			assertThat(localItem, allOf(
				notNullValue(),
				hasLocalId(localItemId),
				hasStatus("AVAILABLE"),
				hasRawStatus("CLOSED"),
				hasRenewalCount(0)
			));
		}

		@Test
		void shouldDetectRequestIsMissing() {
			// Arrange
			final var localRequestId = randomUUID().toString();
			final var localItemId = randomUUID().toString();

			mockFolioFixture.mockGetTransactionStatus(localRequestId,
				response()
					.withStatusCode(404)
					.withBody(json(ValidationError.builder()
						.errors(List.of(
							ValidationError.Error.builder()
								.message("DCB Transaction was not found by id= " + localRequestId)
								.type("-1")
								.code("NOT_FOUND_ERROR")
								.build()))
						.build())));

			// Act
			final var localItem = getItem(localItemId, localRequestId);

			// Assert
			assertThat(localItem, allOf(
				notNullValue(),
				hasLocalId(localItemId),
				hasStatus("MISSING")
			));
		}

		@Test
		void shouldNotRequestTransactionStatusForNullId() {
			// Act
			final var exception = assertThrows(NullPointerException.class,
				() -> getItem(null, null));

			// Assert
			assertThat(exception, hasMessage("Cannot use transaction id: null to fetch transaction status."));
		}

		@Test
		void shouldMapCreatedTransactionToRequestedItem() {
			// Arrange
			final var localRequestId = randomUUID().toString();
			final var localItemId = randomUUID().toString();

			// A lender transaction stays CREATED until the copy is checked in to be sent
			mockFolioFixture.mockGetTransactionStatus(localRequestId, "CREATED");

			// Act
			final var localItem = getItem(localItemId, localRequestId);

			// Assert
			assertThat(localItem, allOf(
				notNullValue(),
				hasLocalId(localItemId),
				hasStatus("REQUESTED"),
				hasRawStatus("CREATED")
			));
		}

		@ParameterizedTest
		@ValueSource(strings = {"CANCELLED", "ERROR"})
		void shouldReturnUnmappedTransactionStatusForAnyOtherStatus(String transactionStatus) {
			// Arrange
			final var localRequestId = randomUUID().toString();
			final var localItemId = randomUUID().toString();

			mockFolioFixture.mockGetTransactionStatus(localRequestId, transactionStatus);

			// Act
			final var localRequest = getItem(localItemId, localRequestId);

			// Assert
			assertThat(localRequest, allOf(
				notNullValue(),
				hasLocalId(localItemId),
				hasStatus(transactionStatus),
				hasRawStatus(transactionStatus)
			));
		}

		@Test
		void shouldReturnUnmappedTransactionStatusForUnexpectedStatus() {
			// Arrange
			final var localRequestId = randomUUID().toString();
			final var localItemId = randomUUID().toString();

			final var unexpectedStatus = "UNEXPECTED_STATUS";

			mockFolioFixture.mockGetTransactionStatus(localRequestId, unexpectedStatus);

			// Act
			final var localRequest = getItem(localItemId, localRequestId);

			// Assert
			assertThat(localRequest, allOf(
				notNullValue(),
				hasLocalId(localItemId),
				hasStatus(unexpectedStatus),
				hasRawStatus(unexpectedStatus)
			));
		}

		@Test
		void shouldReportItemStillOutFromInventoryWhenTransactionHasBeenCancelled() {
			// DCB cancels the lender transaction so the returning item is not re-captured, which also makes
			// the transaction terminal and useless for tracking. Inventory survives that: FOLIO leaves the
			// item "In transit" (reason "DCB cancelled") until it is physically checked in at the owning
			// library. Report that, so a request parked in AWAITING_RETURN_TO_SUPPLIER keeps waiting.
			final var localRequestId = randomUUID().toString();
			final var localItemId = randomUUID().toString();

			mockFolioFixture.mockGetTransactionStatus(localRequestId, "CANCELLED");
			mockFolioFixture.mockQueryItemsById(localItemId, "In transit");

			final var localItem = getItem(localItemId, localRequestId);

			assertThat(localItem, allOf(
				notNullValue(),
				hasLocalId(localItemId),
				hasStatus("TRANSIT"),
				hasRawStatus("In transit")
			));
		}

		@Test
		void shouldReportItemHomeFromInventoryWhenTransactionHasBeenCancelled() {
			// The signal the parked request is waiting for. Once the item is checked in at the owning
			// library FOLIO makes it Available, and the request can cancel and finalise - which is when the
			// borrowing library's virtual records are safe to delete.
			final var localRequestId = randomUUID().toString();
			final var localItemId = randomUUID().toString();

			mockFolioFixture.mockGetTransactionStatus(localRequestId, "CANCELLED");
			mockFolioFixture.mockQueryItemsById(localItemId, "Available");

			final var localItem = getItem(localItemId, localRequestId);

			assertThat(localItem, allOf(
				notNullValue(),
				hasLocalId(localItemId),
				hasStatus("AVAILABLE"),
				hasRawStatus("Available")
			));
		}

		@Test
		void shouldKeepTheTransactionAnswerWhenInventoryDoesNotKnowTheItem() {
			// A borrowing library's record lives in mod-circulation-item, not inventory, so the lookup finds
			// nothing. Fall back to the transaction rather than inventing a status.
			final var localRequestId = randomUUID().toString();
			final var localItemId = randomUUID().toString();

			mockFolioFixture.mockGetTransactionStatus(localRequestId, "CANCELLED");
			mockFolioFixture.mockQueryItemsByIdNotFound(localItemId);

			final var localItem = getItem(localItemId, localRequestId);

			assertThat(localItem, allOf(
				notNullValue(),
				hasLocalId(localItemId),
				hasRawStatus("CANCELLED")
			));
		}

		@Test
		void shouldKeepTheTransactionAnswerWhenInventoryIsUnavailable() {
			// Tracking must not break because inventory is down.
			final var localRequestId = randomUUID().toString();
			final var localItemId = randomUUID().toString();

			mockFolioFixture.mockGetTransactionStatus(localRequestId, "CANCELLED");
			mockFolioFixture.mockQueryItemsById(localItemId, response().withStatusCode(500));

			final var localItem = getItem(localItemId, localRequestId);

			assertThat(localItem, allOf(
				notNullValue(),
				hasLocalId(localItemId),
				hasRawStatus("CANCELLED")
			));
		}

		@Test
		void shouldNotConsultInventoryWhileTheTransactionIsStillLive() {
			// Only a CANCELLED transaction is mute. Everything else is still authoritative, and CLOSED
			// already means the item is home - no inventory mock is registered, so consulting it would fail.
			final var localRequestId = randomUUID().toString();
			final var localItemId = randomUUID().toString();

			mockFolioFixture.mockGetTransactionStatus(localRequestId, "CLOSED");

			final var localItem = getItem(localItemId, localRequestId);

			assertThat(localItem, allOf(
				notNullValue(),
				hasStatus("AVAILABLE"),
				hasRawStatus("CLOSED")
			));
		}

		private HostLmsItem getItem(String localItemId, String localRequestId) {
			final var client = hostLmsFixture.createClient(HOST_LMS_CODE);

			final var hostLmsItem = HostLmsItem.builder()
				.localId(localItemId)
				.localRequestId(localRequestId)
				.build();

			return singleValueFrom(client.getItem(hostLmsItem));
		}
	}

	@Nested
	class ConsortialFolioHostLmsClientGetItemsByBarcodeTests {
		private static final String CATALOGUING_HOST_LMS_CODE = "folio-cataloguing-host-lms";

		@Inject
		private TestResourceLoaderProvider testResourceLoaderProvider;

		@Inject
		private HostLmsFixture hostLmsFixture;

		private MockFolioFixture mockFolioFixture;
		private HostLmsClient client;

		@BeforeEach
		void beforeEach(MockServerClient mockServerClient) {
			final var API_KEY = "eyJzIjoic2FsdCIsInQiOiJ0ZW5hbnQiLCJ1IjoidXNlciJ9";

			hostLmsFixture.deleteAll();

			hostLmsFixture.createFolioHostLms(CATALOGUING_HOST_LMS_CODE, "https://fake-cataloguing-folio",
				API_KEY, "", "");

			mockServerClient.reset();
			mockFolioFixture = new MockFolioFixture(mockServerClient, testResourceLoaderProvider, "fake-cataloguing-folio", API_KEY);

			client = hostLmsFixture.createClient(CATALOGUING_HOST_LMS_CODE);
		}

		@Test
		void shouldFindAvailableItemByBarcode() {
			// Arrange
			final var barcode = "2222222";
			final var expectedItemId = "9a326225-6530-41cc-9399-a61987bfab3c";
			final var expectedHoldingsRecordId = "16f40c4e-235d-4912-a683-2ad919cc8b07";
			final var expectedInstanceId = "7fbd5d84-62d1-44c6-9c45-6cb173998c26";

			mockFolioFixture.mockQueryItemsByBarcode(barcode, "query-items-response.json");
			mockFolioFixture.mockQueryInstancesByHoldingsRecordId(expectedHoldingsRecordId, "query-instances-response.json");

			// Act
			final var item = getLmsItem(barcode);

			// Assert
			assertThat(item, allOf(
				notNullValue(),
				hasLocalId(expectedItemId),
				hasBarcode(barcode),
				hasStatus("AVAILABLE"),
				hasRawStatus("Available"),
				hasBibId(expectedInstanceId)
			));
		}

		@Test
		void shouldReturnNullWhenNoItemFound() {
			// Arrange
			final var barcode = "nonexistent";

			mockFolioFixture.mockQueryItemsByBarcode(barcode, response()
				.withStatusCode(200)
				.withBody(json(InventoryItemCollection.builder().items(List.of()).build())));

			// Act
			final var item = getLmsItem(barcode);

			// Assert
			assertThat(item, nullValue());
		}

		@Test
		void shouldReturnItemWithoutBibIdWhenHoldingsRecordIdIsNull() {
			// Arrange
			final var barcode = "3333333";
			final var itemId = "a1234567-89ab-cdef-0123-456789abcdef";

			mockFolioFixture.mockQueryItemsByBarcode(barcode, response()
				.withStatusCode(200)
				.withBody(json(InventoryItemCollection.builder()
					.items(List.of(InventoryItem.builder()
						.id(itemId)
						.barcode(barcode)
						.holdingsRecordId(null)
						.status(InventoryItemStatus.builder().name("Available").build())
						.build()))
					.build())));

			// Act
			final var item = getLmsItem(barcode);

			// Assert
			assertThat(item, allOf(
				notNullValue(),
				hasLocalId(itemId),
				hasBarcode(barcode),
				hasStatus("AVAILABLE"),
				hasRawStatus("Available"),
				hasBibId(null)
			));
		}

		@Test
		void shouldSetBarcodeFromInputWhenItemHasNullBarcode() {
			// Arrange
			final var inputBarcode = "123";
			final var itemId = "9a326225-6530-41cc-9399-a61987bfab3c";

			mockFolioFixture.mockQueryItemsByBarcode(inputBarcode, response()
				.withStatusCode(200)
				.withBody(json(InventoryItemCollection.builder()
					.items(List.of(InventoryItem.builder()
						.id(itemId)
						.barcode(null) // item has no barcode in response
						.holdingsRecordId(null)
						.status(InventoryItemStatus.builder().name("Available").build())
						.build()))
					.build())));

			// Act
			final var item = getLmsItem(inputBarcode);

			// Assert
			assertThat(item, allOf(
				notNullValue(),
				hasLocalId(itemId),
				hasBarcode(inputBarcode), // barcode should be set from input
				hasStatus("AVAILABLE")
			));
		}

		@Test
		void shouldMapNullStatusToUnknown() {
			// Arrange
			final var barcode = "123";
			final var itemId = "9a326225-6530-41cc-9399-a61987bfab3c";

			mockFolioFixture.mockQueryItemsByBarcode(barcode, response()
				.withStatusCode(200)
				.withBody(json(InventoryItemCollection.builder()
					.items(List.of(InventoryItem.builder()
						.id(itemId)
						.barcode(barcode)
						.holdingsRecordId(null)
						.status(null) // null status
						.build()))
					.build())));

			// Act
			final var item = getLmsItem(barcode);

			// Assert
			assertThat(item, allOf(
				notNullValue(),
				hasLocalId(itemId),
				hasBarcode(barcode),
				hasStatus("Unknown"),
				hasRawStatus("Unknown")
			));
		}

		@Test
		void shouldReturnItemWithoutBibIdWhenInstanceNotFoundForHoldingsRecordId() {
			// Arrange
			final var barcode = "123";
			final var itemId = "9a326225-6530-41cc-9399-a61987bfab3c";
			final var holdingsRecordId = "16f40c4e-235d-4912-a683-2ad919cc8b07";

			mockFolioFixture.mockQueryItemsByBarcode(barcode, response()
				.withStatusCode(200)
				.withBody(json(InventoryItemCollection.builder()
					.items(List.of(InventoryItem.builder()
						.id(itemId)
						.barcode(barcode)
						.holdingsRecordId(holdingsRecordId)
						.status(InventoryItemStatus.builder().name("Available").build())
						.build()))
					.build())));

			// Mock empty instance response for holdingsRecordId
			mockFolioFixture.mockQueryInstancesByHoldingsRecordId(holdingsRecordId, response()
				.withStatusCode(200)
				.withBody(json(InventoryInstanceCollection.builder()
					.instances(List.of())
					.build())));

			// Act
			final var item = getLmsItem(barcode);

			// Assert
			assertThat(item, allOf(
				notNullValue(),
				hasLocalId(itemId),
				hasBarcode(barcode),
				hasStatus("AVAILABLE"),
				hasBibId(null) // bibId should be null when instance not found
			));
		}

		@Test
		void shouldReturnItemWithoutBibIdWhenInstanceFetchFails() {
			// Arrange
			final var barcode = "123";
			final var itemId = "9a326225-6530-41cc-9399-a61987bfab3c";
			final var holdingsRecordId = "16f40c4e-235d-4912-a683-2ad919cc8b07";

			mockFolioFixture.mockQueryItemsByBarcode(barcode, response()
				.withStatusCode(200)
				.withBody(json(InventoryItemCollection.builder()
					.items(List.of(InventoryItem.builder()
						.id(itemId)
						.barcode(barcode)
						.holdingsRecordId(holdingsRecordId)
						.status(InventoryItemStatus.builder().name("Available").build())
						.build()))
					.build())));

			// Mock error response for instance fetch
			mockFolioFixture.mockQueryInstancesByHoldingsRecordId(holdingsRecordId, response()
				.withStatusCode(500)
				.withBody("Internal Server Error"));

			// Act
			final var item = getLmsItem(barcode);

			// Assert
			assertThat(item, allOf(
				notNullValue(),
				hasLocalId(itemId),
				hasBarcode(barcode),
				hasStatus("AVAILABLE"),
				hasBibId(null) // bibId should be null when instance fetch fails
			));
		}

		@ParameterizedTest(name = "should map \"{0}\" status to \"{1}\"")
		@MethodSource("statusMappingProvider")
		void shouldMapStatusCorrectly(String rawStatus, String expectedMappedStatus) {
			// Arrange
			final var barcode = "123";
			final var itemId = "9a326225-6530-41cc-9399-a61987bfab3c";

			mockFolioFixture.mockQueryItemsByBarcode(barcode, response()
				.withStatusCode(200)
				.withBody(json(InventoryItemCollection.builder()
					.items(List.of(InventoryItem.builder()
						.id(itemId)
						.barcode(barcode)
						.holdingsRecordId(null)
						.status(InventoryItemStatus.builder().name(rawStatus).build())
						.build()))
					.build())));

			// Act
			final var item = getLmsItem(barcode);

			// Assert
			assertThat(item, allOf(
				notNullValue(),
				hasLocalId(itemId),
				hasBarcode(barcode),
				hasStatus(expectedMappedStatus),
				hasRawStatus(rawStatus)
			));
		}

		private static Stream<Arguments> statusMappingProvider() {
			return Stream.of(
				Arguments.of("Checked out", "LOANED"),
				Arguments.of("In transit", "TRANSIT"),
				Arguments.of("Awaiting pickup", "HOLDSHELF"),
				Arguments.of("Missing", "MISSING"),
				Arguments.of("Declared lost", "MISSING"),
				Arguments.of("Some unknown status", "Some unknown status")
			);
		}

		@Nullable
		private HostLmsItem getLmsItem(String barcode) {
			return singleValueFrom(client.getItemByBarcode(barcode));
		}
	}

	@Nested
	class ConsortialFolioHostLmsClientGetItemsTests {
		private static final String CATALOGUING_HOST_LMS_CODE = "folio-cataloguing-host-lms";
		private static final String CIRCULATING_HOST_LMS_CODE = "folio-circulating-host-lms";

		@Inject
		private HostLmsFixture hostLmsFixture;
		@Inject
		private ReferenceValueMappingFixture referenceValueMappingFixture;
		@Inject
		private AgencyFixture agencyFixture;

		private MockFolioFixture mockFolioFixture;
		private HostLmsClient client;

		@BeforeEach
		public void beforeEach(MockServerClient mockServerClient) {
			final var API_KEY = "eyJzIjoic2FsdCIsInQiOiJ0ZW5hbnQiLCJ1IjoidXNlciJ9";

			hostLmsFixture.deleteAll();
			referenceValueMappingFixture.deleteAll();
			agencyFixture.deleteAll();

			hostLmsFixture.createFolioHostLms(CATALOGUING_HOST_LMS_CODE, "https://fake-cataloguing-folio",
				API_KEY, "", "");

			hostLmsFixture.createFolioHostLms(CIRCULATING_HOST_LMS_CODE, "https://fake-circulating-folio",
				API_KEY, "", "");

			// Only mock responses from the cataloguing Host LMS
			mockFolioFixture = new MockFolioFixture(mockServerClient, "fake-cataloguing-folio", API_KEY);

			client = hostLmsFixture.createClient(CATALOGUING_HOST_LMS_CODE);
		}

		@Test
		void shouldBeAbleToGetItems() {
			// Arrange
			referenceValueMappingFixture.defineLocalToCanonicalItemTypeMapping(
				CATALOGUING_HOST_LMS_CODE, "book", "canonical-book");

			referenceValueMappingFixture.defineLocationToAgencyMapping(
				CATALOGUING_HOST_LMS_CODE, "CLLA", "known-agency");

			agencyFixture.defineAgency("known-agency", "Known agency",
				hostLmsFixture.findByCode(CIRCULATING_HOST_LMS_CODE));

			final var instanceId = randomUUID().toString();

			final var dueDate = Instant.parse("2023-12-11T23:59:59.000+00:00");

			mockFolioFixture.mockHoldingsByInstanceId(instanceId,
				Holding.builder()
					.id("ed26adb1-2e23-4aa6-a8cc-2f9892b10cf2")
					.callNumber("QA273.A5450 1984")
					.location("Crerar, Lower Level, Bookstacks")
					.locationCode("CLLA")
					.status("Available")
					.totalHoldRequests(1)
					.suppressFromDiscovery(true)
					.permanentLoanType("stks")
					.materialType(MaterialType.builder()
						.name("book")
						.build())
					.volume("volume one")
					.build(),
				Holding.builder()
					.id("eee7ded7-28cd-4a1d-9bbf-9e155cbe60b3")
					.barcode("26928683")
					.callNumber("QA273.A5450 1984")
					.location("Social Service Administration")
					.locationCode("SSA")
					.status("Checked out")
					.totalHoldRequests(2)
					.suppressFromDiscovery(false)
					.dueDate(dueDate)
					.permanentLoanType("stks")
					.build()
			);

			// Act
			final var items = getItems(instanceId);

			// Assert
			assertThat("Should have 2 items", items, hasSize(2));

			assertThat("Items should have expected properties", items,
				containsInAnyOrder(
					allOf(
						ItemMatchers.hasLocalId("ed26adb1-2e23-4aa6-a8cc-2f9892b10cf2"),
						hasLocalBibId(instanceId),
						hasNoBarcode(),
						hasCallNumber("QA273.A5450 1984"),
						ItemMatchers.hasStatus(AVAILABLE),
						hasNoDueDate(),
						hasHoldCount(1),
						hasLocalItemType("book"),
						hasLocalItemTypeCode("book"),
						hasCanonicalItemType("UNKNOWN - No mapping found"),
						hasLocation("Crerar, Lower Level, Bookstacks", "CLLA"),
						hasRawVolumeStatement("volume one"),
						hasParsedVolumeStatement("volumeone"),
						isSuppressed(),
						isNotDeleted(),
						hasAgencyCode("known-agency"),
						hasAgencyName("Known agency"),
						hasHostLmsCode(CIRCULATING_HOST_LMS_CODE),
						hasSourceHostLmsCode(CATALOGUING_HOST_LMS_CODE)
					),
					allOf(
						ItemMatchers.hasLocalId("eee7ded7-28cd-4a1d-9bbf-9e155cbe60b3"),
						hasLocalBibId(instanceId),
						ItemMatchers.hasBarcode("26928683"),
						hasCallNumber("QA273.A5450 1984"),
						ItemMatchers.hasStatus(CHECKED_OUT),
						hasDueDate(dueDate),
						hasHoldCount(2),
						hasNoLocalItemType(),
						hasNoLocalItemTypeCode(),
						hasCanonicalItemType("UNKNOWN - NULL hostLmsCode"),
						hasLocation("Social Service Administration", "SSA"),
						hasNoRawVolumeStatement(),
						hasNoParsedVolumeStatement(),
						isNotSuppressed(),
						isNotDeleted(),
						hasNoAgency(),
						hasNoHostLmsCode(),
						hasSourceHostLmsCode(CATALOGUING_HOST_LMS_CODE)
					)
				));
		}

		@Test
		void shouldTolerateLocationNotBeingMappedToAnAgency() {
			// Arrange
			referenceValueMappingFixture.defineLocalToCanonicalItemTypeMapping(
				CATALOGUING_HOST_LMS_CODE, "book", "canonical-book");

			final var instanceId = randomUUID().toString();

			final var locationName = "Unmapped Location";
			final var locationCode = "unmapped-location";

			mockFolioFixture.mockHoldingsByInstanceId(instanceId,
				Holding.builder()
					.id("ed26adb1-2e23-4aa6-a8cc-2f9892b10cf2")
					.location(locationName)
					.locationCode(locationCode)
					.status("Available")
					.totalHoldRequests(1)
					.suppressFromDiscovery(true)
					.materialType(MaterialType.builder()
						.name("book")
						.build())
					.build()
			);

			// Act
			final var items = getItems(instanceId);

			// Assert
			assertThat(items, containsInAnyOrder(
				allOf(
					ItemMatchers.hasLocalId("ed26adb1-2e23-4aa6-a8cc-2f9892b10cf2"),
					hasLocation(locationName, locationCode),
					hasNoAgency(),
					hasNoHostLmsCode()
				)
			));
		}

		@Test
		void shouldTolerateAgencyWithoutHostLms() {
			// Arrange
			final var locationName = "Unmapped Location";
			final var locationCode = "unmapped-location";

			final var agencyCode = "known-agency";
			final var agencyName = "Known agency";

			referenceValueMappingFixture.defineLocationToAgencyMapping(
				CATALOGUING_HOST_LMS_CODE, locationCode, agencyCode);

			agencyFixture.defineAgencyWithNoHostLms(agencyCode, agencyName);

			referenceValueMappingFixture.defineLocalToCanonicalItemTypeMapping(
				CATALOGUING_HOST_LMS_CODE, "book", "canonical-book");

			final var instanceId = randomUUID().toString();

			mockFolioFixture.mockHoldingsByInstanceId(instanceId,
				Holding.builder()
					.id("ed26adb1-2e23-4aa6-a8cc-2f9892b10cf2")
					.location(locationName)
					.locationCode(locationCode)
					.status("Available")
					.totalHoldRequests(1)
					.suppressFromDiscovery(true)
					.materialType(MaterialType.builder()
						.name("book")
						.build())
					.build()
			);

			// Act
			final var items = getItems(instanceId);

			// Assert
			assertThat(items, containsInAnyOrder(
				allOf(
					ItemMatchers.hasLocalId("ed26adb1-2e23-4aa6-a8cc-2f9892b10cf2"),
					hasLocation(locationName, locationCode),
					hasAgencyCode(agencyCode),
					hasAgencyName(agencyName),
					hasNoHostLmsCode()
				)
			));
		}

		@Test
		void shouldTolerateMaterialTypeNotBeingMappedToItemType() {
			// Arrange
			final var locationName = "Unmapped Location";
			final var locationCode = "unmapped-location";

			final var agencyCode = "known-agency";
			final var agencyName = "Known agency";

			referenceValueMappingFixture.defineLocationToAgencyMapping(
				CATALOGUING_HOST_LMS_CODE, locationCode, agencyCode);

			agencyFixture.defineAgency(agencyCode, agencyName,
				hostLmsFixture.findByCode(CIRCULATING_HOST_LMS_CODE));

			final var instanceId = randomUUID().toString();

			final var materialType = "Unmapped material type";

			mockFolioFixture.mockHoldingsByInstanceId(instanceId,
				Holding.builder()
					.id("ed26adb1-2e23-4aa6-a8cc-2f9892b10cf2")
					.location(locationName)
					.locationCode(locationCode)
					.status("Available")
					.totalHoldRequests(1)
					.suppressFromDiscovery(true)
					.materialType(MaterialType.builder()
						.name(materialType)
						.build())
					.build()
			);

			// Act
			final var items = getItems(instanceId);

			// Assert
			assertThat(items, containsInAnyOrder(
				allOf(
					ItemMatchers.hasLocalId("ed26adb1-2e23-4aa6-a8cc-2f9892b10cf2"),
					hasLocalItemType(materialType),
					hasLocalItemTypeCode(materialType),
					hasProperty("canonicalItemType", is(UNKNOWN_NO_MAPPING_FOUND))
				)
			));
		}

		@Test
		void shouldMapItemStatusUsingFallbackMappings() {
			// Arrange
			final var instanceId = randomUUID().toString();

			final var availableItemId = randomUUID().toString();
			final var checkedOutItemId = randomUUID().toString();
			final var declaredLostItemId = randomUUID().toString();

			mockFolioFixture.mockHoldingsByInstanceId(instanceId,
				exampleHolding()
					.id(availableItemId)
					.status("Available")
					.build(),
				exampleHolding()
					.id(checkedOutItemId)
					.status("Checked out")
					.build(),
				exampleHolding()
					.id(declaredLostItemId)
					.status("Declared lost")
					.build()
			);

			// Act
			final var items = getItems(instanceId);

			// Assert
			assertThat("Items should have mapped status", items,
				containsInAnyOrder(
					allOf(
						ItemMatchers.hasLocalId(availableItemId),
						ItemMatchers.hasStatus(AVAILABLE)
					),
					allOf(
						ItemMatchers.hasLocalId(checkedOutItemId),
						ItemMatchers.hasStatus(CHECKED_OUT)
					),
					allOf(
						ItemMatchers.hasLocalId(declaredLostItemId),
						ItemMatchers.hasStatus(UNAVAILABLE)
					)
				));
		}

		@Test
		void shouldTolerateMissingStatus() {
			// Arrange
			final var instanceId = randomUUID().toString();

			final var itemId = randomUUID().toString();

			mockFolioFixture.mockHoldingsByInstanceId(instanceId,
				Holding.builder()
					.id(itemId)
					.build()
			);

			// Act
			final var items = getItems(instanceId);

			// Assert
			assertThat("Item should still be present", items,
				containsInAnyOrder(
					allOf(
						ItemMatchers.hasLocalId(itemId),
						ItemMatchers.hasStatus(UNKNOWN)
					)
				));
		}

		@Test
		void shouldBeAbleToHandleZeroInnerHoldings() {
			// Arrange
			final var instanceId = randomUUID().toString();

			mockFolioFixture.mockHoldingsByInstanceId(instanceId, emptyList());

			// Act
			final var items = getItems(instanceId);

			// Assert
			assertThat("Should have zero items", items, hasSize(0));
		}

		@Test
		void shouldFailWhenLikelyInvalidApiKeyResponseIsReceived() {
			// Arrange
			final var instanceId = randomUUID().toString();

			// An invalid API key results in a response with no outer holdings
			mockFolioFixture.mockHoldingsByInstanceId(instanceId, OuterHoldings.builder()
				.holdings(emptyList())
				.build());

			// Act
			final var exception = assertThrows(LikelyInvalidApiKeyException.class,
				() -> getItems(instanceId));

			// Assert
			assertThat("Error should not be null", exception, is(notNullValue()));
			assertThat(exception, hasProperty("message",
				is("No errors or outer holdings (instances) returned from RTAC for instance ID: \""
					+ instanceId + "\". Likely caused by invalid API key for Host LMS: \"%s\"".formatted(CATALOGUING_HOST_LMS_CODE))));
		}

		@Test
		void shouldFailWhenInstanceNotFoundErrorReceived() {
			// Arrange
			final var instanceId = randomUUID().toString();

			mockFolioFixture.mockHoldingsByInstanceId(instanceId, OuterHoldings.builder()
				.errors(List.of(
					RtacError.builder()
						.code("404")
						.message("Instance " + instanceId + " can not be retrieved")
					.build()))
				.build());

			// Act
			final var exception = assertThrows(FailedToGetItemsException.class,
				() -> getItems(instanceId));

			// Assert
			assertThat("Error should not be null", exception, is(notNullValue()));
			assertThat(exception, hasProperty("localBibId", is(instanceId)));
		}

		@Test
		void shouldReportZeroItemsWhenHoldingsCannotBeFound() {
			// Arrange
			final var instanceId = randomUUID().toString();

			mockFolioFixture.mockHoldingsByInstanceId(instanceId, OuterHoldings.builder()
				.errors(List.of(
					RtacError.builder()
						.code("404")
						.message("Holdings not found for instance " + instanceId)
						.build()))
				.build());

			// Act
			final var items = getItems(instanceId);

			// Assert
			assertThat("Should have zero items", items, empty());
		}

		@Test
		void shouldFailWhenMultipleOuterHoldingsAreReceived() {
			// DCB only asks for holdings for a single instance at a time
			// RTAC should never respond with multiple outer holdings (instances)

			// Arrange
			final var requestedInstanceId = randomUUID().toString();
			final var otherInstanceId = randomUUID().toString();

			mockFolioFixture.mockHoldingsByInstanceId(requestedInstanceId, OuterHoldings.builder()
				.holdings(List.of(
					OuterHolding.builder()
						.instanceId(requestedInstanceId)
						.holdings(List.of(exampleHolding().build()))
						.build(),
					OuterHolding.builder()
						.instanceId(otherInstanceId)
						.holdings(List.of(exampleHolding().build()))
						.build()
				))
				.build());

			// Act
			final var exception = assertThrows(UnexpectedOuterHoldingException.class,
				() -> getItems(requestedInstanceId));

			// Assert
			assertThat("Error should not be null", exception, is(notNullValue()));
			assertThat(exception, hasProperty("localBibId", is(requestedInstanceId)));
		}

		@Test
		void shouldIgnoreHoldingStatusThatDoesNotMatchFolioItemStatus() {
			// When RTAC encounters a holdings record without any items
			// it includes the holdings record in the response
			// DCB is only interested in items and thus needs to differentiate between
			// holdings in the response that are items and those that are only holdings
			// For more information on the flow inside RTAC - https://github.com/folio-org/mod-rtac/blob/3e7f25445ff79b60690fa2025f3a426d9e57fd21/src/main/java/org/folio/mappers/FolioToRtacMapper.java#L112

			// Arrange
			final var instanceId = randomUUID().toString();

			final var holdingsRecordWithoutStatementStatus = "Multi";
			final var holdingsRecordWithStatementStatus = "Some holdings statement";

			final var allExampleHoldings = new ArrayList<Holding>();

			ITEM_STATUSES.forEach(folioItemStatus ->
				allExampleHoldings.add(exampleHolding().status(folioItemStatus).build()));

			allExampleHoldings.add(exampleHolding().status(holdingsRecordWithoutStatementStatus).build());

			allExampleHoldings.add(exampleHolding().status(holdingsRecordWithStatementStatus).build());

			mockFolioFixture.mockHoldingsByInstanceId(instanceId, allExampleHoldings);

			// Act
			final var items = getItems(instanceId);

			// Assert

			// As this is based upon the count, this could be a brittle check
			assertThat("Should only include items based upon holdings with FOLIO item status",
				items, hasSize(ITEM_STATUSES.size()));
		}

		@Test
		void shouldFailWhenTransactionCreationReturnsUnexpectedHttpResponse() {
			// Arrange
			final var instanceId = randomUUID().toString();

			mockFolioFixture.mockHoldingsByInstanceId(instanceId,
				// This is a made up body that is only intended to demonstrate how it's captured
				badRequest(Map.of("message", "something went wrong")));

			// Act
			final var problem = assertThrows(ThrowableProblem.class, () -> getItems(instanceId));

			// Assert
			assertThat(problem, allOf(
				hasMessageForHostLms(CATALOGUING_HOST_LMS_CODE),
				hasResponseStatusCode(400),
				hasJsonResponseBodyProperty("message", "something went wrong")
			));
		}

		@Test
		void shouldDefineAvailableSettings() {
			final var settings = client.getSettings();

			assertThat("Should have expected settings", settings, containsInAnyOrder(
				allOf(
					hasProperty("name", is("base-url")),
					hasProperty("description", is("Base URL of the FOLIO system")),
					hasProperty("mandatory", is(true)),
					hasProperty("typeCode", is("URL"))
				),
				allOf(
					hasProperty("name", is("apikey")),
					hasProperty("description", is("API key for this FOLIO tenant")),
					hasProperty("mandatory", is(true)),
					hasProperty("typeCode", is("String"))
				),
				allOf(
					hasProperty("name", is("patron-account")),
					hasProperty("description", is("Whether edge-patron is deployed for this FOLIO tenant")),
					hasProperty("mandatory", is(false)),
					hasProperty("typeCode", is("Boolean"))
				)
			));
		}

		@Nullable
		private List<Item> getItems(String instanceId) {
			return singleValueFrom(client.getItems(BibRecord.builder()
				.sourceRecordId(instanceId)
				.build()));
		}

		private static Holding.HoldingBuilder exampleHolding() {
			return Holding.builder()
				.id(randomUUID().toString())
				.callNumber("QA273.A5450 1984")
				.location("Crerar, Lower Level, Bookstacks")
				.status("Available");
		}
	}

	@Nested
	class ConsortialFolioHostLmsClientGetRequestTests {
		private static final String HOST_LMS_CODE = "folio-get-request-tests";

		@Inject
		private HostLmsFixture hostLmsFixture;

		private MockFolioFixture mockFolioFixture;

		@BeforeEach
		void beforeEach(MockServerClient mockServerClient) {
			final var API_KEY = "eyJzIjoic2FsdCIsInQiOiJ0ZW5hbnQiLCJ1IjoidXNlciJ9";

			hostLmsFixture.deleteAll();

			hostLmsFixture.createFolioHostLms(HOST_LMS_CODE, "https://fake-folio",
				API_KEY, "", "");

			mockFolioFixture = new MockFolioFixture(mockServerClient, "fake-folio", API_KEY);
		}

		@Test
		void shouldDetectRequestHasBeenConfirmed() {
			// Arrange
			final var localRequestId = UUID.randomUUID().toString();

			mockFolioFixture.mockGetTransactionStatus(localRequestId, "CREATED");

			// Act
			final var localRequest = getRequest(localRequestId);

			// Assert
			assertThat(localRequest, allOf(
				notNullValue(),
				HostLmsRequestMatchers.hasLocalId(localRequestId),
				HostLmsRequestMatchers.hasStatus("CONFIRMED"),
				HostLmsRequestMatchers.hasRawStatus("CREATED"),
				hasNoRequestedItemId(),
				hasNoRequestedItemBarcode()
			));
		}

		@Test
		void shouldDetectRequestHasBeenCancelled() {
			// Arrange
			final var localRequestId = UUID.randomUUID().toString();

			mockFolioFixture.mockGetTransactionStatus(localRequestId, "CANCELLED");

			// Act
			final var localRequest = getRequest(localRequestId);

			// Assert
			assertThat(localRequest, allOf(
				notNullValue(),
				HostLmsRequestMatchers.hasLocalId(localRequestId),
				HostLmsRequestMatchers.hasStatus("CANCELLED"),
				HostLmsRequestMatchers.hasRawStatus("CANCELLED"),
				hasNoRequestedItemId(),
				hasNoRequestedItemBarcode()
			));
		}

		@Test
		void shouldDetectRequestIsMissing() {
			// Arrange
			final var localRequestId = UUID.randomUUID().toString();

			mockFolioFixture.mockGetTransactionStatus(localRequestId,
				response()
					.withStatusCode(404)
					.withBody(json(ValidationError.builder()
						.errors(List.of(
							ValidationError.Error.builder()
								.message("DCB Transaction was not found by id= " + localRequestId)
								.type("-1")
								.code("NOT_FOUND_ERROR")
								.build()))
						.build())));

			// Act
			final var localRequest = getRequest(localRequestId);

			// Assert
			assertThat(localRequest, allOf(
				notNullValue(),
				HostLmsRequestMatchers.hasLocalId(localRequestId),
				HostLmsRequestMatchers.hasStatus("MISSING"),
				hasNoRequestedItemId(),
				hasNoRequestedItemBarcode()
			));
		}

		@Test
		void shouldNotRequestTransactionStatusForNullId() {
			// Act
			final var exception = assertThrows(NullPointerException.class,
				() -> getRequest(null));

			// Assert
			assertThat(exception, hasMessage("Cannot use transaction id: null to fetch transaction status."));
		}

		@ParameterizedTest
		@ValueSource(strings = {"OPEN", "AWAITING_PICKUP", "ITEM_CHECKED_OUT", "ITEM_CHECKED_IN", "CLOSED", "ERROR"})
		void shouldReturnUnmappedTransactionStatusForAnyOtherStatus(String transactionStatus) {
			// Arrange
			final var localRequestId = UUID.randomUUID().toString();

			mockFolioFixture.mockGetTransactionStatus(localRequestId, transactionStatus);

			// Act
			final var localRequest = getRequest(localRequestId);

			// Assert
			assertThat(localRequest, allOf(
				notNullValue(),
				HostLmsRequestMatchers.hasLocalId(localRequestId),
				HostLmsRequestMatchers.hasStatus(transactionStatus),
				HostLmsRequestMatchers.hasRawStatus(transactionStatus),
				hasNoRequestedItemId(),
				hasNoRequestedItemBarcode()
			));
		}

		@Test
		void shouldRaiseErrorForUnexpectedStatus() {
			// Arrange
			final var localRequestId = UUID.randomUUID().toString();

			final var unexpectedStatus = "UNEXPECTED_STATUS";

			mockFolioFixture.mockGetTransactionStatus(localRequestId, unexpectedStatus);

			// Act
			final var localRequest = getRequest(localRequestId);

			// Assert
			assertThat(localRequest, allOf(
				notNullValue(),
				HostLmsRequestMatchers.hasLocalId(localRequestId),
				HostLmsRequestMatchers.hasStatus(unexpectedStatus),
				HostLmsRequestMatchers.hasRawStatus(unexpectedStatus),
				hasNoRequestedItemId(),
				hasNoRequestedItemBarcode()
			));
		}

		@Test
		void shouldThrowUnexpectedHttpResponseProblemWhenTransactionStatusReturns500() {
			// Arrange
			final var transactionId = UUID.randomUUID().toString();

			final var expectedResponseBody = """
				HTTP 500 Internal Server Error.
				If the issue persists, please report it to EBSCO Connect.
				""";

			mockFolioFixture.mockGetTransactionStatus(transactionId,
				response()
					.withStatusCode(500)
					.withBody(expectedResponseBody)
			);

			// Act
			final var thrown = assertThrows(UnexpectedHttpResponseProblem.class,
				() -> getRequest(transactionId));

			// Assert
			final var expectedUrl = "https://fake-folio/dcbService/transactions/" + transactionId + "/status";

			assertThat("Should indicate GET method was used in the request",
				thrown, hasRequestMethod("GET"));

			assertThat("Should contain the exact URL used for the failed request",
				thrown, hasRequestUrl(expectedUrl));

			assertThat("Should indicate that the response status was 500 (Internal Server Error)",
				thrown, hasResponseStatusCode(500));

			assertThat("Should associate the error with the correct host LMS code",
				thrown, hasMessageForHostLms(HOST_LMS_CODE));

			assertThat("Should include the raw text response body for diagnostic purposes",
				thrown, hasTextResponseBody(expectedResponseBody));
		}

		private HostLmsRequest getRequest(String localRequestId) {
			final var client = hostLmsFixture.createClient(HOST_LMS_CODE);

			final var hostLmsRequest = HostLmsRequest.builder().localId(localRequestId).build();

			return singleValueFrom(client.getRequest(hostLmsRequest));
		}
	}

	/** The second run of the in-transit step against mod-dcb: see RepeatableStepsArchitectureTests. */
	@Nested
	class ConsortialFolioHostLmsClientInTransitTwiceTests {
		private static final String HOST_LMS_CODE = "folio-in-transit-twice-tests";
		private static final String API_KEY = "eyJzIjoic2FsdCIsInQiOiJ0ZW5hbnQiLCJ1IjoidXNlciJ9";

		@Inject
		private HostLmsFixture hostLmsFixture;

		private MockFolioFixture mockFolioFixture;

		@BeforeEach
		void beforeEach(MockServerClient mockServerClient) {
			hostLmsFixture.deleteAll();
			hostLmsFixture.createFolioHostLms(HOST_LMS_CODE, "https://fake-folio", API_KEY, "", "");

			mockFolioFixture = new MockFolioFixture(mockServerClient, "fake-folio", API_KEY);
		}

		@Test
		void shouldTreatATransactionAlreadyOpenAsMarkedInTransit() {
			final var transactionId = randomUUID().toString();

			mockFolioFixture.mockUpdateTransactionStatus(transactionId, "OPEN", refusal(
				"Current transaction status equal to new transaction status: dcbTransactionId: %s, status: OPEN"
					.formatted(transactionId)));

			final var result = singleValueFrom(hostLmsFixture.createClient(HOST_LMS_CODE)
				.updateItemStatus(item(transactionId), CanonicalItemState.TRANSIT));

			assertThat(result, is("OK"));
		}

		@Test
		void shouldStillFailOnAnyOtherRefusal() {
			final var transactionId = randomUUID().toString();

			mockFolioFixture.mockUpdateTransactionStatus(transactionId, "OPEN",
				refusal("Status transition will not be possible from CLOSED to OPEN"));

			assertThrows(RuntimeException.class, () -> singleValueFrom(hostLmsFixture.createClient(HOST_LMS_CODE)
				.updateItemStatus(item(transactionId), CanonicalItemState.TRANSIT)));
		}

		private static org.mockserver.model.HttpResponse refusal(String message) {
			return response()
				.withStatusCode(400)
				.withContentType(MediaType.APPLICATION_JSON)
				.withBody("{\"errors\":[{\"message\":\"%s\",\"type\":\"-1\",\"code\":\"VALIDATION_ERROR\"}]}".formatted(message));
		}

		private static HostLmsItem item(String transactionId) {
			return HostLmsItem.builder()
				.localId(randomUUID().toString())
				.localRequestId(transactionId)
				.build();
		}
	}

	/**
	 * The patron's own account at a FOLIO library, through edge-patron.
	 *
	 * <p>Most of these assert the SILENCE. Empty means "we cannot tell you", and a patron shown
	 * an empty account for a library that could not be asked reads it as "nothing is due".
	 */
	@Nested
	class ConsortialFolioHostLmsClientPatronAccountTests {
		private static final String API_KEY = "eyJzIjoic2FsdCIsInQiOiJ0ZW5hbnQiLCJ1IjoidXNlciJ9";
		private static final String WITH_EDGE_PATRON = "folio-account-tests";
		private static final String WITHOUT_EDGE_PATRON = "folio-account-no-edge";

		private static final int MAX_ROWS = 25;

		@Inject
		private HostLmsFixture hostLmsFixture;

		private MockFolioFixture mockFolioFixture;

		@BeforeEach
		public void beforeEach(MockServerClient mockServerClient) {
			hostLmsFixture.deleteAll();

			hostLmsFixture.createFolioHostLmsWithPatronAccount(WITH_EDGE_PATRON,
				"https://fake-folio", API_KEY);

			hostLmsFixture.createFolioHostLms(WITHOUT_EDGE_PATRON, "https://fake-folio",
				API_KEY, "", "");

			mockFolioFixture = new MockFolioFixture(mockServerClient, "fake-folio", API_KEY);
		}

		@Test
		void shouldReportLoansAndChargesTheLibraryHoldsDirectly() {
			final var localPatronId = randomUUID().toString();
			final var externalSystemId = "ext-" + localPatronId;

			mockFolioFixture.mockGetUsersWithQuery("id", localPatronId,
				User.builder().id(localPatronId).externalSystemId(externalSystemId).build());

			mockFolioFixture.mockGetPatronAccount(externalSystemId, PatronAccountResponse.builder()
				.totalLoans(2)
				.totalChargesCount(1)
				.totalCharges(money("3.50"))
				.loans(List.of(PatronAccountResponse.Loan.builder()
					.item(PatronAccountResponse.Item.builder()
						.instanceId("instance-1")
						.itemId("item-1")
						.title("Brideshead Revisited")
						.author("Waugh, Evelyn")
						.isbn("9780316216739")
						.build())
					.loanDate("2026-08-01T09:00:00.000+00:00")
					.dueDate("2026-09-01T09:00:00.000+00:00")
					.overdue(true)
					.build()))
				.charges(List.of(PatronAccountResponse.Charge.builder()
					.item(PatronAccountResponse.Item.builder().title("Brideshead Revisited").build())
					.chargeAmount(money("3.50"))
					.accrualDate("2026-09-02T09:00:00.000+00:00")
					.description("Overdue fine")
					.reason("Overdue fine")
					.state("Outstanding")
					.build()))
				.build());

			final var account = singleValueFrom(client(WITH_EDGE_PATRON)
				.getLocalPatronAccount(localPatronId, MAX_ROWS));

			assertThat(account.getTotalLoans(), is(2));
			assertThat(account.getTotalCharges(), is(1));
			assertThat(account.getAmountOwed(), comparesEqualTo(new BigDecimal("3.50")));
			assertThat(account.getCurrency(), is("GBP"));

			final var loan = account.getLoans().getFirst();

			assertThat(loan.getTitle(), is("Brideshead Revisited"));
			assertThat(loan.getAuthor(), is("Waugh, Evelyn"));
			assertThat(loan.getIsbn(), is("9780316216739"));
			// The handle a discovery service resolves to a cluster, so a local loan can link
			// to a catalogue record rather than sitting as dead text.
			assertThat(loan.getLocalBibId(), is("instance-1"));
			assertThat(loan.getLocalItemId(), is("item-1"));
			assertThat(loan.isOverdue(), is(true));
			assertThat(loan.getDueDate(), is(Instant.parse("2026-09-01T09:00:00Z")));

			final var charge = account.getCharges().getFirst();

			assertThat(charge.getAmount(), comparesEqualTo(new BigDecimal("3.50")));
			assertThat(charge.getCurrency(), is("GBP"));
			assertThat(charge.getReason(), is("Overdue fine"));
			assertThat(charge.getTitle(), is("Brideshead Revisited"));
		}

		@Test
		void shouldParseAFolioTimestampThatIsNotInstantParseable() {
			// FOLIO emits an offset rather than a Z. Instant.parse refuses it, and a due date
			// silently dropped to null renders as "we could not find out".
			final var localPatronId = randomUUID().toString();
			final var externalSystemId = "ext-" + localPatronId;

			mockFolioFixture.mockGetUsersWithQuery("id", localPatronId,
				User.builder().id(localPatronId).externalSystemId(externalSystemId).build());

			mockFolioFixture.mockGetPatronAccount(externalSystemId, PatronAccountResponse.builder()
				.loans(List.of(PatronAccountResponse.Loan.builder()
					.dueDate("2026-09-01T10:30:00.000+01:00")
					.build()))
				.build());

			final var account = singleValueFrom(client(WITH_EDGE_PATRON)
				.getLocalPatronAccount(localPatronId, MAX_ROWS));

			assertThat(account.getLoans().getFirst().getDueDate(),
				is(Instant.parse("2026-09-01T09:30:00Z")));
		}

		@Test
		void shouldAskForNoMoreRowsThanTheCallerAllows() {
			// The bound on what one account page costs. Mocked ONLY for limit=25, so a client
			// that forgets the parameter gets no response and this fails.
			final var localPatronId = randomUUID().toString();
			final var externalSystemId = "ext-" + localPatronId;

			mockFolioFixture.mockGetUsersWithQuery("id", localPatronId,
				User.builder().id(localPatronId).externalSystemId(externalSystemId).build());

			mockFolioFixture.mockGetPatronAccount(externalSystemId, MAX_ROWS,
				PatronAccountResponse.builder().totalLoans(0).build());

			final var account = singleValueFrom(client(WITH_EDGE_PATRON)
				.getLocalPatronAccount(localPatronId, MAX_ROWS));

			assertThat(account.getTotalLoans(), is(0));
		}

		@Test
		void shouldSayNothingWhenTheTenantHasNoEdgePatron() {
			final var localPatronId = randomUUID().toString();
			final var externalSystemId = "ext-" + localPatronId;

			mockFolioFixture.mockGetUsersWithQuery("id", localPatronId,
				User.builder().id(localPatronId).externalSystemId(externalSystemId).build());

			final var account = singleValueFrom(client(WITHOUT_EDGE_PATRON)
				.getLocalPatronAccount(localPatronId, MAX_ROWS));

			assertThat(account, is(nullValue()));
			// Not configured means not asked: a 404 is not how a client learns a capability.
			mockFolioFixture.verifyNoPatronAccountRead(externalSystemId);
		}

		@Test
		void shouldSayNothingWhenThePatronCarriesNoExternalSystemId() {
			// edge-patron matches on externalSystemId and has no fallback to a FOLIO user id.
			// A library that does not populate it cannot be asked about its own patrons.
			final var localPatronId = randomUUID().toString();

			mockFolioFixture.mockGetUsersWithQuery("id", localPatronId,
				User.builder().id(localPatronId).barcode("67890").build());

			final var account = singleValueFrom(client(WITH_EDGE_PATRON)
				.getLocalPatronAccount(localPatronId, MAX_ROWS));

			assertThat(account, is(nullValue()));
		}

		@Test
		void shouldSayNothingWhenThePatronIsNotInFolio() {
			final var localPatronId = randomUUID().toString();

			mockFolioFixture.mockGetUsersWithQuery("id", localPatronId);

			final var account = singleValueFrom(client(WITH_EDGE_PATRON)
				.getLocalPatronAccount(localPatronId, MAX_ROWS));

			assertThat(account, is(nullValue()));
		}

		@Test
		void shouldReportAnEmptyAccountAsEmptyRatherThanAsUnknown() {
			// The other half of the rule: a patron who genuinely has nothing out gets an
			// account, not a silence, so a client can say "nothing due" with confidence.
			final var localPatronId = randomUUID().toString();
			final var externalSystemId = "ext-" + localPatronId;

			mockFolioFixture.mockGetUsersWithQuery("id", localPatronId,
				User.builder().id(localPatronId).externalSystemId(externalSystemId).build());

			mockFolioFixture.mockGetPatronAccount(externalSystemId,
				PatronAccountResponse.builder().totalLoans(0).totalChargesCount(0).build());

			final var account = singleValueFrom(client(WITH_EDGE_PATRON)
				.getLocalPatronAccount(localPatronId, MAX_ROWS));

			assertTrue(account.getLoans().isEmpty());
			assertTrue(account.getCharges().isEmpty());
			assertThat(account.getTotalLoans(), is(0));
		}

		private HostLmsClient client(String hostLmsCode) {
			return hostLmsFixture.createClient(hostLmsCode);
		}

		private static PatronAccountResponse.Money money(String amount) {
			return PatronAccountResponse.Money.builder()
				.amount(new BigDecimal(amount))
				.isoCurrencyCode("GBP")
				.build();
		}
	}

	@Nested
	class ConsortialFolioHostLmsClientPatronTests {
		private static final String HOST_LMS_CODE = "folio-lms-client-patron-tests";

		@Inject
		private HostLmsFixture hostLmsFixture;
		@Inject
		private ReferenceValueMappingFixture referenceValueMappingFixture;

		private MockFolioFixture mockFolioFixture;
		private HostLmsClient client;

		@BeforeEach
		public void beforeEach(MockServerClient mockServerClient) {
			final var API_KEY = "eyJzIjoic2FsdCIsInQiOiJ0ZW5hbnQiLCJ1IjoidXNlciJ9";

			hostLmsFixture.deleteAll();
			referenceValueMappingFixture.deleteAll();

			hostLmsFixture.createFolioHostLms(HOST_LMS_CODE, "https://fake-folio",
				API_KEY, "", "");

			mockFolioFixture = new MockFolioFixture(mockServerClient, "fake-folio", API_KEY);

			client = hostLmsFixture.createClient(HOST_LMS_CODE);
		}

		@Test
		void shouldNotBeAbleToCountHoldsForPatron() {
			// mod-dcb only exposes DCB's own transactions, so FOLIO cannot report a
			// hold count. Empty means unknown - the hold limit preflight check must
			// decline to judge rather than treat the patron as having zero holds

			final var count = singleValueFrom(client.countHoldsForPatron(randomUUID().toString()));

			assertThat(count, is(nullValue()));
		}

		@Test
		void findVirtualPatronShouldFindOnlyUserByBarcode() {
			// Arrange
			final var barcode = "67375297";
			final var localId = randomUUID().toString();
			final var patronGroupName = "undergraduate";

			referenceValueMappingFixture.definePatronTypeMapping(HOST_LMS_CODE,
				patronGroupName, "DCB", "canonical-patron-type");

			final var patron = createPatron(randomUUID(), barcode);

			mockFolioFixture.mockGetUsersWithQuery("barcode", barcode,
				User.builder()
					.id(localId)
					.patronGroupName(patronGroupName)
					.barcode(barcode)
					.personal(User.PersonalDetails.builder()
						.firstName("first name")
						.middleName("middle name")
						.lastName("last name")
						.preferredFirstName("preferred first name")
						.build())
					.build());

			// Act
			final var foundPatron = singleValueFrom(client.findVirtualPatron(patron));

			// Assert
			assertThat(foundPatron, allOf(
				notNullValue(),
				hasLocalIds(localId),
				hasLocalPatronType(patronGroupName),
				hasCanonicalPatronType("canonical-patron-type"),
				hasLocalBarcodes(barcode),
				hasNoHomeLibraryCode(),
				hasLocalNames("first name", "middle name", "last name"),
				isActive(),
				isNotBlocked(),
				PatronMatchers.isNotDeleted()
			));
		}

		@Test
		void findVirtualPatronShouldReturnEmptyWhenNoUsersFoundForBarcode() {
			// Arrange
			final var barcode = "47683763";

			final var patron = createPatron(randomUUID(), barcode);

			mockFolioFixture.mockGetUsersWithQuery("barcode", barcode);

			// Act
			final var exception = assertThrows(
				VirtualPatronNotFound.class,
				() -> singleValueFrom(client.findVirtualPatron(patron)));

			// Assert
			assertThat(exception, hasMessage(
				"Virtual Patron Not Found"));
		}

		@Test
		void findVirtualPatronShouldFailWhenPatronTypeMappingIsMissing() {
			// Arrange
			final var barcode = "34746725";

			final var patron = createPatron(randomUUID(), barcode);

			mockFolioFixture.mockGetUsersWithQuery("barcode", barcode, User.builder()
				.patronGroupName("unknown")
				.barcode(barcode)
				.build());

			// Act
			final var exception = assertThrows(
				NoPatronTypeMappingFoundException.class,
				() -> singleValueFrom(client.findVirtualPatron(patron)));

			// Assert
			assertThat(exception, hasMessage(
				"Unable to map patron type \"unknown\" on Host LMS: \"folio-lms-client-patron-tests\" to canonical value"));
		}

		@Test
		void findVirtualPatronShouldTolerateFindingUserWithMissingProperties() {
			// Arrange
			final var barcode = "7848675";

			final var patron = createPatron(randomUUID(), barcode);

			mockFolioFixture.mockGetUsersWithQuery("barcode", barcode, User.builder().build());

			// Act
			final var foundPatron = singleValueFrom(client.findVirtualPatron(patron));

			// Assert
			assertThat(foundPatron, allOf(
				notNullValue(),
				hasNoLocalIds(),
				hasNoLocalPatronType(),
				hasNoCanonicalPatronType(),
				hasNoLocalBarcodes(),
				hasNoHomeLibraryCode(),
				hasNoLocalNames(),
				isNotBlocked(),
				isActive()
			));
		}

		@Test
		void successfulPatronAuthentication() {
			// Arrange
			final var barcode = "4295753";
			final var patronGroupName = "undergraduate";

			referenceValueMappingFixture.definePatronTypeMapping(HOST_LMS_CODE,
				patronGroupName, "DCB", "canonical-patron-type");

			final var user = User.builder()
				.id("9c2e859d-e923-450d-85e3-b425cfa9f938")
				.patronGroupName(patronGroupName)
				.barcode(barcode)
				.personal(User.PersonalDetails.builder()
					.firstName("First")
					.lastName("Special Pin Test")
					.middleName("Middle")
					.build())
				.blocked(false)
				.build();

			mockFolioFixture.mockGetUsersWithQuery("barcode", barcode, user);

			mockFolioFixture.mockPatronPinVerify("9c2e859d-e923-450d-85e3-b425cfa9f938");

			// Act
			final var verifiedPatron = singleValueFrom(client.patronAuth("BASIC/BARCODE+PIN", barcode, "1234"));

			// Assert
			assertThat(verifiedPatron, allOf(
				notNullValue(),
				hasLocalIds("9c2e859d-e923-450d-85e3-b425cfa9f938"),
				hasLocalPatronType(patronGroupName),
				hasCanonicalPatronType("canonical-patron-type"),
				hasLocalBarcodes("4295753"),
				hasNoHomeLibraryCode(),
				hasLocalNames("First", "Middle", "Special Pin Test"),
				isNotBlocked()
			));
		}

		@Test
		void aPinFolioRejectsIsARefusalRatherThanAFailure() {
			// Arrange
			final var barcode = "6730215";

			referenceValueMappingFixture.definePatronTypeMapping(HOST_LMS_CODE,
				"undergraduate", "DCB", "canonical-patron-type");

			mockFolioFixture.mockGetUsersWithQuery("barcode", barcode, User.builder()
				.id("4b0f8a8e-3c55-4d7e-9a9c-1f3e5c2b7d10")
				.patronGroupName("undergraduate")
				.barcode(barcode)
				.blocked(false)
				.build());

			mockFolioFixture.mockPatronPinVerify("4b0f8a8e-3c55-4d7e-9a9c-1f3e5c2b7d10", response().withStatusCode(422)
				.withBody(json("{\"code\":422,\"errorMessage\":\"PIN is invalid\"}")));

			// Act
			final var verifiedPatron = singleValueFrom(client.patronAuth("BASIC/BARCODE+PIN", barcode, "8642"));

			// Assert
			assertThat(verifiedPatron, is(nullValue()));
		}

		@Test
		void aFailedPinCheckDoesNotCarryThePinInItsDetails() {
			// Arrange
			final var barcode = "6730216";

			referenceValueMappingFixture.definePatronTypeMapping(HOST_LMS_CODE,
				"undergraduate", "DCB", "canonical-patron-type");

			mockFolioFixture.mockGetUsersWithQuery("barcode", barcode, User.builder()
				.id("8d1c2e3f-4a5b-4c6d-8e7f-9a0b1c2d3e4f")
				.patronGroupName("undergraduate")
				.barcode(barcode)
				.blocked(false)
				.build());

			mockFolioFixture.mockPatronPinVerify("8d1c2e3f-4a5b-4c6d-8e7f-9a0b1c2d3e4f", response().withStatusCode(500));

			// Act
			final var problem = assertThrows(UnexpectedHttpResponseProblem.class,
				() -> singleValueFrom(client.patronAuth("BASIC/BARCODE+PIN", barcode, "8642")));

			// Assert
			assertThat(problem, allOf(
				hasParameters(hasEntry(equalTo("requestUrl"), hasToString(containsString("patron-pin/verify")))),
				hasParameters(hasEntry(equalTo("requestBody"), hasToString(not(containsString("8642")))))
			));
		}

		@Test
		void successfullyGetPatronByUsername() {
			// Arrange
			final var username = "special-pin-test";
			final var patronGroupName = "undergraduate";

			referenceValueMappingFixture.definePatronTypeMapping(HOST_LMS_CODE,
				patronGroupName, "DCB", "canonical-patron-type");

			mockFolioFixture.mockGetUsersWithQuery("barcode", username, User.builder()
				.id("9c2e859d-e923-450d-85e3-b425cfa9f938")
				.patronGroupName(patronGroupName)
				.barcode("2093487")
				.username(username)
				.personal(User.PersonalDetails.builder()
					.firstName("First")
					.lastName("Special Pin Test")
					.middleName("Middle")
					.build())
				.build());

			// Act
			final var fetchedPatron = singleValueFrom(client.getPatronByUsername(username));

			// Assert
			assertThat(fetchedPatron, allOf(
				notNullValue(),
				hasLocalIds("9c2e859d-e923-450d-85e3-b425cfa9f938"),
				hasLocalPatronType(patronGroupName),
				hasCanonicalPatronType("canonical-patron-type"),
				hasLocalBarcodes("2093487"),
				hasNoHomeLibraryCode(),
				hasLocalNames("First", "Middle", "Special Pin Test"),
				isNotBlocked()
			));
		}

		@Test
		void successfullyGetPatronByLocalId() {
			// Arrange
			final var id = "9c2e859d-e923-450d-85e3-b425cfa9f938";
			final var patronGroupName = "undergraduate";

			referenceValueMappingFixture.definePatronTypeMapping(HOST_LMS_CODE,
				patronGroupName, "DCB", "canonical-patron-type");

			mockFolioFixture.mockGetUsersWithQuery("id", id, User.builder()
				.id("9c2e859d-e923-450d-85e3-b425cfa9f938")
				.patronGroupName(patronGroupName)
				.barcode("2093487")
				.personal(User.PersonalDetails.builder()
					.firstName("First")
					.lastName("Special Pin Test")
					.middleName("Middle")
					.build())
				.build());

			// Act
			final var fetchedPatron = singleValueFrom(client.getPatronByIdentifier(id));

			// Assert
			assertThat(fetchedPatron, allOf(
				notNullValue(),
				hasLocalIds("9c2e859d-e923-450d-85e3-b425cfa9f938"),
				hasLocalPatronType(patronGroupName),
				hasCanonicalPatronType("canonical-patron-type"),
				hasLocalBarcodes("2093487"),
				hasNoHomeLibraryCode(),
				hasLocalNames("First", "Middle", "Special Pin Test"),
				isNotBlocked()
			));
		}

		@Test
		void findVirtualPatronShouldFailWhenMultipleUsersFoundForBarcode() {
			// Arrange
			final var barcode = "6349673";

			final var patron = createPatron(randomUUID(), barcode);

			mockFolioFixture.mockGetUsersWithQuery("barcode", barcode,
				User.builder()
					.id(randomUUID().toString())
					.build(),
				User.builder()
					.id(randomUUID().toString())
					.build());

			// Act
			final var exception = assertThrows(MultipleVirtualPatronsFound.class, () ->
				singleValueFrom(client.findVirtualPatron(patron)));

			// Assert
			assertThat(exception, hasMessage(
				"Multiple Virtual Patrons Found: Multiple users found in Host LMS: \"folio-lms-client-patron-tests\" for query: \"barcode==\"6349673\"\""));
		}

		@Test
		void findVirtualPatronShouldFailWhenRequestingPatronHasNoBarcode() {
			// Arrange
			final var patronId = randomUUID();

			final var patron = createPatron(patronId, null);

			// Act
			final var exception = assertThrows(FailedToFindVirtualPatronException.class, () ->
				singleValueFrom(client.findVirtualPatron(patron)));

			// Assert
			assertThat(exception, hasMessage(
				"Cannot find virtual patron because requesting patron: \"" + patronId + "\" has no barcode"));
		}

		@Test
		void findVirtualPatronShouldFailWhenApiKeyIsInvalid(MockServerClient mockServerClient) {
			// Arrange
			final var barcode = "1227264";
			final var apiKey = "eyJzIjoidTBxaEZjWFd1YiIsInQiOiJpbnZhbGlkVGVuYW50IiwidSI6ImludmFsaWRVc2VyIn0=";

			final var mockInvalidFolioFixture = new MockFolioFixture(mockServerClient, "invalid-folio", apiKey);

			final var patron = createPatron(randomUUID(), barcode);

			hostLmsFixture.createFolioHostLms("INVALID-FOLIO", "https://invalid-folio",
				apiKey, "", "");

			mockInvalidFolioFixture.mockGetUsersWithQuery("barcode", barcode, response()
				.withStatusCode(401)
				.withBody(json(MockFolioFixture.ErrorResponse.builder()
					.code(401)
					.errorMessage("Cannot get system connection properties for user with name: invalidUser, for tenant: invalidTenant")
					.build())));

			// Act
			final var client = hostLmsFixture.createClient("INVALID-FOLIO");

			final var exception = assertThrows(InvalidApiKeyException.class, () ->
				singleValueFrom(client.findVirtualPatron(patron)));

			// Assert
			assertThat(exception, hasProperty("cause",
				instanceOf(HttpClientResponseException.class)));
		}

		@Test
		void createVirtualPatronShouldAlwaysReturnNewId() {
			// Arrange
			final var virtualPatronToCreate = org.olf.dcb.core.interaction.Patron.builder()
				.build();

			// Act
			final var firstGeneratedPatronId = singleValueFrom(client.createPatron(virtualPatronToCreate));
			final var secondGeneratedPatronId = singleValueFrom(client.createPatron(virtualPatronToCreate));

			// Assert
			assertThat("First patron ID should not be null",
				firstGeneratedPatronId, is(notNullValue()));

			assertThat("Second patron ID should not be null",
				secondGeneratedPatronId, is(notNullValue()));

			assertThat("Generated patron IDs should be different",
				firstGeneratedPatronId, not(equalToObject(secondGeneratedPatronId)));
		}

		@Test
		void updateVirtualPatronShouldSucceedWhenUserFoundById() {
			// Arrange
			final var localId = UUID.randomUUID().toString();
			final var barcode = "6847672185";
			final var patronGroupName = "undergraduate";

			referenceValueMappingFixture.definePatronTypeMapping(HOST_LMS_CODE,
				patronGroupName, "DCB", "canonical-patron-type");

			mockFolioFixture.mockGetUsersWithQuery("id", localId,
				User.builder()
					.id(localId)
					.patronGroupName(patronGroupName)
					.barcode(barcode)
					.personal(User.PersonalDetails.builder()
						.firstName("first name")
						.middleName("middle name")
						.lastName("last name")
						.preferredFirstName("preferred first name")
						.build())
					.build());

			// Act
			final var updatedPatron = singleValueFrom(client.updatePatron(localId, ""));

			// Assert
			assertThat(updatedPatron, allOf(
				is(notNullValue()),
				hasLocalIds(localId),
				hasLocalPatronType(patronGroupName),
				hasCanonicalPatronType("canonical-patron-type"),
				hasLocalBarcodes(barcode),
				hasNoHomeLibraryCode(),
				hasLocalNames("first name", "middle name", "last name")
			));
		}

		@Test
		void updateVirtualPatronShouldFailWhenNoUserIsFound() {
			// Arrange
			final var localId = UUID.randomUUID().toString();
			final var patronGroup = randomUUID().toString();

			referenceValueMappingFixture.definePatronTypeMapping(HOST_LMS_CODE,
				patronGroup, "DCB", "canonical-patron-type");

			mockFolioFixture.mockGetUsersWithQuery("id", localId);

			// Act
			final var exception = assertThrows(FailedToFindVirtualPatronException.class,
				() -> singleValueFrom(client.updatePatron(localId, patronGroup)));

			// Assert
			assertThat(exception, hasMessage(
				"Cannot find virtual patron because no local record was found with ID: \"" + localId
					+ "\" in Host LMS: \"folio-lms-client-patron-tests\""));
		}

		@Test
		void updateVirtualPatronShouldFailWhenMultipleUsersFound() {
			// Arrange
			final var localId = UUID.randomUUID().toString();
			final var patronGroup = randomUUID().toString();

			referenceValueMappingFixture.definePatronTypeMapping(HOST_LMS_CODE,
				patronGroup, "DCB", "canonical-patron-type");

			mockFolioFixture.mockGetUsersWithQuery("id", localId,
				User.builder()
					.id(randomUUID().toString())
					.build(),
				User.builder()
					.id(randomUUID().toString())
					.build());

			// Act
			final var exception = assertThrows(MultipleUsersFoundException.class,
				() -> singleValueFrom(client.updatePatron(localId, patronGroup)));

			// Assert
			assertThat(exception, hasMessage(
				"Multiple users found in Host LMS: \"folio-lms-client-patron-tests\" for query: \"id==\"" + localId + "\"\""));
		}

		private static Patron createPatron(UUID id, String localBarcode) {
			return Patron.builder()
				.id(id)
				.patronIdentities(List.of(
					PatronIdentity.builder()
						.homeIdentity(true)
						.localBarcode(localBarcode)
						.build()
				))
				.build();
		}
	}

	/** edge-dcb answers a status lookup for an unknown transaction 404 with a valid key, 401 without. */
	@Nested
	class ConsortialFolioHostLmsClientPingTests {
		private static final String HOST_LMS_CODE = "folio-ping-tests";
		private static final String API_KEY = "eyJzIjoic2FsdCIsInQiOiJ0ZW5hbnQiLCJ1IjoidXNlciJ9";

		@Inject
		private HostLmsFixture hostLmsFixture;

		private MockFolioFixture mockFolioFixture;

		@BeforeEach
		void beforeEach(MockServerClient mockServerClient) {
			mockServerClient.reset();
			hostLmsFixture.deleteAll();

			hostLmsFixture.createFolioHostLms(HOST_LMS_CODE, "https://fake-folio-ping", API_KEY, "", "");

			mockFolioFixture = new MockFolioFixture(mockServerClient, "fake-folio-ping", API_KEY);
		}

		@Test
		void shouldBeOkWhenEdgeDcbAcceptsTheKeyAndDoesNotKnowTheTransaction() {
			mockFolioFixture.mockGetAnyTransactionStatus(response().withStatusCode(404));

			final var response = ping();

			assertThat(response.getStatus(), is(PingResponse.OK));
			assertThat(response.getVersionInfo(), is("FOLIO edge-dcb"));
		}

		@Test
		void shouldSayTheKeyWasRefusedWhenEdgeDcbAnswersUnauthorised() {
			mockFolioFixture.mockGetAnyTransactionStatus(response().withStatusCode(401));

			final var response = ping();

			assertThat(response.getStatus(), is(PingResponse.ERROR));
			assertThat(response.getAdditional(), is("edge-dcb refused the API key"));
		}

		private PingResponse ping() {
			return singleValueFrom(hostLmsFixture.createClient(HOST_LMS_CODE).ping());
		}
	}

	@Nested
	class ConsortialFolioHostLmsClientRequestAtBorrowingAgencyTests {
		private static final String HOST_LMS_CODE = "folio-borrowing-request-tests";
		private static final String PICKUP_HOST_LMS_CODE = "pickup-host-lms";

		@Inject
		private HostLmsFixture hostLmsFixture;
		@Inject
		private ReferenceValueMappingFixture referenceValueMappingFixture;
		@Inject
		private AgencyFixture agencyFixture;

		private MockFolioFixture mockFolioFixture;

		@BeforeEach
		void beforeEach(MockServerClient mockServerClient) {
			final var API_KEY = "eyJzIjoic2FsdCIsInQiOiJ0ZW5hbnQiLCJ1IjoidXNlciJ9";

			hostLmsFixture.deleteAll();

			hostLmsFixture.createFolioHostLms(HOST_LMS_CODE, "https://fake-folio",
				API_KEY, "", "");

			hostLmsFixture.createFolioHostLms(PICKUP_HOST_LMS_CODE,
				"https://fake-pickup-folio", "", "", "");

			mockFolioFixture = new MockFolioFixture(mockServerClient, "fake-folio", API_KEY);
		}


		@Test
		void shouldPlaceBorrowingPickupRequestSuccessfully() {
			// Arrange
			final var patronId = randomUUID().toString();
			// we expect the barcode to be a toString list
			final var patronBarcode =  "[67129553]";
			final var pickupLocation = Location.builder().localId(randomUUID().toString()).build();
			final var supplyingAgencyCode = "supplying-agency";
			final var supplyingLocalItemId = "supplying-item-id";
			final var itemId = dnsUUID(supplyingAgencyCode + ":" + supplyingLocalItemId).toString();

			mockFolioFixture.mockCreateTransaction(CreateTransactionResponse.builder()
				.status("CREATED")
				.build());

	    referenceValueMappingFixture.defineMapping("DCB", "ItemType", "canonical", HOST_LMS_CODE, "ItemType", "book");

			referenceValueMappingFixture.defineLocalToCanonicalItemTypeMapping(HOST_LMS_CODE, "book", "canonical");

			// Act
			final var client = hostLmsFixture.createClient(HOST_LMS_CODE);

			final var placedRequest = singleValueFrom(client.placeHoldRequestAtBorrowingAgency(
					PlaceHoldRequestParameters.builder()
						.title("title")
						.supplyingLocalItemBarcode("supplying-item-barcode")
						.canonicalItemType("canonical")
						.supplyingLocalItemId(supplyingLocalItemId)
						.supplyingAgencyCode(supplyingAgencyCode)
						.localPatronId(patronId)
						.localPatronBarcode(patronBarcode)
						.pickupLocation(pickupLocation)
						.build()));

			// Assert
			assertThat("Placed request is not null", placedRequest, is(notNullValue()));
			assertThat("Should be transaction ID but cannot be explicit",
				placedRequest, LocalRequestMatchers.hasLocalId());

			assertThat(placedRequest, hasLocalStatus(HOLD_PLACED));

			mockFolioFixture.verifyCreateTransaction(CreateTransactionRequest.builder()
				.role("BORROWING-PICKUP")
				.item(CreateTransactionRequest.Item.builder()
					.id(itemId)
					.title("title")
					.barcode("supplying-item-barcode")
					.materialType("book")
					.lendingLibraryCode("supplying-agency")
					.build())
				.patron(CreateTransactionRequest.Patron.builder()
					.id(patronId)
					.barcode("67129553")
					.build())
				.pickup(CreateTransactionRequest.Pickup.builder()
					.servicePointId(pickupLocation.getLocalId())
					.build())
				.build());
		}

		@Test
		void aPlacementAfterACancelledTransactionForTheSameRequestAndCopyOpensANewOne() {
			final var parameters = PlaceHoldRequestParameters.builder()
				.title("title")
				.supplyingLocalItemBarcode("supplying-item-barcode")
				.canonicalItemType("canonical")
				.supplyingLocalItemId("supplying-item-id")
				.supplyingAgencyCode("supplying-agency")
				.localPatronId(randomUUID().toString())
				.localPatronBarcode("[67129553]")
				.pickupLocation(Location.builder().localId(randomUUID().toString()).build())
				.patronRequestId(randomUUID().toString())
				.build();

			// The earlier transaction for this request and copy, whatever its id
			mockFolioFixture.mockGetAnyTransactionStatusOnce("CANCELLED");
			mockFolioFixture.mockCreateTransaction(CreateTransactionResponse.builder().status("CREATED").build());
			referenceValueMappingFixture.defineMapping("DCB", "ItemType", "canonical", HOST_LMS_CODE, "ItemType", "book");
			referenceValueMappingFixture.defineLocalToCanonicalItemTypeMapping(HOST_LMS_CODE, "book", "canonical");

			final var client = hostLmsFixture.createClient(HOST_LMS_CODE);

			final var placedRequest = singleValueFrom(client.placeHoldRequestAtBorrowingAgency(parameters));

			assertThat(placedRequest, allOf(
				hasLocalStatus(HOLD_PLACED),
				not(hasRawLocalStatus("CANCELLED"))));

			mockFolioFixture.verifyCreateTransaction(placedRequest.getLocalId());
		}

		@Test
		void shouldNotCallABorrowingRequestPolicyRefusalASupplierRefusal() {
			// Arrange: the borrowing tenant's own request policy refuses the virtual item's Hold
			mockFolioFixture.mockCreateTransaction(response()
				.withStatusCode(422)
				.withBody(json(ConsortialFolioHostLmsClient.ValidationError.builder()
					.errors(List.of(ConsortialFolioHostLmsClient.ValidationError.Error.builder()
						.message("[422 Unprocessable Entity] during [POST] to [http://circulation/requests] "
							+ "[CirculationClient#createRequest(CirculationRequest)]: [{\n  \"errors\" : [ {\n"
							+ "    \"message\" : \"Hold requests are not allowed for this patron and item combination\",\n"
							+ "    \"parameters\" : [ {\n      \"key\" : \"requestType\",\n      \"value\" : \"Hold\"\n    } ],\n"
							+ "    \"code\" : \"REQUEST_NOT_ALLOWED_FOR_PATRON_ITEM_COMBINATION\"\n  } ]\n}]")
						.type("-1")
						.code("VALIDATION_ERROR")
						.build()))
					.build())));

			referenceValueMappingFixture.defineMapping("DCB", "ItemType", "canonical", HOST_LMS_CODE, "ItemType", "book");

			// Act
			final var client = hostLmsFixture.createClient(HOST_LMS_CODE);

			final var problem = assertThrows(CannotPlaceRequestProblem.class,
				() -> singleValueFrom(client.placeHoldRequestAtBorrowingAgency(
					PlaceHoldRequestParameters.builder()
						.title("title")
						.supplyingLocalItemBarcode("supplying-item-barcode")
						.canonicalItemType("canonical")
						.supplyingLocalItemId("supplying-item-id")
						.supplyingAgencyCode("supplying-agency")
						.localPatronId(randomUUID().toString())
						.localPatronBarcode("[67129553]")
						.pickupLocation(Location.builder().localId(randomUUID().toString()).build())
						.build())));

			// Assert: a borrowing transaction sends no patron group, so the refusal cannot name one
			assertThat(problem, not(instanceOf(SupplierRefusedRequestProblem.class)));
			assertThat(problem, not(instanceOf(SupplierRefusedRequestProblem.class)));
			assertThat(problem, hasTitle("Cannot Place Request in Host LMS \"%s\"".formatted(HOST_LMS_CODE)));
			assertThat(problem, hasDetail(
				"%s's request policy does not allow a Hold request for patron group \"unknown\" on this item"
					.formatted(HOST_LMS_CODE)));
			assertThat(problem, hasResponseStatusCode(422));
		}

		@Test
		void shouldPlaceBorrowingRequestSuccessfully() {
			// Arrange
			final var patronId = randomUUID().toString();
			// we expect the barcode to be a toString list
			final var patronBarcode =  "[67129553]";
			final var supplyingAgencyCode = "supplying-agency";
			final var supplyingLocalItemId = "supplying-item-id";
			final var itemId = dnsUUID(supplyingAgencyCode + ":" + supplyingLocalItemId).toString();

			mockFolioFixture.mockCreateTransaction(CreateTransactionResponse.builder()
				.status("CREATED")
				.build());

			referenceValueMappingFixture.defineMapping("DCB", "ItemType", "canonical", HOST_LMS_CODE, "ItemType", "book");

			referenceValueMappingFixture.defineLocalToCanonicalItemTypeMapping(HOST_LMS_CODE, "book", "canonical");

			final var pickupAgency = definePickupAgency();
			final var pickupLibrary = definePickupLibrary();
			final var pickupLocation = definePickupLocation();

			// Act
			final var client = hostLmsFixture.createClient(HOST_LMS_CODE);

			final var placedRequest = singleValueFrom(client.placeHoldRequestAtBorrowingAgency(
				PlaceHoldRequestParameters.builder()
					.title("title")
					.supplyingLocalItemBarcode("supplying-item-barcode")
					.canonicalItemType("canonical")
					.supplyingLocalItemId(supplyingLocalItemId)
					.supplyingAgencyCode(supplyingAgencyCode)
					.localPatronId(patronId)
					.localPatronBarcode(patronBarcode)
					.pickupAgency(pickupAgency)
					.pickupLocation(pickupLocation)
					.pickupLibrary(pickupLibrary)
					.activeWorkflow(PICKUP_ANYWHERE_WORKFLOW)
					.build()));

			// Assert
			assertThat("Placed request is not null", placedRequest, is(notNullValue()));
			assertThat("Should be transaction ID but cannot be explicit",
				placedRequest, LocalRequestMatchers.hasLocalId());

			assertThat(placedRequest, hasLocalStatus(HOLD_PLACED));

			mockFolioFixture.verifyCreateTransaction(CreateTransactionRequest.builder()
				.role("BORROWER")
				.item(CreateTransactionRequest.Item.builder()
					.id(itemId)
					.title("title")
					.barcode("supplying-item-barcode")
					.materialType("book")
					.build())
				.patron(CreateTransactionRequest.Patron.builder()
					.id(patronId)
					.barcode("67129553")
					.build())
				.pickup(CreateTransactionRequest.Pickup.builder()
					.servicePointId(dnsUUID("FolioServicePoint:" + pickupAgency.getCode()).toString())
					.servicePointName("PrintLabel")
					.libraryCode("LibAbbrName")
					.build())
				.build());
		}

		@Test
		void shouldPlaceLocalAgencyRequestSuccessfully() {
			// Arrange
			final var patronId = randomUUID().toString();

			final var patronBarcode =  "83726524";
			final var pickupLocation = Location.builder().localId(randomUUID().toString()).build();
			final var itemId = randomUUID().toString();
			final var itemBarcode = "72646456";

			mockFolioFixture.mockCreateTransaction(CreateTransactionResponse.builder()
				.status("CREATED")
				.build());

			// Act
			final var client = hostLmsFixture.createClient(HOST_LMS_CODE);

			final var placedRequest = singleValueFrom(client.placeHoldRequestAtLocalAgency(
				PlaceHoldRequestParameters.builder()
					.localPatronId(patronId)
					// we expect the barcode to be a toString list
					.localPatronBarcode("[%s]".formatted(patronBarcode))
					.supplyingLocalItemId(itemId)
					.supplyingLocalItemBarcode(itemBarcode)
					.pickupLocation(pickupLocation)
					.build()));

			// Assert
			assertThat("Placed request is not null", placedRequest, is(notNullValue()));

			assertThat("Should be transaction ID but cannot check as generated internally",
				placedRequest, LocalRequestMatchers.hasLocalId());

			assertThat(placedRequest, allOf(
				hasLocalStatus(HOLD_PLACED),
				hasRawLocalStatus("CREATED")
			));

			mockFolioFixture.verifyCreateTransaction(CreateTransactionRequest.builder()
				.role("BORROWING-PICKUP")
				.selfBorrowing(true)
				.item(CreateTransactionRequest.Item.builder()
					.id(itemId)
					.barcode(itemBarcode)
					.build())
				.patron(CreateTransactionRequest.Patron.builder()
					.id(patronId)
					.barcode(patronBarcode)
					.build())
				.pickup(CreateTransactionRequest.Pickup.builder()
					.servicePointId(pickupLocation.getLocalId())
					.build())
				.build());
		}

		@ParameterizedTest
		@NullAndEmptySource
		void shouldFailWhenAnyOfTheExtendedPlaceHoldRequestParametersAreNullOrEmpty(String parameterValue) {
			// Arrange
			final var patronId = randomUUID().toString();
			final var patronBarcode = "67129553";
			final var pickupLocationCode = randomUUID().toString();
			final var supplyingAgencyCode = "supplying-agency";
			final var supplyingLocalItemId = "supplying-item-id";

			// Act
			final var client = hostLmsFixture.createClient(HOST_LMS_CODE);

			final var exception = assertThrows(MissingParameterException.class,
				() -> singleValueFrom(client.placeHoldRequestAtBorrowingAgency(
					PlaceHoldRequestParameters.builder()
						.title("title")
						.canonicalItemType("canonical")
						.supplyingLocalItemId(supplyingLocalItemId)
						.supplyingLocalItemBarcode(parameterValue)
						.supplyingAgencyCode(supplyingAgencyCode)
						.localPatronId(patronId)
						.localPatronBarcode(patronBarcode)
						.pickupLocationCode(pickupLocationCode)
						.build())));

			// Assert
			assertThat(exception, hasMessage("Supplying local item barcode is missing."));
		}

		private DataAgency definePickupAgency() {
			return agencyFixture.defineAgency("pickup-agency",
				"Pickup Agency", hostLmsFixture.findByCode(PICKUP_HOST_LMS_CODE));
		}

		private Library definePickupLibrary() {
			return Library.builder()
				.abbreviatedName("LibAbbrName")
				.build();
		}

		private Location definePickupLocation() {
			return Location.builder()
				.printLabel("PrintLabel")
				.build();

		}
	}

	@Nested
	class ConsortialFolioHostLmsClientRequestAtPickupAgencyTests {
		private static final String HOST_LMS_CODE = "folio-pickup-request-tests";
		private static final String PICKUP_HOST_LMS_CODE = "pickup-host-lms";

		@Inject
		private HostLmsFixture hostLmsFixture;
		@Inject
		private ReferenceValueMappingFixture referenceValueMappingFixture;

		private MockFolioFixture mockFolioFixture;

		@BeforeEach
		void beforeEach(MockServerClient mockServerClient) {
			final var API_KEY = "eyJzIjoic2FsdCIsInQiOiJ0ZW5hbnQiLCJ1IjoidXNlciIsInQiOiJzdHJpbmctY29ud";

			hostLmsFixture.deleteAll();

			hostLmsFixture.createFolioHostLms(HOST_LMS_CODE, "https://fake-folio",
				API_KEY, "", "");

			hostLmsFixture.createFolioHostLms(PICKUP_HOST_LMS_CODE,
				"https://fake-pickup-folio", "", "", "");

			mockFolioFixture = new MockFolioFixture(mockServerClient, "fake-folio", API_KEY);
		}

		@Test
		void shouldNameAPickupRequestPolicyRefusalWithoutCallingItASupplierRefusal() {
			// Arrange: the pickup tenant's own request policy refuses the virtual item's Hold
			mockFolioFixture.mockCreateTransaction(response()
				.withStatusCode(422)
				.withBody(json(ConsortialFolioHostLmsClient.ValidationError.builder()
					.errors(List.of(ConsortialFolioHostLmsClient.ValidationError.Error.builder()
						.message("[422 Unprocessable Entity] during [POST] to [http://circulation/requests] "
							+ "[CirculationClient#createRequest(CirculationRequest)]: [{\n  \"errors\" : [ {\n"
							+ "    \"message\" : \"Hold requests are not allowed for this patron and item combination\",\n"
							+ "    \"parameters\" : [ {\n      \"key\" : \"requestType\",\n      \"value\" : \"Hold\"\n    } ],\n"
							+ "    \"code\" : \"REQUEST_NOT_ALLOWED_FOR_PATRON_ITEM_COMBINATION\"\n  } ]\n}]")
						.type("-1")
						.code("VALIDATION_ERROR")
						.build()))
					.build())));

			referenceValueMappingFixture.defineMapping("DCB", "ItemType", "canonical", HOST_LMS_CODE, "ItemType", "book");

			// Act
			final var client = hostLmsFixture.createClient(HOST_LMS_CODE);

			final var problem = assertThrows(CannotPlaceRequestProblem.class,
				() -> singleValueFrom(client.placeHoldRequestAtPickupAgency(
					PlaceHoldRequestParameters.builder()
						.title("title")
						.supplyingLocalItemBarcode("supplying-item-barcode")
						.canonicalItemType("canonical")
						.supplyingLocalItemId("supplying-item-id")
						.supplyingAgencyCode("supplying-agency")
						.localPatronId(UUID.randomUUID().toString())
						.localPatronBarcode("[67129553]")
						.localPatronType("undergrad")
						.pickupLocation(Location.builder().localId(UUID.randomUUID().toString()).build())
						.build())));

			// Assert
			assertThat(problem, not(instanceOf(SupplierRefusedRequestProblem.class)));
			assertThat(problem, not(instanceOf(SupplierRefusedRequestProblem.class)));
			assertThat(problem, hasDetail(
				"%s's request policy does not allow a Hold request for patron group \"undergrad\" on this item"
					.formatted(HOST_LMS_CODE)));
			assertThat(problem, hasResponseStatusCode(422));
		}

		@Test
		void shouldPlacePickupRequestSuccessfully() {
			// Arrange
			final var patronId = UUID.randomUUID().toString();
			// we expect the barcode to be a toString list
			final var patronBarcode =  "[67129553]";
			final var supplyingAgencyCode = "supplying-agency";
			final var supplyingLocalItemId = "supplying-item-id";
			final var itemId = dnsUUID(supplyingAgencyCode + ":" + supplyingLocalItemId).toString();
			final var pickupLocation = Location.builder().localId(UUID.randomUUID().toString()).build();

			mockFolioFixture.mockCreateTransaction(CreateTransactionResponse.builder()
				.status("CREATED")
				.build());

			referenceValueMappingFixture.defineMapping("DCB", "ItemType", "canonical", HOST_LMS_CODE, "ItemType", "book");

			referenceValueMappingFixture.defineLocalToCanonicalItemTypeMapping(HOST_LMS_CODE, "book", "canonical");

			// Act
			final var client = hostLmsFixture.createClient(HOST_LMS_CODE);

			final var placedRequest = singleValueFrom(client.placeHoldRequestAtPickupAgency(
				PlaceHoldRequestParameters.builder()
					.title("title")
					.supplyingLocalItemBarcode("supplying-item-barcode")
					.canonicalItemType("canonical")
					.supplyingLocalItemId(supplyingLocalItemId)
					.supplyingAgencyCode(supplyingAgencyCode)
					.localPatronId(patronId)
					.localPatronBarcode(patronBarcode)
					.localPatronType("undergrad")
					.pickupLocation(pickupLocation)
					.build()));

			// Assert
			assertThat("Placed request is not null", placedRequest, is(notNullValue()));
			assertThat("Should be transaction ID but cannot be explicit",
				placedRequest, LocalRequestMatchers.hasLocalId());

			assertThat(placedRequest, hasLocalStatus(HOLD_PLACED));

			mockFolioFixture.verifyCreateTransaction(CreateTransactionRequest.builder()
				.role("PICKUP")
				.item(CreateTransactionRequest.Item.builder()
					.id(itemId)
					.title("title")
					.barcode("supplying-item-barcode")
					.materialType("book")
					.build())
				.patron(CreateTransactionRequest.Patron.builder()
					.id(patronId)
					.barcode("67129553")
					.group("undergrad")
					.build())
				.pickup(CreateTransactionRequest.Pickup.builder()
					.servicePointId(pickupLocation.getLocalId())
					.build())
				.build());
		}
	}

	@Nested
	class ConsortialFolioHostLmsClientRequestAtSupplyingAgencyTests {
		private static final String SUPPLYING_HOST_LMS_CODE = "folio-supplying-host-lms";
		private static final String PICKUP_HOST_LMS_CODE = "pickup-host-lms";

		@Inject
		private HostLmsFixture hostLmsFixture;
		@Inject
		private AgencyFixture agencyFixture;

		private MockFolioFixture mockFolioFixture;

		@BeforeEach
		void beforeEach(MockServerClient mockServerClient) {
			final var API_KEY = "eyJzIjoic2FsdCIsInQiOiJ0ZW5hbnQiLCJ1IjoidXNlciJ9";

			hostLmsFixture.deleteAll();
			agencyFixture.deleteAll();

			hostLmsFixture.createFolioHostLms(SUPPLYING_HOST_LMS_CODE, "https://fake-folio",
				API_KEY, "", "");

			hostLmsFixture.createFolioHostLms(PICKUP_HOST_LMS_CODE,
				"https://fake-pickup-folio", "", "", "");

			mockFolioFixture = new MockFolioFixture(mockServerClient, "fake-folio", API_KEY);
		}


		@Test
		void shouldPlaceRequestSuccessfully() {
			// Arrange
			final var itemId = randomUUID().toString();
			final var itemBarcode = "68526614";

			final var patronId = randomUUID().toString();
			final var patronBarcode = "67129553";

			mockFolioFixture.mockCreateTransaction(CreateTransactionResponse.builder()
				.status("CREATED")
				.build());

			final var pickupAgency = definePickupAgency();
			final var pickupLibrary = definePickupLibrary();
			final var pickupLocation = definePickupLocation();

			// Act
			final var client = hostLmsFixture.createClient(SUPPLYING_HOST_LMS_CODE);

			final var placedRequest = singleValueFrom(client.placeHoldRequestAtSupplyingAgency(
					PlaceHoldRequestParameters.builder()
						.localItemId(itemId)
						.localItemBarcode(itemBarcode)
						.localPatronId(patronId)
						.localPatronBarcode(patronBarcode)
						.localPatronType("undergrad")
						.pickupAgency(pickupAgency)
						.pickupLocation(pickupLocation)
						.pickupLibrary(pickupLibrary)
						.build()));

			// Assert
			assertThat("Placed request is not null", placedRequest, is(notNullValue()));
			assertThat("Should be transaction ID but cannot be explicit",
				placedRequest, LocalRequestMatchers.hasLocalId());

			assertThat(placedRequest, hasLocalStatus(HOLD_CONFIRMED));

			mockFolioFixture.verifyCreateTransaction(CreateTransactionRequest.builder()
				.role("LENDER")
				.item(CreateTransactionRequest.Item.builder()
					.id(itemId)
					.barcode(itemBarcode)
					.build())
				.patron(CreateTransactionRequest.Patron.builder()
					.id(patronId)
					.barcode(patronBarcode)
					.group("undergrad")
					.build())
				.pickup(CreateTransactionRequest.Pickup.builder()
					.servicePointId(dnsUUID("FolioServicePoint:" + pickupAgency.getCode()).toString())
					.servicePointName("PrintLabel")
					.libraryCode("LibAbbrName")
					.build())
				.build());
		}

		@Test
		void shouldFailWhenTransactionCreationReturnsValidationError() {
			// Arrange
			mockFolioFixture.mockCreateTransaction(response()
				.withStatusCode(422)
				.withBody(json(ConsortialFolioHostLmsClient.ValidationError.builder()
					.errors(List.of(ConsortialFolioHostLmsClient.ValidationError.Error.builder()
						.message("Something went wrong")
						.type("-1")
						.code("VALIDATION_ERROR")
						.build()))
					.build())));

			final var pickupAgency = definePickupAgency();

			// Act
			final var client = hostLmsFixture.createClient(SUPPLYING_HOST_LMS_CODE);

			final var problem = assertThrows(CannotPlaceRequestProblem.class,
				() -> singleValueFrom(client.placeHoldRequestAtSupplyingAgency(
					PlaceHoldRequestParameters.builder()
						.localItemId(randomUUID().toString())
						.localItemBarcode("6736583")
						.localPatronId(randomUUID().toString())
						.localPatronBarcode("8847474")
						.localPatronType("undergrad")
						.pickupAgency(pickupAgency)
						.build())));

			// Assert
			assertThat(problem, allOf(
				hasTitle("Cannot Place Request in Host LMS \"%s\"".formatted(SUPPLYING_HOST_LMS_CODE)),
				hasDetail("Something went wrong"),
				hasResponseStatusCode(422)
			));
		}

		@Test
		void shouldNameARequestPolicyRefusalAndItsFacts() {
			// Arrange: mod-dcb wraps mod-circulation's refusal as text, as a FOLIO 7 tenant answers
			mockFolioFixture.mockCreateTransaction(response()
				.withStatusCode(422)
				.withBody(json(ConsortialFolioHostLmsClient.ValidationError.builder()
					.errors(List.of(ConsortialFolioHostLmsClient.ValidationError.Error.builder()
						.message("[422 Unprocessable Entity] during [POST] to [http://circulation/requests] "
							+ "[CirculationClient#createRequest(CirculationRequest)]: [{\n  \"errors\" : [ {\n"
							+ "    \"message\" : \"Hold requests are not allowed for this patron and item combination\",\n"
							+ "    \"parameters\" : [ {\n      \"key\" : \"requestType\",\n      \"value\" : \"Hold\"\n    } ],\n"
							+ "    \"code\" : \"REQUEST_NOT_ALLOWED_FOR_PATRON_ITEM_COMBINATION\"\n  } ]\n}]")
						.type("-1")
						.code("VALIDATION_ERROR")
						.build()))
					.build())));

			final var pickupAgency = definePickupAgency();

			// Act
			final var client = hostLmsFixture.createClient(SUPPLYING_HOST_LMS_CODE);

			final var problem = assertThrows(SupplierRefusedRequestProblem.class,
				() -> singleValueFrom(client.placeHoldRequestAtSupplyingAgency(
					PlaceHoldRequestParameters.builder()
						.localItemId(randomUUID().toString())
						.localItemBarcode("6736583")
						.localPatronId(randomUUID().toString())
						.localPatronBarcode("8847474")
						.localPatronType("DCB patrons")
						.pickupAgency(pickupAgency)
						.build())));

			// Assert: the title names the library and the cause; the detail keeps FOLIO's own answer
			assertThat(problem, allOf(
				hasTitle(("%s's request policy does not allow a Hold request for patron group \"DCB patrons\" on this item")
					.formatted(SUPPLYING_HOST_LMS_CODE)),
				hasProperty("detail", containsString("REQUEST_NOT_ALLOWED_FOR_PATRON_ITEM_COMBINATION")),
				hasResponseStatusCode(422)
			));

			assertThat(problem.getHostLmsCode(), is(SUPPLYING_HOST_LMS_CODE));
		}

		@Test
		void shouldFailWhenTransactionCreationReturnsNotFoundError() {
			// Arrange
			mockFolioFixture.mockCreateTransaction(response()
				.withStatusCode(404)
				.withBody(json(ConsortialFolioHostLmsClient.ValidationError.builder()
					.errors(List.of(ConsortialFolioHostLmsClient.ValidationError.Error.builder()
						.message("Patron group not found with name unknown group")
						.type("-1")
						.code("NOT_FOUND_ERROR")
						.build()))
					.build())));

			final var pickupAgency = definePickupAgency();

			// Act
			final var client = hostLmsFixture.createClient(SUPPLYING_HOST_LMS_CODE);

			final var problem = assertThrows(CannotPlaceRequestProblem.class,
				() -> singleValueFrom(client.placeHoldRequestAtSupplyingAgency(
					PlaceHoldRequestParameters.builder()
						.localItemId(randomUUID().toString())
						.localItemBarcode("4759385")
						.localPatronId(randomUUID().toString())
						.localPatronBarcode("2365865")
						.localPatronType("undergrad")
						.pickupAgency(pickupAgency)
						.build())));

			log.debug("Problem Parameters {}", problem.getParameters());

			// Assert
			assertThat(problem, allOf(
				hasTitle("Cannot Place Request in Host LMS \"%s\"".formatted(SUPPLYING_HOST_LMS_CODE)),
				hasDetail("Patron group not found with name unknown group"),
				hasResponseStatusCode(404)
			));
		}

		@Test
		void shouldFailWhenTransactionCreationReturnsUnauthorised() {
			// Arrange
			mockFolioFixture.mockCreateTransaction(response()
				.withStatusCode(401)
				.withBody(json(ConsortialFolioHostLmsClient.TransactionUnauthorisedResponse.builder()
					.timestamp("2024-01-17T17:07:26.251+00:00")
					.status(401)
					.error("Unauthorized")
					// The transaction ID in this path is an example
					// it won't be the same as generated by the code running for this test
					.path("/dcbService/transactions/9fc11ffd-3c07-4b75-a6db-045127c43dc1")
					.build())));

			final var pickupAgency = definePickupAgency();

			// Act
			final var client = hostLmsFixture.createClient(SUPPLYING_HOST_LMS_CODE);

			final var exception = assertThrows(InvalidApiKeyException.class,
				() -> singleValueFrom(client.placeHoldRequestAtSupplyingAgency(
					PlaceHoldRequestParameters.builder()
						.localItemId(randomUUID().toString())
						.localItemBarcode("7837315")
						.localPatronId(randomUUID().toString())
						.localPatronBarcode("5486193")
						.localPatronType("undergrad")
						.pickupAgency(pickupAgency)
						.build())));

			// Assert
			assertThat(exception, hasProperty("cause",
				instanceOf(HttpClientResponseException.class)));
		}

		@Test
		void shouldFailWhenTransactionCreationReturnsUnexpectedHttpResponse() {
			// Arrange
			mockFolioFixture.mockCreateTransaction(response()
				.withStatusCode(400)
				// This is a made up body that is only intended to demonstrate how it's captured
				.withBody(json(Map.of("message", "something went wrong"))));

			final var pickupAgency = definePickupAgency();

			// Act
			final var client = hostLmsFixture.createClient(SUPPLYING_HOST_LMS_CODE);

			final var problem = assertThrows(UnexpectedHttpResponseProblem.class,
				() -> singleValueFrom(client.placeHoldRequestAtSupplyingAgency(
					PlaceHoldRequestParameters.builder()
						.localItemId(randomUUID().toString())
						.localItemBarcode("46397196")
						.localPatronId(randomUUID().toString())
						.localPatronBarcode("9265614")
						.localPatronType("undergrad")
						.pickupAgency(pickupAgency)
						.build())));

			// Assert
			assertThat(problem, allOf(
				hasMessageForHostLms(SUPPLYING_HOST_LMS_CODE),
				hasResponseStatusCode(400),
				hasJsonResponseBodyProperty("message", "something went wrong")
			));
		}

		@Test
		void shouldRenewItemSuccessfully() {
			// Arrange
			final var localTransactionId = randomUUID().toString();

			mockFolioFixture.mockRenewTransaction(localTransactionId,
				TransactionStatus.builder().status("ITEM_CHECKED_OUT").build());

			final var localItemId = randomUUID().toString();
			final var localItemBarcode = "1357921";
			final var localPatronId = randomUUID().toString();
			final var localPatronBarcode = "6543219";

			final var hostLmsRenewal = HostLmsRenewal.builder()
				.localRequestId(localTransactionId)
				.localItemId(localItemId)
				.localPatronId(localPatronId)
				.localItemBarcode(localItemBarcode)
				.localPatronBarcode(localPatronBarcode)
				.build();

			// Act
			final var client = hostLmsFixture.createClient(SUPPLYING_HOST_LMS_CODE);

			final var response = singleValueFrom(client.renew(hostLmsRenewal));

			// Assert
			mockFolioFixture.verifyRenewTransaction(localTransactionId);

			assertThat("Should echo back renewal parameters", response, allOf(
				notNullValue(),
				hasProperty("localItemId", is(localItemId)),
				hasProperty("localItemBarcode", is(localItemBarcode)),
				hasProperty("localPatronId", is(localPatronId)),
				hasProperty("localPatronBarcode", is(localPatronBarcode))
			));
		}

		@Test
		void shouldFailToRenewWhenNoRequestIdProvided() {
			// Arrange
			final var hostLmsRenewal = HostLmsRenewal.builder()
				.localRequestId(null)
				.localItemId(randomUUID().toString())
				.localItemBarcode("0583763")
				.localPatronId(randomUUID().toString())
				.localPatronBarcode("20457275")
				.build();

			// Act
			final var client = hostLmsFixture.createClient(SUPPLYING_HOST_LMS_CODE);

			final var error = assertThrows(RuntimeException.class,
				() -> singleValueFrom(client.renew(hostLmsRenewal)));

			// Assert
			assertThat(error, allOf(
				notNullValue(),
				hasMessage("Cannot renew transaction without a transaction ID")
			));
		}

		@Test
		void shouldFailRenewalWhenUnexpectedHttpResponseIsReturned() {
			final var localTransactionId = randomUUID().toString();

			mockFolioFixture.mockRenewTransaction(localTransactionId, response()
				.withStatusCode(400)
				// This is a made up body that is only intended to demonstrate how it's captured
				.withBody(json(Map.of("message", "something went wrong"))));

			// Act
			final var client = hostLmsFixture.createClient(SUPPLYING_HOST_LMS_CODE);

			final var problem = assertThrows(UnexpectedHttpResponseProblem.class,
				() -> singleValueFrom(client.renew(HostLmsRenewal.builder()
					.localRequestId(localTransactionId)
					.localItemId(randomUUID().toString())
					.localItemBarcode("19473645")
					.localPatronId(randomUUID().toString())
					.localPatronBarcode("57663652")
					.build())));

			// Assert
			assertThat(problem, allOf(
				hasMessageForHostLms(SUPPLYING_HOST_LMS_CODE),
				hasResponseStatusCode(400),
				hasJsonResponseBodyProperty("message", "something went wrong")
			));
		}

		private DataAgency definePickupAgency() {
			return agencyFixture.defineAgency("pickup-agency",
				"Pickup Agency", hostLmsFixture.findByCode(PICKUP_HOST_LMS_CODE));
		}

		private Library definePickupLibrary() {
			return Library.builder()
				.abbreviatedName("LibAbbrName")
				.build();
		}

		private Location definePickupLocation() {
			return Location.builder()
				.printLabel("PrintLabel")
				.build();

		}

	}

	@Nested
	class ConsortialFolioHostLmsClientUpdateRequestTests {
		private static final String HOST_LMS_CODE = "folio-update-request-tests";

		@Inject
		private HostLmsFixture hostLmsFixture;
		@Inject
		private ReferenceValueMappingFixture referenceValueMappingFixture;

		private MockFolioFixture mockFolioFixture;

		@BeforeEach
		void beforeEach(MockServerClient mockServerClient) {
			final var API_KEY = "eyJzIjoic2FsdCIsInQiOiJ0ZW5hbnQiLCJ1IjoidXNlciJ9";

			hostLmsFixture.deleteAll();

			hostLmsFixture.createFolioHostLms(HOST_LMS_CODE, "https://fake-folio",
				API_KEY, "", "");

			mockFolioFixture = new MockFolioFixture(mockServerClient, "fake-folio", API_KEY);
		}

		@Test
		void shouldUpdateRequestSuccessfully() {
			// Arrange
	    referenceValueMappingFixture.defineCanonicalToLocalItemTypeMapping(
				HOST_LMS_CODE, "canonical-item-type", "local-item-type");

			final String transactionId = UUID.randomUUID().toString();

			mockFolioFixture.mockUpdateTransaction(transactionId);

			// Act
			final var newLocalItemBarcode = "62543635";

			// This is intended to mimic what the broader workflow code will pass
			// to this method when
			final var newSupplyingAgencyCode = "new-supplying-agency-code";

			final var localRequest = LocalRequest.builder()
				.localId(transactionId)
				.requestedItemId("362564553")
				.requestedItemBarcode(newLocalItemBarcode)
				.supplyingHostLmsCode("new-supplying-host-lms-code")
				.supplyingAgencyCode(newSupplyingAgencyCode)
				.canonicalItemType("canonical-item-type")
				.build();

			final var passedBackLocalRequest = updatePatronRequest(localRequest);

			// Assert
			assertThat("Should be same local request as provided",
				passedBackLocalRequest, is(localRequest));

			// Check the data sent to the API was correct
			mockFolioFixture.verifyUpdateTransaction(transactionId,
				UpdateTransactionRequest.builder()
					.item(UpdateTransactionRequest.Item.builder()
						.barcode(newLocalItemBarcode)
						.materialType("local-item-type")
						.lendingLibraryCode(newSupplyingAgencyCode)
						.build())
					.build());
		}

		@Test
		void shouldFailWhenTransactionCreationReturnsNotFoundError() {
			// Arrange
			referenceValueMappingFixture.defineCanonicalToLocalItemTypeMapping(
				HOST_LMS_CODE, "canonical-item-type", "local-item-type");

			final var transactionId = UUID.randomUUID().toString();

			mockFolioFixture.mockUpdateTransaction(transactionId, response()
				.withStatusCode(404)
				.withBody(json(ConsortialFolioHostLmsClient.ValidationError.builder()
					.errors(List.of(ConsortialFolioHostLmsClient.ValidationError.Error.builder()
						.message("Transaction could not be found")
						.type("-1")
						.code("NOT_FOUND_ERROR")
						.build()))
					.build())));

			// Act
			final var localRequest = LocalRequest.builder()
				.localId(transactionId)
				.requestedItemId("127576464")
				.requestedItemBarcode("264635675")
				.supplyingHostLmsCode("new-supplying-host-lms-code")
				.supplyingAgencyCode("new-supplying-agency-code")
				.canonicalItemType("canonical-item-type")
				.build();

			final var error = assertThrows(UnexpectedHttpResponseProblem.class,
				() -> updatePatronRequest(localRequest));

			// Assert
			assertThat(error, allOf(
				hasTitle("Unexpected response from Host LMS: \"%s\"".formatted(HOST_LMS_CODE)),
				hasResponseStatusCode(404)
			));
		}

		@Test
		void shouldFailWhenItemBarcodeIsNull() {
			// Arrange
			referenceValueMappingFixture.defineCanonicalToLocalItemTypeMapping(
				HOST_LMS_CODE, "canonical-item-type", "local-item-type");

			final String transactionId = UUID.randomUUID().toString();

			// Act
			final var localRequest = LocalRequest.builder()
				.localId(transactionId)
				.requestedItemId("78275266")
				.requestedItemBarcode(null)
				.supplyingHostLmsCode("new-supplying-host-lms-code")
				.supplyingAgencyCode("new-supplying-agency-code")
				.canonicalItemType("canonical-item-type")
				.build();

			final var error = assertThrows(MissingParameterException.class,
				() -> updatePatronRequest(localRequest));

			// Assert
			assertThat(error, allOf(
				hasMessage("requested item barcode is missing.")
			));

			mockFolioFixture.verifyNoUpdateTransaction(transactionId);
		}

		@Test
		void shouldFailWhenItemTypeCannotBeMappedToLocalValue() {
			// Arrange
			final String transactionId = UUID.randomUUID().toString();

			mockFolioFixture.mockUpdateTransaction(transactionId);

			// Act
			final var unmappedItemType = "unmapped-canonical-item-type";

			final var localRequest = LocalRequest.builder()
				.localId(transactionId)
				.requestedItemId("21757253")
				.requestedItemBarcode("4665353")
				.supplyingHostLmsCode("new-supplying-host-lms-code")
				.supplyingAgencyCode("new-supplying-agency-code")
				.canonicalItemType(unmappedItemType)
				.build();

			final var error = assertThrows(NoItemTypeMappingFoundException.class,
				() -> updatePatronRequest(localRequest));

			// Assert
			assertThat(error, allOf(
				hasMessage("Unable to map canonical item type \"%s\" to a item type on Host LMS: \"%s\""
					.formatted(unmappedItemType, HOST_LMS_CODE))
			));

			mockFolioFixture.verifyNoUpdateTransaction(transactionId);
		}

		private LocalRequest updatePatronRequest(LocalRequest localRequest) {
			final var client = hostLmsFixture.createClient(HOST_LMS_CODE);

			return singleValueFrom(client.updateHoldRequest(localRequest));
		}
	}
}
