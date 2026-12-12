package org.olf.dcb.core.api;

import java.util.UUID;

import org.olf.dcb.core.deletion.DeletionJobView;
import org.olf.dcb.core.deletion.DeletionJobService;
import org.olf.dcb.security.RoleNames;

import io.micronaut.core.annotation.NonNull;
import io.micronaut.http.annotation.Controller;
import io.micronaut.http.annotation.Get;
import io.micronaut.security.annotation.Secured;
import io.micronaut.validation.Validated;
import reactor.core.publisher.Mono;

/** A deletion job's state, where {@code DELETE /hostlmss/{id}} says to look. Not found is 404. */
@Controller("/deletions")
@Validated
@Secured({RoleNames.ADMINISTRATOR, RoleNames.CONSORTIUM_ADMIN})
public class DeletionsController {
	private final DeletionJobService jobs;

	public DeletionsController(DeletionJobService jobs) {
		this.jobs = jobs;
	}

	@Get("/{jobId}")
	public Mono<DeletionJobView> deletion(@NonNull UUID jobId) {
		return jobs.find(jobId);
	}
}
