package org.olf.dcb.core.api;

import java.util.UUID;

import io.micronaut.http.HttpResponse;
import io.micronaut.http.HttpStatus;
import io.micronaut.http.annotation.Error;
import io.micronaut.http.multipart.CompletedFileUpload;
import io.micronaut.security.authentication.Authentication;
import io.micronaut.security.utils.SecurityService;
import org.olf.dcb.core.api.exceptions.FileUploadValidationException;
import org.olf.dcb.core.api.serde.LocationDTO;
import org.olf.dcb.core.audit.AuditContext;
import org.olf.dcb.core.audit.AuditedWrites;
import org.olf.dcb.core.model.Location;
import org.olf.dcb.core.model.LocationCreationSource;
import org.olf.dcb.security.RoleNames;
import org.olf.dcb.storage.AgencyRepository;
import org.olf.dcb.storage.HostLmsRepository;
import org.olf.dcb.storage.LocationRepository;
import org.olf.dcb.utils.DCBConfigurationService;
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
import io.micronaut.scheduling.TaskExecutors;
import io.micronaut.scheduling.annotation.ExecuteOn;
import io.micronaut.security.rules.SecurityRule;
import io.micronaut.validation.Validated;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.enums.ParameterIn;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import reactor.core.publisher.Mono;
import services.k_int.utils.UUIDUtils;

import static io.micronaut.http.MediaType.APPLICATION_JSON;
import static io.micronaut.http.MediaType.MULTIPART_FORM_DATA;

@Controller("/locations")
@Validated
@Secured(RoleNames.ADMINISTRATOR)
@Tag(name = "Locations Api")
public class LocationController {

	private static final Logger log = LoggerFactory.getLogger(LocationController.class);

	private HostLmsRepository hostLmsRepository;
	private LocationRepository locationRepository;
	private AgencyRepository agencyRepository;

	private DCBConfigurationService configurationService;

	private final SecurityService securityService;
	private final AuditedWrites auditedWrites;

	public LocationController(LocationRepository locationRepository, AgencyRepository agencyRepository,
			HostLmsRepository hostLmsRepository, DCBConfigurationService configurationService, SecurityService securityService,
			AuditedWrites auditedWrites) {
		this.locationRepository = locationRepository;
		this.agencyRepository = agencyRepository;
		this.hostLmsRepository = hostLmsRepository;
		this.configurationService = configurationService;
		this.securityService = securityService;
		this.auditedWrites = auditedWrites;
	}

	@Secured(SecurityRule.IS_ANONYMOUS)
	@Operation(summary = "Browse Locations", description = "Paginate through the list of known locations", parameters = {
			@Parameter(in = ParameterIn.QUERY, name = "number", description = "The page number", schema = @Schema(type = "integer", format = "int32"), example = "1"),
			@Parameter(in = ParameterIn.QUERY, name = "size", description = "The page size", schema = @Schema(type = "integer", format = "int32"), example = "100"),
			@Parameter(in = ParameterIn.QUERY, name = "type", description = "Location typefileter", schema = @Schema(type = "string"), example = "PICKUP") })
	@Get("/{?pageable*}")
	public Mono<Page<Location>> list(@Nullable @Parameter String type,
			@Parameter(hidden = true) @Valid Pageable pageable) {
		if (pageable == null) {
			pageable = Pageable.from(0, 100).order("name");
		}

		if ((type != null) && (type.length() > 0)) {
			return Mono.from(locationRepository.queryAllByType(type, pageable));
		}

		return Mono.from(locationRepository.queryAll(pageable));
	}

	@Get("/{id}")
	public Mono<Location> show(UUID id) {
		return Mono.from(locationRepository.findById(id));
	}

	@Error(FileUploadValidationException.class)
	public HttpResponse<String> handleValidationException(FileUploadValidationException ex) {
		// Return a 400 Bad Request response with the validation error message
		return HttpResponse.status(HttpStatus.BAD_REQUEST).body(ex.getMessage());
	}

	@Secured({RoleNames.CONSORTIUM_ADMIN, RoleNames.ADMINISTRATOR, RoleNames.LIBRARY_ADMIN})
	@Post(value = "/upload", consumes = MULTIPART_FORM_DATA, produces = APPLICATION_JSON)
	// Uploaded configuration is read and parsed synchronously when its publisher is subscribed.
	@ExecuteOn(TaskExecutors.BLOCKING)
	public Mono<DCBConfigurationService.UploadedConfigImport> importLocations(CompletedFileUpload file, String code, String type, String reason, @Nullable String changeCategory, @Nullable String changeReferenceUrl, @Nullable Authentication authentication) {
		// Pulling this in from the token config to avoid the use of magic strings
		// For future reference, if we want to use something other than Keycloak, will need to figure out how to configure these additional custom fields
		String username = securityService.username().orElseThrow();
		return configurationService.importConfiguration(type, "Location import", code, file, reason, changeCategory, changeReferenceUrl, username,
			AuditContext.from(authentication, "location import").because(reason, changeCategory, changeReferenceUrl));
	}


	// TODO: Convert return Location to LocationDTO
	@Post("/")
	public Mono<Location> postLocation(@Body LocationDTO location, @Nullable Authentication authentication) {

		log.debug("postLocation {}", location.toString());

		UUID locationId = location.id();
		// Should we always set the id, since it should follow a set format ??
		if (UUIDUtils.isEmpty(locationId)) {
			locationId = UUIDUtils.generateLocationId(location.agencyCode(), location.code());
		}

		UUID agencyId = location.agency();
		if ((agencyId == null) && (location.agencyCode() != null)) {
			agencyId = UUIDUtils.generateAgencyId(location.agencyCode());
		}
		
		// Convert AgencyDTO into DataAgency with correctly linked HostLMS
		Location l = Location.builder()
			.id(locationId)
			.code(location.code())
			.name(location.name())
			.type(location.type())
			.isPickup(location.isPickup())
			.isShelving(location.isShelving())
			.longitude(location.longitude())
			.latitude(location.latitude())
			.deliveryStops(location.deliveryStops())
			.printLabel(location.printLabel())
			.localId(location.localId())
			.creationSource(LocationCreationSource.MANUAL)
			.build();

		return enrichAgency(l, agencyId)
      .flatMap(loc -> Mono.from(locationRepository.existsById(l.getId())))
			.flatMap(exists -> auditedWrites.run(AuditContext.from(authentication, "locations API"),
				() -> Mono.fromDirect(exists ? locationRepository.update(l) : locationRepository.save(l))));
	}

  private Mono<Location> enrichAgency(Location l, UUID agencyId) {
    return Mono.from(agencyRepository.findById(agencyId))
      .map( agency -> {
    	  l.setAgency(agency);
    	  l.setHostSystem(agency.getHostLms());
    	  return(agency);
      } )
      .switchIfEmpty(Mono.defer(() -> {
        log.error("Unable to locate agency using supplied UUID {}", agencyId);
        return Mono.empty();
      }))
      .thenReturn(l);
  }
}
