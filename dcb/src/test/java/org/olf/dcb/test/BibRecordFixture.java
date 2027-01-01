package org.olf.dcb.test;

import io.micronaut.context.annotation.Prototype;
import io.micronaut.core.annotation.Nullable;
import jakarta.inject.Singleton;
import reactor.core.publisher.Mono;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.olf.dcb.core.model.BibRecord;
import org.olf.dcb.core.clustering.model.ClusterRecord;
import org.olf.dcb.ingest.model.Author;
import org.olf.dcb.storage.BibRepository;

import static java.time.Instant.now;
import static org.olf.dcb.utils.DCBStringUtilities.generateBlockingString;

@Singleton
public class BibRecordFixture {
	private final DataAccess dataAccess = new DataAccess();

	private final BibRepository bibRepository;
	private final TransactionSql sql;

	public BibRecordFixture(BibRepository bibRepository, TransactionSql sql) {
		this.bibRepository = bibRepository;
		this.sql = sql;
	}

	public void createBibRecord(UUID bibRecordId, UUID sourceSystemId,
		String sourceRecordId, ClusterRecord clusterRecord) {

		createBibRecord(bibRecordId, sourceSystemId, sourceRecordId, clusterRecord, "Book");
	}

	/**
	 * @param derivedType null leaves the column unset, which is what an ingest that could not
	 *   derive a type produces - derived_type is varchar(32) with no NOT NULL.
	 */
	public void createBibRecord(UUID bibRecordId, UUID sourceSystemId,
		String sourceRecordId, ClusterRecord clusterRecord, @Nullable String derivedType) {

		createBibRecord(bibRecordId, sourceSystemId, sourceRecordId, clusterRecord, derivedType, null);
	}

	/** A record whose MARC 300 extent is physicalDescription, stored the way ingest stores it */
	public void createBibRecordDescribedAs(UUID bibRecordId, UUID sourceSystemId,
		String sourceRecordId, ClusterRecord clusterRecord, String physicalDescription) {

		createBibRecord(bibRecordId, sourceSystemId, sourceRecordId, clusterRecord, "Book", physicalDescription);
	}

	private void createBibRecord(UUID bibRecordId, UUID sourceSystemId, String sourceRecordId,
		ClusterRecord clusterRecord, @Nullable String derivedType, @Nullable String physicalDescription) {

		Map<String, Object> bookInfo = new HashMap<>();
		bookInfo.put("author", Author.builder().name("Stafford Beer").build());
		bookInfo.put("title", "Brain of the Firm");

		if (physicalDescription != null) {
			bookInfo.put("physical-description", List.of(Map.of("label", physicalDescription)));
		}

		final var bibRecord = BibRecord
			.builder()
			.id(bibRecordId)
			.dateCreated(now())
			.dateUpdated(now())
			.sourceRecordId(sourceRecordId)
			.sourceSystemId(sourceSystemId)
			.title("Brain of the Firm")
			.contributesTo(clusterRecord)
			.blockingTitle(generateBlockingString("Brain of the Firm"))
			.recordStatus("a")
			.typeOfRecord("b")
			.canonicalMetadata(bookInfo);

		if (derivedType != null) {
			bibRecord.derivedType(derivedType);
		}

		Mono.from(bibRepository.save(bibRecord.build())).block();
	}

	public void deleteAll() {
		// Remove references to bibs first so the reset keeps foreign-key checks active.
		dataAccess.deleteAllInBatches(sql, "match_point");
		dataAccess.deleteAllInBatches(sql, "bib_identifier");
		dataAccess.deleteAllInBatches(sql, "bib_record");
	}
}
