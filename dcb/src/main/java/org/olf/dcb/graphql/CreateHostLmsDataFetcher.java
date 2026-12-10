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
import services.k_int.utils.UUIDUtils;

@Singleton
@Slf4j
@SuppressWarnings("unchecked")
public class CreateHostLmsDataFetcher implements DataFetcher<CompletableFuture<CreateHostLmsDataFetcher.CreateHostLmsResult>> {

	private final HostLmsRepository hostLmsRepository;
	private final AuditedWrites auditedWrites;
	private final ApplicationEventPublisher<RulesetRelatedDataChangedEvent> eventPublisher;
	private final HostLmsConfigValidator configValidator;
	private final HostLmsVerificationService verificationService;

	// The ingest sources need constants
	private static final String INGEST_SOURCE_CLASS_FOLIO = "org.olf.dcb.core.interaction.folio.FolioOaiPmhIngestSource";
	private static final String INGEST_SOURCE_CLASS_ALMA = "org.olf.dcb.core.interaction.alma.AlmaOaiPmhIngestSource";
	private static final String INGEST_SOURCE_CLASS_KOHA = "org.olf.dcb.core.interaction.koha.KohaOaiPmhIngestSource";
	private static final String INGEST_SOURCE_CLASS_ORS_APPLIANCE = "org.olf.dcb.core.interaction.ors.ORSApplianceOaiPmhIngestSource";

	// Sierra and Polaris are their own ingest source (the client class implements
	// MarcIngestSource), so they deliberately have no entry here. The Foundation
	// connector has no harvester at all yet.
	private static final String CLASS_ORS_APPLIANCE = "org.olf.dcb.request.lifecycle.ncip.ORSApplianceHostLMS";

	public CreateHostLmsDataFetcher(HostLmsRepository hostLmsRepository,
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
	public CompletableFuture<CreateHostLmsResult> get(DataFetchingEnvironment env) {

		Map<String, Object> input = env.getArgument("input");
		Collection<String> roles = env.getGraphQlContext().get("roles");

		String userString = Optional.ofNullable(env.getGraphQlContext().get("userName"))
			.map(Object::toString)
			.orElse("User not detected");

		if (roles == null || (!roles.contains("ADMIN") && !roles.contains("CONSORTIUM_ADMIN"))) {
			log.warn("CreateHostLmsDataFetcher: Access denied for user {}: user does not have the required role to create a host LMS.", GraphQLRoles.loggedName(env));
			throw new HttpStatusException(HttpStatus.UNAUTHORIZED, "Access denied: you do not have the required role to create a Host LMS.");
		}


		// Names only: clientConfig carries the system's API keys and passwords
		log.debug("CreateHostLmsDataFetcher code={} fields={}", input.get("code"), input.keySet());

		// Parse the input. Note that these are the common variables
		String code = (String) input.get("code");
		String name = (String) input.get("name");
		String lmsClientClass = (String) input.get("lmsClientClass");
		String ingestSourceClass = null;
		Map<String, Object> clientConfig = (Map<String, Object>) input.get("clientConfig");
		String suppressionRulesetName = (String) input.get("suppressionRulesetName");
		String itemSuppressionRulesetName = (String) input.get("itemSuppressionRulesetName");

		// Set the ingest source class
		if (lmsClientClass != null) {
			if (lmsClientClass.toLowerCase().contains("folio")) {
				ingestSourceClass = INGEST_SOURCE_CLASS_FOLIO;
			} else if (lmsClientClass.toLowerCase().contains("alma")) {
				ingestSourceClass = INGEST_SOURCE_CLASS_ALMA;
			} else if (lmsClientClass.toLowerCase().contains("koha")) {
				ingestSourceClass = INGEST_SOURCE_CLASS_KOHA;
			} else if (CLASS_ORS_APPLIANCE.equals(lmsClientClass)) {
				// Matched exactly rather than by substring: the appliance client
				// lives under request.lifecycle.ncip, so a loose "ncip" test would
				// also catch anything else in that package.
				ingestSourceClass = INGEST_SOURCE_CLASS_ORS_APPLIANCE;
			}
		}

		configValidator.validate(lmsClientClass, clientConfig); // will throw 400 if bad
		List<String> configWarnings = configValidator.findConfigurationWarnings(lmsClientClass, clientConfig); // will not throw 400 if bad, but will give list of potentially missing things

		UUID id = UUIDUtils.generateHostLmsId(code);

		DataHostLms newHostLms = DataHostLms.builder()
			.id(id)
			.code(code)
			.name(name)
			.lmsClientClass(lmsClientClass)
			.ingestSourceClass(ingestSourceClass)
			.clientConfig(clientConfig) // Needs validating
			.suppressionRulesetName(RulesetNames.named(suppressionRulesetName))
			.itemSuppressionRulesetName(RulesetNames.named(itemSuppressionRulesetName))
			.reason("Adding a new Host LMS")
			.changeCategory("New Host LMS")
			.lastEditedBy(userString)
			.build();

		return Mono.from(auditedWrites.inTransaction(GraphQLAudit.from(env), status ->
				Mono.from(hostLmsRepository.save(newHostLms))
			))
			.doOnSuccess(saved -> {
				log.info("Host LMS created: {}", saved.getCode());
				// This is meant to clear the suppression caches. For if someone uses this to update a Host LMS instead of just creating it
				eventPublisher.publishEvent(new RulesetRelatedDataChangedEvent(saved));
			})
			// Pass the warnings to verification. We might be able to make the response a bit nicer
			.flatMap(saved -> performVerification(saved, configWarnings))
			.toFuture();
	}

	private Mono<CreateHostLmsResult> performVerification(DataHostLms hostLms, List<String> initialWarnings) {
		return verificationService.verify(hostLms)
			.map(verification -> CreateHostLmsResult.builder()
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
	public static class CreateHostLmsResult {
		DataHostLms hostLms;
		String pingStatus;
		String ingestStatus;
		String configurationStatus;
		String authProfileStatus;
		List<String> warnings;
	}
}
