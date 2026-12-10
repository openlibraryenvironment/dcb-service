package org.olf.dcb.core.audit;

import java.time.Duration;

import io.micronaut.context.annotation.ConfigurationProperties;
import io.micronaut.context.annotation.Context;
import io.micronaut.context.annotation.Requires;
import io.micronaut.core.annotation.NonNull;
import jakarta.validation.constraints.NotNull;

/**
 * How long the data change log is kept: each consortium's own decision, so there is no default.
 * With none set there is no bean, and nothing is purged automatically.
 */
@Context
@Requires(property = DataChangeLogRetentionConfig.RETENTION)
@ConfigurationProperties(DataChangeLogRetentionConfig.ROOT)
public interface DataChangeLogRetentionConfig {
	String ROOT = "dcb.data-change-log";
	String RETENTION = ROOT + ".retention";

	/** Entries older than this are purged daily. Shorter than the undo window, the undo window is used. */
	@NotNull
	@NonNull
	Duration getRetention();
}
