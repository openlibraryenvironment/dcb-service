package org.olf.dcb.core.interaction.sierra;

import static io.micronaut.http.HttpHeaderValues.AUTHORIZATION_PREFIX_BASIC;
import static java.util.concurrent.TimeUnit.MILLISECONDS;
import static org.mockserver.matchers.Times.once;
import static org.mockserver.model.NottableString.not;
import static org.mockserver.model.NottableString.string;
import static org.olf.dcb.test.MockServerCommonResponses.okJson;
import static org.olf.dcb.test.MockServerCommonResponses.serverError;
import static org.olf.dcb.test.MockServerCommonResponses.unauthorised;

import java.time.Duration;
import java.util.Base64;
import java.util.Map;

import org.mockserver.matchers.Times;
import org.mockserver.model.HttpRequest;
import org.mockserver.verify.VerificationTimes;
import org.olf.dcb.test.MockServer;
import org.olf.dcb.test.MockServerCommonRequests;

import lombok.AllArgsConstructor;

@AllArgsConstructor
public class SierraLoginAPIFixture {
	private static final String LOGIN_PATH = "/iii/sierra-api/v6/token";

	private final MockServer mockServer;
	private final MockServerCommonRequests mockServerCommonRequests;

	public void successfulLoginFor(String key, String secret, String token) {
		// Default to only allowing 1 login attempt
		successfulLoginFor(key, secret, token, once());
	}

	public void successfulLoginFor(String key, String secret, String token, Times times) {
		mockServer.mock(loginRequest(key, secret), tokenResponse(token), times);
	}

	public void slowSuccessfulLoginFor(String key, String secret, String token, Duration delay) {
		mockServer.mock(loginRequest(key, secret),
			okJson(tokenResponse(token)).withDelay(MILLISECONDS, delay.toMillis()), Times.unlimited());
	}

	public void failedLoginFor(String key, String secret, Times times) {
		mockServer.mock(loginRequest(key, secret), serverError(), times);
	}

	public void verifyLogins(VerificationTimes times) {
		mockServer.verify(mockServerCommonRequests.post(LOGIN_PATH), times);
	}

	private HttpRequest loginRequest(String key, String secret) {
		return mockServerCommonRequests.post(LOGIN_PATH)
			.withHeader("Authorization", basicAuthCredentials(key, secret));
	}

	// A map because property names with underscores are harder to produce with serialisation
	private static Map<String, Object> tokenResponse(String token) {
		return Map.of(
			"access_token", token,
			"token_type", "Bearer",
			"expires_in", 3600);
	}

	public void failLoginsForAnyOtherCredentials(String key, String secret) {
		// Any other login attempt should fail
		mockServer.mock(mockServerCommonRequests.post(LOGIN_PATH)
			.withHeader(string("Authorization"), not(basicAuthCredentials(key, secret))), unauthorised());
	}

	private static String basicAuthCredentials(String key, String secret) {
		final var basicAuthHash = Base64.getEncoder()
			.encodeToString((key + ':' + secret)
			.getBytes());

		return AUTHORIZATION_PREFIX_BASIC + ' ' + basicAuthHash;
	}
}
