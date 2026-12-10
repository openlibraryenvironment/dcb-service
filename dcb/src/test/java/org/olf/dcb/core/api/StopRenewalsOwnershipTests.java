package org.olf.dcb.core.api;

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

import org.junit.jupiter.api.Test;
import org.olf.dcb.request.bulk.BulkActionService;
import org.olf.dcb.request.fulfilment.PatronRequestService;
import org.olf.dcb.request.review.FailedRequestReviewService;
import org.olf.dcb.request.workflow.ConfirmItemReturnedService;
import org.olf.dcb.request.workflow.ManualCleanupService;
import org.olf.dcb.request.workflow.RetryLenderCheckoutService;
import org.olf.dcb.request.workflow.StopRenewalsService;
import org.olf.dcb.security.AgencyClaims;
import org.olf.dcb.security.PatronRequestAccessGuard;
import org.olf.dcb.security.RoleNames;
import org.olf.dcb.security.StaffClients;
import org.olf.dcb.storage.PatronRequestRepository;
import org.olf.dcb.tracking.TrackingService;
import org.olf.dcb.security.StaffCallerKey;

import io.micronaut.http.HttpStatus;
import io.micronaut.http.exceptions.HttpStatusException;
import io.micronaut.security.authentication.ServerAuthentication;
import reactor.core.publisher.Mono;

class StopRenewalsOwnershipTests {
	@Test
	void refusesAnotherLibrarysRequestBeforeReadingIt() {
		final var requestId = UUID.randomUUID();
		final var accessGuard = mock(PatronRequestAccessGuard.class);
		final var stopRenewalsService = mock(StopRenewalsService.class);

		final var controller = new PatronRequestController(mock(PatronRequestService.class),
			mock(ConfirmItemReturnedService.class), mock(RetryLenderCheckoutService.class),
			mock(PatronRequestRepository.class), accessGuard, mock(ManualCleanupService.class),
			mock(TrackingService.class), new StaffClients(List.of("dcb-admin")), mock(FailedRequestReviewService.class),
			mock(BulkActionService.class), stopRenewalsService, new StaffActionRateLimiter(new StaffCallerKey()));

		final var librarian = new ServerAuthentication("librarian", List.of(RoleNames.LIBRARY_ADMIN),
			Map.of(AgencyClaims.CODE, List.of("AG_B"), "iss", "https://idp.test.invalid", "sub", "librarian-0001"));

		when(accessGuard.requireOwnership(requestId, librarian)).thenReturn(Mono.error(
			new HttpStatusException(HttpStatus.FORBIDDEN, "Access denied: this request does not belong to your library.")));

		assertThrows(HttpStatusException.class, () -> controller.stopRenewals(requestId, librarian).block());

		verify(stopRenewalsService, never()).stop(any(), any(), anyString());
	}
}
