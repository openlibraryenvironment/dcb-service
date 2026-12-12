package org.olf.dcb.graphql;

import static java.util.UUID.randomUUID;
import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.contains;
import static org.hamcrest.Matchers.containsInAnyOrder;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.empty;
import static org.hamcrest.Matchers.everyItem;
import static org.hamcrest.Matchers.hasEntry;
import static org.hamcrest.Matchers.hasItem;
import static org.hamcrest.Matchers.hasSize;
import static org.hamcrest.Matchers.is;
import static org.hamcrest.Matchers.not;
import static org.hamcrest.Matchers.notNullValue;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.TestInstance.Lifecycle.PER_CLASS;
import static org.olf.dcb.core.model.PatronRequest.Status.CONFIRMED;
import static org.olf.dcb.graphql.GraphQLSecurityContextCustomizer.AGENCY_CODES;
import static org.olf.dcb.test.PublisherUtils.manyValuesFrom;
import static org.olf.dcb.test.PublisherUtils.singleValueFrom;

import graphql.ExecutionInput;
import graphql.ExecutionResult;
import graphql.GraphQL;
import graphql.GraphQLContext;
import graphql.schema.DataFetchingEnvironmentImpl;
import io.micronaut.data.model.Page;
import io.micronaut.data.r2dbc.operations.R2dbcOperations;
import jakarta.inject.Inject;
import java.time.Duration;
import java.time.Instant;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import org.dataloader.DataLoaderRegistry;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.olf.dcb.core.model.DataAgency;
import org.olf.dcb.core.model.DataHostLms;
import org.olf.dcb.core.model.InactiveSupplierRequest;
import org.olf.dcb.core.model.PatronRequest;
import org.olf.dcb.core.model.PatronRequestAudit;
import org.olf.dcb.core.model.PatronRequestNote;
import org.olf.dcb.core.model.PatronRequestTag;
import org.olf.dcb.core.model.RequestNoteAuthorKind;
import org.olf.dcb.core.model.RequestTag;
import org.olf.dcb.core.model.SupplierRequest;
import org.olf.dcb.storage.PatronRequestAuditRepository;
import org.olf.dcb.storage.PatronRequestNoteRepository;
import org.olf.dcb.storage.PatronRequestTagRepository;
import org.olf.dcb.storage.RequestTagRepository;
import org.olf.dcb.storage.postgres.PostgresPatronRequestNoteRepository;
import org.olf.dcb.storage.postgres.PostgresPatronRequestTagRepository;
import org.olf.dcb.storage.postgres.PostgresRequestTagRepository;
import org.olf.dcb.test.AgencyFixture;
import org.olf.dcb.test.DcbTest;
import org.olf.dcb.test.HostLmsFixture;
import org.olf.dcb.test.InactiveSupplierRequestsFixture;
import org.olf.dcb.test.LocationFixture;
import org.olf.dcb.test.PatronFixture;
import org.olf.dcb.test.PatronRequestsFixture;
import org.olf.dcb.test.SupplierRequestsFixture;
import reactor.core.publisher.Flux;

/**
 * Patron requests through DCB Admin's GraphQL API: audit, needing attention, notes and their search,
 * and staff placement. One class, so one application context.
 */
@DcbTest
class PatronRequestGraphQLTests {
	/**
	 * A library's audit events across its requests (S-18): only requests it is party to, a page
	 * of at most 1,000, and pages that continue without overlap.
	 */
	@TestInstance(PER_CLASS)
	@Nested
	class PatronRequestAuditQueryTests {
		private static final List<String> LIBRARY_ADMIN = List.of("LIBRARY_ADMIN");
		private static final int OWN_EVENTS = 1030;

		private static final String AUDITS = """
			query($q: String, $page: Int, $size: Int) {
			  audits(query: $q, pageno: $page, pagesize: $size, order: "auditDate", orderBy: "DESC") {
			    totalSize
			    pageable { number }
			    content { id auditDate patronRequest { id } }
			  }
			}""";

		@Inject
		private GraphQL graphQL;
		@Inject
		private PatronRequestAuditRepository audits;
		@Inject
		private AgencyFixture agencyFixture;
		@Inject
		private HostLmsFixture hostLmsFixture;
		@Inject
		private PatronFixture patronFixture;
		@Inject
		private PatronRequestsFixture patronRequestsFixture;

		private UUID ownRequestId;

		@BeforeAll
		void beforeAll() {
			deleteAll();

			final var hostLms = hostLmsFixture.createDummyHostLms("AUDIT_Q_LMS");
			final var own = agencyFixture.defineAgency("AUDIT_Q_OWN", "Own Library", hostLms);
			final var other = agencyFixture.defineAgency("AUDIT_Q_OTHER", "Other Library", hostLms);

			final var ownRequest = request(hostLms, own, "own-patron");
			final var otherRequest = request(hostLms, other, "other-patron");
			ownRequestId = ownRequest.getId();

			final var start = Instant.parse("2026-10-01T00:00:00Z");
			for (int index = 0; index < OWN_EVENTS; index++) {
				audit(ownRequest, start.plusSeconds(index * 60L));
			}
			for (int index = 0; index < 5; index++) {
				audit(otherRequest, start.plusSeconds(index * 60L));
			}
		}

		@AfterAll
		void deleteAll() {
			patronRequestsFixture.deleteAll();
			patronFixture.deleteAllPatrons();
			agencyFixture.deleteAll();
			hostLmsFixture.deleteAll();
		}

		@Test
		void aLibrarySeesEventsOnlyOnRequestsItIsPartyTo() {
			final var page = page(null, 0, 100);

			assertThat(page.get("totalSize"), is(OWN_EVENTS));
			assertThat(requestIdsOf(page), everyItem(is(ownRequestId.toString())));
		}

		@Test
		void aPageOf1000IsHonoured() {
			// DCB Admin's export asks for pages of 1,000 and counts its pages from that size
			final var page = page(null, 0, 1000);

			assertThat(contentOf(page), hasSize(1000));
			assertThat(page.get("totalSize"), is(OWN_EVENTS));
		}

		@Test
		void aPageHoldsAtMost1000WhateverIsAskedFor() {
			assertThat(contentOf(page(null, 0, 1001)), hasSize(1000));
			assertThat(contentOf(page(null, 0, 5000)), hasSize(1000));
		}

		@Test
		void theNextPageContinuesWithoutOverlap() {
			final var first = idsOf(page(null, 0, 100));
			final var second = idsOf(page(null, 1, 100));

			final var both = new HashSet<>(first);
			both.retainAll(second);

			assertThat(first, hasSize(100));
			assertThat(second, hasSize(100));
			assertThat(both, is(empty()));
		}

		private PatronRequest request(org.olf.dcb.core.model.DataHostLms hostLms,
			org.olf.dcb.core.model.DataAgency agency, String patronHome) {

			final var patron = patronFixture.savePatron(patronHome);
			final var identity = patronFixture.saveIdentityAndReturn(patron, hostLms, patronHome + "-id",
				true, "-", patronHome, agency);

			return patronRequestsFixture.savePatronRequest(PatronRequest.builder()
				.id(randomUUID())
				.patron(patron)
				.requestingIdentity(identity)
				.status(PatronRequest.Status.CONFIRMED)
				.build());
		}

		private void audit(PatronRequest request, Instant when) {
			singleValueFrom(audits.save(PatronRequestAudit.builder()
				.id(randomUUID())
				.patronRequest(request)
				.auditDate(when)
				.briefDescription("Checked")
				.fromStatus(PatronRequest.Status.CONFIRMED)
				.toStatus(PatronRequest.Status.CONFIRMED)
				.build()));
		}

		private Map<String, Object> page(String query, int pageno, int pagesize) {
			final ExecutionResult result = graphQL.execute(ExecutionInput.newExecutionInput()
				.query(AUDITS)
				.variables(query == null
					? Map.of("page", pageno, "size", pagesize)
					: Map.of("q", query, "page", pageno, "size", pagesize))
				.graphQLContext(Map.of("roles", LIBRARY_ADMIN, AGENCY_CODES, List.of("AUDIT_Q_OWN"),
					"userName", "staff", "currentUser", "staff-sub"))
				.build());

			assertThat("errors: " + result.getErrors(), result.getErrors(), is(empty()));
			final Map<String, Object> data = result.getData();
			return cast(data.get("audits"));
		}

		private static List<Map<String, Object>> contentOf(Map<String, Object> page) {
			return cast(page.get("content"));
		}

		private static List<String> idsOf(Map<String, Object> page) {
			return contentOf(page).stream().map(event -> (String) event.get("id")).toList();
		}

		private static List<String> requestIdsOf(Map<String, Object> page) {
			return contentOf(page).stream()
				.map(event -> (String) ((Map<?, ?>) event.get("patronRequest")).get("id"))
				.toList();
		}

		@SuppressWarnings("unchecked")
		private static <T> T cast(Object value) {
			return (T) value;
		}
	}

	@TestInstance(PER_CLASS)
	@Nested
	class PatronRequestNeedsAttentionQueryTests {
		private static final String REQUESTS = """
			query($q: String!) {
			  patronRequests(query: $q) { content { id needsAttention } }
			}""";

		@Inject
		private GraphQL graphQL;
		@Inject
		private PatronFixture patronFixture;
		@Inject
		private PatronRequestsFixture patronRequestsFixture;

		private UUID failedCheckout;
		private UUID quiet;

		@BeforeAll
		void beforeAll() {
			deleteAll();

			final var patron = patronFixture.savePatron("needs-attention");

			failedCheckout = patronRequestsFixture.savePatronRequest(PatronRequest.builder()
				.id(randomUUID())
				.patron(patron)
				.status(PatronRequest.Status.LOANED)
				.needsAttention(true)
				.build()).getId();

			quiet = patronRequestsFixture.savePatronRequest(PatronRequest.builder()
				.id(randomUUID())
				.patron(patron)
				.status(PatronRequest.Status.LOANED)
				.build()).getId();
		}

		@AfterAll
		void deleteAll() {
			patronRequestsFixture.deleteAll();
			patronFixture.deleteAllPatrons();
		}

		@Test
		void listsOnlyTheRequestsThatNeedAttention() {
			final var result = execute("needsAttention:true AND (id:%s OR id:%s)".formatted(failedCheckout, quiet));

			assertThat("errors: " + result.getErrors(), result.getErrors(), is(empty()));
			assertThat(ids(result), contains(failedCheckout.toString()));
		}

		private ExecutionResult execute(String query) {
			return graphQL.execute(ExecutionInput.newExecutionInput()
				.query(REQUESTS)
				.variables(Map.of("q", query))
				.graphQLContext(Map.of("roles", List.of("CONSORTIUM_ADMIN")))
				.build());
		}

		private static List<String> ids(ExecutionResult result) {
			final Map<String, Map<String, List<Map<String, Object>>>> data = result.getData();

			return data.get("patronRequests").get("content").stream()
				.map(request -> (String) request.get("id"))
				.toList();
		}
	}

	/**
	 * The tagCode and noteText fields of the patron request query, in the shapes DCB Admin sends them.
	 */
	@TestInstance(PER_CLASS)
	@Nested
	class PatronRequestNoteSearchTests {
		private static final List<String> CONSORTIUM_ADMIN = List.of("CONSORTIUM_ADMIN");
		private static final List<String> LIBRARY_ADMIN = List.of("LIBRARY_ADMIN");

		private static final String SEARCH = """
			query($q: String!) {
			  patronRequests(query: $q, pagesize: 100) { content { description } }
			}""";

		@Inject
		private GraphQL graphQL;
		@Inject
		private PatronRequestNoteRepository noteWriter;
		@Inject
		private PatronRequestTagRepository tagWriter;
		@Inject
		private PostgresPatronRequestNoteRepository notes;
		@Inject
		private PostgresPatronRequestTagRepository appliedTags;

		@Inject
		private AgencyFixture agencyFixture;
		@Inject
		private HostLmsFixture hostLmsFixture;
		@Inject
		private PatronFixture patronFixture;
		@Inject
		private PatronRequestsFixture patronRequestsFixture;
		@Inject
		private SupplierRequestsFixture supplierRequestsFixture;

		private DataHostLms hostLms;
		private UUID otherSymbols;

		@BeforeAll
		void beforeAll() {
			deleteAll();

			hostLms = hostLmsFixture.createDummyHostLms("SEARCH_LMS");
			final var borrower = agencyFixture.defineAgency("SRCH_B", "Borrowing Library", hostLms);
			agencyFixture.defineAgency("SRCH_S", "Supplying Library", hostLms);
			final var stranger = agencyFixture.defineAgency("SRCH_X", "Stranger Library", hostLms);

			final var mine = request("mine", borrower);
			supplierRequestsFixture.saveSupplierRequest(SupplierRequest.builder()
				.id(randomUUID())
				.patronRequest(PatronRequest.builder().id(mine).build())
				.localItemId("item-mine")
				.hostLmsCode("SEARCH_LMS")
				.localAgency("SRCH_S")
				.isActive(true)
				.build());

			tag(mine, "DAMAGED", "SRCH_B");
			tag(mine, "DAMAGED", "SRCH_S");
			tag(mine, "DAMAGED", null);
			note(mine, "SRCH_B", "Returned with WATER damage: see \"photo\"");
			note(mine, "SRCH_S", "Also water stained");

			final var others = request("other", stranger);
			tag(others, "DAMAGED", "SRCH_X");
			note(others, "SRCH_X", "Some water damage too");

			final var symbols = request("symbols", borrower);
			tag(symbols, "SLOW_TO_SHIP", "SRCH_B");
			note(symbols, "SRCH_B", "Discount 50% applied");
			note(symbols, "SRCH_B", "Shelf code A_1");
			note(symbols, "SRCH_B", "Path C:\\temp");

			otherSymbols = request("lookalikes", borrower);
			note(otherSymbols, "SRCH_B", "Discount 500 applied");
			note(otherSymbols, "SRCH_B", "Shelf code AB1");
			note(otherSymbols, "SRCH_B", "Path C:temp");
		}

		@AfterAll
		void deleteAll() {
			singleValueFrom(notes.deleteAll());
			singleValueFrom(appliedTags.deleteAll());
			patronRequestsFixture.deleteAll();
			patronFixture.deleteAllPatrons();
			agencyFixture.deleteAll();
			hostLmsFixture.deleteAll();
		}

		@Test
		void aTagCodeFindsEachRequestCarryingItOnceWhoeverAppliedIt() {
			final var found = search("tagCode:DAMAGED", CONSORTIUM_ADMIN, List.of());

			assertThat("three parties tagged \"mine\", and it is listed once", found, hasSize(2));
			assertThat(found, containsInAnyOrder("mine", "other"));
		}

		@Test
		void tagCodesCombineLikeAnyOtherField() {
			assertThat(search("(tagCode:DAMAGED OR tagCode:SLOW_TO_SHIP)", CONSORTIUM_ADMIN, List.of()),
				containsInAnyOrder("mine", "other", "symbols"));
			assertThat(search("*:* AND NOT (tagCode:DAMAGED)", CONSORTIUM_ADMIN, List.of()),
				containsInAnyOrder("symbols", "lookalikes"));
			assertThat(search("tagCode:DAMAGED AND patronAgencyCode:SRCH_X", CONSORTIUM_ADMIN, List.of()),
				containsInAnyOrder("other"));
		}

		@Test
		void aLibrarySearchingByTagSeesOnlyRequestsInItsScope() {
			assertThat(search("tagCode:DAMAGED", LIBRARY_ADMIN, List.of("SRCH_B")), containsInAnyOrder("mine"));
			assertThat(search("tagCode:DAMAGED", LIBRARY_ADMIN, List.of("SRCH_S")), containsInAnyOrder("mine"));
			assertThat(search("tagCode:DAMAGED", LIBRARY_ADMIN, List.of("SRCH_X")), containsInAnyOrder("other"));
			assertThat("a negated tag does not reach past the scope either",
				search("*:* AND NOT (tagCode:DAMAGED)", LIBRARY_ADMIN, List.of("SRCH_X")), is(empty()));
		}

		@Test
		void aQuotedPhraseWithSpacesAColonAndAnEscapedQuoteMatchesNoteText() {
			assertThat(search("noteText:\"with water damage: see \\\"photo\\\"\"", CONSORTIUM_ADMIN, List.of()),
				containsInAnyOrder("mine"));
		}

		@Test
		void noteTextIgnoresCaseAndListsARequestWithSeveralMatchingNotesOnce() {
			final var found = search("noteText:water", CONSORTIUM_ADMIN, List.of());

			assertThat(found, hasSize(2));
			assertThat(found, containsInAnyOrder("mine", "other"));
			assertThat(search("noteText:\"WATER DAMAGE\"", CONSORTIUM_ADMIN, List.of()),
				containsInAnyOrder("mine", "other"));
		}

		@Test
		void aLibrarySearchingNoteTextSeesOnlyRequestsInItsScope() {
			assertThat(search("noteText:water", LIBRARY_ADMIN, List.of("SRCH_B")), containsInAnyOrder("mine"));
			assertThat(search("noteText:water", LIBRARY_ADMIN, List.of("SRCH_X")), containsInAnyOrder("other"));
		}

		@Test
		void likeMetacharactersInNoteTextAreLiteral() {
			assertThat(search("noteText:\"50%\"", CONSORTIUM_ADMIN, List.of()), containsInAnyOrder("symbols"));
			assertThat(search("noteText:\"code A_1\"", CONSORTIUM_ADMIN, List.of()), containsInAnyOrder("symbols"));
			assertThat(search("noteText:\"C:\\\\temp\"", CONSORTIUM_ADMIN, List.of()), containsInAnyOrder("symbols"));
		}

		@Test
		void aRetractedNoteNeverMatches() {
			final String noteId = (String) data(execute("""
					mutation($id: ID!) { addPatronRequestNote(patronRequestId: $id, body: "Withdrawn remark") { id } }""",
					Map.of("id", otherSymbols.toString()), LIBRARY_ADMIN, List.of("SRCH_B")),
				"addPatronRequestNote").get("id");

			assertThat(search("noteText:\"withdrawn remark\"", CONSORTIUM_ADMIN, List.of()),
				containsInAnyOrder("lookalikes"));

			data(execute("mutation($id: ID!) { retractPatronRequestNote(id: $id) { id } }",
				Map.of("id", noteId), LIBRARY_ADMIN, List.of("SRCH_B")), "retractPatronRequestNote");

			assertThat(search("noteText:\"withdrawn remark\"", CONSORTIUM_ADMIN, List.of()), is(empty()));
		}

		@Test
		void noteTextShorterThanThreeCharactersIsRefused() {
			for (var query : List.of("noteText:ab", "noteText:\"  ab  \"", "noteText:\"\"")) {
				assertThat(query, errorOf(execute(SEARCH, Map.of("q", query), CONSORTIUM_ADMIN, List.of())),
					containsString("Cannot filter on noteText: search for at least 3 characters."));
			}
		}

		@Test
		void aTagCodeOutsideTheVocabularyShapeIsRefused() {
			assertThat(errorOf(execute(SEARCH, Map.of("q", "tagCode:\"not a code\""), CONSORTIUM_ADMIN, List.of())),
				containsString("Cannot filter on tagCode: \"not a code\" is not a tag code."));
		}

		@Test
		void noteAndTagFieldsApplyOnlyToPatronRequests() {
			final var result = execute("""
				query($q: String!) { agencies(query: $q) { content { code } } }""",
				Map.of("q", "tagCode:DAMAGED"), CONSORTIUM_ADMIN, List.of());

			assertThat(errorOf(result), containsString("Cannot filter on tagCode: it applies only to patron requests."));
		}

		private UUID request(String description, DataAgency borrower) {
			final var patron = patronFixture.savePatron("home");
			final var identity = patronFixture.saveIdentityAndReturn(patron, hostLms, "patron-" + description,
				true, "-", "home", borrower);

			return patronRequestsFixture.savePatronRequest(PatronRequest.builder()
				.id(randomUUID())
				.patron(patron)
				.requestingIdentity(identity)
				.description(description)
				.status(PatronRequest.Status.REQUEST_PLACED_AT_SUPPLYING_AGENCY)
				.build()).getId();
		}

		private void tag(UUID requestId, String tagCode, String agencyCode) {
			singleValueFrom(tagWriter.save(PatronRequestTag.builder()
				.id(randomUUID())
				.patronRequestId(requestId)
				.tagCode(tagCode)
				.authorKind(agencyCode == null ? RequestNoteAuthorKind.CONSORTIUM : RequestNoteAuthorKind.LIBRARY)
				.agencyCode(agencyCode)
				.dateCreated(Instant.now())
				.build()));
		}

		private void note(UUID requestId, String agencyCode, String body) {
			singleValueFrom(noteWriter.save(PatronRequestNote.builder()
				.id(randomUUID())
				.patronRequestId(requestId)
				.authorKind(RequestNoteAuthorKind.LIBRARY)
				.agencyCode(agencyCode)
				.body(body)
				.dateCreated(Instant.now())
				.build()));
		}

		private List<String> search(String query, List<String> roles, List<String> agencies) {
			final Map<String, Object> page = data(execute(SEARCH, Map.of("q", query), roles, agencies),
				"patronRequests");
			final List<Map<String, Object>> content = cast(page.get("content"));

			return content.stream().map(request -> (String) request.get("description")).toList();
		}

		private ExecutionResult execute(String query, Map<String, Object> variables, List<String> roles,
			List<String> agencies) {

			return graphQL.execute(ExecutionInput.newExecutionInput()
				.query(query)
				.variables(variables)
				.graphQLContext(Map.of("roles", roles, AGENCY_CODES, agencies))
				.build());
		}

		private static Map<String, Object> data(ExecutionResult result, String field) {
			assertThat("errors: " + result.getErrors(), result.getErrors(), is(empty()));

			final Map<String, Object> data = result.getData();
			return cast(data.get(field));
		}

		private static String errorOf(ExecutionResult result) {
			assertThat(result.getErrors(), hasSize(1));

			return result.getErrors().get(0).getMessage();
		}

		@SuppressWarnings("unchecked")
		private static <T> T cast(Object value) {
			assertThat(value, is(notNullValue()));
			return (T) value;
		}
	}

	@TestInstance(PER_CLASS)
	@Nested
	class PatronRequestNotesTests {
		private static final List<String> LIBRARY_ADMIN = List.of("LIBRARY_ADMIN");
		private static final List<String> CONSORTIUM_ADMIN = List.of("CONSORTIUM_ADMIN");

		private static final Set<String> STARTING_TAGS =
			Set.of("DAMAGED", "MISSING_PIECES", "PATRON_CONTACTED", "RETURN_DISPUTED", "SLOW_TO_SHIP");

		private static final String USER_NAME = "jane.librarian";
		private static final String USER_EMAIL = "jane@library.example";
		private static final String USER_SUB = "subject-7f3a";

		private static final String ADD_NOTE = """
			mutation($id: ID!, $body: String!, $agency: String) {
			  addPatronRequestNote(patronRequestId: $id, body: $body, agencyCode: $agency) {
			    id authorKind agencyCode libraryName body retracted retractedBy
			  }
			}""";

		private static final String RETRACT_NOTE = """
			mutation($id: ID!) {
			  retractPatronRequestNote(id: $id) { id body retracted retractedBy }
			}""";

		private static final String TAG = """
			mutation($id: ID!, $tag: String!, $agency: String) {
			  tagPatronRequest(patronRequestId: $id, tagCode: $tag, agencyCode: $agency) { code label agencyCodes consortium }
			}""";

		private static final String UNTAG = """
			mutation($id: ID!, $tag: String!) {
			  untagPatronRequest(patronRequestId: $id, tagCode: $tag) { code agencyCodes consortium }
			}""";

		private static final String REQUEST_WITH_NOTES = """
			query($q: String!, $size: Int) {
			  patronRequests(query: $q) {
			    content {
			      id involvedAgencyCodes
			      notes(pagesize: $size) { totalSize content { body agencyCode authorKind } }
			      tags { code agencyCodes consortium }
			    }
			  }
			}""";

		@Inject
		private GraphQL graphQL;
		@Inject
		private R2dbcOperations r2dbcOperations;
		@Inject
		private PatronRequestNoteDataFetchers noteDataFetchers;
		@Inject
		private PatronRequestNoteRepository noteWriter;
		@Inject
		private PostgresPatronRequestNoteRepository notes;
		@Inject
		private PostgresPatronRequestTagRepository appliedTags;
		@Inject
		private PostgresRequestTagRepository vocabulary;
		@Inject
		private RequestTagRepository vocabularyWriter;

		@Inject
		private AgencyFixture agencyFixture;
		@Inject
		private HostLmsFixture hostLmsFixture;
		@Inject
		private LocationFixture locationFixture;
		@Inject
		private PatronFixture patronFixture;
		@Inject
		private PatronRequestsFixture patronRequestsFixture;
		@Inject
		private SupplierRequestsFixture supplierRequestsFixture;
		@Inject
		private InactiveSupplierRequestsFixture inactiveSupplierRequestsFixture;

		private UUID requestId;

		@BeforeAll
		void beforeAll() {
			deleteAll();

			final var hostLms = hostLmsFixture.createDummyHostLms("NOTES_LMS");
			final var borrower = agencyFixture.defineAgency("NOTES_B", "Borrowing Library", hostLms);
			agencyFixture.defineAgency("NOTES_S", "Supplying Library", hostLms);
			agencyFixture.defineAgency("NOTES_E", "Earlier Library", hostLms);
			final var pickup = agencyFixture.defineAgency("NOTES_P", "Pickup Library", hostLms);
			agencyFixture.defineAgency("NOTES_X", "Stranger Library", hostLms);

			final var pickupLocation = locationFixture.createPickupLocation(pickup);
			final var patron = patronFixture.savePatron("home");
			final var identity = patronFixture.saveIdentityAndReturn(patron, hostLms, "patron-1",
				true, "-", "home", borrower);

			final var request = patronRequestsFixture.savePatronRequest(PatronRequest.builder()
				.id(randomUUID())
				.patron(patron)
				.requestingIdentity(identity)
				.pickupLocationCode(pickupLocation.getId().toString())
				.status(PatronRequest.Status.REQUEST_PLACED_AT_SUPPLYING_AGENCY)
				.build());

			supplierRequestsFixture.saveSupplierRequest(SupplierRequest.builder()
				.id(randomUUID())
				.patronRequest(request)
				.localItemId("item-current")
				.hostLmsCode("NOTES_LMS")
				.localAgency("NOTES_S")
				.isActive(true)
				.build());

			inactiveSupplierRequestsFixture.save(InactiveSupplierRequest.builder()
				.id(randomUUID())
				.patronRequest(request)
				.localItemId("item-earlier")
				.hostLmsCode("NOTES_LMS")
				.localAgency("NOTES_E")
				.build());

			requestId = request.getId();
		}

		// deleteAll() is not @SingleResult: read as a single value it is cancelled, and about 1 delete in 10 rolls back
		@BeforeEach
		void deleteNotesAndTags() {
			manyValuesFrom(notes.deleteAll());
			manyValuesFrom(appliedTags.deleteAll());
		}

		@AfterAll
		void deleteAll() {
			manyValuesFrom(notes.deleteAll());
			manyValuesFrom(appliedTags.deleteAll());
			for (var code : List.of("TEST_TAG", "RETIRED_TAG", "KEEP_TAG", "SPARE_TAG", "COLOUR_TAG", "PLAIN_TAG", "HEX_TAG")) {
				singleValueFrom(vocabulary.deleteById(code));
			}
			patronRequestsFixture.deleteAll();
			patronFixture.deleteAllPatrons();
			locationFixture.deleteAll();
			agencyFixture.deleteAll();
			hostLmsFixture.deleteAll();
		}

		@Test
		void aLibraryInvolvedInTheRequestWritesANoteInItsOwnName() {
			final var note = data(addNote(LIBRARY_ADMIN, List.of("NOTES_B"), "Arrived wet", null), "addPatronRequestNote");

			assertThat(note, hasEntry("authorKind", "LIBRARY"));
			assertThat(note, hasEntry("agencyCode", "NOTES_B"));
			assertThat(note, hasEntry("libraryName", "Borrowing Library"));
			assertThat(note, hasEntry("body", "Arrived wet"));
			assertThat(note, hasEntry("retracted", false));
		}

		@Test
		void thePickupLibraryCanWriteANote() {
			assertThat(data(addNote(LIBRARY_ADMIN, List.of("NOTES_P"), "Collected", null), "addPatronRequestNote"),
				hasEntry("agencyCode", "NOTES_P"));
		}

		@Test
		void anEarlierSupplierNeitherWritesNorSeesTheRequest() {
			assertThat(errorOf(addNote(LIBRARY_ADMIN, List.of("NOTES_E"), "We could not ship", null)),
				containsString("does not belong to your library"));

			final Map<String, Object> page = data(execute(REQUEST_WITH_NOTES, Map.of("q", "id:" + requestId),
				LIBRARY_ADMIN, List.of("NOTES_E")), "patronRequests");
			final List<Map<String, Object>> content = cast(page.get("content"));
			assertThat(content, is(empty()));
		}

		@Test
		void aLibraryNotInvolvedIsRefusedAsIfTheRequestDidNotExist() {
			final var refused = errorOf(addNote(LIBRARY_ADMIN, List.of("NOTES_X"), "Not mine", null));
			final var unknown = errorOf(execute(ADD_NOTE, Map.of("id", randomUUID().toString(), "body", "x"),
				LIBRARY_ADMIN, List.of("NOTES_X")));

			assertThat(refused, containsString("does not belong to your library"));
			assertThat(unknown, containsString("does not belong to your library"));
		}

		@Test
		void readOnlyStaffCannotWriteANote() {
			assertThat(errorOf(addNote(List.of("LIBRARY_READ_ONLY"), List.of("NOTES_B"), "Read only", null)),
				containsString("Access denied"));
		}

		@Test
		void consortiumStaffWriteAsTheConsortiumWhateverAgencyTheyHoldOrName() {
			final var note = data(addNote(List.of("CONSORTIUM_ADMIN", "LIBRARY_ADMIN"), List.of("NOTES_B"),
				"Consortium note", "NOTES_B"), "addPatronRequestNote");

			assertThat(note, hasEntry("authorKind", "CONSORTIUM"));
			assertThat(note, hasEntry("agencyCode", null));
			assertThat(note, hasEntry("libraryName", null));
		}

		@Test
		void aCallerHoldingSeveralInvolvedAgenciesMustNameOneOfThem() {
			final var holder = List.of("NOTES_B", "NOTES_P", "NOTES_X");

			assertThat(errorOf(addNote(LIBRARY_ADMIN, holder, "Which?", null)), containsString("Name the library"));
			assertThat(data(addNote(LIBRARY_ADMIN, holder, "As pickup", "NOTES_P"), "addPatronRequestNote"),
				hasEntry("agencyCode", "NOTES_P"));
			assertThat(errorOf(addNote(LIBRARY_ADMIN, holder, "As stranger", "NOTES_X")),
				containsString("does not belong to your library"));
		}

		@Test
		void theStoredNoteAndTheResponseCarryNoUserIdentity() {
			final var response = addNote(LIBRARY_ADMIN, List.of("NOTES_B"), "Identity check", null);

			final var rows = query("SELECT CAST(row_to_json(n) AS text) FROM patron_request_note n");
			assertThat(rows, hasSize(1));

			for (var text : List.of(rows.get(0), response.getData().toString())) {
				assertThat(text, not(containsString(USER_NAME)));
				assertThat(text, not(containsString(USER_EMAIL)));
				assertThat(text, not(containsString(USER_SUB)));
			}
		}

		@Test
		void aNoteIsPlainTextOfBoundedLength() {
			assertThat(errorOf(addNote(LIBRARY_ADMIN, List.of("NOTES_B"), "   ", null)), containsString("between 1 and"));
			assertThat(errorOf(addNote(LIBRARY_ADMIN, List.of("NOTES_B"), "x".repeat(2001), null)),
				containsString("between 1 and"));
		}

		@Test
		void aRequestHoldsAtMostTwoHundredNotes() {
			Flux.range(0, 200)
				.concatMap(i -> noteWriter.save(PatronRequestNote.builder()
					.id(randomUUID())
					.patronRequestId(requestId)
					.authorKind(RequestNoteAuthorKind.LIBRARY)
					.agencyCode("NOTES_B")
					.body("note " + i)
					.dateCreated(Instant.now().minusSeconds(1000 - i))
					.build()))
				.blockLast(Duration.ofMinutes(2));

			assertThat(errorOf(addNote(LIBRARY_ADMIN, List.of("NOTES_B"), "One too many", null)),
				containsString("maximum of 200"));
		}

		@Test
		void notesAreReadNewestFirstAndAtMostFiftyAtATime() {
			Flux.range(0, 60)
				.concatMap(i -> noteWriter.save(PatronRequestNote.builder()
					.id(randomUUID())
					.patronRequestId(requestId)
					.authorKind(RequestNoteAuthorKind.LIBRARY)
					.agencyCode("NOTES_B")
					.body("note " + i)
					.dateCreated(Instant.now().minusSeconds(1000 - i))
					.build()))
				.blockLast(Duration.ofMinutes(2));

			final var request = onlyRequest(execute(REQUEST_WITH_NOTES,
				Map.of("q", "id:" + requestId, "size", 500), LIBRARY_ADMIN, List.of("NOTES_P")));

			final Map<String, Object> page = cast(request.get("notes"));
			final List<Map<String, Object>> content = cast(page.get("content"));

			assertThat(page, hasEntry("totalSize", 60));
			assertThat(content, hasSize(50));
			assertThat(content.get(0), hasEntry("body", "note 59"));
		}

		@Test
		void everyPartyCanReadTheRequestAndItsInvolvedAgencies() {
			addNote(LIBRARY_ADMIN, List.of("NOTES_S"), "Shipped", null);

			final var request = onlyRequest(execute(REQUEST_WITH_NOTES, Map.of("q", "id:" + requestId),
				LIBRARY_ADMIN, List.of("NOTES_P")));

			final List<String> involved = cast(request.get("involvedAgencyCodes"));
			assertThat(involved, containsInAnyOrder("NOTES_B", "NOTES_S", "NOTES_P"));

			final Map<String, Object> page = cast(request.get("notes"));
			assertThat(page, hasEntry("totalSize", 1));
		}

		@Test
		void theNotesResolverChecksInvolvementItselfWhenHandedARequest() throws Exception {
			addNote(LIBRARY_ADMIN, List.of("NOTES_B"), "Private to the parties", null);
			execute(TAG, Map.of("id", requestId.toString(), "tag", "DAMAGED"), LIBRARY_ADMIN, List.of("NOTES_B"));

			final var dataLoaders = new DataLoaderRegistry();
			final var env = DataFetchingEnvironmentImpl.newDataFetchingEnvironment()
				.source(PatronRequest.builder().id(requestId).build())
				.arguments(Map.of())
				.graphQLContext(GraphQLContext.of(Map.<Object, Object>of(
					"roles", LIBRARY_ADMIN, AGENCY_CODES, List.of("NOTES_X"))))
				.dataLoaderRegistry(dataLoaders)
				.build();

			final Page<PatronRequestNote> page = noteDataFetchers.notesOfPatronRequest().get(env).get();
			assertThat(page.getContent(), is(empty()));

			final var tags = noteDataFetchers.tagsOfPatronRequest().get(env);
			dataLoaders.dispatchAll();
			assertThat(tags.get(), is(empty()));
			assertThat(noteDataFetchers.involvedAgencyCodesOfPatronRequest().get(env).get(), is(empty()));
		}

		@Test
		void aLibraryRetractsItsOwnNoteAndNoOtherLibrarys() {
			final String noteId = (String) data(addNote(LIBRARY_ADMIN, List.of("NOTES_B"), "Wrong request", null),
				"addPatronRequestNote").get("id");

			assertThat(errorOf(execute(RETRACT_NOTE, Map.of("id", noteId), LIBRARY_ADMIN, List.of("NOTES_S"))),
				containsString("does not belong to your library"));

			final var retracted = data(execute(RETRACT_NOTE, Map.of("id", noteId), LIBRARY_ADMIN, List.of("NOTES_B")),
				"retractPatronRequestNote");

			assertThat(retracted, hasEntry("body", null));
			assertThat(retracted, hasEntry("retracted", true));
			assertThat(retracted, hasEntry("retractedBy", "LIBRARY"));
		}

		@Test
		void consortiumStaffRetractAnyNoteAndOnlyTheyRetractTheConsortiums() {
			final String libraryNote = (String) data(addNote(LIBRARY_ADMIN, List.of("NOTES_B"), "Rude", null),
				"addPatronRequestNote").get("id");
			final String consortiumNote = (String) data(addNote(CONSORTIUM_ADMIN, List.of(), "Policy reminder", null),
				"addPatronRequestNote").get("id");

			assertThat(data(execute(RETRACT_NOTE, Map.of("id", libraryNote), CONSORTIUM_ADMIN, List.of()),
				"retractPatronRequestNote"), hasEntry("retractedBy", "CONSORTIUM"));
			assertThat(errorOf(execute(RETRACT_NOTE, Map.of("id", consortiumNote), LIBRARY_ADMIN, List.of("NOTES_B"))),
				containsString("does not belong to your library"));
		}

		@Test
		void eachAuthorAppliesATagInItsOwnNameOnce() {
			execute(TAG, Map.of("id", requestId.toString(), "tag", "DAMAGED"), LIBRARY_ADMIN, List.of("NOTES_B"));
			execute(TAG, Map.of("id", requestId.toString(), "tag", "DAMAGED"), LIBRARY_ADMIN, List.of("NOTES_B"));
			execute(TAG, Map.of("id", requestId.toString(), "tag", "DAMAGED"), LIBRARY_ADMIN, List.of("NOTES_P"));
			final List<Map<String, Object>> tags = cast(execute(TAG, Map.of("id", requestId.toString(), "tag", "DAMAGED"),
				CONSORTIUM_ADMIN, List.of()).<Map<String, Object>>getData().get("tagPatronRequest"));

			assertThat(tags, hasSize(1));
			assertThat(tags.get(0), hasEntry("label", "Damaged"));
			assertThat(tags.get(0), hasEntry("agencyCodes", List.of("NOTES_B", "NOTES_P")));
			assertThat(tags.get(0), hasEntry("consortium", true));
		}

		@Test
		void aLibraryRemovesOnlyItsOwnApplicationOfATag() {
			execute(TAG, Map.of("id", requestId.toString(), "tag", "DAMAGED"), LIBRARY_ADMIN, List.of("NOTES_B"));
			execute(TAG, Map.of("id", requestId.toString(), "tag", "DAMAGED"), LIBRARY_ADMIN, List.of("NOTES_S"));

			final List<Map<String, Object>> tags = cast(execute(UNTAG, Map.of("id", requestId.toString(), "tag", "DAMAGED"),
				LIBRARY_ADMIN, List.of("NOTES_B")).<Map<String, Object>>getData().get("untagPatronRequest"));

			assertThat(tags, hasSize(1));
			assertThat(tags.get(0), hasEntry("agencyCodes", List.of("NOTES_S")));
		}

		@Test
		void onlyActiveTagsFromTheVocabularyCanBeApplied() {
			singleValueFrom(vocabularyWriter.save(RequestTag.builder()
				.code("RETIRED_TAG").label("Retired").active(false).build()));

			assertThat(errorOf(execute(TAG, Map.of("id", requestId.toString(), "tag", "FREE TEXT"),
				LIBRARY_ADMIN, List.of("NOTES_B"))), containsString("No such tag"));
			assertThat(errorOf(execute(TAG, Map.of("id", requestId.toString(), "tag", "RETIRED_TAG"),
				LIBRARY_ADMIN, List.of("NOTES_B"))), containsString("No such tag"));
		}

		@Test
		void theStartingVocabularyIsSeeded() {
			final List<Map<String, Object>> tags = cast(execute("{ requestTags { code label active } }", Map.of(),
				List.of("LIBRARY_READ_ONLY"), List.of("NOTES_B")).<Map<String, Object>>getData().get("requestTags"));

			assertThat(tags.stream().map(tag -> (String) tag.get("code")).filter(STARTING_TAGS::contains).toList(),
				contains("DAMAGED", "MISSING_PIECES", "PATRON_CONTACTED", "RETURN_DISPUTED", "SLOW_TO_SHIP"));
		}

		@Test
		void onlyConsortiumStaffEditTheVocabulary() {
			final var create = """
				mutation { createRequestTag(input: { code: "TEST_TAG", label: "Test tag" }) { code label active } }""";

			assertThat(errorOf(execute(create, Map.of(), LIBRARY_ADMIN, List.of("NOTES_B"))), containsString("Access denied"));
			assertThat(data(execute(create, Map.of(), CONSORTIUM_ADMIN, List.of()), "createRequestTag"),
				hasEntry("active", true));
			assertThat(errorOf(execute(create, Map.of(), CONSORTIUM_ADMIN, List.of())), containsString("already exists"));

			final var retire = """
				mutation { updateRequestTag(input: { code: "TEST_TAG", label: "Test tag", active: false }) { active } }""";
			assertThat(data(execute(retire, Map.of(), CONSORTIUM_ADMIN, List.of()), "updateRequestTag"),
				hasEntry("active", false));

			final var badCode = """
				mutation { createRequestTag(input: { code: "lower case", label: "Bad" }) { code } }""";
			assertThat(errorOf(execute(badCode, Map.of(), CONSORTIUM_ADMIN, List.of())), containsString("A tag code is"));
		}

		@Test
		void updatingATagKeepsWhatTheInputLeavesOut() {
			execute("""
				mutation { createRequestTag(input: { code: "KEEP_TAG", label: "Keep", description: "Kept text" }) { code } }""",
				Map.of(), CONSORTIUM_ADMIN, List.of());
			execute("""
				mutation { updateRequestTag(input: { code: "KEEP_TAG", label: "Keep", description: "Kept text", active: false }) { code } }""",
				Map.of(), CONSORTIUM_ADMIN, List.of());

			final var renamed = data(execute("""
				mutation { updateRequestTag(input: { code: "KEEP_TAG", label: "Kept" }) { label description active } }""",
				Map.of(), CONSORTIUM_ADMIN, List.of()), "updateRequestTag");

			assertThat(renamed, hasEntry("label", "Kept"));
			assertThat("a retired tag stays retired", renamed, hasEntry("active", false));
			assertThat(renamed, hasEntry("description", "Kept text"));

			final var cleared = data(execute("""
				mutation { updateRequestTag(input: { code: "KEEP_TAG", label: "Kept", description: null }) { description active } }""",
				Map.of(), CONSORTIUM_ADMIN, List.of()), "updateRequestTag");

			assertThat("an explicit null clears it", cleared, hasEntry("description", null));
			assertThat(cleared, hasEntry("active", false));
		}

		@Test
		void theStartingTagsHaveTheColoursTheAppsShowedForThem() {
			final List<Map<String, Object>> tags = cast(execute("{ requestTags { code colour } }", Map.of(),
				List.of("LIBRARY_READ_ONLY"), List.of("NOTES_B")).<Map<String, Object>>getData().get("requestTags"));

			final Map<String, Object> colours = tags.stream()
				.filter(tag -> STARTING_TAGS.contains((String) tag.get("code")))
				.collect(Collectors.toMap(tag -> (String) tag.get("code"), tag -> tag.get("colour")));

			assertThat(colours, is(Map.of(
				"DAMAGED", "error",
				"MISSING_PIECES", "warning",
				"PATRON_CONTACTED", "info",
				"RETURN_DISPUTED", "secondary",
				"SLOW_TO_SHIP", "primary")));
		}

		@Test
		void aTagColourIsAPaletteNameThatAnUpdateKeepsUnlessItIsSent() {
			final var created = data(execute("""
				mutation { createRequestTag(input: { code: "COLOUR_TAG", label: "Colour", colour: "success" }) { colour } }""",
				Map.of(), CONSORTIUM_ADMIN, List.of()), "createRequestTag");
			assertThat(created, hasEntry("colour", "success"));
			assertThat(colourOf("COLOUR_TAG"), is("success"));

			final var renamed = data(execute("""
				mutation { updateRequestTag(input: { code: "COLOUR_TAG", label: "Coloured" }) { label colour } }""",
				Map.of(), CONSORTIUM_ADMIN, List.of()), "updateRequestTag");
			assertThat(renamed, hasEntry("label", "Coloured"));
			assertThat("an omitted colour is kept", renamed, hasEntry("colour", "success"));

			final var recoloured = data(execute("""
				mutation { updateRequestTag(input: { code: "COLOUR_TAG", label: "Coloured", colour: "warning" }) { colour } }""",
				Map.of(), CONSORTIUM_ADMIN, List.of()), "updateRequestTag");
			assertThat(recoloured, hasEntry("colour", "warning"));

			assertThat(errorOf(execute("""
				mutation { updateRequestTag(input: { code: "COLOUR_TAG", label: "Coloured", colour: "#ff0000" }) { colour } }""",
				Map.of(), CONSORTIUM_ADMIN, List.of())), containsString(
					"A tag colour must be one of: default, primary, secondary, info, success, warning, error; "
						+ "or null for the app's default."));
			assertThat(colourOf("COLOUR_TAG"), is("warning"));

			final var cleared = data(execute("""
				mutation { updateRequestTag(input: { code: "COLOUR_TAG", label: "Coloured", colour: null }) { colour } }""",
				Map.of(), CONSORTIUM_ADMIN, List.of()), "updateRequestTag");
			assertThat("an explicit null clears it", cleared, hasEntry("colour", null));
			assertThat(colourOf("COLOUR_TAG"), is((String) null));
		}

		@Test
		void aTagCreatedWithoutAColourHasNoneAndOneWithAnUnknownColourIsNotCreated() {
			assertThat(errorOf(execute("""
				mutation { createRequestTag(input: { code: "PLAIN_TAG", label: "Plain", colour: "Red" }) { colour } }""",
				Map.of(), CONSORTIUM_ADMIN, List.of())), containsString("A tag colour must be one of:"));
			assertThat(vocabularyCodes(), not(hasItem("PLAIN_TAG")));

			assertThat(data(execute("""
				mutation { createRequestTag(input: { code: "PLAIN_TAG", label: "Plain" }) { colour } }""",
				Map.of(), CONSORTIUM_ADMIN, List.of()), "createRequestTag"), hasEntry("colour", null));
		}

		@Test
		void theDatabaseRefusesAColourThatIsNotAPaletteName() {
			final var hex = RequestTag.builder().code("HEX_TAG").label("Hex").active(true).colour("#ff0000").build();

			final var refused = assertThrows(RuntimeException.class, () -> singleValueFrom(vocabularyWriter.save(hex)));

			assertThat(refused.getMessage(), containsString("ck_request_tag_colour"));
			assertThat(vocabularyCodes(), not(hasItem("HEX_TAG")));
		}

		@Test
		void aTagIsDeletedOnlyWhileNoRequestCarriesIt() {
			execute("""
				mutation { createRequestTag(input: { code: "SPARE_TAG", label: "Spare" }) { code } }""",
				Map.of(), CONSORTIUM_ADMIN, List.of());
			execute(TAG, Map.of("id", requestId.toString(), "tag", "SPARE_TAG"), LIBRARY_ADMIN, List.of("NOTES_B"));

			final var delete = """
				mutation { deleteRequestTag(code: "SPARE_TAG") { success message } }""";

			assertThat(errorOf(execute(delete, Map.of(), LIBRARY_ADMIN, List.of("NOTES_B"))), containsString("Access denied"));
			assertThat(errorOf(execute(delete, Map.of(), CONSORTIUM_ADMIN, List.of())), containsString("retire it instead"));
			assertThat(vocabularyCodes(), hasItem("SPARE_TAG"));

			execute(UNTAG, Map.of("id", requestId.toString(), "tag", "SPARE_TAG"), LIBRARY_ADMIN, List.of("NOTES_B"));

			assertThat(data(execute(delete, Map.of(), CONSORTIUM_ADMIN, List.of()), "deleteRequestTag"),
				hasEntry("success", true));
			assertThat(vocabularyCodes(), not(hasItem("SPARE_TAG")));
			assertThat(errorOf(execute(delete, Map.of(), CONSORTIUM_ADMIN, List.of())), containsString("No such tag"));
		}

		private String colourOf(String code) {
			final List<Map<String, Object>> tags = cast(execute("{ requestTags { code colour } }", Map.of(),
				CONSORTIUM_ADMIN, List.of()).<Map<String, Object>>getData().get("requestTags"));

			return (String) tags.stream()
				.filter(tag -> code.equals(tag.get("code")))
				.findFirst()
				.orElseThrow()
				.get("colour");
		}

		private List<String> vocabularyCodes() {
			final List<Map<String, Object>> tags = cast(execute("{ requestTags { code } }", Map.of(),
				CONSORTIUM_ADMIN, List.of()).<Map<String, Object>>getData().get("requestTags"));

			return tags.stream().map(tag -> (String) tag.get("code")).toList();
		}

		private ExecutionResult addNote(List<String> roles, List<String> agencies, String body, String agency) {
			final var variables = new HashMap<String, Object>();
			variables.put("id", requestId.toString());
			variables.put("body", body);
			variables.put("agency", agency);

			return execute(ADD_NOTE, variables, roles, agencies);
		}

		private ExecutionResult execute(String query, Map<String, Object> variables, List<String> roles,
			List<String> agencies) {

			return graphQL.execute(ExecutionInput.newExecutionInput()
				.query(query)
				.variables(variables)
				.graphQLContext(Map.of("roles", roles, AGENCY_CODES, agencies,
					"userName", USER_NAME, "userEmail", USER_EMAIL, "currentUser", USER_SUB))
				.build());
		}

		private static Map<String, Object> data(ExecutionResult result, String field) {
			assertThat("errors: " + result.getErrors(), result.getErrors(), is(empty()));

			final Map<String, Object> data = result.getData();
			return cast(data.get(field));
		}

		private static String errorOf(ExecutionResult result) {
			assertThat(result.getErrors(), hasSize(1));

			return result.getErrors().get(0).getMessage();
		}

		private static Map<String, Object> onlyRequest(ExecutionResult result) {
			final Map<String, Object> page = data(result, "patronRequests");
			final List<Map<String, Object>> content = cast(page.get("content"));

			assertThat(content, hasSize(1));
			return content.get(0);
		}

		@SuppressWarnings("unchecked")
		private static <T> T cast(Object value) {
			assertThat(value, is(notNullValue()));
			return (T) value;
		}

		private List<String> query(String sql) {
			return Flux.from(r2dbcOperations.withConnection(connection ->
					Flux.from(connection.createStatement(sql).execute())
						.flatMap(result -> result.map((row, metadata) -> String.valueOf(row.get(0))))))
				.collectList()
				.block(Duration.ofMinutes(2));
		}
	}

	@Nested
	class PatronRequestPlacedByStaffGraphQLTests {
		@Inject
		GraphQL graphQL;
		@Inject
		PatronRequestsFixture patronRequestsFixture;
		@Inject
		PatronFixture patronFixture;

		@BeforeEach
		void beforeEach() {
			patronRequestsFixture.deleteAll();
		}

		@Test
		@SuppressWarnings("unchecked")
		void shouldServeWhetherStaffPlacedARequest() {
			final var id = UUID.randomUUID();

			patronRequestsFixture.savePatronRequest(PatronRequest.builder()
				.id(id)
				.patron(patronFixture.savePatron("home-library"))
				.status(CONFIRMED)
				.placedByStaff(true)
				.build());

			final var result = graphQL.execute(ExecutionInput.newExecutionInput()
				.query("{ patronRequests(pagesize: 10) { content { id placedByStaff } } }")
				.graphQLContext(Map.of("roles", List.of("CONSORTIUM_ADMIN")))
				.build());

			assertThat("no errors: " + result.getErrors(), result.getErrors().isEmpty(), is(true));

			final Map<String, Object> data = result.getData();
			final var page = (Map<String, Object>) data.get("patronRequests");
			final var content = (List<Map<String, Object>>) page.get("content");

			final var served = content.stream()
				.filter(request -> id.toString().equals(request.get("id")))
				.findFirst()
				.orElseThrow();

			assertThat(served.get("placedByStaff"), is(true));
		}
	}
}
