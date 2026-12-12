package org.olf.dcb.security.discovery;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;

import org.junit.jupiter.api.Test;


/**
 * How DCB reads dcb.discovery.trusted-services-json, the one value an operator with no config file
 * to mount sets by environment variable: the services it lists, and what it refuses.
 */
class DiscoveryTrustedServicesTests {
	@Test
	void theWholeListIsOneJsonValue() {
		final var services = DiscoveryTrustedServices.parse("""
			[
			  {"service-id": "first-service",
			   "issuer": "https://first.example.org",
			   "jwks-uri": "https://first.example.org/jwks.json",
			   "client-id": "first-client"},
			  {"service-id": "second-service",
			   "issuer": "https://second.example.org",
			   "jwks-uri": "https://second.example.org/jwks.json"}
			]
			""");

		assertEquals(2, services.size());
		assertEquals("first-service", services.get(0).serviceId());
		assertEquals("https://first.example.org", services.get(0).issuer());
		assertEquals("https://first.example.org/jwks.json", services.get(0).jwksUri().toString());
		assertEquals("first-client", services.get(0).effectiveClientId());
		assertEquals("second-service", services.get(1).effectiveClientId(),
			"an entry with no client-id calls with the client named by its service-id");
	}

	/** Inline JWKS is how an egress-less deployment onboards. */
	@Test
	void anInlineJwksIsKept() {
		final var service = DiscoveryTrustedServices.parse("""
			[{"service-id": "offline-service", "issuer": "https://offline.example.org",
			  "jwks": {"keys": [{"kty": "RSA", "kid": "offline-1"}]}}]
			""").get(0);

		assertEquals("offline-service", service.serviceId());
		assertNull(service.jwksUri());
		assertTrue(service.jwks().containsKey("keys"), "the inline JWKS was dropped");
	}

	@Test
	void anAbsentListIsNoServices() {
		assertEquals(List.of(), DiscoveryTrustedServices.parse(null));
	}

	@Test
	void aBlankListIsRefused() {
		final var failure = assertThrows(IllegalArgumentException.class, () -> DiscoveryTrustedServices.parse("   "));

		assertTrue(failure.getMessage().contains("set but blank"), failure.getMessage());
	}

	@Test
	void aBlankFieldIsRefused() {
		assertThrows(IllegalArgumentException.class, () -> DiscoveryTrustedServices.parse("""
			[{"service-id": "x", "issuer": "https://x.example.org", "jwks-uri": "https://x.example.org/jwks.json",
			  "client-id": " "}]
			"""));
	}

	@Test
	void malformedJsonIsRefused() {
		assertThrows(IllegalArgumentException.class, () -> DiscoveryTrustedServices.parse("{not json"));
		assertThrows(IllegalArgumentException.class,
			() -> DiscoveryTrustedServices.parse("[\"a bare string, not an object\"]"));
	}
}
