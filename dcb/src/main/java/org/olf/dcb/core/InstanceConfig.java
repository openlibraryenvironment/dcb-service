package org.olf.dcb.core;

import org.slf4j.LoggerFactory;

import io.micronaut.context.annotation.ConfigurationProperties;
import io.micronaut.core.annotation.Nullable;
import io.micronaut.core.annotation.Vetoed;
import io.micronaut.core.bind.annotation.Bindable;

/** Controls how much work this service instance can run concurrently. */
@ConfigurationProperties("")
public interface InstanceConfig {
	Scaling getScaling();

	@ConfigurationProperties("scaling")
	interface Scaling {
		@Vetoed
		static String FACTOR = "scaling.factor";

		// Read the raw value so an invalid override can be distinguished from an absent one.
		// The JVM reports available CPUs. Override only if measurements on a virtualised
		// or containerised system show additional capacity.
		/** Defaults to the available CPU count, with a minimum of two. */
		@Nullable
		@Bindable("2")
		String getFactor();
	}

	// Only the scaling factor is bound. Veto derived values and helpers so Micronaut
	// does not treat them as additional configuration keys.
	@Vetoed
	default int getScalingFactor() {
		return scalingFactor(getScaling().getFactor());
	}

	@Vetoed
	default int getPoolMaxSize() {
		return recommendedPoolSize(getScalingFactor());
	}

	@Vetoed
	default int getIngestConcurrency() {
		// Reserve half the recommendation for the checkpoint transaction and other database work.
		return getPoolMaxSize() / 2;
	}

	// Reactor needs these calculations before Micronaut starts the application context.
	@Vetoed
	static int scalingFactor(@Nullable String configured) {
		// We now allow for a scaling factor to be explicitly set.
		if (configured == null) {
			// Default to the number of processors, with a min of 2.
			return Math.max(Runtime.getRuntime().availableProcessors(), 2);
		}
		try {
			int factor = Integer.parseInt(configured.trim());
			if (factor > 0) {
				return factor;
			}
		} catch (NumberFormatException ignored) {
			// Use the same fallback for malformed and non-positive values.
		}
		LoggerFactory.getLogger(InstanceConfig.class)
			.warn("Expected a positive integer for scaling.factor, got [{}]. Defaulting to 2.", configured);
		return 2;
	}

	@Vetoed
	static int recommendedPoolSize(int scalingFactor) {
		return Math.clamp((scalingFactor / 2) + 1, 5, Integer.MAX_VALUE);
	}
}
