package org.olf.dcb.core.api.discovery;

import static org.olf.dcb.security.RoleNames.DISCOVERY_SERVICE;

import java.time.Instant;
import java.util.UUID;

import org.olf.dcb.core.api.discovery.RequestChangesService.RequestChanges;
import org.olf.dcb.security.discovery.DiscoveryConfig;

import io.micronaut.context.annotation.Requires;
import io.micronaut.core.annotation.Nullable;
import io.micronaut.http.annotation.Controller;
import io.micronaut.http.annotation.Get;
import io.micronaut.http.annotation.QueryValue;
import io.micronaut.security.annotation.Secured;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import reactor.core.publisher.Mono;

/**
 * For the discovery service's own sign-in, not a patron's: no patron assertion is read, and nothing in
 * the answer identifies a patron.
 */
@Controller("/discovery/request-changes")
@Secured(DISCOVERY_SERVICE)
@Tag(name = "Discovery API")
@Requires(property = DiscoveryConfig.ENABLED, value = "true")
@Requires(property = DiscoveryConfig.REQUEST_CHANGES_ENABLED, value = "true")
public class DiscoveryRequestChangesController {
	private final RequestChangesService requestChangesService;

	public DiscoveryRequestChangesController(RequestChangesService requestChangesService) {
		this.requestChangesService = requestChangesService;
	}

	@Operation(summary = "Requests changed since a moment",
		description = "Every request changed after `since`, oldest change first, a page at a time: id, raw status, "
			+ "discoveryStatus, the failure code for a request in Error, and when it changed. No patron, library or "
			+ "title detail: match the ids you placed. Page with the `next` cursor: pass its since and afterId back. "
			+ "`size` defaults to 100 and is at most 200. Meant for polling, at most once a minute.")
	@Get
	public Mono<RequestChanges> changesSince(@QueryValue Instant since, @Nullable @QueryValue UUID afterId,
		@Nullable @QueryValue Integer size) {

		return requestChangesService.changesSince(since, afterId, size);
	}
}
