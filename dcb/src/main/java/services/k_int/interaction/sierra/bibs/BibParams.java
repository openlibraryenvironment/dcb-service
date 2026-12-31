package services.k_int.interaction.sierra.bibs;

import java.time.Instant;
import java.util.Set;
import java.util.function.Consumer;

import io.micronaut.core.annotation.Nullable;
import io.micronaut.serde.annotation.Serdeable;
import io.micronaut.serde.annotation.SerdeableGenerated;
import lombok.Builder;
import lombok.Data;
import lombok.Singular;
import services.k_int.interaction.sierra.DateTimeRange;

// Serde reads a checkpoint through the builder Lombok generates. A setter written by hand is not
// read, and a Consumer overload fails the read: either stops a harvest resuming from its checkpoint.
// Keep the introspection serde for this builder-backed checkpoint.
@Builder(toBuilder = true)
@Data
@Serdeable
@SerdeableGenerated(skip = true)
public class BibParams {

	@Nullable
	Integer limit;

	@Nullable
	Integer offset;

	// A list or a range of bib ids, such as "[1001000,]"
	@Nullable
	String id;

	@Nullable
	@Singular
	Set<String> fields;

	@Nullable
	DateTimeRange createdDate;

	@Nullable
	DateTimeRange updatedDate;

	@Nullable
	DateTimeRange deletedDate;

	@Nullable
	Boolean deleted;

	@Nullable
	Boolean suppressed;

	@Nullable
	@Singular
	Set<String> locations;

	// Harvest checkpoint state, not Sierra query parameters: SierraApiClient sends only the fields above
	@Nullable
	Instant walkStartedAt;

	@Nullable
	Integer unreadablePageAttempts;

	// The highest bib id the walk has read; the next page starts after it
	@Nullable
	Long lastId;

	// Set once a walk finds this Sierra ignores the id range; the rest of that walk pages by offset
	@Nullable
	Boolean idRangeIgnored;

	public static BibParams build(Consumer<BibParamsBuilder> consumer) {
		BibParamsBuilder builder = builder();
		consumer.accept(builder);
		return builder.build();
	}
}
