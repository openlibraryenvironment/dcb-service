package org.olf.dcb.core.api;

import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.olf.dcb.core.HostLmsService;
import org.olf.dcb.core.audit.ActorNameResolver;
import org.olf.dcb.core.audit.AuditContext;
import org.olf.dcb.core.audit.AuditedWrites;
import org.olf.dcb.core.events.RulesetRelatedDataChangedEvent;
import org.olf.dcb.core.model.DataHostLms;
import org.olf.dcb.security.RoleNames;
import org.olf.dcb.storage.HostLmsRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import io.micronaut.context.event.ApplicationEventPublisher;
import io.micronaut.core.annotation.NonNull;
import io.micronaut.core.annotation.Nullable;
import io.micronaut.data.model.Page;
import io.micronaut.data.model.Pageable;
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

	public HostLmssController(
		HostLmsRepository hostLMSRepository,
		HostLmsService hostLmsService,
		ApplicationEventPublisher<RulesetRelatedDataChangedEvent> eventPublisher,
		AuditedWrites auditedWrites, ActorNameResolver actorNames
	) {
		this.hostLMSRepository = hostLMSRepository;
		this.hostLmsService = hostLmsService;
		this.eventPublisher = eventPublisher;
		this.auditedWrites = auditedWrites;
		this.actorNames = actorNames;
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
	
	private Mono<MutableHttpResponse<Object>> startBackgroundDataRemoval( final DataHostLms hostLms, final AuditContext context ) {
		hostLmsService.deleteHostLmsData( hostLms, context )
			.subscribe(
				lms -> log.info("Successfully removed data for hostLms [{}]", lms),
				e -> {
					log.error("Error when removing data for hostLms [{}]", hostLms, e);
				});
	
		return Mono.just(HttpResponse.accepted());
	}
	
	@Delete("/{id}")
	@ExecuteOn(TaskExecutors.BLOCKING)
	public Mono<MutableHttpResponse<Object>> deleteHostLMS( @NonNull final UUID id, @Nullable Authentication authentication ) {
		return Mono.from(hostLMSRepository.findById(id))
      .cast(DataHostLms.class)
			.doOnSuccess( lms -> {
				
				if (lms != null) {
					log.info("Removing data for hostLms [{}]", lms);
				} else {
					log.warn("Request to remove host lms by none-existant ID [{}]", id);
				}
				
			})
			.flatMap( lms -> startBackgroundDataRemoval(lms, actorNames.contextOf(authentication, "host LMS API")) )
			.defaultIfEmpty(HttpResponse.notFound());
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
