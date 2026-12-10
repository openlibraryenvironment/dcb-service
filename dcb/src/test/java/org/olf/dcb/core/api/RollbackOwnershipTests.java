package org.olf.dcb.core.api;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.is;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.olf.dcb.request.fulfilment.PatronRequestService;
import org.olf.dcb.request.bulk.BulkActionService;
import org.olf.dcb.request.workflow.StopRenewalsService;
import org.olf.dcb.request.review.FailedRequestReviewService;
import org.olf.dcb.request.workflow.ConfirmItemReturnedService;
import org.olf.dcb.request.workflow.ManualCleanupService;
import org.olf.dcb.request.workflow.RetryLenderCheckoutService;
import org.olf.dcb.security.AgencyClaims;
import org.olf.dcb.security.PatronRequestAccessGuard;
import org.olf.dcb.security.RoleNames;
import org.olf.dcb.security.StaffClients;
import org.olf.dcb.storage.PatronRequestRepository;
import org.olf.dcb.tracking.TrackingService;
import org.olf.dcb.security.StaffCallerKey;

import io.micronaut.http.HttpStatus;
import io.micronaut.http.exceptions.HttpStatusException;
import io.micronaut.security.authentication.Authentication;
import io.micronaut.security.authentication.ServerAuthentication;
import reactor.core.publisher.Mono;

/** Retry (roll back) for library staff goes through the same ownership check as clean up. */
class RollbackOwnershipTests {
	private static final UUID REQUEST_ID = UUID.randomUUID();

	private PatronRequestService patronRequestService;
	private PatronRequestAccessGuard accessGuard;
	private PatronRequestController controller;

	@BeforeEach
	void beforeEach() {
		patronRequestService = mock(PatronRequestService.class);
		accessGuard = mock(PatronRequestAccessGuard.class);

		when(patronRequestService.initialiseRollback(any(), anyString())).thenReturn(Mono.just(REQUEST_ID));

		controller = new PatronRequestController(patronRequestService,
			mock(ConfirmItemReturnedService.class), mock(RetryLenderCheckoutService.class),
			mock(PatronRequestRepository.class), accessGuard, mock(ManualCleanupService.class),
			mock(TrackingService.class), new StaffClients(List.of("dcb-admin")), mock(FailedRequestReviewService.class),
			mock(BulkActionService.class),
			mock(StopRenewalsService.class), new StaffActionRateLimiter(new StaffCallerKey()));
	}

	@Test
	void retriesARequestTheLibraryOwnsAndRecordsWhoDidIt() {
		final var librarian = librarian("AG_A");
		when(accessGuard.requireOwnership(REQUEST_ID, librarian)).thenReturn(Mono.just(REQUEST_ID));

		assertThat(controller.rollbackPatronRequest(REQUEST_ID, librarian).block(), is(REQUEST_ID));

		verify(patronRequestService).initialiseRollback(REQUEST_ID, "librarian");
	}

	@Test
	void refusesARequestTheLibraryDoesNotOwnWithoutTouchingIt() {
		final var librarian = librarian("AG_B");
		when(accessGuard.requireOwnership(REQUEST_ID, librarian)).thenReturn(Mono.error(
			new HttpStatusException(HttpStatus.FORBIDDEN, "Access denied: this request does not belong to your library.")));

		assertThrows(HttpStatusException.class, () -> controller.rollbackPatronRequest(REQUEST_ID, librarian).block());

		verify(patronRequestService, never()).initialiseRollback(any(), anyString());
	}

	private static Authentication librarian(String agencyCode) {
		return new ServerAuthentication("librarian", List.of(RoleNames.LIBRARY_ADMIN),
			Map.of(AgencyClaims.CODE, List.of(agencyCode), "iss", "https://idp.test.invalid", "sub", "librarian-0001"));
	}
}
