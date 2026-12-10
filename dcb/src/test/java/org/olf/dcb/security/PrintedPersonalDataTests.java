package org.olf.dcb.security;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.allOf;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.not;

import java.util.List;
import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.olf.dcb.core.interaction.Patron;
import org.olf.dcb.core.model.PatronIdentity;
import org.olf.dcb.core.model.PatronRequest;
import org.olf.dcb.request.fulfilment.PlacePatronRequestCommand;
import org.olf.dcb.request.fulfilment.RequestWorkflowContext;

/**
 * What a record prints when it is formatted into a log line or a message: its identifiers, never
 * a barcode, a library system's patron id, a name, an address or free text the patron wrote.
 */
class PrintedPersonalDataTests {
	private static final String BARCODE = "B-61803";
	private static final String LOCAL_PATRON_ID = "LP-14142";
	private static final String NAME = "Westbrook, Avery";
	private static final String FREE_TEXT = "please hold for my sister";

	@Test
	void aPatronIdentityPrintsItsIdButNotItsBarcodeOrLocalId() {
		final var id = UUID.randomUUID();

		final var printed = PatronIdentity.builder()
			.id(id)
			.localId(LOCAL_PATRON_ID)
			.localBarcode(BARCODE)
			.localNames(NAME)
			.homeIdentity(true)
			.localPtype("15")
			.build()
			.toString();

		assertThat(printed, allOf(containsString(id.toString()), containsString("15"),
			not(containsString(BARCODE)), not(containsString(LOCAL_PATRON_ID)), not(containsString(NAME))));
	}

	@Test
	void aPatronRequestPrintsItsIdButNotItsDescription() {
		final var id = UUID.randomUUID();

		final var printed = PatronRequest.builder()
			.id(id)
			.description(FREE_TEXT)
			.build()
			.toString();

		assertThat(printed, allOf(containsString(id.toString()), not(containsString(FREE_TEXT))));
	}

	@Test
	void aLibrarySystemPatronPrintsItsSystemButNotWhoTheyAre() {
		final var printed = Patron.builder()
			.localId(List.of(LOCAL_PATRON_ID))
			.localNames(List.of(NAME))
			.localBarcodes(List.of(BARCODE))
			.uniqueIds(List.of(LOCAL_PATRON_ID + "@westbrook"))
			.city("Northfield")
			.postalCode("NF1 2AB")
			.state("North")
			.hostLmsCode("westbrook-lms")
			.localPatronType("15")
			.build()
			.toString();

		assertThat(printed, allOf(containsString("westbrook-lms"), containsString("15"),
			not(containsString(LOCAL_PATRON_ID)), not(containsString(NAME)), not(containsString(BARCODE)),
			not(containsString("Northfield")), not(containsString("NF1 2AB")), not(containsString("North,"))));
	}

	@Test
	void aPlaceRequestCommandPrintsWhatWasRequestedButNotByWhomOrTheirNotes() {
		final var bibClusterId = UUID.randomUUID();

		final var printed = PlacePatronRequestCommand.builder()
			.citation(PlacePatronRequestCommand.Citation.builder().bibClusterId(bibClusterId).build())
			.pickupLocation(PlacePatronRequestCommand.PickupLocation.builder().code("westbrook-main").build())
			.requestor(PlacePatronRequestCommand.Requestor.builder()
				.localId(LOCAL_PATRON_ID)
				.localSystemCode("westbrook-lms")
				.build())
			.description(FREE_TEXT)
			.requesterNote(NAME)
			.build()
			.toString();

		assertThat(printed, allOf(containsString(bibClusterId.toString()), containsString("westbrook-lms"),
			not(containsString(LOCAL_PATRON_ID)), not(containsString(FREE_TEXT)), not(containsString(NAME))));
	}

	@Test
	void aWorkflowContextPrintsTheRequestIdButNotThePatronOrItsMessages() {
		final var requestId = UUID.randomUUID();

		final var context = new RequestWorkflowContext()
			.setPatronRequest(PatronRequest.builder().id(requestId).description(FREE_TEXT).build())
			.setPatronVirtualIdentity(PatronIdentity.builder()
				.id(UUID.randomUUID())
				.localId(LOCAL_PATRON_ID)
				.localBarcode(BARCODE)
				.homeIdentity(false)
				.build());

		context.getWorkflowMessages().add("Home item checked out to virtual patron (b=" + BARCODE + ")");

		assertThat(context.toString(), allOf(containsString(requestId.toString()),
			not(containsString(BARCODE)), not(containsString(LOCAL_PATRON_ID)), not(containsString(FREE_TEXT))));
	}
}
