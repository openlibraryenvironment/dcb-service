package org.olf.dcb.request.failure;

import static org.olf.dcb.core.model.PatronRequest.Status.ERROR;

import java.time.Instant;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Objects;
import java.util.Optional;

import org.olf.dcb.core.model.PatronRequest;
import org.olf.dcb.core.model.PatronRequestAudit;
import org.olf.dcb.storage.PatronRequestAuditRepository;

import jakarta.inject.Singleton;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

/**
 * Works out why a request failed when it is read, from its newest history entries and its error
 * message, so nothing is stored and a new rule applies to every request at once.
 */
@Singleton
public class FailureClassifier {
	/** How a staff review starts its history line; a request reviewed since it failed is being looked at. */
	public static final String REVIEWED_BY = "Reviewed by ";

	private final FailureRules rules;
	private final PatronRequestAuditRepository auditRepository;

	public FailureClassifier(FailureRules rules, PatronRequestAuditRepository auditRepository) {
		this.rules = rules;
		this.auditRepository = auditRepository;
	}

	/** Empty for a request that is not in Error. One bounded audit read per request. */
	public Mono<FailureClassification> classify(PatronRequest patronRequest) {
		if (patronRequest == null || patronRequest.getStatus() != ERROR) {
			return Mono.empty();
		}

		return Flux.from(auditRepository.findTop20ByPatronRequestOrderByAuditDateDesc(patronRequest))
			.collectList()
			.map(entries -> classify(patronRequest, entries));
	}

	FailureClassification classify(PatronRequest patronRequest, List<PatronRequestAudit> newestFirst) {
		final var entries = newestFirst.stream()
			.sorted(Comparator.comparing(PatronRequestAudit::getAuditDate, Comparator.nullsLast(Comparator.reverseOrder())))
			.toList();

		// Entries written once the request was already in Error describe what happened next, not the failure
		final var cause = entries.stream()
			.filter(entry -> entry.getFromStatus() != ERROR)
			.map(entry -> rules.matchAudit(rules.toTree(auditRoot(entry))))
			.flatMap(Optional::stream)
			.findFirst()
			.or(() -> rules.matchRequest(rules.toTree(requestRoot(patronRequest))))
			.orElse(FailureCause.UNCLASSIFIED);

		final var failedAt = failedAt(patronRequest, entries);

		final var reviewed = entries.stream().anyMatch(entry -> entry.getBriefDescription() != null
			&& entry.getBriefDescription().startsWith(REVIEWED_BY)
			&& (failedAt == null || (entry.getAuditDate() != null && !entry.getAuditDate().isBefore(failedAt))));

		return new FailureClassification(cause, failedAt, reviewed);
	}

	private static Instant failedAt(PatronRequest patronRequest, List<PatronRequestAudit> newestFirst) {
		return newestFirst.stream()
			.filter(entry -> entry.getToStatus() == ERROR && entry.getFromStatus() != ERROR)
			.map(PatronRequestAudit::getAuditDate)
			.filter(Objects::nonNull)
			.findFirst()
			.orElse(patronRequest.getCurrentStatusTimestamp());
	}

	private static HashMap<String, Object> auditRoot(PatronRequestAudit entry) {
		final var root = new HashMap<String, Object>();
		root.put("briefDescription", entry.getBriefDescription());
		root.put("auditData", entry.getAuditData());
		return root;
	}

	private static HashMap<String, Object> requestRoot(PatronRequest patronRequest) {
		final var root = new HashMap<String, Object>();
		root.put("errorMessage", patronRequest.getErrorMessage());
		return root;
	}
}
