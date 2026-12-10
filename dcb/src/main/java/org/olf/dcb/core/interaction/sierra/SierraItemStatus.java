package org.olf.dcb.core.interaction.sierra;

import static io.micronaut.core.util.StringUtils.isEmpty;
import static io.micronaut.core.util.StringUtils.isNotEmpty;
import static org.olf.dcb.core.interaction.HostLmsItem.ITEM_AVAILABLE;
import static org.olf.dcb.core.interaction.HostLmsItem.ITEM_LOANED;
import static org.olf.dcb.core.interaction.HostLmsItem.ITEM_MISSING;
import static org.olf.dcb.core.interaction.HostLmsItem.ITEM_OFFSITE;
import static org.olf.dcb.core.interaction.HostLmsItem.ITEM_ON_HOLDSHELF;
import static org.olf.dcb.core.interaction.HostLmsItem.ITEM_RECEIVED;
import static org.olf.dcb.core.interaction.HostLmsItem.ITEM_REQUESTED;
import static org.olf.dcb.core.interaction.HostLmsItem.ITEM_RETURNED;
import static org.olf.dcb.core.interaction.HostLmsItem.ITEM_TRANSIT;
import static org.olf.dcb.core.interaction.HostLmsItem.LIBRARY_USE_ONLY;

import org.olf.dcb.core.model.ItemStatusCode;

/**
 * The one reading of a Sierra item status code. Availability and request tracking both take it
 * from here, so a code cannot mean one thing to the catalogue and another to a request.
 *
 * @see <a href="https://documentation.iii.com/sierrahelp/Content/sril/sril_records_fixed_field_types_item.html#item%20STATUS">Sierra item STATUS codes</a>
 */
final class SierraItemStatus {
	static final String UNKNOWN = "UNKNOWN";

	private SierraItemStatus() { }

	/** The item status a request tracks; a code DCB does not know is {@link #UNKNOWN}. */
	static String circulationStatus(String code, String dueDate) {
		if (isEmpty(code)) {
			return UNKNOWN;
		}

		return switch (code) {
			case "-" -> isNotEmpty(dueDate) ? ITEM_LOANED : ITEM_AVAILABLE;
			case "t" -> ITEM_TRANSIT;
			case "@" -> ITEM_OFFSITE;
			case "#" -> ITEM_RECEIVED;
			case "!" -> ITEM_ON_HOLDSHELF;
			case "o" -> LIBRARY_USE_ONLY;
			case "%" -> ITEM_RETURNED;
			case "m" -> ITEM_MISSING;
			case "&" -> ITEM_REQUESTED;
			default -> UNKNOWN;
		};
	}

	/** Only an item on the shelf is available; any other code, known or not, is unavailable. */
	static ItemStatusCode availability(String code, String dueDate) {
		if (isEmpty(code)) {
			return ItemStatusCode.UNKNOWN;
		}

		return switch (circulationStatus(code, dueDate)) {
			case ITEM_AVAILABLE -> ItemStatusCode.AVAILABLE;
			case ITEM_LOANED -> ItemStatusCode.CHECKED_OUT;
			default -> ItemStatusCode.UNAVAILABLE;
		};
	}
}
