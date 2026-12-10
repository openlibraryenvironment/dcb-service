package org.olf.dcb.graphql;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.allOf;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.empty;
import static org.hamcrest.Matchers.hasSize;
import static org.hamcrest.Matchers.is;
import static org.junit.jupiter.api.TestInstance.Lifecycle.PER_CLASS;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.mockserver.client.MockServerClient;
import org.olf.dcb.core.interaction.koha.KohaHostLmsClient;
import org.olf.dcb.core.interaction.polaris.PolarisConfig;
import org.olf.dcb.core.interaction.polaris.PolarisLmsClient;
import org.olf.dcb.core.interaction.sierra.SierraLmsClient;
import org.olf.dcb.core.interaction.sierra.SierraLocationLoanPolicy;
import org.olf.dcb.storage.HostLmsRepository;
import org.olf.dcb.test.HostLmsFixture;

import graphql.ExecutionInput;
import graphql.ExecutionResult;
import graphql.GraphQL;
import jakarta.inject.Inject;
import reactor.core.publisher.Mono;
import services.k_int.test.mockserver.MockServerMicronautTest;

@MockServerMicronautTest
@TestInstance(PER_CLASS)
class CreateHostLmsTests {
	private static final String CODE = "create-host-lms";
	private static final String CREATE = """
		mutation($input: CreateHostLmsInput!) {
			createHostLms(input: $input) { hostLms { code } }
		}""";

	@Inject
	private GraphQL graphQL;

	@Inject
	private HostLmsFixture hostLmsFixture;

	@Inject
	private HostLmsRepository hostLmsRepository;

	private MockServerClient mockServerClient;

	@BeforeAll
	void beforeAll(MockServerClient mockServerClient) {
		this.mockServerClient = mockServerClient;
	}

	@BeforeEach
	void beforeEach() {
		mockServerClient.reset();
		hostLmsFixture.deleteAll();
	}

	@AfterAll
	void afterAll() {
		hostLmsFixture.deleteAll();
	}

	@Test
	void shouldRefuseAnNcipFallbackWithoutItsToken() {
		final var config = kohaConfig();
		config.put("ncip-checkin-fallback", "true");
		config.put("ncip-checkin-url", "https://fake-koha-create/api/v1/contrib/ncip_server/ncip");

		final var result = create(KohaHostLmsClient.class, config);

		assertThat(result.getErrors(), hasSize(1));
		assertThat(result.getErrors().get(0).getMessage(), containsString("ncip-checkin-token"));
		assertThat(Mono.from(hostLmsRepository.findByCode(CODE)).blockOptional().isPresent(), is(false));
	}

	@Test
	void shouldCreateAKohaWhoseNcipFallbackIsOff() {
		final var config = kohaConfig();
		config.put("ncip-checkin-fallback", "false");

		final var result = create(KohaHostLmsClient.class, config);

		assertThat(result.getErrors(), is(empty()));
		final Map<String, Map<String, Map<String, Object>>> data = result.getData();
		assertThat(data.get("createHostLms").get("hostLms").get("code"), is(CODE));
	}

	@Test
	void shouldRefuseABlankVirtualItemBarcodePrefix() {
		final var config = kohaConfig();
		config.put("virtual-item-barcode-prefix", " ");

		final var result = create(KohaHostLmsClient.class, config);

		assertThat(result.getErrors(), hasSize(1));
		assertThat(result.getErrors().get(0).getMessage(), containsString("virtual-item-barcode-prefix"));
		assertThat(Mono.from(hostLmsRepository.findByCode(CODE)).blockOptional().isPresent(), is(false));
	}

	@Test
	void shouldRefuseAPrefixThatLeavesNoRoomForTheLendersBarcode() {
		final var config = kohaConfig();
		config.put("virtual-item-barcode-prefix", "P".repeat(20));

		final var result = create(KohaHostLmsClient.class, config);

		assertThat(result.getErrors(), hasSize(1));
		assertThat(result.getErrors().get(0).getMessage(), containsString("1 to 19 characters"));
	}

	@Test
	void shouldCreateAKohaWithAVirtualItemBarcodePrefix() {
		final var config = kohaConfig();
		config.put("virtual-item-barcode-prefix", "DCB-");

		assertThat(create(KohaHostLmsClient.class, config).getErrors(), is(empty()));
	}

	@Test
	void aSierraWhoseLocationIsMappedToSomethingThatIsNotALoanPolicyIsRefused() {
		final var config = sierraConfig();
		config.put(SierraLocationLoanPolicy.SETTING, Map.of("ref", "REFERENCE"));

		final var result = create(SierraLmsClient.class, config);

		assertThat(result.getErrors(), hasSize(1));
		assertThat(result.getErrors().get(0).getMessage(), allOf(
			containsString(SierraLocationLoanPolicy.SETTING), containsString("ref=REFERENCE"),
			containsString("REFERENCE_ONLY")));
		assertThat(Mono.from(hostLmsRepository.findByCode(CODE)).blockOptional().isPresent(), is(false));
	}

	@Test
	void aSierraThatMapsOneLocationTwiceIsRefused() {
		final var config = sierraConfig();
		config.put(SierraLocationLoanPolicy.SETTING, Map.of("ref", "REFERENCE_ONLY", "REF ", "NO_LEND"));

		final var result = create(SierraLmsClient.class, config);

		assertThat(result.getErrors(), hasSize(1));
		assertThat(result.getErrors().get(0).getMessage(), containsString("the same location as"));
	}

	@Test
	void aSierraWithLocationLoanPoliciesIsCreated() {
		final var config = sierraConfig();
		config.put(SierraLocationLoanPolicy.SETTING, Map.of("ref", "REFERENCE_ONLY", "loc", "LOCAL_ONLY"));

		assertThat(create(SierraLmsClient.class, config).getErrors(), is(empty()));
		assertThat(Mono.from(hostLmsRepository.findByCode(CODE)).blockOptional().isPresent(), is(true));
	}

	@Test
	void aPolarisWhoseShelfLocationIsMappedToSomethingThatIsNotALoanPolicyIsRefused() {
		final var config = polarisConfig();
		config.put(PolarisConfig.SHELF_LOCATION_POLICY_MAP, Map.of("Reference", "REFERENCE"));

		final var result = create(PolarisLmsClient.class, config);

		assertThat(result.getErrors(), hasSize(1));
		assertThat(result.getErrors().get(0).getMessage(), allOf(
			containsString("Reference=REFERENCE"), containsString("REFERENCE_ONLY")));
		assertThat(Mono.from(hostLmsRepository.findByCode(CODE)).blockOptional().isPresent(), is(false));
	}

	@Test
	void aPolarisWithShelfLocationPoliciesIsCreated() {
		final var config = polarisConfig();
		config.put(PolarisConfig.SHELF_LOCATION_POLICY_MAP, Map.of("Reference", "REFERENCE_ONLY"));

		assertThat(create(PolarisLmsClient.class, config).getErrors(), is(empty()));
		assertThat(Mono.from(hostLmsRepository.findByCode(CODE)).blockOptional().isPresent(), is(true));
	}

	private ExecutionResult create(Class<?> lmsClientClass, Map<String, Object> clientConfig) {
		return graphQL.execute(ExecutionInput.newExecutionInput()
			.query(CREATE)
			.variables(Map.of("input", Map.of(
				"code", CODE,
				"name", "Created Host LMS",
				"lmsClientClass", lmsClientClass.getCanonicalName(),
				"clientConfig", clientConfig)))
			.graphQLContext(Map.of("roles", List.of("CONSORTIUM_ADMIN"), "userName", "create-host-lms-tests"))
			.build());
	}

	private static Map<String, Object> kohaConfig() {
		final Map<String, Object> config = new HashMap<>();
		config.put("api-url", "https://fake-koha-create");
		config.put("client_id", "any-client-id");
		config.put("client_secret", "any-client-secret");
		config.put("default-agency-code", "any-agency");
		config.put("sharing-library-code", "DCB");
		config.put("virtual-item-library-code", "DCB");
		config.put("ingest", false);
		return config;
	}

	private static Map<String, Object> sierraConfig() {
		final Map<String, Object> config = new HashMap<>();
		config.put("base-url", "https://sierra-loan-policy-create.example.com");
		config.put("key", "any-key");
		config.put("secret", "any-secret");
		config.put("default-agency-code", "any-agency");
		config.put("ingest", false);
		return config;
	}

	private static Map<String, Object> polarisConfig() {
		final Map<String, Object> config = new HashMap<>();
		config.put("base-url", "https://polaris-loan-policy-create.example.org");
		config.put("access-id", "access-id");
		config.put("access-key", "access-key");
		config.put("domain-id", "domain-id");
		config.put("logon-branch-id", "73");
		config.put("logon-user-id", 1);
		config.put("staff-username", "staff");
		config.put("staff-password", "password");
		config.put("default-agency-code", "any-agency");
		config.put("ingest", false);
		config.put("papi", Map.of());
		config.put("services", Map.of("organisation-id", "1"));
		config.put("item", Map.of("ill-location-id", 73, "fine-code-id", 1, "history-action-id", 6,
			"shelving-scheme-id", 1, "loan-period-code-id", 7, "av-loan-period-code-id", 8, "renewal-limit", 0));
		return config;
	}
}
