package org.olf.dcb.core.interaction.sierra;

import java.util.HashMap;
import java.util.Map;

import org.olf.dcb.core.interaction.AbstractHttpResponseProblem;
import org.olf.dcb.core.interaction.RecordOnHoldRefusal;

import io.micronaut.core.annotation.Nullable;
import io.micronaut.http.HttpRequest;
import io.micronaut.http.client.exceptions.HttpClientResponseException;

/**
 * Sierra refused to delete a record because a hold is still on it (409, code 159). The title says
 * so in words a library's staff can act on and the detail says what to do; Sierra's own code and
 * description stay in the response body recorded with it.
 */
public class SierraRecordOnHoldProblem extends AbstractHttpResponseProblem implements RecordOnHoldRefusal {
	private final String recordType;
	private final String localId;
	private final String hostLmsCode;
	private final transient HttpClientResponseException response;
	private final transient HttpRequest<?> request;

	SierraRecordOnHoldProblem(String recordType, String localId, String hostLmsCode,
		HttpClientResponseException response, HttpRequest<?> request) {

		this(recordType, localId, hostLmsCode, null, response, request);
	}

	private SierraRecordOnHoldProblem(String recordType, String localId, String hostLmsCode,
		@Nullable Integer holdCount, HttpClientResponseException response, HttpRequest<?> request) {

		super(title(recordType, localId, hostLmsCode, holdCount), detail(recordType, localId),
			response, request, additionalData(recordType, localId, holdCount));

		this.recordType = recordType;
		this.localId = localId;
		this.hostLmsCode = hostLmsCode;
		this.response = response;
		this.request = request;
	}

	SierraRecordOnHoldProblem withHoldCount(@Nullable Integer holdCount) {
		return new SierraRecordOnHoldProblem(recordType, localId, hostLmsCode, holdCount, response, request);
	}

	String getRecordType() {
		return recordType;
	}

	String getLocalId() {
		return localId;
	}

	private static String title(String recordType, String localId, String hostLmsCode,
		@Nullable Integer holdCount) {

		final var refused = "The library's Sierra system (%s) refused to delete %s %s because a hold is still on it"
			.formatted(hostLmsCode, recordType, localId);

		return holdCount == null
			? refused
			: refused + " (Sierra counts %d %s on it)".formatted(holdCount, holdCount == 1 ? "hold" : "holds");
	}

	private static String detail(String recordType, String localId) {
		return ("In Sierra, find and cancel the hold on %1$s %2$s, then run this request's cleanup again. "
			+ "Or delete %1$s %2$s in Sierra by hand.").formatted(recordType, localId);
	}

	private static Map<String, Object> additionalData(String recordType, String localId,
		@Nullable Integer holdCount) {

		final var data = new HashMap<String, Object>();

		data.put("recordType", recordType);
		data.put("localRecordId", localId);
		data.put("holdCount", holdCount != null ? holdCount : "Unknown");

		return data;
	}
}
