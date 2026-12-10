package org.olf.dcb.request.failure;

/**
 * Why a request failed, in the fixed vocabulary a patron-facing service may see. New values are a
 * contract change for the discovery service.
 */
public enum FailureCode {
	LIBRARY_LIMIT_REACHED("Your library's limit on requests for this kind of item has been reached. Please contact your library."),
	LIBRARY_SYSTEM_UNAVAILABLE("A library's system could not be reached while this request was being placed. Library staff can see the request and will follow it up."),
	LENDER_UNABLE_TO_SUPPLY("The library that was going to lend this item could not supply it."),
	NOT_AVAILABLE("No library could supply this item."),
	OTHER("This request could not be completed. Please contact your library.");

	private final String patronMessage;

	FailureCode(String patronMessage) {
		this.patronMessage = patronMessage;
	}

	/** Plain English for a patron, carrying no library system detail; a discovery service may translate by code. */
	public String patronMessage() {
		return patronMessage;
	}
}
