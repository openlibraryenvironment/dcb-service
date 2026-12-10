package org.olf.dcb.request.resolution;

import static org.olf.dcb.core.model.FunctionalSettingType.OWN_LIBRARY_BORROWING;
import static org.olf.dcb.utils.PropertyAccessUtils.getValueOrNull;

import java.util.Optional;
import java.util.UUID;
import java.util.function.Function;

import org.olf.dcb.core.ConsortiumService;
import org.olf.dcb.core.model.HostLms;
import org.olf.dcb.core.model.Item;
import org.olf.dcb.storage.AgencyRepository;
import org.reactivestreams.Publisher;

import io.micronaut.core.annotation.Order;
import jakarta.inject.Singleton;
import lombok.AllArgsConstructor;
import reactor.core.publisher.Mono;

@Singleton
@Order(ItemFilter.SUPPLIER_PICKUP_ORDER)
@AllArgsConstructor
public class ExcludeSupplierPickupFilter implements ItemFilter {
	private final ConsortiumService consortiumService;
	private final AgencyRepository agencyRepository;

	@Override
	public Function<Item, Publisher<Boolean>> filterItem(ItemFilterParameters parameters) {
		// Read once for every copy the resolution weighs
		final var pickupHostLmsId = pickupHostLmsId(
			getValueOrNull(parameters, ItemFilterParameters::pickupAgencyCode)).cache();

		return item -> excludeItemSupplierPickup(item, parameters, pickupHostLmsId);
	}

	private Mono<Optional<UUID>> pickupHostLmsId(String pickupAgencyCode) {
		return Mono.justOrEmpty(pickupAgencyCode)
			.flatMap(code -> Mono.from(agencyRepository.findOneByCode(code)))
			.flatMap(agency -> Mono.from(agencyRepository.findHostLmsIdById(agency.getId())))
			.map(Optional::of)
			.defaultIfEmpty(Optional.empty());
	}

	private Mono<Boolean> excludeItemSupplierPickup(Item item, ItemFilterParameters parameters,
		Mono<Optional<UUID>> pickupHostLmsId) {

		final String pickupAgencyCode = getValueOrNull(parameters, ItemFilterParameters::pickupAgencyCode);
		final String supplyingAgencyCode = getValueOrNull(item, Item::getAgencyCode);
		final String borrowingAgencyCode = getValueOrNull(parameters, ItemFilterParameters::borrowingAgencyCode);
		final Boolean isExpeditedCheckout = getValueOrNull(parameters, ItemFilterParameters::isExpeditedCheckout);

		// Not sure what to do if supplying agency code is null
		if (supplyingAgencyCode == null) {
			return Mono.just(true);
		}

		// If it's an expedited checkout request, we must not exclude
		// Otherwise we'll break walk-up
		if (Boolean.TRUE.equals(isExpeditedCheckout)) {
			return Mono.just(true);
		}

		final boolean pickupAtSupplier = pickupAgencyCode.equals(supplyingAgencyCode);

		if (pickupAtSupplier && supplyingAgencyCode.equals(borrowingAgencyCode)) {
			// If it's a local request, check if own library borrowing is switched on
			// If it is, do not exclude.
			// If it's not, exclude.
			return consortiumService.isEnabled(OWN_LIBRARY_BORROWING)
					.map(enabled -> enabled);
		}

		return pickupHostLmsId.map(pickupHost -> {
			final var itemHost = Optional.ofNullable(getValueOrNull(item, Item::getHostLms, HostLms::getId));

			// Collected on another system, a copy on the borrower's own system would be lent into
			// the catalogue that holds it: the shared-system form of a library's own copy collected
			// elsewhere, which ExcludeFromSameAgencyItemFilter refuses
			if (!pickupAtSupplier && (itemHost.isEmpty() || !itemHost.equals(pickupHost))) {
				return !onBorrowersSystem(item, parameters);
			}

			// Collected on the copy's own system, at any of its libraries, the copy is offered only to a
			// borrower on that system too, as a local hold. For any other borrower, the pickup's virtual
			// item would put a second item with the copy's barcode into the catalogue that holds it
			return onBorrowersSystem(item, parameters);
		});
	}

	private static boolean onBorrowersSystem(Item item, ItemFilterParameters parameters) {
		return item.getHostLmsCode() != null
			&& item.getHostLmsCode().equals(getValueOrNull(parameters, ItemFilterParameters::borrowingHostLmsCode));
	}
}
