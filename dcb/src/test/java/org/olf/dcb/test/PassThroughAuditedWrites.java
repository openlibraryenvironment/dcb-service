package org.olf.dcb.test;

import java.util.function.Supplier;

import org.olf.dcb.core.audit.AuditContext;
import org.olf.dcb.core.audit.AuditedWrites;
import org.reactivestreams.Publisher;

import io.micronaut.transaction.reactive.ReactiveTransactionOperations.TransactionalCallback;
import io.r2dbc.spi.Connection;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

/**
 * AuditedWrites for a unit test whose repositories are mocks: the work runs as it is, with no
 * transaction and no database to tell who acted. The callback is given no transaction status.
 */
public class PassThroughAuditedWrites extends AuditedWrites {
	public PassThroughAuditedWrites() {
		super(null);
	}

	@Override
	public <T> Flux<T> inTransaction(AuditContext context, TransactionalCallback<Connection, T> work) {
		return Flux.defer(() -> work.doInTransaction(null));
	}

	@Override
	public <T> Mono<T> run(AuditContext context, Supplier<? extends Publisher<T>> work) {
		return Mono.defer(() -> Mono.from(work.get()));
	}
}
