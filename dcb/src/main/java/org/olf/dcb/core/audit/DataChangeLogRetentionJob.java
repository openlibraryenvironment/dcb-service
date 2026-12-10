package org.olf.dcb.core.audit;

import java.time.Clock;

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
// Created at startup, not at the first run, so a retention shorter than the undo window stops startup
@Context
@Requires(bean = DataChangeLogRetentionConfig.class)
public class DataChangeLogRetentionJob {
	private final DataChangeLogRetentionConfig config;
	private final DataChangeLogPurgeService purgeService;
	private final Clock clock;

	public DataChangeLogRetentionJob(DataChangeLogRetentionConfig config, DataChangeLogPurgeService purgeService) {
		this.config = config;
		this.purgeService = purgeService;
		this.clock = Clock.systemUTC();
	}

	@PostConstruct
	void checkRetention() {
		if (config.getRetention().compareTo(DataChangeUndoService.WINDOW) < 0) {
			throw new IllegalStateException(DataChangeLogRetentionConfig.RETENTION
				+ " is shorter than the %d days a change can be undone for. Set it to at least that."
					.formatted(DataChangeUndoService.WINDOW.toDays()));
		}

		log.info("Data change log retention: entries older than {} are purged daily", config.getRetention());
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
		final var cutoff = clock.instant().minus(config.getRetention());
		final var context = AuditContext.system("data change log retention")
			.because("Older than the retention of %d days".formatted(config.getRetention().toDays()), null, null);

		return purgeService.purgeBefore(cutoff, context)
			.expand(result -> result.more() ? purgeService.purgeBefore(cutoff, context) : Mono.empty())
			.map(DataChangeLogPurgeService.Result::deleted)
			.reduce(0L, Long::sum);
	}
}
