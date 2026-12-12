package org.olf.dcb.core.interaction.polaris;

import static io.micronaut.http.HttpHeaders.AUTHORIZATION;
import static io.micronaut.http.HttpMethod.POST;
import static io.micronaut.http.MediaType.APPLICATION_JSON;
import static org.olf.dcb.core.interaction.polaris.PolarisTokenCache.TokenKind.APPLICATION_SERVICES;

import java.time.Duration;
import java.util.Base64;

import org.olf.dcb.core.interaction.PingFailure;

import com.fasterxml.jackson.annotation.JsonProperty;

import io.micronaut.http.HttpRequest;
import io.micronaut.http.MutableHttpRequest;
import io.micronaut.http.uri.UriBuilder;
import io.micronaut.serde.annotation.Serdeable;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.ToString;
import lombok.extern.slf4j.Slf4j;
import reactor.core.publisher.Mono;
import reactor.util.retry.Retry;
import reactor.util.retry.RetryBackoffSpec;

@Slf4j
class ApplicationServicesAuthFilter {
	// Signing in changes nothing at Polaris, so a sign-in that never got an answer is safe to send
	// once more. The calls behind it, a hold or a checkout, are never retried this way.
	private RetryBackoffSpec oneMoreSignInIfUnanswered() {
		return Retry.backoff(1, client.waits().getPolarisSignInRetry())
			// The problem raised for an unanswered call keeps no cause, only a marker that classify reads
			.filter(error -> PingFailure.UNREACHABLE.equals(PingFailure.classify(error)))
			.onRetryExhaustedThrow((spec, signal) -> signal.failure());
	}

	private final PolarisLmsClient client;
	private final PolarisConfig polarisConfig;
	private final PolarisTokenCache tokenCache;

	public ApplicationServicesAuthFilter(PolarisLmsClient client, PolarisConfig polarisConfig,
		PolarisTokenCache tokenCache) {

		this.client = client;
		this.polarisConfig = polarisConfig;
		this.tokenCache = tokenCache;
	}

	Mono<MutableHttpRequest<?>> basicAuth(MutableHttpRequest<?> request) {
		// Cached per Host LMS rather than held here: this filter is rebuilt for every
		// PolarisLmsClient, so anything kept on the instance would be authenticated afresh
		// on every single request.
		return tokenCache.get(client.getHostLmsCode(), APPLICATION_SERVICES,
				polarisConfig.getTokenCacheMaxTtl(),
				token -> PolarisDates.ttlFromAuthExpDate(token.getAuthExpDate()),
				this::staffAuthenticator)
			.map(validToken -> {
				final var token = validToken.getAccessToken();
				final var secret = validToken.getAccessSecret();

				if (!request.getPath().contains("/authentication/staffuser")) {
					// update request
					final var domain = polarisConfig.getServicesSiteDomain();
					final var authorization = "PAS " + domain + ":" + token + ":" + secret;

					return request.header(AUTHORIZATION, authorization);
				}

				return request;
			}).doOnSuccess(req -> log.debug("Request '{}' completed staff auth.", req.getPath()));
	}

	private Mono<AuthToken> staffAuthenticator() {
		return Mono.just(UriBuilder.of( staffAuthenticatorPath() ).build())
			.map(uri -> client.isApplicationServicesBaseUrlPresent()
				? client.overrideResolve(uri)
				: client.defaultResolve(uri))
			.map(resolvedUri -> HttpRequest.create(POST, resolvedUri.toString()).accept(APPLICATION_JSON))
			.map(this::staffAuthorization)
			// empty body needs to be passed to make successful call
			.map(request -> request.body(""))
			.flatMap(request -> client.exchangeWithoutAuthRetry(request, AuthToken.class, Boolean.TRUE)
				.retryWhen(oneMoreSignInIfUnanswered()))
			.flatMap(response -> Mono.justOrEmpty(response.getBody()));
	}

	private String staffAuthenticatorPath() {
		final String version = polarisConfig.getServicesVersion();
		final String language = polarisConfig.getServicesLanguage();
		final String product = polarisConfig.getServicesProductId();
		final String parameters = "/polaris.applicationservices/api/" + version + "/" + language + "/" + product;
		return parameters + "/authentication/staffuser";
	}

	private MutableHttpRequest<?> staffAuthorization (MutableHttpRequest<?> request) {
		// Calculate the authentication header value
		final var id = polarisConfig.getDomainId();
		final var username = polarisConfig.getStaffUsername();
		final var password = polarisConfig.getStaffPassword();

		final var string = id + "\\" + username + ":" + password;
		final var signature = Base64.getEncoder().encodeToString(string.getBytes());
		final var token = "Basic " + signature;

		return request.header(AUTHORIZATION, token);
	}

	@Builder
	@Data
	@AllArgsConstructor
	@Serdeable
	public static class AuthToken {
		@JsonProperty("SiteDomain")
		private String siteDomain;
		@JsonProperty("UserDomain")
		private String userDomain;
		// See PAPIAuthFilter.AuthToken: excluded so that logging the token cannot print
		// the credential.
		@ToString.Exclude
		@JsonProperty("AccessToken")
		private String accessToken;
		@ToString.Exclude
		@JsonProperty("AccessSecret")
		private String accessSecret;
		@JsonProperty("AuthExpDate")
		private String authExpDate;
		@JsonProperty("PolarisUser")
		private PolarisUser polarisUser;
		@JsonProperty("ERMSNetworkAddress")
		private String ermsNetworkAddress;
		@JsonProperty("DataSource")
		private String dataSource;
	}

	@Builder
	@Data
	@AllArgsConstructor
	@Serdeable
	public static class PolarisUser {
		@JsonProperty("PolarisUserID")
		private Integer polarisUserID;
		@JsonProperty("OrganizationID")
		private Integer organizationID;
		@JsonProperty("Name")
		private String name;
		@JsonProperty("BranchID")
		private Integer branchID;
		@JsonProperty("Enabled")
		private Boolean enabled;
		@JsonProperty("CreatorID")
		private Integer creatorID;
		@JsonProperty("ModifierID")
		private Integer modifierID;
		@JsonProperty("CreationDate")
		private String creationDate;
		@JsonProperty("ModificationDate")
		private String modificationDate;
	}
}
