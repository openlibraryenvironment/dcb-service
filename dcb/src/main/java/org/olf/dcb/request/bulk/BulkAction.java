package org.olf.dcb.request.bulk;

/** What a bulk action does to each request; each is the same action staff can take on one request. */
public enum BulkAction {
	REVIEW,
	/**
	 * Review, then clean up where that is recommended. A request to wait is left alone, and one the review
	 * would retry is only reported: a retry is taken from the request, where the review shows what it will do.
	 */
	RECOMMENDED,
	CLEANUP,
	CHECK_FOR_UPDATES,
	RETRY_LENDER_CHECKOUT,
	CONFIRM_RETURNED,
	/** As the lending library: stop the patron renewing a copy it lent. */
	STOP_RENEWALS,
	MARK_REVIEWED
}
