package org.olf.dcb.core.model;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.is;
import static org.hamcrest.Matchers.nullValue;
import static org.olf.dcb.core.interaction.HostLmsItem.ITEM_AVAILABLE;
import static org.olf.dcb.core.interaction.HostLmsItem.ITEM_LOANED;
import static org.olf.dcb.core.model.WorkflowConstants.PICKUP_ANYWHERE_WORKFLOW;
import static org.olf.dcb.core.model.WorkflowConstants.STANDARD_WORKFLOW;

import org.junit.jupiter.api.Test;

class PatronRequestTests {
	@Test
	void aLoanedBorrowerItemInPickupAnywhereIsALoanAtThePatronsLibrary() {
		final var patronRequest = requestUsing(PICKUP_ANYWHERE_WORKFLOW);

		patronRequest.recordLocalItemStatus(ITEM_LOANED);

		assertThat(patronRequest.getLocalItemStatus(), is(ITEM_LOANED));
		assertThat(patronRequest.getLoanedAtPatronLibrary(), is(true));
	}

	@Test
	void aLoanedBorrowerItemInAnotherWorkflowIsNotRecordedAsALoanAtThePatronsLibrary() {
		final var patronRequest = requestUsing(STANDARD_WORKFLOW);

		patronRequest.recordLocalItemStatus(ITEM_LOANED);

		assertThat(patronRequest.getLocalItemStatus(), is(ITEM_LOANED));
		assertThat(patronRequest.getLoanedAtPatronLibrary(), is(nullValue()));
	}

	@Test
	void aLaterStatusDoesNotClearALoanAtThePatronsLibrary() {
		final var patronRequest = requestUsing(PICKUP_ANYWHERE_WORKFLOW);

		patronRequest.recordLocalItemStatus(ITEM_LOANED);
		patronRequest.recordLocalItemStatus(ITEM_AVAILABLE);

		assertThat(patronRequest.getLocalItemStatus(), is(ITEM_AVAILABLE));
		assertThat(patronRequest.getLoanedAtPatronLibrary(), is(true));
	}

	@Test
	void anAvailableBorrowerItemIsNotALoanAtThePatronsLibrary() {
		final var patronRequest = requestUsing(PICKUP_ANYWHERE_WORKFLOW);

		patronRequest.recordLocalItemStatus(ITEM_AVAILABLE);

		assertThat(patronRequest.getLoanedAtPatronLibrary(), is(nullValue()));
	}

	private static PatronRequest requestUsing(String workflow) {
		return PatronRequest.builder()
			.activeWorkflow(workflow)
			.build();
	}
}
