package org.olf.dcb.core.interaction.sierra;

import static io.micronaut.core.util.StringUtils.isEmpty;
import static java.time.temporal.ChronoUnit.DAYS;
import static java.util.concurrent.TimeUnit.MILLISECONDS;
import static org.mockserver.model.JsonBody.json;
import static org.olf.dcb.core.interaction.sierra.SierraMockServerResponses.badRequestError;
import static org.olf.dcb.core.interaction.sierra.SierraMockServerResponses.jsonLink;
import static org.olf.dcb.core.interaction.sierra.SierraMockServerResponses.noRecordsFound;
import static org.olf.dcb.test.MockServerCommonResponses.noContent;
import static org.olf.dcb.test.MockServerCommonResponses.okJson;
import static org.olf.dcb.test.MockServerCommonResponses.serverError;
import static org.olf.dcb.test.MockServerCommonResponses.unauthorised;
import static org.olf.dcb.utils.CollectionUtils.mapList;
import static org.olf.dcb.utils.PropertyAccessUtils.getValue;

import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import org.mockserver.matchers.Times;
import org.mockserver.model.HttpRequest;
import org.mockserver.model.HttpResponse;
import org.mockserver.verify.VerificationTimes;
import org.olf.dcb.test.MockServer;

import io.micronaut.serde.annotation.Serdeable;
import jakarta.validation.constraints.NotNull;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.extern.slf4j.Slf4j;
import services.k_int.interaction.sierra.CheckoutEntry;
import services.k_int.interaction.sierra.CheckoutResultSet;
import services.k_int.interaction.sierra.FixedField;
import services.k_int.interaction.sierra.VarField;
import services.k_int.interaction.sierra.items.Location;
import services.k_int.interaction.sierra.items.SierraItem;
import services.k_int.interaction.sierra.items.Status;

@Slf4j
@AllArgsConstructor
public class SierraItemsAPIFixture {
	private final MockServer mockServer;
	private final SierraMockServerRequests sierraMockServerRequests;

	public SierraItemsAPIFixture(MockServer mockServer) {
		this(mockServer, new SierraMockServerRequests("/iii/sierra-api/v6/items"));
	}

	public void mockUpdateItem(String itemId) {
		mockServer.mock(putItem(itemId), noContent());
	}

	public void mockGetItemById(String id, org.olf.dcb.core.interaction.sierra.SierraItem item) {
		mockGetItemById(id, okJson(json(mapItem(item))));
	}

	public void mockGetItemById(String id, HttpResponse response) {
		mockServer.mock(getItemById(id), response);
	}

	public void mockGetItemOnLoanWithNoItemHolds(String id, String bibId) {
		mockGetItemById(id, org.olf.dcb.core.interaction.sierra.SierraItem.builder()
			.id(id)
			.barcode("loaned-" + id)
			.statusCode("-")
			.dueDate(Instant.now().plus(14, DAYS))
			.holdCount(0)
			.bibId(bibId)
			.build());
	}

	// Sierra leaves a bib's holdCount out when it is zero; an item that does the same reads with no count
	public void mockGetItemOnLoanWithNoHoldCount(String id, String bibId) {
		mockGetItemById(id, okJson(json(SierraItem.builder()
			.id(id)
			.barcode("loaned-" + id)
			.status(Status.builder().code("-").duedate(Instant.now().plus(14, DAYS).toString()).build())
			.bibIds(new String[] { bibId })
			.build())));
	}

	public void mockGetItemByIdReturnNoRecordsFound(String id) {
		mockServer.mock(getItemById(id), noRecordsFound());
	}

	public void verifyNoGetItemRequestMade(String id) {
		mockServer.verifyNever(getItemById(id));
	}

	// Sierra's lag after a create: the new item reads as not found for the first few reads
	public void mockGetItemByIdNotFoundAtFirst(String id, int notFoundReads,
		org.olf.dcb.core.interaction.sierra.SierraItem item) {

		mockServer.mock(getItemById(id), noRecordsFound(), Times.exactly(notFoundReads));
		mockGetItemById(id, item);
	}

	public void verifyGetItemRequestsMade(String id, int times) {
		mockServer.verify(getItemById(id), VerificationTimes.exactly(times));
	}

	private HttpRequest getItemById(String id) {
		return sierraMockServerRequests.get("/" + id);
	}

	public void itemsForBibId(String bibId, List<org.olf.dcb.core.interaction.sierra.SierraItem> items) {
		itemsForBibId(bibId, items, 0);
	}

	public void itemsForBibId(String bibId, List<org.olf.dcb.core.interaction.sierra.SierraItem> items, int millisecondDelay) {
		mockServer.replaceMock(getItemsForBib(bibId), okJson(
			ItemResultSet.builder()
				.start(0)
				.total(items.size())
				.entries(mapList(items, SierraItemsAPIFixture::mapItem))
				.build())
			.withDelay(MILLISECONDS, millisecondDelay));
	}

	public void itemsForBibIdFail(String bibId) {
		mockServer.replaceMock(getItemsForBib(bibId), serverError());
	}

	public void verifyItemsForBibIdReadWithLimit(String bibId, int limit) {
		mockServer.verify(getItemsForBib(bibId).withQueryStringParameter("limit", String.valueOf(limit)));
	}

	public void checkoutsForItem(String itemId, CheckoutEntry checkout) {
		checkoutsForItem(itemId, List.of(checkout));
	}

	public void checkoutsForItem(String itemId, List<CheckoutEntry> checkouts) {
		mockServer.replaceMock(getItemCheckouts(itemId),
			CheckoutResultSet.builder()
				.start(0)
				.total(getValue(checkouts, List::size, 0))
				.entries(checkouts)
				.build());
	}

	public void checkoutsForItemWithNoRecordsFound(String itemId) {
		mockServer.replaceMock(getItemCheckouts(itemId), noRecordsFound());
	}

	public void zeroItemsResponseForBibId(String bibId) {
		mockServer.mock(getItemsForBib(bibId), noRecordsFound());
	}

	public void errorResponseForBibId(String bibId) {
		mockServer.mock(getItemsForBib(bibId), badRequestError());
	}

	public void jsonErrorResponseForCreateItem() {
		mockServer.replaceMock(sierraMockServerRequests.post(), badRequestError());
	}

	public void successResponseForCreateItem(Integer bibId, String locationCode,
		String barcode, String itemId) {

		final var body = ItemPatch.builder()
			.bibIds(List.of(bibId))
			.location(locationCode)
			.barcodes(List.of(barcode))
			.build();

		mockServer.mock(sierraMockServerRequests.post().withBody(json(body)),
			jsonLink("https://sandbox.iii.com/iii/sierra-api/v6/items/" + itemId));
	}

	public void unauthorisedResponseForCreateItem(Integer bibId, String locationCode, String barcode) {
		final var body = ItemPatch.builder()
			.bibIds(List.of(bibId))
			.location(locationCode)
			.barcodes(List.of(barcode))
			.build();

		mockServer.mock(sierraMockServerRequests.post().withBody(json(body)), unauthorised());
	}

	public void mockDeleteItem(String itemId) {
		mockServer.replaceMock(deleteItemRecord(itemId), noContent());
	}

	public void mockDeleteItemAlreadyDeleted(String itemId) {
		mockServer.replaceMock(deleteItemRecord(itemId), noRecordsFound());
	}

	public void mockDeleteItemRefusedBecauseOnHold(String itemId) {
		mockServer.replaceMock(deleteItemRecord(itemId), SierraMockServerResponses.recordOnHold());
	}

	private HttpRequest deleteItemRecord(String itemId) {
		return sierraMockServerRequests.delete("/" + itemId);
	}

	private HttpRequest putItem(String itemId) {
		return sierraMockServerRequests.put("/" + itemId);
	}

	private HttpRequest getItemsForBib(String bibId) {
		return sierraMockServerRequests.get()
			.withQueryStringParameter("bibIds", bibId)
			.withQueryStringParameter("deleted", "false");
	}

	private HttpRequest getItemCheckouts(String itemId) {
		return sierraMockServerRequests.get("/" + itemId + "/checkouts");
	}

	private static SierraItem mapItem(org.olf.dcb.core.interaction.sierra.SierraItem item) {
		final var formattedDueDate = item.getDueDate() != null
			? item.getDueDate().toString()
			: null;

		final var itemType = item.getItemType();

		final Map<Integer, FixedField> fixedFields = new HashMap<>(item.getFixedFields() != null ? item.getFixedFields() : Map.of());

		if (itemType != null) {
			fixedFields.put(61, FixedField.builder().value(itemType).build());
		}

		final var status = isEmpty(item.getStatusCode())
			? null
			: Status.builder()
				.code(item.getStatusCode())
				.duedate(formattedDueDate)
				.build();

		return SierraItem.builder()
			.id(item.getId())
			.barcode(item.getBarcode())
			.callNumber(item.getCallNumber())
			.status(status)
			.location(Location.builder()
				.name(item.getLocationName())
				.code(item.getLocationCode())
				.build())
			.itemType(itemType)
			.fixedFields(fixedFields)
			.varFields(item.getVolume() == null
				? null
				: List.of(VarField.builder().fieldTag("v").content(item.getVolume()).build()))
			.holdCount(item.getHoldCount())
			.bibIds(item.getBibId() == null ? null : new String[] { item.getBibId() })
			.deleted(item.getDeleted())
			.suppressed(item.getSuppressed())
			.build();
	}

	public String generateLocalItemId() {
		final int lowerBound = 1000000;
		final int upperBound = 8000000;

		return Integer.toString((int) (Math.random() * (upperBound - lowerBound)) + lowerBound);
	}

	public void verifyUpdateItemRequestMade(String expectedItemId) {
		mockServer.verify(putItem(expectedItemId));
	}

	public void verifyRenewalCountWritten(String expectedItemId, String renewalCount) {
		mockServer.verify(putItem(expectedItemId).withBody(json(
			"{\"fixedFields\": {\"71\": {\"value\": \"" + renewalCount + "\"}}}")));
	}

	public void verifyRenewalCountNeverWritten(String expectedItemId, String renewalCount) {
		mockServer.verifyNever(putItem(expectedItemId).withBody(json(
			"{\"fixedFields\": {\"71\": {\"value\": \"" + renewalCount + "\"}}}")));
	}

	public void verifyItemStatusWritten(String expectedItemId, String status) {
		mockServer.verify(putItem(expectedItemId).withBody(json("{\"status\": \"" + status + "\"}")));
	}

	public void verifyItemStatusNeverWritten(String expectedItemId, String status) {
		mockServer.verifyNever(putItem(expectedItemId).withBody(json("{\"status\": \"" + status + "\"}")));
	}

	/** The item reads with one status, then, from the next read on, as another */
	public void mockGetItemByIdThen(String id, org.olf.dcb.core.interaction.sierra.SierraItem first,
		org.olf.dcb.core.interaction.sierra.SierraItem after) {

		mockServer.mock(getItemById(id), okJson(json(mapItem(first))), Times.once());
		mockGetItemById(id, after);
	}

	public void verifyDeleteItemRequestMade(String expectedItemId) {
		mockServer.verify(deleteItemRecord(expectedItemId));
	}

	public void verifyDeleteItemRequestNeverMade(String expectedItemId) {
		mockServer.verifyNever(deleteItemRecord(expectedItemId));
	}

	@Serdeable
	@Data
	@Builder
	static class ItemPatch {
		List<Integer> bibIds;
		Integer itemType;
		String location;
		List<String> barcodes;
	}

	@Serdeable
	@Data
	@Builder
	static class ItemResultSet {
		int total;
		int start;
		@NotNull List<SierraItem> entries;
	}
}
