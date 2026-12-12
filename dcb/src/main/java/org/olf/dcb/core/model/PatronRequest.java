package org.olf.dcb.core.model;

import static org.olf.dcb.core.model.PatronRequest.Status.ERROR;
import static org.olf.dcb.core.model.PatronRequest.Status.NO_ITEMS_SELECTABLE_AT_ANY_AGENCY;
import static org.olf.dcb.core.model.PatronRequest.Status.REQUEST_PLACED_AT_BORROWING_AGENCY;
import static org.olf.dcb.core.model.PatronRequest.Status.REQUEST_PLACED_AT_PICKUP_AGENCY;
import static org.olf.dcb.core.model.PatronRequest.Status.REQUEST_PLACED_AT_SUPPLYING_AGENCY;
import static org.olf.dcb.core.model.PatronRequest.Status.RESOLVED;
import static org.olf.dcb.core.model.WorkflowConstants.LOCAL_WORKFLOW;
import static org.olf.dcb.core.model.WorkflowConstants.PICKUP_ANYWHERE_WORKFLOW;
import static org.olf.dcb.core.model.WorkflowConstants.STANDARD_WORKFLOW;
import static org.olf.dcb.utils.PropertyAccessUtils.getValue;

import java.time.Instant;
import java.util.EnumSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

import org.olf.dcb.core.interaction.HostLmsItem;
import org.olf.dcb.core.interaction.LocalRequest;
import org.olf.dcb.request.fulfilment.PlacePatronRequestCommand;

import com.fasterxml.jackson.annotation.JsonIgnore;
import com.fasterxml.jackson.annotation.JsonProperty;

import io.micronaut.core.annotation.Creator;
import io.micronaut.core.annotation.NonNull;
import io.micronaut.core.annotation.Nullable;
import io.micronaut.data.annotation.DateCreated;
import io.micronaut.data.annotation.DateUpdated;
import io.micronaut.data.annotation.Id;
import io.micronaut.data.annotation.MappedEntity;
import io.micronaut.data.annotation.MappedProperty;
import io.micronaut.data.annotation.Relation;
import io.micronaut.data.annotation.Transient;
import io.micronaut.data.annotation.TypeDef;
import io.micronaut.data.model.DataType;
import io.micronaut.serde.annotation.Serdeable;
import jakarta.persistence.Column;
import jakarta.persistence.OneToMany;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;
import lombok.ToString;
import lombok.experimental.Accessors;
import lombok.extern.slf4j.Slf4j;
import services.k_int.tests.ExcludeFromGeneratedCoverageReport;


@Slf4j
@Builder
@Data
@NoArgsConstructor(onConstructor_ = @Creator())
@AllArgsConstructor
@MappedEntity
@ExcludeFromGeneratedCoverageReport
@Accessors(chain = true)
@ToString(onlyExplicitlyIncluded = true)
public class PatronRequest {
	@Serdeable
	public enum Status {
		SUBMITTED_TO_DCB,
		PATRON_VERIFIED,
		RESOLVED,

		// Added in preparation for moving to next supplier - when a supplier cancels a request we
		// want to resubmit the request to the next possible supplier, creating a new supplier_request
		// or if there are no more suppliers possible, move to NO_ITEMS_SELECTABLE_AT_ANY_AGENCY
		NOT_SUPPLIED_CURRENT_SUPPLIER,
		NO_ITEMS_SELECTABLE_AT_ANY_AGENCY,
		REQUEST_PLACED_AT_SUPPLYING_AGENCY,
		// The supplying agency has confirmed the actual item which will be shipped
		CONFIRMED,
		// No further processing by DCB as this request should be handled by existing local (Same host/agency request) workflow.
		HANDED_OFF_AS_LOCAL,
		REQUEST_PLACED_AT_BORROWING_AGENCY,
		REQUEST_PLACED_AT_PICKUP_AGENCY,
		RECEIVED_AT_PICKUP,
		READY_FOR_PICKUP,
		LOANED, // Currently on loan
		PICKUP_TRANSIT, // In transit to pickup location
		RETURN_TRANSIT, // In transit back to owning location from lender
		AWAITING_RETURN_TO_SUPPLIER, // Cancelled while the item was "out" - held (records intact, still tracked) until the item is back at the supplier, then finalised
		CANCELLED,
		COMPLETED, // Everything is finished, regardless and ready to be finalised
		FINALISED, // We've cleaned up everything and this is the end of the line
		ERROR,
    ARCHIVED;
// CH: The paths are now in PatronRequestWorkflowPath.java

		/**
		 * Statuses that count as "in flight" for demand/volume statistics: a request that has
		 * entered DCB but has not yet reached a terminal (completed / failed / cancelled) or
		 * return-leg state. This is the single source of truth for the stats queries' active-request
		 * filter; it was previously duplicated as a literal {@code status_code IN (...)} list across
		 * several queries. Deliberately distinct from StatusCode.tracked (which drives polling and
		 * includes terminal states).
		 */
		public static final Set<Status> ACTIVE_STATES = EnumSet.of(
			SUBMITTED_TO_DCB,
			PATRON_VERIFIED,
			RESOLVED,
			REQUEST_PLACED_AT_SUPPLYING_AGENCY,
			REQUEST_PLACED_AT_BORROWING_AGENCY,
			REQUEST_PLACED_AT_PICKUP_AGENCY,
			CONFIRMED,
			PICKUP_TRANSIT,
			RECEIVED_AT_PICKUP,
			READY_FOR_PICKUP,
			LOANED);

		/** Enum names of {@link #ACTIVE_STATES}, for binding into native stats queries. */
		public static final Set<String> ACTIVE_STATE_CODES = ACTIVE_STATES.stream()
			.map(Enum::name)
			.collect(Collectors.toUnmodifiableSet());

		/**
		 * Statuses DCB never moves a request on from, except {@code ERROR}: a request in one of
		 * these no longer holds anything at a library. {@code CANCELLED} and {@code COMPLETED} are
		 * not here, because finalising them still cleans up at the other libraries.
		 */
		public static final Set<Status> SETTLED_STATES = EnumSet.of(
			FINALISED,
			ARCHIVED,
			NO_ITEMS_SELECTABLE_AT_ANY_AGENCY,
			HANDED_OFF_AS_LOCAL);

		/** Enum names of {@link #SETTLED_STATES}, for binding into native queries. */
		public static final Set<String> SETTLED_STATE_CODES = SETTLED_STATES.stream()
			.map(Enum::name)
			.collect(Collectors.toUnmodifiableSet());

public Status getNextExpectedStatus(String activeWorkflow) {
	return PatronRequestWorkflowPath.fromCode(activeWorkflow)
		.getNextStatus(this);
}
	}

	@Serdeable
	public enum Outcome {
		SUPPLIED,
		NOT_SUPPLIED,
		CANCELLED,
		UNKNOWN
	}

	@Serdeable
	public enum RenewalStatus {
		ALLOWED,
		DISALLOWED,
		UNKNOWN,
		UNSUPPORTED
	}

	@ToString.Include
	@NotNull
	@NonNull
	@Id
	@TypeDef(type = DataType.UUID)
	private UUID id;

	@Nullable
	@DateCreated
	private Instant dateCreated;

	@Nullable
	@DateUpdated
	private Instant dateUpdated;

	// A shortcut for the patron's home identity host lms code
	// should be aligned with PlacePatronRequestCommand.requestor.localSystemCode
	@Nullable
	@Size(max = 200)
	private String patronHostlmsCode;

	@Nullable
	@Relation(value = Relation.Kind.MANY_TO_ONE)
	private Patron patron;

	@Nullable
	@Relation(value = Relation.Kind.MANY_TO_ONE)
	private PatronIdentity requestingIdentity;

	@Nullable
	@TypeDef(type = DataType.UUID)
	@MappedProperty("bib_cluster_id")
	private UUID submittedBibClusterId;
	@Nullable
	@TypeDef(type = DataType.UUID)
	private UUID dcbBibId;
	@Nullable
	@Transient
	private UUID currentBibClusterId;

	@Transient
	@Nullable
	public UUID getBibClusterId() {
		return currentBibClusterId != null ? currentBibClusterId : submittedBibClusterId;
	}

	public PatronRequest setBibClusterId(UUID bibClusterId) {
		return setSubmittedBibClusterId(bibClusterId);
	}

	public static class PatronRequestBuilder {
		public PatronRequestBuilder bibClusterId(UUID bibClusterId) {
			return submittedBibClusterId(bibClusterId);
		}
	}

	@Nullable
	@Size(max = 32)
	private String requestedVolumeDesignation;

	// The naming authority which disambiguates the pickupLocationCode - most commonly at the moment
	// the HostLMS system ID, but feasibly ISIL identifiers or other globally scoped unique values
	@Nullable
	@Size(max = 200)
	private String pickupLocationCodeContext;

	@Nullable
	@Size(max = 200)
	private String pickupLocationContext;

	@Nullable
	@Size(max = 200)
	private String pickupLocationCode;

	// We may need to create a virtual patron at the pickup library as the item
	// passes through. Record that here.
	@Nullable
	@Size(max = 200)
	private String pickupPatronId;

	// We may need to create a item patron at the pickup library. Record that here.
	@Nullable
	@Size(max = 200)
	private String pickupItemId;

	@Nullable
	@Size(max = 32)
	private String pickupItemType;

	// track the status of an item created for the pickup hold
	@Nullable
	@Size(max = 200)
	private String pickupItemStatus;

	@Nullable
	@Size(max = 200)
	private String pickupItemBarcode;

	// The unchanged item status within the pickup system
	@Nullable
	@Size(max = 200)
	private String rawPickupItemStatus;

	// When did we last poll for pickup item status (May only be used in 3-legged)
	@Nullable
	private Instant pickupItemLastCheckTimestamp;

	// How many times have we seen this pickupItemStatus when tracking? Used for backoff polling
	@Nullable
	private Long pickupItemStatusRepeat;

	// In order to hand the temporary item over the patron at the pickup
	// library, place a hold at the pickup lib and record it here
	@Nullable
	@Size(max = 200)
	private String pickupRequestId;

	// Track the state of the pickup hold here
	@Nullable
	@Size(max = 200)
	private String pickupRequestStatus;

	// The unchanged request status within the pickup system
	@Nullable
	@Size(max = 200)
	private String rawPickupRequestStatus;

	// When did we last poll for pickup request status (May only be used in 3-legged)
	@Nullable
	private Instant pickupRequestLastCheckTimestamp;

	// How many times have we seen this pickupRequestStatus when tracking? Used for backoff polling
	@Nullable
	private Long pickupRequestStatusRepeat;

	@Nullable
	@Size(max = 200)
	private String pickupBibId;

	// Ignore at this property level. We provide explicit ignore/serializing
	// instructions at a getter and setter level to prevent any JSON binding to this
	// field but allow deserialization for output.
	@JsonIgnore
	@ToString.Include
	@Nullable
	@Column(name = "status_code") // Preserve the data mapping value from the old string type.
	private Status status;

	@Nullable
	@Column(name = "outcome_code")
	private Outcome outcome;

	// Once we create a hold in the patrons home system, track it's ID here (Only
	// unique in the context of the agencies host lms)
	@Nullable
	private String localRequestId;

	@Nullable
	private String localRequestStatus;

	@Nullable
	private String rawLocalRequestStatus;

	// When did we last poll the local request
	@Nullable
	Instant localRequestLastCheckTimestamp;

	// How many times have we seen this localRequestStatus when tracking? Used for backoff polling
	@Nullable
	private Long localRequestStatusRepeat;

	@ToString.Include
	@Nullable
	private String localItemId;

	@ToString.Include
	@Nullable
	private String localItemHostlmsCode;

	@Nullable
	private String localItemAgencyCode;

	@ToString.Include
	@Nullable
	private Boolean isManuallySelectedItem;

	@Nullable
	private String localItemStatus;

	@Nullable
	private String rawLocalItemStatus;

	// When did we last poll the local item
	@Nullable
	Instant localItemLastCheckTimestamp;

	// How many times have we seen this localRequestStatus when tracking? Used for backoff polling
	@Nullable
	private Long localItemStatusRepeat;

	@Nullable
	@Size(max = 32)
	private String localItemType;

	@Nullable
	private String localBibId;

	@Nullable
	private String description;

	@Nullable
	private String errorMessage;

	@Nullable
	private String protocol;

	@Nullable
	private String requesterNote;

	/**
	 * Set to true when a HostLMS Client has executed a local action that will prevent the patron from 
	 * renewing an item. A signal back to the owning institution that once the current loan has been completed the
	 * item should be returned.
	 */
	@Builder.Default
	@ToString.Include
	@Nullable
	private RenewalStatus renewalStatus = RenewalStatus.ALLOWED;

	@Builder.Default
	private Boolean isTooLong = Boolean.FALSE;


	@JsonProperty("status")
	public Status getStatus() {
		return this.status;
	}

	/**
	 * The one way into ERROR: an audit row into ERROR is refused for a request this has not moved,
	 * and only this class may otherwise set the status to ERROR (ErrorStatusArchitectureTests).
	 */
	public PatronRequest moveIntoError() {
		return setStatus(ERROR);
	}

	@JsonIgnore
	public PatronRequest setStatus(Status status) {

		// on a status change...
		if (this.status != status) {

			decidePreviousStatus();
			decideOutOfSequenceFlag(status);

			// keep the 'last' next expected status on error
			if (status != ERROR) {
				this.nextExpectedStatus = status.getNextExpectedStatus(this.activeWorkflow);			}
		}

		this.status = status;
		return this;
	}

	void decidePreviousStatus() {
		// set current status to previous
		if (this.status != null) {
			this.previousStatus = this.status;
		}
	}

	void decideOutOfSequenceFlag(Status status) {
		// An ERROR status will always be treated as out of sequence
		if (this.status == Status.ERROR || status == Status.ERROR) {
			this.outOfSequenceFlag = Boolean.TRUE;
		}
		// first status change will not have a next expected status
		// if not null check the state change is what we expected
		else if (this.nextExpectedStatus != null && this.nextExpectedStatus != status) {
			this.outOfSequenceFlag = Boolean.TRUE;
			boolean isPickupAnywhereDeviation =
				this.status == REQUEST_PLACED_AT_BORROWING_AGENCY &&
					status == REQUEST_PLACED_AT_PICKUP_AGENCY &&
					isUsingPickupAnywhereWorkflow();

			if (isPickupAnywhereDeviation) {
				this.outOfSequenceFlag = Boolean.FALSE;
			}
		}
		else {
			this.outOfSequenceFlag = Boolean.FALSE;
		}


	}

	/**
	 *  @see WorkflowConstants
	 */
	@Nullable
	private String activeWorkflow;

	@OneToMany(mappedBy = "patronRequest")
	private List<PatronRequestAudit> patronRequestAudits;

	@OneToMany(mappedBy = "patronRequest")
	private List<SupplierRequest> supplierRequests;

	// Is tracking this item paused
	@Nullable
	private Boolean isPaused;

	// Is this request flagged as needing administrative attention
	@Nullable
	private Boolean needsAttention;

	// Some implementations of the tracking service might scheduled polling in advance - this is the field
	// which can be used by those implementations
	@Nullable
	private Instant nextScheduledPoll;

	@Nullable
	private Integer autoPollCountForCurrentStatus;

	@Nullable
	private Integer manualPollCountForCurrentStatus;

	@Nullable
	private Integer pollCountForCurrentStatus;

	// When we go to ERROR this property allows us to know the previous state so that we can RETRY
	@JsonIgnore
	@ToString.Include
	@Nullable
	@Column(name = "previous_status_code") // Preserve the data mapping value from the old string type.
	private Status previousStatus;

	@Nullable
	private Instant currentStatusTimestamp;

	// When a manual update last brought this request back into automatic tracking. Restarts the
	// too-long clock; currentStatusTimestamp cannot, because stale-request reporting reads it.
	@Nullable
	private Instant trackingResumedAt;

	@Nullable
	private PatronRequest.Status nextExpectedStatus;

	@Nullable
	private Boolean outOfSequenceFlag;

	// in seconds
	@Nullable
	private Long elapsedTimeInCurrentStatus;

	// If we are able to tell, is the real item currently loaned to the VPatron. This can be used if the item
	// is returned to the lender, but then immediately re-loaned. In this scenario, item status is not sufficient
	// for us to infer that the loan has completed properly. Null if the host LMS is not able to tell us.
	@Nullable
	private Boolean isLoanedToPatron;

	/**
	 * In pickup anywhere, whether the borrower's virtual item was lent to the patron at their own library:
	 * by DCB, or by staff there after DCB's loan failed, once tracking reads the item on loan.
	 * Only then does that item reading available or in transit mean the patron returned the copy there:
	 * when no loan was made the item reads available too. Null when none was seen, or one was made before
	 * this was recorded.
	 */
	@Nullable
	private Boolean loanedAtPatronLibrary;

	@Nullable
	private Integer resolutionCount;

  @Builder.Default
	private Integer renewalCount = 0;

  @Builder.Default
	private Integer localRenewalCount = 0;

	@Nullable
	private Boolean isExpeditedCheckout;

	// Null where DCB cannot tell: before the column existed, or with no staff clients configured
	@Nullable
	private Boolean placedByStaff;

	// Used in tracking item requests
	@ToString.Include
	@Nullable
	private String localHoldingId;

	@ToString.Include
	@Nullable
	private String pickupHoldingId;

	public PatronRequest resolve() {
		return setStatus(RESOLVED)
			.setResolutionCount(getValue(resolutionCount, 0) + 1);
	}

	public PatronRequest resolveToNoItemsSelectable() {
		return setOutcome(Outcome.NOT_SUPPLIED)
			.setStatus(NO_ITEMS_SELECTABLE_AT_ANY_AGENCY);
	}

	public PatronRequest addLocalItemDetails(HostLmsItem hostLmsItem) {
		return setLocalItemId(hostLmsItem.getLocalId() != null ? hostLmsItem.getLocalId() : null)
			.setLocalItemStatus(hostLmsItem.getStatus() != null ? hostLmsItem.getStatus() : null)
			.setRawLocalItemStatus(hostLmsItem.getRawStatus() != null ? hostLmsItem.getRawStatus() : null)
			.setLocalHoldingId(hostLmsItem.getHoldingId() != null ? hostLmsItem.getHoldingId() : null);
	}

	/**
	 * Records the status read from the borrower's virtual item. In pickup anywhere that item is at the
	 * patron's own library, so reading it on loan records {@link #loanedAtPatronLibrary}, whoever made
	 * the loan. A later status never clears it.
	 */
	public PatronRequest recordLocalItemStatus(String status) {
		if (isUsingPickupAnywhereWorkflow() && HostLmsItem.ITEM_LOANED.equals(status)) {
			setLoanedAtPatronLibrary(Boolean.TRUE);
		}

		return setLocalItemStatus(status);
	}

	public PatronRequest addPickupItemDetails(HostLmsItem hostLmsItem) {
		return setPickupItemId(hostLmsItem.getLocalId() != null ? hostLmsItem.getLocalId() : null)
			.setPickupItemStatus(hostLmsItem.getStatus() != null ? hostLmsItem.getStatus() : null)
			.setRawPickupItemStatus(hostLmsItem.getRawStatus() != null ? hostLmsItem.getRawStatus() : null)
			.setPickupHoldingId(hostLmsItem.getHoldingId() != null ? hostLmsItem.getHoldingId() : null);
	}


	public PatronRequest addManuallySelectedItemDetails(PlacePatronRequestCommand.Item item) {
		return setLocalItemId(item.getLocalId())
			.setLocalItemHostlmsCode(item.getLocalSystemCode())
			.setLocalItemAgencyCode(item.getAgencyCode())
			.setIsManuallySelectedItem(Boolean.TRUE);
	}

	public boolean getIsManuallySelectedItem() {
		return this.isManuallySelectedItem != null && this.isManuallySelectedItem;
	}

	public PatronRequest placedAtBorrowingAgency(LocalRequest localRequest) {
		return setLocalRequestId(localRequest.getLocalId())
			.setLocalRequestStatus(localRequest.getLocalStatus() != null ? localRequest.getLocalStatus() : null)
			.setRawLocalRequestStatus(localRequest.getRawLocalStatus() != null ? localRequest.getRawLocalStatus() : null)
			.setStatus(REQUEST_PLACED_AT_BORROWING_AGENCY);
	}

	public PatronRequest placedAtSupplyingAgency() {
		return setStatus(REQUEST_PLACED_AT_SUPPLYING_AGENCY);
	}

	public void incrementManualPollCountForCurrentStatus() {
		if (manualPollCountForCurrentStatus == null) {
			manualPollCountForCurrentStatus = 1;
		} else {
			manualPollCountForCurrentStatus++;
		}
		incrementCombinedPollCountForCurrentStatus();
	}

	public void incrementAutoPollCountForCurrentStatus() {
		if (autoPollCountForCurrentStatus == null) {
			autoPollCountForCurrentStatus = 1;
		} else {
			autoPollCountForCurrentStatus++;
		}
		incrementCombinedPollCountForCurrentStatus();
	}

	public void incrementCombinedPollCountForCurrentStatus() {
		if (pollCountForCurrentStatus == null) {
			pollCountForCurrentStatus = 1;
		} else {
			pollCountForCurrentStatus++;
		}
	}

	public PatronRequest placedAtPickupAgency(
		String localId, String localStatus,
		String rawLocalStatus, String requestedItemId,
		String requestedItemBarcode) {
		setPickupRequestId(localId);
		setPickupRequestStatus(localStatus);
		setRawPickupRequestStatus(rawLocalStatus);
		if (requestedItemId != null)
			setPickupItemId(requestedItemId);
		if (requestedItemBarcode != null)
			setPickupItemBarcode(requestedItemBarcode);
		setStatus(REQUEST_PLACED_AT_PICKUP_AGENCY);
		return this;
	}

	@Transient
	public boolean isUsingStandardWorkflow() {
		return isUsingWorkflow(STANDARD_WORKFLOW);
	}

	@Transient
	public boolean isUsingPickupAnywhereWorkflow() {
		return isUsingWorkflow(PICKUP_ANYWHERE_WORKFLOW);
	}

	// A re-resolution can change the workflow after records were made at the pickup library,
	// and those records still have to be cancelled and cleaned up
	@Transient
	public boolean involvesPickupAgency() {
		return isUsingPickupAnywhereWorkflow()
			|| pickupRequestId != null || pickupItemId != null || pickupBibId != null;
	}

	@Transient
	public boolean isUsingLocalWorkflow() {
		return isUsingWorkflow(LOCAL_WORKFLOW);
	}

	boolean isUsingWorkflow(String intendedWorkflow) {
		return intendedWorkflow.equals(activeWorkflow);
	}
}
