package org.olf.dcb.coordination.adapter.hazelcast;

import java.time.Instant;
import java.util.Date;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

import org.olf.dcb.coordination.NodePresence;
import org.olf.dcb.coordination.NodePresenceRegistry;

import com.hazelcast.core.HazelcastInstance;
import com.hazelcast.map.IMap;

import io.micronaut.context.annotation.Requires;
import jakarta.inject.Named;
import jakarta.inject.Singleton;
import lombok.extern.slf4j.Slf4j;
import reactor.core.publisher.Flux;
import reactor.core.scheduler.Schedulers;

@Singleton
@Named("hazelcast")
@Requires(property = "dcb.federation.presence-provider", value = "hazelcast", defaultValue = "hazelcast")
@Slf4j
class HazelcastNodePresenceRegistry implements NodePresenceRegistry {

	private static final String NODE_MAP = "DCBNodes";
	private static final String HEARTBEAT_KEY = "lastHeartbeat";

	private final HazelcastInstance hazelcast;

	HazelcastNodePresenceRegistry(@Named("hazelcastInstance") HazelcastInstance hazelcast) {
		this.hazelcast = hazelcast;
	}

	@Override
	public void registerLocalNode(boolean scheduledTasks) {
		Map<String, String> nodeInfo = new HashMap<>();
		nodeInfo.put("name", hazelcast.getName());
		nodeInfo.put("nodeStart", new Date().toString());
		nodeInfo.put("scheduledTasks", Boolean.toString(scheduledTasks));
		nodes().put(localNodeId(), nodeInfo);
	}

	@Override
	public void heartbeatLocalNode() {
		var nodes = nodes();
		var nodeId = localNodeId();
		var nodeInfo = nodes.get(nodeId);
		if (nodeInfo != null) {
			nodeInfo.put(HEARTBEAT_KEY, Long.toString(System.currentTimeMillis()));
			nodes.replace(nodeId, nodeInfo);
		}

		var cluster = hazelcast.getCluster();
		if (cluster.getMembers().iterator().next().localMember()) {
			var registeredNodes = nodes.keySet();
			Set<String> liveNodes = cluster.getMembers().stream()
				.map(member -> member.getUuid().toString())
				.collect(Collectors.toSet());
			for (var registeredNode : registeredNodes) {
				if (!liveNodes.contains(registeredNode)) {
					log.debug("Evicting departed node [{}]", registeredNode);
					nodes.remove(registeredNode);
				}
			}
		}
	}

	@Override
	public void deregisterLocalNode() {
		nodes().remove(localNodeId());
	}

	@Override
	public Flux<NodePresence> listNodes() {
		return Flux.defer(() -> Flux.fromIterable(nodes().entrySet()))
			.subscribeOn(Schedulers.boundedElastic())
			.map(HazelcastNodePresenceRegistry::toNodePresence);
	}

	private IMap<String, Map<String, String>> nodes() {
		return hazelcast.getMap(NODE_MAP);
	}

	private String localNodeId() {
		return hazelcast.getCluster().getLocalMember().getUuid().toString();
	}

	private static NodePresence toNodePresence(Map.Entry<String, Map<String, String>> node) {
		var fields = node.getValue();
		var heartbeat = Optional.ofNullable(fields.get(HEARTBEAT_KEY))
			.map(Long::parseLong)
			.map(Instant::ofEpochMilli);
		return new NodePresence(UUID.fromString(node.getKey()), fields.get("name"), fields.get("nodeStart"),
			Boolean.parseBoolean(fields.get("scheduledTasks")), heartbeat);
	}
}
