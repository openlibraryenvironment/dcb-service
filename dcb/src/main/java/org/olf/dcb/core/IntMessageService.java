package org.olf.dcb.core;

import java.util.Map;

import jakarta.inject.Singleton;
import lombok.extern.slf4j.Slf4j;

@Slf4j
@Singleton
public class IntMessageService {
	private static final Map<String,String> mappings = Map.ofEntries(
		Map.entry("UNKNOWN_PICKUP_LOCATION_CODE", "There has been an error in selecting the pickup location. Please try again or select a different pickup location. If this error persists, please notify your library."),
		Map.entry("UNKNOWN_PICKUP_LOCATION_AGENCY", "The selected pickup location is not associated with a valid agency. Please try again or select a different pickup location. If this error persists, please notify your library."),
		Map.entry("PICKUP_LOCATION_AGENCY_NOT_PARTICIPATING", "The library of the selected pickup location does not participate in the borrowing program. Please select a different pickup location."),
		Map.entry("DUPLICATE_REQUEST_ATTEMPT", "Sorry. It appears that you have already requested this item. If you think this is a mistake, please see library staff for assistance."),
		Map.entry("PATRON_NOT_FOUND", "A borrower account could not be found using the information provided."),
		Map.entry("INVALID_PATRON_BARCODE", "The barcode provided is invalid."),
		Map.entry("PATRON_INELIGIBLE", "This borrower account is ineligible for requesting."),
		Map.entry("PATRON_BLOCKED", "This borrower account is unable to place requests at this time. Please contact your library for additional information."),
		Map.entry("PATRON_DELETED", "This borrower account appears to be linked to a patron that has been deleted in your library's system. Please contact your library for additional information."),
		Map.entry("PATRON_EXPIRED", "This borrower account appears to have expired. Please contact your library for additional information."),
		Map.entry("PATRON_INACTIVE", "This borrower account is inactive and unable to borrow. Please contact your library for additional information."),
		Map.entry("PATRON_AGENCY_NOT_PARTICIPATING_IN_BORROWING", "Your library does not participate in the borrowing program. Please contact your library for additional information."),
		Map.entry("PATRON_TYPE_NOT_MAPPED", "This borrower account type is not recognized. Please contact your library for assistance."),
		Map.entry("LOCAL_PATRON_TYPE_IS_NON_NUMERIC", "This borrower account has an invalid patron type. Please contact your library for assistance."),
		Map.entry("PATRON_NOT_ASSOCIATED_WITH_AGENCY", "We are unable to determine your home library using the information provided. Please contact your library for assistance."),
		Map.entry("UNKNOWN_BORROWING_HOST_LMS", "There has been an error validating your borrower information. Please wait a few minutes and try again. If this problem persists, please contact your library for assistance."),
		Map.entry("NO_ITEM_SELECTABLE_FOR_REQUEST", "We're sorry, we were unable to locate an available item"),
		Map.entry("REQUESTED_VOLUME_NOT_FOUND", "We couldn't find a copy of the volume you asked for. Try requesting the title without choosing a volume, or contact your library staff for help."),
		Map.entry("CLUSTER_RECORD_NOT_FOUND", "we're sorry, we were unable to find the title being requested. Please re-enter your search. If you believe you have reached this message in error, please reach out to your library for assistance."),
		Map.entry("EXCEEDS_GLOBAL_LIMIT", "Your account has exceeded the maximum global limit for consortial requests"),
		Map.entry("EXCEEDS_AGENCY_LIMIT", "You have reached the number of active requests your library allows. Please wait for a current request to finish, or contact your library."),
		Map.entry("PATRON_HOLD_LIMIT_REACHED", "You have reached the maximum number of holds allowed on your account. Please cancel an existing hold, or contact your library for additional information."),
		Map.entry("PREFLIGHT_CHECKS_TIMED_OUT", "We could not finish checking this request in time. Please try again in a few minutes."),
		Map.entry("PATRON_STATUS_UNCHECKED", "We couldn't check your library account just now, so your request has not been placed. Please try again in a few minutes. If this keeps happening, contact your library: they can check your account."),
		Map.entry("REQUEST_LIMITS_UNCHECKED", "We are unable to check your request limits at the moment. Please try again later, or contact your library if this persists."),
		Map.entry("WALK_UP_SAME_LIBRARY", "This borrower belongs to this library. Check the item out to them in your own system rather than through a walk-up."),
		Map.entry("WALK_UP_SAME_SYSTEM", "This borrower's library is on the same library system as this item. Check the item out to them in that system rather than through a walk-up."),
		Map.entry("WALK_UP_ITEM_AGENCY_MISMATCH", "This library is not on the library system named for the item. Check the library and system selected."),
		Map.entry("WALK_UP_LIBRARY_REQUIRED", "We could not tell which library you belong to, so this item cannot be checked out here. Please ask library staff."),
		Map.entry("WALK_UP_PICKUP_ELSEWHERE", "A walk-up is collected at the library that holds the item. Choose a pickup location at this library."),
		Map.entry("ITEM_NOT_FOUND", "No item with that barcode was found. Check the barcode and try again."),
		Map.entry("ITEM_NOT_AVAILABLE", "This item is not available to lend at the moment, for example because it is already on loan or on hold."),
		Map.entry("WALK_UP_ITEM_ALREADY_REQUESTED", "This item is already part of a request that is still in progress. Finish or cancel that request before lending the item again."),
		Map.entry("SUPPLIER_CANNOT_SUPPLY", "The library that holds the chosen copy cannot supply it at the moment, because of a problem with its setup. Choose another copy, or ask that library to check its DCB configuration."),
		Map.entry("ITEM_NOT_IN_SHARED_INDEX", "This item's record is not in the shared catalogue yet, so it cannot be lent through a walk-up."),
		Map.entry("CLUSTER_DELETED", "This item's catalogue entry has been removed, so it cannot be lent through a walk-up.")
	);

	public String getMessage(String code) {
		return mappings.get(code);
	}
}
