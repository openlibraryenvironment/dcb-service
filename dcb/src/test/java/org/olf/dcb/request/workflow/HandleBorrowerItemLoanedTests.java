package org.olf.dcb.request.workflow;

import jakarta.inject.Inject;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.olf.dcb.core.model.*;
import org.olf.dcb.request.fulfilment.RequestWorkflowContext;
import services.k_int.test.mockserver.MockServerMicronautTest;

import static java.util.UUID.randomUUID;
import static org.hamcrest.CoreMatchers.*;
import static org.hamcrest.MatcherAssert.assertThat;
import static org.junit.jupiter.api.TestInstance.Lifecycle.PER_CLASS;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyMap;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.olf.dcb.core.interaction.HostLmsItem.*;
import static org.olf.dcb.core.model.PatronRequest.Status.*;
import static org.olf.dcb.test.PublisherUtils.singleValueFrom;

import org.olf.dcb.core.HostLmsService;
import org.olf.dcb.core.interaction.CheckoutItemCommand;
import org.olf.dcb.core.interaction.HostLmsClient;
import org.olf.dcb.request.fulfilment.PatronRequestAuditService;
import org.olf.dcb.storage.PatronRequestRepository;
import org.olf.dcb.test.PatronRequestsFixture;
import reactor.core.publisher.Mono;

@MockServerMicronautTest
@TestInstance(PER_CLASS)
class HandleBorrowerItemLoanedTests {
	@Inject
	private HandleBorrowerItemLoaned handleBorrowerItemLoaned;

	@Inject
	private PatronRequestAuditService patronRequestAuditService;

	@Inject
	private PatronRequestsFixture patronRequestsFixture;

	@Test
	void shouldBeApplicableForLocalItemStatusLoaned() {
		// Arrange
		final var patronRequest = PatronRequest.builder()
			.id(randomUUID())
			.status(READY_FOR_PICKUP)
			.localItemStatus(ITEM_LOANED)
			.build();

		final var ctx = new RequestWorkflowContext();
		ctx.setPatronRequest(patronRequest);

		// Act
		final var applicable = handleBorrowerItemLoaned.isApplicableFor(ctx);

		// Assert
		assertThat("Should be applicable for local item status loaned",
			applicable, is(true));
	}

	@Test
	void shouldBeApplicableForPickupItemStatusLoaned() {
		// Arrange
		final var patronRequest = PatronRequest.builder()
			.id(randomUUID())
			.status(READY_FOR_PICKUP)
			.pickupItemStatus(ITEM_LOANED)
			.build();

		final var ctx = new RequestWorkflowContext();
		ctx.setPatronRequest(patronRequest);

		// Act
		final var applicable = handleBorrowerItemLoaned.isApplicableFor(ctx);

		// Assert
		assertThat("Should be applicable for pickup item status loaned",
			applicable, is(true));
	}

	@Test
	void shouldNotBeApplicableForItemStatusesOtherThanLoaned() {
		// Arrange
		final var patronRequest = PatronRequest.builder()
			.id(randomUUID())
			.status(READY_FOR_PICKUP)
			.pickupItemStatus(ITEM_RECEIVED)
			.localItemStatus(ITEM_ON_HOLDSHELF)
			.build();

		final var ctx = new RequestWorkflowContext();
		ctx.setPatronRequest(patronRequest);

		// Act
		final var applicable = handleBorrowerItemLoaned.isApplicableFor(ctx);

		// Assert
		assertThat("Should not be applicable for any other item status than loaned",
			applicable, is(false));
	}

	@Test
	void declarativeSupplierDoesNotRequireVirtualPatronCheckout() {
		final var repository = mock(PatronRequestRepository.class);
		final var hostLmsService = mock(HostLmsService.class);
		final var auditService = mock(PatronRequestAuditService.class);
		final var transition = new HandleBorrowerItemLoaned(
			repository, hostLmsService, auditService, mock(BorrowerCheckoutRefusedAlarm.class));
		final var patronRequest = PatronRequest.builder()
			.id(randomUUID())
			.status(READY_FOR_PICKUP)
			.localItemStatus(ITEM_LOANED)
			.build();
		final var context = new RequestWorkflowContext()
			.setPatronRequest(patronRequest)
			.setSupplierRequest(SupplierRequest.builder()
				.id(randomUUID())
				.protocol("ncip-v202")
				.build());
		when(repository.saveOrUpdate(any())).thenReturn(Mono.just(patronRequest));

		final var updated = singleValueFrom(transition.attempt(context));

		assertThat(updated.getPatronRequest().getStatus(), is(LOANED));
		assertThat(updated.getWorkflowMessages(), hasItem(
			"Skipped supplier-side virtual patron checkout for declarative supplier request"));
		verifyNoInteractions(hostLmsService, auditService);
	}

	@Test
	void aLoanTheSupplierRefusesFlagsTheRequestForAttention() {
		final var repository = mock(PatronRequestRepository.class);
		final var hostLmsService = mock(HostLmsService.class);
		final var auditService = mock(PatronRequestAuditService.class);
		final var supplier = mock(HostLmsClient.class);
		final var transition = new HandleBorrowerItemLoaned(repository, hostLmsService, auditService, mock(BorrowerCheckoutRefusedAlarm.class));
		final var context = supplierLoanContext("[V-1234]");
		when(hostLmsService.getClientFor("lender-host")).thenReturn(Mono.just(supplier));
		when(supplier.reflectPatronLoanAtSupplier()).thenReturn(true);
		when(supplier.checkOutItemToPatron(any(CheckoutItemCommand.class)))
			.thenReturn(Mono.error(new IllegalStateException("Koha refused the checkout")));
		when(auditService.addAuditEntry(any(PatronRequest.class), anyString(), anyMap()))
			.thenReturn(Mono.just(new PatronRequestAudit()));
		when(repository.saveOrUpdate(any())).thenReturn(Mono.just(context.getPatronRequest()));

		final var updated = singleValueFrom(transition.attempt(context));

		assertThat(updated.getPatronRequest().getStatus(), is(LOANED));
		assertThat(updated.getPatronRequest().getNeedsAttention(), is(true));
	}

	@Test
	void aVirtualIdentityWithNoBarcodeFlagsTheRequestForAttention() {
		final var repository = mock(PatronRequestRepository.class);
		final var hostLmsService = mock(HostLmsService.class);
		final var auditService = mock(PatronRequestAuditService.class);
		final var transition = new HandleBorrowerItemLoaned(repository, hostLmsService, auditService, mock(BorrowerCheckoutRefusedAlarm.class));
		final var context = supplierLoanContext(null);
		when(auditService.addAuditEntry(any(PatronRequest.class), anyString()))
			.thenReturn(Mono.just(new PatronRequestAudit()));
		when(repository.saveOrUpdate(any())).thenReturn(Mono.just(context.getPatronRequest()));

		final var updated = singleValueFrom(transition.attempt(context));

		assertThat(updated.getPatronRequest().getNeedsAttention(), is(true));
		verifyNoInteractions(hostLmsService);
	}

	@Test
	void aVirtualIdentityWithNoBarcodeIsRecordedWithoutAChangeIntoError() {
		patronRequestsFixture.deleteAll();
		final var repository = mock(PatronRequestRepository.class);
		final var transition = new HandleBorrowerItemLoaned(repository, mock(HostLmsService.class),
			patronRequestAuditService, mock(BorrowerCheckoutRefusedAlarm.class));
		final var context = supplierLoanContext(null);
		patronRequestsFixture.savePatronRequest(context.getPatronRequest());
		when(repository.saveOrUpdate(any())).thenReturn(Mono.just(context.getPatronRequest()));

		singleValueFrom(transition.attempt(context));

		final var audit = patronRequestsFixture.findOnlyAuditEntry(context.getPatronRequest());
		assertThat(audit.getBriefDescription(), is("NO BARCODE FOR PATRON VIRTUAL IDENTITY. UNABLE TO CHECK OUT"));
		assertThat(audit.getFromStatus(), is(LOANED));
		assertThat(audit.getToStatus(), is(LOANED));
	}

	@Test
	void missingCheckoutDataIsRecordedWithoutTheVirtualPatronsBarcode() {
		patronRequestsFixture.deleteAll();
		final var repository = mock(PatronRequestRepository.class);
		final var transition = new HandleBorrowerItemLoaned(repository, mock(HostLmsService.class),
			patronRequestAuditService, mock(BorrowerCheckoutRefusedAlarm.class));
		final var context = supplierLoanContext("[V-98765]").setLenderSystemCode(null);
		patronRequestsFixture.savePatronRequest(context.getPatronRequest());
		when(repository.saveOrUpdate(any())).thenReturn(Mono.just(context.getPatronRequest()));

		singleValueFrom(transition.attempt(context));

		final var audit = patronRequestsFixture.findOnlyAuditEntry(context.getPatronRequest());
		assertThat(audit.getBriefDescription(), containsString("Missing data attempting to set home item off campus"));
		assertThat(audit.getBriefDescription(), not(containsString("V-98765")));
		assertThat(String.valueOf(audit.getAuditData()), not(containsString("V-98765")));
	}

	@Test
	void aLoanMadeAtThePatronsLibraryIsRecorded() {
		final var hostLmsService = mock(HostLmsService.class);
		final var borrower = mock(HostLmsClient.class);
		final var transition = new HandleBorrowerItemLoaned(mock(PatronRequestRepository.class), hostLmsService,
			mock(PatronRequestAuditService.class), mock(BorrowerCheckoutRefusedAlarm.class));
		final var context = homeLoanContext();
		when(hostLmsService.getClientFor("borrower-host")).thenReturn(Mono.just(borrower));
		when(borrower.checkOutItemToPatron(any(CheckoutItemCommand.class))).thenReturn(Mono.just("OK"));

		final var updated = singleValueFrom(transition.checkHomeItemOutToLocalPatron(context));

		// Only a loan that was made lets the item reading available there count as a return
		assertThat(updated.getPatronRequest().getLoanedAtPatronLibrary(), is(true));
	}

	@Test
	void aLoanRefusedAtThePatronsLibraryIsNotRecordedAsMade() {
		final var hostLmsService = mock(HostLmsService.class);
		final var auditService = mock(PatronRequestAuditService.class);
		final var borrower = mock(HostLmsClient.class);
		final var alarm = mock(BorrowerCheckoutRefusedAlarm.class);
		final var transition = new HandleBorrowerItemLoaned(mock(PatronRequestRepository.class), hostLmsService,
			auditService, alarm);
		final var context = homeLoanContext();
		when(hostLmsService.getClientFor("borrower-host")).thenReturn(Mono.just(borrower));
		when(borrower.checkOutItemToPatron(any(CheckoutItemCommand.class)))
			.thenReturn(Mono.error(new IllegalStateException("patron blocked")));
		when(alarm.raise(any(), any())).thenReturn(Mono.empty());
		when(auditService.addAuditEntry(any(PatronRequest.class), anyString(), anyMap()))
			.thenReturn(Mono.just(new PatronRequestAudit()));

		final var updated = singleValueFrom(transition.checkHomeItemOutToLocalPatron(context));

		assertThat(updated.getPatronRequest().getLoanedAtPatronLibrary(), is(nullValue()));
		assertThat(updated.getPatronRequest().getNeedsAttention(), is(true));
	}

	private static RequestWorkflowContext homeLoanContext() {
		return new RequestWorkflowContext()
			.setPatronRequest(PatronRequest.builder()
				.id(randomUUID())
				.status(LOANED)
				.localItemId("borrower-item")
				.build())
			.setPatronSystemCode("borrower-host")
			.setPatronHomeIdentity(PatronIdentity.builder().localId("p-1").localBarcode("[B-1234]").build())
			.setSupplierRequest(SupplierRequest.builder().id(randomUUID()).localItemBarcode("SUP-1").build());
	}

	private static RequestWorkflowContext supplierLoanContext(String virtualPatronBarcode) {
		final var patronRequest = PatronRequest.builder()
			.id(randomUUID())
			.status(READY_FOR_PICKUP)
			.localItemStatus(ITEM_LOANED)
			.build();

		return new RequestWorkflowContext()
			.setPatronRequest(patronRequest)
			.setLenderSystemCode("lender-host")
			.setPatronVirtualIdentity(PatronIdentity.builder()
				.localId("90")
				.localBarcode(virtualPatronBarcode)
				.build())
			.setSupplierRequest(SupplierRequest.builder()
				.id(randomUUID())
				.localId("601")
				.localItemId("71")
				.localItemBarcode("KOHA-0071")
				.build());
	}
}
