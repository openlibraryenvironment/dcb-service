package org.olf.dcb.rules;


import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.olf.dcb.test.PublisherUtils.singleValueFrom;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.Map;
import java.util.Optional;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

import org.olf.dcb.core.interaction.koha.dto.KohaItem;

import io.micronaut.core.annotation.NonNull;
import io.micronaut.core.convert.ConversionService;
import io.micronaut.core.io.ResourceResolver;
import io.micronaut.core.util.StringUtils;
import io.micronaut.json.tree.JsonNode;
import io.micronaut.serde.ObjectMapper;
import io.micronaut.test.extensions.junit5.annotation.MicronautTest;
import jakarta.inject.Inject;
import lombok.extern.slf4j.Slf4j;
import services.k_int.interaction.oaipmh.OaiRecord;
import services.k_int.interaction.sierra.FixedField;
import services.k_int.interaction.sierra.bibs.BibResult;
import services.k_int.interaction.sierra.items.SierraItem;

@Slf4j
@MicronautTest(propertySources = { "rulesetTests.yml", "classpath:sierra-suppression-rulesets.yml" }, contextBuilder = org.olf.dcb.test.DcbTestContainerContextBuilder.class)
public class RulesetTests {
	
	private static final String RESOURCE_SUB_PATH = Stream.ofNullable(RulesetTests.class.getPackageName())
			.map( pkg -> pkg.split("\\.") )
			.flatMap( Stream::of )
			.collect( Collectors.joining(File.separator) )
		+ File.separator;
	
	private @NonNull Optional<InputStream> getRelativeResource ( String resource ) {

		final String path = "classpath:" + RESOURCE_SUB_PATH + StringUtils.trimLeadingCharacter(resource, File.separatorChar);
		
		log.debug("Looking for resource [{}]", path);
		
		return resourceResolver.getResourceAsStream(path);
	}

	@Inject
	ObjectRulesService ruleService;
	
	@Inject
	ConversionService conversionService;
	
	@Inject
	ResourceResolver resourceResolver;
	
	@Inject
	ObjectMapper mapper;

	private JsonNode folioSources = null;
	private JsonNode sierraSources = null;
	private JsonNode kohaSources = null;

	private JsonNode parseJsonFile ( String fileName ) throws IOException {
		return mapper.readValue(getRelativeResource(fileName).get(), JsonNode.class);
	}

	@BeforeEach
	void setupFileSources() throws IOException {
		if (folioSources == null) {
			folioSources = parseJsonFile("folio-source-data.json");
		}

		if (sierraSources == null) {
			sierraSources = parseJsonFile("sierra-records.json");
		}

		if (kohaSources == null) {
			kohaSources = parseJsonFile("koha-source-data.json");
		}
	}

	@ParameterizedTest
	@CsvSource({"excluded-explicitly,false", "excluded-explicitly-true,false", "included-explicitly,true",
		"included-missing-field,true", "included-missing-field-2,true", "test-998t-variant,true"})
	void testFolio999tSuppressionFromJSON( String propertyName, boolean expected ) throws IOException {
		
		ObjectRuleset ruleset = ruleService.findByName("folio999t").block();
		assertNotNull(ruleset);
		
		JsonNode json = folioSources.get(propertyName);

		assertNotNull(json);
		
		ArrayList<String> details = new ArrayList<>();
		boolean result = ruleset.test(new AnnotatedObject(json, details));
		assertEquals(expected, result);
	}
	
	@ParameterizedTest
	@CsvSource({"excluded-explicitly,false", "excluded-explicitly-true,false", "included-explicitly,true",
		"included-missing-field,true", "included-missing-field-2,true", "test-998t-variant,true"})
	void testFolio999tSuppressionFromObjects( String propertyName, boolean expected ) throws IOException {
		
		ObjectRuleset ruleset = ruleService.findByName("folio999t").block();
		assertNotNull(ruleset);
		
		JsonNode json = folioSources.get(propertyName);
		OaiRecord target = conversionService.convertRequired(json, OaiRecord.class);

		assertNotNull(target);
		ArrayList<String> details = new ArrayList<>();
		
		boolean result = ruleset.test(new AnnotatedObject(target, details));
		assertEquals(expected, result);
	}
	
	@ParameterizedTest
	@CsvSource({"excluded-explicitly,true", "excluded-explicitly-true,true", "included-explicitly,true",
		"included-missing-field,true", "included-missing-field-2,true", "test-998t-variant,false"})
	void testFolio998tSuppressionFromJSON( String propertyName, boolean expected ) throws IOException {
		
		ObjectRuleset ruleset = ruleService.findByName("folio998t").block();
		assertNotNull(ruleset);
		
		JsonNode json = folioSources.get(propertyName);

		assertNotNull(json);
		
		ArrayList<String> details = new ArrayList<>();
		boolean result = ruleset.test(new AnnotatedObject(json, details));
		assertEquals(expected, result);
	}
	
	@ParameterizedTest
	@CsvSource({"excluded-explicitly,true", "excluded-explicitly-true,true", "included-explicitly,true",
		"included-missing-field,true", "included-missing-field-2,true", "test-998t-variant,false"})
	void testFolio998tSuppressionFromObjects( String propertyName, boolean expected ) throws IOException {
		
		ObjectRuleset ruleset = ruleService.findByName("folio998t").block();
		assertNotNull(ruleset);
		
		JsonNode json = folioSources.get(propertyName);
		OaiRecord target = conversionService.convertRequired(json, OaiRecord.class);

		assertNotNull(target);
		ArrayList<String> details = new ArrayList<>();
		
		boolean result = ruleset.test(new AnnotatedObject(target, details));
		assertEquals(expected, result);
	}
	
	/**
	 * The shipped Koha default, from application.yml rather than this test's own
	 * property source - it is what a Koha that names no ruleset of its own gets, so
	 * it is the thing worth pinning.
	 * <p>
	 * True means include. The two flags are independent: 942$n is Koha's own
	 * OpacSuppression marker ("show this to nobody") and 942$x is DCB's convention
	 * for "local only", so either alone has to be enough to drop the bib, and a
	 * catalogue that has never touched either has to be unaffected.
	 */
	@ParameterizedTest
	@CsvSource({
		"no-942-at-all,true",
		"942-without-n-or-x,true",
		"not-suppressed-explicitly,true",
		"suppressed-with-999-t,true",
		"hidden-from-everyone,false",
		"hidden-by-a-truthy-no,false",
		"hidden-by-a-truthy-2,false",
		"local-only,false",
		"local-only-yes,false",
		"both-flags-set,false"})
	void testKohaDefaultSuppressionFromJSON( String propertyName, boolean expected ) {

		ObjectRuleset ruleset = ruleService.findByName("koha-default").block();
		assertNotNull(ruleset);

		JsonNode json = kohaSources.get(propertyName);
		assertNotNull(json);

		ArrayList<String> details = new ArrayList<>();
		assertEquals(expected, ruleset.test(new AnnotatedObject(json, details)));
	}

	/**
	 * The same expectations reached through OaiRecord rather than raw JSON, because
	 * that is what the ingest path actually hands the ruleset - property resolution
	 * goes through bean introspection and the marc4j serde instead of JsonObject
	 * lookups, and the two have to agree.
	 */
	@ParameterizedTest
	@CsvSource({
		"no-942-at-all,true",
		"942-without-n-or-x,true",
		"not-suppressed-explicitly,true",
		"suppressed-with-999-t,true",
		"hidden-from-everyone,false",
		"hidden-by-a-truthy-no,false",
		"hidden-by-a-truthy-2,false",
		"local-only,false",
		"local-only-yes,false",
		"both-flags-set,false"})
	void testKohaDefaultSuppressionFromObjects( String propertyName, boolean expected ) {

		ObjectRuleset ruleset = ruleService.findByName("koha-default").block();
		assertNotNull(ruleset);

		JsonNode json = kohaSources.get(propertyName);
		assertNotNull(json);

		OaiRecord target = conversionService.convertRequired(json, OaiRecord.class);
		assertNotNull(target);

		ArrayList<String> details = new ArrayList<>();
		assertEquals(expected, ruleset.test(new AnnotatedObject(target, details)));
	}

	/**
	 * The shipped Koha ITEM default, applied by KohaHostLmsClient.getItems.
	 * <p>
	 * Pinned separately from the bib ruleset because the subject is a different shape: a
	 * KohaItem bean rather than a harvested MARC record, so property resolution goes
	 * through BeanMap and the condition has to name the JAVA property
	 * ("notForLoanStatus"), not the Koha API's "not_for_loan_status". Getting that wrong
	 * fails silently - an unresolvable property makes propertyValueAnyOf false, which the
	 * negation turns into "include", so every item would be contributed and nothing would
	 * say why. These cases are the only thing standing between that typo and production.
	 * <p>
	 * True means include.
	 */
	@Test
	void kohaItemDefaultSuppressesTheLocalOnlyNotForLoanValue() {
		final var ruleset = ruleService.findByName("koha-item-default").block();
		assertNotNull(ruleset);

		final var item = KohaItem.builder().itemId(1L).notForLoanStatus(42).build();

		assertEquals(false, ruleset.test(new AnnotatedObject(item, new ArrayList<>())),
			"not_for_loan_status 42 means local only, so the item must not be contributed");
	}

	@Test
	void kohaItemDefaultSuppressesTheLocalOnlyRestrictedValue() {
		final var ruleset = ruleService.findByName("koha-item-default").block();
		assertNotNull(ruleset);

		// A copy the library lends but does not share: restricted, not not_for_loan
		final var item = KohaItem.builder().itemId(3L).restrictedStatus(42).build();

		assertEquals(false, ruleset.test(new AnnotatedObject(item, new ArrayList<>())),
			"restricted 42 means lent locally, not shared, so the item must not be contributed");
	}

	@Test
	void kohaItemDefaultContributesOtherRestrictedValues() {
		final var ruleset = ruleService.findByName("koha-item-default").block();
		assertNotNull(ruleset);

		final var item = KohaItem.builder().itemId(4L).restrictedStatus(1).build();

		assertEquals(true, ruleset.test(new AnnotatedObject(item, new ArrayList<>())));
	}

	@Test
	void kohaItemDefaultContributesOtherNotForLoanValues() {
		final var ruleset = ruleService.findByName("koha-item-default").block();
		assertNotNull(ruleset);

		// 1 is an ordinary Koha "not for loan" - unavailable, but still the consortium's
		// business to know about. Only 42 carries the "do not share" meaning.
		final var item = KohaItem.builder().itemId(2L).notForLoanStatus(1).build();

		assertEquals(true, ruleset.test(new AnnotatedObject(item, new ArrayList<>())));
	}

	@Test
	void kohaItemDefaultIsInertOnAnItemWithNoNotForLoanStatus() {
		final var ruleset = ruleService.findByName("koha-item-default").block();
		assertNotNull(ruleset);

		// The overwhelmingly common case. An absent property must read as "include",
		// otherwise turning the ruleset on empties a library's availability.
		final var item = KohaItem.builder().itemId(3L).build();

		assertEquals(true, ruleset.test(new AnnotatedObject(item, new ArrayList<>())));
	}

	@ParameterizedTest
	@CsvSource({"include-present,true", "include-missing,true", "exclude-z,false", "exclude-s,false", "exclude-f,false", "exclude-n,false"})
	void testSierraTypeRecord( String propertyName, boolean expected ) {
		
		ObjectRuleset ruleset = ruleService.findByName("sierraff31").block();
		assertNotNull(ruleset);
		
		JsonNode target = sierraSources.get(propertyName);
		assertNotNull(target);
		
		BibResult br = conversionService.convertRequired(target, BibResult.class);
		
		ArrayList<String> details = new ArrayList<>();
		boolean result = ruleset.test(new AnnotatedObject(br, details));
		assertEquals(expected, result);
	}

	@ParameterizedTest
	@CsvSource({
		"exclude-n,false",
		"include-present,true",
		"include-missing,true",
		"ff3-listed,false",
		"ff3-unlisted,true",
		"ff3-listed-ff31-unlisted,false",
		"ff3-unlisted-ff31-listed,false"})
	void sierraBibIsNotSharedWhenFixedField3Or31CarriesASuppressionCode(String propertyName, boolean expected) {
		assertEquals(expected, sierraBibIsKept("sierra-bib-suppression-codes", propertyName));
	}

	@ParameterizedTest
	@ValueSource(strings = {"d", "n", "j", "c", "x", "b", "x  ", "b "})
	void everySuppressionCodeOnFixedField31StopsTheBibBeingShared(String code) {
		// Sierra pads fixed-field values with trailing spaces: see the "law  " location in sierra-records.json
		final var bib = BibResult.builder()
			.id("3201")
			.fixedFields(Map.of(31, FixedField.builder().label("BCODE3").value(code).build()))
			.build();

		assertEquals(false, isKept("sierra-bib-suppression-codes", bib), "code [" + code + "]");
	}

	@ParameterizedTest
	@ValueSource(strings = {"include-missing", "ff3-listed", "ff3-unlisted"})
	void pinsCurrentBehaviour_oldDisjunctiveField3RulesetAndSuppressionCodesRulesetAgreeWithoutField31(String propertyName) {
		assertEquals(sierraBibIsKept("sierra-bib-disjunctive-field-3", propertyName),
			sierraBibIsKept("sierra-bib-suppression-codes", propertyName));
	}

	@Test
	void pinsCurrentBehaviour_appendingField31ToTheOldDisjunctiveRulesetStillSharesABibWhoseField31IsListed() {
		// Absent field 3 satisfies "field 3 not present", and one satisfied condition keeps a DISJUNCTIVE bib
		assertEquals(true, sierraBibIsKept("sierra-bib-disjunctive-fields-3-and-31", "exclude-n"));
	}

	@ParameterizedTest
	@CsvSource({"60,n,false", "60,-,true", "2,n,false"})
	void sierraItemIsNotSharedWhenFixedField2Or60CarriesASuppressionCode(int field, String code, boolean expected) {
		final var item = SierraItem.builder()
			.id("3301")
			.fixedFields(Map.of(field, FixedField.builder().value(code).build()))
			.build();

		assertEquals(expected, isKept("sierra-item-suppression-codes", item));
	}

	@Test
	void sierraItemWithNoFixedFieldsIsSharedUnderTheSuppressionCodes() {
		assertEquals(true, isKept("sierra-item-suppression-codes", SierraItem.builder().id("3302").build()));
	}

	private boolean sierraBibIsKept(String rulesetName, String fixtureName) {
		final JsonNode json = sierraSources.get(fixtureName);
		assertNotNull(json, fixtureName);

		return isKept(rulesetName, conversionService.convertRequired(json, BibResult.class));
	}

	private boolean isKept(String rulesetName, Object subject) {
		final var ruleset = singleValueFrom(ruleService.findByName(rulesetName));
		assertNotNull(ruleset, rulesetName);

		return ruleset.test(new AnnotatedObject(subject, new ArrayList<>()));
	}
}
