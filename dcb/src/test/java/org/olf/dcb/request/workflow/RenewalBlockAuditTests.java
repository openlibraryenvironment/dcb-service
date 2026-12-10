package org.olf.dcb.request.workflow;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.everyItem;
import static org.hamcrest.Matchers.hasEntry;
import static org.hamcrest.Matchers.not;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyMap;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.mockito.ArgumentCaptor;
import org.olf.dcb.core.HostLmsService;
import org.olf.dcb.core.interaction.HostLmsClient;
import org.olf.dcb.core.interaction.HostLmsItem;
import org.olf.dcb.core.model.DataHostLms;
import org.olf.dcb.core.model.PatronRequest;
import org.olf.dcb.core.model.SupplierRequest;
import org.olf.dcb.core.svc.AlarmsService;
import org.olf.dcb.request.fulfilment.PatronRequestAuditService;
import org.olf.dcb.request.fulfilment.RequestWorkflowContext;
import org.olf.dcb.storage.PatronRequestRepository;
import org.olf.dcb.storage.SupplierRequestRepository;
import org.slf4j.LoggerFactory;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import reactor.core.publisher.Mono;

/** A block names the lending library's rule, so support can tell its configuration from a defect. */
@TestInstance(TestInstance.Lifecycle.PER_METHOD)
class RenewalBlockAuditTests {
	private static final String BORROWER = "northfield-borrower";
	private static final String LENDER = "westbrook-lender";
	private static final String BARCODE = "39000111222333";

	private final Logger logger = (Logger) LoggerFactory.getLogger(HandleSupplierHoldDetected.class);
	private final ListAppender<ILoggingEvent> captured = new ListAppender<>();

	@AfterEach
	void detachAppender() {
		logger.detachAppender(captured);
	}

	@Test
	void aBlockNamesTheLendersRuleAndLeavesTheBarcodeOutOfTheLog() {
		captured.start();
		logger.addAppender(captured);

		final var auditData = blockAudit(Map.of(
			"renewal-blocking-holds", "title-per-copy",
			"renewal-blocking-title-holds-per-copy", "2"));

		assertThat(auditData, hasEntry("renewal-blocking-holds", (Object) "title-per-copy"));
		assertThat(auditData, hasEntry("renewal-blocking-title-holds-per-copy", (Object) 2));
		assertThat(captured.list.stream().map(ILoggingEvent::getFormattedMessage).toList(),
			everyItem(not(containsString(BARCODE))));
	}

	@Test
	void aBlockNamesTheCopyStatusesTheLenderCounts() {
		final var copyStatuses = List.of("-", "t");

		final var auditData = blockAudit(Map.of(
			"renewal-blocking-holds", "title-per-copy",
			"renewal-blocking-copy-statuses", copyStatuses));

		assertThat(auditData, hasEntry("renewal-blocking-copy-statuses", (Object) copyStatuses));
	}

	private Map<String, Object> blockAudit(Map<String, Object> lenderConfig) {
		final var lenderClient = mock(HostLmsClient.class);
		when(lenderClient.getItem(any())).thenReturn(Mono.just(HostLmsItem.builder()
			.localId("lender-item-1")
			.barcode(BARCODE)
			.holdCount(3)
			.titleHoldCount(3)
			.build()));

		final var borrowerClient = mock(HostLmsClient.class);
		when(borrowerClient.preventRenewalOnLoan(any())).thenReturn(Mono.empty());

		final var hostLmsService = mock(HostLmsService.class);
		when(hostLmsService.getClientFor(LENDER)).thenReturn(Mono.just(lenderClient));
		when(hostLmsService.getClientFor(BORROWER)).thenReturn(Mono.just(borrowerClient));

		final var auditService = mock(PatronRequestAuditService.class);
		when(auditService.addAuditEntry(any(PatronRequest.class), anyString(), anyMap())).thenReturn(Mono.empty());

		final var patronRequestRepository = mock(PatronRequestRepository.class);
		when(patronRequestRepository.saveOrUpdate(any())).thenAnswer(call -> Mono.just(call.getArgument(0)));

		final var supplierRequestRepository = mock(SupplierRequestRepository.class);
		when(supplierRequestRepository.saveOrUpdate(any())).thenAnswer(call -> Mono.just(call.getArgument(0)));

		final var context = new RequestWorkflowContext()
			.setPatronRequest(PatronRequest.builder()
				.id(UUID.randomUUID())
				.status(PatronRequest.Status.LOANED)
				.build())
			.setPatronSystemCode(BORROWER)
			.setLenderSystem(DataHostLms.builder()
				.code(LENDER)
				.clientConfig(lenderConfig)
				.build())
			.setSupplierRequest(SupplierRequest.builder()
				.id(UUID.randomUUID())
				.localItemId("lender-item-1")
				.localHoldCount(1)
				.hostLmsCode(LENDER)
				.build());

		new HandleSupplierHoldDetected(patronRequestRepository, supplierRequestRepository, auditService,
			hostLmsService, new BorrowerRenewalBlock(patronRequestRepository, auditService, hostLmsService,
				mock(AlarmsService.class)))
			.attempt(context)
			.block();

		@SuppressWarnings("unchecked")
		final ArgumentCaptor<Map<String, Object>> auditData = ArgumentCaptor.forClass(Map.class);
		verify(auditService).addAuditEntry(any(PatronRequest.class),
			eq("Hold confirmed at owning Library. Borrowing Library told to prevent renewals"), auditData.capture());

		return auditData.getValue();
	}
}
