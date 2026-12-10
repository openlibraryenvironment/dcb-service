package org.olf.dcb.core.interaction.sierra;

import static io.micrometer.common.util.StringUtils.isNotEmpty;
import static java.lang.Boolean.FALSE;
import static java.util.Collections.emptyList;
import static org.olf.dcb.utils.PropertyAccessUtils.getValue;
import static org.olf.dcb.utils.PropertyAccessUtils.getValueOrNull;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import org.olf.dcb.core.interaction.shared.NumericItemTypeMapper;
import org.olf.dcb.core.model.Item;
import org.olf.dcb.core.model.ItemStatus;
import org.olf.dcb.core.model.Location;
import org.olf.dcb.core.model.VolumeDesignation;
import org.olf.dcb.core.svc.LocationToAgencyMappingService;
import org.olf.dcb.rules.AnnotatedObject;
import org.olf.dcb.rules.ObjectRuleset;

import io.micronaut.core.annotation.NonNull;
import io.micronaut.core.annotation.Nullable;
import io.micronaut.core.util.StringUtils;
import jakarta.inject.Singleton;
import lombok.extern.slf4j.Slf4j;
import reactor.core.publisher.Mono;
import services.k_int.interaction.sierra.FixedField;
import services.k_int.interaction.sierra.VarField;
import services.k_int.interaction.sierra.items.SierraItem;
import services.k_int.interaction.sierra.items.Status;

@Slf4j
@Singleton
public class SierraItemMapper {
	private final NumericItemTypeMapper itemTypeMapper;
	private final LocationToAgencyMappingService locationToAgencyMappingService;
	private final String VOLUME_FIELD_TAG="v";

	SierraItemMapper(NumericItemTypeMapper itemTypeMapper,
		LocationToAgencyMappingService locationToAgencyMappingService) {

		this.itemTypeMapper = itemTypeMapper;
		this.locationToAgencyMappingService = locationToAgencyMappingService;
	}
	
	private boolean deriveItemSuppressedFlag( SierraItem item, Optional<ObjectRuleset> itemSuppressionRules) {
		
		List<String> decisionLog = new ArrayList<String>();
		if ( Boolean.TRUE.equals(item.getSuppressed()) ) return true;

		
		
		// Grab the suppression rules set against the Host Lms
		// False is the default value for suppression if we can't find the named ruleset
		// or if there isn't one.
		return itemSuppressionRules
		  .map( rules -> rules.negate().test(new AnnotatedObject(item, decisionLog) ) ) // Negate as the rules evaluate "true" for inclusion
		  .orElse(FALSE);
	}

	public Mono<Item> mapResultToItem(SierraItem sierraItem, String hostLmsCode,
		String localBibId, @NonNull Optional<ObjectRuleset> itemSuppressionRules,
		@NonNull SierraLocationLoanPolicy.ForHostLms loanPolicies) {

		log.debug("mapResultToItem({}, {}, {})", getValueOrNull(sierraItem, SierraItem::getId), hostLmsCode, localBibId);

		final var loanPolicy = loanPolicies.policyFor(mapLocation(sierraItem).getCode());

		return Mono.just(mapItem(sierraItem, localBibId, hostLmsCode, itemSuppressionRules, loanPolicy))
			.flatMap(item -> loanPolicy.alarm().thenReturn(item))
			.flatMap(item -> locationToAgencyMappingService.enrichItemAgencyFromLocation(item, hostLmsCode))
			.flatMap(itemTypeMapper::enrichItemWithMappedItemType)
			.doOnSuccess(item -> log.debug("Mapped Sierra item {}", getValueOrNull(sierraItem, SierraItem::getId)));
	}

	private Item mapItem(SierraItem item, String localBibId,
		String sourceHostLmsCode, Optional<ObjectRuleset> itemSuppressionRules,
		SierraLocationLoanPolicy.Decision loanPolicy) {

		// Sierra item type comes from fixed field 61 - see https://documentation.iii.com/sierrahelp/Content/sril/sril_records_fixed_field_types_item.html
		// We need to be looking at getLocalItemTypeCode - getLocalItemType is giving us a human-readable string at the moment

		final var rawVolumeStatement = extractRawVolumeStatement(
			getValue(item, SierraItem::getVarFields, emptyList()));

		final var parsedVolumeStatement = VolumeDesignation.normalise(rawVolumeStatement);
		final var parsedDueDate = parsedDueDate(item);
		final var location = mapLocation(item);

		return Item.builder()
			.localId(getValueOrNull(item, SierraItem::getId))
			.sourceHostLmsCode(sourceHostLmsCode)
			.status(mapStatus(item))
			.dueDate(parsedDueDate)
			.location(location)
			.barcode(getValueOrNull(item, SierraItem::getBarcode))
			.callNumber(getValueOrNull(item, SierraItem::getCallNumber))
			.holdCount(getValueOrNull(item, SierraItem::getHoldCount))
			.localBibId(localBibId)
			.localItemType(getValueOrNull(item, SierraItem::getItemType))
			.localItemTypeCode(determineLocalItemTypeCode(
				getValueOrNull(item, SierraItem::getFixedFields)))
			.deleted(getValueOrNull(item, SierraItem::getDeleted))
			.suppressed(deriveItemSuppressedFlag(item, itemSuppressionRules))
			.rawVolumeStatement(rawVolumeStatement)
			.parsedVolumeStatement(parsedVolumeStatement)
			.derivedLoanPolicy(loanPolicy.policy())
			.decisionLogEntries(loanPolicy.decisionLogEntries())
			.build();
	}

	private static Location mapLocation(SierraItem item) {
		final var location = getValueOrNull(item, SierraItem::getLocation);

		return Location.builder()
			.code(getValueOrNull(location, l -> l.getCode(), String::trim))
			.name(getValueOrNull(location, l -> l.getName()))
			.build();
	}

	private Instant parsedDueDate(SierraItem result) {
		return Optional.ofNullable(result.getStatus())
			.map(Status::getDuedate)
			.filter(StringUtils::isNotEmpty)
			.map(Instant::parse)
			.orElse(null);
	}

	private String determineLocalItemTypeCode(Map<Integer, FixedField> fixedFields) {
		// We should look into result.fixedFields for 61 here and set itemType according to that code
		// and not the human-readable text
		final var FIXED_FIELD_61 = 61;

		String localItemTypeCode = null;

		if (fixedFields != null) {
			final var fixedField61 = fixedFields.get(FIXED_FIELD_61);

			if (fixedField61 != null) {
				final var value = fixedField61.getValue();

				if (value != null) {
					localItemTypeCode = value.toString();
				}
			}
		}

		return localItemTypeCode;
	}

	private String extractRawVolumeStatement(List<VarField> varFields) {

		String result = null;

		if ( varFields != null ) {
			// Volume information can be found in a varField with fieldTag="v" and the value is in the "content" field
			Optional<VarField> volumeVarField = varFields.stream()
				.filter(varField -> varField.getFieldTag().equals(VOLUME_FIELD_TAG) )
				.findFirst();

			if (volumeVarField.isPresent()) {
				VarField foundObject = volumeVarField.get();
				// log.debug("Extracting {}",foundObject);
				result = foundObject.getContent();
			}
			else {
			}
		}

		// log.debug("Result of volume extraction {}",result);
		return result;
	}

	private ItemStatus mapStatus(SierraItem item) {
		log.debug("mapStatus(item: {})", getValueOrNull(item, SierraItem::getId));

		final var status = getValueOrNull(item, SierraItem::getStatus);
		final var statusCode = getValueOrNull(status, Status::getCode);
		final var dueDate = getValueOrNull(status, Status::getDuedate);

		return mapStatus(statusCode, dueDate);
	}

	public ItemStatus mapStatus(String statusCode, String dueDate) {
		log.debug("mapStatus(statusCode: {}, dueDate: {})", statusCode, dueDate);

		return new ItemStatus(SierraItemStatus.availability(statusCode, dueDate));
	}
}
