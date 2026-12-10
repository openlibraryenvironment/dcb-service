package org.olf.dcb.core.interaction.sierra;

import static java.util.concurrent.TimeUnit.MILLISECONDS;
import static org.mockserver.model.JsonBody.json;
import static org.mockserver.verify.VerificationTimes.never;
import static org.mockserver.verify.VerificationTimes.once;
import static org.olf.dcb.core.interaction.sierra.Paths.patronsPath;
import static org.olf.dcb.core.interaction.sierra.SierraMockServerResponses.badRequestError;
import static org.olf.dcb.core.interaction.sierra.SierraMockServerResponses.jsonLink;
import static org.olf.dcb.core.interaction.sierra.SierraMockServerResponses.noRecordsFound;
import static org.olf.dcb.core.interaction.sierra.SierraMockServerResponses.problemWithLibraryRecord;
import static org.olf.dcb.core.interaction.sierra.SierraMockServerResponses.renewalDeniedByWebPac;
import static org.olf.dcb.core.interaction.sierra.SierraMockServerResponses.serverError;
import static org.olf.dcb.core.interaction.sierra.SierraMockServerResponses.thisRecordIsNotAvailable;
import static org.olf.dcb.test.MockServerCommonResponses.noContent;
import static org.olf.dcb.test.MockServerCommonResponses.okJson;
import static services.k_int.interaction.sierra.QueryEntry.buildPatronQuery;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

import org.mockserver.matchers.MatchType;
import org.mockserver.matchers.Times;
import org.mockserver.mock.action.ExpectationResponseCallback;
import org.mockserver.model.HttpRequest;
import org.mockserver.model.HttpResponse;
import org.mockserver.verify.VerificationTimes;
import org.olf.dcb.test.MockServer;

import lombok.AllArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import services.k_int.interaction.sierra.CheckoutEntry;
import services.k_int.interaction.sierra.LinkResult;
import services.k_int.interaction.sierra.QueryEntry;
import services.k_int.interaction.sierra.QueryResultSet;
import services.k_int.interaction.sierra.SierraCodeTuple;
import services.k_int.interaction.sierra.holds.SierraPatronHold;
import services.k_int.interaction.sierra.holds.SierraPatronHoldResultSet;
import services.k_int.interaction.sierra.patrons.CheckoutPatch;
import services.k_int.interaction.sierra.patrons.PatronHoldPost;
import services.k_int.interaction.sierra.patrons.PatronPatch;
import services.k_int.interaction.sierra.patrons.SierraPatronRecord;

@Slf4j
@AllArgsConstructor
public class SierraPatronsAPIFixture {
	private final SierraMockServerRequests sierraMockServerRequests;
	private final MockServer mockServer;

	public SierraPatronsAPIFixture(MockServer mockServer) {
		this(new SierraMockServerRequests(patronsPath()), mockServer);
	}

	public void mockGetHoldByIdNotFound(String holdId) {
		mockServer.mock(getHoldById(holdId), noRecordsFound());
	}

	// MockServer answers with expectations in the order they were added, so the first read finds the hold
	public void mockGetHoldByIdOnceThenNotFound(String holdId, SierraPatronHold hold) {
		mockServer.replaceMock(getHoldById(holdId), okJson(hold), Times.once());
		mockServer.mock(getHoldById(holdId), noRecordsFound());
	}

	/** The library cancelled the hold after DCB read it, so Sierra no longer has it. */
	public void mockHoldCancelledByTheLibrary(String holdId) {
		mockServer.replaceMock(getHoldById(holdId), noRecordsFound());
	}

	public void mockGetHoldById(String holdId, SierraPatronHold hold) {
		mockGetHoldById(holdId, okJson(hold));
	}

	public void mockGetHoldById(String holdId, HttpResponse response) {
		mockServer.replaceMock(getHoldById(holdId), response);
	}

	public void verifyNoGetHoldRequestMade(String holdId) {
		mockServer.verifyNever(getHoldById(holdId));
	}

	private HttpRequest getHoldById(String holdId) {
		return sierraMockServerRequests.get("/holds/" + holdId);
	}

	public void mockDeleteHold(String holdId) {
		deleteHoldById(holdId, noContent());
	}

	public void mockDeleteHoldAlreadyDeleted(String holdId) {
		deleteHoldById(holdId, noRecordsFound());
	}

	public void mockDeleteHoldError(String holdId) {
		deleteHoldById(holdId, badRequestError());
	}

	public void mockDeleteHoldServerError(String holdId) {
		deleteHoldById(holdId, serverError());
	}

	public void mockDeleteHoldDelayed(String holdId, long delayMillis) {
		deleteHoldById(holdId, noContent().withDelay(MILLISECONDS, delayMillis));
	}

	public void verifyDeleteHoldRequestMade(String holdId) {
		mockServer.verify(deleteHoldRequest(holdId));
	}

	public void verifyNoDeleteHoldRequestMade(String holdId) {
		mockServer.verifyNever(deleteHoldRequest(holdId));
	}

	public void verifyNoDeleteHoldRequestMade() {
		mockServer.verifyNever(deleteHoldRequest());
	}

	private void deleteHoldById(String holdId, HttpResponse response) {
		mockServer.replaceMock(deleteHoldRequest(holdId), response);
	}

	private HttpRequest deleteHoldRequest(String holdId) {
		return sierraMockServerRequests.delete("/holds/" + holdId);
	}

	private HttpRequest deleteHoldRequest() {
		return sierraMockServerRequests.delete("/holds/*");
	}

	public void mockDeletePatron(String patronId) {
		mockServer.replaceMock(deletePatronRequest(patronId), noContent());
	}

	public void verifyDeletePatronRequestMade(String patronId) {
		mockServer.verify(deletePatronRequest(patronId));
	}

	public void verifyNoDeletePatronRequestMade(String patronId) {
		mockServer.verifyNever(deletePatronRequest(patronId));
	}

	private HttpRequest deletePatronRequest(String patronId) {
		return sierraMockServerRequests.delete("/" + patronId);
	}

	public void postPatronResponse(String uniqueId, int returnId, String linkBaseUrl) {
		mockServer.mock(postPatronRequest(uniqueId), patronPlacedResponse(returnId, linkBaseUrl));
	}

	public void postPatronErrorResponse(String uniqueId) {
		mockServer.mock(postPatronRequest(uniqueId), badRequestError());
	}

	public void mockRenewalSuccess(String checkoutId, CheckoutEntry checkout) {
		mockServer.replaceMock(postRenewal(checkoutId), checkout);
	}

	public void mockRenewalRefused(String checkoutId) {
		mockServer.replaceMock(postRenewal(checkoutId), renewalDeniedByWebPac("  RENEW NOT ALLOWED"));
	}

	public void mockRenewalDenied(String checkoutId, String description) {
		mockServer.replaceMock(postRenewal(checkoutId), renewalDeniedByWebPac(description));
	}

	public void mockRenewalTooSoon(String checkoutId) {
		mockServer.replaceMock(postRenewal(checkoutId), renewalDeniedByWebPac("  TOO SOON TO RENEW"));
	}

	public void mockRenewalSuccessThenRefusal(String checkoutId, CheckoutEntry checkout, int successes) {
		final var renewal = postRenewal(checkoutId);

		mockServer.replaceMock(renewal, okJson(checkout), Times.exactly(successes));
		mockServer.mock(renewal, renewalDeniedByWebPac("  RENEW NOT ALLOWED"));
	}

	/** A gateway in front of the lender's Sierra answers for it: Sierra itself said nothing */
	public void mockRenewalServiceUnavailable(String checkoutId) {
		mockServer.mock(postRenewal(checkoutId), HttpResponse.response().withStatusCode(503));
	}

	/** Sierra failing for a reason of its own, not an XCirc denial */
	public void mockRenewalServerError(String checkoutId) {
		mockServer.mock(postRenewal(checkoutId), HttpResponse.response().withStatusCode(500));
	}

	public void mockRenewalNoRecordsFound(String checkoutId) {
		mockServer.replaceMock(postRenewal(checkoutId), noRecordsFound());
	}

	public void verifyRenewalRequestMade(String checkoutId) {
		mockServer.verify(postRenewal(checkoutId));
	}

	public void verifyRenewalRequestsMade(String checkoutId, int times) {
		mockServer.verify(postRenewal(checkoutId), VerificationTimes.exactly(times));
	}

	public void verifyNoCheckoutRelatedRequestsMade() {
		// This is a compromise because mock server seems to only support wildcards at the end of the path
		mockServer.verifyNever(sierraMockServerRequests.post("/checkouts/*"));
	}

	public void thisRecordIsNotAvailableResponse(String patronId, String expectedRecordType) {
		mockServer.mock(postPatronHoldRequest(patronId, PatronHoldPost.builder()
				.recordType(expectedRecordType)
				.recordNumber(null)
				.build()), thisRecordIsNotAvailable());
	}

	public void problemWithLibraryRecordResponse(String patronId, String expectedRecordType) {
		mockServer.mock(postPatronHoldRequest(patronId, PatronHoldPost.builder()
				.recordType(expectedRecordType)
				.recordNumber(null)
				.build()), problemWithLibraryRecord());
	}

	/** The library has fixed what made it refuse: the same hold request is now accepted. */
	public void acceptHoldRequestAfterProblemWithLibraryRecord(String patronId, String expectedRecordType) {
		mockServer.replaceMock(postPatronHoldRequest(patronId, PatronHoldPost.builder()
				.recordType(expectedRecordType)
				.recordNumber(null)
				.build()), noContent());
	}

	public void verifyCreatePatronRequestMade(String uniqueId) {
		mockServer.verify(postPatronRequest(uniqueId));
	}

	public void verifyCreatePatronRequestMade(String uniqueId, String email) {
		mockServer.verify(sierraMockServerRequests.post(PatronPatch.builder()
			.uniqueIds(List.of(uniqueId))
			.emails(List.of(email))
			.build()));
	}

	public void verifyCreatePatronRequestNotMade(String uniqueId) {
		mockServer.verifyNever(postPatronRequest(uniqueId));
	}

	private HttpRequest postPatronRequest(String uniqueId) {
		final var patronPatch = PatronPatch.builder()
			.uniqueIds(List.of(uniqueId))
			.build();

		return sierraMockServerRequests.post(patronPatch);
	}

	private HttpRequest postRenewal(String checkoutID) {
		return sierraMockServerRequests.post("/checkouts/" + checkoutID + "/renewal");
	}

	public void verifyCheckoutMade(String itemBarcode, String patronBarcode, String pin) {
		mockServer.verify(checkOutItemToPatron(itemBarcode, patronBarcode, pin));
	}

	public void checkOutItemToPatron(String itemBarcode, String patronBarcode) {
		mockServer.mock(checkOutItemToPatron(itemBarcode, patronBarcode, null), checkedOutItemToPatron());
	}

	private HttpRequest checkOutItemToPatron(String itemBarcode, String patronBarcode, String pin) {
		final var checkoutPatch = CheckoutPatch.builder()
			.itemBarcode(itemBarcode)
			.patronBarcode(patronBarcode)
			.patronPin(pin)
			.build();

		return sierraMockServerRequests.post("/checkout", checkoutPatch);
	}

	public void mockCheckout(String patronBarcode) {
		mockServer.mock(checkoutFor(patronBarcode), checkedOutItemToPatron());
	}

	public void mockCheckoutRefused(String patronBarcode) {
		mockServer.mock(checkoutFor(patronBarcode), thisRecordIsNotAvailable());
	}

	/** Sierra failed to answer the checkout, which may still have been made */
	public void mockCheckoutServerError(String patronBarcode) {
		mockServer.mock(checkoutFor(patronBarcode), serverError());
	}

	/** Strict, so a field that should not be sent, such as a PIN, fails the match even as null */
	public void verifyCheckoutBody(String expectedBody) {
		mockServer.verify(sierraMockServerRequests.post("/checkout", expectedBody, MatchType.STRICT), once());
	}

	private HttpRequest checkoutFor(String patronBarcode) {
		return sierraMockServerRequests.post("/checkout")
			.withBody(json("{\"patronBarcode\": \"%s\"}".formatted(patronBarcode)));
	}

	public void mockGetPatronById(Object patronId, SierraPatronRecord patron) {
		mockServer.mock(getPatron(patronId), okJson(patron));
	}

	public void verifyGetPatronByLocalIdRequestMade(String id) {
		mockServer.verify(sierraMockServerRequests.get("/" + id)
				// Strictly expect the fields parameter because
				// a field not being listed can quietly lead to unintended
				// behaviour when later code tries to use a field that will never be provided
				.withQueryStringParameter("fields",
					"id,updatedDate,createdDate,expirationDate,names,barcodes,patronType,homeLibraryCode,emails,message,uniqueIds,emails,fixedFields,blockInfo,autoBlockInfo,deleted"));
	}

	public void noRecordsFoundWhenGettingPatronByLocalId(String patronId) {
		mockServer.mock(getPatron(patronId), noRecordsFound());
	}

	public void badRequestWhenGettingPatronByLocalId(String patronId) {
		mockServer.mock(getPatron(patronId), badRequestError());
	}

	public void updatePatron(Object patronId) {
		mockServer.mock(putPatron(patronId), noContent());
	}

	/** Sierra's PIN rules refusing this PIN; mock before {@link #updatePatron} so it matches first */
	public void refusePinUpdate(Object patronId, String pin) {
		mockServer.mock(sierraMockServerRequests.put("/" + patronId, "{\"pin\": \"%s\"}".formatted(pin),
			MatchType.ONLY_MATCHING_FIELDS), badRequestError());
	}

	public void verifyUpdatePatronRequestMade(String expectedPatronId) {
		verifyUpdatePatronRequest(expectedPatronId, once());
	}

	public void verifyUpdatePatronRequestNotMade(String expectedPatronId) {
		verifyUpdatePatronRequest(expectedPatronId, never());
	}

	private void verifyUpdatePatronRequest(String expectedPatronId, VerificationTimes times) {
		mockServer.verify(putPatron(expectedPatronId), times);
	}

	/**
	 * Sierra applies PUT /patrons/{id} as a partial update, so a strict match is the
	 * only way to prove unset fields are absent rather than serialized as nulls that
	 * would wipe the patron record.
	 */
	public void verifyUpdatePatronRequestBody(String expectedPatronId, String expectedBody) {
		mockServer.verify(sierraMockServerRequests.put("/" + expectedPatronId,
			expectedBody, MatchType.STRICT), once());
	}

	private HttpRequest putPatron(Object patronId) {
		return sierraMockServerRequests.put("/" + patronId);
	}

	public void patronsQueryFoundResponse(String uniqueId, String localPatronId) {
		final var queryEntry = buildPatronQuery(uniqueId);

		mockServer.mock(patronsQuery(queryEntry), successfulPatronsQuery(localPatronId));
	}

	public void verifyPatronQueryRequestMade(String uniqueId) {
		mockServer.verify(patronsQuery(buildPatronQuery(uniqueId)));
	}

	public void patronsQueryNotFoundResponse(String uniqueId) {
		mockServer.mock(patronsQuery(buildPatronQuery(uniqueId)), unsuccessfulPatronsQuery());
	}

	public void patronFoundResponse(String tag, String uniqueId, SierraPatronRecord patron) {
		mockServer.mock(findPatron(tag, uniqueId), patron);
	}

	public void patronNotFoundResponse(String tag, String content) {
		mockServer.mock(findPatron(tag, content), noRecordsFound());
	}

	private HttpRequest findPatron(String tag, String content) {
		return sierraMockServerRequests.get("/find")
			.withQueryStringParameter("varFieldTag", tag)
			.withQueryStringParameter("varFieldContent", content);
	}

	private HttpRequest patronsQuery(QueryEntry queryEntry) {
		return sierraMockServerRequests.post("/query", queryEntry)
			.withQueryStringParameter("offset", "0")
			.withQueryStringParameter("limit", "10");
	}

	public void mockPlacePatronHoldRequest(String patronId,
		String expectedRecordType, Integer expectedRecordNumber) {

		final var request = postPatronHoldRequest(patronId, PatronHoldPost.builder()
			.recordType(expectedRecordType)
			.recordNumber(expectedRecordNumber)
			.build());

		mockServer.mock(request, noContent());
	}

	public void patronHoldRequestErrorResponse(String patronId, String expectedRecordType) {
		final var request = postPatronHoldRequest(patronId, PatronHoldPost.builder()
			.recordType(expectedRecordType)
			.recordNumber(null)
			.build());

		mockNoHoldsYet(patronId);
		mockServer.mock(request, serverError());
	}

	/**
	 * Answers the hold request only after the given delay, so a client with a shorter read timeout
	 * gives up without knowing whether the hold was placed.
	 */
	public void patronHoldRequestDelayedResponse(String patronId, String expectedRecordType,
		long delayMillis) {

		final var request = postPatronHoldRequest(patronId, PatronHoldPost.builder()
			.recordType(expectedRecordType)
			.recordNumber(null)
			.build());

		mockNoHoldsYet(patronId);
		mockServer.mock(request, noContent().withDelay(MILLISECONDS, delayMillis));
	}

	/** No answer to the hold request, and the hold is listed when DCB looks for it afterwards. */
	public void patronHoldRequestDelayedThenHoldListed(String patronId, String expectedRecordType, long delayMillis,
		String holdIdUrl, String note, String itemId) {

		mockServer.mock(postPatronHoldRequest(patronId, PatronHoldPost.builder()
			.recordType(expectedRecordType)
			.recordNumber(null)
			.build()), noContent().withDelay(MILLISECONDS, delayMillis));

		mockHoldsListedOnceTheHoldIsPlaced(patronId, List.of(patronHold(patronId, holdIdUrl, note, "i", itemId)));
	}

	/**
	 * No answer to the hold request, and the hold is listed only once the given time has passed since
	 * DCB first looked at the patron's holds, as a slow Sierra lists a hold it accepted late.
	 */
	public void patronHoldRequestDelayedThenHoldListedLate(String patronId, String expectedRecordType,
		long delayMillis, String holdIdUrl, String note, String itemId, Duration listedAfterFirstLook) {

		mockServer.mock(postPatronHoldRequest(patronId, PatronHoldPost.builder()
			.recordType(expectedRecordType)
			.recordNumber(null)
			.build()), noContent().withDelay(MILLISECONDS, delayMillis));

		HoldListedLate.reset(listedAfterFirstLook,
			createHoldResultSet(List.of(patronHold(patronId, holdIdUrl, note, "i", itemId))));
		mockServer.replaceMockWithCallback(getPatronHolds(patronId), HoldListedLate.class);
	}

	/** Runs inside the mock server: the patron's holds, listed only once enough time has passed. */
	public static class HoldListedLate implements ExpectationResponseCallback {
		private static final List<Instant> looks = new ArrayList<>();
		private static Duration listedAfter;
		private static SierraPatronHoldResultSet listed;

		static synchronized void reset(Duration after, SierraPatronHoldResultSet holds) {
			looks.clear();
			listedAfter = after;
			listed = holds;
		}

		/** How long after the first look each look came, for a failure message. */
		public static synchronized List<Duration> looks() {
			return looks.stream().map(look -> Duration.between(looks.getFirst(), look)).toList();
		}

		@Override
		public HttpResponse handle(HttpRequest request) {
			synchronized (HoldListedLate.class) {
				looks.add(Instant.now());

				return okJson(Duration.between(looks.getFirst(), looks.getLast()).compareTo(listedAfter) >= 0
					? listed
					: createHoldResultSet(List.of()));
			}
		}
	}

	/** No answer to the hold request, and the patron's holds cannot be listed either. */
	public void patronHoldRequestDelayedAndHoldsUnreadable(String patronId, String expectedRecordType,
		long delayMillis) {

		mockServer.mock(postPatronHoldRequest(patronId, PatronHoldPost.builder()
			.recordType(expectedRecordType)
			.recordNumber(null)
			.build()), noContent().withDelay(MILLISECONDS, delayMillis));

		mockServer.replaceMock(getPatronHolds(patronId), okJson(createHoldResultSet(List.of())), Times.once());
		mockServer.mock(getPatronHolds(patronId), org.mockserver.model.HttpResponse.response().withStatusCode(500));
	}

	public void verifyPlaceHoldRequestMade(String expectedPatronId,
		String expectedRecordType, int expectedRecordNumber, String expectedPickupLocation,
		String expectedNote) {

		mockServer.verify(postPatronHoldRequest(expectedPatronId,
			PatronHoldPost.builder()
				.recordType(expectedRecordType)
				.recordNumber(expectedRecordNumber)
				.pickupLocation(expectedPickupLocation)
				.note(expectedNote)
				.build()));
	}

	private HttpRequest postPatronHoldRequest(String patronId, PatronHoldPost holdRequest) {
		return sierraMockServerRequests.post("/" + patronId + "/holds/requests")
			.withBody(json(holdRequest));
	}

	public void mockGetHoldsForPatron(String patronId, SierraPatronHoldResultSet response) {
		mockServer.mock(getPatronHolds(patronId), response, Times.once());
	}

	public void mockGetHoldsForPatronReturningSingleItemHold(String patronId,
		String holdIdUrl, String note, String itemId) {

		mockHoldsListedOnceTheHoldIsPlaced(patronId, List.of(patronHold(patronId, holdIdUrl, note, "i", itemId)));
	}

	/**
	 * One virtual patron id holding a hold for the request on each of two systems that share this
	 * mock server, as a supplier and a pickup library both on Sierra can: each item hold is on its
	 * own system's item
	 */
	public void mockGetHoldsForPatronReturningItemHolds(String patronId, String note,
		String firstHoldIdUrl, String firstItemId, String secondHoldIdUrl, String secondItemId) {

		mockHoldsListedOnceTheHoldIsPlaced(patronId, List.of(
			patronHold(patronId, firstHoldIdUrl, note, "i", firstItemId),
			patronHold(patronId, secondHoldIdUrl, note, "i", secondItemId)));
	}

	public void mockGetHoldsForPatronReturningSingleBibHold(String patronId,
		String holdIdUrl, String note, String bibId) {

		mockHoldsListedOnceTheHoldIsPlaced(patronId, List.of(patronHold(patronId, holdIdUrl, note, "b", bibId)));
	}

	/** A hold for the request is already in Sierra before DCB places one */
	public void mockItemHoldAlreadyPlaced(String patronId, String holdIdUrl, String note, String itemId) {
		mockServer.clear(getPatronHolds(patronId));
		mockHoldsListed(patronId, List.of(patronHold(patronId, holdIdUrl, note, "i", itemId)));
	}

	/**
	 * A hold an earlier supplier on this Sierra left for the same request, with the same note, is
	 * there before DCB places one; once DCB places the new hold both are listed
	 */
	public void mockEarlierSupplierHoldThenNewHold(String patronId, String note,
		String earlierHoldIdUrl, String earlierItemId, String newHoldIdUrl, String newItemId) {

		mockEarlierSupplierHoldThenNewHold(patronId, note, earlierHoldIdUrl, earlierItemId,
			newHoldIdUrl, newItemId, 1);
	}

	/**
	 * As above, with Sierra still listing only the earlier hold for the first reads, as it can for a
	 * moment after a hold is placed
	 *
	 * @param readsBeforeNewHoldListed how many reads, the one before placing included, see only the earlier hold
	 */
	public void mockEarlierSupplierHoldThenNewHold(String patronId, String note,
		String earlierHoldIdUrl, String earlierItemId, String newHoldIdUrl, String newItemId,
		int readsBeforeNewHoldListed) {

		final var earlier = patronHold(patronId, earlierHoldIdUrl, note, "i", earlierItemId);

		mockServer.clear(getPatronHolds(patronId));
		mockServer.mock(getPatronHolds(patronId), createHoldResultSet(List.of(earlier)),
			Times.exactly(readsBeforeNewHoldListed));
		mockHoldsListed(patronId, List.of(earlier, patronHold(patronId, newHoldIdUrl, note, "i", newItemId)));
	}

	/** Sierra cannot list the patron's holds */
	public void mockGetHoldsForPatronServerError(String patronId) {
		mockServer.clear(getPatronHolds(patronId));
		mockServer.mock(getPatronHolds(patronId), serverError());
	}

	public void mockNoHoldsForPatron(String patronId) {
		mockServer.replaceMock(getPatronHolds(patronId), okJson(createHoldResultSet(List.of())));
	}

	// A refused or unanswered placement leaves no hold, so DCB's look for one placed earlier finds
	// none; added behind any holds a test has already mocked for this patron
	private void mockNoHoldsYet(String patronId) {
		mockServer.mock(getPatronHolds(patronId), okJson(createHoldResultSet(List.of())));
	}

	public void verifyNoPlaceHoldRequestMade(String patronId) {
		mockServer.verifyNever(sierraMockServerRequests.post("/" + patronId + "/holds/requests"));
	}

	// Sierra lists no hold for the request until DCB has placed it, so DCB's look for one placed
	// earlier finds none, and the read after the placement finds it
	private void mockHoldsListedOnceTheHoldIsPlaced(String patronId, List<SierraPatronHold> holds) {
		mockServer.replaceMock(getPatronHolds(patronId), okJson(createHoldResultSet(List.of())), Times.once());
		mockHoldsListed(patronId, holds);
	}

	// Sierra returns only the fields a request names, so a hold's record is there only when it is asked for
	private void mockHoldsListed(String patronId, List<SierraPatronHold> holds) {
		mockServer.mock(getPatronHolds(patronId).withQueryStringParameter("fields", "(.*,)?record(,.*)?"),
			createHoldResultSet(holds));
		mockServer.mock(getPatronHolds(patronId),
			createHoldResultSet(holds.stream().map(SierraPatronsAPIFixture::withoutRecord).toList()));
	}

	private static SierraPatronHold withoutRecord(SierraPatronHold hold) {
		return new SierraPatronHold(hold.id(), null, hold.patron(), hold.frozen(), hold.placed(),
			hold.notWantedBeforeDate(), hold.pickupLocation(), hold.status(), hold.recordType(), hold.note());
	}

	private static SierraPatronHold patronHold(String patronId, String holdIdUrl, String note,
		String recordType, String recordId) {

		return SierraPatronHold.builder()
			.id(holdIdUrl)
			.recordType(recordType)
			.record("https://some/record/" + recordId)
			.patron("https://some/patron/" + patronId)
			.frozen("false")
			.notWantedBeforeDate("2023-08-01")
			.status(SierraCodeTuple.builder()
				.code("0")
				.name("On hold")
				.build())
			.pickupLocation(SierraCodeTuple.builder()
				.code("21")
				.name("Vineland Branch")
				.build())
			.note(note)
			.build();
	}

	public void patronHoldNotFoundErrorResponse(String patronId) {
		mockServer.mock(getPatronHolds(patronId), noRecordsFound());
	}

	public void patronHoldErrorResponse(String id) {
		mockServer.mock(getPatronHolds(id), badRequestError());
	}

	public void mockGetHoldsForPatronReturningCount(String patronId, int total) {
		mockServer.replaceMock(getPatronHolds(patronId), okJson(SierraPatronHoldResultSet.builder()
			.total(total)
			.start(0)
			.entries(Collections.emptyList())
			.build()));
	}

	public void verifyNoHoldsForPatronRequestMade(String patronId) {
		mockServer.verifyNever(getPatronHolds(patronId));
	}

	private QueryResultSet successfulPatronsQuery(Object localPatronId) {
		return QueryResultSet.builder()
			.total(1)
			.start(0)
			.entries(Collections.singletonList(
				LinkResult.builder()
					//TODO: This URL should be consistent with the URL of mock system in each test
					.link("https://sandbox.iii.com/iii/sierra-api/v6/patrons/%s".formatted(localPatronId))
					.build()
			))
			.build();
	}

	private HttpResponse unsuccessfulPatronsQuery() {
		final var queryResultSet = QueryResultSet.builder()
			.total(0)
			.start(0)
			.entries(List.of())
			.build();

		return okJson(queryResultSet);
	}

	private HttpResponse patronPlacedResponse(Object patronId, String linkBaseUrl) {
		return jsonLink(linkBaseUrl + "/iii/sierra-api/v6/patrons/" + patronId);
	}

	private HttpResponse checkedOutItemToPatron() {
		return jsonLink("https://sandbox.iii.com/iii/sierra-api/v6/patrons/checkout/testPatronId");
	}

	private HttpRequest getPatronHolds(String patronId) {
		return sierraMockServerRequests.get("/" + patronId + "/holds");
	}

	private HttpRequest getPatron(Object patronId) {
		return sierraMockServerRequests.get("/" + patronId);
	}

	private static SierraPatronHoldResultSet createHoldResultSet(List<SierraPatronHold> holds) {
		return SierraPatronHoldResultSet.builder()
			.total(holds.size())
			.start(0)
			.entries(holds)
			.build();
	}
}
