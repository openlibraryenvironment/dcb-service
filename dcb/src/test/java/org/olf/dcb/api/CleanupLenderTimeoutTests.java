package org.olf.dcb.api;

import static java.util.UUID.randomUUID;
import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.contains;
import static org.hamcrest.Matchers.hasItem;
import static org.hamcrest.Matchers.is;
import static org.hamcrest.Matchers.startsWith;
import static org.junit.jupiter.api.TestInstance.Lifecycle.PER_CLASS;
import static org.olf.dcb.core.model.WorkflowConstants.STANDARD_WORKFLOW;
import static org.olf.dcb.test.PublisherUtils.singleValueFrom;

import java.util.List;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.mockserver.client.MockServerClient;
import org.olf.dcb.core.interaction.sierra.SierraApiFixtureProvider;
import org.olf.dcb.core.interaction.sierra.SierraPatronsAPIFixture;
import org.olf.dcb.core.model.DataHostLms;
import org.olf.dcb.core.model.InactiveSupplierRequest;
import org.olf.dcb.core.model.PatronRequest;
import org.olf.dcb.core.model.PatronRequest.Status;
import org.olf.dcb.core.model.PatronRequestAudit;
import org.olf.dcb.core.model.SupplierRequest;
import org.olf.dcb.request.workflow.CleanupResult;
import org.olf.dcb.request.workflow.ManualCleanupService;
import org.olf.dcb.request.workflow.PatronRequestWorkflowService;
import org.olf.dcb.test.HostLmsFixture;
import org.olf.dcb.test.InactiveSupplierRequestsFixture;
import org.olf.dcb.test.PatronFixture;
import org.olf.dcb.test.PatronRequestsFixture;
import org.olf.dcb.test.SupplierRequestsFixture;

import io.micronaut.context.annotation.Property;
import jakarta.inject.Inject;
import services.k_int.interaction.sierra.SierraTestUtils;
import services.k_int.interaction.sierra.holds.SierraPatronHold;
import services.k_int.test.mockserver.MockServerMicronautTest;

// A short read timeout lets a delayed response stand in for a lender whose system never answered
@Property(name = "micronaut.http.client.read-timeout", value = "2s")
@MockServerMicronautTest
@TestInstance(PER_CLASS)
class CleanupLenderTimeoutTests {
	private static final String BORROWING_HOST_LMS_CODE = "cleanup-timeout-borrowing";
	private static final String SUPPLYING_HOST_LMS_CODE = "cleanup-timeout-supplying";
	private static final String BASE_URL = "https://cleanup-timeout-tests.com";
	private static final long WELL_PAST_THE_READ_TIMEOUT = 4000;

	@Inject
	private SierraApiFixtureProvider sierraApiFixtureProvider;
	@Inject
	private HostLmsFixture hostLmsFixture;
	@Inject
	private PatronFixture patronFixture;
	@Inject
	private PatronRequestsFixture patronRequestsFixture;
	@Inject
	private SupplierRequestsFixture supplierRequestsFixture;
	@Inject
	private InactiveSupplierRequestsFixture inactiveSupplierRequestsFixture;
	@Inject
	private ManualCleanupService manualCleanupService;
	@Inject
	private PatronRequestWorkflowService patronRequestWorkflowService;

	private SierraPatronsAPIFixture sierraPatronsAPIFixture;
	private DataHostLms borrowingHostLms;

	@BeforeAll
	void beforeAll(MockServerClient mockServerClient) {
		SierraTestUtils.mockFor(mockServerClient, BASE_URL)
			.setValidCredentials("cleanup-timeout-key", "cleanup-timeout-secret", "cleanup-timeout-token", 3600);

		hostLmsFixture.deleteAll();
		borrowingHostLms = hostLmsFixture.createSierraHostLms(BORROWING_HOST_LMS_CODE, "cleanup-timeout-key",
			"cleanup-timeout-secret", BASE_URL, "title");
		hostLmsFixture.createSierraHostLms(SUPPLYING_HOST_LMS_CODE, "cleanup-timeout-key",
			"cleanup-timeout-secret", BASE_URL, "title");

		sierraPatronsAPIFixture = sierraApiFixtureProvider.patrons(mockServerClient, null);
	}

	@BeforeEach
	void beforeEach() {
		inactiveSupplierRequestsFixture.deleteAll();
		supplierRequestsFixture.deleteAll();
		patronRequestsFixture.deleteAll();
		patronFixture.deleteAllPatrons();
	}

	@AfterAll
	void afterAll() {
		inactiveSupplierRequestsFixture.deleteAll();
		supplierRequestsFixture.deleteAll();
		patronRequestsFixture.deleteAll();
		patronFixture.deleteAllPatrons();
		hostLmsFixture.deleteAll();
	}

	@Test
	void staffCleanupFinalisesTheRequestWhenALenderDoesNotAnswerTheHoldDelete() {
		final var request = requestWithLenderHolds(Status.ERROR, "7101", "7102");

		final CleanupResult result = singleValueFrom(manualCleanupService.cleanup(request.getId(), true));

		assertThat(result.status(), is(Status.FINALISED));
		assertThat(result.complete(), is(false));
		assertThat(result.lenderHolds().holds().stream()
				.map(hold -> List.of(hold.localId(), hold.outcome().name(), String.valueOf(hold.reason())))
				.toList(),
			contains(List.of("7101", "FAILED", "REFUSED"), List.of("7102", "SUCCEEDED", "DELETED")));
		assertThat(auditMessages(request), hasItem(startsWith(
			"Delete supplier hold : Failed - %s did not delete hold 7101".formatted(SUPPLYING_HOST_LMS_CODE))));
	}

	@Test
	void automaticCleanupFinalisesTheRequestWhenALenderDoesNotAnswerTheHoldDelete() {
		final var request = requestWithLenderHolds(Status.COMPLETED, "7103", "7104");

		singleValueFrom(patronRequestWorkflowService.progressAll(patronRequestsFixture.findById(request.getId())));

		assertThat(patronRequestsFixture.findById(request.getId()).getStatus(), is(Status.FINALISED));
		assertThat(auditMessages(request), hasItem(startsWith(
			"Delete supplier hold : Failed - %s did not delete hold 7103".formatted(SUPPLYING_HOST_LMS_CODE))));
		sierraPatronsAPIFixture.verifyDeleteHoldRequestMade("7104");
	}

	// The active lender does not answer the delete in time; an earlier lender's hold is deleted after it
	private PatronRequest requestWithLenderHolds(Status status, String unansweredHold, String earlierHold) {
		final var patron = patronFixture.savePatron("home");
		final var identity = patronFixture.saveIdentityAndReturn(patron, borrowingHostLms,
			"patron-" + unansweredHold, true, "-", "home", null);

		final var request = patronRequestsFixture.savePatronRequest(PatronRequest.builder()
			.id(randomUUID())
			.patron(patron)
			.requestingIdentity(identity)
			.patronHostlmsCode(BORROWING_HOST_LMS_CODE)
			.activeWorkflow(STANDARD_WORKFLOW)
			.status(status)
			.previousStatus(Status.REQUEST_PLACED_AT_BORROWING_AGENCY)
			.build());

		supplierRequestsFixture.saveSupplierRequest(SupplierRequest.builder()
			.id(randomUUID())
			.patronRequest(request)
			.hostLmsCode(SUPPLYING_HOST_LMS_CODE)
			.localItemId("lender-item-" + unansweredHold)
			.localId(unansweredHold)
			.localStatus("PLACED")
			.isActive(true)
			.build());

		inactiveSupplierRequestsFixture.save(InactiveSupplierRequest.builder()
			.id(randomUUID())
			.patronRequest(request)
			.hostLmsCode(SUPPLYING_HOST_LMS_CODE)
			.localItemId("earlier-lender-item-" + earlierHold)
			.localId(earlierHold)
			.localStatus("PLACED")
			.build());

		sierraPatronsAPIFixture.mockGetHoldById(unansweredHold, SierraPatronHold.builder().id(unansweredHold).build());
		sierraPatronsAPIFixture.mockDeleteHoldDelayed(unansweredHold, WELL_PAST_THE_READ_TIMEOUT);
		sierraPatronsAPIFixture.mockGetHoldById(earlierHold, SierraPatronHold.builder().id(earlierHold).build());
		sierraPatronsAPIFixture.mockDeleteHold(earlierHold);

		return request;
	}

	private List<String> auditMessages(PatronRequest request) {
		return patronRequestsFixture.findAuditEntries(request).stream()
			.map(PatronRequestAudit::getBriefDescription)
			.toList();
	}
}
