package org.olf.dcb.core.audit;

import java.time.Clock;
import java.time.Duration;

import io.micronaut.context.annotation.Context;
import io.micronaut.context.annotation.Requires;
import io.micronaut.scheduling.annotation.Scheduled;
import jakarta.annotation.PostConstruct;
import lombok.extern.slf4j.Slf4j;
import reactor.core.publisher.Mono;
import services.k_int.micronaut.scheduling.processor.AppTask;

/**
 * Purges the data change log daily, to the retention the consortium set. Present only when
 * dcb.data-change-log.retention is set; without it, nothing is purged automatically.
 */
@Slf4j
// Created at startup, not at the first run, so the retention in force is logged when the service starts
@Context
@Requires(bean = DataChangeLogRetentionConfig.class)
public class DataChangeLogRetentionJob {
	private final DataChangeLogRetentionConfig config;
	private final DataChangeLogPurgeService purgeService;
	private final Clock clock;
	private final Duration retention;

	public DataChangeLogRetentionJob(DataChangeLogRetentionConfig config, DataChangeLogPurgeService purgeService) {
		this.config = config;
		this.purgeService = purgeService;
		this.clock = Clock.systemUTC();
		this.retention = config.getRetention().compareTo(DataChangeUndoService.WINDOW) < 0
			? DataChangeUndoService.WINDOW
			: config.getRetention();
	}

	@PostConstruct
	void logRetention() {
		if (!retention.equals(config.getRetention())) {
			log.warn("{} is {}, shorter than the {} days a change can be undone for, so {} days is used",
				DataChangeLogRetentionConfig.RETENTION, config.getRetention(), retention.toDays(), retention.toDays());
		}

		log.info("Data change log retention: entries older than {} are purged daily", retention);
	}

	/** The retention in force: the configured one, raised to the undo window when it is shorter. */
	Duration retention() {
		return retention;
	}

	@AppTask
	@Scheduled(initialDelay = "20m", fixedDelay = "24h")
	public void scheduledPurge() {
		purge()
			.doOnError(error -> log.error("Data change log retention purge failed", error))
			.subscribe();
	}

	/** One day's purge, repeated while a bounded call says more remain. */
	public Mono<Long> purge() {
		final var cutoff = clock.instant().minus(retention);
		final var context = AuditContext.system("data change log retention")
			.because("Older than the retention of %d days".formatted(retention.toDays()), null, null);

		return purgeService.purgeBefore(cutoff, context)
			.expand(result -> result.more() ? purgeService.purgeBefore(cutoff, context) : Mono.empty())
			.map(DataChangeLogPurgeService.Result::deleted)
			.reduce(0L, Long::sum);
	}
}
