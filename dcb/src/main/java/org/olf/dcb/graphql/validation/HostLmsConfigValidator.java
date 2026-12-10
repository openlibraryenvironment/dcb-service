package org.olf.dcb.graphql.validation;

import org.olf.dcb.core.interaction.VirtualPatronEmail;

import org.olf.dcb.core.interaction.sierra.HostLmsSierraApiClient;
import org.olf.dcb.core.interaction.RenewalBlockingHolds;
import org.olf.dcb.core.interaction.sierra.SierraLmsClient;
import org.olf.dcb.core.interaction.sierra.SierraLocationLoanPolicy;
import org.olf.dcb.core.interaction.sierra.SierraRecognisedMessages;

import static org.olf.dcb.core.interaction.HostLmsClient.SHARED_SYSTEM;

import java.util.Collections;
import java.util.Map;
import java.util.List;
import java.util.ArrayList;
import java.util.function.UnaryOperator;

import org.olf.dcb.core.interaction.polaris.PolarisConfig;
import org.olf.dcb.core.interaction.LocationLoanPolicyMap;
import org.olf.dcb.core.model.DerivedLoanPolicy;
import org.olf.dcb.core.interaction.koha.KohaClientConfig;

import io.micronaut.core.util.StringUtils;
import io.micronaut.http.HttpStatus;
import io.micronaut.http.exceptions.HttpStatusException;
import jakarta.inject.Singleton;
import lombok.extern.slf4j.Slf4j;
import services.k_int.utils.MapUtils;

/** <p> This is a class for validating the config supplied for a new Host LMS.
 * </p><br>
 * <p> This class applies validation rules for each type of LMS. When support for a new LMS type is added, this class must be updated and the docs updated
 * Similarly to LocationInputValidator, this class shifts the validation out of the data fetcher class to improve readability and separate concerns
 * */


@Singleton
@Slf4j
public class HostLmsConfigValidator {

	// The supported LMS Client Classes
	private static final String CLASS_SIERRA = "org.olf.dcb.core.interaction.sierra.SierraLmsClient";
	private static final String CLASS_ALMA = "org.olf.dcb.core.interaction.alma.AlmaHostLmsClient";
	private static final String CLASS_FOLIO = "org.olf.dcb.core.interaction.folio.ConsortialFolioHostLmsClient";
	private static final String CLASS_POLARIS = "org.olf.dcb.core.interaction.polaris.PolarisLmsClient";
	private static final String CLASS_KOHA = "org.olf.dcb.core.interaction.koha.KohaHostLmsClient";
	private static final String CLASS_FOUNDATION = "org.olf.dcb.core.interaction.foundation.FoundationClient";
	private static final String CLASS_ORS_APPLIANCE = "org.olf.dcb.request.lifecycle.ncip.ORSApplianceHostLMS";

	// Foundation composes a base protocol rather than speaking one fixed API, so
	// which keys are required depends on this value. NCIP when unset - the same
	// default FoundationClient applies.
	private static final String PROTOCOL_NCIP = "NCIP";
	private static final String PROTOCOL_SIP2 = "SIP2";

	private static final List<String> POLARIS_REQUIRED_ITEM_KEYS = List.of("ill-location-id",
		"fine-code-id", "history-action-id", "shelving-scheme-id", "loan-period-code-id",
		"av-loan-period-code-id", "renewal-limit");

	public void validate(String lmsClientClass, Map<String, Object> clientConfig) {
		if (lmsClientClass == null || lmsClientClass.isBlank()) {
			throw new HttpStatusException(HttpStatus.BAD_REQUEST, "lmsClientClass cannot be null or empty.");
		}

		if (clientConfig == null || clientConfig.isEmpty()) {
			throw new HttpStatusException(HttpStatus.BAD_REQUEST, "clientConfig cannot be null or empty.");
		}

		validateSharedSystem(lmsClientClass, clientConfig);

		if (!CLASS_SIERRA.equals(lmsClientClass) && !CLASS_POLARIS.equals(lmsClientClass)
			&& clientConfig.containsKey(RenewalBlockingHolds.KEY)) {

			throw new HttpStatusException(HttpStatus.BAD_REQUEST,
				"'%s' is read only by Sierra and Polaris; this system blocks renewals on item holds only."
					.formatted(RenewalBlockingHolds.KEY));
		}

		if (CLASS_POLARIS.equals(lmsClientClass) && clientConfig.containsKey(RenewalBlockingHolds.KEY)
			&& !RenewalBlockingHolds.VALUES.contains(clientConfig.get(RenewalBlockingHolds.KEY))) {

			throw new HttpStatusException(HttpStatus.BAD_REQUEST, "Polaris '%s' must be one of %s, not '%s'."
				.formatted(RenewalBlockingHolds.KEY, RenewalBlockingHolds.VALUES, clientConfig.get(RenewalBlockingHolds.KEY)));
		}

		if (!CLASS_SIERRA.equals(lmsClientClass) && !CLASS_POLARIS.equals(lmsClientClass)
			&& clientConfig.containsKey(RenewalBlockingHolds.PER_COPY_KEY)) {

			throw new HttpStatusException(HttpStatus.BAD_REQUEST,
				"'%s' is read only by Sierra and Polaris.".formatted(RenewalBlockingHolds.PER_COPY_KEY));
		}

		if (!CLASS_SIERRA.equals(lmsClientClass) && !CLASS_POLARIS.equals(lmsClientClass)
			&& clientConfig.containsKey(RenewalBlockingHolds.COPY_STATUSES_KEY)) {

			throw new HttpStatusException(HttpStatus.BAD_REQUEST,
				"'%s' is read only by Sierra and Polaris.".formatted(RenewalBlockingHolds.COPY_STATUSES_KEY));
		}

		if (CLASS_SIERRA.equals(lmsClientClass) || CLASS_POLARIS.equals(lmsClientClass)) {
			validateTitleHoldsPerCopy(clientConfig);
			validateCopyStatuses(clientConfig);
		}

		if (!CLASS_SIERRA.equals(lmsClientClass) && clientConfig.containsKey(SierraRecognisedMessages.SETTING)) {
			throw new HttpStatusException(HttpStatus.BAD_REQUEST,
				"'%s' is read only by Sierra.".formatted(SierraRecognisedMessages.SETTING));
		}

		switch (lmsClientClass) {
			case CLASS_SIERRA -> validateSierra(clientConfig);
			case CLASS_ALMA -> validateAlma(clientConfig);
			case CLASS_FOLIO -> validateFolio(clientConfig);
			case CLASS_POLARIS -> validatePolaris(clientConfig);
			case CLASS_KOHA -> validateKoha(clientConfig);
			case CLASS_FOUNDATION -> validateFoundation(clientConfig);
			case CLASS_ORS_APPLIANCE -> validateOrsAppliance(clientConfig);
			default -> throw new HttpStatusException(HttpStatus.BAD_REQUEST,
				"Unsupported LMS Client Class: " + lmsClientClass);
		}
	}

	/**
	 * A shared system hosts several participating libraries, so no single agency can
	 * stand in for an unrecognised location. Accepting a default agency code here
	 * would let it silently attribute every co-tenant's patrons - including libraries
	 * outside the consortium entirely - to one library, with nothing to indicate that
	 * anything had gone wrong. Refuse the combination rather than ignore it.
	 */
	private void validateSharedSystem(String lmsClientClass, Map<String, Object> config) {
		if (hasSharedSystemConflict(lmsClientClass, config)) {
			throw new HttpStatusException(HttpStatus.BAD_REQUEST, SHARED_SYSTEM_CONFLICT_DETAIL);
		}
	}

	/**
	 * The contradiction described by {@link #validateSharedSystem}, as a predicate.
	 * <p>
	 * Scoped by client class because 'default-agency-code' does not mean the same
	 * thing everywhere. For most adapters it is a fallback: the agency to assume
	 * when a patron's home location does not map, which is precisely what a shared
	 * system cannot have. For the OpenRS appliance it is an identity - the agency
	 * DCB names in the NCIP party element on every LookupUser and LookupItemSet -
	 * and an appliance fronting several libraries needs it exactly as much as one
	 * fronting a single library does.
	 * <p>
	 * Host LMS records also arrive from application configuration at startup, which
	 * never passes through this validator. That path cannot reasonably refuse to boot
	 * over it, but it can say so - see DCBStartupEventListener.
	 */
	public static boolean hasSharedSystemConflict(String lmsClientClass, Map<String, Object> config) {
		if (config == null || CLASS_ORS_APPLIANCE.equals(lmsClientClass)) {
			return false;
		}

		return isSharedSystem(config) && isPresent(config, "default-agency-code");
	}

	public static final String SHARED_SYSTEM_CONFLICT_DETAIL
		= "Invalid Configuration. 'default-agency-code' cannot be set when 'shared-system' is true: "
			+ "a shared system must map each library's locations to its agency explicitly.";

	private static boolean isSharedSystem(Map<String, Object> config) {
		return Boolean.parseBoolean(String.valueOf(config.getOrDefault(SHARED_SYSTEM, Boolean.FALSE)));
	}

	/**
	 * Required on a dedicated system, forbidden on a shared one.
	 *
	 * @see #validateSharedSystem
	 */
	private void checkDefaultAgencyCode(Map<String, Object> config, List<String> missing) {
		if (isSharedSystem(config)) {
			return;
		}

		checkPresent(config, "default-agency-code", missing);
	}

	private static void validateTitleHoldsPerCopy(Map<String, Object> config) {
		final var renewalBlockingHolds = config.get(RenewalBlockingHolds.KEY);

		if (RenewalBlockingHolds.TITLE_PER_COPY.equals(renewalBlockingHolds)
			&& RenewalBlockingHolds.titleHoldsPerCopy(config).isEmpty()) {

			throw new HttpStatusException(HttpStatus.BAD_REQUEST, "'%s' of '%s' needs '%s', a whole number from %d to %d, not '%s'."
				.formatted(RenewalBlockingHolds.KEY, RenewalBlockingHolds.TITLE_PER_COPY, RenewalBlockingHolds.PER_COPY_KEY,
					RenewalBlockingHolds.MIN_PER_COPY, RenewalBlockingHolds.MAX_PER_COPY, config.get(RenewalBlockingHolds.PER_COPY_KEY)));
		}

		if (config.containsKey(RenewalBlockingHolds.PER_COPY_KEY)
			&& !RenewalBlockingHolds.TITLE_PER_COPY.equals(renewalBlockingHolds)) {

			throw new HttpStatusException(HttpStatus.BAD_REQUEST, "'%s' is read only when '%s' is '%s'."
				.formatted(RenewalBlockingHolds.PER_COPY_KEY, RenewalBlockingHolds.KEY, RenewalBlockingHolds.TITLE_PER_COPY));
		}
	}

	private static void validateCopyStatuses(Map<String, Object> config) {
		if (config.containsKey(RenewalBlockingHolds.COPY_STATUSES_KEY)
			&& !RenewalBlockingHolds.isCopyStatusList(config.get(RenewalBlockingHolds.COPY_STATUSES_KEY))) {

			throw new HttpStatusException(HttpStatus.BAD_REQUEST,
				"'%s' must be a list of 1 to %d different statuses, each at most %d characters and not blank."
					.formatted(RenewalBlockingHolds.COPY_STATUSES_KEY, RenewalBlockingHolds.MAX_COPY_STATUSES,
						RenewalBlockingHolds.MAX_COPY_STATUS_LENGTH));
		}
	}

	private void validateSierra(Map<String, Object> config) {
		List<String> missing = new ArrayList<>();
		checkPresent(config, "base-url", missing);
		checkPresent(config, "key", missing);
		checkPresent(config, "secret", missing);
		checkDefaultAgencyCode(config, missing);

		throwIfMissing("Sierra", missing);
		validateVirtualPatronEmail("Sierra", config);

		if (!HostLmsSierraApiClient.hasHttpsBaseUrl(config)) {
			throw new HttpStatusException(HttpStatus.BAD_REQUEST, "Sierra 'base-url' must use https, so that "
				+ "the API key and secret and patrons' PINs are encrypted on the way to Sierra.");
		}

		final var apiVersion = config.get(HostLmsSierraApiClient.API_VERSION);
		if (apiVersion != null && !HostLmsSierraApiClient.API_VERSIONS.contains(apiVersion)) {
			throw new HttpStatusException(HttpStatus.BAD_REQUEST, "Sierra '%s' must be one of %s, not '%s'."
				.formatted(HostLmsSierraApiClient.API_VERSION, HostLmsSierraApiClient.API_VERSIONS, apiVersion));
		}

		final var renewalBlockingHolds = config.get(SierraLmsClient.RENEWAL_BLOCKING_HOLDS);
		if (config.containsKey(SierraLmsClient.RENEWAL_BLOCKING_HOLDS)
			&& !SierraLmsClient.RENEWAL_BLOCKING_HOLDS_VALUES.contains(renewalBlockingHolds)) {

			throw new HttpStatusException(HttpStatus.BAD_REQUEST, "Sierra '%s' must be one of %s, not '%s'."
				.formatted(SierraLmsClient.RENEWAL_BLOCKING_HOLDS, SierraLmsClient.RENEWAL_BLOCKING_HOLDS_VALUES,
					renewalBlockingHolds));
		}

		final var virtualItemIcode2 = config.get(SierraLmsClient.VIRTUAL_ITEM_ICODE2);
		if (config.containsKey(SierraLmsClient.VIRTUAL_ITEM_ICODE2) && !isSingleCode(virtualItemIcode2)) {
			throw new HttpStatusException(HttpStatus.BAD_REQUEST, "Sierra '%s' must be a single character, not '%s'."
				.formatted(SierraLmsClient.VIRTUAL_ITEM_ICODE2, virtualItemIcode2));
		}

		refuseInvalidLocationLoanPolicies("Sierra", config, SierraLocationLoanPolicy.SETTING,
			SierraLocationLoanPolicy.MATCHING_KEY);

		if (config.containsKey(SierraRecognisedMessages.SETTING)) {
			final var problems = SierraRecognisedMessages.problems(config.get(SierraRecognisedMessages.SETTING));

			if (!problems.isEmpty()) {
				throw new HttpStatusException(HttpStatus.BAD_REQUEST, "Sierra '%s' %s."
					.formatted(SierraRecognisedMessages.SETTING, String.join("; ", problems)));
			}
		}
	}

	// Sierra's ICODE2 fixed field holds one character
	private static boolean isSingleCode(Object value) {
		return value instanceof String code && code.length() == 1 && !code.isBlank();
	}

	private void validateAlma(Map<String, Object> config) {
		List<String> missing = new ArrayList<>();
		checkPresent(config, "base-url", missing);
		checkPresent(config, "alma-url", missing);
		checkPresent(config, "apikey", missing);
		checkPresent(config, "institution-code", missing);
		checkDefaultAgencyCode(config, missing);
		checkPresent(config, "sharing-library-code", missing);
		checkPresent(config, "virtual-item-library-code", missing);
		checkPresent(config, "virtual-item-location-code", missing);
		checkPresent(config, "request-cancellation-reason", missing);

		throwIfMissing("Alma", missing);

		final var alternative = config.get("alternative-sharing-library-code");
		if (alternative != null && alternative.equals(config.get("sharing-library-code"))) {
			throw new HttpStatusException(HttpStatus.BAD_REQUEST,
				"Alma 'alternative-sharing-library-code' must be a different library from "
					+ "'sharing-library-code': it is where holds go for items the sharing library owns.");
		}
	}

	private void validateFolio(Map<String, Object> config) {
		List<String> missing = new ArrayList<>();
		checkPresent(config, "base-url", missing);
		checkPresent(config, "apikey", missing);
		checkDefaultAgencyCode(config, missing);

		throwIfMissing("Folio", missing);
	}

	private void validatePolaris(Map<String, Object> config) {
		List<String> missing = new ArrayList<>();
		checkPresent(config, "base-url", missing);
		checkPresent(config, "access-id", missing);
		checkPresent(config, "access-key", missing);
		checkPresent(config, "domain-id", missing);
		checkPresent(config, "logon-branch-id", missing);
		checkPresent(config, "logon-user-id", missing);
		checkPresent(config, "staff-username", missing);
		checkPresent(config, "staff-password", missing);
		checkDefaultAgencyCode(config, missing);

		// Check the nested objects. This is a good opportunity to extend to do more specific analysis
		if (!config.containsKey("papi") || !(config.get("papi") instanceof Map)) {
			missing.add("papi (object)");
		}
		if (!config.containsKey("services") || !(config.get("services") instanceof Map)) {
			missing.add("services (object)");
		}
		if (!config.containsKey("item") || !(config.get("item") instanceof Map)) {
			missing.add("item (object)");
		}

		// PolarisConfig requires each of these the first time a request needs it
		final var services = nestedObject(config, "services");
		if (services != null) {
			checkPresent(services, "organisation-id", missing, "services.");
		}

		final var item = nestedObject(config, "item");
		if (item != null) {
			for (String key : POLARIS_REQUIRED_ITEM_KEYS) {
				checkPresent(item, key, missing, "item.");
			}
		}

		throwIfMissing("Polaris", missing);
		validatePolarisWholeNumbers(config, item);
		validatePolarisShelfLocationPolicies(config);
		validatePolarisItemAgencyResolutionMethod(config);
		refusePolarisBorrowerLendingFlow(config);
		validateVirtualPatronEmail("Polaris", config);
	}

	// PolarisConfig reads these as Integer, so a value that is not one fails the first request that needs it
	private void validatePolarisWholeNumbers(Map<String, Object> config, Map<String, Object> item) {
		final var notWholeNumbers = new ArrayList<String>();

		for (String key : List.of("logon-branch-id", "logon-user-id")) {
			checkWholeNumber(config, key, "", notWholeNumbers);
		}
		for (String key : POLARIS_REQUIRED_ITEM_KEYS) {
			checkWholeNumber(item, key, "item.", notWholeNumbers);
		}
		checkWholeNumber(item, "av-renewal-limit", "item.", notWholeNumbers);

		if (!notWholeNumbers.isEmpty()) {
			throw new HttpStatusException(HttpStatus.BAD_REQUEST,
				"Invalid Polaris Configuration. These must be whole numbers: " + String.join(", ", notWholeNumbers));
		}
	}

	private static void checkWholeNumber(Map<String, Object> config, String key, String keyPrefix,
		List<String> notWholeNumbers) {

		if (isPresent(config, key) && !(config.get(key) instanceof Integer)
			&& !config.get(key).toString().strip().matches("-?\\d{1,9}")) {

			notWholeNumbers.add(keyPrefix + key);
		}
	}

	private void validatePolarisItemAgencyResolutionMethod(Map<String, Object> config) {
		final var item = nestedObject(config, "item");
		final var method = item != null ? item.get("item-agency-resolution-method") : null;

		if (method != null && !PolarisConfig.ITEM_AGENCY_RESOLUTION_METHODS.contains(method.toString())) {
			throw new HttpStatusException(HttpStatus.BAD_REQUEST, String.format(
				"Invalid Polaris Configuration. 'item.item-agency-resolution-method' must be one of %s, not '%s'.",
				String.join(", ", PolarisConfig.ITEM_AGENCY_RESOLUTION_METHODS), method));
		}
	}

	// The ILL borrowing flow stops at placement: tracking reads the ILL request as a hold and the item as a
	// placeholder. No consortium uses it, so it cannot be set until it is finished
	private void refusePolarisBorrowerLendingFlow(Map<String, Object> config) {
		if (isPresent(config, "borrower-lending-flow")) {
			throw new HttpStatusException(HttpStatus.BAD_REQUEST,
				"Invalid Polaris Configuration. 'borrower-lending-flow' is not supported; remove it.");
		}
	}

	private void validatePolarisShelfLocationPolicies(Map<String, Object> config) {
		final var mapping = config.get("shelfLocationPolicyMap");
		if (mapping == null) return;
		if (!(mapping instanceof Map<?, ?> policyMap)) {
			throw new HttpStatusException(HttpStatus.BAD_REQUEST,
				"Polaris 'shelfLocationPolicyMap' must be an object mapping shelf locations to loan policies.");
		}

		final List<String> invalidPolicies = new ArrayList<>();
		policyMap.forEach((shelfLocation, policy) -> {
			if (!(policy instanceof String policyName)) {
				invalidPolicies.add(shelfLocation + "=" + policy);
				return;
			}
			try {
				DerivedLoanPolicy.valueOf(policyName);
			} catch (IllegalArgumentException error) {
				invalidPolicies.add(shelfLocation + "=" + policyName);
			}
		});
		if (!invalidPolicies.isEmpty()) {
			throw new HttpStatusException(HttpStatus.BAD_REQUEST,
				"Polaris 'shelfLocationPolicyMap' contains invalid loan policy values "
					+ invalidPolicies + ". Allowed values: " + List.of(DerivedLoanPolicy.values()));
		}
	}

	private static void refuseInvalidLocationLoanPolicies(String system, Map<String, Object> config,
		String setting, UnaryOperator<String> matchingKey) {

		LocationLoanPolicyMap.problem(setting, config.get(setting), matchingKey).ifPresent(problem -> {
			throw new HttpStatusException(HttpStatus.BAD_REQUEST, system + " " + problem);
		});
	}

	/**
	 * Koha talks OAuth against its REST API, so the credential pair is required
	 * as well as the URL. The three "virtual" codes are declared required by
	 * KohaClientConfig, which throws on the first request without them - so
	 * accepting a config that omits them only defers the failure to a point where
	 * it is much harder to diagnose.
	 *
	 * Note the key is "api-url", NOT "base-url" as everywhere else, and the OAuth
	 * pair is snake_case; both match KohaClientConfig exactly.
	 */
	private void validateKoha(Map<String, Object> config) {
		List<String> missing = new ArrayList<>();
		checkPresent(config, "api-url", missing);
		checkPresent(config, "client_id", missing);
		checkPresent(config, "client_secret", missing);
		checkDefaultAgencyCode(config, missing);
		checkPresent(config, "sharing-library-code", missing);
		// No virtual-item-location-code. KohaHostLmsClient.createItem sets the branch and
		// nothing else, so demanding a shelving location made it required configuration
		// that no code path ever read. Alma keeps its own key - that one is used.
		checkPresent(config, "virtual-item-library-code", missing);

		// The NCIP check-in fallback is all or nothing: on, it needs its address and its token
		if ("true".equalsIgnoreCase(String.valueOf(config.get("ncip-checkin-fallback")).trim())) {
			checkPresent(config, "ncip-checkin-url", missing);
			checkPresent(config, "ncip-checkin-token", missing);
		}

		throwIfMissing("Koha", missing);
		validateVirtualPatronEmail("Koha", config);
		validateKohaBarcodePrefix(config);
	}

	// Set, it must leave room in Koha's 20-character barcode for the lender's own
	private void validateKohaBarcodePrefix(Map<String, Object> config) {
		if (!config.containsKey("virtual-item-barcode-prefix")) {
			return;
		}

		final var prefix = config.get("virtual-item-barcode-prefix");
		if (!(prefix instanceof String text) || text.isBlank()
			|| text.trim().length() >= KohaClientConfig.MAX_BARCODE_LENGTH) {

			throw new HttpStatusException(HttpStatus.BAD_REQUEST,
				"Koha 'virtual-item-barcode-prefix' must be text of 1 to %d characters, or left out."
					.formatted(KohaClientConfig.MAX_BARCODE_LENGTH - 1));
		}
	}

	private void validateVirtualPatronEmail(String system, Map<String, Object> config) {
		final var value = config.get(VirtualPatronEmail.SETTING);
		if (value != null && !VirtualPatronEmail.isAddress(value)) {
			throw new HttpStatusException(HttpStatus.BAD_REQUEST, "%s '%s' must be an email address."
				.formatted(system, VirtualPatronEmail.SETTING));
		}
	}

	/**
	 * The Foundation connector composes its behaviour from a base protocol plus
	 * per-operation overrides, so there is no single fixed key set: an NCIP host
	 * needs an NCIP endpoint and a SIP2 host needs a socket. Validating the
	 * union would reject every valid configuration, so validate the branch the
	 * config actually selects.
	 */
	private void validateFoundation(Map<String, Object> config) {
		List<String> missing = new ArrayList<>();
		checkDefaultAgencyCode(config, missing);

		final String protocol = foundationBaseProtocol(config);

		if (PROTOCOL_SIP2.equalsIgnoreCase(protocol)) {
			// Sip2Adaptor reads these from the nested "sip2" object; everything
			// else it defaults, so the socket is all that has to be stated.
			Map<String, Object> sip2 = nestedObject(config, "sip2");
			if (sip2 == null) {
				missing.add("sip2 (object)");
			} else {
				checkPresent(sip2, "host", missing, "sip2.");
				checkPresent(sip2, "port", missing, "sip2.");
			}
		} else if (PROTOCOL_NCIP.equalsIgnoreCase(protocol)) {
			// NcipAdaptor resolves the endpoint from the unified key first and
			// falls back to the legacy nested one, so either satisfies this.
			if (!isPresent(config, "ncip-endpoint-url")
				&& !isPresent(nestedObject(config, "ncip"), "endpoint")) {
				missing.add("ncip-endpoint-url");
			}
		} else {
			throw new HttpStatusException(HttpStatus.BAD_REQUEST, String.format(
				"Invalid Foundation Configuration. Unsupported 'base-protocol': %s. Supported values are: %s, %s",
				protocol, PROTOCOL_NCIP, PROTOCOL_SIP2));
		}

		throwIfMissing("Foundation", missing);
	}

	/**
	 * The OpenRS appliance is an NCIP v2.02 peer. ORSApplianceHostLMS declares
	 * the endpoint and system id required; the agency id defaults to the system
	 * id, so it is only warned about.
	 *
	 * The NCIP keys are accepted in kebab-case and camelCase because
	 * NcipHostLmsConfiguration reads both - configuration written by the DCB
	 * profile registration flow uses kebab-case.
	 * <p>
	 * 'default-agency-code' is unconditionally required here, including on a shared
	 * appliance. Unlike everywhere else it is not a resolution fallback but the
	 * agency DCB names in the NCIP party element - see hasSharedSystemConflict.
	 */
	private void validateOrsAppliance(Map<String, Object> config) {
		List<String> missing = new ArrayList<>();
		checkPresent(config, "base-url", missing);
		checkPresent(config, "default-agency-code", missing);
		checkPresent(config, "ncip-endpoint-url", missing);

		if (!isPresent(config, "ncip-system-id") && !isPresent(config, "ncipSystemId")) {
			missing.add("ncip-system-id");
		}

		throwIfMissing("OpenRS appliance", missing);
	}

	/** NCIP unless the config says otherwise, matching FoundationClient. */
	private String foundationBaseProtocol(Map<String, Object> config) {
		Object fromImperative = null;
		Map<String, Object> capabilities = nestedObject(config, "capabilities");
		if (capabilities != null) {
			Map<String, Object> imperative = nestedObject(capabilities, "imperative");
			if (imperative != null) {
				fromImperative = imperative.get("base-protocol");
			}
		}

		Object value = fromImperative != null ? fromImperative : config.get("base-protocol");
		return value == null || value.toString().isBlank()
			? PROTOCOL_NCIP
			: value.toString();
	}

	@SuppressWarnings("unchecked")
	private Map<String, Object> nestedObject(Map<String, Object> config, String key) {
		if (config == null) return null;
		Object value = config.get(key);
		return value instanceof Map ? (Map<String, Object>) value : null;
	}


	// "Warn but allow"
	public List<String> findConfigurationWarnings(String lmsClientClass, Map<String, Object> clientConfig) {
		if (lmsClientClass == null || clientConfig == null) return Collections.emptyList();

		List<String> warnings = new ArrayList<>();

		// Put the warnings here. This is for stuff that might not be essential, but it's worth noting
		if (CLASS_POLARIS.equals(lmsClientClass)) {
			// Check for shelfLocationPolicyMap
			if (!clientConfig.containsKey("shelfLocationPolicyMap") || !(clientConfig.get("shelfLocationPolicyMap") instanceof Map)) {
				warnings.add("Missing 'shelfLocationPolicyMap' in Polaris config. Defaults will be used.");
			}
		}
		if (CLASS_KOHA.equals(lmsClientClass)) {
			if (!clientConfig.containsKey("page-size")) {
				warnings.add("Missing 'page-size' in Koha config. A default will be used for harvesting.");
			}
			// Neither key is read by KohaHostLmsClient, only by KohaOaiPmhIngestSource -
			// so a Koha registered for circulation alone is a valid configuration without
			// them, which is why this warns rather than rejecting. Without them the ingest
			// source throws on construction and the harvest silently never runs.
			//
			// 'base-url' is not a duplicate of 'api-url': oai.pl is served by the OPAC,
			// while the REST API is commonly reached through the staff interface.
			if (ingestEnabled(clientConfig)) {
				if (!isPresent(clientConfig, "base-url")) {
					warnings.add("Missing 'base-url' in Koha config. OAI-PMH ingest harvests "
						+ "<base-url>/cgi-bin/koha/oai.pl and cannot run without the OPAC URL, "
						+ "e.g. https://catalogue.example.org.");
				}
				if (!isPresent(clientConfig, "metadata-prefix")) {
					warnings.add("Missing 'metadata-prefix' in Koha config. OAI-PMH ingest cannot "
						+ "run without it; use 'marcxml' unless this Koha's OAI-PMH:ConfFile "
						+ "defines another MARC format.");
				}
			}
		}
		if (CLASS_FOUNDATION.equals(lmsClientClass)) {
			// Sip2Adaptor's transport is not wired yet, so every SIP2 operation
			// fails fast. Creating the Host LMS is still allowed - the record is
			// useful ahead of the protocol slice landing - but say so now.
			if (PROTOCOL_SIP2.equalsIgnoreCase(foundationBaseProtocol(clientConfig))) {
				warnings.add("Foundation SIP2 transport is not yet implemented. SIP2 operations will fail until it is.");
			}
			if (!clientConfig.containsKey("overrides")
				&& nestedObject(nestedObject(clientConfig, "capabilities"), "imperative") == null) {
				warnings.add("No 'capabilities.imperative' block in Foundation config. Base protocol defaults will be used for every operation.");
			}
		}
		if (CLASS_ORS_APPLIANCE.equals(lmsClientClass)) {
			// ORSApplianceOaiPmhIngestSource throws on construction without one
			// of these, which surfaces as a failed harvest rather than a failed
			// create.
			if (!clientConfig.containsKey("oai-endpoint-url") && !clientConfig.containsKey("tenant-id")) {
				warnings.add("Missing 'oai-endpoint-url' or 'tenant-id' in OpenRS appliance config. Ingest cannot run without one of them.");
			}
			if (!clientConfig.containsKey("ncip-agency-id") && !clientConfig.containsKey("ncipAgencyId")) {
				warnings.add("Missing 'ncip-agency-id' in OpenRS appliance config. The NCIP system id will be used instead.");
			}
			if (!clientConfig.containsKey("ncip-peer-auth-mode")) {
				warnings.add("Missing 'ncip-peer-auth-mode' in OpenRS appliance config. Inbound NCIP peer authentication will not be enforced.");
			}
		}

		return warnings;
	}

	/** Null-tolerant: validateFoundation asks this about nested objects that may not exist. */
	/**
	 * Mirrors IngestSource.isEnabled: the key is absent on almost every Host LMS and
	 * ingest is on by default, so only an explicit falsy value turns the OAI warnings off.
	 */
	private static boolean ingestEnabled(Map<String, Object> config) {
		return MapUtils.getAsOptionalString(config, "ingest")
			.map(StringUtils::isTrue)
			.orElse(Boolean.TRUE);
	}

	private static boolean isPresent(Map<String, Object> config, String key) {
		return config != null && config.get(key) != null
			&& !config.get(key).toString().isBlank();
	}

	private void checkPresent(Map<String, Object> config, String key, List<String> missingList) {
		checkPresent(config, key, missingList, "");
	}

	/**
	 * `keyPrefix` is for keys inside a nested object, so the error names the
	 * path the user has to fix ("sip2.host") rather than a bare "host" that
	 * appears nowhere in their config.
	 */
	private void checkPresent(Map<String, Object> config, String key, List<String> missingList, String keyPrefix) {
		if (!isPresent(config, key)) {
			missingList.add(keyPrefix + key);
		}
	}

	private void throwIfMissing(String lmsName, List<String> missing) {
		if (!missing.isEmpty()) {
			throw new HttpStatusException(HttpStatus.BAD_REQUEST,
				String.format("Invalid %s Configuration. Missing required fields: %s", lmsName, String.join(", ", missing)));
		}
	}
}
