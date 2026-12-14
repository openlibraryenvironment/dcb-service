package services.k_int.r2dbc;

import org.olf.dcb.core.InstanceConfig;

import io.micronaut.context.annotation.Requires;
import io.micronaut.context.event.BeanCreatedEvent;
import io.micronaut.context.event.BeanCreatedEventListener;
import io.micronaut.core.annotation.NonNull;
import io.r2dbc.spi.ConnectionFactoryOptions;
import io.r2dbc.spi.Option;
import jakarta.inject.Singleton;
import lombok.extern.slf4j.Slf4j;

@Requires(bean = ConnectionFactoryOptions.class)
@Slf4j
@Singleton
public class DerrivedDefaultsAugmentor implements BeanCreatedEventListener<ConnectionFactoryOptions> {

	private static final int DEFAULT_INITIAL_SIZE = 5;
	private static final Option<Integer> OPT_MAX_SIZE = Option.valueOf("maxSize");
	private static final Option<Integer> OPT_INITIAL_SIZE = Option.valueOf("initialSize");

	private final InstanceConfig instanceConfig;

	public DerrivedDefaultsAugmentor(InstanceConfig instanceConfig) {
		this.instanceConfig = instanceConfig;
	}

	@Override
	public ConnectionFactoryOptions onCreated(@NonNull BeanCreatedEvent<ConnectionFactoryOptions> event) {

		log.atInfo().log("event: {}",event);
		
		var opts = event.getBean();
		var newOptsBuilder = ConnectionFactoryOptions.builder().from(opts);
		
		final int recommendedMaxSize = instanceConfig.getPoolMaxSize();
		final int maxSize;
		if (opts.hasOption(OPT_MAX_SIZE)) {
			maxSize = Integer.parseInt(opts.getRequiredValue(OPT_MAX_SIZE).toString());
			if (maxSize < recommendedMaxSize) {
				log.warn("R2DBC maxSize {} is below the scaling.factor recommendation of {}. "
					+ "Ingest and deletion may exhaust the pool and cause connection timeouts. "
					+ "Unset r2dbc.datasources.default.options.maxSize. Leave scaling.factor unset for "
					+ "CPU-based defaults or set it to tune concurrency.", maxSize, recommendedMaxSize);
			} else {
				log.info("Using specified pool size {}", maxSize);
			}
		} else {
			maxSize = recommendedMaxSize;
			log.info("Using recommended pool size {}", maxSize);
			newOptsBuilder.option(OPT_MAX_SIZE, maxSize);
		}
	
		if (!opts.hasOption(OPT_INITIAL_SIZE)) {
			// Keep the default initial size within the maximum on small CPU allocations.
			newOptsBuilder.option(OPT_INITIAL_SIZE, Math.min(DEFAULT_INITIAL_SIZE, maxSize));
		}
		
		return newOptsBuilder.build();
	}
}
