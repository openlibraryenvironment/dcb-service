package org.olf.dcb.graphql;


import org.olf.dcb.rules.RulesetNames;
import java.util.*;
import java.util.concurrent.CompletableFuture;

import org.olf.dcb.core.events.RulesetRelatedDataChangedEvent;
import org.olf.dcb.core.model.DataHostLms;
import org.olf.dcb.graphql.validation.HostLmsConfigValidator;
import org.olf.dcb.storage.HostLmsRepository;

import graphql.schema.DataFetcher;
import graphql.schema.DataFetchingEnvironment;
import io.micronaut.context.event.ApplicationEventPublisher;
import io.micronaut.core.annotation.Introspected;
import org.olf.dcb.core.audit.AuditedWrites;
import io.micronaut.http.HttpStatus;
import io.micronaut.http.exceptions.HttpStatusException;
import io.micronaut.serde.annotation.Serdeable;
import jakarta.inject.Singleton;
import lombok.Builder;
import lombok.Data;
import lombok.extern.slf4j.Slf4j;
import reactor.core.publisher.Mono;

@Singleton
@Slf4j
@SuppressWarnings("unchecked")
public class UpdateHostLmsDataFetcher implements DataFetcher<CompletableFuture<UpdateHostLmsDataFetcher.UpdateHostLmsResult>> {

	private final HostLmsRepository hostLmsRepository;
	private final AuditedWrites auditedWrites;
	private final ApplicationEventPublisher<RulesetRelatedDataChangedEvent> eventPublisher;
	private final HostLmsConfigValidator configValidator;
	private final HostLmsVerificationService verificationService;

	// Constants for Ingest Sources
	private static final String ING_SRC_FOLIO = "org.olf.dcb.core.interaction.folio.FolioOaiPmhIngestSource";
	private static final String ING_SRC_ALMA = "org.olf.dcb.core.interaction.alma.AlmaOaiPmhIngestSource";

	public UpdateHostLmsDataFetcher(HostLmsRepository hostLmsRepository,
																	AuditedWrites auditedWrites,
																	ApplicationEventPublisher<RulesetRelatedDataChangedEvent> eventPublisher,
																	HostLmsConfigValidator configValidator,
		HostLmsVerificationService verificationService) {
		this.hostLmsRepository = hostLmsRepository;
		this.auditedWrites = auditedWrites;
		this.eventPublisher = eventPublisher;
		this.configValidator = configValidator;
		this.verificationService = verificationService;
	}

	@Override
	public CompletableFuture<UpdateHostLmsResult> get(DataFetchingEnvironment env) {
		Map<String, Object> input_map = env.getArgument("input");
		Collection<String> roles = env.getGraphQlContext().get("roles");

		String userString = Optional.ofNullable(env.getGraphQlContext().get("userName"))
			.map(Object::toString)
			.orElse("User not detected");

		// Names only: clientConfig carries the system's API keys and passwords
		log.debug("updateHostLmsDataFetcher id={} fields={}", input_map.get("id"), input_map.keySet());

		if (roles == null || (!roles.contains("ADMIN") && !roles.contains("CONSORTIUM_ADMIN"))) {
			log.warn("updateHostLmsDataFetcher: Access denied for user {}: user does not have the required role to update a Host LMS.", GraphQLRoles.loggedName(env));
			throw new HttpStatusException(HttpStatus.UNAUTHORIZED, "Access denied: you do not have the required role to update a Host LMS.");
		}


		UUID id = input_map.get("id") != null ? UUID.fromString(input_map.get("id").toString()) : null;
		if (id == null) {
			throw new HttpStatusException(HttpStatus.BAD_REQUEST, "Host LMS ID is required for update.");
		}


		// Core fields
		Optional<String> name = Optional.ofNullable((String) input_map.get("name"));
		Optional<String> lmsClientClass = Optional.ofNullable((String) input_map.get("lmsClientClass"));
		Optional<String> ingestSourceClass = Optional.ofNullable((String) input_map.get("ingestSourceClass"));
		Optional<Map<String, Object>> clientConfig = Optional.ofNullable((Map<String, Object>) input_map.get("clientConfig"));
		Optional<String> suppressionRulesetName = Optional.ofNullable((String) input_map.get("suppressionRulesetName"));
		Optional<String> itemSuppressionRulesetName = Optional.ofNullable((String) input_map.get("itemSuppressionRulesetName"));

		if (ingestSourceClass.filter(String::isBlank).isPresent()) {
			throw new HttpStatusException(HttpStatus.BAD_REQUEST, "ingestSourceClass cannot be blank.");
		}

		// Audit specific fields
		Optional<String> reason = Optional.ofNullable((String) input_map.get("reason"));
		Optional<String> changeCategory = Optional.ofNullable((String) input_map.get("changeCategory"));


		// Container to hold warnings generated during the transaction
		List<String> warningsContainer = new ArrayList<>();

		return Mono.from(auditedWrites.inTransaction(GraphQLAudit.from(env), status ->
				Mono.from(hostLmsRepository.findById(id))
					.switchIfEmpty(Mono.error(new HttpStatusException(HttpStatus.NOT_FOUND, "Host LMS not found with ID: " + id)))
					.flatMap(hostLms -> {

						// Here come the updates. Note that the class changing is very important as it might have implications
						name.ifPresent(hostLms::setName);
						// A blank name clears the rule set; an absent one leaves it as it is
						suppressionRulesetName.ifPresent(value -> hostLms.setSuppressionRulesetName(RulesetNames.named(value)));
						itemSuppressionRulesetName.ifPresent(value -> hostLms.setItemSuppressionRulesetName(RulesetNames.named(value)));
						clientConfig.ifPresent(hostLms::setClientConfig);

						boolean clientClassChanged = lmsClientClass.isPresent() && !lmsClientClass.get().equals(hostLms.getLmsClientClass());

						lmsClientClass.ifPresent(hostLms::setLmsClientClass);

						// If ingest source is explicitly provided, use it.
						// Otherwise, if client class changed, try to auto-detect.
						if (ingestSourceClass.isPresent()) {
							hostLms.setIngestSourceClass(ingestSourceClass.get());
						} else if (clientClassChanged) {
							String cls = hostLms.getLmsClientClass().toLowerCase();
							if (cls.contains("folio")) {
								hostLms.setIngestSourceClass(ING_SRC_FOLIO);
							} else if (cls.contains("alma")) {
								hostLms.setIngestSourceClass(ING_SRC_ALMA);
							}
						}

						hostLms.setLastEditedBy(userString);
						reason.ifPresent(hostLms::setReason);
						changeCategory.ifPresent(hostLms::setChangeCategory);

						// Validated only when what the client reads changes: a record saved before a
						// setting became required can still be renamed or given a ruleset
						if (hostLms.getClientConfig() != null) {
							if (clientConfig.isPresent() || clientClassChanged) {
								configValidator.validate(hostLms.getLmsClientClass(), hostLms.getClientConfig());
							}

							warningsContainer.addAll(
								configValidator.findConfigurationWarnings(hostLms.getLmsClientClass(), hostLms.getClientConfig())
							);
						}

						return Mono.from(hostLmsRepository.update(hostLms));
					})
			))
			.doOnSuccess(saved -> {
				log.info("Host LMS updated: {}", saved.getCode());
				eventPublisher.publishEvent(new RulesetRelatedDataChangedEvent(saved));
			})
			.flatMap(saved -> performVerification(saved, warningsContainer))
			.toFuture();
	}

	private Mono<UpdateHostLmsResult> performVerification(DataHostLms hostLms, List<String> initialWarnings) {
		return verificationService.verify(hostLms)
			.map(verification -> UpdateHostLmsResult.builder()
				.hostLms(hostLms)
				.warnings(new ArrayList<>(initialWarnings))
				.pingStatus(verification.pingStatus())
				.ingestStatus(verification.ingestStatus())
				.configurationStatus(verification.configurationStatus())
				.authProfileStatus(verification.authProfileStatus())
				.build());
	}

	@Data
	@Builder
	@Serdeable
	@Introspected
	public static class UpdateHostLmsResult {
		DataHostLms hostLms;
		String pingStatus;
		String ingestStatus;
		String configurationStatus;
		String authProfileStatus;
		List<String> warnings;
	}
}
