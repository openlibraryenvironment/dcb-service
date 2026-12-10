package org.olf.dcb.request.review;

import io.micronaut.core.annotation.Nullable;
import io.micronaut.serde.annotation.Serdeable;

/** What the patron's library reports for DCB's temporary record and the patron's hold, read once. */
@Serdeable
public record BorrowerRecords(@Nullable String hostLmsCode, @Nullable String bibId, @Nullable String itemId,
	@Nullable String itemStatus, @Nullable String holdId, @Nullable String holdStatus, @Nullable String readError) {

	public static final String NONE = "NONE";

	public boolean wasRead() {
		return readError == null;
	}

	public boolean hasTemporaryItem() {
		return wasRead() && itemId != null && !NONE.equals(itemStatus) && !"MISSING".equals(itemStatus);
	}

	public boolean hasPatronHold() {
		return wasRead() && holdId != null && !NONE.equals(holdStatus) && !LenderRecords.isGone(holdStatus);
	}
}
