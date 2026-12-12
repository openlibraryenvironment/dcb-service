package org.olf.dcb.storage;

import io.micronaut.core.annotation.Introspected;
import io.micronaut.core.annotation.NonNull;
import io.micronaut.core.annotation.Nullable;
import io.micronaut.core.annotation.Vetoed;
import io.micronaut.core.async.annotation.SingleResult;
import io.micronaut.data.annotation.Id;
import io.micronaut.data.annotation.Join;
import io.micronaut.data.annotation.Query;
import io.micronaut.data.model.Page;
import io.micronaut.data.model.Pageable;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import org.olf.dcb.core.api.serde.*;
import org.olf.dcb.core.model.PatronIdentity;
import org.olf.dcb.core.model.PatronRequest;
import org.olf.dcb.core.model.PatronRequest.Status;
import org.reactivestreams.Publisher;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

import java.time.Instant;
import java.time.LocalDateTime;
import java.util.Collection;
import java.util.UUID;

import static services.k_int.utils.StringUtils.truncate;


public interface PatronRequestRepository {
	@NonNull
	@SingleResult
	Publisher<? extends PatronRequest> save(@Valid @NotNull @NonNull PatronRequest patronRequest);

	@NonNull
	@SingleResult
	Publisher<? extends PatronRequest> update(@Valid @NotNull @NonNull PatronRequest patronRequest);

	@NonNull
	@SingleResult
	Publisher<PatronRequest> findById(@NotNull UUID id);

	@SingleResult
	@Vetoed
	Publisher<Long> captureClusterBib(UUID clusterId, UUID bibId);

	/**
	 * The requests an agency is party to as borrower, as current or earlier supplier, or as
	 * pickup library. Wider than {@link org.olf.dcb.security.RequestInvolvement}, which leaves out
	 * earlier suppliers, because this counts what still refers to the agency, not who may read.
	 */
	@NonNull
	@SingleResult
	@Vetoed
	Publisher<Long> countInvolvingAgency(@NonNull UUID agencyId, @NonNull String agencyCode);

	/**
	 * The requests {@link #countInvolvingAgency} counts, less those in {@code settledStatuses},
	 * by status, with how many of each were last updated before {@code unchangedBefore}.
	 */
	@NonNull
	@Vetoed
	Publisher<UnsettledRequestCount> countUnsettledInvolvingAgencyByStatus(@NonNull UUID agencyId,
		@NonNull String agencyCode, @NonNull Collection<String> settledStatuses, @NonNull Instant unchangedBefore);

	@NonNull
	Publisher<PatronRequest> queryAll();

	@NonNull
	@SingleResult
	Publisher<Page<PatronRequest>> queryAll(Pageable page);

	@SingleResult
	Publisher<Void> delete(UUID id);
	
	@Vetoed
	Publisher<PatronRequest> findAllTrackableRequests(Iterable<Status> terminalStates, Iterable<String> supplierStatuses, Iterable<String> supplierItemStatuses);

	// local_request_id must be not null, it must currently be in a tracked state and the request itself must be trackable
	@Query(value = "SELECT p.* from patron_request p  where ( p.local_request_status is null OR p.local_request_status in ( select code from status_code where model = 'PatronRequest' and tracked = true ) ) and p.status_code in ( select code from status_code where model = 'DCBRequest' and tracked = true )", nativeQuery = true)
	Publisher<PatronRequest> findTrackedPatronHolds();



	// Bounded by idx_pr_patron: one patron's requests. Anything not yet cleaned up counts, ERROR included
	@SingleResult
	@Query(value = "SELECT count(*) FROM patron_request WHERE patron_id = :patronId AND status_code NOT IN ('FINALISED', 'ARCHIVED')", nativeQuery = true)
	Publisher<Long> countUnfinishedRequestsForPatron(UUID patronId);

	@Query(value = "SELECT p.* from patron_request p  where p.status_code in ( select code from status_code where model = 'DCBRequest' and tracked = true )", nativeQuery = true)
	Publisher<PatronRequest> findProgressibleDCBRequests();



	// Find all the virtual items that we need to track - there must be an item id, the current item state must be null or a tracked state
  // and the request itself must be in a trackable state (Ie don't track item states for FINALISED requests)
	@Query(value = "SELECT p.* from patron_request p  where ( p.local_item_status is null or p.local_item_status in ( select code from status_code where model = 'VirtualItem' and tracked = true ) ) and p.status_code in ( select code from status_code where model = 'DCBRequest' and tracked = true )", nativeQuery = true)
	Publisher<PatronRequest> findTrackedVirtualItems();

	@Query(value = "SELECT pr.* from patron_request pr, patron_identity pi, host_lms h where pr.patron_id = pi.patron_id and pi.host_lms_id = h.id and h.code = :patronSystem and pi.local_id = :patronId and pi.home_identity=true order by pr.date_updated", countQuery = "SELECT count(pr.id) from patron_request pr, patron_identity pi, host_lms h where pr.patron_id = pi.patron_id and pi.host_lms_id = h.id and h.code = :patronSystem and pi.local_id = :patronId and pi.home_identity=true", nativeQuery = true)
	Publisher<Page<PatronRequest>> findRequestsForPatron(String patronSystem, String patronId, Pageable pageable);

	/**
	 * One request, ONLY when it belongs to the given patron — the ownership check for
	 * self-service actions like patron-initiated cancellation. Empty = not found OR
	 * not yours; deliberately indistinguishable so ids cannot be probed.
	 *
	 * THE ownership predicate for patron self-service. {@link #findSummariesForPatron}
	 * uses exactly the same join, so "which requests are mine" and "may I cancel this
	 * one" can never disagree.
	 *
	 * Keyed on pr.patron_id plus the patron's HOME identity at the asserted Host LMS.
	 * NOT on requesting_identity_id, which looks more precise and is wrong for this
	 * purpose: that column is @Nullable and only populated later in the workflow by
	 * ValidatePatronTransition, so a join through it silently hides a request the
	 * patron has just placed (SUBMITTED_TO_DCB, PATRON_VERIFIED) from their own list.
	 * patron_id is set at creation and never null.
	 *
	 * The Patron row is one human; its home identity is who they are. A caller that can
	 * assert (hostLmsCode, localId) matching that home identity IS that human, so the
	 * request is theirs. DISTINCT guards the data-integrity edge case of a Patron
	 * carrying two home_identity rows.
	 */
	@Query(value = """
		SELECT DISTINCT pr.*
		FROM patron_request pr
		JOIN patron_identity pi ON pr.patron_id = pi.patron_id
		JOIN host_lms h ON pi.host_lms_id = h.id
		WHERE pr.id = :patronRequestId
		  AND h.code = :patronSystem
		  AND pi.local_id = :patronId
		  AND pi.home_identity = true
		""", nativeQuery = true)
	Publisher<PatronRequest> findOwnedRequest(UUID patronRequestId, String patronSystem, String patronId);

	/**
	 * RequestInvolvement for one request, as SQL. The pickup code is only cast when it is shaped
	 * like a UUID, because a failed cast would fail the whole query; the cast lets the location's
	 * primary key serve the join.
	 */
	@Query(value = """
		SELECT a.code FROM patron_request pr
		  JOIN patron_identity pi ON pi.id = pr.requesting_identity_id
		  JOIN agency a ON a.id = pi.resolved_agency_id
		  WHERE pr.id = :patronRequestId
		UNION
		SELECT sr.local_agency FROM supplier_request sr
		  WHERE sr.patron_request_id = :patronRequestId AND sr.local_agency IS NOT NULL
		UNION
		SELECT a.code FROM patron_request pr
		  JOIN location l ON l.id = CASE
		    WHEN pr.pickup_location_code ~ '^[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}$'
		    THEN CAST(pr.pickup_location_code AS uuid) END
		  JOIN agency a ON a.id = l.agency_fk
		  WHERE pr.id = :patronRequestId
		""", nativeQuery = true)
	Publisher<String> findInvolvedAgencyCodes(UUID patronRequestId);


	@Introspected
	public record ScheduledTrackingRecord(UUID id, @Nullable String status_code, @Nullable Instant next_scheduled_poll) {	};

	// If you change the where clause, make sure you keep the index aligned otherwise it will probably do a full table scan 
	@Query(value = "SELECT pr.id, pr.status_code, pr.next_scheduled_poll from patron_request pr where pr.next_scheduled_poll < now() and pr.is_too_long = false order by pr.next_scheduled_poll", nativeQuery = true)
	Publisher<ScheduledTrackingRecord> findScheduledChecks();

	@SingleResult
	@NonNull
	default Publisher<PatronRequest> saveOrUpdate(@Valid @NotNull @NonNull PatronRequest pc) {
		return Mono.from(this.existsById(pc.getId()))
				.flatMap(update -> Mono.from(update ? this.update(pc) : this.save(pc)));
	}
	

	@NonNull
	@SingleResult
	Publisher<Boolean> existsById(@NonNull UUID id);
	
	@NonNull
	@SingleResult
	Publisher<Void> updateStatusAndErrorMessage(@Id UUID id, PatronRequest.Status status, String errorMessage);
	
	@NonNull
	@SingleResult
	Publisher<Void> updateIsTooLongAndNeedsAttention(@Id UUID id, Boolean isTooLong, Boolean needsAttention);

	@NonNull
	@SingleResult
	Publisher<Void> updateNeedsAttention(@Id UUID id, Boolean needsAttention);
	
	@NonNull
	@SingleResult
	default Publisher<Void> updateStatusWithError(@Id UUID id, String errorMessage) {
		// Truncate message to length shorter than database column
		return Mono.from(updateToError(id, truncate(errorMessage, 255), Instant.now())).then();
	}

	// One write, so the status and the time it was entered cannot disagree; a request erring again keeps its time
	@NonNull
	@SingleResult
	@Query(value = """
		UPDATE patron_request
		SET status_code = 'ERROR',
			error_message = :errorMessage,
			current_status_timestamp = CASE WHEN status_code = 'ERROR' THEN current_status_timestamp ELSE :now END,
			date_updated = :now
		WHERE id = :id""", nativeQuery = true)
	Publisher<Long> updateToError(UUID id, String errorMessage, Instant now);

	@NonNull
	@SingleResult
	Publisher<PatronIdentity> findRequestingIdentityById(UUID id);

	@NotNull
	@SingleResult
	@Query(value = "SELECT pr.* from patron_request pr, supplier_request sr where sr.patron_request_id = pr.id and sr.id = :srid", nativeQuery = true)
	Publisher<PatronRequest> getPRForSRID(UUID srid);

	@NotNull
	@SingleResult
	@Query(value = "SELECT pr.* from patron_request pr, inactive_supplier_request sr where sr.patron_request_id = pr.id and sr.id = :inactiveSupplierRequestId", nativeQuery = true)
	Publisher<PatronRequest> getPatronRequestByInactiveSupplierRequestId(UUID inactiveSupplierRequestId);

	// Borrowing system tracking updates
	Publisher<Long> updateLocalRequestTracking(@Id @NotNull UUID id, @Nullable String localRequestStatus, @Nullable String rawLocalRequestStatus, Instant localRequestLastCheckTimestamp, Long localRequestStatusRepeat);
	Publisher<Long> updateLocalItemTracking(@Id @NotNull UUID id, @Nullable String localItemStatus, @Nullable String rawLocalItemStatus, Instant localItemLastCheckTimestamp, Long localItemStatusRepeat);

	// Pickup system tracking updates
	Publisher<Long> updatePickupRequestTracking(@Id @NotNull UUID id, @Nullable String pickupRequestStatus, @Nullable String rawPickupRequestStatus, Instant pickupRequestLastCheckTimestamp, Long pickupRequestStatusRepeat);
	Publisher<Long> updatePickupItemTracking(@Id @NotNull UUID id, @Nullable String pickupItemStatus, @Nullable String rawPickupItemStatus, Instant pickupItemLastCheckTimestamp, Long pickupItemStatusRepeat);

	// Bounded by one patron's own requests, through idx_pr_patron, and to 50 by the limit.
	// Volumes are compared by the caller: only VolumeDesignation can say two are the same
	@Query(value = """
		select pr.id as id, pr.requested_volume_designation as requested_volume_designation
		from patron_request pr
		where pr.patron_id = (
			select pi.patron_id
			from patron_identity pi
			join host_lms h on h.id = pi.host_lms_id
			where pi.local_id = :patronLocalId and h.code = :patronHostLmsCode
			limit 1)
		  and pr.bib_cluster_id = :bibClusterId
		  and pr.status_code in (:activeStates)
		  and pr.is_too_long is not true
		  and (:placedSince is null or pr.date_created >= :placedSince)
		order by pr.date_created
		limit 50
		""", nativeQuery = true)
	Publisher<ActiveTitleRequest> findActiveRequestsForPatronAndTitle(String patronHostLmsCode,
		String patronLocalId, UUID bibClusterId, Collection<String> activeStates, @Nullable Instant placedSince);

	@Introspected
	record ActiveTitleRequest(UUID id, @Nullable String requestedVolumeDesignation) {
	}

	// The copy's active supplier requests through idx_supplier_request_item, met with one patron's
	// requests through idx_pr_patron. A chosen copy is on the request itself only until the borrower
	// hold is placed, when those fields take the virtual item: the supplier request carries it after
	@SingleResult
	@Query(value = """
		select pr.id
		from patron_request pr
		where pr.patron_id = (
			select pi.patron_id
			from patron_identity pi
			join host_lms h on h.id = pi.host_lms_id
			where pi.local_id = :patronLocalId and h.code = :patronHostLmsCode
			limit 1)
		  and pr.status_code in (:activeStates)
		  and pr.is_too_long is not true
		  and (:placedSince is null or pr.date_created >= :placedSince)
		  and (
			pr.id in (
				select sr.patron_request_id
				from supplier_request sr
				where sr.is_active and sr.host_lms_code = :itemHostLmsCode and sr.local_item_id = :itemLocalId)
			or (pr.is_manually_selected_item is true
				and pr.local_item_hostlms_code = :itemHostLmsCode and pr.local_item_id = :itemLocalId
				and pr.status_code in (:beforeBorrowerPlacement)))
		order by pr.date_created
		limit 1
		""", nativeQuery = true)
	Publisher<UUID> findActiveRequestForPatronAndCopy(String patronHostLmsCode, String patronLocalId,
		String itemHostLmsCode, String itemLocalId, Collection<String> activeStates,
		Collection<String> beforeBorrowerPlacement, @Nullable Instant placedSince);

	Publisher<PatronRequest> findAllByPickupLocationCode(String pickupLocationCode);

  default Publisher<Long> getActiveRequestCountForPatron(String hostLmsCode, String patronId) {
    return getActiveRequestCountForPatron(hostLmsCode, patronId, Status.ACTIVE_STATE_CODES);
  }

  @SingleResult
  @Query(value = """
    select count(pr.*)
    from patron_request pr,
         patron_identity pi,
         host_lms hl
    where pr.requesting_identity_id = pi.id
      and pi.host_lms_id = hl.id
      and pi.local_id=:patronId
      and hl.code = :hostLmsCode
      and pr.status_code in (:activeStates)
    """, nativeQuery = true)
  Publisher<Long> getActiveRequestCountForPatron(String hostLmsCode, String patronId, Collection<String> activeStates);

	default Publisher<PatronRequest> findActiveRequestHoldingSupplierItem(String hostLmsCode, String localItemId) {
		return findActiveRequestHoldingSupplierItem(hostLmsCode, localItemId, Status.ACTIVE_STATE_CODES);
	}

	/**
	 * Of the systems a new request would create a virtual item in for this supplier copy (its
	 * borrowing system, and its pickup system when that is another one), those where an earlier
	 * request on the copy has not created its virtual item yet but will: it is still tracked and in
	 * one of the given statuses, for that system as its borrowing system or as its pickup system.
	 * At most two rows.
	 */
	@Query(value = """
		with new_request_systems as (
			select cast(:borrowingHostLmsCode as varchar) as code
			union
			select h.code from agency a join host_lms h on h.id = a.host_lms_id
			where a.code = :pickupAgencyCode
		)
		select nrs.code
		from new_request_systems nrs
		where nrs.code <> :supplierHostLmsCode
		  and exists (
			select 1
			from supplier_request sr
			join patron_request pr on pr.id = sr.patron_request_id
			left join location pl on cast(pl.id as varchar) = pr.pickup_location_code
			left join agency pa on pa.id = pl.agency_fk
			left join host_lms ph on ph.id = pa.host_lms_id
			where sr.host_lms_code = :supplierHostLmsCode
			  and sr.local_item_id = :supplierLocalItemId
			  and sr.is_active = true
			  and pr.is_too_long is not true
			  and ((pr.patron_hostlms_code = nrs.code and pr.status_code in (:beforeBorrowerPlacement))
			    or (ph.code = nrs.code and pr.status_code in (:beforePickupPlacement))))
		""", nativeQuery = true)
	Publisher<String> findSystemsAwaitingVirtualItemForSupplierCopy(String supplierHostLmsCode,
		String supplierLocalItemId, String borrowingHostLmsCode, @Nullable String pickupAgencyCode,
		Collection<String> beforeBorrowerPlacement, Collection<String> beforePickupPlacement);

	/**
	 * Of the systems a new request would create a virtual item in for this supplier copy, those
	 * where DCB recorded creating a virtual item for an earlier request on the copy and that request
	 * has not been finalised, which is when the virtual item is deleted. At most two rows.
	 */
	@Query(value = """
		with new_request_systems as (
			select cast(:borrowingHostLmsCode as varchar) as code
			union
			select h.code from agency a join host_lms h on h.id = a.host_lms_id
			where a.code = :pickupAgencyCode
		)
		select nrs.code
		from new_request_systems nrs
		where nrs.code <> :supplierHostLmsCode
		  and exists (
			select 1
			from supplier_request sr
			join patron_request pr on pr.id = sr.patron_request_id
			left join location pl on cast(pl.id as varchar) = pr.pickup_location_code
			left join agency pa on pa.id = pl.agency_fk
			left join host_lms ph on ph.id = pa.host_lms_id
			where sr.host_lms_code = :supplierHostLmsCode
			  and sr.local_item_id = :supplierLocalItemId
			  and sr.is_active = true
			  and pr.status_code not in ('FINALISED', 'ARCHIVED')
			  and ((pr.patron_hostlms_code = nrs.code and pr.local_item_id is not null)
			    or (ph.code = nrs.code and pr.pickup_item_id is not null)))
		""", nativeQuery = true)
	Publisher<String> findSystemsWithRecordedVirtualItemForSupplierCopy(String supplierHostLmsCode,
		String supplierLocalItemId, String borrowingHostLmsCode, @Nullable String pickupAgencyCode);

	/**
	 * Whether this patron has another unfinished request holding this supplier copy: an active
	 * supplier request with a hold placed whose last recorded status is not one of the given gone
	 * statuses. The patron is their DCB id, or else their id at the borrowing system.
	 */
	@SingleResult
	@Query(value = """
		select exists (
			select 1
			from supplier_request sr
			join patron_request pr on pr.id = sr.patron_request_id
			where sr.host_lms_code = :supplierHostLmsCode
			  and sr.local_item_id = :supplierLocalItemId
			  and sr.is_active = true
			  and sr.local_id is not null
			  and (sr.local_status is null or sr.local_status not in (:goneStatuses))
			  and pr.status_code not in ('FINALISED', 'ARCHIVED')
			  and pr.id is distinct from cast(:patronRequestId as uuid)
			  and pr.patron_id = coalesce(cast(:patronId as uuid), (
				select pi.patron_id
				from patron_identity pi
				join host_lms h on h.id = pi.host_lms_id
				where pi.local_id = :patronLocalId and h.code = :patronHostLmsCode
				limit 1)))
		""", nativeQuery = true)
	Publisher<Boolean> existsLiveSupplierHoldForPatronOnCopy(String supplierHostLmsCode,
		String supplierLocalItemId, @Nullable UUID patronId, @Nullable String patronLocalId,
		@Nullable String patronHostLmsCode, @Nullable UUID patronRequestId, Collection<String> goneStatuses);

	// Served by idx_supplier_request_item, which covers only active supplier requests
	@SingleResult
	@Query(value = """
		select pr.*
		from patron_request pr
		join supplier_request sr on sr.patron_request_id = pr.id
		where sr.host_lms_code = :hostLmsCode
		  and sr.local_item_id = :localItemId
		  and sr.is_active = true
		  and pr.status_code in (:activeStates)
		order by pr.date_created
		limit 1
		""", nativeQuery = true)
	Publisher<PatronRequest> findActiveRequestHoldingSupplierItem(String hostLmsCode, String localItemId,
		Collection<String> activeStates);

	// The following methods provide a limited patron request summary for a patron's active and all-time requests.
	// This is intended for discovery services who cannot make use of the GraphQL APIs available
	// And who need to provide a summary for patrons
	@Query(value = """
        SELECT
            pr.id,
            CAST(pr.status_code AS VARCHAR) as status,
            CAST(pr.outcome_code AS VARCHAR) as outcome,
            CAST(pr.next_expected_status AS VARCHAR) as next_expected_status,
            pr.elapsed_time_in_current_status as time_in_state,
            pr.error_message,
            cr.title as title,
            pr.pickup_location_code,
            (SELECT l.name FROM location l WHERE l.code = pr.pickup_location_code LIMIT 1) as pickup_location_name,
            pr.active_workflow,
            pr.bib_cluster_id,
            pr.date_created,
            pr.date_updated
        FROM patron_request pr
        JOIN patron_identity pi ON pr.requesting_identity_id = pi.id
        LEFT JOIN cluster_record cr ON pr.bib_cluster_id = cr.id
        WHERE pr.patron_hostlms_code = :hostLmsCode
          -- local_barcode holds either a bare barcode or a list literal
          -- "[b1, b2, b3]" (see PatronIdentity.getParsedBarcodes). Match an ELEMENT
          -- EXACTLY. This was LIKE '%barcode%', which matched substrings: a barcode
          -- of '1' returned every patron at this Host LMS whose barcode contained a
          -- '1', along with their titles and pickup locations.
          AND :patronBarcode = ANY (
                string_to_array(translate(pi.local_barcode, '[] ', ''), ',')
              )
          AND pr.status_code IN (:activeStates)
        ORDER BY pr.date_updated DESC
    """, nativeQuery = true)
	Flux<PatronRequestSummaryProjection> findActiveRequestsForPatronByBarcode(String hostLmsCode, String patronBarcode, Collection<String> activeStates);

	default Flux<PatronRequestSummaryProjection> findActiveRequestsForPatronByBarcode(String hostLmsCode, String patronBarcode) {
		return findActiveRequestsForPatronByBarcode(hostLmsCode, patronBarcode, Status.ACTIVE_STATE_CODES);
	}

	// While the active requests are most useful for the discovery services, all time data also has its use for consortial admins
	@Query(value = """
        SELECT
            pr.id,
            CAST(pr.status_code AS VARCHAR) as status,
            CAST(pr.outcome_code AS VARCHAR) as outcome,
            CAST(pr.next_expected_status AS VARCHAR) as next_expected_status,
            pr.elapsed_time_in_current_status as time_in_state,
            pr.error_message,
            cr.title as title,
            pr.pickup_location_code,
            (SELECT l.name FROM location l WHERE l.code = pr.pickup_location_code LIMIT 1) as pickup_location_name,
            pr.active_workflow,
            pr.bib_cluster_id,
            pr.date_created,
            pr.date_updated
        FROM patron_request pr
        JOIN patron_identity pi ON pr.requesting_identity_id = pi.id
        LEFT JOIN cluster_record cr ON pr.bib_cluster_id = cr.id
        WHERE pr.patron_hostlms_code = :hostLmsCode
          -- local_barcode holds either a bare barcode or a list literal
          -- "[b1, b2, b3]" (see PatronIdentity.getParsedBarcodes). Match an ELEMENT
          -- EXACTLY. This was LIKE '%barcode%', which matched substrings: a barcode
          -- of '1' returned every patron at this Host LMS whose barcode contained a
          -- '1', along with their titles and pickup locations.
          AND :patronBarcode = ANY (
                string_to_array(translate(pi.local_barcode, '[] ', ''), ',')
              )
        ORDER BY pr.date_updated DESC
    """, nativeQuery = true)
	Flux<PatronRequestSummaryProjection> findAllRequestsForPatronByBarcode(String hostLmsCode, String patronBarcode);

	// Paged summary of a patron's own requests, keyed by the identity DCB verified from
	// a discovery service's patron assertion. Uses THE ownership predicate — the same
	// join as findOwnedRequest above, so "which requests are mine" and "may I cancel
	// this one" can never disagree. See that method for why it is patron_id and not
	// requesting_identity_id.
	//
	// Projected to PatronRequestSummaryProjection because the raw PatronRequest entity
	// has no serializable introspection (returning it 500s at render time).
	@Query(value = """
        SELECT DISTINCT
            pr.id,
            CAST(pr.status_code AS VARCHAR) as status,
            CAST(pr.outcome_code AS VARCHAR) as outcome,
            CAST(pr.next_expected_status AS VARCHAR) as next_expected_status,
            pr.elapsed_time_in_current_status as time_in_state,
            pr.error_message,
            cr.title as title,
            pr.pickup_location_code,
            (SELECT l.name FROM location l WHERE l.code = pr.pickup_location_code LIMIT 1) as pickup_location_name,
            pr.active_workflow,
            pr.bib_cluster_id,
            pr.date_created,
            pr.date_updated
        FROM patron_request pr
        JOIN patron_identity pi ON pr.patron_id = pi.patron_id
        JOIN host_lms h ON pi.host_lms_id = h.id
        LEFT JOIN cluster_record cr ON pr.bib_cluster_id = cr.id
        WHERE h.code = :patronSystem
          AND pi.local_id = :patronId
          AND pi.home_identity = true
        ORDER BY pr.date_updated DESC
    """, countQuery = """
        SELECT count(DISTINCT pr.id)
        FROM patron_request pr
        JOIN patron_identity pi ON pr.patron_id = pi.patron_id
        JOIN host_lms h ON pi.host_lms_id = h.id
        WHERE h.code = :patronSystem
          AND pi.local_id = :patronId
          AND pi.home_identity = true
    """, nativeQuery = true)
	Publisher<Page<PatronRequestSummaryProjection>> findSummariesForPatron(String patronSystem, String patronId, Pageable pageable);

	// Keyset paging on (date_updated, id), at most :size rows. No index on date_updated yet (awaiting
	// schema approval), so each page reads patron_request in full
	@Query(value = """
        SELECT pr.id,
            CAST(pr.status_code AS VARCHAR) as status,
            pr.error_message,
            pr.date_updated
        FROM patron_request pr
        WHERE (pr.date_updated, pr.id) > (:since, :afterId)
        ORDER BY pr.date_updated, pr.id
        LIMIT :size
    """, nativeQuery = true)
	Publisher<RequestChangeProjection> findChangedSince(Instant since, UUID afterId, int size);

	// Loans only, so a few thousand rows at most consortium-wide; paged, one page per call
	@Query(value = """
        SELECT pr.id,
            cr.title AS title,
            sr.local_agency AS lender_agency,
            pr.patron_hostlms_code AS borrower_system,
            sr.local_hold_count AS hold_count,
            pr.renewal_status,
            sr.date_updated AS hold_count_read_at
        FROM patron_request pr
        JOIN supplier_request sr ON sr.patron_request_id = pr.id AND sr.is_active = true
        LEFT JOIN cluster_record cr ON cr.id = pr.bib_cluster_id
        WHERE pr.status_code = 'LOANED'
          AND sr.local_hold_count > 0
          AND (:agencyCodes IS NULL OR sr.local_agency = ANY(string_to_array(:agencyCodes, ',')))
        ORDER BY sr.local_hold_count DESC, pr.id
    """, countQuery = """
        SELECT count(*)
        FROM patron_request pr
        JOIN supplier_request sr ON sr.patron_request_id = pr.id AND sr.is_active = true
        WHERE pr.status_code = 'LOANED'
          AND sr.local_hold_count > 0
          AND (:agencyCodes IS NULL OR sr.local_agency = ANY(string_to_array(:agencyCodes, ',')))
    """, nativeQuery = true)
	Publisher<Page<LentWithHoldsRow>> findLentWithHoldsWaiting(@Nullable String agencyCodes, Pageable pageable);

	// What the patron currently has OUT through DCB. Same ownership predicate as
	// findSummariesForPatron above, narrowed to LOANED, and selecting the borrowing
	// system and virtual item as well - DCB records that a request reached LOANED but
	// never records a due date, so the caller has to go and ask that system.
	//
	// LIMIT rather than a Pageable, and that IS the bound: each row this returns becomes
	// one live read against a member LMS. A patron with an implausible number of loans
	// gets the most recent :max of them rather than turning one page view into an
	// unbounded fan-out at somebody else's library.
	@Query(value = """
        SELECT DISTINCT
            pr.id,
            cr.title as title,
            pr.bib_cluster_id,
            pr.pickup_location_code,
            (SELECT l.name FROM location l WHERE l.code = pr.pickup_location_code LIMIT 1) as pickup_location_name,
            pr.local_item_id,
            pr.local_request_id,
            pr.local_holding_id,
            pr.local_bib_id,
            pr.patron_hostlms_code,
            pr.local_renewal_count,
            CAST(pr.renewal_status AS VARCHAR) as renewal_status,
            pr.date_updated
        FROM patron_request pr
        JOIN patron_identity pi ON pr.patron_id = pi.patron_id
        JOIN host_lms h ON pi.host_lms_id = h.id
        LEFT JOIN cluster_record cr ON pr.bib_cluster_id = cr.id
        WHERE h.code = :patronSystem
          AND pi.local_id = :patronId
          AND pi.home_identity = true
          AND pr.status_code = 'LOANED'
        ORDER BY pr.date_updated DESC
        LIMIT :max
    """, nativeQuery = true)
	Flux<PatronLoanProjection> findLoansForPatron(String patronSystem, String patronId, int max);

	@Query(
		value = """
			SELECT cr.id AS cluster_id, cr.title, COUNT(pr.id) AS request_count
			FROM patron_request pr
			JOIN cluster_record cr ON pr.bib_cluster_id = cr.id
			WHERE (:startDate IS NULL OR pr.date_created >= :startDate)
			AND (:endDate IS NULL OR pr.date_created <= :endDate)
			AND (:libraryCode IS NULL OR (pr.patron_hostlms_code = ANY(string_to_array(:libraryCode, ',')) AND (:agencyCodes IS NULL OR EXISTS (SELECT 1 FROM patron_identity scope_pi JOIN agency scope_a ON scope_a.id = scope_pi.resolved_agency_id WHERE scope_pi.id = pr.requesting_identity_id AND scope_a.code = ANY(string_to_array(:agencyCodes, ','))))))
			AND cr.is_deleted IS NULL
			GROUP BY cr.id, cr.title
			ORDER BY request_count DESC, cr.id
		""",
		countQuery = """
			SELECT count(*) FROM (
			    SELECT 1
			    FROM patron_request pr
			    JOIN cluster_record cr ON pr.bib_cluster_id = cr.id
			    WHERE (:startDate IS NULL OR pr.date_created >= :startDate)
			    AND (:endDate IS NULL OR pr.date_created <= :endDate)
			    AND (:libraryCode IS NULL OR (pr.patron_hostlms_code = ANY(string_to_array(:libraryCode, ',')) AND (:agencyCodes IS NULL OR EXISTS (SELECT 1 FROM patron_identity scope_pi JOIN agency scope_a ON scope_a.id = scope_pi.resolved_agency_id WHERE scope_pi.id = pr.requesting_identity_id AND scope_a.code = ANY(string_to_array(:agencyCodes, ','))))))
			    AND cr.is_deleted IS NULL
			    GROUP BY cr.id, cr.title
			) AS count_query
		""",
		nativeQuery = true
	)
	Publisher<Page<RequestedTitleStat>> findMostRequestedTitles(@Nullable Instant startDate, @Nullable Instant endDate, @Nullable String libraryCode,
		@Nullable String agencyCodes, Pageable pageable);

	@Query(
		value = """
			SELECT 
			    pi.local_barcode AS patron_barcode, 
			    pr.patron_hostlms_code AS library_code, 
			    COUNT(pr.id) AS active_request_count
			FROM patron_request pr
			JOIN patron_identity pi ON pr.patron_id = pi.patron_id
			WHERE pi.home_identity = TRUE
			AND pr.status_code IN (:activeStates)
			AND (:libraryCode IS NULL OR (pr.patron_hostlms_code = ANY(string_to_array(:libraryCode, ',')) AND (:agencyCodes IS NULL OR EXISTS (SELECT 1 FROM patron_identity scope_pi JOIN agency scope_a ON scope_a.id = scope_pi.resolved_agency_id WHERE scope_pi.id = pr.requesting_identity_id AND scope_a.code = ANY(string_to_array(:agencyCodes, ','))))))
			GROUP BY pi.local_barcode, pr.patron_hostlms_code
		""",
		countQuery = """
			SELECT count(*) FROM (
			    SELECT 1
			    FROM patron_request pr
			    JOIN patron_identity pi ON pr.patron_id = pi.patron_id
			    WHERE pi.home_identity = TRUE
					AND pr.status_code IN (:activeStates)
					AND (:libraryCode IS NULL OR (pr.patron_hostlms_code = ANY(string_to_array(:libraryCode, ',')) AND (:agencyCodes IS NULL OR EXISTS (SELECT 1 FROM patron_identity scope_pi JOIN agency scope_a ON scope_a.id = scope_pi.resolved_agency_id WHERE scope_pi.id = pr.requesting_identity_id AND scope_a.code = ANY(string_to_array(:agencyCodes, ','))))))
			    GROUP BY pi.local_barcode, pr.patron_hostlms_code
			) AS count_query
		""",
		nativeQuery = true
	)
	Publisher<Page<TopRequestorStat>> findTopRequestors(@Nullable String libraryCode,
		@Nullable String agencyCodes, Collection<String> activeStates, Pageable pageable);

	default Publisher<Page<TopRequestorStat>> findTopRequestors(@Nullable String libraryCode,
		@Nullable String agencyCodes, Pageable pageable) {

		return findTopRequestors(libraryCode, agencyCodes, Status.ACTIVE_STATE_CODES, pageable);
	}


	// Percentile turnaround (seconds) from creation to first reaching :targetStatus.
	// p50/p95, NOT AVG: turnaround is heavily skewed and one stuck request poisons the mean.
	// COALESCE so an empty window yields (0,0) rather than a single (null,null) row.
	// :libraryCodes is comma-separated, or NULL for the whole consortium.
	@Query(
		value = """
			SELECT
				COALESCE(PERCENTILE_CONT(0.5) WITHIN GROUP (ORDER BY EXTRACT(EPOCH FROM (pra.reached_at - pr.date_created))), 0) AS p50_seconds,
				COALESCE(PERCENTILE_CONT(0.95) WITHIN GROUP (ORDER BY EXTRACT(EPOCH FROM (pra.reached_at - pr.date_created))), 0) AS p95_seconds
			FROM patron_request pr
			JOIN (
				SELECT patron_request_id, MIN(audit_date) AS reached_at
				FROM patron_request_audit
				WHERE to_status = :targetStatus
				GROUP BY patron_request_id
			) pra ON pra.patron_request_id = pr.id
			WHERE pr.status_code != 'ERROR'
			AND active_workflow != 'RET-LOCAL'
			AND (:libraryCodes IS NULL OR (pr.patron_hostlms_code = ANY(string_to_array(:libraryCodes, ',')) AND (:agencyCodes IS NULL OR EXISTS (SELECT 1 FROM patron_identity scope_pi JOIN agency scope_a ON scope_a.id = scope_pi.resolved_agency_id WHERE scope_pi.id = pr.requesting_identity_id AND scope_a.code = ANY(string_to_array(:agencyCodes, ','))))))
			AND (:startDate IS NULL OR pr.date_created >= :startDate)
			AND (:endDate IS NULL OR pr.date_created <= :endDate)
		""",
		nativeQuery = true
	)
	Publisher<TurnaroundStat> findTurnaroundToStatus(
		@Nullable String libraryCodes,
		@Nullable String agencyCodes,
		String targetStatus,
		@Nullable Instant startDate,
		@Nullable Instant endDate
	);

	// Flow time-series: status changes INTO each status per bucket; obeys the window contract
	// on TimeBucket. A message-only audit stamps the current status as both from and to, so
	// only rows where they differ count. Nothing changes a request INTO SUBMITTED_TO_DCB, so
	// that series counts requests by date_created and its audit rows are excluded.
	//
	// Bounds are LocalDateTime, NOT Instant: audit_date and date_created are both timestamp
	// WITHOUT time zone holding UTC, so binding UTC local date times keeps date_trunc and
	// generate_series in their frame. :bucket is enum-owned, never caller text. The bucket comes
	// back AT TIME ZONE 'UTC' for the same reason in reverse: an Instant read from a timestamp
	// WITHOUT time zone otherwise takes the JVM's zone and shifts every bucket off a UTC host.
	@Query(
		value = """
			WITH bucketed AS (
				SELECT date_trunc(:bucket, pra.audit_date) AS bucket,
				       pra.to_status AS series,
				       COUNT(*) AS count
				FROM patron_request_audit pra
				JOIN patron_request pr ON pr.id = pra.patron_request_id
				WHERE pra.to_status IS NOT NULL
				  AND pra.to_status <> 'SUBMITTED_TO_DCB'
				  AND pra.from_status IS DISTINCT FROM pra.to_status
				  AND (:libraryCode IS NULL OR (pr.patron_hostlms_code = ANY(string_to_array(:libraryCode, ',')) AND (:agencyCodes IS NULL OR EXISTS (SELECT 1 FROM patron_identity scope_pi JOIN agency scope_a ON scope_a.id = scope_pi.resolved_agency_id WHERE scope_pi.id = pr.requesting_identity_id AND scope_a.code = ANY(string_to_array(:agencyCodes, ','))))))
				  AND pra.audit_date >= :seriesStart
				  AND pra.audit_date < :seriesEnd
				GROUP BY 1, 2
				UNION ALL
				SELECT date_trunc(:bucket, pr.date_created) AS bucket,
				       'SUBMITTED_TO_DCB' AS series,
				       COUNT(*) AS count
				FROM patron_request pr
				WHERE (:libraryCode IS NULL OR (pr.patron_hostlms_code = ANY(string_to_array(:libraryCode, ',')) AND (:agencyCodes IS NULL OR EXISTS (SELECT 1 FROM patron_identity scope_pi JOIN agency scope_a ON scope_a.id = scope_pi.resolved_agency_id WHERE scope_pi.id = pr.requesting_identity_id AND scope_a.code = ANY(string_to_array(:agencyCodes, ','))))))
				  AND pr.date_created >= :seriesStart
				  AND pr.date_created < :seriesEnd
				GROUP BY 1
			),
			grid AS (
				SELECT g.bucket
				FROM generate_series(
					date_trunc(:bucket, :seriesStart),
					date_trunc(:bucket, :seriesEnd - interval '1 microsecond'),
					CAST('1 ' || :bucket AS interval)) AS g(bucket)
				LIMIT :maxBuckets
			)
			SELECT grid.bucket AT TIME ZONE 'UTC' AS bucket,
			       present.series AS series,
			       COALESCE(bucketed.count, 0) AS count
			FROM grid
			CROSS JOIN (SELECT DISTINCT series FROM bucketed) present
			LEFT JOIN bucketed
			       ON bucketed.bucket = grid.bucket AND bucketed.series = present.series
			ORDER BY 1, 2
		""",
		nativeQuery = true
	)
	Flux<TimeSeriesPoint> findStatusFlowTimeSeries(
		String bucket,
		@Nullable String libraryCode,
		@Nullable String agencyCodes,
		LocalDateTime seriesStart,
		LocalDateTime seriesEnd,
		int maxBuckets
	);

	// === Percentile trends. Semantics and edge effects: docs/insights.md 3.9 ===================
	//
	// All three: bounds are LocalDateTime because audit_date is timestamp WITHOUT time zone,
	// as the flow series above explains; each buckets on when the duration ENDED, so a closed
	// bucket never changes; an empty bucket is OMITTED, because it has no median and a zero
	// would read as instant; capped by :maxBuckets, which the caller sets to MAX_BUCKETS + 1.

	// Creation to first reaching :targetStatus. MIN(audit_date) per request, so a status
	// re-entered during tracking counts once - the rule findSupplierResponseSla already applies
	// and the reason the headline turnaround query now applies it too.
	//
	// SCALE: the CTE is bounded by the WINDOW, not by all history, so its cost follows the
	// requests in the window rather than the corpus. The NOT EXISTS pays for that: MIN over a
	// bounded set is the earliest arrival IN the window, which for a status re-entered during
	// tracking is not the first, so a request that already reached it before the window is
	// excluded. One index probe per candidate on pra_to_status_idx.
	@Query(
		value = """
			WITH reached AS (
				SELECT pra.patron_request_id, MIN(pra.audit_date) AS reached_at
				FROM patron_request_audit pra
				WHERE pra.to_status = :targetStatus
				  AND pra.audit_date >= :seriesStart
				  AND pra.audit_date < :seriesEnd
				GROUP BY pra.patron_request_id
			)
			SELECT date_trunc(:bucket, reached.reached_at) AT TIME ZONE 'UTC' AS bucket,
			       PERCENTILE_CONT(0.5) WITHIN GROUP (
			           ORDER BY EXTRACT(EPOCH FROM (reached.reached_at - pr.date_created))) AS p50_seconds,
			       PERCENTILE_CONT(0.95) WITHIN GROUP (
			           ORDER BY EXTRACT(EPOCH FROM (reached.reached_at - pr.date_created))) AS p95_seconds,
			       COUNT(*) AS sample_count
			FROM patron_request pr
			JOIN reached ON reached.patron_request_id = pr.id
			WHERE pr.status_code != 'ERROR'
			  AND pr.active_workflow != 'RET-LOCAL'
			  AND (:libraryCode IS NULL OR (pr.patron_hostlms_code = ANY(string_to_array(:libraryCode, ',')) AND (:agencyCodes IS NULL OR EXISTS (SELECT 1 FROM patron_identity scope_pi JOIN agency scope_a ON scope_a.id = scope_pi.resolved_agency_id WHERE scope_pi.id = pr.requesting_identity_id AND scope_a.code = ANY(string_to_array(:agencyCodes, ','))))))
			  AND NOT EXISTS (
				SELECT 1 FROM patron_request_audit earlier
				WHERE earlier.patron_request_id = reached.patron_request_id
				  AND earlier.to_status = :targetStatus
				  AND earlier.audit_date < :seriesStart
			  )
			GROUP BY 1
			ORDER BY 1
			LIMIT :maxBuckets
		""",
		nativeQuery = true
	)
	Flux<TrendPoint> findTurnaroundTrend(
		String bucket,
		String targetStatus,
		@Nullable String libraryCode,
		@Nullable String agencyCodes,
		LocalDateTime seriesStart,
		LocalDateTime seriesEnd,
		int maxBuckets
	);

	// Placed at the supplier to confirmed by it - NOT creation to confirmed, which would fold
	// DCB's own resolution time into the supplier's score. Same pair as findSupplierResponseSla,
	// so the trend and the per-supplier panel cannot disagree.
	//
	// SCALE: the confirmations are bounded by the window and drive the query; the matching
	// "placed" is a correlated MIN per candidate rather than an aggregate over all history, so
	// neither side scans the corpus. Both probe pra_to_status_idx.
	@Query(
		value = """
			SELECT date_trunc(:bucket, conf.first_date) AT TIME ZONE 'UTC' AS bucket,
			       PERCENTILE_CONT(0.5) WITHIN GROUP (
			           ORDER BY EXTRACT(EPOCH FROM (conf.first_date - placed.first_date))) AS p50_seconds,
			       PERCENTILE_CONT(0.95) WITHIN GROUP (
			           ORDER BY EXTRACT(EPOCH FROM (conf.first_date - placed.first_date))) AS p95_seconds,
			       COUNT(*) AS sample_count
			FROM patron_request pr
			JOIN (
				SELECT patron_request_id, MIN(audit_date) AS first_date
				FROM patron_request_audit
				WHERE to_status = 'CONFIRMED'
				  AND audit_date >= :seriesStart
				  AND audit_date < :seriesEnd
				GROUP BY patron_request_id
			) conf ON conf.patron_request_id = pr.id
			JOIN LATERAL (
				SELECT MIN(audit_date) AS first_date
				FROM patron_request_audit
				WHERE patron_request_id = pr.id
				  AND to_status = 'REQUEST_PLACED_AT_SUPPLYING_AGENCY'
			) placed ON TRUE
			WHERE pr.local_item_hostlms_code IS NOT NULL
			  AND conf.first_date >= placed.first_date
			  AND (:libraryCode IS NULL OR (pr.local_item_hostlms_code = ANY(string_to_array(:libraryCode, ',')) AND (:agencyCodes IS NULL OR pr.local_item_agency_code = ANY(string_to_array(:agencyCodes, ',')))))
			  AND NOT EXISTS (
				SELECT 1 FROM patron_request_audit earlier
				WHERE earlier.patron_request_id = pr.id
				  AND earlier.to_status = 'CONFIRMED'
				  AND earlier.audit_date < :seriesStart
			  )
			GROUP BY 1
			ORDER BY 1
			LIMIT :maxBuckets
		""",
		nativeQuery = true
	)
	Flux<TrendPoint> findSupplierResponseTrend(
		String bucket,
		@Nullable String libraryCode,
		@Nullable String agencyCodes,
		LocalDateTime seriesStart,
		LocalDateTime seriesEnd,
		int maxBuckets
	);

	// Dwell in ONE status, bucketed on the transition out of it. PICKUP_TRANSIT and
	// RETURN_TRANSIT are the two transit legs; every other status is a bottleneck view.
	// Only real changes are read, as findTimeInStatus reads them, so a message-only row
	// does not split a stay in two.
	//
	// The window filter is inside the CTE, exactly as findTimeInStatus applies it, so a dwell
	// whose entry falls before the window start is excluded from both. The two must agree:
	// the panel and its trend sit on the same screen.
	@Query(
		value = """
			WITH dwell AS (
				SELECT
					pra.from_status AS status,
					pra.audit_date AS left_at,
					pr.patron_hostlms_code AS library_code,
					EXTRACT(EPOCH FROM (pra.audit_date - LAG(pra.audit_date)
						OVER (PARTITION BY pra.patron_request_id ORDER BY pra.audit_date))) AS dwell_seconds
				FROM patron_request_audit pra
				JOIN patron_request pr ON pr.id = pra.patron_request_id
				WHERE pra.from_status IS DISTINCT FROM pra.to_status
				  AND pra.audit_date >= :seriesStart
				  AND pra.audit_date < :seriesEnd

				  AND (:agencyCodes IS NULL OR EXISTS (SELECT 1 FROM patron_identity scope_pi JOIN agency scope_a ON scope_a.id = scope_pi.resolved_agency_id WHERE scope_pi.id = pr.requesting_identity_id AND scope_a.code = ANY(string_to_array(:agencyCodes, ','))))
			)
			SELECT date_trunc(:bucket, left_at) AT TIME ZONE 'UTC' AS bucket,
			       PERCENTILE_CONT(0.5) WITHIN GROUP (ORDER BY dwell_seconds) AS p50_seconds,
			       PERCENTILE_CONT(0.95) WITHIN GROUP (ORDER BY dwell_seconds) AS p95_seconds,
			       COUNT(*) AS sample_count
			FROM dwell
			WHERE status = :status
			  AND dwell_seconds IS NOT NULL
			  AND (:libraryCode IS NULL OR library_code = ANY(string_to_array(:libraryCode, ',')))
			GROUP BY 1
			ORDER BY 1
			LIMIT :maxBuckets
		""",
		nativeQuery = true
	)
	Flux<TrendPoint> findStatusDwellTrend(
		String bucket,
		String status,
		@Nullable String libraryCode,
		@Nullable String agencyCodes,
		LocalDateTime seriesStart,
		LocalDateTime seriesEnd,
		int maxBuckets
	);

	// Failure taxonomy: WHY requests failed, not just how many. Derived reason bucket.
	@Query(
		value = """
			SELECT
				CASE
					WHEN pr.previous_status_code = 'NO_ITEMS_SELECTABLE_AT_ANY_AGENCY' THEN 'NO_ITEMS_SELECTABLE'
					WHEN pr.status_code = 'CANCELLED' THEN 'CANCELLED'
					WHEN pr.status_code = 'ERROR' THEN COALESCE('ERROR_AT_' || pr.previous_status_code, 'ERROR')
					ELSE 'OTHER'
				END AS reason,
				COUNT(*) AS count
			FROM patron_request pr
			WHERE (pr.status_code IN ('ERROR', 'CANCELLED')
			       OR pr.previous_status_code = 'NO_ITEMS_SELECTABLE_AT_ANY_AGENCY')
			  AND (:libraryCode IS NULL OR (pr.patron_hostlms_code = ANY(string_to_array(:libraryCode, ',')) AND (:agencyCodes IS NULL OR EXISTS (SELECT 1 FROM patron_identity scope_pi JOIN agency scope_a ON scope_a.id = scope_pi.resolved_agency_id WHERE scope_pi.id = pr.requesting_identity_id AND scope_a.code = ANY(string_to_array(:agencyCodes, ','))))))
			  AND (:startDate IS NULL OR pr.date_created >= :startDate)
			  AND (:endDate IS NULL OR pr.date_created <= :endDate)
			GROUP BY reason
			ORDER BY count DESC
		""",
		nativeQuery = true
	)
	Flux<FailureReasonStat> findFailureTaxonomy(
		@Nullable String libraryCode,
		@Nullable String agencyCodes,
		@Nullable Instant startDate,
		@Nullable Instant endDate
	);

	// At most :maxRows requests in Error, newest first, in the same scope as the failure taxonomy above
	@Query(
		value = """
			SELECT pr.id, pr.error_message, pr.patron_hostlms_code AS borrower_system,
				pr.local_item_hostlms_code AS lender_system
			FROM patron_request pr
			WHERE pr.status_code = 'ERROR'
			  AND (:libraryCode IS NULL OR (pr.patron_hostlms_code = ANY(string_to_array(:libraryCode, ',')) AND (:agencyCodes IS NULL OR EXISTS (SELECT 1 FROM patron_identity scope_pi JOIN agency scope_a ON scope_a.id = scope_pi.resolved_agency_id WHERE scope_pi.id = pr.requesting_identity_id AND scope_a.code = ANY(string_to_array(:agencyCodes, ','))))))
			  AND (:startDate IS NULL OR pr.date_created >= :startDate)
			  AND (:endDate IS NULL OR pr.date_created <= :endDate)
			ORDER BY pr.date_created DESC
			LIMIT :maxRows
		""",
		nativeQuery = true
	)
	Flux<FailedRequestRow> findFailedRequests(
		@Nullable String libraryCode,
		@Nullable String agencyCodes,
		@Nullable Instant startDate,
		@Nullable Instant endDate,
		int maxRows
	);

	// Per-supplier reliability: fulfilled vs failed for each supplying library.
	@Query(
		value = """
			SELECT
				pr.local_item_hostlms_code AS supplier_code,
				COALESCE(SUM(CASE WHEN pr.status_code IN ('LOANED', 'COMPLETED', 'FINALISED')
				              AND (pr.previous_status_code != 'NO_ITEMS_SELECTABLE_AT_ANY_AGENCY' OR pr.previous_status_code IS NULL)
				             THEN 1 ELSE 0 END), 0) AS fulfilled_count,
				COALESCE(SUM(CASE WHEN pr.status_code IN ('ERROR', 'CANCELLED')
				              OR pr.previous_status_code = 'NO_ITEMS_SELECTABLE_AT_ANY_AGENCY'
				             THEN 1 ELSE 0 END), 0) AS failed_count
			FROM patron_request pr
			WHERE pr.local_item_hostlms_code IS NOT NULL
			  AND (pr.status_code IN ('LOANED', 'COMPLETED', 'FINALISED', 'ERROR', 'CANCELLED')
			       OR pr.previous_status_code = 'NO_ITEMS_SELECTABLE_AT_ANY_AGENCY')
			  AND (:libraryCode IS NULL OR (pr.local_item_hostlms_code = ANY(string_to_array(:libraryCode, ',')) AND (:agencyCodes IS NULL OR pr.local_item_agency_code = ANY(string_to_array(:agencyCodes, ',')))))
			  AND (:startDate IS NULL OR pr.date_created >= :startDate)
			  AND (:endDate IS NULL OR pr.date_created <= :endDate)
			GROUP BY pr.local_item_hostlms_code
			ORDER BY fulfilled_count DESC
			LIMIT 50
		""",
		nativeQuery = true
	)
	Flux<SupplierReliabilityStat> findSupplierReliability(
		@Nullable String libraryCode,
		@Nullable String agencyCodes,
		@Nullable Instant startDate,
		@Nullable Instant endDate
	);

	// Reciprocity / net flow: borrowed vs supplied volume per library across the network.
	@Query(
		value = """
			SELECT
				lib AS library_code,
				SUM(borrowed) AS borrowed_count,
				SUM(supplied) AS supplied_count
			FROM (
				SELECT patron_hostlms_code AS lib, COUNT(*) AS borrowed, 0 AS supplied
				FROM patron_request
				WHERE patron_hostlms_code IS NOT NULL AND status_code != 'ERROR' AND (:agencyCodes IS NULL OR EXISTS (SELECT 1 FROM patron_identity scope_pi JOIN agency scope_a ON scope_a.id = scope_pi.resolved_agency_id WHERE scope_pi.id = requesting_identity_id AND scope_a.code = ANY(string_to_array(:agencyCodes, ','))))
				  AND (:startDate IS NULL OR date_created >= :startDate)
				  AND (:endDate IS NULL OR date_created <= :endDate)
				GROUP BY patron_hostlms_code
				UNION ALL
				SELECT local_item_hostlms_code AS lib, 0 AS borrowed, COUNT(*) AS supplied
				FROM patron_request
				WHERE local_item_hostlms_code IS NOT NULL AND status_code != 'ERROR' AND (:agencyCodes IS NULL OR local_item_agency_code = ANY(string_to_array(:agencyCodes, ',')))
				  AND (:startDate IS NULL OR date_created >= :startDate)
				  AND (:endDate IS NULL OR date_created <= :endDate)
				GROUP BY local_item_hostlms_code
			) t
			WHERE (:libraryCode IS NULL OR lib = ANY(string_to_array(:libraryCode, ',')))
			GROUP BY lib
			ORDER BY (SUM(supplied) - SUM(borrowed)) DESC
		""",
		nativeQuery = true
	)
	Flux<NetFlowStat> findNetFlow(
		@Nullable String libraryCode,
		@Nullable String agencyCodes,
		@Nullable Instant startDate,
		@Nullable Instant endDate
	);

	// Time-in-status / bottleneck: median dwell (seconds) in each status. Dwell in a
	// from_status = this change's time minus the previous change's time (when the request
	// entered that status), via LAG over the per-request real changes. A message-only row
	// carries the current status as both from and to and would split one stay in two.
	@Query(
		value = """
			WITH dwell AS (
				SELECT
					pra.from_status AS status,
					EXTRACT(EPOCH FROM (pra.audit_date - LAG(pra.audit_date)
						OVER (PARTITION BY pra.patron_request_id ORDER BY pra.audit_date))) AS dwell_seconds
				FROM patron_request_audit pra
				JOIN patron_request pr ON pr.id = pra.patron_request_id
				WHERE pra.from_status IS DISTINCT FROM pra.to_status
				  AND (:libraryCode IS NULL OR (pr.patron_hostlms_code = ANY(string_to_array(:libraryCode, ',')) AND (:agencyCodes IS NULL OR EXISTS (SELECT 1 FROM patron_identity scope_pi JOIN agency scope_a ON scope_a.id = scope_pi.resolved_agency_id WHERE scope_pi.id = pr.requesting_identity_id AND scope_a.code = ANY(string_to_array(:agencyCodes, ','))))))
				  AND (:startDate IS NULL OR pra.audit_date >= :startDate)
				  AND (:endDate IS NULL OR pra.audit_date <= :endDate)
			)
			SELECT
				status,
				PERCENTILE_CONT(0.5) WITHIN GROUP (ORDER BY dwell_seconds) AS median_dwell_seconds,
				COUNT(*) AS sample_count
			FROM dwell
			WHERE dwell_seconds IS NOT NULL AND status IS NOT NULL
			GROUP BY status
			ORDER BY median_dwell_seconds DESC
		""",
		nativeQuery = true
	)
	Flux<StatusDwellStat> findTimeInStatus(
		@Nullable String libraryCode,
		@Nullable String agencyCodes,
		@Nullable Instant startDate,
		@Nullable Instant endDate
	);

	// Supplier-response SLA: median seconds from "request placed at supplying agency"
	// to "confirmed", per supplier. Uses the EARLIEST audit per status per request so
	// tracking-repeat audits do not double-count.
	@Query(
		value = """
			SELECT
				pr.local_item_hostlms_code AS supplier_code,
				PERCENTILE_CONT(0.5) WITHIN GROUP (ORDER BY EXTRACT(EPOCH FROM (conf.first_date - placed.first_date))) AS median_response_seconds,
				COUNT(*) AS sample_count
			FROM patron_request pr
			JOIN (
				SELECT patron_request_id, MIN(audit_date) AS first_date
				FROM patron_request_audit
				WHERE to_status = 'REQUEST_PLACED_AT_SUPPLYING_AGENCY'
				GROUP BY patron_request_id
			) placed ON placed.patron_request_id = pr.id
			JOIN (
				SELECT patron_request_id, MIN(audit_date) AS first_date
				FROM patron_request_audit
				WHERE to_status = 'CONFIRMED'
				GROUP BY patron_request_id
			) conf ON conf.patron_request_id = pr.id
			WHERE pr.local_item_hostlms_code IS NOT NULL
			  AND conf.first_date >= placed.first_date
			  AND (:libraryCode IS NULL OR (pr.local_item_hostlms_code = ANY(string_to_array(:libraryCode, ',')) AND (:agencyCodes IS NULL OR pr.local_item_agency_code = ANY(string_to_array(:agencyCodes, ',')))))
			  AND (:startDate IS NULL OR pr.date_created >= :startDate)
			  AND (:endDate IS NULL OR pr.date_created <= :endDate)
			GROUP BY pr.local_item_hostlms_code
			ORDER BY median_response_seconds DESC
			LIMIT 50
		""",
		nativeQuery = true
	)
	Flux<SupplierResponseStat> findSupplierResponseSla(
		@Nullable String libraryCode,
		@Nullable String agencyCodes,
		@Nullable Instant startDate,
		@Nullable Instant endDate
	);

	// Demand heatmap: request counts bucketed by day-of-week x hour-of-day of creation.
	// DOW/hour are evaluated in the database session timezone.
	@Query(
		value = """
			SELECT
				EXTRACT(DOW FROM pr.date_created)::int AS day_of_week,
				EXTRACT(HOUR FROM pr.date_created)::int AS hour_of_day,
				COUNT(*) AS request_count
			FROM patron_request pr
			WHERE pr.status_code != 'ERROR'
			  AND (:libraryCode IS NULL OR (pr.patron_hostlms_code = ANY(string_to_array(:libraryCode, ',')) AND (:agencyCodes IS NULL OR EXISTS (SELECT 1 FROM patron_identity scope_pi JOIN agency scope_a ON scope_a.id = scope_pi.resolved_agency_id WHERE scope_pi.id = pr.requesting_identity_id AND scope_a.code = ANY(string_to_array(:agencyCodes, ','))))))
			  AND (:startDate IS NULL OR pr.date_created >= :startDate)
			  AND (:endDate IS NULL OR pr.date_created <= :endDate)
			GROUP BY 1, 2
			ORDER BY 1, 2
		""",
		nativeQuery = true
	)
	Flux<DemandHeatCell> findDemandHeatmap(
		@Nullable String libraryCode,
		@Nullable String agencyCodes,
		@Nullable Instant startDate,
		@Nullable Instant endDate
	);

	// Checkout rate: how many placed requests ever reached LOANED (the shelf). Uses the
	// audit trail so requests that have since been returned still count as "reached".
	@Query(
		value = """
			SELECT
				COUNT(*) FILTER (WHERE loaned.patron_request_id IS NOT NULL) AS reached_count,
				COUNT(*) AS total_count
			FROM patron_request pr
			LEFT JOIN (
				SELECT DISTINCT patron_request_id FROM patron_request_audit WHERE to_status = 'LOANED'
			) loaned ON loaned.patron_request_id = pr.id
			WHERE (:libraryCode IS NULL OR (pr.patron_hostlms_code = ANY(string_to_array(:libraryCode, ',')) AND (:agencyCodes IS NULL OR EXISTS (SELECT 1 FROM patron_identity scope_pi JOIN agency scope_a ON scope_a.id = scope_pi.resolved_agency_id WHERE scope_pi.id = pr.requesting_identity_id AND scope_a.code = ANY(string_to_array(:agencyCodes, ','))))))
			  AND (:startDate IS NULL OR pr.date_created >= :startDate)
			  AND (:endDate IS NULL OR pr.date_created <= :endDate)
		""",
		nativeQuery = true
	)
	Publisher<CheckoutRateStat> findCheckoutRate(
		@Nullable String libraryCode,
		@Nullable String agencyCodes,
		@Nullable Instant startDate,
		@Nullable Instant endDate
	);

	// What other libraries ask a library to supply, scoped on the supplier's Host LMS as
	// countSuppliedForLibrary is. Groups below :minimum are left out; the caller counts them as other.
	@Query(
		value = """
			SELECT cr.id AS cluster_id, cr.title, COUNT(pr.id) AS request_count
			FROM patron_request pr
			JOIN cluster_record cr ON pr.bib_cluster_id = cr.id
			WHERE (pr.local_item_hostlms_code = ANY(string_to_array(:libraryCode, ',')) AND (:agencyCodes IS NULL OR pr.local_item_agency_code = ANY(string_to_array(:agencyCodes, ','))))
			  AND (:startDate IS NULL OR pr.date_created >= :startDate)
			  AND (:endDate IS NULL OR pr.date_created <= :endDate)
			  AND cr.is_deleted IS NULL
			GROUP BY cr.id, cr.title
			HAVING COUNT(pr.id) >= :minimum
			ORDER BY request_count DESC, cr.id
			LIMIT :maximum
		""",
		nativeQuery = true
	)
	Flux<LentTitleStat> findMostLentTitles(String libraryCode,
		@Nullable String agencyCodes, @Nullable Instant startDate,
		@Nullable Instant endDate, int minimum, int maximum);

	@Query(
		value = """
			SELECT COALESCE(br.canonical_metadata->>'derivedType', 'Unknown') AS format,
				COUNT(pr.id) AS request_count
			FROM patron_request pr
			JOIN cluster_record cr ON pr.bib_cluster_id = cr.id
			LEFT JOIN bib_record br ON cr.selected_bib = br.id
			WHERE (pr.local_item_hostlms_code = ANY(string_to_array(:libraryCode, ',')) AND (:agencyCodes IS NULL OR pr.local_item_agency_code = ANY(string_to_array(:agencyCodes, ','))))
			  AND (:startDate IS NULL OR pr.date_created >= :startDate)
			  AND (:endDate IS NULL OR pr.date_created <= :endDate)
			GROUP BY COALESCE(br.canonical_metadata->>'derivedType', 'Unknown')
			HAVING COUNT(pr.id) >= :minimum
			ORDER BY request_count DESC
		""",
		nativeQuery = true
	)
	Flux<LendingFormatStat> findLendingByFormat(String libraryCode,
		@Nullable String agencyCodes, @Nullable Instant startDate,
		@Nullable Instant endDate, int minimum);

	@Query(
		value = """
			SELECT COUNT(pr.id)
			FROM patron_request pr
			JOIN cluster_record cr ON pr.bib_cluster_id = cr.id
			WHERE (pr.local_item_hostlms_code = ANY(string_to_array(:libraryCode, ',')) AND (:agencyCodes IS NULL OR pr.local_item_agency_code = ANY(string_to_array(:agencyCodes, ','))))
			  AND (:startDate IS NULL OR pr.date_created >= :startDate)
			  AND (:endDate IS NULL OR pr.date_created <= :endDate)
		""",
		nativeQuery = true
	)
	@SingleResult
	Publisher<Long> countRequestsSuppliedBy(String libraryCode,
		@Nullable String agencyCodes, @Nullable Instant startDate,
		@Nullable Instant endDate);

	// Consortial collection analysis - demand by canonical format (derivedType).
	@Query(
		value = """
			SELECT
				COALESCE(br.canonical_metadata->>'derivedType', 'Unknown') AS format,
				COUNT(pr.id) AS request_count
			FROM patron_request pr
			JOIN cluster_record cr ON pr.bib_cluster_id = cr.id
			LEFT JOIN bib_record br ON cr.selected_bib = br.id
			WHERE pr.status_code != 'ERROR'
			  AND (:libraryCode IS NULL OR (pr.patron_hostlms_code = ANY(string_to_array(:libraryCode, ',')) AND (:agencyCodes IS NULL OR EXISTS (SELECT 1 FROM patron_identity scope_pi JOIN agency scope_a ON scope_a.id = scope_pi.resolved_agency_id WHERE scope_pi.id = pr.requesting_identity_id AND scope_a.code = ANY(string_to_array(:agencyCodes, ','))))))
			  AND (:startDate IS NULL OR pr.date_created >= :startDate)
			  AND (:endDate IS NULL OR pr.date_created <= :endDate)
			GROUP BY COALESCE(br.canonical_metadata->>'derivedType', 'Unknown')
			ORDER BY request_count DESC
		""",
		nativeQuery = true
	)
	Flux<FormatDemandStat> findDemandByFormat(
		@Nullable String libraryCode,
		@Nullable String agencyCodes,
		@Nullable Instant startDate,
		@Nullable Instant endDate
	);

	// Headline collection figures: distinct titles (clusters) requested vs total volume.
	@Query(
		value = """
			SELECT
				COUNT(DISTINCT pr.bib_cluster_id) AS unique_titles_requested,
				COUNT(pr.id) AS total_requests
			FROM patron_request pr
			WHERE pr.status_code != 'ERROR'
			  AND pr.bib_cluster_id IS NOT NULL
			  AND (:libraryCode IS NULL OR (pr.patron_hostlms_code = ANY(string_to_array(:libraryCode, ',')) AND (:agencyCodes IS NULL OR EXISTS (SELECT 1 FROM patron_identity scope_pi JOIN agency scope_a ON scope_a.id = scope_pi.resolved_agency_id WHERE scope_pi.id = pr.requesting_identity_id AND scope_a.code = ANY(string_to_array(:agencyCodes, ','))))))
			  AND (:startDate IS NULL OR pr.date_created >= :startDate)
			  AND (:endDate IS NULL OR pr.date_created <= :endDate)
		""",
		nativeQuery = true
	)
	Publisher<CollectionSummaryStat> findCollectionSummary(
		@Nullable String libraryCode,
		@Nullable String agencyCodes,
		@Nullable Instant startDate,
		@Nullable Instant endDate
	);

	// Per-library volume, split by whether a van moved.
	//
	// is_expedited_checkout has been on this table since V8_23_0_002 and is nullable with a
	// FALSE default, so the two counts are written to sum to total_requests rather than left
	// to a caller that would have to guess what a null means.
	//
	// SCOPED, unlike peer benchmarking beside it. That endpoint is cross-tenant by design
	// because ranking against the network cannot be done from one row; this one answers "what
	// did MY library do", so it takes the same libraryCode filter every other Insights query
	// does and a library-level caller sees only their own.
	@Query(
		value = """
			SELECT
				pr.patron_hostlms_code AS library_code,
				-- Correlated on the grouping column, so it runs once per library rather than
				-- once per request. string_agg because a shared Host LMS genuinely serves
				-- several libraries, and naming the alphabetically-first would be a quiet lie.
				(SELECT string_agg(DISTINCT l.full_name, ', ')
				   FROM library l
				   JOIN agency a ON a.code = l.agency_code
				   JOIN host_lms h ON h.id = a.host_lms_id
				  WHERE h.code = pr.patron_hostlms_code) AS library_name,
				COUNT(*) AS total_requests,
				COUNT(*) FILTER (WHERE pr.is_expedited_checkout IS TRUE) AS walk_up_requests,
				COUNT(*) FILTER (WHERE pr.is_expedited_checkout IS NOT TRUE) AS shipped_requests
			FROM patron_request pr
			WHERE pr.patron_hostlms_code IS NOT NULL
			  AND (:libraryCode IS NULL OR (pr.patron_hostlms_code = ANY(string_to_array(:libraryCode, ',')) AND (:agencyCodes IS NULL OR EXISTS (SELECT 1 FROM patron_identity scope_pi JOIN agency scope_a ON scope_a.id = scope_pi.resolved_agency_id WHERE scope_pi.id = pr.requesting_identity_id AND scope_a.code = ANY(string_to_array(:agencyCodes, ','))))))
			  AND (:startDate IS NULL OR pr.date_created >= :startDate)
			  AND (:endDate IS NULL OR pr.date_created <= :endDate)
			GROUP BY pr.patron_hostlms_code
			ORDER BY total_requests DESC
			-- Bounded by the member-library scale constant. A consortium has hundreds of
			-- libraries and this is one row each, but the bound is stated rather than assumed
			-- so a misconfigured Host LMS vocabulary cannot return an unbounded grid.
			LIMIT 500
		""",
		nativeQuery = true
	)
	Flux<LibraryBreakdownStat> findLibraryBreakdown(
		@Nullable String libraryCode,
		@Nullable String agencyCodes,
		@Nullable Instant startDate,
		@Nullable Instant endDate
	);

	// Peer benchmarking: each library's own borrower-side figures. The UI compares a
	// library against the consortium median computed from the full set of rows.
	@Query(
		value = """
			SELECT
				pr.patron_hostlms_code AS library_code,
				-- The name a librarian recognises. Correlated on the grouping column, so
				-- it runs once per library rather than once per request, over three small
				-- configuration tables. string_agg rather than picking one, because a
				-- shared Host LMS genuinely serves several libraries and naming only the
				-- alphabetically-first would be a quiet lie.
				(SELECT string_agg(DISTINCT l.full_name, ', ')
				   FROM library l
				   JOIN agency a ON a.code = l.agency_code
				   JOIN host_lms h ON h.id = a.host_lms_id
				  WHERE h.code = pr.patron_hostlms_code) AS library_name,
				COUNT(*) AS total_requests,
				COUNT(*) FILTER (WHERE loaned.patron_request_id IS NOT NULL) AS checkout_count,
				COUNT(*) FILTER (WHERE pr.status_code IN ('LOANED', 'COMPLETED', 'FINALISED')
					AND (pr.previous_status_code != 'NO_ITEMS_SELECTABLE_AT_ANY_AGENCY' OR pr.previous_status_code IS NULL)) AS success_count,
				COUNT(*) FILTER (WHERE pr.status_code IN ('ERROR', 'CANCELLED')
					OR pr.previous_status_code = 'NO_ITEMS_SELECTABLE_AT_ANY_AGENCY') AS failed_count
			FROM patron_request pr
			LEFT JOIN (
				SELECT DISTINCT patron_request_id FROM patron_request_audit WHERE to_status = 'LOANED'
			) loaned ON loaned.patron_request_id = pr.id
			WHERE pr.patron_hostlms_code IS NOT NULL
			  AND (:startDate IS NULL OR pr.date_created >= :startDate)
			  AND (:endDate IS NULL OR pr.date_created <= :endDate)
			GROUP BY pr.patron_hostlms_code
			ORDER BY total_requests DESC
		""",
		nativeQuery = true
	)
	Flux<PeerBenchmarkStat> findPeerBenchmarks(
		@Nullable Instant startDate,
		@Nullable Instant endDate
	);

	// Collection analysis - demand by language. language is a JSON array (a record can be
	// multilingual), so each language is unnested; a bilingual title counts in both.
	@Query(
		value = """
			SELECT lang AS category, COUNT(pr.id) AS request_count
			FROM patron_request pr
			JOIN cluster_record cr ON pr.bib_cluster_id = cr.id
			LEFT JOIN bib_record br ON cr.selected_bib = br.id
			CROSS JOIN LATERAL jsonb_array_elements_text(
				COALESCE(br.canonical_metadata->'language', '[]'::jsonb)) AS lang
			WHERE pr.status_code != 'ERROR'
			  AND (:libraryCode IS NULL OR (pr.patron_hostlms_code = ANY(string_to_array(:libraryCode, ',')) AND (:agencyCodes IS NULL OR EXISTS (SELECT 1 FROM patron_identity scope_pi JOIN agency scope_a ON scope_a.id = scope_pi.resolved_agency_id WHERE scope_pi.id = pr.requesting_identity_id AND scope_a.code = ANY(string_to_array(:agencyCodes, ','))))))
			  AND (:startDate IS NULL OR pr.date_created >= :startDate)
			  AND (:endDate IS NULL OR pr.date_created <= :endDate)
			GROUP BY lang
			ORDER BY request_count DESC
			LIMIT 30
		""",
		nativeQuery = true
	)
	Flux<DimensionDemandStat> findDemandByLanguage(
		@Nullable String libraryCode,
		@Nullable String agencyCodes,
		@Nullable Instant startDate,
		@Nullable Instant endDate
	);

	// Collection analysis - demand by subject (subjects is a JSON array of strings).
	@Query(
		value = """
			SELECT subj AS category, COUNT(pr.id) AS request_count
			FROM patron_request pr
			JOIN cluster_record cr ON pr.bib_cluster_id = cr.id
			LEFT JOIN bib_record br ON cr.selected_bib = br.id
			CROSS JOIN LATERAL jsonb_array_elements_text(
				COALESCE(br.canonical_metadata->'subjects', '[]'::jsonb)) AS subj
			WHERE pr.status_code != 'ERROR'
			  AND (:libraryCode IS NULL OR (pr.patron_hostlms_code = ANY(string_to_array(:libraryCode, ',')) AND (:agencyCodes IS NULL OR EXISTS (SELECT 1 FROM patron_identity scope_pi JOIN agency scope_a ON scope_a.id = scope_pi.resolved_agency_id WHERE scope_pi.id = pr.requesting_identity_id AND scope_a.code = ANY(string_to_array(:agencyCodes, ','))))))
			  AND (:startDate IS NULL OR pr.date_created >= :startDate)
			  AND (:endDate IS NULL OR pr.date_created <= :endDate)
			GROUP BY subj
			ORDER BY request_count DESC
			LIMIT 30
		""",
		nativeQuery = true
	)
	Flux<DimensionDemandStat> findDemandBySubject(
		@Nullable String libraryCode,
		@Nullable String agencyCodes,
		@Nullable Instant startDate,
		@Nullable Instant endDate
	);

	// Collection analysis - demand by publication decade (year parsed from the free-text
	// dateOfPublication, bucketed to the decade).
	@Query(
		value = """
			SELECT (FLOOR(yr / 10) * 10)::int || 's' AS category, COUNT(*) AS request_count
			FROM (
				SELECT NULLIF(substring(br.canonical_metadata->>'dateOfPublication' FROM '[0-9]{4}'), '')::int AS yr
				FROM patron_request pr
				JOIN cluster_record cr ON pr.bib_cluster_id = cr.id
				LEFT JOIN bib_record br ON cr.selected_bib = br.id
				WHERE pr.status_code != 'ERROR'
				  AND (:libraryCode IS NULL OR (pr.patron_hostlms_code = ANY(string_to_array(:libraryCode, ',')) AND (:agencyCodes IS NULL OR EXISTS (SELECT 1 FROM patron_identity scope_pi JOIN agency scope_a ON scope_a.id = scope_pi.resolved_agency_id WHERE scope_pi.id = pr.requesting_identity_id AND scope_a.code = ANY(string_to_array(:agencyCodes, ','))))))
				  AND (:startDate IS NULL OR pr.date_created >= :startDate)
				  AND (:endDate IS NULL OR pr.date_created <= :endDate)
			) t
			WHERE yr IS NOT NULL AND yr BETWEEN 1000 AND 2100
			GROUP BY FLOOR(yr / 10) * 10
			ORDER BY FLOOR(yr / 10) * 10
		""",
		nativeQuery = true
	)
	Flux<DimensionDemandStat> findDemandByPublicationDecade(
		@Nullable String libraryCode,
		@Nullable String agencyCodes,
		@Nullable Instant startDate,
		@Nullable Instant endDate
	);

	// Scope-aware lend/borrow totals in one pass: borrowed = requests where the scope is
	// the patron side, supplied = requests where the scope is the item side. Powers the
	// combined dashboard's totals without returning per-library net-flow rows.
	@Query(
		value = """
			SELECT
				COUNT(*) FILTER (WHERE :libraryCode IS NULL
					OR (patron_hostlms_code = ANY(string_to_array(:libraryCode, ',')) AND (:agencyCodes IS NULL OR EXISTS (SELECT 1 FROM patron_identity scope_pi JOIN agency scope_a ON scope_a.id = scope_pi.resolved_agency_id WHERE scope_pi.id = requesting_identity_id AND scope_a.code = ANY(string_to_array(:agencyCodes, ',')))))) AS borrowed_count,
				COUNT(*) FILTER (WHERE :libraryCode IS NULL
					OR (local_item_hostlms_code = ANY(string_to_array(:libraryCode, ',')) AND (:agencyCodes IS NULL OR local_item_agency_code = ANY(string_to_array(:agencyCodes, ','))))) AS supplied_count
			FROM patron_request
			WHERE status_code != 'ERROR'
			  AND (:startDate IS NULL OR date_created >= :startDate)
			  AND (:endDate IS NULL OR date_created <= :endDate)
		""",
		nativeQuery = true
	)
	Publisher<CollectionBalanceStat> findLendBorrowTotals(
		@Nullable String libraryCode,
		@Nullable String agencyCodes,
		@Nullable Instant startDate,
		@Nullable Instant endDate
	);

	// Trading partners. Three queries: who we borrow from, who borrows from us, and both
	// together ranked on the total. Semantics and the gaps that remain: docs/insights.md 3.2a.
	//
	// All three share the same rules, and the two directional ones must stay mirror images:
	//
	//   - RET-LOCAL is excluded, because a local fulfilment is not a partnership, and so is
	//     ERROR, because a failed request is not traffic;
	//   - :libraryCode is a comma-separated SET, matched with = ANY(string_to_array(...)) like
	//     every other scoped query. Scalar equality here silently returned nothing for a
	//     caller who administers several libraries, while turnaround in the same response
	//     worked - an empty panel that looked like no activity;
	//   - a partner is by definition NOT one of the caller's own codes. Without that, traffic
	//     wholly inside a multi-library caller's own group is counted once under each end;
	//   - partner_name is resolved here, not joined in the client: the figures group by Host
	//     LMS and only the service knows which libraries sit on one. string_agg rather than
	//     picking the first, since a shared Host LMS genuinely serves several. Correlated on
	//     the grouping column, so it runs once per partner over three small config tables.

	// A NULL :libraryCode means the whole consortium, and the own-code exclusion lapses with
	// it - there is no "we" to exclude. Micronaut Data throws IllegalArgumentException on a
	// null bound to a parameter that is not @Nullable, so dropping either guard turns
	// /insights/dashboard-metrics into a 500 for any caller who selects no library.

	@Query(
		value = """
			SELECT pr.local_item_hostlms_code as partner_code,
			       (SELECT string_agg(DISTINCT l.full_name, ', ')
			          FROM library l
			          JOIN agency a ON a.code = l.agency_code
			          JOIN host_lms h ON h.id = a.host_lms_id
			         WHERE h.code = pr.local_item_hostlms_code) AS partner_name,
			       COUNT(pr.id) as request_count
			FROM patron_request pr
			WHERE (:libraryCode IS NULL OR (pr.patron_hostlms_code = ANY(string_to_array(:libraryCode, ',')) AND (:agencyCodes IS NULL OR EXISTS (SELECT 1 FROM patron_identity scope_pi JOIN agency scope_a ON scope_a.id = scope_pi.resolved_agency_id WHERE scope_pi.id = pr.requesting_identity_id AND scope_a.code = ANY(string_to_array(:agencyCodes, ','))))))
			  AND pr.local_item_hostlms_code IS NOT NULL
			  AND (:libraryCode IS NULL OR pr.local_item_hostlms_code <> ALL(string_to_array(:libraryCode, ',')))
			  AND pr.status_code != 'ERROR'
			  AND pr.active_workflow != 'RET-LOCAL'
			  AND (:startDate IS NULL OR pr.date_created >= :startDate)
			  AND (:endDate IS NULL OR pr.date_created <= :endDate)
			GROUP BY pr.local_item_hostlms_code
			ORDER BY request_count DESC
			LIMIT 10
		""",
		nativeQuery = true
	)
	Flux<PartnerStat> findTopSuppliersForLibrary(
		@Nullable String libraryCode,
		@Nullable String agencyCodes,
		@Nullable Instant startDate,
		@Nullable Instant endDate
	);

	@Query(
		value = """
			SELECT pr.patron_hostlms_code as partner_code,
			       (SELECT string_agg(DISTINCT l.full_name, ', ')
			          FROM library l
			          JOIN agency a ON a.code = l.agency_code
			          JOIN host_lms h ON h.id = a.host_lms_id
			         WHERE h.code = pr.patron_hostlms_code) AS partner_name,
			       COUNT(pr.id) as request_count
			FROM patron_request pr
			WHERE (:libraryCode IS NULL OR (pr.local_item_hostlms_code = ANY(string_to_array(:libraryCode, ',')) AND (:agencyCodes IS NULL OR pr.local_item_agency_code = ANY(string_to_array(:agencyCodes, ',')))))
			  AND pr.patron_hostlms_code IS NOT NULL
			  AND (:libraryCode IS NULL OR pr.patron_hostlms_code <> ALL(string_to_array(:libraryCode, ',')))
			  AND pr.status_code != 'ERROR'
			  AND pr.active_workflow != 'RET-LOCAL'
			  AND (:startDate IS NULL OR pr.date_created >= :startDate)
			  AND (:endDate IS NULL OR pr.date_created <= :endDate)
			GROUP BY pr.patron_hostlms_code
			ORDER BY request_count DESC
			LIMIT 10
		""",
		nativeQuery = true
	)
	Flux<PartnerStat> findTopBorrowersFromLibrary(
		@Nullable String libraryCode,
		@Nullable String agencyCodes,
		@Nullable Instant startDate,
		@Nullable Instant endDate
	);

	// Both directions in one ranking, which neither list above can be derived into: a partner
	// sixth in each can out-total one ranked third in one, and appears in neither. The
	// breakdown travels with the total because a partner we borrow from constantly and never
	// supply is a different relationship from an even one, and the total alone cannot say.
	//
	// UNION ALL, not two aggregates joined: the borrow and supply arms are disjoint by
	// construction (a request has one borrower and one supplier), so there is nothing to
	// deduplicate and a FULL OUTER JOIN would only add a way to lose a partner present on one
	// side. Each arm is served by its own composite index - pr_stats_borrower_idx and
	// pr_stats_supplier_idx.
	// Paged rather than a fixed top N. Neither ORDER BY nor LIMIT appears here: Micronaut Data
	// appends both from the Pageable, and a literal one would collide with what it appends.
	// InsightsController supplies total_count DESC when the caller names no sort, so the
	// default is still "top partners" rather than whatever order the aggregate happens to emit.
	@Query(
		value = """
			WITH traffic AS (
			    SELECT pr.local_item_hostlms_code AS partner_code, 1 AS borrowed, 0 AS supplied
			    FROM patron_request pr
			    WHERE (pr.patron_hostlms_code = ANY(string_to_array(:libraryCode, ',')) AND (:agencyCodes IS NULL OR EXISTS (SELECT 1 FROM patron_identity scope_pi JOIN agency scope_a ON scope_a.id = scope_pi.resolved_agency_id WHERE scope_pi.id = pr.requesting_identity_id AND scope_a.code = ANY(string_to_array(:agencyCodes, ',')))))
			      AND pr.local_item_hostlms_code IS NOT NULL
			      AND pr.local_item_hostlms_code <> ALL(string_to_array(:libraryCode, ','))
			      AND pr.status_code != 'ERROR'
			      AND pr.active_workflow != 'RET-LOCAL'
			      AND (:startDate IS NULL OR pr.date_created >= :startDate)
			      AND (:endDate IS NULL OR pr.date_created <= :endDate)
			    UNION ALL
			    SELECT pr.patron_hostlms_code AS partner_code, 0 AS borrowed, 1 AS supplied
			    FROM patron_request pr
			    WHERE (pr.local_item_hostlms_code = ANY(string_to_array(:libraryCode, ',')) AND (:agencyCodes IS NULL OR pr.local_item_agency_code = ANY(string_to_array(:agencyCodes, ','))))
			      AND pr.patron_hostlms_code IS NOT NULL
			      AND pr.patron_hostlms_code <> ALL(string_to_array(:libraryCode, ','))
			      AND pr.status_code != 'ERROR'
			      AND pr.active_workflow != 'RET-LOCAL'
			      AND (:startDate IS NULL OR pr.date_created >= :startDate)
			      AND (:endDate IS NULL OR pr.date_created <= :endDate)
			)
			SELECT t.partner_code,
			       (SELECT string_agg(DISTINCT l.full_name, ', ')
			          FROM library l
			          JOIN agency a ON a.code = l.agency_code
			          JOIN host_lms h ON h.id = a.host_lms_id
			         WHERE h.code = t.partner_code) AS partner_name,
			       SUM(t.borrowed) AS borrowed_from_count,
			       SUM(t.supplied) AS supplied_to_count,
			       COUNT(*) AS total_count
			FROM traffic t
			GROUP BY t.partner_code
		""",
		countQuery = """
			SELECT count(*) FROM (
			    SELECT t.partner_code
			    FROM (
			        SELECT pr.local_item_hostlms_code AS partner_code
			        FROM patron_request pr
			        WHERE (pr.patron_hostlms_code = ANY(string_to_array(:libraryCode, ',')) AND (:agencyCodes IS NULL OR EXISTS (SELECT 1 FROM patron_identity scope_pi JOIN agency scope_a ON scope_a.id = scope_pi.resolved_agency_id WHERE scope_pi.id = pr.requesting_identity_id AND scope_a.code = ANY(string_to_array(:agencyCodes, ',')))))
			          AND pr.local_item_hostlms_code IS NOT NULL
			          AND pr.local_item_hostlms_code <> ALL(string_to_array(:libraryCode, ','))
			          AND pr.status_code != 'ERROR'
			          AND pr.active_workflow != 'RET-LOCAL'
			          AND (:startDate IS NULL OR pr.date_created >= :startDate)
			          AND (:endDate IS NULL OR pr.date_created <= :endDate)
			        UNION ALL
			        SELECT pr.patron_hostlms_code AS partner_code
			        FROM patron_request pr
			        WHERE (pr.local_item_hostlms_code = ANY(string_to_array(:libraryCode, ',')) AND (:agencyCodes IS NULL OR pr.local_item_agency_code = ANY(string_to_array(:agencyCodes, ','))))
			          AND pr.patron_hostlms_code IS NOT NULL
			          AND pr.patron_hostlms_code <> ALL(string_to_array(:libraryCode, ','))
			          AND pr.status_code != 'ERROR'
			          AND pr.active_workflow != 'RET-LOCAL'
			          AND (:startDate IS NULL OR pr.date_created >= :startDate)
			          AND (:endDate IS NULL OR pr.date_created <= :endDate)
			    ) t
			    GROUP BY t.partner_code
			) AS count_query
		""",
		nativeQuery = true
	)
	Publisher<Page<TradingPartnerStat>> findTopTradingPartners(
		String libraryCode,
		@Nullable String agencyCodes,
		@Nullable Instant startDate,
		@Nullable Instant endDate,
		Pageable pageable
	);

	// "Unmet local demand": clusters the caller's own patrons requested, but to which none of
	// the caller's libraries contributes a bib record. For a group that is "nobody here holds
	// it", which is the acquisition question a group chair is asking - docs/insights.md 3.8.
	// TopClusterStat only carries (clusterId, title, requestCount), so we select nothing more -
	// the previous author/ISBN projection was computed per row and silently discarded.
	@Query(
		value = """
            SELECT
                cr.id AS cluster_id,
                cr.title AS title,
                COUNT(pr.id) AS request_count
            FROM patron_request pr
            JOIN cluster_record cr ON pr.bib_cluster_id = cr.id
            WHERE (pr.patron_hostlms_code = ANY(string_to_array(:libraryCode, ',')) AND (:agencyCodes IS NULL OR EXISTS (SELECT 1 FROM patron_identity scope_pi JOIN agency scope_a ON scope_a.id = scope_pi.resolved_agency_id WHERE scope_pi.id = pr.requesting_identity_id AND scope_a.code = ANY(string_to_array(:agencyCodes, ',')))))
              AND pr.status_code != 'ERROR'
              AND (:startDate IS NULL OR pr.date_created >= :startDate)
              AND (:endDate IS NULL OR pr.date_created <= :endDate)
              AND NOT EXISTS (
                  SELECT 1
                  FROM bib_record my_br
                  JOIN host_lms hl ON my_br.source_system_id = hl.id
                  WHERE my_br.contributes_to = cr.id
                    AND hl.code = ANY(string_to_array(:libraryCode, ','))
              )
            GROUP BY cr.id
            ORDER BY request_count DESC
            LIMIT 50
        """,
		nativeQuery = true
	)
	Flux<TopClusterStat> findUnmetLocalDemandForLibrary(
		String libraryCode,
		@Nullable String agencyCodes,
		@Nullable Instant startDate,
		@Nullable Instant endDate
	);

	// The host_lms join is on pr.local_item_hostlms_code, NOT on :libraryCode: for a set it
	// must be the SUPPLYING member's own bib record. Joining on the set instead pairs every
	// request with every member's bib record for that cluster and multiplies supply_count.
	@Query(
		value = """
            SELECT 
                cr.id AS cluster_id, 
                cr.title AS title, 
                CAST(br.canonical_metadata->>'author' AS VARCHAR) AS author,
                (SELECT bi.value FROM bib_identifier bi WHERE bi.owner_id = br.id AND bi.namespace = 'ISBN' LIMIT 1) AS isbn,
                br.source_record_id AS local_bib_id,
                COUNT(pr.id) AS supply_count
            FROM patron_request pr
            JOIN cluster_record cr ON pr.bib_cluster_id = cr.id
            JOIN host_lms hl ON hl.code = pr.local_item_hostlms_code
            JOIN bib_record br ON br.contributes_to = cr.id AND br.source_system_id = hl.id
            WHERE (pr.local_item_hostlms_code = ANY(string_to_array(:libraryCode, ',')) AND (:agencyCodes IS NULL OR pr.local_item_agency_code = ANY(string_to_array(:agencyCodes, ','))))
              AND pr.status_code != 'ERROR'
              AND (:startDate IS NULL OR pr.date_created >= :startDate)
              AND (:endDate IS NULL OR pr.date_created <= :endDate)
            GROUP BY cr.id, br.id
            ORDER BY supply_count DESC
            LIMIT 50
        """,
		nativeQuery = true
	)
	Flux<ConsortialLifelineStat> findConsortialLifelineForLibrary(String libraryCode,
		@Nullable String agencyCodes,
		@Nullable Instant startDate, @Nullable Instant endDate);

	@Query(
		value = """
            SELECT 
                pi.canonical_ptype AS patron_group, 
                COUNT(pr.id) AS request_count
            FROM patron_request pr
            JOIN patron_identity pi ON pr.requesting_identity_id = pi.id
            WHERE pr.status_code != 'ERROR'
              AND pi.canonical_ptype IS NOT NULL
              AND (:libraryCode IS NULL OR (pr.patron_hostlms_code = ANY(string_to_array(:libraryCode, ',')) AND (:agencyCodes IS NULL OR EXISTS (SELECT 1 FROM patron_identity scope_pi JOIN agency scope_a ON scope_a.id = scope_pi.resolved_agency_id WHERE scope_pi.id = pr.requesting_identity_id AND scope_a.code = ANY(string_to_array(:agencyCodes, ','))))))
              AND (:startDate IS NULL OR pr.date_created >= :startDate)
              AND (:endDate IS NULL OR pr.date_created <= :endDate)
            GROUP BY pi.canonical_ptype
            ORDER BY request_count DESC
        """,
		nativeQuery = true
	)
	Flux<PatronGroupDemandStat> findDemandByPatronGroup(
		@Nullable String libraryCode,
		@Nullable String agencyCodes,
		@Nullable Instant startDate,
		@Nullable Instant endDate
	);

	@Query(
		value = """
            SELECT
                pr.pickup_location_code AS pickup_location_code,
                l.name AS pickup_location_name,
                COUNT(pr.id) AS request_count
            FROM patron_request pr
            LEFT JOIN location l ON pr.pickup_location_code = l.code
            WHERE pr.status_code != 'ERROR'
              AND pr.pickup_location_code IS NOT NULL
              AND (:libraryCode IS NULL OR (pr.patron_hostlms_code = ANY(string_to_array(:libraryCode, ',')) AND (:agencyCodes IS NULL OR EXISTS (SELECT 1 FROM patron_identity scope_pi JOIN agency scope_a ON scope_a.id = scope_pi.resolved_agency_id WHERE scope_pi.id = pr.requesting_identity_id AND scope_a.code = ANY(string_to_array(:agencyCodes, ','))))))
              AND (:startDate IS NULL OR pr.date_created >= :startDate)
              AND (:endDate IS NULL OR pr.date_created <= :endDate)
            GROUP BY pr.pickup_location_code, l.name
            ORDER BY request_count DESC
            LIMIT 20
        """,
		nativeQuery = true
	)
	Flux<PickupLocationDemandStat> findDemandByPickupLocation(
		@Nullable String libraryCode,
		@Nullable String agencyCodes,
		@Nullable Instant startDate,
		@Nullable Instant endDate
	);

	@Query(
		value = """
            SELECT COUNT(pr.id)
            FROM patron_request pr
            WHERE pr.status_code != 'ERROR'
              AND pr.pickup_location_code = :pickupLocationCode
              AND (:libraryCode IS NULL OR (pr.patron_hostlms_code = ANY(string_to_array(:libraryCode, ',')) AND (:agencyCodes IS NULL OR EXISTS (SELECT 1 FROM patron_identity scope_pi JOIN agency scope_a ON scope_a.id = scope_pi.resolved_agency_id WHERE scope_pi.id = pr.requesting_identity_id AND scope_a.code = ANY(string_to_array(:agencyCodes, ','))))))
              AND (:startDate IS NULL OR pr.date_created >= :startDate)
              AND (:endDate IS NULL OR pr.date_created <= :endDate)
        """,
		nativeQuery = true
	)
	Publisher<Long> countDemandForPickupLocation(
		@Nullable String libraryCode,
		@Nullable String agencyCodes,
		String pickupLocationCode,
		@Nullable Instant startDate,
		@Nullable Instant endDate
	);

	@Query(
		value = """
            SELECT 
                cr.id AS cluster_id, 
                cr.title AS title, 
                CAST(br.canonical_metadata->>'author' AS VARCHAR) AS author,
                br.source_record_id AS local_bib_id,
                br.date_created AS date_added,
                COUNT(pr.id) AS supply_count
            FROM bib_record br
            JOIN host_lms hl ON br.source_system_id = hl.id
            JOIN cluster_record cr ON br.contributes_to = cr.id
            JOIN patron_request pr ON pr.bib_cluster_id = cr.id AND pr.local_item_hostlms_code = hl.code
            WHERE hl.code = ANY(string_to_array(:libraryCode, ','))
              AND br.date_created >= :acquiredSince
              AND pr.status_code != 'ERROR'
              AND (:startDate IS NULL OR pr.date_created >= :startDate)
              AND (:endDate IS NULL OR pr.date_created <= :endDate)
            GROUP BY cr.id, br.id
            ORDER BY supply_count DESC
            LIMIT 50
        """,
		nativeQuery = true
	)
	Flux<NewAcquisitionPerformanceStat> findNewAcquisitionsPerformance(
		String libraryCode,
		Instant acquiredSince,
		@Nullable Instant startDate,
		@Nullable Instant endDate
	);


	@Query(
		value = """
            SELECT COUNT(id)
            FROM patron_request
            WHERE (patron_hostlms_code = ANY(string_to_array(:libraryCode, ',')) AND (:agencyCodes IS NULL OR EXISTS (SELECT 1 FROM patron_identity scope_pi JOIN agency scope_a ON scope_a.id = scope_pi.resolved_agency_id WHERE scope_pi.id = requesting_identity_id AND scope_a.code = ANY(string_to_array(:agencyCodes, ',')))))
              AND status_code != 'ERROR'
              AND (:startDate IS NULL OR date_created >= :startDate)
              AND (:endDate IS NULL OR date_created <= :endDate)
        """,
		nativeQuery = true
	)
	Publisher<Long> countBorrowedForLibrary(String libraryCode,
		@Nullable String agencyCodes, @Nullable Instant startDate, @Nullable Instant endDate);

	@Query(
		value = """
            SELECT COUNT(id)
            FROM patron_request
            WHERE (local_item_hostlms_code = ANY(string_to_array(:libraryCode, ',')) AND (:agencyCodes IS NULL OR local_item_agency_code = ANY(string_to_array(:agencyCodes, ','))))
              AND status_code != 'ERROR'
              AND (:startDate IS NULL OR date_created >= :startDate)
              AND (:endDate IS NULL OR date_created <= :endDate)
        """,
		nativeQuery = true
	)
	Publisher<Long> countSuppliedForLibrary(String libraryCode,
		@Nullable String agencyCodes, @Nullable Instant startDate, @Nullable Instant endDate);

	@Query(
		value = """
            SELECT 
                cr.id AS cluster_id, 
                COALESCE(cr.title, CAST(br.canonical_metadata->>'title' AS VARCHAR), 'Unknown Title') AS title,
                CAST(br.canonical_metadata->>'author' AS VARCHAR) AS author,
                COUNT(pr.id) AS request_count
            FROM patron_request pr
            JOIN cluster_record cr ON pr.bib_cluster_id = cr.id
            LEFT JOIN bib_record br ON cr.selected_bib = br.id
            WHERE pr.previous_status_code = 'NO_ITEMS_SELECTABLE_AT_ANY_AGENCY'
              AND (pr.is_manually_selected_item IS NULL OR pr.is_manually_selected_item = false)
              AND (:libraryCode IS NULL OR (pr.patron_hostlms_code = ANY(string_to_array(:libraryCode, ',')) AND (:agencyCodes IS NULL OR EXISTS (SELECT 1 FROM patron_identity scope_pi JOIN agency scope_a ON scope_a.id = scope_pi.resolved_agency_id WHERE scope_pi.id = pr.requesting_identity_id AND scope_a.code = ANY(string_to_array(:agencyCodes, ','))))))
              AND (:startDate IS NULL OR pr.date_created >= :startDate)
              AND (:endDate IS NULL OR pr.date_created <= :endDate)
            GROUP BY cr.id, br.id
            ORDER BY request_count DESC
            LIMIT 50
        """,
		nativeQuery = true
	)
	Flux<UnfillableDemandStat> findUnfillableDemand(
		@Nullable String libraryCode,
		@Nullable String agencyCodes,
		@Nullable Instant startDate,
		@Nullable Instant endDate
	);

	@Query(
		value = """
            SELECT COUNT(id)
            FROM patron_request
            WHERE resolution_count > 1
              AND error_message IS NULL
              AND status_code IN ('LOANED', 'FINALISED')
              AND (:libraryCode IS NULL OR (patron_hostlms_code = ANY(string_to_array(:libraryCode, ',')) AND (:agencyCodes IS NULL OR EXISTS (SELECT 1 FROM patron_identity scope_pi JOIN agency scope_a ON scope_a.id = scope_pi.resolved_agency_id WHERE scope_pi.id = requesting_identity_id AND scope_a.code = ANY(string_to_array(:agencyCodes, ','))))))
              AND (:startDate IS NULL OR date_created >= :startDate)
              AND (:endDate IS NULL OR date_created <= :endDate)
        """,
		nativeQuery = true
	)
	Publisher<Long> countSavedByReresolution(
		@Nullable String libraryCode,
		@Nullable String agencyCodes,
		@Nullable Instant startDate,
		@Nullable Instant endDate
	);
	@Query(
		value = """
            SELECT 
                COALESCE(SUM(CASE WHEN pr.status_code IN ('LOANED', 'COMPLETED', 'FINALISED') 
                              AND (pr.previous_status_code != 'NO_ITEMS_SELECTABLE_AT_ANY_AGENCY' OR pr.previous_status_code IS NULL) 
                             THEN 1 ELSE 0 END), 0) AS successful_count,
                COALESCE(SUM(CASE WHEN pr.status_code IN ('ERROR', 'CANCELLED') 
                              OR pr.previous_status_code = 'NO_ITEMS_SELECTABLE_AT_ANY_AGENCY' 
                             THEN 1 ELSE 0 END), 0) AS failed_count
            FROM patron_request pr
            WHERE (pr.status_code IN ('LOANED', 'COMPLETED', 'FINALISED', 'ERROR', 'CANCELLED') 
                   OR pr.previous_status_code = 'NO_ITEMS_SELECTABLE_AT_ANY_AGENCY')
              AND (:libraryCode IS NULL OR (pr.patron_hostlms_code = ANY(string_to_array(:libraryCode, ',')) AND (:agencyCodes IS NULL OR EXISTS (SELECT 1 FROM patron_identity scope_pi JOIN agency scope_a ON scope_a.id = scope_pi.resolved_agency_id WHERE scope_pi.id = pr.requesting_identity_id AND scope_a.code = ANY(string_to_array(:agencyCodes, ','))))))
              AND (:startDate IS NULL OR pr.date_created >= :startDate)
              AND (:endDate IS NULL OR pr.date_created <= :endDate)
        """,
		nativeQuery = true
	)
	Publisher<FulfillmentStat> getBorrowerFulfillmentStats(
		@Nullable String libraryCode,
		@Nullable String agencyCodes,
		@Nullable Instant startDate,
		@Nullable Instant endDate
	);

	@Query(
		value = """
            SELECT 
                COALESCE(SUM(CASE WHEN pr.status_code IN ('LOANED', 'COMPLETED', 'FINALISED') 
                              AND (pr.previous_status_code != 'NO_ITEMS_SELECTABLE_AT_ANY_AGENCY' OR pr.previous_status_code IS NULL) 
                             THEN 1 ELSE 0 END), 0) AS successful_count,
                COALESCE(SUM(CASE WHEN pr.status_code IN ('ERROR', 'CANCELLED') 
                              OR pr.previous_status_code = 'NO_ITEMS_SELECTABLE_AT_ANY_AGENCY' 
                             THEN 1 ELSE 0 END), 0) AS failed_count
            FROM patron_request pr
            WHERE (pr.status_code IN ('LOANED', 'COMPLETED', 'FINALISED', 'ERROR', 'CANCELLED') 
                   OR pr.previous_status_code = 'NO_ITEMS_SELECTABLE_AT_ANY_AGENCY')
              AND (:libraryCode IS NULL OR (pr.local_item_hostlms_code = ANY(string_to_array(:libraryCode, ',')) AND (:agencyCodes IS NULL OR pr.local_item_agency_code = ANY(string_to_array(:agencyCodes, ',')))))
              AND (:startDate IS NULL OR pr.date_created >= :startDate)
              AND (:endDate IS NULL OR pr.date_created <= :endDate)
        """,
		nativeQuery = true
	)
	Publisher<FulfillmentStat> getSupplierFulfillmentStats(
		@Nullable String libraryCode,
		@Nullable String agencyCodes,
		@Nullable Instant startDate,
		@Nullable Instant endDate
	);

	// "Nobody outside the caller's own libraries holds this." Expressed as NOT EXISTS over the
	// set rather than COUNT(DISTINCT source_system_id) = 1, which only says the right thing when
	// the set has one member. The host_lms join is on the supplying code, as in the lifeline
	// query above and for the same reason.
	@Query(
		value = """
            SELECT 
                cr.id AS cluster_id, 
                cr.title AS title, 
                CAST(br.canonical_metadata->>'author' AS VARCHAR) AS author,
                br.source_record_id AS local_bib_id,
                COUNT(pr.id) AS supply_count
            FROM patron_request pr
            JOIN cluster_record cr ON pr.bib_cluster_id = cr.id
            JOIN host_lms hl ON hl.code = pr.local_item_hostlms_code
            JOIN bib_record br ON br.contributes_to = cr.id AND br.source_system_id = hl.id
            WHERE (pr.local_item_hostlms_code = ANY(string_to_array(:libraryCode, ',')) AND (:agencyCodes IS NULL OR pr.local_item_agency_code = ANY(string_to_array(:agencyCodes, ','))))
              AND pr.status_code != 'ERROR'
              AND (:startDate IS NULL OR pr.date_created >= :startDate)
              AND (:endDate IS NULL OR pr.date_created <= :endDate)
              AND NOT EXISTS (
                  SELECT 1
                  FROM bib_record other_br
                  JOIN host_lms other_hl ON other_br.source_system_id = other_hl.id
                  WHERE other_br.contributes_to = cr.id
                    AND other_hl.code <> ALL(string_to_array(:libraryCode, ','))
              )
            GROUP BY cr.id, br.id
            ORDER BY supply_count DESC
            LIMIT 50
        """,
		nativeQuery = true
	)
	Flux<RareGem> findUniqueContributions(
		String libraryCode,
		@Nullable String agencyCodes,
		@Nullable Instant startDate,
		@Nullable Instant endDate
	);

	/** Clears what the patron wrote on these requests. */
	@Vetoed
	@NonNull
	@SingleResult
	Publisher<Long> clearRequesterNotes(@NonNull Collection<UUID> ids);

	/** Keeps the requests these identities made, without the link to them. */
	@Vetoed
	@NonNull
	@SingleResult
	Publisher<Long> unlinkRequestingIdentities(@NonNull Collection<UUID> identityIds);
}
