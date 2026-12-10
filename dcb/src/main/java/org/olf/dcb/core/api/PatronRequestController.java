package org.olf.dcb.core.api;

import io.micronaut.core.annotation.Nullable;
import io.micronaut.core.async.annotation.SingleResult;
import io.micronaut.data.model.Page;
import io.micronaut.data.model.Pageable;
import io.micronaut.http.HttpResponse;
import io.micronaut.http.annotation.Error;
import io.micronaut.http.annotation.*;
import io.micronaut.security.annotation.Secured;
import io.micronaut.security.authentication.Authentication;
import io.micronaut.http.HttpStatus;
import io.micronaut.http.exceptions.HttpStatusException;
import org.olf.dcb.security.CallerScope;
import io.micronaut.serde.annotation.Serdeable;
import io.micronaut.validation.Validated;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.enums.ParameterIn;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import lombok.Builder;
import lombok.Value;
import lombok.extern.slf4j.Slf4j;
import org.olf.dcb.core.api.discovery.PatronStatusMapper;
import org.olf.dcb.core.api.serde.*;
import org.olf.dcb.core.model.PatronRequest;
import org.olf.dcb.request.fulfilment.FailedPreflightCheck;
import org.olf.dcb.request.fulfilment.PatronRequestService;
import org.olf.dcb.request.fulfilment.PlacePatronRequestCommand;
import org.olf.dcb.request.fulfilment.PreflightCheckFailedException;
import org.olf.dcb.request.fulfilment.WalkUpRequestCommand;
import org.olf.dcb.request.workflow.ConfirmItemReturnedService;
import org.olf.dcb.request.workflow.LenderCheckoutRetryRefused;
import org.olf.dcb.request.workflow.RetryLenderCheckoutService;
import org.olf.dcb.request.workflow.CleanupResult;
import org.olf.dcb.request.workflow.ManualCleanupService;
import org.olf.dcb.security.PatronRequestAccessGuard;
import org.olf.dcb.storage.PatronRequestRepository;
import org.olf.dcb.tracking.TrackingService;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static io.micronaut.http.HttpResponse.badRequest;
import static io.micronaut.http.MediaType.APPLICATION_JSON;
import static org.olf.dcb.security.RoleNames.ADMINISTRATOR;
import static org.olf.dcb.security.RoleNames.CONSORTIUM_ADMIN;
import static org.olf.dcb.security.RoleNames.LIBRARY_ADMIN;
import static org.olf.dcb.security.RoleNames.LIBRARY_READ_ONLY;

import org.olf.dcb.request.workflow.StopRenewalsService;
import org.olf.dcb.request.bulk.BulkAction;
import org.olf.dcb.request.bulk.BulkActionService;
import org.olf.dcb.request.bulk.BulkResults;
import org.olf.dcb.request.review.FailedRequestReview;
import org.olf.dcb.request.review.FailedRequestReviewService;
import org.olf.dcb.security.RoleNames;
import org.olf.dcb.security.StaffClients;

/**
 * The STAFF and SERVICE surface for patron requests. Default-DENY.
 *
 * This controller places holds, checks items out and mutates the state machine. It
 * previously defaulted to IS_AUTHENTICATED, which is not a permission but a claim
 * about the whole Keycloak realm — "every principal this realm will ever
 * authenticate may place a hold as an arbitrary patron". That invariant is
 * maintained in Keycloak config by people who never read this file, and it broke
 * the moment discovery credentials joined the realm: /place, /place/walkup,
 * /place/expeditedCheckout, /rollback and /update were all reachable by any
 * authenticated principal, including one held by a patron's browser.
 *
 * Every method is now gated by an explicit role set, either by this default or by
 * its own @Secured. The patron-facing surface lives on
 * {@link org.olf.dcb.core.api.discovery.DiscoveryPatronRequestsController}, and
 * DISCOVERY_SERVICE must never appear here.
 */
@Controller("/patrons/requests")
@Validated
@Secured({CONSORTIUM_ADMIN, ADMINISTRATOR, LIBRARY_ADMIN, RoleNames.INTERNAL_API})
@Tag(name = "Patron Request API")
@Slf4j
public class PatronRequestController {

	private final PatronRequestService patronRequestService;
	private final ConfirmItemReturnedService confirmItemReturnedService;
	private final RetryLenderCheckoutService retryLenderCheckoutService;
	private final PatronRequestRepository patronRequestRepository;
	private final PatronRequestAccessGuard patronRequestAccessGuard;
	private final ManualCleanupService manualCleanupService;
	private final FailedRequestReviewService failedRequestReviewService;
	private final BulkActionService bulkActionService;
	private final StopRenewalsService stopRenewalsService;
	private final StaffActionRateLimiter staffActionRateLimiter;

	private final TrackingService trackingService;
	private final StaffClients staffClients;

	public PatronRequestController(PatronRequestService patronRequestService,
			ConfirmItemReturnedService confirmItemReturnedService,
			RetryLenderCheckoutService retryLenderCheckoutService,
			PatronRequestRepository patronRequestRepository,
			PatronRequestAccessGuard patronRequestAccessGuard,
			ManualCleanupService manualCleanupService,
			TrackingService trackingService, StaffClients staffClients,
			FailedRequestReviewService failedRequestReviewService,
			BulkActionService bulkActionService,
			StopRenewalsService stopRenewalsService,
			StaffActionRateLimiter staffActionRateLimiter) {

		this.patronRequestService = patronRequestService;
		this.confirmItemReturnedService = confirmItemReturnedService;
		this.retryLenderCheckoutService = retryLenderCheckoutService;
		this.patronRequestRepository = patronRequestRepository;
		this.patronRequestAccessGuard = patronRequestAccessGuard;
		this.manualCleanupService = manualCleanupService;
		this.trackingService = trackingService;
		this.staffClients = staffClients;
		this.failedRequestReviewService = failedRequestReviewService;
		this.bulkActionService = bulkActionService;
		this.stopRenewalsService = stopRenewalsService;
		this.staffActionRateLimiter = staffActionRateLimiter;
	}
	
	/**
	 * Special state transitions that don't have a target state i.e. they leave the state untouched, but
	 * with a workflow associated should be listed explicitly as url entry points
	 * 
	 * TODO: We prolly want to change this, to not be so explicit. But I think that's part of a necessary
	 * overhaul to the whole system.
	 */
	@Secured({CONSORTIUM_ADMIN, ADMINISTRATOR, LIBRARY_ADMIN})
	@SingleResult
	@Post(value = "/{patronRequestId}/transition/cleanup", consumes = APPLICATION_JSON)
	@Operation(
		summary = "Clean up a request",
		description = "Finishes the request and deletes what DCB placed for it in the libraries' systems. Answers "
			+ "once cleanup has run, with the request's status, whether anything may be left to delete "
			+ "(complete is false when a delete failed or was skipped without knowing the record is gone), "
			+ "and what each delete did: every hold DCB placed at a lending library, including lenders the "
			+ "request moved away from, then the hold, item and bib at the borrowing and pickup libraries, "
			+ "each with an outcome and a reason. lenderHolds gives the count of those lender holds and, for "
			+ "each, its Host LMS code, local id, outcome and reason, including holds skipped because DCB "
			+ "last found them cancelled."
	)
	public Mono<CleanupResult> cleanupPatronRequest(@NotNull final UUID patronRequestId,
		@Parameter(in = ParameterIn.QUERY,
			description = "Clean up even though the item is still out. Deletes the borrowing library's "
				+ "virtual records while the physical item is unaccounted for - only use when the item's "
				+ "whereabouts have been confirmed by other means.")
		@QueryValue(defaultValue = "false") final boolean force,
		Authentication authentication) {

		log.info("Request cleanup for {} (force={})", patronRequestId, force);

		// Guard on stored state, which is what the operator saw before pressing the button. Polling here
		// would let automatic progression move the request underneath the guard.
		return patronRequestAccessGuard.requireOwnership(patronRequestId, authentication)
			.flatMap(id -> manualCleanupService.cleanup(id, force))
			.doOnSuccess(result -> log.info("Cleanup of patron request {} finished; complete: {}", patronRequestId,
				result != null && result.complete()))
			.doOnError(error -> log.warn("Cleanup of patron request {} refused or failed: {}",
				patronRequestId, error.getMessage()));
	}

	@Operation(
		summary = "Confirm the item is back at the supplying library",
		description = "For a request waiting for its item to return (AWAITING_RETURN_TO_SUPPLIER or "
			+ "RETURN_TRANSIT) whose supplier has not reported it. Releases the request as if the supplier had: "
			+ "a cancelled request finalises as cancelled, a returned loan completes as supplied. A library "
			+ "caller must be the supplying library."
	)
	@Secured({CONSORTIUM_ADMIN, ADMINISTRATOR, LIBRARY_ADMIN})
	@SingleResult
	@Post(value = "/{patronRequestId}/transition/confirm-returned", consumes = APPLICATION_JSON)
	public Mono<UUID> confirmItemReturned(@NotNull final UUID patronRequestId, Authentication authentication) {
		log.info("Confirm item returned for patron request {}", patronRequestId);

		return confirmItemReturnedService.confirm(patronRequestId,
				CallerScope.from(authentication.getRoles(), authentication.getAttributes()))
			.doOnError(error -> log.warn("Confirming the return of patron request {} refused or failed: {}",
				patronRequestId, error.getMessage()));
	}

	@Operation(
		summary = "Copies out on loan while their lending library has holds waiting",
		description = "The lending library's copies on loan through DCB that have holds waiting at that library, with "
			+ "the hold count DCB last read and when, most holds first, a page at a time (size 100 by default, at most "
			+ "200). Reads only what DCB has stored; asks no library system. A library caller sees its own library's "
			+ "copies; consortium staff may name agencies, or see all."
	)
	@Secured({CONSORTIUM_ADMIN, ADMINISTRATOR, LIBRARY_ADMIN})
	@SingleResult
	@Get("/lent-with-holds{?page,size,agencyCodes}")
	public Mono<Page<LentWithHoldsRow>> lentWithHoldsWaiting(@Nullable @QueryValue Integer page,
		@Nullable @QueryValue Integer size, @Nullable @QueryValue String agencyCodes, Authentication authentication) {

		final var caller = CallerScope.from(authentication.getRoles(), authentication.getAttributes());

		if (caller.requiresNarrowing() && caller.isIncoherent()) {
			return Mono.error(new HttpStatusException(HttpStatus.FORBIDDEN, "Access denied: no library on this account."));
		}

		final var agencies = caller.requiresNarrowing() ? String.join(",", caller.agencyCodes()) : agencyCodes;
		final var pageSize = size == null ? 100 : Math.max(1, Math.min(size, 200));

		return Mono.from(patronRequestRepository.findLentWithHoldsWaiting(agencies,
			Pageable.from(page == null ? 0 : Math.max(0, page), pageSize)));
	}

	@Operation(
		summary = "Stop the patron renewing a lent copy",
		description = "For a request on loan: applies at the borrowing library the renewal block DCB applies when the "
			+ "lender's copy has holds waiting, and records who asked. Pressing it again changes nothing. A library "
			+ "caller must be the lending library. Lifting the block again is done in the borrowing library's system."
	)
	@Secured({CONSORTIUM_ADMIN, ADMINISTRATOR, LIBRARY_ADMIN})
	@SingleResult
	@Post(value = "/{patronRequestId}/transition/stop-renewals", consumes = APPLICATION_JSON)
	public Mono<String> stopRenewals(@NotNull final UUID patronRequestId, Authentication authentication) {
		return staffActionRateLimiter.limit(authentication, () ->
			patronRequestAccessGuard.requireOwnership(patronRequestId, authentication)
				.flatMap(id -> stopRenewalsService.stop(id,
					CallerScope.from(authentication.getRoles(), authentication.getAttributes()), authentication.getName())));
	}

	@Operation(
		summary = "Retry the checkout of the lender's copy to the virtual patron",
		description = "For a request on loan whose checkout at the lending library failed, so the lender's copy "
			+ "still shows as in transit or transferred. Reads the lender's copy first and does nothing if it is "
			+ "already checked out. A library caller must be the lending library."
	)
	@Secured({CONSORTIUM_ADMIN, ADMINISTRATOR, LIBRARY_ADMIN})
	@SingleResult
	@Post(value = "/{patronRequestId}/transition/retry-lender-checkout", consumes = APPLICATION_JSON)
	public Mono<String> retryLenderCheckout(@NotNull final UUID patronRequestId, Authentication authentication) {
		log.info("Retry lender checkout for patron request {}", patronRequestId);

		return retryLenderCheckoutService.retry(patronRequestId,
				CallerScope.from(authentication.getRoles(), authentication.getAttributes()), authentication.getName())
			.doOnError(error -> log.warn("Retrying the lender checkout of patron request {} refused or failed: {}",
				patronRequestId, error.getMessage()));
	}

	@Operation(
		summary = "Review a request in Error",
		description = "Reads the lending library's hold and copy and the patron's library's temporary record and hold, "
			+ "changes nothing at either, and answers with what failed (the step, the cause and its patron-facing code), "
			+ "where things stand now, and one recommended action (RETRY, CLEANUP or WAIT) with each call it would make "
			+ "at each library and what it keeps. Writes one line to the request's history and flags it as needing "
			+ "attention. Only for a request in Error (409 otherwise). A library caller must own the request."
	)
	@Secured({CONSORTIUM_ADMIN, ADMINISTRATOR, LIBRARY_ADMIN})
	@SingleResult
	@Post(value = "/{patronRequestId}/review", consumes = APPLICATION_JSON)
	public Mono<FailedRequestReview> reviewPatronRequest(@NotNull final UUID patronRequestId,
		Authentication authentication) {

		return staffActionRateLimiter.limit(authentication, () ->
			patronRequestAccessGuard.requireOwnership(patronRequestId, authentication)
				.flatMap(id -> failedRequestReviewService.review(id, authentication.getName())));
	}

	@Serdeable
	public record BulkActionCommand(@NotNull BulkAction action, @NotNull List<UUID> requestIds) { }

	@Operation(
		summary = "Run one action on up to 10 requests",
		description = "Runs REVIEW, RECOMMENDED (review, then clean up where recommended; a recommended retry is reported, not "
			+ "run, and is taken from the request), CLEANUP (never "
			+ "forced), CHECK_FOR_UPDATES, RETRY_LENDER_CHECKOUT, CONFIRM_RETURNED, STOP_RENEWALS (as the lending library) "
			+ "or MARK_REVIEWED on each request, through the same checks as the action on one request; a library caller "
			+ "acts only on its own library's requests. Answers when all are done, with one result per request in the "
			+ "order given: DONE, REFUSED (not allowed, nothing changed) or FAILED, with a short detail. Nothing is "
			+ "kept: send a larger selection as several calls, one after another. On each DCB instance: 4 requests at "
			+ "a time per call, one running call per caller, and 2 requests at a time touching any one library system, "
			+ "counting every system a clean up reaches."
	)
	@Secured({CONSORTIUM_ADMIN, ADMINISTRATOR, LIBRARY_ADMIN})
	@SingleResult
	@Post(value = "/bulk", consumes = APPLICATION_JSON)
	public Mono<BulkResults> runBulkAction(@Body @Valid BulkActionCommand command, Authentication authentication) {
		return staffActionRateLimiter.limit(authentication, () ->
			bulkActionService.run(command.action(), command.requestIds(), authentication));
	}

	/**
	 * Explicitly attempts to progress this request by polling downstream systems and then 
	 * looking for applicable transitions.
	 */
	@SingleResult
	@Post(value = "/{patronRequestId}/update", consumes = APPLICATION_JSON)
	public Mono<UUID> updatePatronRequest(@NotNull final UUID patronRequestId,
		Authentication authentication) {

		return patronRequestAccessGuard.requireOwnership(patronRequestId, authentication)
			.flatMap(trackingService::forceUpdate);
	}

	@Operation(
		summary = "Retry a request in Error from the step that failed",
		description = "Rolls the request back to the status it had before Error and checks it at once. Consortium "
			+ "staff may retry any request; library staff only their own library's, through the ownership check. "
			+ "Review the request first (POST /{id}/review) to see exactly what the retry will do."
	)
	@Secured({CONSORTIUM_ADMIN, ADMINISTRATOR, LIBRARY_ADMIN})
	@SingleResult
	@Post(value = "/{patronRequestId}/rollback", consumes = APPLICATION_JSON)
	public Mono<UUID> rollbackPatronRequest(@NotNull final UUID patronRequestId, Authentication authentication) {
		return staffActionRateLimiter.limit(authentication, () ->
			patronRequestAccessGuard.requireOwnership(patronRequestId, authentication)
				.flatMap(id -> patronRequestService.initialiseRollback(id, authentication.getName())));
	}

	/**
	 * LIBRARY_READ_ONLY is included on the three placement routes DELIBERATELY, and the
	 * role name is the reason it needs saying: it means read-only CONFIGURATION, not
	 * read-only circulation. dcb-admin-for-libraries confines those users to
	 * /requesting/*, which is precisely where staff requesting, walk-ups and expedited
	 * checkout live, so front-desk staff hold this role and place requests all day.
	 * Excluding it here 403s them.
	 *
	 * It is NOT on update/rollback/cleanup: those rewrite request state, are reached
	 * from /patronRequests/* which the same UI blocks for this role, and are genuinely
	 * not read-only work.
	 */
	@Secured({CONSORTIUM_ADMIN, ADMINISTRATOR, LIBRARY_ADMIN, LIBRARY_READ_ONLY,
		RoleNames.INTERNAL_API})
	@SingleResult
	@Post(value = "/place", consumes = APPLICATION_JSON)
	public Mono<PatronRequestView> placePatronRequest(
		@Body @Valid PlacePatronRequestCommand command, Authentication authentication) {

		log.info("REST, place patron request: {}", command);

		return patronRequestService.placePatronRequest(placedBy(command, authentication))
			.map(PatronRequestView::from);
	}

	/**
	 * For situations such as on-site borrowing. Must include item due date in response.
	 */
	@Secured({CONSORTIUM_ADMIN, ADMINISTRATOR, LIBRARY_ADMIN, LIBRARY_READ_ONLY,
		RoleNames.INTERNAL_API})
	@SingleResult
	@Post(value = "/place/expeditedCheckout", consumes = APPLICATION_JSON)
	public Mono<PatronRequestView> placePatronRequestExpeditedCheckout(
		@Body @Valid PlacePatronRequestCommand command, Authentication authentication) {

		log.info("REST, place patron request with expedited checkout: {}", command);

		return patronRequestService.placePatronRequestExpeditedCheckout(placedBy(command, authentication))
			.map(PatronRequestView::from);
	}

	private PlacePatronRequestCommand placedBy(PlacePatronRequestCommand command,
		Authentication authentication) {

		return command.toBuilder()
			.isPlacedByStaff(staffClients.issuedTo(authentication))
			.build();
	}

	/**
	 * A walk-up, placed by staff at the library holding the item. A library-level caller may
	 * place one only for an item at a library in its own token; the service then checks that
	 * the item's library is on the named system.
	 */
	@Secured({CONSORTIUM_ADMIN, ADMINISTRATOR, LIBRARY_ADMIN, LIBRARY_READ_ONLY,
		RoleNames.INTERNAL_API})
	@SingleResult
	@Post(value = "/place/walkup", consumes = APPLICATION_JSON)
	public Mono<PatronRequestView> placeWalkUpRequest(
		@Body @Valid WalkUpRequestCommand command, Authentication authentication) {

		final var scope = CallerScope.from(authentication.getRoles(), authentication.getAttributes());

		if (scope.isIncoherent() || (scope.requiresNarrowing()
			&& !scope.agencyCodes().contains(command.getItemAgencyCode()))) {

			return Mono.error(new HttpStatusException(HttpStatus.FORBIDDEN,
				"A walk-up may only be placed for an item at the caller's own library"));
		}

		log.debug("REST, place walk-up request for an item at {}", command.getItemHostLmsCode());

		return patronRequestService.placeWalkUpRequest(command)
			.map(PatronRequestView::from);
	}

	// At first, this should only be for consortial administrators or other admin users.
	// Gets requests by patron barcode and has modes for 'active' and 'all time'
	// Useful for consortium admins and possibly also discovery services.
	@Secured({CONSORTIUM_ADMIN, ADMINISTRATOR})
	@Operation(
		summary = "List Requests by Patron Barcode",
		description = "Returns a list of patron requests associated with a specific barcode and Host LMS."
	)
	@Get(value = "/{hostLmsCode}")
	public Flux<PatronRequestSummary> getPatronRequestsByBarcode(
		@Parameter(description = "The Host LMS Code") String hostLmsCode,
		@Parameter(description = "The Patron's Barcode") @QueryValue String barcode,
		@Parameter(description = "Filter mode: 'active' (default) or 'all'") @QueryValue(defaultValue = "active") @Nullable String mode) {

		return requestsForPatronBarcode(hostLmsCode, barcode, mode);
	}

	/**
	 * LEGACY. The path this route shipped on, and the one EBSCO Locate calls in
	 * production with its ADMIN service credential. Locate is closed-source and outside
	 * this workspace, so the rename to /patrons/requests/{hostLmsCode} would have 404'd a
	 * live integration; the rename was cosmetic, the security work was the role set.
	 *
	 * A SEPARATE METHOD rather than a second uri on the one above, because @Secured is
	 * per-method: this alias keeps 8.71.0's roles, CONSORTIUM_ADMIN and ADMINISTRATOR.
	 *
	 * Delete when EBSCO confirms it has moved. See
	 * docs/discovery-service-approach.md section 8.
	 */
	@Secured({CONSORTIUM_ADMIN, ADMINISTRATOR})
	@Operation(
		summary = "List Requests by Patron Barcode (legacy path)",
		description = "Deprecated alias of GET /patrons/requests/{hostLmsCode}, retained for an "
			+ "existing integration. Use the current path."
	)
	@Get(value = "/patrons/{hostLmsCode}/requests")
	public Flux<PatronRequestSummary> getPatronRequestsByBarcodeLegacyPath(
		@Parameter(description = "The Host LMS Code") String hostLmsCode,
		@Parameter(description = "The Patron's Barcode") @QueryValue String barcode,
		@Parameter(description = "Filter mode: 'active' (default) or 'all'") @QueryValue(defaultValue = "active") @Nullable String mode) {

		return requestsForPatronBarcode(hostLmsCode, barcode, mode);
	}

	private Flux<PatronRequestSummary> requestsForPatronBarcode(String hostLmsCode, String barcode,
		String mode) {

		final var rawRequests = "all".equalsIgnoreCase(mode)
			? patronRequestRepository.findAllRequestsForPatronByBarcode(hostLmsCode, barcode)
			: patronRequestRepository.findActiveRequestsForPatronByBarcode(hostLmsCode, barcode);

		// Staff enrichment: errorMessage is retained here because a librarian can act
		// on it. The patron-facing path deliberately drops it.
		return rawRequests.map(PatronStatusMapper::enrichForStaff);
	}

	@Error
	public HttpResponse<Map<String, String>> onRetryRefused(LenderCheckoutRetryRefused refusal) {
		return HttpResponse.<Map<String, String>>status(HttpStatus.TOO_MANY_REQUESTS)
			.header("Retry-After", String.valueOf(refusal.getRetryAfter().toSeconds()))
			.body(Map.of("code", refusal.getCode(), "message", refusal.getMessage()));
	}

	@Error
	public HttpResponse<ChecksFailure> onCheckFailure(PreflightCheckFailedException exception) {
		return badRequest(ChecksFailure.builder()
			.failedChecks(exception.getFailedChecks())
			.build());
	}

	// The patron-facing "my requests" list and patron-initiated cancellation used to
	// live here, gated on a PATRON role. Both moved to
	// org.olf.dcb.core.api.discovery.DiscoveryPatronRequestsController: on a
	// controller whose class default is a staff role set, a patron-shaped endpoint is
	// one forgotten annotation away from granting patrons everything else in the file.

	/**
	 * LEGACY. Retained for EBSCO Locate, which calls this in production with an ADMIN
	 * service credential and cannot be changed -- it is closed-source and outside this
	 * workspace, so the compatibility audit that cleared the admin UIs could not see it.
	 *
	 * Do not build anything new on this. It self-scopes off localSystemCode /
	 * localSystemPatronId claims ON THE CALLER'S OWN TOKEN, which is the confused-deputy
	 * shape the discovery work exists to replace: the caller's credential decides which
	 * patron's requests come back. It is tolerable here ONLY because ADMINISTRATOR can
	 * already read every request in the consortium through the barcode route and GraphQL,
	 * so the claims lookup grants no authority the role does not already have.
	 *
	 * A service credential carries no patron claims, so for one it returns an empty page
	 * rather than failing -- which is exactly what it did before this branch, and is why
	 * this must NOT be "fixed" into returning everything.
	 *
	 * The replacement is GET /discovery/requests, where the patron is a verified
	 * assertion rather than a claim on the caller's own token. Delete this when EBSCO
	 * has moved. See docs/discovery-service-approach.md section 8.
	 */
	@Secured(ADMINISTRATOR)
	@Operation(summary = "Browse Requests", description = "Paginate through the list of Patron Requests", parameters = {
			@Parameter(in = ParameterIn.QUERY, name = "number", description = "The page number", schema = @Schema(type = "integer", format = "int32"), example = "1"),
			@Parameter(in = ParameterIn.QUERY, name = "size", description = "The page size", schema = @Schema(type = "integer", format = "int32"), example = "100") })
	@Get("/{?pageable*}")
	public Mono<Page<PatronRequest>> list(@Parameter(hidden = true) @Valid Pageable pageable,
			Authentication authentication) {

		Map<String, Object> claims = authentication.getAttributes();
		Object patron_home_system = claims.get("localSystemCode");
		Object patron_home_id = claims.get("localSystemPatronId");

		if (pageable == null) {
			pageable = Pageable.from(0, 100);
		}

		if ((patron_home_system != null) && (patron_home_id != null)) {
			log.debug("Finding requests for {} {}", patron_home_system, patron_home_id);
			return Mono.from(patronRequestRepository.findRequestsForPatron(patron_home_system.toString(),
					patron_home_id.toString(), pageable));
		} else {
			// No patron claims on the caller's token: an empty page, as before. Not an
			// error, and deliberately not "everything".
			log.debug("No patron claims on the calling token; returning an empty page");
			return Mono.empty();
		}
	}


	@Value
	@Serdeable
	@Builder
	public static class ChecksFailure {
		List<FailedPreflightCheck> failedChecks;
	}
}
