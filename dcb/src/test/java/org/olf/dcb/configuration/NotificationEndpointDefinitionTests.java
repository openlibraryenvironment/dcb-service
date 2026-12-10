package org.olf.dcb.configuration;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.not;

import org.junit.jupiter.api.Test;

class NotificationEndpointDefinitionTests {
	@Test
	void shouldLeaveTheWebhookUrlOutOfItsDescription() {
		final var endpoint = new NotificationEndpointDefinition("team-channel");
		endpoint.setUrl("https://hooks.example.org/services/T000/B000/secret-part");

		assertThat(endpoint.toString(), not(containsString("hooks.example.org")));
		assertThat(endpoint.toString(), containsString("team-channel"));
	}
}
