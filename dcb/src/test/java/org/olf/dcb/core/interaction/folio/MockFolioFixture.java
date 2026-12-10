package org.olf.dcb.core.interaction.folio;

import static org.mockserver.model.JsonBody.json;
import static org.olf.dcb.test.MockServerCommonResponses.created;
import static org.olf.dcb.test.MockServerCommonResponses.noContent;
import static org.olf.dcb.test.MockServerCommonResponses.ok;
import static org.olf.dcb.test.MockServerCommonResponses.okJson;

import java.util.List;

import org.mockserver.client.MockServerClient;
import org.mockserver.matchers.MatchType;
import org.mockserver.matchers.Times;
import org.mockserver.model.HttpRequest;
import org.mockserver.model.HttpResponse;
import org.olf.dcb.test.MockServer;
import org.olf.dcb.test.MockServerCommonRequests;

import io.micronaut.serde.annotation.Serdeable;
import lombok.Builder;
import lombok.Value;
import org.olf.dcb.test.TestResourceLoaderProvider;

public class MockFolioFixture {
	private final MockServer mockServer;
	private final MockServerCommonRequests commonRequests;

	public MockFolioFixture(MockServerClient mockServerClient, String host, String apiKey) {
		this.commonRequests = new MockServerCommonRequests(host, apiKey);
		this.mockServer = new MockServer(mockServerClient, commonRequests);
	}

	public MockFolioFixture(MockServerClient mockServerClient, TestResourceLoaderProvider testResourceLoaderProvider,
													String host, String apiKey) {
		this.commonRequests = new MockServerCommonRequests(host, apiKey);
		this.mockServer = new MockServer(mockServerClient, commonRequests,
			testResourceLoaderProvider.forBasePath("classpath:mock-responses/folio/"));
	}

	void mockHoldingsByInstanceId(String instanceId, Holding... holdings) {
		mockHoldingsByInstanceId(instanceId, List.of(holdings));
	}

	void mockHoldingsByInstanceId(String instanceId, List<Holding> holdings) {
		mockHoldingsByInstanceId(instanceId, OuterHoldings.builder()
			.holdings(List.of(
				OuterHolding.builder()
					.instanceId(instanceId)
					.holdings(holdings)
					.build()
			))
			.build());
	}

	void mockHoldingsByInstanceId(String instanceId, OuterHoldings holdings) {
		mockHoldingsByInstanceId(instanceId, okJson(holdings));
	}

	void mockHoldingsByInstanceId(String instanceId, HttpResponse response) {
		mockServer.mock(commonRequests.get("/rtac")
			.withQueryStringParameter("fullPeriodicals", "true")
			.withQueryStringParameter("instanceIds", instanceId), response);
	}

	public void mockPatronPinVerify(String userId) {
		mockPatronPinVerify(userId, ok());
	}

	public void mockPatronPinVerify(String userId, HttpResponse response) {
		mockServer.mock(commonRequests.post("/users/patron-pin/verify")
			.withBody(json("{\"id\":\"" + userId + "\"}", MatchType.ONLY_MATCHING_FIELDS)), response);
	}

	public void mockGetUsersWithQuery(String queryField, String queryValue, User... users) {
		mockGetUsersWithQuery(queryField, queryValue, okJson(UserCollection.builder().users(List.of(users)).build()));
	}

	public void mockGetUsersWithQuery(String queryField, String queryValue, HttpResponse response) {
		mockServer.mockGet("/users/users", "query", queryField + "==\"" + queryValue + "\"", response);
	}

	public void mockGetPatronAccount(String externalSystemId, Object responseBody) {
		mockServer.mockGet(patronAccountPath(externalSystemId), okJson(responseBody));
	}

	public void mockGetPatronAccount(String externalSystemId, HttpResponse response) {
		mockServer.mockGet(patronAccountPath(externalSystemId), response);
	}

	public void mockGetPatronAccount(String externalSystemId, int limit, Object responseBody) {
		mockServer.mockGet(patronAccountPath(externalSystemId), "limit",
			String.valueOf(limit), okJson(responseBody));
	}

	public void verifyNoPatronAccountRead(String externalSystemId) {
		mockServer.verifyGetNever(patronAccountPath(externalSystemId));
	}

	private static String patronAccountPath(String externalSystemId) {
		return "/patron/account/%s".formatted(externalSystemId);
	}

	void mockCreateTransaction(CreateTransactionResponse response) {
		mockCreateTransaction(created(response));
	}

	void mockCreateTransaction(HttpResponse response) {
		mockServer.replaceMock(commonRequests.post(createTransactionPath()), response);
	}

	void verifyCreateTransaction(CreateTransactionRequest body) {
		mockServer.verifyPost(createTransactionPath(), body);
	}

	void verifyCreateTransaction(String transactionId) {
		mockServer.verify(commonRequests.post(updateTransactionPath(transactionId)));
	}

	/** Answers the next read of any transaction's status, whatever its id, and no later one. */
	void mockGetAnyTransactionStatusOnce(String status) {
		mockServer.mock(commonRequests.get("/dcbService/transactions/[^/]+/status"),
			okJson(TransactionStatus.builder().status(status).build()), Times.once());
	}

	/** Any transaction's status, whatever the id: a ping asks about one that cannot exist. */
	public void mockGetAnyTransactionStatus(HttpResponse response) {
		mockServer.mock(commonRequests.get("/dcbService/transactions/[^/]+/status"), response);
	}

	public void mockGetTransactionStatus(String transactionId, String status) {
		mockGetTransactionStatus(transactionId, okJson(TransactionStatus.builder().status(status).build()));
	}

	public void mockGetTransactionStatus(String transactionId, HttpResponse response) {
		mockServer.mockGet(getTransactionStatusPath(transactionId), response);
	}

	/** Answers the first {@code times} reads only; a later mock answers the reads after. */
	public void mockGetTransactionStatus(String transactionId, String status, Times times) {
		mockServer.mock(commonRequests.get(getTransactionStatusPath(transactionId)),
			okJson(TransactionStatus.builder().status(status).build()), times);
	}

	public void mockUpdateTransaction(String transactionId) {
		mockUpdateTransaction(transactionId, noContent());
	}

	public void mockUpdateTransaction(String transactionId, HttpResponse response) {
		mockServer.mockPut(updateTransactionPath(transactionId), response);
	}

	// PUT .../{id}/status, body-matched on the target status only (ignores other serialized fields), so
	// successive status PUTs can be mocked independently - e.g. deleteHold's CLOSE-then-CANCEL fallback.
	public void mockUpdateTransactionStatus(String transactionId, String status, HttpResponse response) {
		mockServer.mock(commonRequests.put(getTransactionStatusPath(transactionId))
			.withBody(json("{\"status\":\"" + status + "\"}", MatchType.ONLY_MATCHING_FIELDS)), response);
	}

	public void verifyUpdateTransaction(String transactionId, UpdateTransactionRequest expectedRequest) {
		mockServer.verifyPut(updateTransactionPath(transactionId), expectedRequest);
	}

	public void verifyUpdateTransactionStatus(String transactionId, String status) {
		mockServer.verify(commonRequests.put(getTransactionStatusPath(transactionId))
			.withBody(json("{\"status\":\"" + status + "\"}", MatchType.ONLY_MATCHING_FIELDS)));
	}

	public void verifyNoUpdateTransaction(String transactionId) {
		mockServer.verifyPutNever(updateTransactionPath(transactionId));
	}

	void mockRenewTransaction(String transactionId, Object responseBody) {
		mockServer.mockPut(renewTransactionPath(transactionId), responseBody);
	}

	void mockRenewTransaction(String transactionId, HttpResponse response) {
		mockServer.mock(renewTransactionRequest(transactionId), response);
	}

	public void verifyRenewTransaction(String transactionId) {
		mockServer.verifyPut(renewTransactionPath(transactionId));
	}

	private HttpRequest renewTransactionRequest(String transactionId) {
		return commonRequests.put(renewTransactionPath(transactionId));
	}

	private static String createTransactionPath() {
		// This has to be unspecific as the transaction ID is generated internally
		return "/dcbService/transactions/.*";
	}

	private static String getTransactionStatusPath(String transactionId) {
		return "/dcbService/transactions/%s/status".formatted(transactionId);
	}

	private static String updateTransactionPath(String transactionId) {
		return "/dcbService/transactions/%s".formatted(transactionId);
	}

	private static String renewTransactionPath(String transactionId) {
		return "/dcbService/transactions/%s/renew".formatted(transactionId);
	}

	public void mockQueryItemsByBarcode(String barcode, String jsonResourcePath) {
		mockServer.mockGet("/inventory/items", "query", "barcode==\"" + barcode + "\"",
			okJson(mockServer.getResource(jsonResourcePath)));
	}

	public void mockQueryItemsByBarcode(String barcode, HttpResponse response) {
		mockServer.mockGet("/inventory/items", "query", "barcode==\"" + barcode + "\"", response);
	}

	public void mockQueryItemsById(String itemId, String inventoryStatus) {
		mockServer.mockGet("/inventory/items", "query", "id==\"" + itemId + "\"",
			okJson(InventoryItemCollection.builder()
				.items(List.of(InventoryItem.builder()
					.id(itemId)
					.status(InventoryItemStatus.builder().name(inventoryStatus).build())
					.build()))
				.build()));
	}

	public void mockQueryItemsByIdNotFound(String itemId) {
		mockServer.mockGet("/inventory/items", "query", "id==\"" + itemId + "\"",
			okJson(InventoryItemCollection.builder().items(List.of()).build()));
	}

	public void mockQueryItemsById(String itemId, HttpResponse response) {
		mockServer.mockGet("/inventory/items", "query", "id==\"" + itemId + "\"", response);
	}

	public void mockQueryInstancesByHoldingsRecordId(String holdingsRecordId, String jsonResourcePath) {
		mockServer.mockGet("/inventory/instances", "query", "holdingsRecords.id==\"" + holdingsRecordId + "\"",
			okJson(mockServer.getResource(jsonResourcePath)));
	}

	public void mockQueryInstancesByHoldingsRecordId(String holdingsRecordId, HttpResponse response) {
		mockServer.mockGet("/inventory/instances", "query", "holdingsRecords.id==\"" + holdingsRecordId + "\"",
			response);
	}

	@Serdeable
	@Builder
	@Value
	public static class ErrorResponse {
		Integer code;
		String errorMessage;
	}
}
