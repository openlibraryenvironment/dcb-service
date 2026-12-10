package org.olf.dcb.core.interaction.sierra;

import static org.olf.dcb.core.interaction.sierra.SierraMockServerResponses.noRecordsFound;
import static org.olf.dcb.test.MockServerCommonResponses.noContent;
import static org.olf.dcb.utils.PropertyAccessUtils.getValue;

import java.util.List;
import java.util.Map;

import org.mockserver.model.HttpRequest;
import org.olf.dcb.test.MockServer;
import org.olf.dcb.test.MockServerCommonRequests;

import lombok.AllArgsConstructor;
import services.k_int.interaction.sierra.LinkResult;
import services.k_int.interaction.sierra.bibs.BibHoldCount;
import services.k_int.interaction.sierra.bibs.BibPatch;
import services.k_int.interaction.sierra.bibs.BibResult;
import services.k_int.interaction.sierra.bibs.BibResultSet;

@AllArgsConstructor
public class SierraBibsAPIFixture {
	private final MockServer mockServer;
	private final MockServerCommonRequests mockServerCommonRequests;

	public void createGetBibsMockWithQueryStringParameters(BibResult... bibs) {
		createGetBibsMockWithQueryStringParameters(List.of(bibs));
	}

	public void createGetBibsMockWithQueryStringParameters(List<BibResult> bibs) {
		mockServer.mock(mockServerCommonRequests.get(bibsPath())
				.withQueryStringParameter("updatedDate", "null")
				.withQueryStringParameter("suppressed", "false")
				.withQueryStringParameter("offset", "1")
				.withQueryStringParameter("locations", "a")
				.withQueryStringParameter("limit", "3")
				.withQueryStringParameter("deleted", "false")
				.withQueryStringParameter("createdDate", "null"),
			BibResultSet.builder()
				.entries(bibs)
				.start(0)
				.total(getValue(bibs, List::size, 0))
				.build());
	}

	/**
	 * @param afterId the last bib id the walk has read, or null for the first page, which is read by offset 0
	 */
	public void mockHarvestPage(String updatedSince, Long afterId, List<String> bibIds) {
		var request = mockServerCommonRequests.get(bibsPath())
			.withQueryStringParameter("updatedDate", "\\[" + updatedSince + "Z?,\\]");
		request = afterId == null
			? request.withQueryStringParameter("offset", "0")
			: request.withQueryStringParameter("id", "\\[" + (afterId + 1) + ",\\]");
		var entries = bibIds.stream().map(id -> Map.of("id", id)).toList();
		mockServer.mock(request, Map.of("entries", entries));
	}

	public void mockNoBibsAfterId(long lastId) {
		mockServer.mock(mockServerCommonRequests.get(bibsPath())
				.withQueryStringParameter("id", "\\[" + (lastId + 1) + ",\\]"),
			noRecordsFound());
	}

	public void createPostBibsMock(BibPatch bibPatch, Integer returnId) {
		createPostBibsMockReturningLink(bibPatch, "https://sandbox.iii.com" + getBibPath(returnId));

		mockServer.mock(getCreatedBib(returnId), BibResult.builder()
			.id(String.valueOf(returnId))
			.build());
	}

	/**
	 * As {@link #createPostBibsMock}, after clearing any earlier create mock: tests that share a mock
	 * server and post the same bib otherwise all get the first test's bib id
	 */
	public void replacePostBibsMock(BibPatch bibPatch, Integer returnId) {
		mockServer.clear(mockServerCommonRequests.post(bibsPath()));

		createPostBibsMock(bibPatch, returnId);
	}

	/** A key that may create a bib but lacks Bibs_Read, so Sierra refuses to show it */
	public void createPostBibsMockThatTheKeyMayNotRead(BibPatch bibPatch, Integer returnId) {
		createPostBibsMockReturningLink(bibPatch, "https://sandbox.iii.com" + getBibPath(returnId));

		mockServer.mock(getCreatedBib(returnId), org.mockserver.model.HttpResponse.response().withStatusCode(403));
	}

	public void createPostBibsMockThatNeverReadsBack(BibPatch bibPatch, Integer returnId) {
		createPostBibsMockReturningLink(bibPatch, "https://sandbox.iii.com" + getBibPath(returnId));

		mockServer.mock(getCreatedBib(returnId), noRecordsFound());
	}

	public void createPostBibsMockReturningLink(BibPatch bibPatch, String link) {
		mockServer.mockPost(bibsPath(), bibPatch, LinkResult.builder().link(link).build());
	}

	private HttpRequest getCreatedBib(Object bibId) {
		return mockServerCommonRequests.get(getBibPath(bibId))
			.withQueryStringParameter("fields", "id,createdDate,fixedFields");
	}

	public void mockGetBibHoldCount(String bibId, int holdCount) {
		mockServer.mock(mockServerCommonRequests.get(getBibPath(bibId))
				.withQueryStringParameter("fields", "holdCount"),
			BibHoldCount.builder().id(bibId).holdCount(holdCount).build());
	}

	/** Sierra leaves holdCount out of a bib with no title holds */
	public void mockGetBibWithNoHoldCount(String bibId) {
		mockServer.mock(mockServerCommonRequests.get(getBibPath(bibId))
				.withQueryStringParameter("fields", "holdCount"),
			BibHoldCount.builder().id(bibId).build());
	}

	public void mockGetBibHoldCountServerError(String bibId) {
		mockServer.mock(mockServerCommonRequests.get(getBibPath(bibId))
				.withQueryStringParameter("fields", "holdCount"),
			SierraMockServerResponses.serverError());
	}

	public void verifyGetBibNeverMade(String bibId) {
		mockServer.verifyNever(mockServerCommonRequests.get(getBibPath(bibId)));
	}

	public void mockDeleteBib(String bibId) {
		mockServer.replaceMock(mockServerCommonRequests.delete(getBibPath(bibId)), noContent());
	}

	public void mockDeleteBibAlreadyDeleted(String bibId) {
		mockServer.replaceMock(mockServerCommonRequests.delete(getBibPath(bibId)), noRecordsFound());
	}

	public void mockDeleteBibRefusedBecauseOnHold(String bibId) {
		mockServer.replaceMock(mockServerCommonRequests.delete(getBibPath(bibId)),
			SierraMockServerResponses.recordOnHold());
	}

	public void mockDeleteBibServerError(String bibId) {
		mockServer.replaceMock(mockServerCommonRequests.delete(getBibPath(bibId)),
			SierraMockServerResponses.serverError());
	}

	public void verifyDeleteBibRequestMade(String bibId) {
		mockServer.verify(mockServerCommonRequests.delete(getBibPath(bibId)));
	}

	public void verifyDeleteBibRequestNeverMade(String bibId) {
		mockServer.verifyNever(mockServerCommonRequests.delete(getBibPath(bibId)));
	}

	private static String bibsPath() {
		return "/iii/sierra-api/v6/bibs";
	}

	private static String getBibPath(Object bibId) {
		return bibsPath() + "/" + bibId;
	}
}
