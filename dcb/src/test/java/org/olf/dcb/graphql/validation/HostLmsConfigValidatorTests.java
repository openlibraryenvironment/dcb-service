package org.olf.dcb.graphql.validation;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.hasItem;
import static org.hamcrest.Matchers.is;
import static org.hamcrest.Matchers.not;
import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;
import org.olf.dcb.core.interaction.polaris.PolarisConfig;

import io.micronaut.http.HttpStatus;
import io.micronaut.http.exceptions.HttpStatusException;

/**
 * Host LMS configuration rules that the admin API enforces.
 */
class HostLmsConfigValidatorTests {
	private static final String SIERRA = "org.olf.dcb.core.interaction.sierra.SierraLmsClient";
	private static final String ORS_APPLIANCE = "org.olf.dcb.request.lifecycle.ncip.ORSApplianceHostLMS";
	private static final String KOHA = "org.olf.dcb.core.interaction.koha.KohaHostLmsClient";
	private static final String POLARIS = "org.olf.dcb.core.interaction.polaris.PolarisLmsClient";
	private static final String FOLIO = "org.olf.dcb.core.interaction.folio.ConsortialFolioHostLmsClient";

	private final HostLmsConfigValidator validator = new HostLmsConfigValidator();

	@Test
	void shouldRejectADefaultAgencyOnASharedSystem() {
		// No single agency can stand in for an unrecognised location when the system
		// hosts several libraries - it would attribute every co-tenant's patrons,
		// including libraries outside the consortium, to whichever one was configured.
		final var config = sierraConfig();
		config.put("shared-system", true);
		config.put("default-agency-code", "some-agency");

		final var exception = assertThrows(HttpStatusException.class,
			() -> validator.validate(SIERRA, config));

		assertThat(exception.getMessage(),
			containsString("cannot be set when 'shared-system' is true"));
	}

	@Test
	void shouldNotRequireADefaultAgencyOnASharedSystem() {
		// Every adapter used to demand default-agency-code unconditionally, which made
		// a correctly configured shared system unrepresentable through the admin UI
		final var config = sierraConfig();
		config.put("shared-system", true);

		assertDoesNotThrow(() -> validator.validate(SIERRA, config));
	}

	@Test
	void shouldStillRequireADefaultAgencyOnADedicatedSystem() {
		final var exception = assertThrows(HttpStatusException.class,
			() -> validator.validate(SIERRA, sierraConfig()));

		assertThat(exception.getMessage(), containsString("default-agency-code"));
	}

	@Test
	void shouldReportTheConflictAsAPredicateForNonApiCallers() {
		// Host LMS records also arrive from application configuration at startup, which
		// never reaches this validator
		final var conflicting = Map.<String, Object>of(
			"shared-system", "true",
			"default-agency-code", "some-agency");

		assertThat(HostLmsConfigValidator.hasSharedSystemConflict(SIERRA, conflicting), is(true));
		assertThat(HostLmsConfigValidator.hasSharedSystemConflict(SIERRA, Map.of()), is(false));
		assertThat(HostLmsConfigValidator.hasSharedSystemConflict(SIERRA, null), is(false));
	}

	@Test
	void shouldAllowADefaultAgencyOnASharedAppliance() {
		// The appliance reads default-agency-code as the agency it names in every NCIP
		// party element, not as a fallback for an unmapped location. An appliance
		// fronting several libraries - which is what shared-system says - needs that
		// identity exactly as much as one fronting a single library.
		final var config = orsApplianceConfig();
		config.put("shared-system", true);
		config.put("default-agency-code", "some-agency");

		assertThat(HostLmsConfigValidator.hasSharedSystemConflict(ORS_APPLIANCE, config), is(false));

		assertDoesNotThrow(() -> validator.validate(ORS_APPLIANCE, config));
	}

	@Test
	void shouldRequireADefaultAgencyOnASharedApplianceToo() {
		final var config = orsApplianceConfig();
		config.put("shared-system", true);

		final var exception = assertThrows(HttpStatusException.class,
			() -> validator.validate(ORS_APPLIANCE, config));

		assertThat(exception.getMessage(), containsString("default-agency-code"));
	}

	@Test
	void shouldWarnWhenAKohaCannotHarvest() {
		// Neither key is part of KohaClientConfig, the admin form never asked for them,
		// and KohaOaiPmhIngestSource throws on construction without them - so a Koha
		// created through the UI produced a Host LMS that pinged and never ingested.
		final var warnings = validator.findConfigurationWarnings(KOHA, kohaConfig());

		assertThat(warnings, hasItem(containsString("base-url")));
		assertThat(warnings, hasItem(containsString("metadata-prefix")));
	}

	@Test
	void shouldNotWarnAboutHarvestingWhenTheKohaIsConfiguredToIngest() {
		final var config = kohaConfig();
		config.put("base-url", "https://catalogue.example.org");
		config.put("metadata-prefix", "marcxml");

		final var warnings = validator.findConfigurationWarnings(KOHA, config);

		assertThat(warnings, not(hasItem(containsString("base-url"))));
		assertThat(warnings, not(hasItem(containsString("metadata-prefix"))));
	}

	@Test
	void shouldNotWarnAboutHarvestingWhenIngestIsTurnedOff() {
		// A member that only borrows has nothing to contribute to the shared index, so
		// demanding OAI configuration of it would be noise rather than a warning.
		final var config = kohaConfig();
		config.put("ingest", "false");

		final var warnings = validator.findConfigurationWarnings(KOHA, config);

		assertThat(warnings, not(hasItem(containsString("base-url"))));
		assertThat(warnings, not(hasItem(containsString("metadata-prefix"))));
	}

	private static final String ALMA = "org.olf.dcb.core.interaction.alma.AlmaHostLmsClient";

	@Test
	void shouldRequireTheLibraryAndLocationCodesTheAlmaClientCannotRunWithout() {
		final var config = almaConfig();
		config.remove("sharing-library-code");
		config.remove("virtual-item-library-code");
		config.remove("virtual-item-location-code");
		config.remove("request-cancellation-reason");

		final var exception = assertThrows(HttpStatusException.class,
			() -> validator.validate(ALMA, config));

		assertThat(exception.getMessage(), containsString("sharing-library-code"));
		assertThat(exception.getMessage(), containsString("virtual-item-library-code"));
		assertThat(exception.getMessage(), containsString("virtual-item-location-code"));
		// Ex Libris documents reason as required on the cancel call, from a per-institution code table
		assertThat(exception.getMessage(), containsString("request-cancellation-reason"));
	}

	@Test
	void shouldRefuseAnAlternativeSharingLibraryThatIsTheSharingLibrary() {
		final var config = almaConfig();
		config.put("alternative-sharing-library-code", config.get("sharing-library-code"));

		final var exception = assertThrows(HttpStatusException.class,
			() -> validator.validate(ALMA, config));

		assertThat(exception.getMessage(), containsString("alternative-sharing-library-code"));
	}

	@Test
	void shouldAcceptADifferentAlternativeSharingLibrary() {
		final var config = almaConfig();
		config.put("alternative-sharing-library-code", "OTHER-LIB");

		assertDoesNotThrow(() -> validator.validate(ALMA, config));
	}

	@Test
	void shouldAcceptACompleteAlmaConfiguration() {
		assertDoesNotThrow(() -> validator.validate(ALMA, almaConfig()));
	}

	private Map<String, Object> almaConfig() {
		final Map<String, Object> config = new HashMap<>();

		config.put("base-url", "https://institution.alma.exlibrisgroup.com");
		config.put("alma-url", "https://api-eu.hosted.exlibrisgroup.com");
		config.put("apikey", "any-key");
		config.put("institution-code", "ANY_INSTITUTION");
		config.put("default-agency-code", "any-agency");
		config.put("sharing-library-code", "DCB");
		config.put("virtual-item-library-code", "DCB");
		config.put("virtual-item-location-code", "DCB-LOC");
		config.put("request-cancellation-reason", "LibraryCancelled");

		return config;
	}

	// Neither key is read anywhere in dcb-service: the warnings sent implementers to find
	// values nothing uses
	@Test
	void shouldNotWarnAboutFolioKeysNothingReads() {
		final var warnings = validator.findConfigurationWarnings(
			"org.olf.dcb.core.interaction.folio.ConsortialFolioHostLmsClient",
			Map.of("base-url", "https://folio.example.org", "apikey", "key"));

		assertThat(warnings, not(hasItem(containsString("folio-tenant"))));
		assertThat(warnings, not(hasItem(containsString("user-base-url"))));
	}

	@Test
	void shouldRequireTheValuesThePolarisClientReadsWhenARequestNeedsThem() {
		final var config = polarisConfig();
		config.put("services", Map.of());
		config.put("item", Map.of());

		final var exception = assertThrows(HttpStatusException.class,
			() -> validator.validate(POLARIS, config));

		for (String key : new String[] { "services.organisation-id", "item.ill-location-id",
			"item.fine-code-id", "item.history-action-id", "item.shelving-scheme-id",
			"item.loan-period-code-id", "item.av-loan-period-code-id", "item.renewal-limit" }) {

			assertThat(exception.getMessage(), containsString(key));
		}
	}

	@Test
	void shouldAcceptACompletePolarisConfiguration() {
		assertDoesNotThrow(() -> validator.validate(POLARIS, polarisConfig()));
	}

	@Test
	void shouldAcceptEveryItemAgencyResolutionMethodPolarisImplements() {
		for (String method : PolarisConfig.ITEM_AGENCY_RESOLUTION_METHODS) {
			final var config = polarisConfig();
			config.put("item", polarisItemConfigWith("item-agency-resolution-method", method));

			assertDoesNotThrow(() -> validator.validate(POLARIS, config));
		}
	}

	@Test
	void shouldRejectAnItemAgencyResolutionMethodPolarisDoesNotImplement() {
		final var config = polarisConfig();
		config.put("item", polarisItemConfigWith("item-agency-resolution-method", "locationid"));

		final var exception = assertThrows(HttpStatusException.class,
			() -> validator.validate(POLARIS, config));

		assertThat(exception.getMessage(), containsString("item-agency-resolution-method"));
	}

	@Test
	void shouldRefusePolarisIdsThatAreNotWholeNumbers() {
		final var config = polarisConfig();
		config.put("logon-user-id", "staff-user");
		final var item = polarisItemConfig();
		item.put("fine-code-id", "7a");
		item.put("av-renewal-limit", "two");
		config.put("item", item);

		final var exception = assertThrows(HttpStatusException.class,
			() -> validator.validate(POLARIS, config));

		assertThat(exception.getMessage(), containsString(
			"These must be whole numbers: logon-user-id, item.fine-code-id, item.av-renewal-limit"));
	}

	@Test
	void shouldAcceptPolarisIdsWrittenAsNumbersOrAsText() {
		final var config = polarisConfig();
		final var item = polarisItemConfig();
		item.put("fine-code-id", " 7 ");
		item.put("av-renewal-limit", 2);
		config.put("item", item);

		assertDoesNotThrow(() -> validator.validate(POLARIS, config));
	}

	@Test
	void shouldRefuseAnyPolarisBorrowerLendingFlow() {
		for (String flow : List.of("ILL", "STANDARD")) {
			final var config = polarisConfig();
			config.put("borrower-lending-flow", flow);

			final var exception = assertThrows(HttpStatusException.class,
				() -> validator.validate(POLARIS, config));

			assertThat(exception.getMessage(), containsString("borrower-lending-flow"));
		}
	}

	@Test
	void shouldAcceptAnEmptyPolarisBorrowerLendingFlow() {
		final var config = polarisConfig();
		config.put("borrower-lending-flow", "");

		assertDoesNotThrow(() -> validator.validate(POLARIS, config));
	}

	@Test
	void shouldAcceptAFolioWithoutARecordSyntaxBecauseItHasADefault() {
		final var config = folioConfig();
		config.remove("record-syntax");

		assertDoesNotThrow(() -> validator.validate(FOLIO, config));
	}

	private Map<String, Object> folioConfig() {
		final Map<String, Object> config = new HashMap<>();
		config.put("base-url", "https://folio.example.org");
		config.put("apikey", "any-key");
		config.put("default-agency-code", "any-agency");
		config.put("record-syntax", "oai_dc");
		return config;
	}

	// The adapter harvests 1000 at a time when it is absent, so requiring it only invited a
	// smaller guess
	@Test
	void shouldNotRequireASierraPageSize() {
		final var config = sierraConfig();
		config.remove("page-size");
		config.put("default-agency-code", "any-agency");

		assertDoesNotThrow(() -> validator.validate(SIERRA, config));
	}

	@Test
	void shouldRejectInvalidPolarisShelfLocationLoanPolicy() {
		final var config = polarisConfig();
		config.put("shelfLocationPolicyMap", Map.of("Reference", "REFERENCE"));

		final var exception = assertThrows(HttpStatusException.class,
			() -> validator.validate(POLARIS, config));

		assertThat(exception.getMessage(), containsString("Reference=REFERENCE"));
		assertThat(exception.getMessage(), containsString("REFERENCE_ONLY"));
	}

	@Test
	void shouldAcceptUnknownInAPolarisShelfLocationMapAsPolarisReadsIt() {
		final var config = polarisConfig();
		config.put("shelfLocationPolicyMap", Map.of("Reference", "UNKNOWN"));

		assertDoesNotThrow(() -> validator.validate(POLARIS, config));
	}

	@Test
	void shouldRefuseABlankLocationOrAPolicyThatIsNotText() {
		final var config = sierraConfig();
		config.put("default-agency-code", "AGENCY");
		final var policies = new HashMap<String, Object>();
		policies.put(" ", "NO_LEND");
		policies.put("ref", List.of("REFERENCE_ONLY"));
		config.put("location-loan-policies", policies);

		final var exception = assertThrows(HttpStatusException.class,
			() -> validator.validate(SIERRA, config));

		assertThat(exception.getMessage(), containsString(" =NO_LEND"));
		assertThat(exception.getMessage(), containsString("ref=[REFERENCE_ONLY]"));
	}

	@Test
	void shouldRefuseLocationLoanPoliciesThatAreNotAMap() {
		final var config = sierraConfig();
		config.put("default-agency-code", "AGENCY");
		config.put("location-loan-policies", "ref=REFERENCE_ONLY");

		final var exception = assertThrows(HttpStatusException.class,
			() -> validator.validate(SIERRA, config));

		assertThat(exception.getMessage(), containsString("must be an object mapping location codes"));
	}

	@Test
	void shouldAcceptEveryLoanPolicyButUnknown() {
		final var config = sierraConfig();
		config.put("default-agency-code", "AGENCY");
		config.put("location-loan-policies", Map.of("gen", "GENERAL", "nol", "NO_LEND", "ref", "REFERENCE_ONLY",
			"loc", "LOCAL_ONLY", "sho", "SHORT_LOAN"));

		assertDoesNotThrow(() -> validator.validate(SIERRA, config));
	}

	@Test
	void shouldAcceptOnlyAnAddressForTheVirtualPatronMailbox() {
		for (final var lmsClass : List.of(SIERRA, POLARIS, KOHA)) {
			final var config = SIERRA.equals(lmsClass) ? sierraConfig()
				: POLARIS.equals(lmsClass) ? polarisConfig() : kohaConfig();
			config.put("default-agency-code", "AGENCY");

			config.put("virtual-patron-email", "ill-notices@consortium.example.org");
			assertDoesNotThrow(() -> validator.validate(lmsClass, config), lmsClass);

			config.put("virtual-patron-email", "the ILL desk");
			final var exception = assertThrows(HttpStatusException.class,
				() -> validator.validate(lmsClass, config), lmsClass);
			assertThat(exception.getMessage(), containsString("must be an email address"));
		}
	}

	@Test
	void shouldAcceptOnlyTheSierraApiVersionsSierraServes() {
		final var config = sierraConfig();
		config.put("default-agency-code", "AGENCY");
		config.put("api-version", "v5");
		assertDoesNotThrow(() -> validator.validate(SIERRA, config));

		config.put("api-version", "6");
		final var exception = assertThrows(HttpStatusException.class,
			() -> validator.validate(SIERRA, config));
		assertThat(exception.getMessage(), containsString("[v4, v5, v6]"));
	}

	@Test
	void shouldAcceptItemOrTitleAsTheHoldsThatBlockASierraRenewal() {
		final var config = sierraConfig();
		config.put("default-agency-code", "AGENCY");

		config.put("renewal-blocking-holds", "item");
		assertDoesNotThrow(() -> validator.validate(SIERRA, config));

		config.put("renewal-blocking-holds", "title");
		assertDoesNotThrow(() -> validator.validate(SIERRA, config));
	}

	@Test
	void shouldRefuseTheHoldsThatBlockARenewalOnASystemOtherThanSierraOrPolaris() {
		final var configs = Map.of(KOHA, kohaConfig(), FOLIO, folioConfig(),
			ALMA, almaConfig(), ORS_APPLIANCE, orsApplianceConfig());

		configs.forEach((lmsClientClass, config) -> {
			config.put("renewal-blocking-holds", "title");

			final var exception = assertThrows(HttpStatusException.class,
				() -> validator.validate(lmsClientClass, config));

			assertThat(lmsClientClass, exception.getMessage(),
				containsString("'renewal-blocking-holds' is read only by Sierra and Polaris"));
		});
	}

	@Test
	void shouldAcceptItemOrTitleAsTheHoldsThatBlockAPolarisRenewal() {
		final var config = polarisConfig();

		config.put("renewal-blocking-holds", "title");
		assertDoesNotThrow(() -> validator.validate(POLARIS, config));

		config.put("renewal-blocking-holds", "Title");
		final var exception = assertThrows(HttpStatusException.class, () -> validator.validate(POLARIS, config));
		assertThat(exception.getMessage(), containsString("'renewal-blocking-holds' must be one of [item, title, title-unfilled, title-per-copy]"));
	}

	@Test
	void shouldAcceptTitleUnfilledAndTitlePerCopyForPolaris() {
		final var config = polarisConfig();

		config.put("renewal-blocking-holds", "title-unfilled");
		assertDoesNotThrow(() -> validator.validate(POLARIS, config));

		config.put("renewal-blocking-holds", "title-per-copy");
		config.put("renewal-blocking-title-holds-per-copy", 3);
		assertDoesNotThrow(() -> validator.validate(POLARIS, config));

		config.remove("renewal-blocking-title-holds-per-copy");
		final var exception = assertThrows(HttpStatusException.class, () -> validator.validate(POLARIS, config));
		assertThat(exception.getMessage(), containsString("needs 'renewal-blocking-title-holds-per-copy'"));
	}

	@Test
	void shouldAcceptTitlePerCopyForSierraWithAWholeNumberOfHoldsPerCopy() {
		final var config = sierraConfig();
		config.put("default-agency-code", "AGENCY");
		config.put("renewal-blocking-holds", "title-per-copy");

		config.put("renewal-blocking-title-holds-per-copy", 3);
		assertDoesNotThrow(() -> validator.validate(SIERRA, config));

		config.put("renewal-blocking-title-holds-per-copy", "20");
		assertDoesNotThrow(() -> validator.validate(SIERRA, config));
	}

	@Test
	void shouldRefuseTitlePerCopyWithoutAWholeNumberFromOneToTwenty() {
		final var config = sierraConfig();
		config.put("default-agency-code", "AGENCY");
		config.put("renewal-blocking-holds", "title-per-copy");

		for (final Object perCopy : java.util.Arrays.asList(null, 0, 21, "2.5", "two", "-1")) {
			if (perCopy == null) {
				config.remove("renewal-blocking-title-holds-per-copy");
			} else {
				config.put("renewal-blocking-title-holds-per-copy", perCopy);
			}

			final var exception = assertThrows(HttpStatusException.class, () -> validator.validate(SIERRA, config));

			assertThat(String.valueOf(perCopy), exception.getMessage(),
				containsString("needs 'renewal-blocking-title-holds-per-copy', a whole number from 1 to 20"));
		}
	}

	@Test
	void shouldRefuseHoldsPerCopyWithAnyOtherChoice() {
		final var config = sierraConfig();
		config.put("default-agency-code", "AGENCY");
		config.put("renewal-blocking-holds", "title");
		config.put("renewal-blocking-title-holds-per-copy", 2);

		final var exception = assertThrows(HttpStatusException.class, () -> validator.validate(SIERRA, config));

		assertThat(exception.getMessage(), containsString("is read only when 'renewal-blocking-holds' is 'title-per-copy'"));
	}

	@Test
	void shouldRefuseTheHoldsPerCopyOnASystemOtherThanSierraOrPolaris() {
		final var config = kohaConfig();
		config.put("renewal-blocking-title-holds-per-copy", 2);

		final var exception = assertThrows(HttpStatusException.class, () -> validator.validate(KOHA, config));

		assertThat(exception.getMessage(), containsString("'renewal-blocking-title-holds-per-copy' is read only by Sierra and Polaris"));
	}

	@Test
	void shouldRefuseTheCopyStatusesOnASystemOtherThanSierraOrPolaris() {
		final var config = folioConfig();
		config.put("renewal-blocking-copy-statuses", List.of("Available"));

		final var exception = assertThrows(HttpStatusException.class, () -> validator.validate(FOLIO, config));

		assertThat(exception.getMessage(), containsString("'renewal-blocking-copy-statuses' is read only by Sierra and Polaris"));
	}

	@Test
	void shouldRefuseCopyStatusesThatAreNotAListOfOneToFiftyDifferentShortNames() {
		final var fiftyOne = java.util.stream.IntStream.rangeClosed(1, 51).mapToObj(i -> "status-" + i).toList();

		for (final Object statuses : List.of("In", List.of(), List.of("In", " "), fiftyOne, List.of("In", "Out", "In"),
			List.of("x".repeat(41)), List.of("In", 7))) {

			final var config = polarisConfig();
			config.put("renewal-blocking-copy-statuses", statuses);

			final var exception = assertThrows(HttpStatusException.class, () -> validator.validate(POLARIS, config),
				String.valueOf(statuses));

			assertThat(String.valueOf(statuses), exception.getMessage(),
				containsString("'renewal-blocking-copy-statuses' must be a list of 1 to 50 different statuses"));
		}
	}

	@Test
	void shouldAcceptAListOfCopyStatusesForSierraAndPolaris() {
		final var polaris = polarisConfig();
		polaris.put("renewal-blocking-copy-statuses", List.of("In", "Out", "Held", "In-Transit"));
		assertDoesNotThrow(() -> validator.validate(POLARIS, polaris));

		final var sierra = sierraConfig();
		sierra.put("default-agency-code", "AGENCY");
		sierra.put("renewal-blocking-copy-statuses", List.of("-", "t", "!", "#"));
		assertDoesNotThrow(() -> validator.validate(SIERRA, sierra));
	}

	@Test
	void shouldAcceptTitleUnfilledForSierra() {
		final var config = sierraConfig();
		config.put("default-agency-code", "AGENCY");
		config.put("renewal-blocking-holds", "title-unfilled");

		assertDoesNotThrow(() -> validator.validate(SIERRA, config));
	}

	@Test
	void shouldRefuseAnyOtherSpellingOfTheHoldsThatBlockASierraRenewal() {
		final var config = sierraConfig();
		config.put("default-agency-code", "AGENCY");
		config.put("renewal-blocking-holds", "Title");

		final var exception = assertThrows(HttpStatusException.class,
			() -> validator.validate(SIERRA, config));

		assertThat(exception.getMessage(), containsString("'renewal-blocking-holds' must be one of [item, title, title-unfilled, title-per-copy]"));
	}

	@Test
	void shouldAcceptPhrasesASierraUsesInPlaceOfItsStandardMessages() {
		final var config = sierraConfig();
		config.put("default-agency-code", "AGENCY");
		config.put("recognised-messages", Map.of(
			"too-soon-to-renew", List.of("PLEASE WAIT BEFORE RENEWING"),
			"patron-record-problem", List.of()));

		assertDoesNotThrow(() -> validator.validate(SIERRA, config));
	}

	@Test
	void shouldRefuseMalformedPhrasesForASierrasMessages() {
		final var config = sierraConfig();
		config.put("default-agency-code", "AGENCY");

		final Map<Object, String> refused = Map.of(
			"too soon to renew", "must be an object whose keys are among [too-soon-to-renew, patron-record-problem]",
			Map.of("renew-not-allowed", List.of("x")), "'renew-not-allowed' is not one of",
			Map.of("too-soon-to-renew", "WAIT"), "'too-soon-to-renew' must be a list of phrases",
			Map.of("too-soon-to-renew", List.of(" ")), "must hold only phrases of 1 to 100 characters, none blank",
			Map.of("too-soon-to-renew", List.of(7)), "must hold only phrases of 1 to 100 characters, none blank",
			Map.of("too-soon-to-renew", List.of("x".repeat(101))), "must hold only phrases of 1 to 100 characters",
			Map.of("patron-record-problem", Collections.nCopies(11, "x")), "has 11 phrases; at most 10 are allowed");

		refused.forEach((value, expected) -> {
			config.put("recognised-messages", value);

			final var exception = assertThrows(HttpStatusException.class,
				() -> validator.validate(SIERRA, config));

			assertThat(String.valueOf(value), exception.getMessage(), containsString(expected));
		});
	}

	@Test
	void shouldRefusePhrasesForMessagesOnASystemOtherThanSierra() {
		final var configs = Map.of(POLARIS, polarisConfig(), KOHA, kohaConfig(), FOLIO, folioConfig(),
			ALMA, almaConfig(), ORS_APPLIANCE, orsApplianceConfig());

		configs.forEach((lmsClientClass, config) -> {
			config.put("recognised-messages", Map.of("too-soon-to-renew", List.of("WAIT")));

			final var exception = assertThrows(HttpStatusException.class,
				() -> validator.validate(lmsClientClass, config));

			assertThat(lmsClientClass, exception.getMessage(),
				containsString("'recognised-messages' is read only by Sierra"));
		});
	}

	@Test
	void shouldAcceptASingleCharacterAsTheSierraVirtualItemIcode2() {
		final var config = sierraConfig();
		config.put("default-agency-code", "AGENCY");
		config.put("virtual-item-icode2", "n");

		assertDoesNotThrow(() -> validator.validate(SIERRA, config));
	}

	@Test
	void shouldRefuseASierraVirtualItemIcode2ThatIsNotOneCharacter() {
		final var config = sierraConfig();
		config.put("default-agency-code", "AGENCY");

		for (Object refused : List.of("", " ", "nn", 1)) {
			config.put("virtual-item-icode2", refused);

			final var exception = assertThrows(HttpStatusException.class,
				() -> validator.validate(SIERRA, config));

			assertThat(exception.getMessage(), containsString("'virtual-item-icode2' must be a single character"));
		}
	}

	@Test
	void shouldRefuseASierraBaseUrlThatIsNotHttps() {
		final var config = sierraConfig();
		config.put("default-agency-code", "AGENCY");
		config.put("base-url", "http://sierra.example.com");

		final var exception = assertThrows(HttpStatusException.class,
			() -> validator.validate(SIERRA, config));

		assertThat(exception.getStatus(), is(HttpStatus.BAD_REQUEST));
		assertThat(exception.getMessage(), containsString("Sierra 'base-url' must use https"));
	}

	@Test
	void shouldRefuseASierraBaseUrlThatIsNotAUrl() {
		final var config = sierraConfig();
		config.put("default-agency-code", "AGENCY");
		config.put("base-url", "sierra.example.com");

		final var exception = assertThrows(HttpStatusException.class,
			() -> validator.validate(SIERRA, config));

		assertThat(exception.getMessage(), containsString("Sierra 'base-url' must use https"));
	}

	@Test
	void shouldAcceptAnHttpsSierraBaseUrlWhateverItsCase() {
		final var config = sierraConfig();
		config.put("default-agency-code", "AGENCY");
		config.put("base-url", "HTTPS://sierra.example.com:8443/");

		assertDoesNotThrow(() -> validator.validate(SIERRA, config));
	}

	private Map<String, Object> kohaConfig() {
		final Map<String, Object> config = new HashMap<>();

		// The keys KohaClientConfig itself declares required - deliberately a config
		// that validate() accepts, so the warnings are the only thing under test.
		config.put("api-url", "https://koha.example.org");
		config.put("client_id", "any-client-id");
		config.put("client_secret", "any-client-secret");
		config.put("default-agency-code", "any-agency");
		config.put("sharing-library-code", "DCB");
		config.put("virtual-item-library-code", "DCB");
		config.put("page-size", 100);

		return config;
	}

	private Map<String, Object> orsApplianceConfig() {
		final Map<String, Object> config = new HashMap<>();

		config.put("base-url", "https://appliance.example.com");
		config.put("ncip-endpoint-url", "https://appliance.example.com/ncip");
		config.put("ncip-system-id", "any-system");

		return config;
	}

	private Map<String, Object> sierraConfig() {
		final Map<String, Object> config = new HashMap<>();

		config.put("base-url", "https://sierra.example.com");
		config.put("key", "any-key");
		config.put("secret", "any-secret");
		config.put("page-size", 100);

		return config;
	}

	private Map<String, Object> polarisConfig() {
		final Map<String, Object> config = new HashMap<>();
		config.put("base-url", "https://polaris.example.org");
		config.put("access-id", "access-id");
		config.put("access-key", "access-key");
		config.put("domain-id", "domain-id");
		config.put("logon-branch-id", "73");
		config.put("logon-user-id", 1);
		config.put("staff-username", "staff");
		config.put("staff-password", "password");
		config.put("default-agency-code", "agency");
		config.put("papi", Map.of());
		config.put("services", Map.of("organisation-id", "1"));
		config.put("item", polarisItemConfig());
		return config;
	}

	private Map<String, Object> polarisItemConfig() {
		final Map<String, Object> item = new HashMap<>();
		item.put("ill-location-id", 73);
		item.put("fine-code-id", 1);
		item.put("history-action-id", 6);
		item.put("shelving-scheme-id", 1);
		item.put("loan-period-code-id", 7);
		item.put("av-loan-period-code-id", 8);
		item.put("renewal-limit", 0);
		return item;
	}

	private Map<String, Object> polarisItemConfigWith(String key, Object value) {
		final var item = polarisItemConfig();
		item.put(key, value);
		return item;
	}
}
