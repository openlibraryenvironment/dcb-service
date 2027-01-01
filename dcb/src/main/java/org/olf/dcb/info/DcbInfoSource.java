package org.olf.dcb.info;

import java.util.HashMap;
import java.util.Map;
import java.util.Optional;
import java.util.regex.Pattern;

import org.olf.dcb.coordination.NodePresence;
import org.olf.dcb.coordination.NodePresenceRegistry;
import org.olf.dcb.core.AppConfig;
import org.olf.dcb.ingest.IngestSource;
import org.olf.dcb.ingest.IngestSourcesProvider;
import org.reactivestreams.Publisher;

import io.micronaut.context.annotation.Requires;
import io.micronaut.context.env.MapPropertySource;
import io.micronaut.context.env.PropertySource;
import io.micronaut.management.endpoint.info.InfoEndpoint;
import io.micronaut.management.endpoint.info.InfoSource;
import jakarta.inject.Singleton;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

@Singleton
@Requires(beans = InfoEndpoint.class)
@Requires(property = "endpoints.info.config.enabled", notEquals = "false")
public class DcbInfoSource implements InfoSource {

	private static final Pattern CLEAN_KEYS = Pattern.compile("(?>[^a-zA-Z0-9_\\n])+");

	private final IngestSourcesProvider[] ingestSourcesProviders;
	private final AppConfig appConfig;
	private final NodePresenceRegistry nodePresenceRegistry;

	public DcbInfoSource(IngestSourcesProvider[] ingestSourcesProviders, AppConfig appConfig,
			NodePresenceRegistry nodePresenceRegistry) {

		this.ingestSourcesProviders = ingestSourcesProviders;
		this.appConfig = appConfig;
		this.nodePresenceRegistry = nodePresenceRegistry;
	}

	/**
	 * Return dcb info
	 *
	 * @return DCB information we wish to expose
	 */
	@Override
	public Publisher<PropertySource> getSource() {
		return Flux.concat(getIngestSourceProperties(), getAppConfigProperties(), getNodeProperties())
				.reduceWith(HashMap<String, Object>::new, (combined, single) -> {
					combined.putAll(single);
					return combined;
				}).map(vals -> MapPropertySource.of("dcb-info-source", vals));
	}

	private Map<String, ?> ingestSourceProviderInfo(IngestSource source) {
		final String key = Optional.ofNullable(source.getName())
				.or(() -> Optional.of(source.toString()))
				.map(CLEAN_KEYS::matcher)
				.map( m -> m.replaceAll("-") )
			.get();
		
		final String prefix = "dcb.ingest.sources.%s".formatted(key);
		Map<String, Object> map = new HashMap<>();
		// Add any info for this source we wish to expose
		map.put(prefix + ".enabled", source.isEnabled());
		return map;
	}

	private Flux<Map<String, ?>> getIngestSourceProperties() {

		return Flux.fromArray(ingestSourcesProviders).map(IngestSourcesProvider::getIngestSources).flatMap(Flux::from)
				.map(this::ingestSourceProviderInfo);
	}

	private Mono<Map<String, ?>> getAppConfigProperties() {
		Map<String, Object> props = new HashMap<>();
		props.put("dcb.sheduled-tasks.enabled", appConfig.getScheduledTasks().isEnabled());
		return Mono.just(props);
	}

	private Mono<Map<String, ?>> getNodeProperties() {
		return nodePresenceRegistry.listNodes()
			.collectMap(node -> node.id().toString(), this::nodeProperties)
			.map(nodes -> Map.of("dcbNodes", nodes));
	}

	private Map<String, String> nodeProperties(NodePresence node) {
		Map<String, String> properties = new HashMap<>();
		properties.put("name", node.name());
		properties.put("nodeStart", node.nodeStart());
		properties.put("scheduledTasks", Boolean.toString(node.scheduledTasks()));
		node.lastHeartbeat().ifPresent(heartbeat ->
			properties.put("lastHeartbeat", Long.toString(heartbeat.toEpochMilli())));
		return properties;
	}
}
