package org.olf.dcb.storage.postgres;

import io.micronaut.core.annotation.NonNull;
import io.micronaut.core.async.annotation.SingleResult;
import io.micronaut.data.annotation.Query;
import org.reactivestreams.Publisher;
import java.util.Collection;
import java.util.UUID;

import org.olf.dcb.core.model.LibraryUserAccount;
import org.olf.dcb.storage.LibraryUserAccountRepository;

import io.micronaut.data.model.query.builder.sql.Dialect;
import io.micronaut.data.r2dbc.annotation.R2dbcRepository;
import io.micronaut.data.repository.reactive.ReactiveStreamsPageableRepository;
import jakarta.inject.Singleton;
import jakarta.transaction.Transactional;

@SuppressWarnings("unchecked")
@Singleton
@R2dbcRepository(dialect = Dialect.POSTGRES)
@Transactional
public interface PostgresLibraryUserAccountRepository
	extends ReactiveStreamsPageableRepository<LibraryUserAccount, UUID>, LibraryUserAccountRepository {

	@Override
	@NonNull
	@SingleResult
	@Query(value = "UPDATE library_user_account SET status = :status WHERE id IN (:ids) AND library_id = :libraryId", nativeQuery = true)
	Publisher<Long> setStatus(@NonNull UUID libraryId, @NonNull Collection<UUID> ids, @NonNull String status);

	// idx_library_user_account_library
	@Override
	@NonNull
	@SingleResult
	@Query(value = "DELETE FROM library_user_account WHERE id IN (SELECT a.id FROM library_user_account a WHERE a.library_id = :libraryId LIMIT :limit)", nativeQuery = true)
	Publisher<Long> deleteSomeOfLibrary(@NonNull UUID libraryId, int limit);
}
