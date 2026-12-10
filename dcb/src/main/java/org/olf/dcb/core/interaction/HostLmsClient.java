package org.olf.dcb.core.interaction;

import static org.olf.dcb.utils.PropertyAccessUtils.getValue;
import static org.olf.dcb.utils.PropertyAccessUtils.getValueOrNull;
import static services.k_int.utils.MapUtils.getAsOptionalString;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

import org.apache.commons.lang3.NotImplementedException;
import org.olf.dcb.core.model.BibRecord;
import org.olf.dcb.core.model.HostLms;
import org.olf.dcb.core.model.Item;
import org.olf.dcb.core.model.PatronIdentity;
import org.olf.dcb.core.model.SupplierRequest;
import org.olf.dcb.interops.ConfigType;

import io.micronaut.core.annotation.NonNull;
import io.micronaut.scheduling.TaskExecutors;
import io.micronaut.scheduling.annotation.ExecuteOn;
import reactor.core.publisher.Mono;
import io.micronaut.core.util.StringUtils;

public interface HostLmsClient
	extends Comparable<HostLmsClient>,
		CanPlaceSupplyingAgencyRequest,
		CanPlaceBorrowingAgencyRequest {

	/** Marks a Host LMS that hosts more than one participating library. */
	String SHARED_SYSTEM = "shared-system";

	/**
	 * Distinguishes logical circulation systems that share one transport URL.
	 * Only needed by adapters (NCIP appliances, gateways) where the URL alone
	 * does not identify the system.
	 */
	String BASE_URL_QUALIFIER = "base-url-qualifier";

	Mono<HostLmsRenewal> renew(@NonNull HostLmsRenewal hostLmsRenewal);

	Mono<LocalRequest> updateHoldRequest(@NonNull LocalRequest localRequest);

	// All implementations must understand these states and be able to translate
	// them to
	// local values when encountered via updateRequestStatus
	enum CanonicalRequestState {
		PLACED, TRANSIT;

	}
	enum CanonicalItemState {
		AVAILABLE, TRANSIT, OFFSITE, RECEIVED, MISSING, ONHOLDSHELF, COMPLETED;

	}

	HostLms getHostLms();

	default String getHostLmsCode() {
		return getValueOrNull(getHostLms(), HostLms::getCode);
	}

	default Map<String, Object> getConfig() {
		return getValue(getHostLms(), HostLms::getClientConfig, Map.of());
	}

	// Although we have config for each hostLms,
	// we may want to check the api to get the latest to see if it matches up
	default Mono<Map<String, Object>> fetchConfigurationFromAPI(ConfigType configType) {
		return Mono.error(new NotImplementedException("fetchConfigurationFromAPI is not currently implemented"));
	}

	/**
	 * What this Host LMS can tell DCB about its own configuration.
	 * <p>
	 * Answers the two questions an implementer asks while building mappings: does the
	 * configuration DCB holds exist in that system, and which item types, patron types and
	 * locations does it actually have.
	 * <p>
	 * Not every ILS exposes this, so the default reports that rather than failing. An adapter
	 * that cannot be asked has to be distinguishable from one that was asked and found nothing
	 * wrong, or the report misleads exactly where mappings are hardest.
	 */
	default Mono<ConfigurationReport> checkConfiguration() {
		return Mono.just(ConfigurationReport.notSupported(getHostLmsCode(),
			"This adapter cannot read configuration from its Host LMS"));
	}

	/**
	 * The values this Host LMS holds for one vocabulary a mapping is built from.
	 * <p>
	 * The one place per adapter that knows how to read a vocabulary, so the full report and
	 * the single-value check below cannot drift apart.
	 * <p>
	 * An <em>empty Mono</em> means this adapter cannot read that vocabulary. An empty
	 * <em>list</em> means it asked and the Host LMS returned nothing. Those are different
	 * answers and the caller reports them differently, so do not collapse them.
	 */
	default Mono<List<ConfigurationReport.Entry>> fetchVocabulary(MappingVocabulary vocabulary) {
		return Mono.empty();
	}

	/**
	 * The vocabulary holding the values this adapter reads into DCB through a mapping keyed on
	 * this Host LMS, by that mapping's from_category.
	 * <p>
	 * Empty until an adapter has confirmed that the list {@link #fetchVocabulary} returns is the
	 * one its own lookups use: a mismatch would report every row missing.
	 */
	default Map<String, MappingVocabulary> readSideVocabularies() {
		return Map.of();
	}

	/**
	 * Whether one value someone is about to map exists in this Host LMS.
	 * <p>
	 * Built on {@link #fetchVocabulary} rather than implemented per adapter, so a system that
	 * can answer the full report can answer a single value for free.
	 */
	default Mono<MappingValueCheck> checkMappingValue(MappingVocabulary vocabulary, String value) {
		return fetchVocabulary(vocabulary)
			.map(entries -> MappingValueCheck.against(getHostLmsCode(), vocabulary, value, entries))
			.defaultIfEmpty(MappingValueCheck.notSupported(getHostLmsCode(), vocabulary, value))
			.onErrorResume(error -> Mono.just(MappingValueCheck.unknown(getHostLmsCode(), vocabulary,
				value, "Could not read " + vocabulary + " from " + getHostLmsCode()
					+ ": " + error.getMessage())));
	}

	/**
	 * What this Host LMS says one patron may request on one copy.
	 * <p>
	 * For troubleshooting a refused hold, never for deciding whether to place one: Alma offered
	 * a hold on a copy it then refused, because the pickup location is not an input to its
	 * answer. The default says this adapter cannot ask rather than answering nothing.
	 */
	default Mono<RequestOptionsReport> checkRequestOptions(RequestOptionsQuery query) {
		return Mono.just(RequestOptionsReport.notSupported(getHostLmsCode(),
			"This adapter cannot ask its Host LMS what a patron may request"));
	}

	/**
	 * Does this Host LMS host more than one participating library?
	 * <p>
	 * On a shared system an agency can only ever be identified by a specific local
	 * location/branch code. Any mechanism that collapses "unknown location" onto a
	 * single agency - a default agency code, a wildcard location mapping - silently
	 * attributes every co-tenant to one library, so those mechanisms are disabled
	 * when this is set.
	 */
	default boolean isSharedSystem() {
		return Boolean.parseBoolean(
			String.valueOf(getConfig().getOrDefault(SHARED_SYSTEM, Boolean.FALSE)));
	}

	/**
	 * The raw configured value, whatever the adapter uses it for.
	 * <p>
	 * Deliberately unguarded. Most adapters only ever reach this through
	 * {@code LocationToAgencyMappingService.findDefaultAgencyCode}, where it means
	 * "the agency to assume when a patron's home location does not map" - and that
	 * is where the shared-system guard belongs, because that is the meaning a
	 * shared system invalidates. But ORSApplianceHostLMS reads it directly as the
	 * agency it names in every NCIP party element, and a shared appliance needs
	 * that identity as much as a dedicated one. Nulling it here broke NCIP patron
	 * lookup on exactly the shared appliances this flag exists to support.
	 */
	default String getDefaultAgencyCode() {
		return (String) getConfig().get("default-agency-code");
	}

	List<HostLmsPropertyDefinition> getSettings();

	/**
	 * Mandatory settings absent from the stored config, by key. Reads the config only: no call
	 * is made to the Host LMS.
	 */
	default List<String> missingConfiguration() {
		final var config = getConfig();

		return getSettings().stream()
			.filter(setting -> Boolean.TRUE.equals(setting.getMandatory()))
			.map(HostLmsPropertyDefinition::getName)
			.filter(name -> getAsOptionalString(config, name).filter(StringUtils::hasText).isEmpty())
			.toList();
	}

	/** The auth profiles patronAuth accepts; empty where this client does not check one. */
	default List<String> supportedAuthProfiles() {
		return List.of();
	}

	@ExecuteOn( TaskExecutors.BLOCKING)
	Mono<List<Item>> getItems(BibRecord bibRecord);

	Mono<Patron> findVirtualPatron(org.olf.dcb.core.model.Patron patron);

	Mono<String> createPatron(Patron patron);

	Mono<String> createBib(Bib bib);

	Mono<String> cancelHoldRequest(CancelHoldRequestParameters parameters);

	/**
	 * place a hold for a specified item at a supplying agency.
	 * NOTE: Different systems have different policies. We may need to place a Bib or an Item level hold. If we place a bib level
	 * hold we will not know the barcode and id of the item held until the downstream system has selected an item.
	 * implementers need to take care to return the id and barcode of the ultimately selected item once it is known.
	 */
	Mono<LocalRequest> placeHoldRequestAtPickupAgency(PlaceHoldRequestParameters parameters);

	Mono<LocalRequest> placeHoldRequestAtLocalAgency(PlaceHoldRequestParameters parameters);

	/** ToDo: II: The next 2 methods don't feel like they belong here */
	Mono<String> findLocalPatronType(String canonicalPatronType);

	Mono<String> findCanonicalPatronType(String localPatronType, String localId);

	// Look up patron by their internal id - e.g. 1234
	Mono<Patron> getPatronByLocalId(String localPatronId);

	Mono<Patron> getPatronByIdentifier(String id);

	// Look up patron by the string they use to identify themselves on the login screen - e.g. fred.user
	Mono<Patron> getPatronByUsername(String username);

	Mono<Patron> updatePatron(String localId, String patronType);

	/**
	 * Count the holds a local patron currently has, local holds included, for
	 * comparison against the agency's configured maxLocalHolds.
	 * <p>
	 * Empty means the count is unknown, which is not the same as zero. Host LMS that
	 * cannot report a count must leave this unimplemented so that callers decline to
	 * judge rather than assume the patron is under their limit.
	 */
	default Mono<Integer> countHoldsForPatron(String localPatronId) {
		return Mono.empty();
	}

	/**
	 * What the patron holds at their own library, which DCB never saw - see
	 * docs/discovery-service-approach.md section 6.4. Empty means this system will not say,
	 * which a caller must report rather than show as an empty account.
	 *
	 * @param maxRows bound on the loans and charges returned: one live read per account page
	 */
	default Mono<LocalPatronAccount> getLocalPatronAccount(String localPatronId, int maxRows) {
		return Mono.empty();
	}

	Mono<Patron> patronAuth(String authProfile, String patronPrinciple, String secret);

	Mono<HostLmsItem> createItem(CreateItemCommand createItemCommand);

	Mono<HostLmsRequest> getRequest(HostLmsRequest request);

	/**
	 * Reads one item's current state.
	 * <p>
	 * The argument names the item: {@code localId}, and where known {@code localRequestId} (DCB's hold
	 * on it), {@code holdingId}, {@code bibId} and {@code localPatronId}. On a read of a lender's copy,
	 * {@code localPatronId} is DCB's virtual patron there (see {@link HostLmsItem#localPatronId}).
	 * <p>
	 * A copy that DCB lent, that has come home and that the lender's system has already lent or trapped
	 * for someone else, may be answered as available with a raw status that says so (the Koha adapter
	 * answers {@code BACK_WITH_OWNER}), because the request's return leg completes only on an available
	 * copy. An adapter does that only when it can show that DCB's own hold or loan has ended; otherwise
	 * it answers the status as it is.
	 */
	Mono<HostLmsItem> getItem(HostLmsItem item);

	Mono<String> updateItemStatus(HostLmsItem hostLmsItem, CanonicalItemState crs);

	// WARNING We might need to make this accept a patronIdentity - as different
	// systems might take different ways to identify the patron
	Mono<String> checkOutItemToPatron(CheckoutItemCommand checkoutItemCommand);

	Mono<String> checkInItem(CheckInItemCommand checkInItemCommand);

	Mono<String> deleteItem(DeleteCommand deleteCommand);

	Mono<String> deleteBib(String id);

	Mono<String> deleteHold(DeleteCommand deleteCommand);

	Mono<String> deletePatron(String id);

	/**
	 * Use whatever system specific method is appropriate to prevent a patron from renewing a loaned item. This could be
	 * setting the renewal count artificially high, issuing a recall, setting other flags on the item. The method used WILL be
   * system specific, the intent is to prevent renewal using whatever method we can coopt. Used primarily when a hold has
	 * been placed on an item at the holding library and that library wishes the item returned. Once a HostClient impl is sure that
	 * renewals have been prevented, they should set renewalStatus to DISALLOWED on PatronRequest so the system knows the call to
	 * prevent renewal has had the desired effect.
	 */
	Mono<Void> preventRenewalOnLoan(PreventRenewalCommand prc);

	/**
	 * Whether this system, as a supplier, can take this request, judged from what DCB holds before a
	 * hold is placed. Report only what this adapter alone knows; the checks every system shares
	 * (a client DCB can build, the last ping, patron type mappings) are made for it.
	 */
	default Mono<SupplierPreflight> supplierPreflight(SupplierPreflight.Query query) {
		return Mono.just(SupplierPreflight.notChecked());
	}

	default boolean reflectPatronLoanAtSupplier() {
		return true;
	}

	/**
	 * How this system can remove a virtual patron DCB created in it, when staff ask. Empty when it
	 * can do neither. {@link VirtualPatronRemoval#DELETE} uses {@link #deletePatron(String)}.
	 */
	default Set<VirtualPatronRemoval> virtualPatronRemovals() {
		return Set.of();
	}

	/**
	 * Expire a virtual patron DCB created here, for a system that cannot delete one; DCB renews an
	 * expired one when it next needs it. A record that is not DCB's virtual patron is refused with
	 * {@link NotDcbsVirtualPatronException}, checked against the barcode DCB recorded for the identity
	 * when there is one; a record that no longer exists fails with {@link VirtualPatronNotFound}.
	 */
	default Mono<Void> retireVirtualPatron(PatronIdentity virtualIdentity) {
		return Mono.error(new UnsupportedOperationException(
			"Retiring a virtual patron is not supported by " + getHostLmsCode()));
	}

	/**
	 * Once DCB has terminated the supplier hold for an item that is out, can this system still report the
	 * item coming home? False parks the request flagged for a person to confirm the item is back. It must
	 * never gate cleanup or finalisation: docs/cancellation-handling.md §7.4.
	 */
	default boolean canReportItemReturnedAfterHoldTerminated() {
		return true;
	}

	/**
	 * On the return leg of a loan, does what DCB last read of the supplier's copy and hold show that the copy
	 * has been checked in at the supplier? The request completes as supplied when it does.
	 * <p>
	 * By default only a copy back on the shelf (available, or received) or a hold the supplier reports
	 * closed counts. A system that answers yes to anything more must be sure the copy cannot read that way
	 * while it is still on its way home: FOLIO, for one, reports a copy its borrower has checked in as in
	 * transit.
	 */
	default boolean showsCheckInAtSupplier(SupplierRequest supplierRequest) {
		return isBackOnShelfOrClosed(supplierRequest);
	}

	/** The default answer to {@link #showsCheckInAtSupplier}, also used where no client could be built. */
	static boolean isBackOnShelfOrClosed(SupplierRequest supplierRequest) {
		final var itemStatus = getValueOrNull(supplierRequest, SupplierRequest::getLocalItemStatus);

		return HostLmsItem.ITEM_AVAILABLE.equals(itemStatus)
			|| HostLmsItem.ITEM_RECEIVED.equals(itemStatus)
			|| "CLOSED".equals(getValueOrNull(supplierRequest, SupplierRequest::getLocalStatus));
	}

	/**
	 * As a borrower, can this system carry a second virtual item for a supplier copy it already holds
	 * a virtual item for, so that two requests from its patrons wait on that copy at once?
	 * <p>
	 * Answer true only where the system has been shown to keep both records distinct, including at
	 * check-in by barcode. While the answer is false, resolution does not choose a copy for this system
	 * when it can show the copy's barcode is already there, or is about to be.
	 */
	default boolean canHoldTwoVirtualItemsForOneCopy() {
		return false;
	}

	/**
	 * The barcode the virtual item for a supplier copy carries in this system: the copy's own,
	 * unless this system names its virtual items differently. Resolution asks for it when it looks
	 * for a virtual item that is already there.
	 */
	default String virtualItemBarcodeFor(String supplierBarcode) {
		return supplierBarcode;
	}

	/**
	 * Does {@link #getItemByBarcode} find the virtual items DCB creates in this system as a borrowing
	 * or pickup library?
	 * <p>
	 * Answer true only where those virtual items are ordinary item records found by that lookup. Where
	 * the answer is false, resolution takes DCB's own record of a virtual item it created and has not
	 * yet cleaned up as the evidence instead.
	 */
	default boolean canSeeVirtualItemsByBarcode() {
		return false;
	}

	@NonNull
	String getClientId();

	/**
	 * Append the configured {@link #BASE_URL_QUALIFIER} to a system identity so that
	 * adapters fronting several logical systems on one transport URL can still tell
	 * them apart. Returns the identity unchanged when no qualifier applies.
	 *
	 * @param defaultQualifier used when no qualifier is configured; may be null
	 */
	default String qualifySystemIdentity(String systemIdentity, String defaultQualifier) {
		final var configured = getConfig().get(BASE_URL_QUALIFIER);

		final var qualifier = configured != null
			? configured.toString().trim()
			: (defaultQualifier != null ? defaultQualifier.trim() : "");

		return qualifier.isEmpty()
			? systemIdentity
			: systemIdentity + "#" + qualifier;
	}

	default String qualifySystemIdentity(String systemIdentity) {
		return qualifySystemIdentity(systemIdentity, null);
	}

	@Override
	default int compareTo(HostLmsClient o) {
		return getClientId().compareTo(o.getClientId());
	}

	default Mono<PingResponse> ping() {
		return Mono.just(PingResponse.notImplemented(getHostLmsCode(),
			"This adapter has no connectivity check"));
	}
	
	default String getHostSystemType() {
		return "UNKNOWN";
	}

	default String getHostSystemVersion() {
		return "UNKNOWN";
	}

	default Boolean isFollowingWorkflow(PlaceHoldRequestParameters parameters,
		String intendedWorkflow) {

		return Optional.ofNullable(parameters.getActiveWorkflow())
			.map(intendedWorkflow::equals)
			.orElse(false);
	}

	Mono<HostLmsItem> getItemByBarcode(String barcode);

}
