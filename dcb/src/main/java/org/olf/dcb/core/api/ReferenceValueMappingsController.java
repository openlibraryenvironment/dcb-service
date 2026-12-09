package org.olf.dcb.core.api;

import java.util.UUID;

import org.olf.dcb.core.audit.ActorNameResolver;
import org.olf.dcb.core.audit.AuditContext;
import org.olf.dcb.core.audit.AuditedWrites;
import org.olf.dcb.core.model.ReferenceValueMapping;
import org.olf.dcb.security.RoleNames;
import org.olf.dcb.storage.ReferenceValueMappingRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import io.micronaut.core.annotation.Nullable;
import io.micronaut.data.model.Page;
import io.micronaut.data.model.Pageable;
import io.micronaut.http.annotation.Body;
import io.micronaut.http.annotation.Controller;
import io.micronaut.http.annotation.Get;
import io.micronaut.http.annotation.Post;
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

@Controller("/referenceValueMappings")
@Validated
@Secured(RoleNames.ADMINISTRATOR)
@Tag(name = "Reference Value mappings")
public class ReferenceValueMappingsController {

	private static final Logger log = LoggerFactory.getLogger(ReferenceValueMappingsController.class);

	private ReferenceValueMappingRepository referenceValueMappingRepository;
	private final AuditedWrites auditedWrites;
	private final ActorNameResolver actorNames;

	public ReferenceValueMappingsController(ReferenceValueMappingRepository referenceValueMappingRepository,
		AuditedWrites auditedWrites, ActorNameResolver actorNames) {
		this.referenceValueMappingRepository = referenceValueMappingRepository;
		this.auditedWrites = auditedWrites;
		this.actorNames = actorNames;
	}

	@Operation(summary = "Browse HOST LMSs", description = "Paginate through the list of known host LMSs", parameters = {
			@Parameter(in = ParameterIn.QUERY, name = "number", description = "The page number", schema = @Schema(type = "integer", format = "int32"), example = "1"),
			@Parameter(in = ParameterIn.QUERY, name = "size", description = "The page size", schema = @Schema(type = "integer", format = "int32"), example = "100") })
	@Get("/{?pageable*}")
	public Mono<Page<ReferenceValueMapping>> list(@Parameter(hidden = true) @Valid Pageable pageable) {
		if (pageable == null) {
			pageable = Pageable.from(0, 100);
		}

		return Mono.from(referenceValueMappingRepository.queryAll(pageable));
	}

	@Get("/{id}")
	public Mono<ReferenceValueMapping> show(UUID id) {
		return Mono.from(referenceValueMappingRepository.findById(id));
	}

	@Post("/")
	public Mono<ReferenceValueMapping> postHostLMS(@Body ReferenceValueMapping rvm, @Nullable Authentication authentication) {
		// Should we always set the id, since it should follow a set format ??
		if (UUIDUtils.isEmpty(rvm.getId())) {
			rvm.setId(UUIDUtils.generateReferenceMappingId(rvm.getFromContext(), rvm.getFromCategory(), rvm.getFromValue(), rvm.getToContext(), rvm.getToCategory()));
		}
		return Mono.from(referenceValueMappingRepository.existsById(rvm.getId())).flatMap(exists ->
			auditedWrites.run(actorNames.contextOf(authentication, "reference value mappings API"), () -> Mono
				.fromDirect(exists ? referenceValueMappingRepository.update(rvm) : referenceValueMappingRepository.save(rvm))));
	}

}
