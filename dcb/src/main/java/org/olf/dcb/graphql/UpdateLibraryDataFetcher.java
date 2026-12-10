package org.olf.dcb.graphql;

import graphql.schema.DataFetcher;
import graphql.schema.DataFetchingEnvironment;
import io.micronaut.http.HttpStatus;
import io.micronaut.http.exceptions.HttpStatusException;
import jakarta.inject.Singleton;
import org.olf.dcb.core.audit.AuditedWrites;
import org.olf.dcb.core.branding.BrandAssetCleanup;
import org.olf.dcb.core.branding.BrandingValidator;
import org.olf.dcb.core.model.ClassificationScheme;
import org.olf.dcb.core.model.Library;
import org.olf.dcb.storage.LibraryRepository;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import reactor.core.publisher.Mono;

import java.util.Collection;
import java.util.Optional;
import java.util.UUID;
import java.util.Map;
import java.util.concurrent.CompletableFuture;


@Singleton
public class UpdateLibraryDataFetcher implements DataFetcher<CompletableFuture<Library>> {

	private final LibraryRepository libraryRepository;

	private final AuditedWrites auditedWrites;

	private final BrandingValidator brandingValidator;

	private final BrandAssetCleanup brandAssetCleanup;

	private static Logger log = LoggerFactory.getLogger(DataFetchers.class);


	public UpdateLibraryDataFetcher(LibraryRepository libraryRepository,
		AuditedWrites auditedWrites, BrandingValidator brandingValidator,
		BrandAssetCleanup brandAssetCleanup) {

		this.libraryRepository = libraryRepository;
		this.auditedWrites = auditedWrites;
		this.brandingValidator = brandingValidator;
		this.brandAssetCleanup = brandAssetCleanup;
	}

	@Override
	public CompletableFuture<Library> get(DataFetchingEnvironment env) {
		Map<String, Object> input_map = env.getArgument("input");
		log.debug("updateLibraryDataFetcher {}", input_map);

		UUID id = input_map.get("id") != null ? UUID.fromString(input_map.get("id").toString()) : null;

		String userString = Optional.ofNullable(env.getGraphQlContext().get("userName"))
			.map(Object::toString)
			.orElse("User not detected");
		Optional<String> reason = Optional.ofNullable(input_map.get("reason"))
			.map(Object::toString);
		Optional<String> changeReferenceUrl = Optional.ofNullable(input_map.get("changeReferenceUrl"))
			.map(Object::toString);
		Optional<String> changeCategory = Optional.ofNullable(input_map.get("changeCategory"))
			.map(Object::toString);

		Collection<String> roles = env.getGraphQlContext().get("roles");

		// Check if the user has the required role to edit library information
		if (roles == null || (!roles.contains("ADMIN") && !roles.contains("CONSORTIUM_ADMIN") && !roles.contains("LIBRARY_ADMIN"))) {
			log.warn("updateLibraryDataFetcher: Access denied for user {}: user does not have the required role to update a library.", GraphQLRoles.loggedName(env));
			throw new HttpStatusException(HttpStatus.UNAUTHORIZED, "Access denied: you do not have the required role to perform this action.");		}

		String backupDowntimeSchedule = InputValues.stringValue(input_map, "backupDowntimeSchedule");
		String supportHours = InputValues.stringValue(input_map, "supportHours");
		String fullName = InputValues.stringValue(input_map, "fullName");
		String shortName = InputValues.stringValue(input_map, "shortName");
		String abbreviatedName = InputValues.stringValue(input_map, "abbreviatedName");
		String targetLoanToBorrowRatio = InputValues.stringValue(input_map, "targetLoanToBorrowRatio");
		String secretLabel = InputValues.stringValue(input_map, "secretLabel");
		String principalLabel = InputValues.stringValue(input_map, "principalLabel");
		String address = InputValues.stringValue(input_map, "address");
		String discoverySystem = InputValues.stringValue(input_map, "discoverySystem");
		// Both become an href in the patron app's footer, so both go through the
		// same scheme check the brand images do. Supplied-but-blank CLEARS, like the brand
		// fields below: a library that typed the wrong address has to be able to remove it.
		boolean patronWebsiteSupplied = input_map.containsKey("patronWebsite");
		String patronWebsite = InputValues.asString(input_map.get("patronWebsite"));

		boolean supportUrlSupplied = input_map.containsKey("supportUrl");
		String supportUrl = InputValues.asString(input_map.get("supportUrl"));
		// An allow-list at the write boundary: the value will pick which index field a
		// browse query sorts on, so an unrecognised one would name a field that does not
		// exist. Explicit null or empty clears it, which is how a library withdraws from
		// shelf browse.
		boolean classificationSchemeSupplied = input_map.containsKey("classificationScheme");
		String classificationScheme = classificationSchemeSupplied
			? classificationScheme(InputValues.asString(input_map.get("classificationScheme")))
			: null;

		String type = InputValues.stringValue(input_map, "type");


		Float latitude = InputValues.floatValue(input_map, "latitude");
		Float longitude = InputValues.floatValue(input_map, "longitude");

		// Patron-facing brand (N-1.3). Validated before the transaction opens; a key that
		// is present but blank CLEARS the field, so a library that uploaded the wrong mark
		// can remove it. See UpdateConsortiumDataFetcher for the full reasoning.
		boolean brandLogoUrlSupplied = input_map.containsKey("brandLogoUrl");
		String brandLogoUrl = brandLogoUrlSupplied
			? brandingValidator.logoUrl(InputValues.asString(input_map.get("brandLogoUrl")))
			: null;

		boolean brandLogoAltSupplied = input_map.containsKey("brandLogoAlt");
		String brandLogoAlt = brandLogoAltSupplied
			? brandingValidator.text(InputValues.asString(input_map.get("brandLogoAlt")))
			: null;

		boolean defaultThemeNameSupplied = input_map.containsKey("defaultThemeName");
		String defaultThemeName = defaultThemeNameSupplied
			? brandingValidator.themeName(InputValues.asString(input_map.get("defaultThemeName")))
			: null;


		// Collected inside the transaction, acted on after it commits — see the same
		// comment in UpdateConsortiumDataFetcher.
		final var replacedAssets = new java.util.ArrayList<BrandAssetCleanup.Change>();

		Mono<Library> transactionMono = Mono.from(auditedWrites.inTransaction(GraphQLAudit.from(env), status ->
			Mono.from(libraryRepository.findById(id))
				.flatMap(library -> AgencyAccessScope.permitsAgency(env, library.getAgencyCode())
					? Mono.just(library)
					: Mono.<Library>error(new HttpStatusException(HttpStatus.FORBIDDEN,
						"Access denied: this account does not administer that library.")))
				.flatMap(library -> {
					if (backupDowntimeSchedule != null) {
						library.setBackupDowntimeSchedule(backupDowntimeSchedule);
					}
					if (supportHours != null) {
						library.setSupportHours(supportHours);
					}
					if (latitude != null) {
						library.setLatitude(latitude);
					}
					if (longitude != null) {
						library.setLongitude(longitude);
					}
					if (shortName != null) {
						library.setShortName(shortName);
					}
					if (fullName != null) {
						library.setFullName(fullName);
					}
					if (abbreviatedName != null) {
						library.setAbbreviatedName(abbreviatedName);
					}
					if (targetLoanToBorrowRatio != null) {
						library.setTargetLoanToBorrowRatio(targetLoanToBorrowRatio);
					}
					if (secretLabel != null) {
						library.setSecretLabel(secretLabel);
					}
					if (supportUrlSupplied) {
						library.setSupportUrl(brandingValidator.changedLinkUrl(supportUrl, library.getSupportUrl()));
					}
					if (classificationSchemeSupplied) {
						library.setClassificationScheme(classificationScheme);
					}
					if (principalLabel != null) {
						library.setPrincipalLabel(principalLabel);
					}
					if (address != null) {
						library.setAddress(address);
					}
					if (discoverySystem != null) {
						library.setDiscoverySystem(discoverySystem);
					}
					if (patronWebsiteSupplied) {
						library.setPatronWebsite(brandingValidator.changedLinkUrl(patronWebsite,
							library.getPatronWebsite()));
					}
					if (type != null) {
						library.setType(type);
					}
					if (brandLogoUrlSupplied) {
						replacedAssets.add(new BrandAssetCleanup.Change(
							library.getBrandLogoUrl(), brandLogoUrl));
						library.setBrandLogoUrl(brandLogoUrl);
					}
					if (brandLogoAltSupplied) {
						library.setBrandLogoAlt(brandLogoAlt);
					}
					if (defaultThemeNameSupplied) {
						library.setDefaultThemeName(defaultThemeName);
					}
					library.setLastEditedBy(userString);
					changeReferenceUrl.ifPresent(library::setChangeReferenceUrl);
					changeCategory.ifPresent(library::setChangeCategory);
					reason.ifPresent(library::setReason);
					// And continue as you go - possibly with switch statements
					return Mono.from(libraryRepository.update(library));
				})
		));

		return transactionMono
			.flatMap(library -> brandAssetCleanup.removeReplaced(replacedAssets)
				.thenReturn(library))
			.toFuture();
	}

	/**
	 * The scheme a library may declare, or null to clear it.
	 *
	 * Refused rather than ignored when unrecognised: silently dropping it would leave the
	 * form showing a value the server did not store, and the administrator would find out
	 * when shelf browse did not appear.
	 */
	private static String classificationScheme(String raw) {
		if (raw == null || raw.isBlank()) {
			return null;
		}

		final var parsed = ClassificationScheme.parse(raw);

		if (parsed == null) {
			throw new HttpStatusException(HttpStatus.BAD_REQUEST,
				"Unknown classification scheme '" + raw + "'. Shelf browse can order by "
					+ java.util.Arrays.toString(ClassificationScheme.values()) + ".");
		}

		return parsed.name();
	}

}
