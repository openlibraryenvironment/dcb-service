package org.olf.dcb.request.fulfilment;

import io.micronaut.context.BeanProvider;
import io.micronaut.context.annotation.Prototype;
import lombok.extern.slf4j.Slf4j;
import org.olf.dcb.core.HostLmsService;
import org.olf.dcb.core.error.DcbError;
import org.olf.dcb.core.interaction.*;
import org.olf.dcb.core.model.*;
import org.olf.dcb.core.svc.AgencyService;
import org.olf.dcb.request.resolution.SharedIndexService;
import org.olf.dcb.request.resolution.SupplierRequestService;
import org.olf.dcb.request.workflow.PatronRequestWorkflowService;
import org.olf.dcb.storage.PatronIdentityRepository;
import reactor.core.publisher.Mono;
import reactor.util.function.Tuple2;
import reactor.util.function.Tuple3;
import reactor.util.function.Tuple5;

import java.time.Duration;
import java.util.HashMap;
import java.util.Objects;
import java.util.UUID;

import static org.olf.dcb.core.interaction.HostLmsRequest.HOLD_MISSING;
import static org.olf.dcb.request.fulfilment.CleanupStep.Agency.BORROWING;
import static org.olf.dcb.request.fulfilment.CleanupStep.Step.BIB;
import static org.olf.dcb.request.fulfilment.CleanupStep.Step.HOLD;
import static org.olf.dcb.request.fulfilment.CleanupStep.Step.ITEM;
import static org.olf.dcb.utils.PropertyAccessUtils.getValue;
import static org.olf.dcb.utils.PropertyAccessUtils.getValueOrNull;
import static reactor.function.TupleUtils.function;
import static services.k_int.utils.ReactorUtils.raiseError;

@Slf4j
@Prototype
public class BorrowingAgencyService {
	private final HostLmsService hostLmsService;
	private final PatronIdentityRepository patronIdentityRepository;
	private final SupplierRequestService supplierRequestService;
	private final SharedIndexService sharedIndexService;
	private final AgencyService agencyService;
	private final PatronRequestAuditService patronRequestAuditService;

	// Provider to prevent circular reference exception by allowing lazy access to
	// this singleton.
	private final BeanProvider<PatronRequestWorkflowService> patronRequestWorkflowServiceProvider;

	public BorrowingAgencyService(HostLmsService hostLmsService,
		PatronIdentityRepository patronIdentityRepository,
		SupplierRequestService supplierRequestService, SharedIndexService sharedIndexService,
		AgencyService agencyService,
		PatronRequestAuditService patronRequestAuditService,
		BeanProvider<PatronRequestWorkflowService> patronRequestWorkflowServiceProvider) {

		this.hostLmsService = hostLmsService;
		this.patronIdentityRepository = patronIdentityRepository;
		this.supplierRequestService = supplierRequestService;
		this.sharedIndexService = sharedIndexService;
		this.agencyService = agencyService;
		this.patronRequestAuditService = patronRequestAuditService;
		this.patronRequestWorkflowServiceProvider = patronRequestWorkflowServiceProvider;
	}

	public Mono<PatronRequest> placePatronRequestAtBorrowingAgency(RequestWorkflowContext ctx) {

		PatronRequest patronRequest = ctx.getPatronRequest();
		log.info("placePatronRequestAtBorrowingAgency {}", patronRequest.getId());

		return fetchRequiredData(patronRequest, ctx)
			.flatMap(function(this::borrowingRequestFlow))
			.map(patronRequest::placedAtBorrowingAgency);
	}

	public Mono<PatronRequest> updatePatronRequestAtBorrowingAgency(RequestWorkflowContext ctx) {

		PatronRequest patronRequest = ctx.getPatronRequest();
		log.info("updatePatronRequestAtBorrowingAgency {}", patronRequest.getId());

		return fetchRequiredData(patronRequest, ctx)
			.flatMap(function(this::updateExistingRequestFlow))
			// Note: an updated local request means DCB can confirm the patron request is placed
			.map(patronRequest::placedAtBorrowingAgency);
	}

	private Mono<LocalRequest> updateExistingRequestFlow(RequestWorkflowContext ctx,
		PatronRequest patronRequest, PatronIdentity borrowingIdentity,
		HostLmsClient hostLmsClient, SupplierRequest supplierRequest)
	{
		final var bibId = getValueOrNull(patronRequest, PatronRequest::getLocalBibId);
		final var holdingId = getValueOrNull(patronRequest, PatronRequest::getLocalHoldingId);

		return getSupplyingAgencyCode(supplierRequest)
			.map(supplyingAgencyCode -> LocalRequest.builder()
				.localId(patronRequest.getLocalRequestId())
				.requestedItemId(patronRequest.getLocalItemId())
				.requestedItemBarcode(supplierRequest.getLocalItemBarcode())
				.supplyingAgencyCode(supplyingAgencyCode)
				.supplyingHostLmsCode(supplierRequest.getHostLmsCode())
				.canonicalItemType(supplierRequest.getCanonicalItemType())
				.bibId(bibId)
				.holdingId(holdingId)
				.build())
			.doOnSuccess(localRequest -> log.info("updateExistingRequestFlow({})", localRequest))
			.flatMap(hostLmsClient::updateHoldRequest)
			.switchIfEmpty( Mono.defer(() -> Mono.error(new DcbError("Failed to update existing patron request."))) );
	}

	public Mono<RequestWorkflowContext> cleanUp(RequestWorkflowContext requestWorkflowContext) {

		final var patronRequest = getValueOrNull(requestWorkflowContext, RequestWorkflowContext::getPatronRequest);
		final var hostLmsCode = getValueOrNull(patronRequest, PatronRequest::getPatronHostlmsCode);

		log.info("WORKFLOW cleanUp {}", patronRequest);

		if (hostLmsCode != null && patronRequest != null) {
			final var steps = new CleanupStepAudit(patronRequestAuditService, patronRequest);

			// Each step records a client that cannot be found as its own outcome, so the cleanup still finishes
			final var client = Mono.from(hostLmsService.getClientFor(hostLmsCode)).cache();

			// The hold goes first; the item and bib deletes go ahead whatever happened to it
			return deleteHoldIfPresent(steps, client, hostLmsCode, patronRequest)
				.flatMap(hold -> deleteItemIfPresent(steps, client, hostLmsCode, patronRequest, hold)
					.then(Mono.defer(() -> deleteBibIfPresent(steps, client, hostLmsCode, patronRequest, hold))))
				.thenReturn(requestWorkflowContext);
		}

		final var message = "Borrower cleanup : Skipped";
		final var auditData = new HashMap<String, Object>();
		auditData.put("hostLmsCode", getValue(hostLmsCode, "No value present"));
		auditData.put("patronRequest", patronRequest != null ? "Exists" : "No value present");
		return patronRequestAuditService.addAuditEntry(patronRequest, message, auditData)
			.flatMap(audit -> Mono.just(requestWorkflowContext));
	}

	private Mono<CleanupStep> deleteHoldIfPresent(CleanupStepAudit steps, Mono<HostLmsClient> client,
		String hostLmsCode, PatronRequest patronRequest) {

		final var localRequestId = getValueOrNull(patronRequest, PatronRequest::getLocalRequestId);
		final var localRequestStatus = getValueOrNull(patronRequest, PatronRequest::getLocalRequestStatus);
		final var hold = CleanupStep.of(BORROWING, HOLD, hostLmsCode, localRequestId);

		final var data = new HashMap<String, Object>();
		data.put("localRequestId", getValue(localRequestId, "No value present"));
		data.put("localRequestStatus", getValue(localRequestStatus, "No value present"));

		if (localRequestId == null) {
			return steps.record(hold.noRecord(), data);
		}

		if (localRequestStatus == null) {
			return steps.record(hold.statusUnknown(), data);
		}

		if (HOLD_MISSING.equals(localRequestStatus)) {
			return steps.record(hold.lastFoundMissing(), data);
		}

		final var patronId = getValueOrNull(patronRequest, PatronRequest::getRequestingIdentity, PatronIdentity::getLocalId);

		final var existing = HostLmsRequest.builder().localId(localRequestId).localPatronId(patronId).build();

		final var deleteCommand = DeleteCommand.builder()
			.requestId(localRequestId)
			.patronId(patronId)
			.build();

		return steps.withClient(hold, client, found -> steps.deleteIfExists(hold,
			Mono.defer(() -> found.getRequest(existing)).map(request -> request.getLocalId() != null),
			() -> found.deleteHold(deleteCommand), data, null), data);
	}

	private Mono<CleanupStep> deleteItemIfPresent(CleanupStepAudit steps, Mono<HostLmsClient> client,
		String hostLmsCode, PatronRequest patronRequest, CleanupStep hold) {

		final var localItemId = getValueOrNull(patronRequest, PatronRequest::getLocalItemId);
		final var localItemStatus = getValueOrNull(patronRequest, PatronRequest::getLocalItemStatus);
		final var item = CleanupStep.of(BORROWING, ITEM, hostLmsCode, localItemId);

		final var data = new HashMap<String, Object>();
		data.put("localItemId", getValue(localItemId, "No value present"));
		data.put("localItemStatus", getValue(localItemStatus, "No value present"));

		if (localItemId == null) {
			return steps.record(item.noRecord(), data);
		}

		if ("MISSING".equals(localItemStatus)) {
			return steps.record(item.lastFoundMissing(), data);
		}

		final var existing = HostLmsItem.builder()
			.localId(localItemId)
			.localRequestId(getValueOrNull(patronRequest, PatronRequest::getLocalRequestId))
			.holdingId(getValueOrNull(patronRequest, PatronRequest::getLocalHoldingId))
			.bibId(getValueOrNull(patronRequest, PatronRequest::getLocalBibId))
			.build();

		final var deleteCommand = DeleteCommand.builder()
			.itemId(localItemId)
			.bibId(getValueOrNull(patronRequest, PatronRequest::getLocalBibId))
			.holdingsId(getValueOrNull(patronRequest, PatronRequest::getLocalHoldingId))
			.build();

		return steps.withClient(item, client, found -> steps.deleteIfExists(item,
			Mono.defer(() -> found.getItem(existing)).map(record -> record.getLocalId() != null),
			() -> found.deleteItem(deleteCommand), data, hold), data);
	}

	private Mono<CleanupStep> deleteBibIfPresent(CleanupStepAudit steps, Mono<HostLmsClient> client,
		String hostLmsCode, PatronRequest patronRequest, CleanupStep hold) {

		final var localBibId = getValueOrNull(patronRequest, PatronRequest::getLocalBibId);
		final var bib = CleanupStep.of(BORROWING, BIB, hostLmsCode, localBibId);

		final var data = new HashMap<String, Object>();
		data.put("localBibId", getValue(localBibId, "No value present"));

		if (localBibId == null) {
			return steps.record(bib.noRecord(), data);
		}

		return steps.withClient(bib, client,
			found -> steps.delete(bib, Mono.defer(() -> found.deleteBib(localBibId)), data, hold), data);
	}

	private Mono<Tuple2<PatronRequest, String>> createVirtualBib(PatronRequest patronRequest,
		HostLmsClient hostLmsClient) {

		final UUID bibClusterId = patronRequest.getBibClusterId();
		log.debug("createVirtualBib for cluster {}", bibClusterId);

		if (hostLmsClient == null) {
			log.error("Cannot create a bib item at host system because hostLmsClient is NULL");
			throw new DcbError("Cannot create a bib item at host system because hostLmsClient is NULL");
		}

		return sharedIndexService.findSelectedBib(bibClusterId)
			.map(this::extractBibData)
			.flatMap(bib -> Mono.zip(
				hostLmsClient.createBib(bib).map(patronRequest::setLocalBibId),
				Mono.just(bib.getTitle())
			))
			.switchIfEmpty(Mono.error(new DcbError(
				"Failed to create virtual bib at " + hostLmsClient.getHostLmsCode() + " for cluster " + bibClusterId)));
	}

	private Bib extractBibData(BibRecord bibRecord) {
		log.info("extractBibData(bibRecord: {})", bibRecord);

		// Guard clause
		if (bibRecord.getTitle() == null) {
			throw new IllegalArgumentException("Missing title information.");
		}

		return Bib.builder().title(bibRecord.getTitle())
			.author(bibRecord.getAuthor() != null ? bibRecord.getAuthor().getName() : null)
			.typeOfRecord(bibRecord.getTypeOfRecord())
			.build();
	}

	private Mono<Tuple3<PatronRequest, String, String>> createVirtualItem(
		PatronRequest patronRequest, PatronIdentity borrowingIdentity, HostLmsClient hostLmsClient,
		SupplierRequest supplierRequest, String bibRecordTitle) {

		return getSupplyingAgencyCode(supplierRequest)
			.flatMap(supplyingAgencyCode -> Mono.zip(
				virtualItemRequest(patronRequest, borrowingIdentity, hostLmsClient, supplierRequest, supplyingAgencyCode),
				Mono.just(bibRecordTitle),
				Mono.just(supplyingAgencyCode)
			));
	}

	private Mono<PatronRequest> virtualItemRequest(PatronRequest patronRequest, PatronIdentity patronIdentity,
		HostLmsClient hostLmsClient, SupplierRequest supplierRequest, String supplyingAgencyCode) {

		log.info("virtualItemRequest(...)");

		final String localBibId = patronRequest.getLocalBibId();
		Objects.requireNonNull(localBibId, "Local bib ID not set on Patron Request");

		log.info("virtualItemRequest for localBibId {}/{}", localBibId, supplierRequest.getLocalItemLocationCode());
		log.info("slToAgency:{} {} {} {} {}", "Location", supplierRequest.getHostLmsCode(),
			supplierRequest.getLocalItemLocationCode(), "AGENCY", "DCB");

		// So far, when creating items, we have used the supplying library code as the location for the item. This is so that
		// the borrowing library knows where to return the item. We pass this as locationCode in the CreateItemCommand.
		// POLARIS however needs the location code to be a real location in the local POLARIS System and expects the location
		// of the item to be the patrons home library (Because there is no PUA currently). A note is used for routing details
		// so the borrowing library knows where to return the item. We don't want to switch system type here - instead we should
		// be passing enough detail at this point for any implementation to have the information it needs to populate the request.
		// patronIdentity.getLocalHomeLibraryCode is added to CreateItemCommand as patronHomeLocation
		return hostLmsClient.createItem(
			new CreateItemCommand(
				patronRequest.getId(),
				localBibId,

				// supplier information
				supplyingAgencyCode,
				supplierRequest.getHostLmsCode(),
				supplierRequest.getLocalItemBarcode(),
				supplierRequest.getCanonicalItemType(),

				patronIdentity.getLocalHomeLibraryCode()))
			.map(patronRequest::addLocalItemDetails)
			.switchIfEmpty(Mono.defer(() -> Mono.error(new DcbError("Failed to create virtual item."))));
	}

	private Mono<String> getSupplyingAgencyCode(SupplierRequest supplierRequest) {

		final var agency = getValueOrNull(supplierRequest, SupplierRequest::getResolvedAgency);
		final var agencyUUID = getValueOrNull(agency, Agency::getId);

		log.debug("getSupplyingAgencyCode(agency: {}, agencyUUID: {})", agency, agencyUUID);

		// Check the resolved agency is valid before use
		return Mono.justOrEmpty(agencyUUID)
			.flatMap(agencyService::findById)
			.doOnSuccess(foundAgency -> log.debug("Found valid supplying agency for UUID {}", agencyUUID))
			.map(Agency::getCode)
			.switchIfEmpty(Mono.defer(() -> Mono.error(
				new DcbError("Failed to find valid supplying agency for resolved agency UUID: " + agencyUUID))));
	}

	private Mono<LocalRequest> borrowingRequestFlow(RequestWorkflowContext ctx,
		PatronRequest patronRequest, PatronIdentity borrowingIdentity,
		HostLmsClient hostLmsClient, SupplierRequest supplierRequest) {

		return createVirtualBib(patronRequest, hostLmsClient)
			// Have a suspicion that Polaris needs breathing space in between the virtual bib and the virtual item
			.flatMap(tuple -> {
				final var pr = tuple.getT1();
				final var bibRecordTitle = tuple.getT2();
				return createVirtualItem(pr, borrowingIdentity, hostLmsClient, supplierRequest, bibRecordTitle);
			})
			.flatMap(tuple -> {
				final var pr = tuple.getT1();
				final var bibRecordTitle = tuple.getT2();
				final var supplyingAgencyCode = tuple.getT3();

				return createHoldRequest(
					ctx, pr, borrowingIdentity, hostLmsClient, supplierRequest, bibRecordTitle, supplyingAgencyCode)
					.delaySubscription(Duration.ofSeconds(5))
					.doOnSuccess(localRequest -> log.debug("borrowingRequestFlow returned: {}", localRequest));
			})
			.switchIfEmpty( Mono.defer(() -> Mono.error(new DcbError("Failed to place hold request."))) );
	}

	private static Mono<LocalRequest> createHoldRequest(RequestWorkflowContext ctx,
		PatronRequest patronRequest, PatronIdentity borrowingIdentity,
		HostLmsClient hostLmsClient, SupplierRequest supplierRequest, String bibRecordTitle, String supplyingAgencyCode) {
		// var note = "Consortial Hold. tno=" + patronRequest.getId();
    String note = ctx.generateTransactionNote();

		final var pickupLibrary = getValueOrNull(ctx, RequestWorkflowContext::getPickupLibrary);
		final var abbreviatedName = getValueOrNull(pickupLibrary, Library::getAbbreviatedName);

		log.debug("PickupLibrary {} with AbbreviatedName {}", pickupLibrary, abbreviatedName);

		return hostLmsClient.placeHoldRequestAtBorrowingAgency(PlaceHoldRequestParameters.builder()
			.localPatronId(borrowingIdentity.getLocalId())
			.localPatronBarcode(borrowingIdentity.getLocalBarcode())
			.localBibId(patronRequest.getLocalBibId())
			.localItemId(patronRequest.getLocalItemId())
			.localHoldingId(getValueOrNull(patronRequest, PatronRequest::getLocalHoldingId))
			.pickupLocationCode(patronRequest.getPickupLocationCode())
			.pickupLocation(ctx.getPickupLocation())
			.pickupAgency(ctx.getPickupAgency())
			.note(note)
			.patronRequestId(patronRequest.getId().toString())
			.requestingAgencyCode(ctx.getPatronAgencyCode())
			.title(bibRecordTitle)
			.supplyingAgencyCode(supplyingAgencyCode)
			.supplyingLocalItemId(supplierRequest.getLocalItemId())
			.supplyingLocalItemBarcode(supplierRequest.getLocalItemBarcode())
			.canonicalItemType(supplierRequest.getCanonicalItemType())
			.activeWorkflow(patronRequest.getActiveWorkflow())
			.build());
	}

	private Mono<Tuple5<RequestWorkflowContext, PatronRequest, PatronIdentity, HostLmsClient, SupplierRequest>> fetchRequiredData(
		PatronRequest patronRequest, RequestWorkflowContext ctx) {

		final var patronId = patronRequest.getPatron().getId();

		return Mono.from(patronIdentityRepository.findOneByPatronIdAndHomeIdentity(patronId, Boolean.TRUE))
			.flatMap(borrowingIdentity -> Mono.zip(
				Mono.just(ctx),
				Mono.just(patronRequest),
				Mono.just(borrowingIdentity),
				fetchClientFor(borrowingIdentity),
				fetchSupplierRequestFor(patronRequest)
			));
	}

	private Mono<HostLmsClient> fetchClientFor(PatronIdentity borrowingIdentity) {
		return hostLmsService.getClientFor(borrowingIdentity.getHostLms().code)
			.switchIfEmpty(Mono.defer(() -> Mono.error(new DcbError("Failed to get HostLmsClient."))));
	}

	private Mono<SupplierRequest> fetchSupplierRequestFor(PatronRequest patronRequest) {
		return supplierRequestService.findActiveSupplierRequestFor(patronRequest)
			.switchIfEmpty(Mono.defer(() -> Mono.error(new DcbError("Failed to find SupplierRequest."))));
	}

	public Mono<HostLmsItem> getItem(PatronRequest patronRequest) {
		if (patronRequest.getPatronHostlmsCode() != null) {

			final var hostLmsItem = HostLmsItem.builder()
				.localId(patronRequest.getLocalItemId())
				.localRequestId(patronRequest.getLocalRequestId())
				.holdingId(getValueOrNull(patronRequest, PatronRequest::getLocalHoldingId))
				.bibId(getValueOrNull(patronRequest, PatronRequest::getLocalBibId))
				.build();

			return Mono.from(hostLmsService.getClientFor(patronRequest.getPatronHostlmsCode()))
				.flatMap(hostLmsClient -> hostLmsClient.getItem(hostLmsItem));
		}

		return raiseError(new DcbError("Can not get virtual records status with null HostLmsCode"));
	}

	public Mono<LocalRequest> placeSingularRequest(RequestWorkflowContext ctx) {

		final var patronRequest = ctx.getPatronRequest();

		return fetchRequiredData(patronRequest, ctx)
			.flatMap(tuple -> {
				final var borrowingIdentity = tuple.getT3();
				final var hostLmsClient = tuple.getT4();
				final var supplierRequest = tuple.getT5();
				final String note = ctx.generateTransactionNote();
				final UUID bibClusterId = patronRequest.getBibClusterId();

				log.info("placeSingularRequest for bibClusterId {}", bibClusterId);

				return sharedIndexService.findSelectedBib(bibClusterId)
					.map(this::extractBibData)
					.flatMap(bib -> hostLmsClient.placeHoldRequestAtLocalAgency(PlaceHoldRequestParameters.builder()
						.localPatronId(borrowingIdentity.getLocalId())
						.localPatronBarcode(borrowingIdentity.getLocalBarcode())
						// instead of using virtual records we use
						// the real local bib id and the real item id to place the hold
						.localBibId(supplierRequest.getLocalBibId())
						.localItemId(supplierRequest.getLocalItemId())
						.localHoldingId(getValueOrNull(supplierRequest, SupplierRequest::getLocalHoldingId))
						.pickupLocationCode(patronRequest.getPickupLocationCode())
						.pickupLocation(ctx.getPickupLocation())
						.note(note)
						.patronRequestId(patronRequest.getId().toString())
						.title(bib.getTitle())
						.supplyingAgencyCode(supplierRequest.getResolvedAgency().getCode())
						.supplyingLocalItemId(supplierRequest.getLocalItemId())
						.supplyingLocalItemBarcode(supplierRequest.getLocalItemBarcode())
						.canonicalItemType(supplierRequest.getCanonicalItemType())
						.activeWorkflow(patronRequest.getActiveWorkflow()) // For Alma - needed for minimum DCB hold
						.build()))
					.delaySubscription(Duration.ofSeconds(5))
					.doOnSuccess(localRequest -> log.debug("placeSingularRequest returned: {}", localRequest))
					.switchIfEmpty(Mono.defer(() -> Mono.error(new DcbError("Failed to placeSingularRequest."))));
			});
	}
}
