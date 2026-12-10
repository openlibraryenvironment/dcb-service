package org.olf.dcb.api;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.is;

import org.junit.jupiter.api.Test;
import org.olf.dcb.core.api.discovery.DiscoveryRequestChangesController;
import org.olf.dcb.test.DcbTest;

import io.micronaut.context.ApplicationContext;
import io.micronaut.context.annotation.Property;
import jakarta.inject.Inject;

@DcbTest
@Property(name = "dcb.discovery.enabled", value = "true")
class DiscoveryRequestChangesSwitchTests {
	@Inject
	private ApplicationContext applicationContext;

	@Test
	void theChangedSinceRouteIsAbsentUnlessItIsSwitchedOn() {
		assertThat(applicationContext.findBean(DiscoveryRequestChangesController.class).isPresent(), is(false));
	}
}
