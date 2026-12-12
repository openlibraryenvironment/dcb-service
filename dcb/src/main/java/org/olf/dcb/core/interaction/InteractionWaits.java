package org.olf.dcb.core.interaction;

import java.time.Duration;

import io.micronaut.context.annotation.ConfigurationProperties;

/**
 * How long an adapter waits before asking a Host LMS again. The defaults suit a live system, and
 * a deployment has no reason to change them; the tests shorten them, as they ask MockServer, which
 * answers at once.
 */
@ConfigurationProperties(InteractionWaits.PREFIX)
public class InteractionWaits {
	public static final String PREFIX = "dcb.interaction.waits";

	/** As shipped, for an adapter built outside the container. */
	public static final InteractionWaits DEFAULTS = new InteractionWaits();

	private Duration polarisSignInRetry = Duration.ofSeconds(2);
	private Duration polarisHarvestPageRetry = Duration.ofSeconds(2);
	private Duration polarisHoldLookup = Duration.ofSeconds(2);
	private Duration sierraReadBackFirst = Duration.ofMillis(250);
	private Duration sierraReadBackMax = Duration.ofSeconds(2);

	/** Before a Polaris staff sign-in that got no answer is sent once more. */
	public Duration getPolarisSignInRetry() {
		return polarisSignInRetry;
	}

	public void setPolarisSignInRetry(Duration polarisSignInRetry) {
		this.polarisSignInRetry = polarisSignInRetry;
	}

	/** The first backoff before a failed Polaris harvest page is fetched again. */
	public Duration getPolarisHarvestPageRetry() {
		return polarisHarvestPageRetry;
	}

	public void setPolarisHarvestPageRetry(Duration polarisHarvestPageRetry) {
		this.polarisHarvestPageRetry = polarisHarvestPageRetry;
	}

	/** Before reading back the holds of a Polaris patron a hold has just been placed for. */
	public Duration getPolarisHoldLookup() {
		return polarisHoldLookup;
	}

	public void setPolarisHoldLookup(Duration polarisHoldLookup) {
		this.polarisHoldLookup = polarisHoldLookup;
	}

	/** The first backoff before reading back a record Sierra has just created. */
	public Duration getSierraReadBackFirst() {
		return sierraReadBackFirst;
	}

	public void setSierraReadBackFirst(Duration sierraReadBackFirst) {
		this.sierraReadBackFirst = sierraReadBackFirst;
	}

	/** The longest backoff before reading back a record Sierra has just created. */
	public Duration getSierraReadBackMax() {
		return sierraReadBackMax;
	}

	public void setSierraReadBackMax(Duration sierraReadBackMax) {
		this.sierraReadBackMax = sierraReadBackMax;
	}
}
