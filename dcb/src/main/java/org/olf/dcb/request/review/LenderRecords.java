package org.olf.dcb.request.review;

import static org.olf.dcb.core.interaction.HostLmsItem.ITEM_AVAILABLE;
import static org.olf.dcb.core.interaction.HostLmsItem.ITEM_LOANED;
import static org.olf.dcb.core.interaction.HostLmsItem.ITEM_ON_HOLDSHELF;
import static org.olf.dcb.core.interaction.HostLmsItem.ITEM_REQUESTED;
import static org.olf.dcb.core.interaction.HostLmsItem.ITEM_TRANSIT;
import static org.olf.dcb.core.interaction.HostLmsRequest.HOLD_CANCELLED;
import static org.olf.dcb.core.interaction.HostLmsRequest.HOLD_CONFIRMED;
import static org.olf.dcb.core.interaction.HostLmsRequest.HOLD_MISSING;
import static org.olf.dcb.core.interaction.HostLmsRequest.HOLD_PLACED;
import static org.olf.dcb.core.interaction.HostLmsRequest.HOLD_READY;
import static org.olf.dcb.core.interaction.HostLmsRequest.HOLD_TRANSIT;

import java.util.Set;

import io.micronaut.core.annotation.Nullable;
import io.micronaut.serde.annotation.Serdeable;

/** What a lending library reports for a request's hold and copy, read once. */
@Serdeable
public record LenderRecords(String hostLmsCode, String lender, String holdId, @Nullable String holdStatus,
	@Nullable String itemId, @Nullable String itemBarcode, @Nullable String itemStatus, @Nullable String readError) {

	private static final Set<String> ITEM_STILL_AT_LENDER = Set.of(ITEM_AVAILABLE, ITEM_ON_HOLDSHELF, ITEM_REQUESTED);
	private static final Set<String> ITEM_LEFT = Set.of(ITEM_TRANSIT, ITEM_LOANED);
	private static final Set<String> HOLD_OPEN = Set.of(HOLD_PLACED, HOLD_CONFIRMED, HOLD_READY);
	private static final Set<String> HOLD_GONE = Set.of(HOLD_CANCELLED, HOLD_MISSING);

	public boolean wasRead() {
		return readError == null;
	}

	public boolean hasLeft() {
		return wasRead() && (isIn(ITEM_LEFT, itemStatus) || HOLD_TRANSIT.equals(holdStatus));
	}

	public boolean isHoldGone() {
		return wasRead() && isIn(HOLD_GONE, holdStatus);
	}

	public boolean isCancellable() {
		return wasRead() && isIn(ITEM_STILL_AT_LENDER, itemStatus) && isIn(HOLD_OPEN, holdStatus);
	}

	public static boolean isGone(@Nullable String holdStatus) {
		return isIn(HOLD_GONE, holdStatus);
	}

	// Set.of rejects a null lookup, and a library may report no status at all
	private static boolean isIn(Set<String> statuses, @Nullable String status) {
		return status != null && statuses.contains(status);
	}
}
