package org.olf.dcb.core.deletion;

import java.util.Collection;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/**
 * The patron request query DCB Admin opens in its request grid to show a blocker's requests: those
 * the library borrowed, supplies, holds the item for, or is the pickup point of, in the statuses
 * found. A request involving the library only through an earlier, inactive supplier request has
 * no field the grid can query, so the grid can show fewer requests than the blocker counts.
 */
final class DeletionRequestsQuery {
	private DeletionRequestsQuery() {
	}

	static String unsettledInvolving(String agencyCode, Collection<String> locationIds, Collection<String> statuses) {
		final var code = quoted(agencyCode);
		final var involving = Stream.concat(
				Stream.of("patronAgencyCode: " + code, "supplyingAgencyCode: " + code, "localItemAgencyCode: " + code),
				locationIds.stream().map(id -> "pickupLocationCode: " + quoted(id)))
			.collect(Collectors.joining(" OR ", "(", ")"));

		return statuses.isEmpty()
			? involving
			: involving + " AND " + statuses.stream().map(status -> "status: " + quoted(status))
				.collect(Collectors.joining(" OR ", "(", ")"));
	}

	private static String quoted(String value) {
		return "\"" + value.replace("\\", "\\\\").replace("\"", "\\\"") + "\"";
	}
}
