package org.olf.dcb.storage;

import static java.util.UUID.randomUUID;
import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.contains;
import static org.hamcrest.Matchers.is;
import static org.olf.dcb.core.model.PatronRequest.Status.CONFIRMED;
import static org.olf.dcb.core.model.PatronRequest.Status.LOANED;
import static org.olf.dcb.test.PublisherUtils.singleValueFrom;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.olf.dcb.core.api.serde.LentWithHoldsRow;
import org.olf.dcb.core.model.PatronRequest;
import org.olf.dcb.core.model.SupplierRequest;
import org.olf.dcb.test.DcbTest;
import org.olf.dcb.test.PatronRequestsFixture;
import org.olf.dcb.test.SupplierRequestsFixture;

import io.micronaut.data.model.Pageable;
import jakarta.inject.Inject;

@DcbTest
class LentWithHoldsWaitingTests {
	@Inject
	private PatronRequestRepository patronRequestRepository;
	@Inject
	private PatronRequestsFixture patronRequestsFixture;
	@Inject
	private SupplierRequestsFixture supplierRequestsFixture;

	@BeforeEach
	void beforeEach() {
		patronRequestsFixture.deleteAll();
	}

	@Test
	void shouldListOnlyTheLendersLoansWithHoldsWaitingMostHoldsFirst() {
		final var oneHold = lent(LOANED, "WESTBROOK", 1);
		final var threeHolds = lent(LOANED, "WESTBROOK", 3);
		lent(LOANED, "WESTBROOK", 0);
		lent(CONFIRMED, "WESTBROOK", 2);
		lent(LOANED, "NORTHFIELD", 5);

		final var page = singleValueFrom(patronRequestRepository.findLentWithHoldsWaiting("WESTBROOK", Pageable.from(0, 100)));

		assertThat(page.getContent().stream().map(LentWithHoldsRow::id).toList(), contains(threeHolds.getId(), oneHold.getId()));
		assertThat(page.getTotalSize(), is(2L));
		assertThat(page.getContent().getFirst().holdCount(), is(3));
	}

	@Test
	void shouldPage() {
		for (int i = 0; i < 3; i++) {
			lent(LOANED, "WESTBROOK", 1);
		}

		final var page = singleValueFrom(patronRequestRepository.findLentWithHoldsWaiting(null, Pageable.from(1, 2)));

		assertThat(page.getContent().size(), is(1));
		assertThat(page.getTotalSize(), is(3L));
	}

	private PatronRequest lent(PatronRequest.Status status, String lender, int holdCount) {
		final var patronRequest = PatronRequest.builder().id(randomUUID()).status(status).build();
		patronRequestsFixture.savePatronRequest(patronRequest);

		supplierRequestsFixture.saveSupplierRequest(SupplierRequest.builder()
			.id(randomUUID())
			.patronRequest(patronRequest)
			.localItemId("item-" + randomUUID())
			.localBibId("bib")
			.hostLmsCode("LENDER-LMS")
			.localAgency(lender)
			.localHoldCount(holdCount)
			.isActive(true)
			.build());

		return patronRequest;
	}
}
