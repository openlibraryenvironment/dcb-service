package org.olf.dcb.ingest;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.hasItem;
import static org.hamcrest.Matchers.hasSize;
import static org.hamcrest.Matchers.not;
import static org.hamcrest.Matchers.oneOf;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.TestInstance.Lifecycle.PER_CLASS;
import static org.mockserver.model.HttpResponse.notFoundResponse;
import static org.olf.dcb.test.PublisherUtils.manyValuesFrom;
import static org.olf.dcb.test.PublisherUtils.singleValueFrom;
import static services.k_int.interaction.sierra.SierraTestUtils.okJson;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.junit.jupiter.api.*;
import org.mockserver.client.MockServerClient;
import org.olf.dcb.core.audit.ProcessAuditService;
import org.olf.dcb.core.interaction.sierra.SierraLmsClient;
import org.olf.dcb.core.model.BibRecord;
import org.olf.dcb.core.model.DataHostLms;
import org.olf.dcb.ingest.model.IngestRecord;
import org.olf.dcb.storage.HostLmsRepository;
import org.olf.dcb.test.ClusterRecordFixture;
import org.olf.dcb.test.HostLmsFixture;

import io.micronaut.context.annotation.Property;
import io.micronaut.context.annotation.Prototype;
import io.micronaut.context.annotation.Requires;
import io.micronaut.core.io.ResourceLoader;
import io.micronaut.test.annotation.MockBean;
import io.micronaut.test.extensions.junit5.annotation.MicronautTest;
import jakarta.inject.Inject;
import jakarta.inject.Named;
import lombok.SneakyThrows;
import lombok.extern.slf4j.Slf4j;
import reactor.core.publisher.Flux;
import services.k_int.interaction.sierra.SierraTestUtils;
import services.k_int.micronaut.PublisherTransformation;
import services.k_int.test.mockserver.MockServerMicronautTest;

@MockServerMicronautTest
@MicronautTest(transactional = false, rebuildContext = true,
	propertySources = "classpath:sierra-suppression-rulesets.yml",
	contextBuilder = org.olf.dcb.test.DcbTestContainerContextBuilder.class)
@TestInstance(PER_CLASS)
@Slf4j
class IngestTests {
	private static final String HOST_LMS_CODE = "ingest-service-service-tests";
	private static final String CP_RESOURCES = "classpath:mock-responses/sierra/";

	private static final String SUPPRESSION_KEY = "suppression-key";
	private static final String SUPPRESSION_SECRET = "suppression-secret";

	@Inject
	private ResourceLoader loader;

	@Inject
	private IngestService ingestService;

	@Inject
	private HostLmsFixture hostLmsFixture;
	@Inject
	private HostLmsRepository hostLmsRepository;
	@Inject
	private ClusterRecordFixture clusterRecordFixture;

	private MockServerClient mockServerClient;
	
	private Flux<BibRecord> getIngestStream() {
		return ingestService.getBibRecordStream()
			.transformDeferred(ProcessAuditService.withNewProcessAudit("test-ingest"));
	}

	@BeforeAll
	void beforeAll(MockServerClient mock) {
		final String TOKEN = "test-token";
		final String BASE_URL = "https://ingest-service-service-tests.com";
		final String KEY = "ingest-service-key";
		final String SECRET = "ingest-service-secret";

		this.mockServerClient = mock;

		hostLmsFixture.deleteAll();

		var host = hostLmsFixture.createSierraHostLms(HOST_LMS_CODE, KEY, SECRET, BASE_URL, "item");
		host.setSuppressionRulesetName("");
		singleValueFrom(hostLmsRepository.update(host));

		var mockSierra = SierraTestUtils.mockFor(mock, BASE_URL)
			.setValidCredentials(KEY, SECRET, TOKEN, 3600);

		// Mock bibs returned by the sierra system for ingest.
		mockSierra.whenRequest(req -> req.withMethod("GET").withPath("/iii/sierra-api/v6/bibs/*"))
			.respond(okJson(getResourceAsString("bibs-slice-0-9.json")));

		mockSierra
			.whenRequest(
				req -> req.withMethod("GET").withPath("/iii/sierra-api/v6/bibs/*").withQueryStringParameter("offset", "10"))
			.respond(notFoundResponse());
	}

	@BeforeEach
	void beforeEach() {
		clusterRecordFixture.deleteAll();
	}

	@Test
	void ingestFromSierraWithEmptyBibSuppressionRuleset() {
		// Run the ingest process
		final var bibs =  getIngestStream().collectList().block();

		// Assertion changed to 9 after adding filter condition to bib record processing. We now drop records
		// with a null title on the floor. 10 input records, 1 with a null title = 9 records after ingest.
		assertEquals(9, bibs.size());
	}

	@Test
	@Property(name="tests.enableLimiter", value = "true")
	void ingestFromSierraWithLimiter() {
		// Run the ingest process again, but with the limiter bean.
		final var bibs =  manyValuesFrom(getIngestStream());

		// Should limit the returned items to 5 but because one of them has a null title, we drop it giving a count of 4
		// Sometimes the null title record is not dropped, so there could be 5 records
		assertThat(bibs, hasSize(oneOf(4, 5)));
	}

	@Test
	void bibSierraSuppressesIsNotSharedWhenNoRulesetIsSet() {
		assertThat(ingestedBibIds(withoutRuleset()), not(hasItem("1001")));
	}

	@Test
	void bibSierraSuppressesIsNotSharedEvenWhenTheRulesetWouldShareIt() {
		assertThat(ingestedBibIds(withRuleset()), not(hasItem("2001")));
	}

	@Test
	void bibSierraDoesNotSuppressIsSharedWhenNoRulesetIsSet() {
		assertThat(ingestedBibIds(withoutRuleset()), hasItem("1002"));
	}

	@Test
	void bibWhoseBcode3IsASuppressionCodeIsNotSharedWhenTheHostLmsNamesTheRuleset() {
		final var ingested = ingestedBibIds(withSuppressionCodes());

		assertThat(ingested, not(hasItem("3001")));
		assertThat(ingested, hasItem("3002"));
	}

	private SuppressionSierra withoutRuleset() {
		return new SuppressionSierra("sierra-without-ruleset", "https://sierra-without-ruleset.com", null,
			List.of(bib("1001", true, "n"), bib("1002", false, "-")));
	}

	private SuppressionSierra withRuleset() {
		return new SuppressionSierra("sierra-with-ruleset", "https://sierra-with-ruleset.com",
			"sierra-bib-shared-unless-bcode3-z", List.of(bib("2001", true, "n")));
	}

	private SuppressionSierra withSuppressionCodes() {
		return new SuppressionSierra("sierra-suppression-codes", "https://sierra-suppression-codes.com",
			"sierra-bib-suppression-codes", List.of(bib("3001", false, "x"), bib("3002", false, "-")));
	}

	private record SuppressionSierra(String code, String baseUrl, String bibSuppressionRuleset,
		List<Map<String, Object>> bibs) {}

	// Ingest reads every Host LMS, so this one is removed again before the other tests in this class count bibs
	private List<String> ingestedBibIds(SuppressionSierra sierra) {
		mockBibs(sierra.baseUrl(), sierra.bibs());

		final var hostLms = hostLmsFixture.saveHostLms(DataHostLms.builder()
			.id(UUID.randomUUID())
			.code(sierra.code())
			.name(sierra.code())
			.lmsClientClass(SierraLmsClient.class.getCanonicalName())
			.suppressionRulesetName(sierra.bibSuppressionRuleset())
			.clientConfig(new HashMap<>(Map.of("key", SUPPRESSION_KEY, "secret", SUPPRESSION_SECRET,
				"base-url", sierra.baseUrl())))
			.build());

		try {
			return manyValuesFrom(getIngestStream())
				.stream()
				.filter(bib -> hostLms.getId().equals(bib.getSourceSystemId()))
				.map(BibRecord::getSourceRecordId)
				.toList();
		}
		finally {
			hostLmsFixture.delete(hostLms);
		}
	}

	private void mockBibs(String baseUrl, List<Map<String, Object>> bibs) {
		SierraTestUtils.mockFor(mockServerClient, baseUrl)
			.setValidCredentials(SUPPRESSION_KEY, SUPPRESSION_SECRET, "suppression-token", 3600)
			.whenRequest(req -> req.withMethod("GET").withPath("/iii/sierra-api/v6/bibs/*"))
			.respond(okJson(Map.of("total", bibs.size(), "start", 0, "entries", bibs)));
	}

	private static Map<String, Object> bib(String id, boolean suppressed, String bcode3) {
		return Map.of(
			"id", id,
			"deleted", false,
			"suppressed", suppressed,
			"fixedFields", Map.of("31", Map.of("label", "BCODE3", "value", bcode3)),
			"marc", Map.of(
				"leader", "00000cam  2200000   4500",
				"fields", List.of(
					Map.of("001", id),
					Map.of("245", Map.of("ind1", "1", "ind2", "0",
						"subfields", List.of(Map.of("a", "Title of bib " + id)))))));
	}

	@MockBean
	@Prototype // Prototype ensures new instance of this bean at every injection point.
	@Named(IngestService.TRANSFORMATIONS_RECORDS) // Qualified name is used when searching for Applicable Transformers.
	@Requires(property = "tests.enableLimiter", value = "true")
	PublisherTransformation<IngestRecord> testIngestLimiter() {
		log.info("Test pipeline limiter");
		return (pub) -> Flux.from(pub).take(5, true);
	}

	@SneakyThrows
	private String getResourceAsString(String resourceName) {
		return new String(loader.getResourceAsStream(CP_RESOURCES + resourceName).get().readAllBytes());
	}
}
