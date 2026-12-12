package org.olf.dcb.core.deletion;

import io.micronaut.context.annotation.Context;
import io.micronaut.context.annotation.Property;
import io.micronaut.core.annotation.Nullable;
import jakarta.inject.Inject;
import lombok.extern.slf4j.Slf4j;

/**
 * How many deletion batches may run at once across the consortium. Each holds one database
 * connection while it runs, and all of them may run on one instance, so the limit is held to half
 * that instance's R2DBC pool. Absent or unreadable means {@value #DEFAULT}; a value outside
 * {@value #MIN} to {@value #MAX}, or above half the pool, is brought within it with a warning.
 */
@Slf4j
@Context
public class DeletionConfig {
	public static final String MAX_CONCURRENT_BATCHES = "dcb.deletion.max-concurrent-batches";
	public static final String POOL_MAX_SIZE = "r2dbc.datasources.default.options.maxSize";

	static final int DEFAULT = 2;
	static final int MIN = 1;
	static final int MAX = 16;

	private final int maxConcurrentBatches;

	@Inject
	public DeletionConfig(
		@Property(name = MAX_CONCURRENT_BATCHES) @Nullable String maxConcurrentBatches,
		@Property(name = POOL_MAX_SIZE) @Nullable String poolMaxSize) {

		this.maxConcurrentBatches = validated(maxConcurrentBatches, poolMaxSize);
		log.info("Deletion runs up to {} batches at once", this.maxConcurrentBatches);
	}

	public int maxConcurrentBatches() {
		return maxConcurrentBatches;
	}

	static int validated(@Nullable String configured, @Nullable String poolMaxSize) {
		final var parsed = configured == null ? null : parse(configured);

		if (configured != null && parsed == null) {
			log.warn("{} is \"{}\", not a whole number, so {} is used", MAX_CONCURRENT_BATCHES, configured, DEFAULT);
		}

		final int requested = parsed == null ? DEFAULT : parsed;
		final int inRange = Math.clamp(requested, MIN, MAX);

		if (inRange != requested) {
			log.warn("{} is {}, outside {} to {}, so {} is used", MAX_CONCURRENT_BATCHES, requested, MIN, MAX, inRange);
		}

		final var pool = poolMaxSize == null ? null : parse(poolMaxSize);

		if (pool == null) {
			log.warn("{} is not a whole number, so {} cannot be checked against the pool", POOL_MAX_SIZE,
				MAX_CONCURRENT_BATCHES);
			return inRange;
		}

		final int bounded = Math.min(inRange, Math.max(MIN, pool / 2));

		if (bounded != inRange) {
			log.warn("{} is {}, more than half of {} ({}); each deletion batch holds one connection, so {} is used",
				MAX_CONCURRENT_BATCHES, inRange, POOL_MAX_SIZE, pool, bounded);
		}

		return bounded;
	}

	private static @Nullable Integer parse(String text) {
		try {
			return Integer.valueOf(text.trim());
		}
		catch (NumberFormatException e) {
			return null;
		}
	}
}
