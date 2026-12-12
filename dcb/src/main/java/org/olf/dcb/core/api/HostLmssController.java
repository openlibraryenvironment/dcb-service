package org.olf.dcb.core.api;

import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.olf.dcb.core.HostLmsDeletionGuard;
import org.olf.dcb.core.HostLmsService;
import org.olf.dcb.core.audit.ActorNameResolver;
import org.olf.dcb.core.audit.AuditedWrites;
import org.olf.dcb.core.deletion.DeletionBlocker;
import org.olf.dcb.core.deletion.DeletionJobService;
import org.olf.dcb.core.events.RulesetRelatedDataChangedEvent;
import org.olf.dcb.core.model.DataHostLms;
import org.olf.dcb.security.RoleNames;
import org.olf.dcb.security.StaffIdentity;
import org.olf.dcb.storage.HostLmsRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import io.micronaut.context.event.ApplicationEventPublisher;
import io.micronaut.core.annotation.NonNull;
import io.micronaut.core.annotation.Nullable;
import io.micronaut.data.model.Page;
import io.micronaut.data.model.Pageable;
import io.micronaut.http.HttpHeaders;
import io.micronaut.http.HttpResponse;
import io.micronaut.http.HttpStatus;
import io.micronaut.http.MutableHttpResponse;
import io.micronaut.http.annotation.Body;
import io.micronaut.http.annotation.Controller;
import io.micronaut.http.annotation.Delete;
import io.micronaut.http.annotation.Get;
import io.micronaut.http.annotation.Post;
import io.micronaut.http.annotation.QueryValue;
import io.micronaut.http.exceptions.HttpStatusException;
import io.micronaut.scheduling.TaskExecutors;
import io.micronaut.scheduling.annotation.ExecuteOn;
import io.micronaut.security.annotation.Secured;
import io.micronaut.security.authentication.Authentication;
import io.micronaut.validation.Validated;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.enums.ParameterIn;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import reactor.core.publisher.Mono;
import services.k_int.utils.UUIDUtils;

@Controller("/hostlmss")
@Validated
@Secured(RoleNames.ADMINISTRATOR)
@Tag(name = "Host LMS Api")
public class HostLmssController {

	private static final Logger log = LoggerFactory.getLogger(HostLmssController.class);

	private final HostLmsRepository hostLMSRepository;
	private final HostLmsService hostLmsService;
	private final ApplicationEventPublisher<RulesetRelatedDataChangedEvent> eventPublisher;
	private final AuditedWrites auditedWrites;
	private final ActorNameResolver actorNames;
	private final HostLmsDeletionGuard hostLmsDeletionGuard;
	private final DeletionJobService deletionJobs;
	private final StaffActionRateLimiter rateLimiter;

	public HostLmssController(
		HostLmsRepository hostLMSRepository,
		HostLmsService hostLmsService,
		ApplicationEventPublisher<RulesetRelatedDataChangedEvent> eventPublisher,
		AuditedWrites auditedWrites, ActorNameResolver actorNames,
		HostLmsDeletionGuard hostLmsDeletionGuard, DeletionJobService deletionJobs,
		StaffActionRateLimiter rateLimiter
	) {
		this.deletionJobs = deletionJobs;
		this.rateLimiter = rateLimiter;
		this.hostLMSRepository = hostLMSRepository;
		this.hostLmsService = hostLmsService;
		this.eventPublisher = eventPublisher;
		this.auditedWrites = auditedWrites;
		this.actorNames = actorNames;
		this.hostLmsDeletionGuard = hostLmsDeletionGuard;
	}

	@Operation(summary = "Browse HOST LMSs", description = "Paginate through the list of known host LMSs", parameters = {
			@Parameter(in = ParameterIn.QUERY, name = "number", description = "The page number", schema = @Schema(type = "integer", format = "int32"), example = "1"),
			@Parameter(in = ParameterIn.QUERY, name = "size", description = "The page size", schema = @Schema(type = "integer", format = "int32"), example = "100") })
	@Get("/{?pageable*}")
	public Mono<Page<DataHostLms>> list(@Parameter(hidden = true) @Valid Pageable pageable) {
		if (pageable == null) {
			pageable = Pageable.from(0, 100);
		}

		return Mono.from(hostLMSRepository.queryAll(pageable));
	}

	@Get("/{id}")
	public Mono<DataHostLms> show(UUID id) {
		return Mono.from(hostLMSRepository.findById(id));
	}

	@Post("/")
	public Mono<DataHostLms> postHostLMS(@Body DataHostLms hostLMS, @Nullable Authentication authentication) {
		// Should we always set the id, since it should follow a set format ??
		if (UUIDUtils.isEmpty(hostLMS.getId())) {
			hostLMS.setId(UUIDUtils.generateHostLmsId(hostLMS.getCode()));
		}
		return Mono.from(hostLMSRepository.existsById(hostLMS.getId()))
			.flatMap(exists -> auditedWrites.run(actorNames.contextOf(authentication, "host LMS API"),
				() -> Mono.fromDirect(exists ? hostLMSRepository.update(hostLMS) : hostLMSRepository.save(hostLMS))))
			.doOnSuccess(data -> {
				if (data != null) {
					log.debug("Raising event to clear suppression caches");
					eventPublisher.publishEvent( new RulesetRelatedDataChangedEvent(data) );
				}
			});
	}
	
	/**
	 * Starts a deletion job for the Host LMS alone: 202 with the job's location, or 409 with what
	 * still uses it. A Host LMS with libraries is deleted with them through GraphQL.
	 */
	@Delete("/{id}")
	@ExecuteOn(TaskExecutors.BLOCKING)
	public Mono<MutableHttpResponse<Object>> deleteHostLMS( @NonNull final UUID id, @Nullable Authentication authentication ) {
		final var identity = StaffIdentity.of(authentication)
			.orElseThrow(() -> new HttpStatusException(HttpStatus.FORBIDDEN,
				"This sign-in names no issuer or subject, so it cannot delete"));
		final var actor = new DeletionJobService.Actor(identity, actorNames.nameOf(authentication));

		return Mono.from(hostLMSRepository.findById(id))
			.flatMap(lms -> rateLimiter.limit(authentication, () -> deletionJobs.startHostLmsAlone(lms.getId(), actor))
				.flatMap(result -> result.started()
					? Mono.just(HttpResponse.accepted().header(HttpHeaders.LOCATION, "/deletions/" + result.job().id()))
					: hostLmsDeletionGuard.refusalFor(lms.getId())
						.map(refusal -> conflict(refusal.orElse("This Host LMS was not deleted. Nothing was changed."),
							result.blockers()))))
			.defaultIfEmpty(HttpResponse.notFound());
	}

	private static MutableHttpResponse<Object> conflict(String reason, List<DeletionBlocker> blockers) {
		return HttpResponse.status(HttpStatus.CONFLICT).body(Map.of("message", reason, "blockers", blockers));
	}

	@Secured({RoleNames.ADMINISTRATOR, RoleNames.CONSORTIUM_ADMIN})
	@Get("/importIngestDetails")
	public Mono<List<Map<String, Object>>> getAllImportIngestDetails(
		@Nullable @QueryValue String hostLmsCodes) {

		final var codes = Arrays.stream(hostLmsCodes == null ? new String[0] : hostLmsCodes.split(","))
			.map(String::trim)
			.filter(code -> !code.isEmpty())
			.distinct()
			.toList();

		if (codes.isEmpty()) {
			return hostLmsService.getAllImportIngestDetails();
		}

		if (codes.size() > HostLmsService.MAX_SCOPED_HOST_LMS) {
			return Mono.error(new HttpStatusException(HttpStatus.BAD_REQUEST,
				"At most %d Host LMS codes can be counted at once"
					.formatted(HostLmsService.MAX_SCOPED_HOST_LMS)));
		}

		return hostLmsService.getImportIngestDetails(codes);
	}

	@Secured({RoleNames.ADMINISTRATOR, RoleNames.CONSORTIUM_ADMIN})
	@Get("/importIngestDetails/{id}")
	public Mono<Map<String, Object>> getImportIngestDetails(UUID id) {
		return(hostLmsService.getImportIngestDetails(id));
	}

	@Operation(
		summary = "Find Item by Barcode",
		description = "Queries a specific Host LMS for an item using its barcode."
	)
	@Secured({RoleNames.ADMINISTRATOR, RoleNames.CONSORTIUM_ADMIN})
	@Get("/{code}/item/{barcode}")
	public Mono<MutableHttpResponse<Object>> getItemByBarcode(String code, String barcode) {
		log.debug("getItemByBarcode({}, {})", code, barcode);

		return hostLmsService.getClientFor(code)
			.flatMap(client -> client.getItemByBarcode(barcode))
			.map(item -> HttpResponse.ok((Object) item))
			.defaultIfEmpty(HttpResponse.notFound(
				Map.of("message", "Item not found for barcode: '" + barcode + "' in Host LMS: '" + code + "'")
			));
	}
}
