package org.olf.dcb.core.deletion;

import org.olf.dcb.core.InstanceConfig;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import io.micronaut.context.annotation.ConfigurationProperties;
import io.micronaut.context.annotation.Context;
import io.micronaut.core.annotation.Nullable;
import io.micronaut.core.annotation.Vetoed;

/**
 * How many deletion batches may run at once across the consortium. Each holds one database
 * connection while it runs, and all of them may run on one instance, so the limit is held to half
 * that instance's connection budget. An absent or unreadable setting defaults to {@value #DEFAULT}.
 * Values outside {@value #MIN} to {@value #MAX} or above half the budget are capped with a warning.
 */
@Context
@ConfigurationProperties("dcb.deletion")
public interface DeletionConfig {
	String MAX_CONCURRENT_BATCHES = "dcb.deletion.max-concurrent-batches";

	int DEFAULT = 2;
	int MIN = 1;
	int MAX = 16;

	@Nullable String getMaxConcurrentBatches();
	InstanceConfig getInstanceConfig();

	@Vetoed
	default int maxConcurrentBatches() {
		return batchLimit(getMaxConcurrentBatches(), getInstanceConfig().getPoolMaxSize());
	}

	@Vetoed
	static int validated(@Nullable String configured, @Nullable String poolMaxSize) {
		return batchLimit(configured, poolMaxSize == null ? null : parse(poolMaxSize));
	}

	@Vetoed
	private static int batchLimit(@Nullable String configured, @Nullable Integer pool) {
		Logger log = LoggerFactory.getLogger(DeletionConfig.class);
		final var parsed = configured == null ? null : parse(configured);

		if (configured != null && parsed == null) {
			log.warn("{} is \"{}\", not a whole number, so {} is used", MAX_CONCURRENT_BATCHES, configured, DEFAULT);
		}

		final int requested = parsed == null ? DEFAULT : parsed;
		final int inRange = Math.clamp(requested, MIN, MAX);

		if (inRange != requested) {
			log.warn("{} is {}, outside {} to {}, so {} is used", MAX_CONCURRENT_BATCHES, requested, MIN, MAX, inRange);
		}

		if (pool == null) {
			log.warn("Cannot check {} against the pool. Prefer the CPU-derived scaling.factor.",
				MAX_CONCURRENT_BATCHES);
			return inRange;
		}

		final int bounded = Math.min(inRange, Math.max(MIN, pool / 2));

		if (bounded != inRange) {
			log.warn("{} is {}. Each deletion batch holds one connection, so the limit is {} for a pool of {}. "
				+ "Prefer the CPU-derived scaling.factor.", MAX_CONCURRENT_BATCHES, inRange, bounded, pool);
		}

		return bounded;
	}

	@Vetoed
	private static @Nullable Integer parse(String text) {
		try {
			return Integer.valueOf(text.trim());
		}
		catch (NumberFormatException e) {
			return null;
		}
	}
}
