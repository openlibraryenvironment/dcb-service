package org.olf.dcb.api;

import static java.util.concurrent.TimeUnit.SECONDS;
import static org.awaitility.Awaitility.await;
import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.hasSize;
import static org.hamcrest.Matchers.is;
import static org.hamcrest.Matchers.not;
import static org.junit.jupiter.api.TestInstance.Lifecycle.PER_CLASS;
import static org.olf.dcb.security.RoleNames.ADMINISTRATOR;
import static org.olf.dcb.security.RoleNames.LIBRARY_ADMIN;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Stream;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.olf.dcb.core.api.serde.AgencyDTO;
import org.olf.dcb.core.audit.ActorNameResolver;
import org.olf.dcb.core.model.DataHostLms;
import org.olf.dcb.graphql.GraphQLRoles;
import org.olf.dcb.graphql.DataFetchers;
import org.olf.dcb.security.TestStaticTokenValidator;
import org.olf.dcb.test.AgencyFixture;
import org.olf.dcb.test.DcbTest;
import org.olf.dcb.test.HostLmsFixture;
import org.olf.dcb.test.TransactionSql;
import org.slf4j.LoggerFactory;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import io.micronaut.http.HttpRequest;
import io.micronaut.http.client.HttpClient;
import io.micronaut.http.client.annotation.Client;
import jakarta.inject.Inject;

/**
 * The name the data change log records for a person comes from their token's claims in the
 * configured order, whichever identity provider issued it, and who they are is always the
 * token's issuer and subject. One token shape per provider, through REST and through GraphQL.
 */
@DcbTest
@TestInstance(PER_CLASS)
class DataChangeLogActorNameApiTests {
	private static final String HOST_LMS = "actor-name-sierra";

	@Inject
	@Client("/")
	private HttpClient client;
	@Inject
	private TransactionSql sql;
	@Inject
	private HostLmsFixture hostLmsFixture;
	@Inject
	private AgencyFixture agencyFixture;

	private final List<String> tokens = new ArrayList<>();
	private DataHostLms hostLms;

	/**
	 * One token shape: the claims an identity provider puts in its access token, the name
	 * Micronaut's name-key ({@code preferred_username}) would give it, and the name the log
	 * should record.
	 */
	record Shape(String description, Map<String, Object> claims, String micronautName, String recordedName) {
		String issuer() {
			return (String) claims.get("iss");
		}

		String subject() {
			return (String) claims.get("sub");
		}

		@Override
		public String toString() {
			return description;
		}
	}

	private static final Shape ZITADEL = new Shape("ZITADEL", Map.of(
		"iss", "https://northfield.zitadel.example.org",
		"sub", "284750389129384756",
		"email", "jo.smith@northfield.example.org"),
		"284750389129384756", "jo.smith@northfield.example.org");

	static Stream<Shape> shapes() {
		return Stream.of(
			new Shape("Keycloak", Map.of(
				"iss", "https://keycloak.example.org/realms/northfield",
				"sub", "5f0c8a52-1b7e-4d0e-9a51-3c2f6e8d7a10",
				"preferred_username", "jsmith",
				"email", "jo.smith@northfield.example.org"),
				"jsmith", "jsmith"),
			ZITADEL,
			new Shape("Entra v2", Map.of(
				"iss", "https://login.microsoftonline.com/7c0e4a1d-2b3f-4c5d-8e9f-a0b1c2d3e4f5/v2.0",
				"sub", "AAAAAAAAAAAAAAAAAAAAAIkzqFVrSaSaFHy782bbtaQ",
				"preferred_username", "jo.smith@westbrook.example.edu",
				"name", "Jo Smith"),
				"jo.smith@westbrook.example.edu", "jo.smith@westbrook.example.edu"),
			new Shape("Entra v1", Map.of(
				"iss", "https://sts.windows.net/7c0e4a1d-2b3f-4c5d-8e9f-a0b1c2d3e4f5/",
				"sub", "l3_roISQU222bULS9yi2k0XpqpOiMz5H3ZACo1GeXA",
				"upn", "jo.smith@westbrook.example.edu",
				"name", "Jo Smith"),
				"l3_roISQU222bULS9yi2k0XpqpOiMz5H3ZACo1GeXA", "jo.smith@westbrook.example.edu"),
			new Shape("bare", Map.of(
				"iss", "https://idp.northfield.example.org",
				"sub", "bare-subject-0005"),
				"bare-subject-0005", "bare-subject-0005"),
			new Shape("name differs from preferred_username", Map.of(
				"iss", "https://keycloak.example.org/realms/northfield",
				"sub", "9d2e7b14-6c3a-4f8e-b1d0-2a7c5e9f3b68",
				"preferred_username", "jsmith2",
				"name", "Jo Smith-Jones"),
				"jsmith2", "jsmith2"));
	}

	@BeforeAll
	void beforeAll() {
		hostLms = hostLmsFixture.createSierraHostLms(HOST_LMS);
	}

	@AfterAll
	void afterAll() {
		tokens.forEach(TestStaticTokenValidator::invalidateToken);
		agencyFixture.deleteAll();
		hostLmsFixture.deleteAll();
	}

	@ParameterizedTest
	@MethodSource("shapes")
	void aRestChangeIsRecordedUnderTheConfiguredName(Shape shape) {
		final var code = newCode();

		final var saved = client.toBlocking().retrieve(HttpRequest.POST("/agencies", agency(code))
			.bearerAuth(token(shape)), AgencyDTO.class);

		assertThat(entry(saved.getId(), "INSERT"), is(expected(shape)));
	}

	@ParameterizedTest
	@MethodSource("shapes")
	void aGraphQLChangeIsRecordedAndStampedUnderTheConfiguredName(Shape shape) {
		final var code = newCode();
		final var agency = agencyFixture.defineAgency(code, "Actor name " + code, hostLms);

		final var response = client.toBlocking().retrieve(HttpRequest.POST("/graphql", Map.of("query",
				"mutation { updateAgency(input: {code: \"%s\", maxConsortialLoans: 7, reason: \"Loan limit\"}) { id } }"
					.formatted(code)))
			.bearerAuth(token(shape)), String.class);

		assertThat(response, not(containsString("errors")));
		assertThat(entry(agency.getId(), "UPDATE"), is(expected(shape)));
		assertThat(sql.column("select last_edited_by from agency where id = $1", String.class, agency.getId()),
			is(List.of(shape.recordedName())));
	}

	@Test
	void aTokenWithNoNameClaimIsWarnedAboutOnceAnHourForItsIssuer() {
		final var issuer = "https://idp-" + UUID.randomUUID() + ".northfield.example.org";
		final var bare = new Shape("bare, warned", Map.of("iss", issuer, "sub", "warned-subject-0006"),
			"warned-subject-0006", "warned-subject-0006");

		final var warnings = warningsWhile(ActorNameResolver.class, () -> {
			client.toBlocking().retrieve(HttpRequest.POST("/agencies", agency(newCode())).bearerAuth(token(bare)), AgencyDTO.class);
			client.toBlocking().retrieve(HttpRequest.POST("/agencies", agency(newCode())).bearerAuth(token(bare)), AgencyDTO.class);
		});

		assertThat(warnings, hasSize(1));
		assertThat(warnings.get(0), containsString(issuer));
		assertThat(warnings.get(0), containsString("preferred_username"));
		assertThat(warnings.get(0), not(containsString("warned-subject-0006")));
	}

	@Test
	void aCallRefusedByTheSharedRoleCheckLogsMicronautsNameNotTheRecordedOne() {
		final var warnings = warningsWhile(GraphQLRoles.class, () -> refusedGraphQL(
			"mutation { createAgencyGroup(input: {code: \"%s\", name: \"Refused\"}) { id } }".formatted(newCode())));

		assertThat(warnings, hasSize(1));
		assertThat(warnings.get(0), containsString("Access denied for user " + ZITADEL.micronautName() + " "));
		assertThat(warnings.get(0), not(containsString(ZITADEL.recordedName())));
	}

	@Test
	void aCallRefusedByAFetchersOwnRoleCheckLogsMicronautsNameNotTheRecordedOne() {
		// This fetcher logs under DataFetchers' logger
		final var warnings = warningsWhile(DataFetchers.class, () -> refusedGraphQL(
			"mutation { updateAgencyParticipationStatus(input: {code: \"%s\", isSupplyingAgency: false}) { id } }"
				.formatted(newCode())));

		assertThat(warnings, hasSize(1));
		assertThat(warnings.get(0), containsString("Access denied for user " + ZITADEL.micronautName() + ":"));
		assertThat(warnings.get(0), not(containsString(ZITADEL.recordedName())));
	}

	private void refusedGraphQL(String mutation) {
		final var response = client.toBlocking().retrieve(HttpRequest.POST("/graphql", Map.of("query", mutation))
			.bearerAuth(token(ZITADEL, List.of(LIBRARY_ADMIN))), String.class);

		assertThat(response, containsString("Access denied"));
	}

	private String token(Shape shape) {
		return token(shape, List.of(ADMINISTRATOR));
	}

	private String token(Shape shape, List<String> roles) {
		final var token = "actor-name-" + UUID.randomUUID();
		tokens.add(token);
		TestStaticTokenValidator.add(token, shape.micronautName(), roles, shape.claims());
		return token;
	}

	private static AgencyDTO agency(String code) {
		return AgencyDTO.builder()
			.code(code)
			.name("Actor name " + code)
			.authProfile("BASIC/BARCODE+PIN")
			.hostLMSCode(HOST_LMS)
			.isSupplyingAgency(true)
			.isBorrowingAgency(true)
			.build();
	}

	private static List<String> expected(Shape shape) {
		return List.of(shape.recordedName(), shape.issuer(), shape.subject());
	}

	/**
	 * The entry's recorded name, issuer and subject, read as one row. Waits for it: the GraphQL
	 * mutations answer before their transaction commits, as they did before the change log.
	 */
	private List<String> entry(UUID entity, String action) {
		final var found = await().atMost(10, SECONDS).until(() -> sql.column("""
			select concat_ws(' | ', coalesce(last_edited_by, '-'), coalesce(actor_issuer, '-'), coalesce(actor_subject, '-'))
			from data_change_log where entity_id = $1 and action_info = $2 order by sequence desc limit 1""",
			String.class, entity, action), rows -> !rows.isEmpty());

		return List.of(found.get(0).split(" \\| "));
	}

	private List<String> warningsWhile(Class<?> source, Runnable action) {
		final var logger = (Logger) LoggerFactory.getLogger(source);
		final var captured = new ListAppender<ILoggingEvent>();
		captured.start();
		logger.addAppender(captured);
		try {
			action.run();
		}
		finally {
			logger.detachAppender(captured);
		}
		return captured.list.stream()
			.filter(event -> event.getLevel() == Level.WARN)
			.map(ILoggingEvent::getFormattedMessage)
			.toList();
	}

	private static String newCode() {
		return "AN" + UUID.randomUUID().toString().substring(0, 8);
	}
}
