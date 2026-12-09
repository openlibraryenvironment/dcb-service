package org.olf.dcb.graphql;

import java.util.Map;
import java.util.Optional;

import org.olf.dcb.core.audit.AuditContext;

import graphql.schema.DataFetchingEnvironment;

/** Who is making a GraphQL change, from the verified token, and the reason given with it. */
public final class GraphQLAudit {
	public static final String ISSUER = "currentUserIssuer";
	public static final String SUBJECT = "currentUserSubject";

	private GraphQLAudit() {
	}

	/**
	 * The caller, and the reason, category and reference URL from the mutation's
	 * {@code input} where it carries them.
	 */
	public static AuditContext from(DataFetchingEnvironment env) {
		final var context = env.getGraphQlContext();
		final var actor = AuditContext.person(text(context.get(ISSUER)), text(context.get(SUBJECT)),
			text(context.get("userName")));

		final Object input = env.getArgument("input");

		if (input instanceof Map<?, ?> fields) {
			return actor.because(text(fields.get("reason")), text(fields.get("changeCategory")),
				text(fields.get("changeReferenceUrl")));
		}

		return actor;
	}

	private static String text(Object value) {
		return Optional.ofNullable(value).map(Object::toString).orElse(null);
	}
}
