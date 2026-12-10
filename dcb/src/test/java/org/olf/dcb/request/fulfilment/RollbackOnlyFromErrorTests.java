package org.olf.dcb.request.fulfilment;

import static java.util.UUID.randomUUID;
import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.hasItem;
import static org.hamcrest.Matchers.is;
import static org.hamcrest.Matchers.not;
import static org.olf.dcb.core.model.PatronRequest.Status.CONFIRMED;
import static org.olf.dcb.core.model.PatronRequest.Status.REQUEST_PLACED_AT_SUPPLYING_AGENCY;
import static org.olf.dcb.request.fulfilment.PatronRequestService.ROLLBACK_ACTIONED;
import static org.olf.dcb.test.PublisherUtils.singleValueFrom;
import static org.olf.dcb.test.matchers.PatronRequestAuditMatchers.hasBriefDescription;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.olf.dcb.core.model.PatronRequest;
import org.olf.dcb.test.DcbTest;
import org.olf.dcb.test.PatronRequestsFixture;

import jakarta.inject.Inject;

@DcbTest
class RollbackOnlyFromErrorTests {
	@Inject
	private PatronRequestService patronRequestService;
	@Inject
	private PatronRequestsFixture patronRequestsFixture;

	@BeforeEach
	void beforeEach() {
		patronRequestsFixture.deleteAll();
	}

	// Refusal history forgives every refusal older than the newest "Rollback actioned." line
	@Test
	void shouldRecordNoRollbackOnARequestThatIsNotInError() {
		final var patronRequest = PatronRequest.builder()
			.id(randomUUID())
			.status(REQUEST_PLACED_AT_SUPPLYING_AGENCY)
			.previousStatus(CONFIRMED)
			.build();
		patronRequestsFixture.savePatronRequest(patronRequest);

		singleValueFrom(patronRequestService.initialiseRollback(patronRequest.getId(), "a.librarian"));

		assertThat(patronRequestsFixture.findAuditEntries(patronRequest), not(hasItem(hasBriefDescription(ROLLBACK_ACTIONED))));
		assertThat(patronRequestsFixture.findById(patronRequest.getId()).getStatus(), is(REQUEST_PLACED_AT_SUPPLYING_AGENCY));
	}
}
