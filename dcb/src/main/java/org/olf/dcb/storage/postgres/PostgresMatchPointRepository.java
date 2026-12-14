package org.olf.dcb.storage.postgres;

import java.util.Collection;
import java.util.UUID;

import org.olf.dcb.core.clustering.model.MatchPoint;
import org.olf.dcb.storage.MatchPointRepository;
import org.reactivestreams.Publisher;

import io.micronaut.core.annotation.NonNull;
import io.micronaut.core.annotation.Nullable;
import io.micronaut.data.annotation.Query;
import io.micronaut.data.model.query.builder.sql.Dialect;
import io.micronaut.data.r2dbc.annotation.R2dbcRepository;
import io.micronaut.data.repository.reactive.ReactiveStreamsPageableRepository;
import jakarta.inject.Singleton;
import jakarta.transaction.Transactional;

@Singleton
@R2dbcRepository(dialect = Dialect.POSTGRES)
@Transactional
public interface PostgresMatchPointRepository extends ReactiveStreamsPageableRepository<MatchPoint, UUID>, MatchPointRepository {

	@NonNull
	@Override
	@Transactional(Transactional.TxType.MANDATORY)
	@Query("""
		SELECT mp.* FROM match_point mp
		  INNER JOIN bib_record ON mp.bib_id = bib_record.id
		WHERE mp.value IN (:points)
		  AND bib_record.derived_type = :derivedType
		  AND mp.bib_id <> :incomingId
		  AND (CAST(:afterBibId AS uuid) IS NULL OR (mp.bib_id, mp.id) > (:afterBibId, :afterPointId))
		ORDER BY mp.bib_id, mp.id
		LIMIT :pageSize""")
	Publisher<MatchPoint> findMatchPage(String derivedType, Collection<UUID> points, UUID incomingId,
		@Nullable UUID afterBibId, @Nullable UUID afterPointId, int pageSize);
}
