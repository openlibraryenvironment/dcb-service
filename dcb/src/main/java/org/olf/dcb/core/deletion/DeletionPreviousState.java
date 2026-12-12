package org.olf.dcb.core.deletion;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.UUID;

import io.micronaut.core.annotation.Nullable;
import io.micronaut.serde.annotation.Serdeable;
import lombok.Builder;

/**
 * What a deletion switched off, recorded in its checkpoint before it did, so that a person can
 * switch it back on. It holds one library's agency participation, pickup locations and enabled
 * staff accounts, replaced when the job moves on to the next library, and the Host LMS's ingest
 * setting, kept from the first time it was recorded however often the job switches ingest off.
 *
 * @param ingest the Host LMS's {@code ingest} setting; null when it had none
 */
@Serdeable
@Builder(toBuilder = true)
public record DeletionPreviousState(
	@Nullable UUID agencyId,
	@Nullable Boolean supplying,
	@Nullable Boolean borrowing,
	@Nullable UUID libraryId,
	List<UUID> pickupLocations,
	List<UUID> enabledAccounts,
	@Nullable UUID hostLmsId,
	@Nullable Boolean ingest) {

	static final DeletionPreviousState NONE = new DeletionPreviousState(null, null, null, null, List.of(), List.of(),
		null, null);

	public DeletionPreviousState {
		pickupLocations = pickupLocations == null ? List.of() : List.copyOf(pickupLocations);
		enabledAccounts = enabledAccounts == null ? List.of() : List.copyOf(enabledAccounts);
	}

	/** This library's participation, starting afresh: the library before it has been deleted. */
	DeletionPreviousState agency(UUID agencyId, @Nullable UUID libraryId, @Nullable Boolean supplying,
		@Nullable Boolean borrowing) {

		return toBuilder().agencyId(agencyId).libraryId(libraryId).supplying(supplying).borrowing(borrowing)
			.pickupLocations(List.of()).enabledAccounts(List.of()).build();
	}

	DeletionPreviousState pickup(List<UUID> ids) {
		return toBuilder().pickupLocations(union(pickupLocations, ids)).build();
	}

	/** The accounts enabled before; a library with no agency starts its record here. */
	DeletionPreviousState accounts(UUID libraryId, List<UUID> ids) {
		final var mine = libraryId.equals(this.libraryId)
			? this
			: toBuilder().agencyId(null).supplying(null).borrowing(null).libraryId(libraryId)
				.pickupLocations(List.of()).enabledAccounts(List.of()).build();

		return mine.toBuilder().enabledAccounts(union(mine.enabledAccounts, ids)).build();
	}

	private static List<UUID> union(List<UUID> recorded, List<UUID> more) {
		final var all = new LinkedHashSet<>(recorded);
		all.addAll(more);
		return new ArrayList<>(all);
	}
}
