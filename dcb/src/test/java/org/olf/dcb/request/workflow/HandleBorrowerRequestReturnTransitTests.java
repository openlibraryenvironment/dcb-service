package org.olf.dcb.request.workflow;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.is;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.olf.dcb.core.model.WorkflowConstants.PICKUP_ANYWHERE_WORKFLOW;

import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.olf.dcb.core.HostLmsService;
import org.olf.dcb.core.interaction.CheckInItemCommand;
import org.olf.dcb.core.interaction.HostLmsClient;
import org.olf.dcb.core.interaction.HostLmsItem;
import org.olf.dcb.core.model.PatronRequest;
import org.olf.dcb.core.model.PatronRequestAudit;
import org.olf.dcb.core.model.SupplierRequest;
import org.olf.dcb.request.fulfilment.PatronRequestAuditService;
import org.olf.dcb.request.fulfilment.RequestWorkflowContext;
import org.olf.dcb.request.lifecycle.SupplierReturnExpectedNotifier;
import reactor.core.publisher.Mono;
import reactor.test.StepVerifier;

class HandleBorrowerRequestReturnTransitTests {
	@Test
	void notifiesSupplierAndMovesStandardRequestToReturnTransit() {
		final var dependencies = dependencies();
		final var context = standardContext();
		when(dependencies.notifier().notifyExpectedReturn(context))
			.thenReturn(Mono.just(context));

		StepVerifier.create(dependencies.transition().attempt(context))
			.expectNext(context)
			.verifyComplete();

		assertThat(context.getPatronRequest().getStatus(),
			is(PatronRequest.Status.RETURN_TRANSIT));
		assertThat(dependencies.transition().isApplicableFor(context), is(false));
		verify(dependencies.notifier()).notifyExpectedReturn(context);
		verifyNoInteractions(dependencies.hostLmsService());
	}

	@Test
	void propagatesSupplierNotificationFailure() {
		final var dependencies = dependencies();
		final var context = standardContext();
		final var failure = new IllegalStateException("supplier unavailable");
		when(dependencies.notifier().notifyExpectedReturn(context))
			.thenReturn(Mono.error(failure));

		StepVerifier.create(dependencies.transition().attempt(context))
			.expectErrorMatches(error -> error == failure)
			.verify();

		verify(dependencies.notifier()).notifyExpectedReturn(context);
	}

	@Test
	void standardApplicabilityRequiresLoanedAndReturnedItemEvidence() {
		final var transition = dependencies().transition();
		final var context = standardContext();

		assertThat(transition.isApplicableFor(context), is(true));
		context.getPatronRequest().setLocalItemStatus("LOANED");
		assertThat(transition.isApplicableFor(context), is(false));
		context.getPatronRequest().setLocalItemStatus(HostLmsItem.ITEM_AVAILABLE);
		assertThat(transition.isApplicableFor(context), is(true));
		context.getPatronRequest().setStatus(PatronRequest.Status.COMPLETED);
		assertThat(transition.isApplicableFor(context), is(false));
	}

	@Test
	void pickupAnywhereChecksInAtBorrowerWithoutNotifyingSupplier() {
		final var dependencies = dependencies();
		// Returned at the pickup library, the only way this transition is reached without DCB's loan at the borrower
		final var context = pickupAnywhereContext();
		final var hostLmsClient = mock(HostLmsClient.class);
		when(dependencies.hostLmsService().getClientFor("borrower-host"))
			.thenReturn(Mono.just(hostLmsClient));
		when(hostLmsClient.checkInItem(any(CheckInItemCommand.class)))
			.thenReturn(Mono.empty());

		StepVerifier.create(dependencies.transition().attempt(context))
			.expectNext(context)
			.verifyComplete();

		assertThat(context.getPatronRequest().getStatus(),
			is(PatronRequest.Status.RETURN_TRANSIT));
		verify(hostLmsClient).checkInItem(any(CheckInItemCommand.class));
		verify(dependencies.notifier(), never()).notifyExpectedReturn(any());
	}

	@Test
	void walkUpReturnChecksInAtTheBorrowerAndNotifiesTheSupplier() {
		final var dependencies = dependencies();
		final var context = walkUpContext();
		final var hostLmsClient = mock(HostLmsClient.class);
		when(dependencies.hostLmsService().getClientFor("borrower-host"))
			.thenReturn(Mono.just(hostLmsClient));
		when(hostLmsClient.checkInItem(any(CheckInItemCommand.class)))
			.thenReturn(Mono.just("OK"));
		when(dependencies.notifier().notifyExpectedReturn(context))
			.thenReturn(Mono.just(context));

		assertThat(dependencies.transition().isApplicableFor(context), is(true));

		StepVerifier.create(dependencies.transition().attempt(context))
			.expectNext(context)
			.verifyComplete();

		// The walk-up checkout recorded a loan in the patron's own library too; nobody there
		// ever handles the book, so the return is recorded there as well
		verify(hostLmsClient).checkInItem(any(CheckInItemCommand.class));
		verify(dependencies.notifier()).notifyExpectedReturn(context);
		assertThat(context.getPatronRequest().getStatus(),
			is(PatronRequest.Status.RETURN_TRANSIT));
	}

	@Test
	void walkUpIsReturnedOnlyWhenTheSupplierHasTheItemBack() {
		final var transition = dependencies().transition();
		final var context = walkUpContext();

		// The borrower's virtual item reads available whenever the mirrored checkout failed
		context.getPatronRequest().setLocalItemStatus(HostLmsItem.ITEM_AVAILABLE);
		context.getSupplierRequest().setLocalItemStatus(HostLmsItem.ITEM_LOANED);

		assertThat(transition.isApplicableFor(context), is(false));
	}

	@Test
	void pickupAnywhereIsReturnedOnlyWhenThePickupLibraryHasTheItemBack() {
		final var transition = dependencies().transition();
		final var context = pickupAnywhereContext();

		// The borrower's virtual item reads available whenever the mirrored checkout failed
		context.getPatronRequest().setLocalItemStatus(HostLmsItem.ITEM_AVAILABLE);
		context.getPatronRequest().setPickupItemStatus(HostLmsItem.ITEM_LOANED);
		assertThat(transition.isApplicableFor(context), is(false));

		context.getPatronRequest().setPickupItemStatus(HostLmsItem.ITEM_AVAILABLE);
		assertThat(transition.isApplicableFor(context), is(true));
	}

	@Test
	void aFailedCheckInAtTheBorrowerFlagsTheRequestForAttention() {
		final var dependencies = dependencies();
		final var context = pickupAnywhereContext();
		final var hostLmsClient = mock(HostLmsClient.class);
		when(dependencies.hostLmsService().getClientFor("borrower-host"))
			.thenReturn(Mono.just(hostLmsClient));
		when(hostLmsClient.checkInItem(any(CheckInItemCommand.class)))
			.thenReturn(Mono.error(new IllegalStateException("bundle host is on loan")));
		when(dependencies.auditService().addAuditEntry(any(PatronRequest.class), anyString()))
			.thenReturn(Mono.just(new PatronRequestAudit()));

		StepVerifier.create(dependencies.transition().attempt(context))
			.expectNext(context)
			.verifyComplete();

		assertThat(context.getPatronRequest().getNeedsAttention(), is(true));
		verify(dependencies.auditService()).addAuditEntry(context.getPatronRequest(),
			"Check-in at borrowing library failed: bundle host is on loan");
	}

	@Test
	void pickupAnywhereIsReturnedAtThePatronsLibraryOnceDcbLentItThere() {
		final var transition = dependencies().transition();
		final var context = pickupAnywhereContext();
		context.getPatronRequest().setPickupItemStatus(HostLmsItem.ITEM_LOANED);
		context.getPatronRequest().setLoanedAtPatronLibrary(true);

		context.getPatronRequest().setLocalItemStatus(HostLmsItem.ITEM_AVAILABLE);
		assertThat(transition.isApplicableFor(context), is(true));

		context.getPatronRequest().setLocalItemStatus(HostLmsItem.ITEM_TRANSIT);
		assertThat(transition.isApplicableFor(context), is(true));
	}

	@Test
	void theBorrowersItemReadingAvailableIsNotAReturnUnlessDcbLentItThere() {
		final var transition = dependencies().transition();
		final var context = pickupAnywhereContext();
		context.getPatronRequest().setPickupItemStatus(HostLmsItem.ITEM_LOANED);
		context.getPatronRequest().setLocalItemStatus(HostLmsItem.ITEM_AVAILABLE);

		context.getPatronRequest().setLoanedAtPatronLibrary(false);
		assertThat(transition.isApplicableFor(context), is(false));

		context.getPatronRequest().setLoanedAtPatronLibrary(null);
		assertThat(transition.isApplicableFor(context), is(false));
	}

	@Test
	void aReturnAtThePatronsLibraryIsCheckedInAtThePickupLibrary() {
		final var dependencies = dependencies();
		final var context = returnedAtThePatronsLibrary();
		final var pickupClient = mock(HostLmsClient.class);
		when(dependencies.hostLmsService().getClientFor("pickup-host")).thenReturn(Mono.just(pickupClient));
		when(pickupClient.checkInItem(any(CheckInItemCommand.class))).thenReturn(Mono.just("OK"));

		StepVerifier.create(dependencies.transition().attempt(context))
			.expectNext(context)
			.verifyComplete();

		final var command = ArgumentCaptor.forClass(CheckInItemCommand.class);
		verify(pickupClient).checkInItem(command.capture());
		assertThat(command.getValue().getItemId(), is("pickup-item"));
		assertThat(command.getValue().getLocalRequestId(), is("pickup-request"));
		assertThat(command.getValue().getItemBarcode(), is("supplier-barcode"));
		verify(dependencies.hostLmsService(), never()).getClientFor("borrower-host");
		assertThat(context.getPatronRequest().getStatus(), is(PatronRequest.Status.RETURN_TRANSIT));
	}

	@Test
	void aFailedCheckInAtThePickupLibraryFlagsTheRequestForAttention() {
		final var dependencies = dependencies();
		final var context = returnedAtThePatronsLibrary();
		final var pickupClient = mock(HostLmsClient.class);
		when(dependencies.hostLmsService().getClientFor("pickup-host")).thenReturn(Mono.just(pickupClient));
		when(pickupClient.checkInItem(any(CheckInItemCommand.class)))
			.thenReturn(Mono.error(new IllegalStateException("item is not checked out")));
		when(dependencies.auditService().addAuditEntry(any(PatronRequest.class), anyString()))
			.thenReturn(Mono.just(new PatronRequestAudit()));

		StepVerifier.create(dependencies.transition().attempt(context))
			.expectNext(context)
			.verifyComplete();

		assertThat(context.getPatronRequest().getNeedsAttention(), is(true));
		verify(dependencies.auditService()).addAuditEntry(context.getPatronRequest(),
			"Check-in at pickup library failed: item is not checked out");
	}

	@Test
	void aReturnAtThePickupLibraryIsStillCheckedInAtTheBorrower() {
		final var dependencies = dependencies();
		final var context = pickupAnywhereContext();
		context.getPatronRequest().setLoanedAtPatronLibrary(true);
		context.getPatronRequest().setLocalItemStatus(HostLmsItem.ITEM_AVAILABLE);
		final var borrowerClient = mock(HostLmsClient.class);
		when(dependencies.hostLmsService().getClientFor("borrower-host")).thenReturn(Mono.just(borrowerClient));
		when(borrowerClient.checkInItem(any(CheckInItemCommand.class))).thenReturn(Mono.just("OK"));

		StepVerifier.create(dependencies.transition().attempt(context))
			.expectNext(context)
			.verifyComplete();

		verify(borrowerClient).checkInItem(any(CheckInItemCommand.class));
		verify(dependencies.hostLmsService(), never()).getClientFor("pickup-host");
	}

	private static RequestWorkflowContext returnedAtThePatronsLibrary() {
		final var context = pickupAnywhereContext();
		context.getPatronRequest().setPickupItemStatus(HostLmsItem.ITEM_LOANED);
		context.getPatronRequest().setLoanedAtPatronLibrary(true);
		context.getPatronRequest().setLocalItemStatus(HostLmsItem.ITEM_AVAILABLE);
		context.getPatronRequest().setPickupItemId("pickup-item");
		context.getPatronRequest().setPickupRequestId("pickup-request");
		context.setPickupSystemCode("pickup-host");
		return context;
	}

	private static RequestWorkflowContext pickupAnywhereContext() {
		final var context = standardContext();
		context.getPatronRequest().setActiveWorkflow(PICKUP_ANYWHERE_WORKFLOW);
		context.getPatronRequest().setPickupItemStatus(HostLmsItem.ITEM_AVAILABLE);
		context.setPatronSystemCode("borrower-host");
		return context;
	}

	private static RequestWorkflowContext walkUpContext() {
		final var context = standardContext();
		context.getPatronRequest().setIsExpeditedCheckout(true);
		context.getPatronRequest().setActiveWorkflow("RET-EXP");
		context.getPatronRequest().setLocalItemStatus(HostLmsItem.ITEM_LOANED);
		context.getSupplierRequest().setLocalItemStatus(HostLmsItem.ITEM_AVAILABLE);
		context.setPatronSystemCode("borrower-host");
		return context;
	}

	private static RequestWorkflowContext standardContext() {
		final var patronRequest = PatronRequest.builder()
			.status(PatronRequest.Status.LOANED)
			.localRequestId("borrower-request")
			.localItemId("borrower-item")
			.localItemStatus(HostLmsItem.ITEM_TRANSIT)
			.build();
		final var supplierRequest = SupplierRequest.builder()
			.localItemBarcode("supplier-barcode")
			.build();
		return new RequestWorkflowContext()
			.setPatronRequest(patronRequest)
			.setSupplierRequest(supplierRequest);
	}

	private static Dependencies dependencies() {
		final var hostLmsService = mock(HostLmsService.class);
		final var notifier = mock(SupplierReturnExpectedNotifier.class);
		final var auditService = mock(PatronRequestAuditService.class);
		return new Dependencies(
			hostLmsService,
			notifier,
			auditService,
			new HandleBorrowerRequestReturnTransit(
				hostLmsService,
				auditService,
				notifier));
	}

	private record Dependencies(
		HostLmsService hostLmsService,
		SupplierReturnExpectedNotifier notifier,
		PatronRequestAuditService auditService,
		HandleBorrowerRequestReturnTransit transition) {
	}
}
