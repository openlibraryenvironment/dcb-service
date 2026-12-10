package org.olf.dcb.core.interaction.sierra;

import java.util.Map;

import org.olf.dcb.core.interaction.AbstractHttpResponseProblem;
import org.olf.dcb.core.interaction.RenewalRefusal;

import io.micronaut.core.annotation.Nullable;
import io.micronaut.http.HttpRequest;
import io.micronaut.http.client.exceptions.HttpClientResponseException;

/**
 * Sierra answered a renewal with a denial (code 132 or 134) that its loan rules will not lift by
 * themselves. Sierra's reason is in the response body recorded with it.
 */
public class SierraRenewalRefusedProblem extends AbstractHttpResponseProblem implements RenewalRefusal {
	// Sierra's description when its wording is not one DCB recognises, so that a reworded message is noticed
	@Nullable
	private final String unrecognisedWording;

	SierraRenewalRefusedProblem(String checkoutId, String hostLmsCode,
		HttpClientResponseException response, HttpRequest<?> request, @Nullable String unrecognisedWording) {

		super("The library's Sierra system (%s) refused to renew checkout %s".formatted(hostLmsCode, checkoutId),
			"Sierra's loan rules do not allow this renewal",
			response, request, Map.of("checkoutId", checkoutId));

		this.unrecognisedWording = unrecognisedWording;
	}

	@Nullable
	public String getUnrecognisedWording() {
		return unrecognisedWording;
	}
}
