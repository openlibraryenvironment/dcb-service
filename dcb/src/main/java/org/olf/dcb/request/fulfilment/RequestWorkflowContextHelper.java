package org.olf.dcb.request.fulfilment;

import static org.olf.dcb.core.model.WorkflowConstants.EXPEDITED_WORKFLOW;
import static org.olf.dcb.core.model.WorkflowConstants.LOCAL_WORKFLOW;
import static org.olf.dcb.core.model.WorkflowConstants.PICKUP_ANYWHERE_WORKFLOW;
import static org.olf.dcb.core.model.WorkflowConstants.STANDARD_WORKFLOW;
import static org.olf.dcb.utils.PropertyAccessUtils.getValue;
import static org.olf.dcb.utils.PropertyAccessUtils.getValueOrNull;
import static services.k_int.utils.ReactorUtils.raiseError;

import java.util.UUID;

import org.olf.dcb.core.HostLmsService;
import org.olf.dcb.core.interaction.HostLmsClient;
import org.olf.dcb.core.model.Agency;
import org.olf.dcb.core.model.DataAgency;
import org.olf.dcb.core.model.HostLms;
import org.olf.dcb.core.model.Location;
import org.olf.dcb.core.model.PatronRequest;
import org.olf.dcb.core.model.SupplierRequest;
import org.olf.dcb.core.svc.LocationService;
import org.olf.dcb.request.fulfilment.PatronService.PatronId;
import org.olf.dcb.request.resolution.SharedIndexService;
import org.olf.dcb.request.resolution.SupplierRequestService;
import org.olf.dcb.request.workflow.UnsupportedWorkflowProblem;
import org.olf.dcb.request.workflow.exceptions.UnableToFindPickupLocationProblem;
import org.olf.dcb.request.workflow.exceptions.UnknownPickupLocationAgencyProblem;
import org.olf.dcb.storage.AgencyRepository;
import org.olf.dcb.storage.LibraryRepository;
import org.olf.dcb.storage.PatronRequestRepository;
import org.olf.dcb.storage.SupplierRequestRepository;

import jakarta.inject.Singleton;
import lombok.AllArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import reactor.core.publisher.Mono;
import reactor.function.TupleUtils;

@Slf4j
@Singleton
@AllArgsConstructor
public class RequestWorkflowContextHelper {
	private final SupplierRequestService supplierRequestService;

	private final SupplierRequestRepository supplierRequestRepository;
	private final PatronRequestRepository patronRequestRepository;
	private final AgencyRepository agencyRepository;
	private final LibraryRepository libraryRepository;

	private final LocationService locationService;
	private final HostLmsService hostLmsService;
	private final PatronService patronService;
	private final PatronRequestAuditService patronRequestAuditService;
	private final SharedIndexService sharedIndexService;

	public Mono<RequestWorkflowContext> fetchWorkflowContext(UUID patronRequestUUID) {
		return Mono.from(patronRequestRepository.findById(patronRequestUUID))
			.flatMap(this::fromPatronRequest);
	}

	// Given a patron request, construct the patron request context containing all related objects for a workflow
	public Mono<RequestWorkflowContext> fromPatronRequest(PatronRequest pr) {
		RequestWorkflowContext rwc = new RequestWorkflowContext();
		log.info("fromPatronRequest {}", pr.getId());

		return  Mono.just(rwc.setPatronRequest(pr))
			.flatMap(this::decorateWithPatronRequestStateOnEntry)
			.flatMap(this::decorateWithPatron)
			.flatMap(this::findSupplierRequest)
			.flatMap(this::decorateWithPatronVirtualIdentity)
			.flatMap(this::decorateContextWithPatronDetails)
			.flatMap(this::decorateContextWithLenderDetails)
			.flatMap(this::resolvePickupLocationAgency)
			.flatMap(this::decorateWithPickupLibrary)
			.flatMap(this::decorateWithPickupPatronIdentity)
			.flatMap(ctx -> sharedIndexService.withCurrentRequestCluster(ctx.getPatronRequest()).thenReturn(ctx))
			.onErrorResume(error -> {
				log.error("Error in RequestWorkflowContextHelper fromPatronRequest: {}",
					getValue(error, Throwable::getMessage, "No error message available"), error);
				return patronRequestAuditService
					.addAuditEntry(rwc.getPatronRequest(), "RWC : " +
						getValue(error, Throwable::getMessage, "No error message available"))
					.thenReturn(rwc);
			})
			.flatMap(this::report);
	}

	private Mono<RequestWorkflowContext> decorateWithPickupPatronIdentity(RequestWorkflowContext requestWorkflowContext) {
		log.debug("decorateWithPickupPatronIdentity");

		final var patronRequest = requestWorkflowContext.getPatronRequest();
		final var patron = patronRequest.getPatron();
		final var pickupPatronId = patronRequest.getPickupPatronId();

		if (pickupPatronId != null && patronRequest.isUsingPickupAnywhereWorkflow()) {
			// Look up the pickup patron identity and attach to the context
			log.debug("Do we know about a pickup patron identity for the patron at the pickup system");
			return Mono.just(patronService.findIdentityByLocalId(patron, pickupPatronId))
				.flatMap(vi -> {
					log.debug("found pickup identity {}",vi);
					return Mono.just(requestWorkflowContext.setPickupPatronIdentity(vi));
				})
				.switchIfEmpty(Mono.defer(() -> {
					log.warn("Unable lookup patron pick identity for patron request {}",patronRequest.getId());
					return Mono.just(requestWorkflowContext);
				}));
		}
		else {
			log.debug("No pickupPatronId to augment");
		}

		return Mono.just(requestWorkflowContext);
	}

	private Mono<RequestWorkflowContext> decorateWithPatronRequestStateOnEntry(RequestWorkflowContext requestWorkflowContext) {
		requestWorkflowContext.patronRequestStateOnEntry = requestWorkflowContext.getPatronRequest().getStatus();
		return Mono.just(requestWorkflowContext);
	}

	private Mono<RequestWorkflowContext> decorateWithPickupLibrary(RequestWorkflowContext ctx) {
		if ( ctx.getPickupAgencyCode() == null )
			return Mono.just(ctx);

		return Mono.from(libraryRepository.findOneByAgencyCode(ctx.getPickupAgencyCode()))
			.map(ctx::setPickupLibrary)
			.defaultIfEmpty(ctx);
	}

	private Mono<RequestWorkflowContext> decorateWithPatron(
		RequestWorkflowContext requestWorkflowContext) {

		// we get the patron id but nothing else on the patron from the patron request.
		final var patronId = PatronId.fromPatron(requestWorkflowContext.getPatronRequest().getPatron());

		return patronService.findById(patronId)
			// Set the patron on the patron request to the full patron record (as well as the context)
			// Should mean that logic works the same way irrespective of which way the patron is accessed
			.map(patron -> requestWorkflowContext.getPatronRequest().setPatron(patron))
			.map(PatronRequest::getPatron)
			.map(requestWorkflowContext::setPatron);
	}

	// Package-private so the enrichment-resilience contract can be tested directly
	// without standing up the whole context decoration chain.
	Mono<RequestWorkflowContext> decorateContextWithLenderDetails(RequestWorkflowContext ctx) {
		log.info("decorateContextWithLenderDetails");

		if ( ctx.getSupplierRequest() == null ) {
			return Mono.just(ctx);
		}

		ctx.setLenderAgencyCode(ctx.getSupplierRequest().getLocalAgency());
		ctx.setLenderSystemCode(ctx.getSupplierRequest().getHostLmsCode());

		final var lenderSystemCode = ctx.getSupplierRequest().getHostLmsCode();
		if (lenderSystemCode == null) {
			return Mono.just(ctx);
		}

		// Load the supplier Host LMS so SUPPLIER capability/tracking can resolve
		// per-host. This is an enrichment, not a requirement: letting any failure
		// escape would abort the whole context decoration and stall the workflow.
		// That has to hold for every failure, not just an unknown code - a transient
		// R2DBC error must not take the imperative workflow down. Missing host
		// leaves lenderSystem null -> instance-wide fallback -> IMPERATIVE.
		return hostLmsService.findByCode(lenderSystemCode)
			.map(ctx::setLenderSystem)
			.flatMap(this::decorateWithLenderClient)
			.onErrorResume(error -> {
				log.warn("Supplier Host LMS '{}' could not be loaded ({}); SUPPLIER capability "
					+ "resolution falls back to instance-wide configuration",
					lenderSystemCode, error.toString());
				return Mono.just(ctx);
			})
			.defaultIfEmpty(ctx);
	}

	// An enrichment like the Host LMS itself: a client that cannot be built leaves the loaded Host LMS in place
	private Mono<RequestWorkflowContext> decorateWithLenderClient(RequestWorkflowContext ctx) {
		return Mono.defer(() -> hostLmsService.getClientFor(ctx.getLenderSystem()))
			.map(ctx::setLenderClient)
			.onErrorResume(error -> {
				log.warn("No client could be built for supplier Host LMS '{}' ({}); its supplier rules fall back "
					+ "to the defaults", ctx.getLenderSystemCode(), error.toString());
				return Mono.just(ctx);
			})
			.defaultIfEmpty(ctx);
	}

	// The patron request should have an attached patronIdentity, the supplier request should have a virtual identity. 
	// Find and attach those records here.
	// We also need patronAgencyCode, patronSystemCode and patronAgency
	private Mono<RequestWorkflowContext> decorateContextWithPatronDetails(RequestWorkflowContext ctx) {
		log.info("decorateContextWithPatronDetails");

		if ((ctx.getPatronRequest() == null ) || ( ctx.getPatronRequest().getId() == null)) {
			log.error("Context does not have a patron request");
			throw new RuntimeException("Unable to locate patron request in workflow context");
		}

		return getRequestingIdentity(ctx)
			.flatMap(this::decorateContextWithPatronAgency)
			.flatMap(this::decorateContextWithPatronSystem)
			.defaultIfEmpty(ctx);
	}

	public Mono<RequestWorkflowContext> decorateContextWithPatronAgency(RequestWorkflowContext ctx) {
		log.info("decorateContextWithPatronAgency");

		if (ctx.getPatronHomeIdentity() != null) {
			return patronService.findResolvedAgencyByIdentity(ctx.getPatronHomeIdentity())
				.flatMap(agency -> {
					log.debug("Found patron agency {}",agency);
					ctx.setPatronAgency(agency);
					ctx.setPatronAgencyCode(agency.getCode());
					return Mono.just(ctx);
				})
				.defaultIfEmpty(ctx);
		}
		else {
			log.warn("Cannot add patron agency to request - patron home identity is not attached to PR");
		}

		return Mono.just(ctx);
	}

	private Mono<RequestWorkflowContext> decorateContextWithPatronSystem(RequestWorkflowContext ctx) {
		log.info("decorateContextWithPatronSystem");

		if ( ctx.getPatronAgency() == null ) {
			// Revisit after v1
			// The tests will pass through here and expect no agecy to be OK because their fidelity is so low. We should really exit here with alarm bells rining
			log.error("Establishing a workflow context without a patron agency -- TEST ONLY BEHAVIOUR.");
			return Mono.just(ctx);
		}

		// There is a problem here - as per getDataAgencyWithHostLms agencyRepository.findHostLmsById doesn't work directly
		return Mono.from(agencyRepository.findHostLmsIdById(ctx.getPatronAgency().getId()))
			.flatMap(hostLmsService::findById)
			.flatMap(patronHostLms -> {
				ctx.setPatronSystem(patronHostLms);
				ctx.setPatronSystemCode(patronHostLms.getCode());
				return Mono.just( ctx );
			})
			.defaultIfEmpty(ctx);
	}

	// We find the patrons requesting identity via the patron request requestingIdentity property. this should NEVER be null
	private Mono<RequestWorkflowContext> getRequestingIdentity(RequestWorkflowContext ctx) {
		log.info("getRequestingIdentity");

		PatronRequest pr = getValueOrNull(ctx, RequestWorkflowContext::getPatronRequest);
		final UUID prid = getValueOrNull(pr, PatronRequest::getId);

		// log.debug("getRequestingIdentity for request {}", prid);
		return Mono.from(patronRequestRepository.findRequestingIdentityById(prid))
			.map(pid -> {
				ctx.setPatronHomeIdentity(pid);
				pr.setRequestingIdentity(pid);
				ctx.setPatronRequest(pr);
				return ctx;
			})
			.defaultIfEmpty(ctx);
	}

	// Remember that @Accessors means that setSupplierRequest returns this
	//
	// If there is a -live- supplier request available for this patron request attach it to the context
	//
	private Mono<RequestWorkflowContext> findSupplierRequest(RequestWorkflowContext ctx) {
		log.debug("findSupplierRequest({})", ctx);

		return supplierRequestService.findActiveSupplierRequestFor(ctx.getPatronRequest())
			.doOnSuccess(supplierRequest -> log.debug("found supplier request: {}", supplierRequest))
			.map(ctx::setSupplierRequest)
			.defaultIfEmpty(ctx)
			.doOnNext(rwc -> log.debug("is supplier request present in context: {}",
				rwc.getSupplierRequest() != null && rwc.getSupplierRequest().getId() != null));
	}

	private Mono<RequestWorkflowContext> decorateWithPatronVirtualIdentity(RequestWorkflowContext ctx) {
		log.debug("decorateWithPatronVirtualIdentity");
		SupplierRequest sr = ctx.getSupplierRequest();

		if (sr != null) {
			// Look up the virtual patron identity and attach to the context
			log.debug("Do we know about a virtual identity for the patron at the supplying system");
			return Mono.from(supplierRequestRepository.findVirtualIdentityById(sr.getId()))
				.flatMap(vi -> {
					log.debug("found virtual identity {}",vi);
					return Mono.just(ctx.setPatronVirtualIdentity(vi));
				})
				.switchIfEmpty(Mono.defer(() -> {
					log.warn("Unable lookup patron virtual identity for supplier request {}",sr.getId());
					return Mono.just(ctx);
				}));
		}
		else {
			log.error("No supplier request to augment");
		}

		return Mono.just(ctx);
	}

	// A Patron request can specify a pickup location - resolve the agency and system for that location given
	// The procedure for turning a pickup location code into an agency code is different to the other kinds of identifiers
	// it is tempting to think that resolving patron and lending systems could be coalesced into a single function, but
	// this is problematic due to the semantic difference. Please think carefully before attempting this (Desireable) consolidation
	public Mono<RequestWorkflowContext> resolvePickupLocationAgency(RequestWorkflowContext ctx) {
		log.info("resolvePickupLocationAgency code={}", ctx.getPatronRequest().getPickupLocationCode());

		// Pickup location code is the correct field for the UUID of the pickup location
		final var pickupSymbol = ctx.getPatronRequest().getPickupLocationCode();

		ctx.getWorkflowMessages().add("Resolve pickup symbol \"%s\"".formatted(pickupSymbol));

		if (pickupSymbol == null) {
			// Should not happen in normal operation but can happen in tests :(
			log.error("pickupSymbol is null");
			ctx.getWorkflowMessages().add("PickupSymbol is null");
			return Mono.just(ctx);
		}

		return locationService.findById(pickupSymbol)
			.switchIfEmpty(raiseError(new UnableToFindPickupLocationProblem(pickupSymbol)))
			.flatMap(pickupLocation -> {
				// Set the local ID of the pickup location in the request context - in case we need it to specify
				// pickup location when placing a hold etc.
				ctx.setPickupLocation(pickupLocation);
				ctx.setPickupLocationLocalId(getValueOrNull(pickupLocation, Location::getLocalId));

				return getAgencyDirectlyFromLocation(pickupLocation);
			})
			.switchIfEmpty(Mono.error(new UnknownPickupLocationAgencyProblem(pickupSymbol)))
			.flatMap(pickupAgency -> {
				ctx.setPickupAgency(pickupAgency);
				ctx.setPickupAgencyCode(getValueOrNull(pickupAgency, DataAgency::getCode));
				ctx.setPickupSystemCode(getValueOrNull(pickupAgency, DataAgency::getHostLms, HostLms::getCode));

				return this.setPickupSystemFrom(ctx);
			});
	}

	private Mono<RequestWorkflowContext> setPickupSystemFrom(RequestWorkflowContext ctx) {
		return hostLmsService.getClientFor(ctx.getPickupAgency().getHostLms().getId())
			.flatMap(client -> {
				ctx.setPickupSystem(client);
				ctx.setPickupSystemCode(client.getHostLmsCode());
				return Mono.just(ctx);
			});
	}

	// If an agency has been directly attached to the location then return it by just walking the model
	private Mono<DataAgency> getAgencyDirectlyFromLocation(Location l) {
		return Mono.justOrEmpty(l.getAgency())
			.flatMap(agency -> Mono.just(agency.getId()))
			.flatMap(agencyId -> Mono.from(agencyRepository.findById(agencyId)));
	}

	private Mono<RequestWorkflowContext> report(RequestWorkflowContext ctx) {
		log.debug("ctx agency:{} system:{} hasPatronAgency:{} hasPatronSystem:{} pickupAgency:{} pickupSystem:{} hasPickupAgency:{}",
			ctx.getPatronAgencyCode(),
			ctx.getPatronSystemCode(),
			ctx.getPatronAgency() != null,
			ctx.getPatronSystem() != null,
			ctx.getPickupAgencyCode(),
			ctx.getPickupSystemCode(),
			ctx.getPickupAgency() != null);

		log.debug("      lenderAgency: {}, lenderAgencySystem: {}, hasLenderAgency:{}, hasPatronHomeIdentity:{} hasPatronVirtualIdentity:{} supplierHoldId: {} supplierHoldStatus:{}",
			ctx.getLenderAgencyCode(),
			ctx.getLenderSystemCode(),
			ctx.getLenderAgency() != null,
			ctx.getPatronHomeIdentity() != null,
			ctx.getPatronVirtualIdentity() != null,
			ctx.getSupplierHoldId(),
			ctx.getSupplierHoldStatus());

		return Mono.just(ctx);
	}

	// Depending upon the particular setup (1, 2 or three parties) we need to take different actions in different scenarios.
	// Here we work out which particular workflow is in force and set a value on the patron request for easy reference.
	// This can change as we select different suppliers, so we recalculate for each new supplier.
	public Mono<RequestWorkflowContext> setPatronRequestWorkflow(RequestWorkflowContext rwc) {
		var patronAc = rwc.getPatronAgencyCode();
		log.debug("patronAc: [{}]", patronAc);

		var lenderAc = rwc.getLenderAgencyCode();
		log.debug("lenderAc: [{}]", lenderAc);

		var pickupAc = rwc.getPickupAgencyCode();
		log.debug("pickupAc: [{}]", pickupAc);

		log.info("pickupAc {}, lenderAc {}, patronAc {}", pickupAc, lenderAc, patronAc);

		// Grab a reference to the patron request.
		final PatronRequest pr = rwc.getPatronRequest();

		// RET-LOCAL means one party: the patron, the copy and the pickup all within one system,
		// whichever of its agencies each belongs to. Decided before the agency codes are compared,
		// because on a shared system a copy collected at the library that owns it is a local
		// hold, not a walk-up, and an own-library copy collected at another of its branches is
		// a local hold, not an unsupported variant
		return allOnOneSystem(rwc)
			.flatMap(oneSystem -> oneSystem
				? Mono.just(rwc.setPatronRequest(pr.setActiveWorkflow(LOCAL_WORKFLOW)))
				: workflowByAgency(rwc, patronAc, lenderAc, pickupAc));
	}

	// A comparison that cannot be made is not proof of one system: the agency codes then decide
	private Mono<Boolean> allOnOneSystem(RequestWorkflowContext rwc) {
		final PatronRequest pr = rwc.getPatronRequest();

		// Micronaut Data can materialise relation objects with only their id populated.
		// Calling HostLmsService with that partial HostLms loses the client class and
		// reports "Host LMS null". Resolve via the agency host_lms_id FK instead so
		// this comparison uses a fully loaded HostLms row.
		return Mono.zip(
				resolveHostLmsClientForAgency("lender", rwc.getLenderAgencyCode(), rwc.getLenderAgency()),
				resolveHostLmsClientForAgency("pickup", rwc.getPickupAgencyCode(), rwc.getPickupAgency()),
				resolveHostLmsClientForAgency("patron", rwc.getPatronAgencyCode(), rwc.getPatronAgency()))
			.map(TupleUtils.function((ls, ps, bs) -> ls.compareTo(ps) == 0 && ls.compareTo(bs) == 0))
			.defaultIfEmpty(false)
			.onErrorResume(e -> {
				final var message = "DCB-WORKFLOW-HOSTLMS-FK-RESOLUTION: failed to compare lender, pickup and patron Host LMS clients; falling back to agency-code workflow default. "
					+ e.getMessage();
				log.warn(message, e);
				rwc.getWorkflowMessages().add(message);
				return patronRequestAuditService.addAuditEntry(pr, message)
					.onErrorResume(auditError -> {
						log.warn("Unable to audit workflow Host LMS FK resolution failure for patron request {}",
							getValueOrNull(pr, PatronRequest::getId), auditError);
						return Mono.empty();
					})
					.thenReturn(false);
			});
	}

	private Mono<RequestWorkflowContext> workflowByAgency(RequestWorkflowContext rwc,
		String patronAc, String lenderAc, String pickupAc) {

		final PatronRequest pr = rwc.getPatronRequest();

		// Unsupported variant of pickup anywhere workflow
		if (lenderAc.equals(patronAc) && !pickupAc.equals(lenderAc)) {
			return Mono.error(new UnsupportedWorkflowProblem(
				"Same supplying and borrowing library, different pickup library"));
		}

		if (lenderAc.equals(pickupAc)) {
			if (lenderAc.equals(patronAc))
			{
				// Make sure that true RET-LOCAL requests where everything is the same still go the RET-LOCAL route
				return Mono.just(LOCAL_WORKFLOW)
					.map(pr::setActiveWorkflow)
					.map(rwc::setPatronRequest);
			}
			else {
				// But if they're not RET-LOCAL, they belong in our new RET-EXP workflow
				// Where they can be processed as expedited checkout requests.
				return Mono.just(EXPEDITED_WORKFLOW)
					.map(pr::setActiveWorkflow)
					.map(rwc::setPatronRequest);
			}
		}

		// Collecting at another branch of the patron's OWN system is not pickup anywhere. Treated
		// as such, DCB creates a second virtual bib, item and patron in a catalogue that already
		// holds the first - and an ILS that requires unique item barcodes and user identifiers,
		// as Alma and Koha do, refuses every one of them. One system is one Host LMS record, or
		// two whose clients name the same system, as allOnOneSystem and SameServerItemFilter
		// compare them; a gateway fronting several systems on one URL separates them with
		// base-url-qualifier.
		final Mono<String> workflow = patronAc.equals(pickupAc)
			? Mono.just(STANDARD_WORKFLOW)
			: onOneSystem(patronAc, rwc.getPatronAgency(), pickupAc, rwc.getPickupAgency())
				.map(sameSystem -> sameSystem ? STANDARD_WORKFLOW : PICKUP_ANYWHERE_WORKFLOW);

		return workflow
			.map(pr::setActiveWorkflow)
			.map(rwc::setPatronRequest);
	}

	private Mono<Boolean> onOneSystem(String patronCode, Agency patron, String pickupCode, Agency pickup) {
		return onOneHostLms(patronCode, patron, pickupCode, pickup)
			.flatMap(sameHostLms -> sameHostLms
				? Mono.just(true)
				: Mono.zip(resolveHostLmsClientForAgency("patron", patronCode, patron),
						resolveHostLmsClientForAgency("pickup", pickupCode, pickup))
					.map(clients -> clients.getT1().compareTo(clients.getT2()) == 0)
					.defaultIfEmpty(false)
					.onErrorReturn(WorkflowHostLmsResolutionException.class, false));
	}

	private Mono<Boolean> onOneHostLms(String firstCode, Agency first, String secondCode, Agency second) {
		return Mono.zip(hostLmsIdFor("patron", firstCode, first), hostLmsIdFor("pickup", secondCode, second))
			.map(ids -> ids.getT1().equals(ids.getT2()))
			// Either agency missing its Host LMS leaves the question unanswered, and the caller
			// falls back to the agency codes rather than assuming one system
			.defaultIfEmpty(false);
	}

	// Looked up by code when the object is absent: ActiveWorkflowService, the only production
	// caller, builds its context from agency codes alone
	private Mono<UUID> hostLmsIdFor(String role, String code, Agency agency) {
		return resolveWorkflowAgency(role, code, agency)
			.onErrorResume(WorkflowHostLmsResolutionException.class, error -> Mono.empty())
			.flatMap(resolved -> Mono.justOrEmpty(getValueOrNull(resolved, Agency::getId)))
			.flatMap(id -> Mono.from(agencyRepository.findHostLmsIdById(id)));
	}

	private Mono<HostLmsClient> resolveHostLmsClientForAgency(String role,
		String agencyCode, Agency agency) {

		return resolveWorkflowAgency(role, agencyCode, agency)
			.flatMap(resolvedAgency -> Mono.from(
					agencyRepository.findHostLmsIdById(resolvedAgency.getId()))
				.switchIfEmpty(Mono.error(new WorkflowHostLmsResolutionException(role,
					resolvedAgency.getCode(), "agency has no host_lms_id")))
				.flatMap(hostLmsService::getClientFor)
				.onErrorMap(error -> error instanceof WorkflowHostLmsResolutionException
					? error
					: new WorkflowHostLmsResolutionException(role,
						resolvedAgency.getCode(),
						"could not resolve Host LMS client from agency host_lms_id", error)));
	}

	private Mono<Agency> resolveWorkflowAgency(String role, String agencyCode,
		Agency agency) {

		if (agency != null) {
			return Mono.just(agency);
		}

		if (agencyCode == null || agencyCode.isBlank()) {
			return Mono.error(new WorkflowHostLmsResolutionException(role,
				agencyCode, "agency code is missing"));
		}

		return Mono.from(agencyRepository.findOneByCode(agencyCode))
			.cast(Agency.class)
			.switchIfEmpty(Mono.error(new WorkflowHostLmsResolutionException(role,
				agencyCode, "agency was not found")));
	}

	private static class WorkflowHostLmsResolutionException extends RuntimeException {
		WorkflowHostLmsResolutionException(String role, String agencyCode,
			String message) {

			super(formatMessage(role, agencyCode, message));
		}

		WorkflowHostLmsResolutionException(String role, String agencyCode,
			String message, Throwable cause) {

			super(formatMessage(role, agencyCode, message), cause);
		}

		private static String formatMessage(String role, String agencyCode,
			String message) {

			return "workflow %s agency Host LMS FK resolution failed for agencyCode=%s: %s"
				.formatted(role, agencyCode, message);
		}
	}
}
