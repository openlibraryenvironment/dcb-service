package org.olf.dcb.core.audit;

import java.util.UUID;

import io.micronaut.core.annotation.Nullable;
import io.micronaut.security.authentication.Authentication;

/**
 * Who is making a change, and why: what audit_trigger() records for every row the change
 * writes. A person is named by the issuer and subject of their verified token, with their
 * display name beside them; a process that acts on no one's behalf, by its own name.
 */
public record AuditContext(
	@Nullable String issuer,
	@Nullable String subject,
	@Nullable String name,
	@Nullable String system,
	@Nullable String reason,
	@Nullable String category,
	@Nullable String referenceUrl,
	@Nullable UUID operation) {

	public static AuditContext person(@Nullable String issuer, @Nullable String subject, @Nullable String name) {
		return new AuditContext(issuer, subject, name, null, null, null, null, null);
	}

	/** The person a REST request was authenticated as, or the named process when there is none. */
	public static AuditContext from(@Nullable Authentication authentication, String otherwise) {
		if (authentication == null) {
			return system(otherwise);
		}

		final var attributes = authentication.getAttributes();
		return person(text(attributes.get("iss")), text(attributes.get("sub")), authentication.getName());
	}

	private static String text(Object value) {
		return value instanceof String text && !text.isBlank() ? text : null;
	}

	/** A process, named for the log: an import, a job, startup. */
	public static AuditContext system(String name) {
		return new AuditContext(null, null, null, name, null, null, null, null);
	}

	/** The same actor, with the reason given for this change. Blank values are left unset. */
	public AuditContext because(@Nullable String reason, @Nullable String category, @Nullable String referenceUrl) {
		return new AuditContext(issuer, subject, name, system, reason, category, referenceUrl, operation);
	}

	/**
	 * The same actor, with one operation id for every transaction it is used in: an action that
	 * writes in several transactions, such as an import, is still one action to read and undo.
	 */
	public AuditContext asOneOperation() {
		return operation != null ? this
			: new AuditContext(issuer, subject, name, system, reason, category, referenceUrl, UUID.randomUUID());
	}

	/**
	 * Who acted, as an application log line may name them: the process, or only that a person
	 * did. A person's name can be their subject, which no log line carries; the change log has it.
	 */
	public String loggableActor() {
		return system != null ? system : "a member of staff";
	}
}
