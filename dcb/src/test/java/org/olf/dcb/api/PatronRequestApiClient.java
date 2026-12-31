package org.olf.dcb.api;

import static org.apache.commons.lang3.StringUtils.abbreviate;
import static org.olf.dcb.security.RoleNames.ADMINISTRATOR;

import java.util.List;
import java.util.UUID;

import org.olf.dcb.security.TestStaticTokenValidator;

import io.micronaut.core.annotation.Nullable;
import io.micronaut.http.HttpHeaders;
import io.micronaut.http.HttpRequest;
import io.micronaut.http.HttpResponse;
import io.micronaut.http.client.HttpClient;
import io.micronaut.http.client.annotation.Client;
import io.micronaut.http.client.exceptions.HttpClientResponseException;
import io.micronaut.runtime.server.EmbeddedServer;
import io.micronaut.serde.annotation.Serdeable;
import jakarta.inject.Singleton;
import lombok.Builder;
import lombok.Value;
import lombok.extern.slf4j.Slf4j;

@Singleton
@Slf4j
class PatronRequestApiClient {
	private final HttpClient httpClient;
	private final EmbeddedServer embeddedServer;
	private static final String accessToken = "test-patreq-client-token";

	public PatronRequestApiClient(@Client("/") HttpClient client, EmbeddedServer embeddedServer) {
		this.httpClient = client;
		this.embeddedServer = embeddedServer;

		TestStaticTokenValidator.add(accessToken, "test-patreq-client-token",
			List.of(ADMINISTRATOR));
	}

	HttpResponse<PlacedPatronRequest> placePatronRequest(UUID bibClusterId,
		String localId, String pickupLocationCode, String localSystemCode,
		String homeLibraryCode) {

		return placePatronRequest(PlacePatronRequestCommand.builder()
			.requestor(Requestor.builder()
				.localId(localId)
				.localSystemCode(localSystemCode)
				.homeLibraryCode(homeLibraryCode)
				.build())
			.citation(Citation.builder()
				.bibClusterId(bibClusterId)
				.build())
			.pickupLocation(PickupLocation.builder()
				.code(pickupLocationCode)
				.build())
			.build());
	}

	HttpResponse<PlacedPatronRequest> placePatronRequest(PlacePatronRequestCommand command) {
		return place("/patrons/requests/place", command);
	}

	/** Staff lending a copy on site to a patron of another library: RET-EXP. */
	HttpResponse<PlacedPatronRequest> placeExpeditedCheckout(UUID bibClusterId,
		String localId, String pickupLocationCode, String localSystemCode,
		String homeLibraryCode) {

		return place("/patrons/requests/place/expeditedCheckout", PlacePatronRequestCommand.builder()
			.requestor(Requestor.builder()
				.localId(localId)
				.localSystemCode(localSystemCode)
				.homeLibraryCode(homeLibraryCode)
				.build())
			.citation(Citation.builder()
				.bibClusterId(bibClusterId)
				.build())
			.pickupLocation(PickupLocation.builder()
				.code(pickupLocationCode)
				.build())
			.build());
	}

	private HttpResponse<PlacedPatronRequest> place(String path, PlacePatronRequestCommand command) {
		final var blockingClient = httpClient.toBlocking();

		final var request = HttpRequest.POST(path, command)
			.bearerAuth(accessToken);

		try {
			return blockingClient.exchange(request, PlacedPatronRequest.class);
		} catch (HttpClientResponseException error) {
			final var response = error.getResponse();
			final var body = response.getBody(String.class).orElse("<empty>")
				.replace("\r", "\\r").replace("\n", "\\n");

			log.error(
				"Patron request API call failed: intendedUri={}, method={}, path={}, status={} {}, contentType={}, server={}, via={}, body={}",
				embeddedServer.getURI().resolve(request.getUri()), request.getMethod(), request.getPath(),
				response.code(), response.reason(),
				response.getContentType().map(Object::toString).orElse("<none>"),
				response.getHeaders().get(HttpHeaders.SERVER), response.getHeaders().get(HttpHeaders.VIA),
				abbreviate(body, 4096));

			throw error;
		}
	}

	HttpResponse<UUID> updatePatronRequest(UUID patronRequestId) {
		final var blockingClient = httpClient.toBlocking();

		final var request = HttpRequest.POST("/patrons/requests/" + patronRequestId + "/update", patronRequestId)
			.bearerAuth(accessToken);

		return blockingClient.exchange(request, UUID.class);
	}

	HttpResponse<String> cleanupPatronRequest(UUID patronRequestId) {
		return cleanupPatronRequest(patronRequestId, false);
	}

	HttpResponse<String> cleanupPatronRequest(UUID patronRequestId, boolean force) {
		final var blockingClient = httpClient.toBlocking();

		final var request = HttpRequest.POST(
				"/patrons/requests/" + patronRequestId + "/transition/cleanup?force=" + force, patronRequestId)
			.bearerAuth(accessToken);

		return blockingClient.exchange(request, String.class);
	}

	HttpResponse<UUID> rollbackPatronRequest(UUID patronRequestId) {
		final var blockingClient = httpClient.toBlocking();

		final var request = HttpRequest.POST("/patrons/requests/" + patronRequestId + "/rollback", patronRequestId)
			.bearerAuth(accessToken);

		return blockingClient.exchange(request, UUID.class);
	}

	public void removeTokenFromValidTokens() {
			TestStaticTokenValidator.invalidateToken(accessToken);
	}

	@Serdeable
	@Value
	@Builder
	public static class PlacePatronRequestCommand {
		@Nullable Citation citation;
		@Nullable Requestor requestor;
		@Nullable PickupLocation pickupLocation;
		@Nullable Item item;
	}

	@Serdeable
	@Value
	public static class PlacedPatronRequest {
		@Nullable UUID id;
		@Nullable Citation citation;
		@Nullable Requestor requestor;
		@Nullable PickupLocation pickupLocation;
		// Mirrors PatronRequestView: the place response carries the status as the bare
		// state machine name, not the {code, errorMessage} object the admin view returns.
		@Nullable String status;
		@Nullable String activeWorkflow;
		@Nullable LocalRequest localRequest;

		@Serdeable
		@Value
		public static class LocalRequest {
			@Nullable String id;
			@Nullable String status;
		}
	}

	@Serdeable
	@Value
	@Builder
	public static class Citation {
		@Nullable UUID bibClusterId;
		@Nullable String volumeDesignator;
	}

	@Serdeable
	@Value
	@Builder
	public static class Requestor {
		@Nullable String localId;
		@Nullable String localSystemCode;
		@Nullable String homeLibraryCode;
		@Nullable String agencyCode;
	}

	@Serdeable
	@Value
	@Builder
	public static class PickupLocation {
		@Nullable String code;
	}

	@Serdeable
	@Value
	@Builder
	public static class Item {
		@Nullable String localId;
		@Nullable String localSystemCode;	// host LMS code
		@Nullable String agencyCode;
	}
}
