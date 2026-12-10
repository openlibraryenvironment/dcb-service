package org.olf.dcb.request.review;

import static org.olf.dcb.core.interaction.HostLmsRequest.HOLD_MISSING;
import static org.olf.dcb.utils.PropertyAccessUtils.getValue;
import static org.olf.dcb.utils.PropertyAccessUtils.getValueOrNull;

import org.olf.dcb.core.HostLmsService;
import org.olf.dcb.core.interaction.HostLmsClient;
import org.olf.dcb.core.interaction.HostLmsItem;
import org.olf.dcb.core.interaction.HostLmsRequest;
import org.olf.dcb.core.model.DataAgency;
import org.olf.dcb.core.model.PatronIdentity;
import org.olf.dcb.core.model.PatronRequest;
import org.olf.dcb.core.model.SupplierRequest;

import jakarta.inject.Singleton;
import reactor.core.publisher.Mono;

/**
 * Reads, and never changes, the records DCB keeps for a request at the lending library and at the
 * patron's library. A read that fails is reported in the result rather than raised.
 */
@Singleton
public class LibraryRecordReader {
	private final HostLmsService hostLmsService;

	public LibraryRecordReader(HostLmsService hostLmsService) {
		this.hostLmsService = hostLmsService;
	}

	public Mono<LenderRecords> readLender(SupplierRequest supplierRequest) {
		final var item = HostLmsItem.builder()
			.localId(supplierRequest.getLocalItemId())
			.localRequestId(supplierRequest.getLocalId())
			.holdingId(getValueOrNull(supplierRequest, SupplierRequest::getLocalHoldingId))
			.bibId(getValueOrNull(supplierRequest, SupplierRequest::getLocalBibId))
			.build();

		return hostLmsService.getClientFor(supplierRequest.getHostLmsCode())
			.flatMap(client -> Mono.zip(
				client.getItem(item).map(found -> getValue(found.getStatus(), "Unknown")).defaultIfEmpty("Unknown"),
				readLenderHold(client, supplierRequest)))
			.map(read -> lender(supplierRequest, read.getT2(), read.getT1(), null))
			.onErrorResume(error -> Mono.just(lender(supplierRequest, null, null, messageOf(error))));
	}

	public Mono<String> readLenderHold(HostLmsClient client, SupplierRequest supplierRequest) {
		return client.getRequest(HostLmsRequest.builder()
				.localId(supplierRequest.getLocalId())
				.localPatronId(getValueOrNull(supplierRequest, SupplierRequest::getVirtualIdentity, PatronIdentity::getLocalId))
				.build())
			.map(hold -> hold.getLocalId() == null ? HOLD_MISSING : getValue(hold.getStatus(), "Unknown"))
			.defaultIfEmpty(HOLD_MISSING);
	}

	public Mono<BorrowerRecords> readBorrower(PatronRequest patronRequest) {
		final var hostLmsCode = patronRequest.getPatronHostlmsCode();

		if (hostLmsCode == null) {
			return Mono.just(new BorrowerRecords(null, null, null, BorrowerRecords.NONE, null, BorrowerRecords.NONE,
				"The request has no patron library recorded"));
		}

		return hostLmsService.getClientFor(hostLmsCode)
			.flatMap(client -> Mono.zip(readTemporaryItem(client, patronRequest), readPatronHold(client, patronRequest)))
			.map(read -> new BorrowerRecords(hostLmsCode, patronRequest.getLocalBibId(), patronRequest.getLocalItemId(),
				read.getT1(), patronRequest.getLocalRequestId(), read.getT2(), null))
			.onErrorResume(error -> Mono.just(new BorrowerRecords(hostLmsCode, patronRequest.getLocalBibId(),
				patronRequest.getLocalItemId(), null, patronRequest.getLocalRequestId(), null, messageOf(error))));
	}

	private static Mono<String> readTemporaryItem(HostLmsClient client, PatronRequest patronRequest) {
		if (patronRequest.getLocalItemId() == null) {
			return Mono.just(BorrowerRecords.NONE);
		}

		return client.getItem(HostLmsItem.builder()
				.localId(patronRequest.getLocalItemId())
				.localRequestId(patronRequest.getLocalRequestId())
				.bibId(patronRequest.getLocalBibId())
				.build())
			.map(item -> getValue(item.getStatus(), "Unknown"))
			.defaultIfEmpty("MISSING");
	}

	private static Mono<String> readPatronHold(HostLmsClient client, PatronRequest patronRequest) {
		if (patronRequest.getLocalRequestId() == null) {
			return Mono.just(BorrowerRecords.NONE);
		}

		return client.getRequest(HostLmsRequest.builder()
				.localId(patronRequest.getLocalRequestId())
				.localPatronId(getValueOrNull(patronRequest, PatronRequest::getRequestingIdentity, PatronIdentity::getLocalId))
				.build())
			.map(hold -> hold.getLocalId() == null ? HOLD_MISSING : getValue(hold.getStatus(), "Unknown"))
			.defaultIfEmpty(HOLD_MISSING);
	}

	private static LenderRecords lender(SupplierRequest supplierRequest, String holdStatus, String itemStatus,
		String readError) {

		return new LenderRecords(supplierRequest.getHostLmsCode(), lenderName(supplierRequest),
			supplierRequest.getLocalId(), holdStatus, supplierRequest.getLocalItemId(),
			supplierRequest.getLocalItemBarcode(), itemStatus, readError);
	}

	public static String lenderName(SupplierRequest supplierRequest) {
		final var agencyCode = getValue(supplierRequest.getLocalAgency(),
			getValueOrNull(supplierRequest, SupplierRequest::getResolvedAgency, DataAgency::getCode));

		return getValue(agencyCode, supplierRequest.getHostLmsCode());
	}

	private static String messageOf(Throwable error) {
		return getValue(error.getMessage(), error.getClass().getSimpleName());
	}
}
