package org.olf.dcb.graphql;

import static java.util.UUID.randomUUID;
import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.contains;
import static org.hamcrest.Matchers.empty;
import static org.hamcrest.Matchers.hasSize;
import static org.hamcrest.Matchers.is;
import static org.hamcrest.Matchers.nullValue;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.TestInstance.Lifecycle.PER_CLASS;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.olf.dcb.test.PublisherUtils.singleValueFrom;

import graphql.ExecutionInput;
import graphql.GraphQL;
import graphql.GraphQLContext;
import graphql.schema.DataFetchingEnvironment;
import graphql.schema.DataFetchingEnvironmentImpl;
import io.micronaut.data.r2dbc.operations.R2dbcOperations;
import io.micronaut.http.HttpStatus;
import io.micronaut.http.exceptions.HttpStatusException;
import io.micronaut.transaction.reactive.ReactiveTransactionOperations.TransactionalCallback;
import io.micronaut.transaction.reactive.ReactiveTransactionStatus;
import io.r2dbc.spi.Connection;
import io.r2dbc.spi.ConnectionFactory;
import jakarta.inject.Inject;
import java.time.Duration;
import java.time.Instant;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Function;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.olf.dcb.core.audit.AuditedWrites;
import org.olf.dcb.core.branding.BrandingValidator;
import org.olf.dcb.core.model.Announcement;
import org.olf.dcb.core.model.DataAgency;
import org.olf.dcb.core.model.DataChangeLog;
import org.olf.dcb.core.model.Library;
import org.olf.dcb.core.model.LibraryGroup;
import org.olf.dcb.core.model.ScopeLevel;
import org.olf.dcb.storage.AgencyRepository;
import org.olf.dcb.storage.AnnouncementRepository;
import org.olf.dcb.storage.DataChangeLogRepository;
import org.olf.dcb.storage.HostLmsRepository;
import org.olf.dcb.storage.LibraryContactRepository;
import org.olf.dcb.storage.LibraryGroupRepository;
import org.olf.dcb.storage.LibraryRepository;
import org.olf.dcb.storage.PersonRepository;
import org.olf.dcb.storage.RoleRepository;
import org.olf.dcb.test.AgencyFixture;
import org.olf.dcb.test.ConsortiumFixture;
import org.olf.dcb.test.DataAccess;
import org.olf.dcb.test.DcbTest;
import org.olf.dcb.test.HostLmsFixture;
import org.olf.dcb.test.LibraryFixture;
import org.reactivestreams.Publisher;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

/**
 * DCB Admin's GraphQL mutations and queries on configuration: announcements, libraries, agencies,
 * loan limits and Host LMS validation. One class, so one application context.
 */
@DcbTest
class AdminConfigurationGraphQLTests {
	/**
	 * Who may publish an announcement, and at which scope. The environment is built rather than
	 * mocked: the roles and agency claims in the context ARE the input to this decision.
	 */
	@TestInstance(PER_CLASS)
	@Nested
	class AnnouncementAuthorisationTests {

		@Inject
		private AnnouncementAuthorisation authorisation;

		@Inject
		private LibraryFixture libraryFixture;

		@Inject
		private ConsortiumFixture consortiumFixture;

		@Inject
		private LibraryGroupRepository libraryGroups;

		private Library ownLibrary;
		private Library otherLibrary;

		@BeforeEach
		void beforeEach() {
			consortiumFixture.deleteAll();
			new DataAccess().deleteAll(libraryGroups.queryAll(), g -> libraryGroups.delete(g.getId()));
			libraryFixture.deleteAll();

			ownLibrary = libraryFixture.defineLibrary("mine", null, null);
			otherLibrary = libraryFixture.defineLibrary("theirs", null, null);
		}

		@AfterAll
		void afterAll() {
			consortiumFixture.deleteAll();
			new DataAccess().deleteAll(libraryGroups.queryAll(), g -> libraryGroups.delete(g.getId()));
			libraryFixture.deleteAll();
		}

		@Test
		@DisplayName("a consortium administrator may publish at consortium scope")
		void aConsortiumAdministratorMayPublishAtConsortiumScope() {
			final var scopeId = consortiumFixture.createConsortium().getId();

			assertThat(singleValueFrom(authorisation.assertMayWrite(
				env(List.of("CONSORTIUM_ADMIN"), List.of()), ScopeLevel.CONSORTIUM, scopeId)),
				is(scopeId));
		}

		@Test
		@DisplayName("a consortium administrator may publish for a library group")
		void aConsortiumAdministratorMayPublishForAGroup() {
			final var group = (LibraryGroup) singleValueFrom(libraryGroups.save(LibraryGroup.builder()
				.id(randomUUID()).code("west").name("West region").type("REGION").build()));

			assertThat(singleValueFrom(authorisation.assertMayWrite(
				env(List.of("CONSORTIUM_ADMIN"), List.of()), ScopeLevel.LIBRARY_GROUP, group.getId())),
				is(group.getId()));
		}

		@Test
		@DisplayName("a notice for a scope that does not exist is refused, not stored for nobody")
		void aScopeThatDoesNotExistIsRefused() {
			final var exception = assertThrows(HttpStatusException.class,
				() -> singleValueFrom(authorisation.assertMayWrite(
					env(List.of("CONSORTIUM_ADMIN"), List.of()), ScopeLevel.LIBRARY_GROUP, randomUUID())));

			assertThat(exception.getStatus().getCode(), is(404));
		}

		@Test
		@DisplayName("a library administrator may not publish for a group")
		void aLibraryAdministratorMayNotPublishForAGroup() {
			final var exception = assertThrows(HttpStatusException.class,
				() -> singleValueFrom(authorisation.assertMayWrite(
					env(List.of("LIBRARY_ADMIN"), List.of("mine")), ScopeLevel.LIBRARY_GROUP, randomUUID())));

			assertThat(exception.getStatus().getCode(), is(403));
		}

		@Test
		@DisplayName("a library administrator may NOT publish at consortium scope")
		void aLibraryAdministratorMayNotPublishAtConsortiumScope() {
			// The blast-radius rule, and the reason authorisation is not simply "is this person
			// an administrator of something". A consortium notice reaches every patron of every
			// member library; a library administrator's authority stops at their own.
			final var exception = assertThrows(HttpStatusException.class,
				() -> singleValueFrom(authorisation.assertMayWrite(
					env(List.of("LIBRARY_ADMIN"), List.of("mine")),
					ScopeLevel.CONSORTIUM, randomUUID())));

			assertThat(exception.getStatus().getCode(), is(403));
		}

		@Test
		@DisplayName("a library administrator may publish for their own library")
		void aLibraryAdministratorMayPublishForTheirOwn() {
			assertThat(singleValueFrom(authorisation.assertMayWrite(
				env(List.of("LIBRARY_ADMIN"), List.of("mine")),
				ScopeLevel.LIBRARY, ownLibrary.getId())),
				is(ownLibrary.getId()));
		}

		@Test
		@DisplayName("a library administrator may not publish for somebody else's library")
		void aLibraryAdministratorMayNotPublishForAnothersLibrary() {
			// The scope arrives in the request body; the agency claims arrive in the token. This
			// is the line between the two, and it is the whole reason the scope is not simply
			// trusted.
			final var exception = assertThrows(HttpStatusException.class,
				() -> singleValueFrom(authorisation.assertMayWrite(
					env(List.of("LIBRARY_ADMIN"), List.of("mine")),
					ScopeLevel.LIBRARY, otherLibrary.getId())));

			assertThat(exception.getStatus().getCode(), is(403));
		}

		@Test
		@DisplayName("a library administrator who administers nothing may publish nothing")
		void anAdministratorOfNothingMayPublishNothing() {
			// Fails closed. An empty claim is not "everything" and must never read as it.
			final var exception = assertThrows(HttpStatusException.class,
				() -> singleValueFrom(authorisation.assertMayWrite(
					env(List.of("LIBRARY_ADMIN"), List.of()),
					ScopeLevel.LIBRARY, ownLibrary.getId())));

			assertThat(exception.getStatus().getCode(), is(403));
		}

		@Test
		@DisplayName("a reader with no administrative role may publish nothing")
		void aReaderMayPublishNothing() {
			final var exception = assertThrows(HttpStatusException.class,
				() -> singleValueFrom(authorisation.assertMayWrite(
					env(List.of("LIBRARY_READ_ONLY"), List.of("mine")),
					ScopeLevel.LIBRARY, ownLibrary.getId())));

			assertThat(exception.getStatus().getCode(), is(403));
		}

		@Test
		@DisplayName("a request carrying no roles at all is refused rather than defaulted")
		void noRolesIsRefused() {
			final var exception = assertThrows(HttpStatusException.class,
				() -> singleValueFrom(authorisation.assertMayWrite(
					envWithoutRoles(), ScopeLevel.LIBRARY, ownLibrary.getId())));

			assertThat(exception.getStatus().getCode(), is(403));
		}

		private static DataFetchingEnvironment env(Collection<String> roles,
			Collection<String> agencyCodes) {

			final var context = GraphQLContext.newContext()
				.of("roles", roles)
				.of(GraphQLSecurityContextCustomizer.AGENCY_CODES, agencyCodes)
				.build();

			return DataFetchingEnvironmentImpl.newDataFetchingEnvironment()
				.graphQLContext(context)
				.build();
		}

		private static DataFetchingEnvironment envWithoutRoles() {
			return DataFetchingEnvironmentImpl.newDataFetchingEnvironment()
				.graphQLContext(GraphQLContext.newContext().build())
				.build();
		}
	}

	@TestInstance(PER_CLASS)
	@Nested
	class AnnouncementsDataFetcherTests {
		private static final String LIST = """
			query($scopeType: String!, $scopeId: ID!) {
				announcements(scopeType: $scopeType, scopeId: $scopeId) { id headline }
			}
			""";

		@Inject
		private GraphQL graphQL;

		@Inject
		private LibraryFixture libraryFixture;

		@BeforeEach
		void beforeEach() {
			libraryFixture.deleteAll();
		}

		@AfterAll
		void afterAll() {
			libraryFixture.deleteAll();
		}

		@Test
		void aConsortiumAdministratorListsALibrarysAnnouncements() {
			final var library = libraryFixture.defineLibrary("announcements-library", null, null);

			final var result = graphQL.execute(ExecutionInput.newExecutionInput()
				.query(LIST)
				.variables(Map.of("scopeType", "LIBRARY", "scopeId", library.getId().toString()))
				.graphQLContext(Map.of("roles", List.of("CONSORTIUM_ADMIN"), "userName", "announcements-tests"))
				.build());

			assertThat(result.getErrors(), is(empty()));
			assertThat(result.<Map<String, List<?>>>getData().get("announcements"), is(empty()));
		}
	}

	@TestInstance(PER_CLASS)
	@Nested
	class DeleteAnnouncementDataFetcherTests {

		@Inject
		private DeleteAnnouncementDataFetcher deleteAnnouncement;

		@Inject
		private AnnouncementRepository announcements;

		@Inject
		private DataChangeLogRepository dataChangeLog;

		@Inject
		private LibraryFixture libraryFixture;

		private final DataAccess dataAccess = new DataAccess();

		@BeforeEach
		void beforeEach() {
			dataAccess.deleteAll(announcements.queryAll(), a -> announcements.delete(a.getId()));
			libraryFixture.deleteAll();
		}

		@AfterAll
		void afterAll() {
			beforeEach();
		}

		@Test
		void theAuditEntryForAWithdrawalNamesWhoWithdrewItAndWhy() {
			final var library = libraryFixture.defineLibrary("withdrawing", null, null);
			final var notice = (Announcement) singleValueFrom(announcements.save(Announcement.builder()
				.id(randomUUID())
				.scopeType(ScopeLevel.LIBRARY)
				.scopeId(library.getId())
				.headline("Closed on Monday")
				.body("Closed on Monday")
				.urgent(false)
				.dismissible(true)
				.startsAt(Instant.now().minus(Duration.ofDays(1)))
				.expiresAt(Instant.now().plus(Duration.ofDays(1)))
				.lastEditedBy("the publisher")
				.reason("Published")
				.build()));

			singleValueFrom(Mono.fromFuture(deleteAnnouncement.get(DataFetchingEnvironmentImpl
				.newDataFetchingEnvironment()
				.graphQLContext(GraphQLContext.newContext()
					.of("roles", List.of("CONSORTIUM_ADMIN"))
					.of("userName", "the withdrawer")
					.build())
				.arguments(Map.of("input", Map.of(
					"id", notice.getId().toString(),
					"reason", "Reopened after all")))
				.build())));

			final var deletions = Flux.from(dataChangeLog.queryAll())
				.filter(entry -> notice.getId().equals(entry.getEntityId()))
				.filter(entry -> "DELETE".equalsIgnoreCase(entry.getActionInfo()))
				.collectList()
				.block();

			assertThat(deletions, hasSize(1));
			assertThat(deletions.get(0).getLastEditedBy(), is("the withdrawer"));
			assertThat(deletions.get(0).getReason(), is("Reopened after all"));
		}
	}

	/**
	 * A created library is handed back only once its transaction has completed, and so committed:
	 * a caller reading it straight back, or its change log entry, must find it.
	 */
	@TestInstance(PER_CLASS)
	@Nested
	class CreateLibraryAfterCommitTests {
		@Inject
		private LibraryRepository libraryRepository;
		@Inject
		private PersonRepository personRepository;
		@Inject
		private LibraryContactRepository libraryContactRepository;
		@Inject
		private RoleRepository roleRepository;
		@Inject
		private AgencyRepository agencyRepository;
		@Inject
		private HostLmsRepository hostLmsRepository;
		@Inject
		private R2dbcOperations r2dbcOperations;
		@Inject
		private BrandingValidator brandingValidator;
		@Inject
		private HostLmsFixture hostLmsFixture;
		@Inject
		private AgencyFixture agencyFixture;
		@Inject
		private LibraryFixture libraryFixture;

		@BeforeEach
		void beforeEach() {
			libraryFixture.deleteAll();
			agencyFixture.deleteAll();
			hostLmsFixture.deleteAll();
			hostLmsFixture.createSierraHostLms("after-commit-sierra");
		}

		@AfterAll
		void afterAll() {
			libraryFixture.deleteAll();
			agencyFixture.deleteAll();
			hostLmsFixture.deleteAll();
		}

		@Test
		void shouldHandBackTheLibraryOnlyOnceItsTransactionHasCompleted() throws Exception {
			final var transactionCompleted = new AtomicBoolean(false);
			final var completedWhenHandedBack = new AtomicBoolean(false);

			final var dataFetcher = new CreateLibraryDataFetcher(libraryRepository, personRepository,
				libraryContactRepository, roleRepository, agencyRepository, hostLmsRepository,
				new AuditedWrites(recordingCompletion(r2dbcOperations, transactionCompleted)), brandingValidator);

			dataFetcher.get(environment(input("after-commit")))
				.thenAccept(library -> completedWhenHandedBack.set(transactionCompleted.get()))
				.get();

			assertThat(completedWhenHandedBack.get(), is(true));
		}

		private static R2dbcOperations recordingCompletion(R2dbcOperations operations, AtomicBoolean completed) {
			return new R2dbcOperations() {
				@Override
				public ConnectionFactory connectionFactory() {
					return operations.connectionFactory();
				}

				@Override
				public <T> Publisher<T> withTransaction(ReactiveTransactionStatus<Connection> status,
					TransactionalCallback<Connection, T> handler) {

					return operations.withTransaction(status, handler);
				}

				@Override
				public <T> Publisher<T> withTransaction(TransactionalCallback<Connection, T> handler) {
					return Flux.from(operations.withTransaction(handler))
						.doOnComplete(() -> completed.set(true));
				}

				@Override
				public <T> Publisher<T> withConnection(Function<Connection, Publisher<? extends T>> handler) {
					return operations.withConnection(handler);
				}
			};
		}

		private static Map<String, Object> input(String agencyCode) {
			final var input = new HashMap<String, Object>();
			input.put("agencyCode", agencyCode);
			input.put("fullName", "After Commit Library " + agencyCode);
			input.put("shortName", agencyCode);
			input.put("abbreviatedName", agencyCode);
			input.put("address", "1 Library Street");
			input.put("type", "Public");
			input.put("hostLmsCode", "after-commit-sierra");
			input.put("authProfile", "BASIC/BARCODE+PIN");
			return input;
		}

		private static DataFetchingEnvironment environment(Map<String, Object> input) {
			final var environment = mock(DataFetchingEnvironment.class);
			when(environment.getArgument("input")).thenReturn(input);
			when(environment.getGraphQlContext()).thenReturn(GraphQLContext.of(Map.of(
				"roles", List.of("ADMIN"), "userName", "a-tester")));
			return environment;
		}
	}

	/**
	 * The change log entry for a new library carries what the caller said about the change.
	 */
	@TestInstance(PER_CLASS)
	@Nested
	class CreateLibraryChangeLogTests {
		@Inject
		private CreateLibraryDataFetcher dataFetcher;

		@Inject
		private DataChangeLogRepository dataChangeLogRepository;

		@Inject
		private HostLmsFixture hostLmsFixture;

		@Inject
		private AgencyFixture agencyFixture;

		@Inject
		private LibraryFixture libraryFixture;

		@BeforeEach
		void beforeEach() {
			libraryFixture.deleteAll();
			agencyFixture.deleteAll();
			hostLmsFixture.deleteAll();
			hostLmsFixture.createSierraHostLms("change-log-sierra");
		}

		@Test
		void shouldRecordTheReasonCategoryAndReferenceItWasGiven() throws Exception {
			final var input = libraryInput("change-log-given");
			input.put("reason", "Initial setup");
			input.put("changeCategory", "Onboarding");
			input.put("changeReferenceUrl", "https://tickets.example.org/42");

			final var library = dataFetcher.get(environment(input)).get();

			assertThat(changeLogFor(library.getId()).stream().map(entry -> List.of(entry.getReason(),
					entry.getChangeCategory(), entry.getChangeReferenceUrl())).toList(),
				contains(List.of("Initial setup", "Onboarding", "https://tickets.example.org/42")));
		}

		@Test
		void shouldFallBackToTheOldWordingWhenNoneIsGiven() throws Exception {
			final var library = dataFetcher.get(environment(libraryInput("change-log-default"))).get();

			assertThat(changeLogFor(library.getId()).stream().map(entry -> List.of(entry.getReason(),
					entry.getChangeCategory())).toList(),
				contains(List.of("Adding a new library", "New member")));
		}

		private static Map<String, Object> libraryInput(String agencyCode) {
			final var input = new HashMap<String, Object>();
			input.put("agencyCode", agencyCode);
			input.put("fullName", "Change Log Library " + agencyCode);
			input.put("shortName", agencyCode);
			input.put("abbreviatedName", agencyCode);
			input.put("address", "1 Library Street");
			input.put("type", "Public");
			input.put("hostLmsCode", "change-log-sierra");
			input.put("authProfile", "BASIC/BARCODE+PIN");
			return input;
		}

		private List<DataChangeLog> changeLogFor(UUID libraryId) {
			return Flux.from(dataChangeLogRepository.queryAll())
				.filter(entry -> libraryId.equals(entry.getEntityId()))
				.collectList()
				.block();
		}

		private static DataFetchingEnvironment environment(Map<String, Object> input) {
			final var environment = mock(DataFetchingEnvironment.class);

			when(environment.getArgument("input")).thenReturn(input);
			when(environment.getGraphQlContext()).thenReturn(GraphQLContext.of(Map.of(
				"roles", List.of("ADMIN"),
				"userName", "a-tester")));

			return environment;
		}
	}

	@TestInstance(PER_CLASS)
	@Nested
	class CreateLibraryDataFetcherTests {

		private static final String HOST_LMS = "create-library-tests";

		@Inject
		private CreateLibraryDataFetcher createLibrary;

		@Inject
		private LibraryFixture libraryFixture;

		@Inject
		private AgencyFixture agencyFixture;

		@Inject
		private HostLmsFixture hostLmsFixture;

		@BeforeEach
		void beforeEach() {
			clear();
			hostLmsFixture.createFolioHostLms(HOST_LMS, "https://fake-folio", "key", "", "");
		}

		@AfterAll
		void afterAll() {
			clear();
		}

		private void clear() {
			libraryFixture.deleteAll();
			agencyFixture.deleteAll();
			hostLmsFixture.deleteAll();
		}

		@Test
		void aSupportUrlSentOnCreateIsStored() {
			final var library = create(Map.of("supportUrl", "https://help.example.org"));

			assertThat(library.getSupportUrl(), is("https://help.example.org"));
		}

		@Test
		void aSupportUrlUpdateWouldRefuseIsRefusedOnCreate() {
			final var exception = assertThrows(HttpStatusException.class,
				() -> create(Map.of("supportUrl", "help/desk")));

			assertThat(exception.getStatus().getCode(), is(400));
		}

		private Library create(Map<String, Object> extra) {
			final var input = new java.util.HashMap<String, Object>(Map.of(
				"agencyCode", "created-library",
				"fullName", "Created Library",
				"shortName", "Created",
				"abbreviatedName", "CL",
				"hostLmsCode", HOST_LMS));
			input.putAll(extra);

			return singleValueFrom(Mono.fromFuture(createLibrary.get(DataFetchingEnvironmentImpl
				.newDataFetchingEnvironment()
				.graphQLContext(GraphQLContext.newContext()
					.of("roles", List.of("CONSORTIUM_ADMIN"))
					.of("userName", "a tester")
					.build())
				.arguments(Map.of("input", input))
				.build())));
		}
	}

	@TestInstance(PER_CLASS)
	@Nested
	class UpdateAgencyDataFetcherTests {

		@Inject
		private UpdateAgencyDataFetcher updateAgency;

		@Inject
		private AgencyFixture agencyFixture;

		@BeforeEach
		void beforeEach() {
			agencyFixture.deleteAll();
		}

		@AfterAll
		void afterAll() {
			agencyFixture.deleteAll();
		}

		@ParameterizedTest
		@ValueSource(strings = {"ADMIN", "CONSORTIUM_ADMIN"})
		void anAdministratorMayUpdateAnAgency(String role) {
			agencyFixture.defineAgencyWithNoHostLms("updatable", "Updatable agency");

			final var updated = (DataAgency) singleValueFrom(Mono.fromFuture(updateAgency.get(
				env(role, Map.of("code", "updatable", "latitude", 51.5)))));

			assertThat(updated.getLatitude(), is(51.5));
			assertThat(updated.getLastEditedBy(), is("the editor"));
		}

		@Test
		void aLibraryAdministratorMayNotUpdateAnAgency() {
			agencyFixture.defineAgencyWithNoHostLms("guarded", "Guarded agency");

			final var exception = assertThrows(HttpStatusException.class,
				() -> updateAgency.get(env("LIBRARY_ADMIN", Map.of("code", "guarded", "latitude", 51.5))));

			assertThat(exception.getStatus(), is(HttpStatus.UNAUTHORIZED));
			assertThat(agencyFixture.findByCode("guarded").getLatitude(), is(nullValue()));
		}

		private static DataFetchingEnvironment env(String role, Map<String, Object> input) {
			return DataFetchingEnvironmentImpl.newDataFetchingEnvironment()
				.graphQLContext(GraphQLContext.newContext()
					.of("roles", List.of(role))
					.of("userName", "the editor")
					.build())
				.arguments(Map.of("input", input))
				.build();
		}
	}

	@TestInstance(PER_CLASS)
	@Nested
	class UpdateConsortialMaxLoansDataFetcherTests {

		@Inject
		private UpdateConsortialMaxLoansDataFetcher updateConsortialMaxLoans;

		@Inject
		private AgencyFixture agencyFixture;

		@BeforeEach
		void beforeEach() {
			agencyFixture.deleteAll();
		}

		@AfterAll
		void afterAll() {
			agencyFixture.deleteAll();
		}

		@ParameterizedTest
		@ValueSource(strings = {"ADMIN", "CONSORTIUM_ADMIN"})
		void anAdministratorMaySetTheConsortialLoanCap(String role) {
			agencyFixture.defineAgencyWithNoHostLms("capped", "Capped agency");

			final var updated = (DataAgency) singleValueFrom(Mono.fromFuture(updateConsortialMaxLoans.get(
				env(role, Map.of("code", "capped", "maxLoans", 7)))));

			assertThat(updated.getMaxConsortialLoans(), is(7));
		}

		@Test
		void aLibraryAdministratorMayNotSetTheConsortialLoanCap() {
			agencyFixture.defineAgencyWithNoHostLms("guarded", "Guarded agency");

			final var exception = assertThrows(HttpStatusException.class,
				() -> updateConsortialMaxLoans.get(env("LIBRARY_ADMIN", Map.of("code", "guarded", "maxLoans", 7))));

			assertThat(exception.getStatus(), is(HttpStatus.UNAUTHORIZED));
			assertThat(agencyFixture.findByCode("guarded").getMaxConsortialLoans(), is(nullValue()));
		}

		private static DataFetchingEnvironment env(String role, Map<String, Object> input) {
			return DataFetchingEnvironmentImpl.newDataFetchingEnvironment()
				.graphQLContext(GraphQLContext.newContext()
					.of("roles", List.of(role))
					.of("userName", "the editor")
					.build())
				.arguments(Map.of("input", input))
				.build();
		}
	}

	/**
	 * A setting that becomes required must not lock out the records saved before it: they can
	 * still be renamed, and they are held to the new rule the next time their configuration changes.
	 */
	@TestInstance(PER_CLASS)
	@Nested
	class UpdateHostLmsValidationTests {
		@Inject
		private HostLmsFixture hostLmsFixture;

		@Inject
		private UpdateHostLmsDataFetcher dataFetcher;

		@BeforeEach
		void beforeEach() {
			hostLmsFixture.deleteAll();
		}

		@Test
		void shouldRenameAnAlmaHostSavedBeforeTheCancellationReasonWasRequired() throws Exception {
			// The fixture's Alma host has no request-cancellation-reason
			final var hostLms = hostLmsFixture.createAlmaHostLms("older-alma", "http://localhost:1");

			final var result = dataFetcher.get(environment(Map.of(
				"id", hostLms.getId().toString(),
				"name", "Renamed Alma"))).get();

			assertThat(result.getHostLms().getName(), is("Renamed Alma"));
		}

		@Test
		void shouldStillRefuseAConfigurationChangeThatLacksTheRequiredSetting() {
			final var hostLms = hostLmsFixture.createAlmaHostLms("older-alma", "http://localhost:1");

			final var config = new HashMap<>(hostLms.getClientConfig());
			config.put("sharing-library-code", "OTHER");

			final var failure = assertThrows(ExecutionException.class, () -> dataFetcher.get(environment(Map.of(
				"id", hostLms.getId().toString(),
				"clientConfig", config))).get());

			assertThat(failure.getCause() instanceof HttpStatusException, is(true));
			assertThat(((HttpStatusException) failure.getCause()).getStatus(), is(HttpStatus.BAD_REQUEST));
		}

		@Test
		void clearingARulesetNameStoresNoneRatherThanABlankName() throws Exception {
			final var hostLms = hostLmsFixture.createAlmaHostLms("cleared-rulesets", "http://localhost:1");

			dataFetcher.get(environment(Map.of(
				"id", hostLms.getId().toString(),
				"suppressionRulesetName", "",
				"itemSuppressionRulesetName", "  "))).get();

			final var saved = hostLmsFixture.findByCode("cleared-rulesets");
			assertThat(saved.getSuppressionRulesetName(), is(nullValue()));
			assertThat(saved.getItemSuppressionRulesetName(), is(nullValue()));
		}

		private static DataFetchingEnvironment environment(Map<String, Object> input) {
			final var environment = mock(DataFetchingEnvironment.class);

			when(environment.getArgument("input")).thenReturn(input);
			when(environment.getGraphQlContext()).thenReturn(GraphQLContext.of(Map.of(
				"roles", List.of("ADMIN"),
				"userName", "a-tester")));

			return environment;
		}
	}

	@TestInstance(PER_CLASS)
	@Nested
	class UpdateLibraryDataFetcherScopeTests {

		@Inject
		private UpdateLibraryDataFetcher updateLibrary;

		@Inject
		private LibraryRepository libraryRepository;

		@Inject
		private LibraryFixture libraryFixture;

		private Library ownLibrary;
		private Library otherLibrary;

		@BeforeEach
		void beforeEach() {
			libraryFixture.deleteAll();

			ownLibrary = libraryFixture.defineLibrary("own-library", "Card", "PIN");
			otherLibrary = libraryFixture.defineLibrary("other-library", "Card", "PIN");
		}

		@AfterAll
		void afterAll() {
			libraryFixture.deleteAll();
		}

		@Test
		void aLibraryAdministratorMayNotEditAnotherLibrary() {
			final var exception = assertThrows(HttpStatusException.class,
				() -> update(env(List.of("LIBRARY_ADMIN"), List.of("own-library")), otherLibrary));

			assertThat(exception.getStatus().getCode(), is(403));
			assertThat(supportHoursOf(otherLibrary), is((String) null));
		}

		@Test
		void aLibraryAdministratorMayEditTheirOwnLibrary() {
			final var updated = update(env(List.of("LIBRARY_ADMIN"), List.of("own-library")), ownLibrary);

			assertThat(updated.getSupportHours(), is("9-5"));
		}

		@Test
		void aConsortiumAdministratorMayEditAnyLibrary() {
			final var updated = update(env(List.of("CONSORTIUM_ADMIN"), List.of()), otherLibrary);

			assertThat(updated.getSupportHours(), is("9-5"));
		}

		// The fetcher's future completes on the saved row, before its transaction commits, so a
		// second read can race the commit
		@Test
		void aLinkStoredBeforeTheCheckDoesNotBlockSavingTheRestOfTheRecord() {
			ownLibrary.setPatronWebsite("www.own-library.example.org");
			singleValueFrom(libraryRepository.update(ownLibrary));

			// The admin form sends every field back, including the old link it was given
			final var updated = update(env(List.of("CONSORTIUM_ADMIN"), List.of()), ownLibrary,
				Map.of("patronWebsite", "www.own-library.example.org"));

			assertThat(updated.getSupportHours(), is("9-5"));
			assertThat(updated.getPatronWebsite(), is("www.own-library.example.org"));
		}

		private Library update(DataFetchingEnvironment env, Library library) {
			return update(env, library, Map.of());
		}

		private Library update(DataFetchingEnvironment env, Library library, Map<String, Object> extra) {
			final var input = new java.util.HashMap<String, Object>(Map.of(
				"id", library.getId().toString(),
				"supportHours", "9-5",
				"reason", "Scope test"));
			input.putAll(extra);

			return singleValueFrom(Mono.fromFuture(updateLibrary.get(DataFetchingEnvironmentImpl
				.newDataFetchingEnvironment(env)
				.arguments(Map.of("input", input))
				.build())));
		}

		private String supportHoursOf(Library library) {
			return singleValueFrom(libraryRepository.findById(library.getId())).getSupportHours();
		}

		private static DataFetchingEnvironment env(Collection<String> roles,
			Collection<String> agencyCodes) {

			return DataFetchingEnvironmentImpl.newDataFetchingEnvironment()
				.graphQLContext(GraphQLContext.newContext()
					.of("roles", roles)
					.of("userName", "a tester")
					.of(GraphQLSecurityContextCustomizer.AGENCY_CODES, agencyCodes)
					.build())
				.build();
		}
	}
}
