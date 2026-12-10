package org.olf.dcb.graphql;

import java.util.List;
import java.util.Map;

import org.olf.dcb.core.audit.DataChangeUndoService;

import graphql.ErrorClassification;
import graphql.ErrorType;
import graphql.GraphQLError;
import graphql.language.SourceLocation;

/**
 * A refused undo as GraphQL reports it: the reason in English as the message, and in
 * {@code extensions.code} the {@link DataChangeUndoService.Refusal} DCB Admin translates.
 * graphql-java copies a thrown GraphQLError's extensions into the error it reports.
 */
final class DataChangeUndoRefusedError extends RuntimeException implements GraphQLError {
	private final DataChangeUndoService.Refusal refusal;

	DataChangeUndoRefusedError(DataChangeUndoService.Refused refused) {
		super(refused.getMessage(), null, false, false);
		this.refusal = refused.refusal();
	}

	@Override
	public List<SourceLocation> getLocations() {
		return null;
	}

	@Override
	public ErrorClassification getErrorType() {
		return ErrorType.DataFetchingException;
	}

	@Override
	public Map<String, Object> getExtensions() {
		return Map.of("code", refusal.name());
	}
}
