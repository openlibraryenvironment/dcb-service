package org.olf.dcb.storage;

import io.micronaut.core.annotation.Vetoed;
import java.util.Collection;
import java.util.UUID;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;

import org.olf.dcb.core.model.ProcessState;
import org.reactivestreams.Publisher;

import io.micronaut.core.annotation.NonNull;
import io.micronaut.core.async.annotation.SingleResult;

public interface ProcessStateRepository {

	@NonNull
	@SingleResult
	Publisher<? extends ProcessState> save(@Valid @NotNull @NonNull ProcessState processState);

	@NonNull
	@SingleResult
	Publisher<? extends ProcessState> persist(@Valid @NotNull @NonNull ProcessState processState);

	@NonNull
	@SingleResult
	Publisher<? extends ProcessState> update(@Valid @NotNull @NonNull ProcessState processState);

	@NonNull
	@SingleResult
	Publisher<ProcessState> findById(@NonNull UUID id);

	@NonNull
	@SingleResult
	Publisher<Boolean> existsById(@NonNull UUID id);

	@NonNull
	Publisher<ProcessState> findAll();

	Publisher<Void> delete(UUID id);

	/** Deletes up to {@code limit} of the process states kept for {@code context}. */
	@Vetoed
	@NonNull
	@SingleResult
	Publisher<Long> deleteSomeOfContext(@NonNull UUID context, int limit);
}
