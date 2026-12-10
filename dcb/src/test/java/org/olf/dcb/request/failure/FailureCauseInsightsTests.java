package org.olf.dcb.request.failure;

import static java.util.UUID.randomUUID;
import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.containsInAnyOrder;
import static org.hamcrest.Matchers.is;
import static org.olf.dcb.core.model.PatronRequest.Status.CONFIRMED;
import static org.olf.dcb.core.model.PatronRequest.Status.ERROR;
import static org.olf.dcb.test.PublisherUtils.singleValueFrom;

import java.util.Map;
import java.util.Optional;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.olf.dcb.core.model.PatronRequest;
import org.olf.dcb.request.fulfilment.PatronRequestAuditService;
import org.olf.dcb.test.DcbTest;
import org.olf.dcb.test.PatronRequestsFixture;

import jakarta.inject.Inject;

@DcbTest
class FailureCauseInsightsTests {
	private static final String LIMIT =
		"Polaris refused the hold: the patron has reached its request limit for this material type, or its patron type may not request it";

	@Inject
	private FailureCauseInsights insights;
	@Inject
	private PatronRequestsFixture patronRequestsFixture;
	@Inject
	private PatronRequestAuditService auditService;

	@BeforeEach
	void beforeEach() {
		patronRequestsFixture.deleteAll();
	}

	@Test
	void shouldCountRequestsInErrorByCauseAndLibrarySystem() {
		failed("WESTBROOK", "NORTHFIELD", LIMIT);
		failed("WESTBROOK", "NORTHFIELD", LIMIT);
		failed("WESTBROOK", "EASTGATE", "Read Timeout");
		patronRequestsFixture.savePatronRequest(PatronRequest.builder().id(randomUUID()).status(CONFIRMED).build());

		final var result = singleValueFrom(insights.causes(null, null, null, null));

		assertThat(result.counted(), is(3));
		assertThat(result.truncated(), is(false));
		assertThat(result.causes().stream()
				.map(count -> count.causeKey() + "/" + count.lenderSystem() + "=" + count.count()).toList(),
			containsInAnyOrder("polaris-request-limit/NORTHFIELD=2", "read-timeout-message/EASTGATE=1"));
		assertThat(result.causes().getFirst().code(), is(FailureCode.LIBRARY_LIMIT_REACHED));
	}

	private void failed(String borrower, String lender, String errorMessage) {
		final var patronRequest = PatronRequest.builder()
			.id(randomUUID())
			.status(ERROR)
			.errorMessage(errorMessage)
			.patronHostlmsCode(borrower)
			.localItemHostlmsCode(lender)
			.build();

		patronRequestsFixture.savePatronRequest(patronRequest);

		singleValueFrom(auditService.addAuditEntry(patronRequest, CONFIRMED, ERROR, Optional.of(errorMessage),
			Optional.of(Map.of())));
	}
}
