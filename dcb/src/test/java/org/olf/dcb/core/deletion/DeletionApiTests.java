package org.olf.dcb.core.deletion;

import static io.micronaut.http.HttpStatus.ACCEPTED;
import static io.micronaut.http.HttpStatus.CONFLICT;
import static io.micronaut.http.HttpStatus.NOT_FOUND;
import static io.micronaut.http.HttpStatus.UNAUTHORIZED;
import static java.util.UUID.randomUUID;
import static java.util.concurrent.TimeUnit.SECONDS;
import static org.awaitility.Awaitility.await;
import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.contains;
import static org.hamcrest.Matchers.containsInAnyOrder;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.endsWith;
import static org.hamcrest.Matchers.everyItem;
import static org.hamcrest.Matchers.hasItem;
import static org.hamcrest.Matchers.hasItems;
import static org.hamcrest.Matchers.hasSize;
import static org.hamcrest.Matchers.is;
import static org.hamcrest.Matchers.not;
import static org.hamcrest.Matchers.nullValue;
import static org.hamcrest.Matchers.startsWith;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.TestInstance.Lifecycle.PER_CLASS;
import static org.olf.dcb.core.deletion.DeletionScenario.NAMES;
import static org.olf.dcb.core.deletion.DeletionScenario.NORTHFIELD;
import static org.olf.dcb.core.deletion.DeletionScenario.NOTE;
import static org.olf.dcb.core.deletion.DeletionScenario.WESTBROOK;

import java.util.EnumSet;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.olf.dcb.core.LibraryDeletionGuard;
import org.olf.dcb.core.deletion.DeletionScenario.Catalogue;
import org.olf.dcb.core.deletion.DeletionScenario.Member;
import org.olf.dcb.core.model.DataHostLms;
import org.olf.dcb.core.model.InactiveSupplierRequest;
import org.olf.dcb.core.model.Library;
import org.olf.dcb.core.model.PatronRequest;
import org.olf.dcb.core.model.SupplierRequest;
import org.olf.dcb.graphql.GraphQLAudit;
import org.olf.dcb.graphql.GraphQLSecurityContextCustomizer;
import org.olf.dcb.security.RoleNames;
import org.olf.dcb.security.StaffIdentity;
import org.olf.dcb.security.TestStaticTokenValidator;
import org.olf.dcb.storage.LibraryRepository;
import org.olf.dcb.test.AgencyFixture;
import org.olf.dcb.test.DcbTest;
import org.olf.dcb.test.HostLmsFixture;
import org.olf.dcb.test.InactiveSupplierRequestsFixture;
import org.olf.dcb.test.LibraryFixture;
import org.olf.dcb.test.PatronFixture;
import org.olf.dcb.test.SupplierRequestsFixture;

import graphql.ExecutionInput;
import graphql.ExecutionResult;
import graphql.GraphQL;
import io.micronaut.core.type.Argument;
import io.micronaut.data.r2dbc.operations.R2dbcOperations;
import io.micronaut.http.HttpHeaders;
import io.micronaut.http.HttpRequest;
import io.micronaut.http.client.HttpClient;
import io.micronaut.http.client.annotation.Client;
import io.micronaut.http.client.exceptions.HttpClientResponseException;
import io.r2dbc.spi.Connection;
import jakarta.inject.Inject;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import services.k_int.jobs.Job;
import services.k_int.utils.UUIDUtils;

/**
 * Deleting a library, a Host LMS with its libraries, a Host LMS alone, or a Host LMS's catalogue,
 * through DCB Admin's GraphQL API and the REST route, as staff do. One class, so one application
 * context: each test sets up the two neighbouring libraries of {@link DeletionScenario} and adds
 * what it needs. The service is called directly only to put a job where the API cannot: recorded
 * but not yet run, failed, or with a request arriving between its start and its first batch.
 */
@DcbTest
@TestInstance(PER_CLASS)
@SuppressWarnings("unchecked")
class DeletionApiTests {
	private static final String PREVIEW = """
		query($request: DeletionRequest!) {
		  previewDeletion(request: $request) {
		    scope targetName canStart planToken
		    categories { category included required rows }
		    libraries { agencyCode name unlinkedOnly }
		    blockers { code count requestsQuery jobId libraryName byStatus { status count unchangedFor90Days } }
		  }
		}""";
	private static final String START = """
		mutation($request: DeletionRequest!, $planToken: String!, $confirmName: String!, $reason: String!, $changeCategory: String!) {
		  startDeletion(request: $request, planToken: $planToken, confirmName: $confirmName, reason: $reason, changeCategory: $changeCategory) {
		    started
		    job { id state startedBy }
		    blockers { code count jobId libraryName }
		  }
		}""";
	private static final String JOB = """
		query($id: ID!) {
		  deletionJob(id: $id) { id state startedBy errorCode errorMessage blockers { code count } phases { name done total } }
		}""";
	private static final String JOBS = "query { deletionJobs(page: 0, size: 10) { id state } }";
	private static final String CANCEL = "mutation($id: ID!) { cancelDeletion(id: $id) { id state } }";
	private static final String RESTORE = """
		mutation($id: ID!) {
		  restoreLibraryParticipation(id: $id) {
		    restored agencyParticipation pickupLocations staffAccounts missing job { state } blockers { code }
		  }
		}""";
	private static final String REQUESTS = "query($query: String) { patronRequests(query: $query, pagesize: 100) { totalSize } }";
	private static final String UNDO_CHECK = "query($id: ID!) { dataChangeUndoCheck(id: $id) { possible reason } }";
	private static final String DELETE_LIBRARY = """
		mutation($input: DeleteEntityInput) { deleteLibrary(input: $input) { success message } }""";

	private static final String ISSUER = "https://sign-in.example/realms/staff";
	private static final String REASON = "The library has left the consortium";
	private static final String CATEGORY = "membership";
	private static final DeletionJobService.Actor ACTOR = new DeletionJobService.Actor(
		new StaffIdentity(ISSUER, "subject-1"), "Robin Admin");

	private static final String ADMIN_TOKEN = "deletion-api-admin-token";
	private static final String CONSORTIUM_TOKEN = "deletion-api-consortium-token";
	private static final String LIBRARY_TOKEN = "deletion-api-library-token";

	// PostgresDeletionJobStore.BATCH_SLOT_NAMESPACE
	private static final int BATCH_SLOT_NAMESPACE = 0x44454C42;

	@Inject
	private GraphQL graphQL;
	@Inject
	@Client("/")
	private HttpClient client;
	@Inject
	private DeletionScenario scenario;
	@Inject
	private DeletionJobService jobs;
	@Inject
	private R2dbcOperations operations;
	@Inject
	private LibraryRepository libraries;
	@Inject
	private LibraryDeletionGuard libraryGuard;
	@Inject
	private HostLmsFixture hostLmsFixture;
	@Inject
	private AgencyFixture agencyFixture;
	@Inject
	private LibraryFixture libraryFixture;
	@Inject
	private PatronFixture patronFixture;
	@Inject
	private SupplierRequestsFixture supplierRequestsFixture;
	@Inject
	private InactiveSupplierRequestsFixture inactiveSupplierRequestsFixture;

	private DataHostLms host;
	private Member westbrook;
	private Member northfield;

	@BeforeAll
	void beforeAll() {
		TestStaticTokenValidator.add(ADMIN_TOKEN, "test-admin", List.of(RoleNames.ADMINISTRATOR));
		TestStaticTokenValidator.add(CONSORTIUM_TOKEN, "test-consortium-admin", List.of(RoleNames.CONSORTIUM_ADMIN));
		TestStaticTokenValidator.add(LIBRARY_TOKEN, "test-library-admin", List.of(RoleNames.LIBRARY_ADMIN));
	}

	@AfterAll
	void afterAll() {
		scenario.clear();
	}

	@BeforeEach
	void beforeEach() {
		scenario.reset();
		host = scenario.hostLms;
		westbrook = scenario.member(WESTBROOK, 2);
		northfield = scenario.member(NORTHFIELD, 1);
	}

	// ---- A library ----

	@Test
	void thePreviewOfALibraryListsWhatEachScopeTakesAndAFewMoreRowsKeepItsToken() {
		scenario.requests(westbrook, 3, "FINALISED");

		final var plan = preview(library("LIBRARY"));

		assertThat(plan.get("canStart"), is(true));
		assertThat(plan.get("targetName"), is(westbrook.library().getFullName()));
		assertThat(categories(plan), is(Map.of(
			"LIBRARY_PROFILE", "true/true/3",
			"STAFF_ACCOUNTS", "true/true/1",
			"AGENCY_AND_LOCATIONS", "true/false/3",
			"FINISHED_REQUESTS", "true/false/3",
			"PATRONS", "true/true/1",
			"STATISTICS", "true/false/1")));

		final var custom = library("CUSTOM");
		custom.put("categories", List.of("STATISTICS", "PATRONS"));
		assertThat(categories(preview(custom)), is(Map.of(
			"LIBRARY_PROFILE", "true/true/3",
			"STAFF_ACCOUNTS", "true/true/1",
			"AGENCY_AND_LOCATIONS", "false/false/0",
			"FINISHED_REQUESTS", "false/false/0",
			"PATRONS", "false/true/0",
			"STATISTICS", "true/false/1")));

		scenario.requests(westbrook, 2, "FINALISED");
		assertThat(preview(library("LIBRARY")).get("planToken"), is(plan.get("planToken")));
	}

	@Test
	void aRequestThatCannotBeCarriedOutIsRefusedAtThePreview() {
		final var hostLmsInCustom = library("CUSTOM");
		hostLmsInCustom.put("categories", List.of("HOST_LMS"));
		final var keptProfileOnHostLmsAlone = hostLmsAlone(host);
		keptProfileOnHostLmsAlone.put("keepLibraryProfiles", true);
		final var keptProfileWithoutAgency = library("CUSTOM");
		keptProfileWithoutAgency.putAll(Map.of("categories", List.of("FINISHED_REQUESTS"), "keepLibraryProfiles", true));
		final var keptRequestsWithHostLms = hostAndLibraries();
		keptRequestsWithHostLms.put("finishedRequests", "KEEP");

		assertThat(previewErrors(hostLmsInCustom), containsString("A Host LMS is deleted with the LIBRARY_AND_HOST_LMS or HOST_LMS scope"));
		assertThat(previewErrors(keptProfileOnHostLmsAlone), containsString("has no library profile to keep"));
		assertThat(previewErrors(keptProfileWithoutAgency),
			containsString("keeps its profile only when its agency and locations are deleted"));
		assertThat(previewErrors(keptRequestsWithHostLms), containsString("Deleting a Host LMS anonymises finished requests"));
	}

	@Test
	void anUnsettledRequestBlocksThePreviewAndTheStart() {
		scenario.requests(westbrook, 1, "REQUEST_PLACED_AT_SUPPLYING_AGENCY");
		scenario.suppliedTo(westbrook, northfield, "LOANED");
		scenario.pickupAt(westbrook, northfield, "PICKUP_TRANSIT");
		scenario.requests(northfield, 2, "REQUEST_PLACED_AT_SUPPLYING_AGENCY");

		final var plan = preview(library("LIBRARY"));

		assertThat(plan.get("canStart"), is(false));
		final var blocker = first(plan.get("blockers"));
		assertThat(blocker.get("code"), is("REQUESTS_NOT_FINALISED"));
		assertThat(blocker.get("count"), is(3));
		assertThat(((List<Map<String, Object>>) blocker.get("byStatus")).stream()
			.map(status -> status.get("status") + "/" + status.get("count") + "/" + status.get("unchangedFor90Days"))
			.toList(), containsInAnyOrder("LOANED/1/1", "PICKUP_TRANSIT/1/0", "REQUEST_PLACED_AT_SUPPLYING_AGENCY/1/0"));
		// Staff follow the blocker to the requests holding it
		final var grid = data(execute(REQUESTS, Map.of("query", blocker.get("requestsQuery")), "ADMIN"));
		assertThat(((Map<?, ?>) grid.get("patronRequests")).get("totalSize"), is(3));

		final var refused = start(library("LIBRARY"), (String) plan.get("planToken"), westbrook.library().getFullName(),
			"CONSORTIUM_ADMIN");

		assertThat(refused.get("started"), is(false));
		assertThat(refused.get("job"), nullValue());
		assertThat(first(refused.get("blockers")).get("code"), is("REQUESTS_NOT_FINALISED"));
		assertThat(jobCount(), is(0L));
	}

	@Test
	void aStartIsRefusedUnlessItConfirmsThePreviewedPlanAndNamesWhoStartedIt() {
		scenario.requests(westbrook, 3, "FINALISED");
		final var request = library("LIBRARY");
		final var token = (String) preview(request).get("planToken");
		final var name = westbrook.library().getFullName();

		assertThat(execute(START, startVariables(request, token, "Some Other Library"), "ADMIN").getErrors().toString(),
			containsString("The confirmation does not match"));
		assertThat(graphQL.execute(ExecutionInput.newExecutionInput()
				.query(START)
				.variables(startVariables(request, token, name))
				.graphQLContext(Map.of("roles", List.of("ADMIN"), "userName", "Robin Admin"))
				.build()).getErrors().toString(),
			containsString("names no issuer or subject"));

		scenario.requests(westbrook, 10, "FINALISED");

		assertThat(execute(START, startVariables(request, token, name), "ADMIN").getErrors().toString(),
			containsString("has changed since the preview"));
		assertThat(jobCount(), is(0L));
	}

	@Test
	void aStartedDeletionRemovesWhatTheLibraryOwnsAnonymisesItsHistoryAndLeavesItsNeighbourAlone() {
		scenario.requests(westbrook, 2, "FINALISED");
		scenario.requests(northfield, 2, "FINALISED");
		final var virtual = patronFixture.saveIdentityAndReturn(northfield.identity().getPatron(), host,
			"virtual-at-westbrook", false, "-", NORTHFIELD, westbrook.agency());
		final var request = library("LIBRARY");

		final var started = start(request, (String) preview(request).get("planToken"), westbrook.library().getFullName(),
			"CONSORTIUM_ADMIN");

		assertThat(started.get("started"), is(true));
		final var job = (Map<String, Object>) started.get("job");
		assertThat(job.get("startedBy"), is("Robin Admin"));
		final var id = UUID.fromString((String) job.get("id"));
		awaitState(id, "FINISHED");

		assertThat(owned(westbrook), is(Map.of(
			"library", 0L, "agency", 0L, "location", 0L, "library_user_account", 0L, "library_contact", 0L,
			"library_group_member", 0L, "agency_group_member", 0L, "library_weekly_measure", 0L,
			"reference_value_mapping", 0L, "shelving_location", 0L)));
		assertThat(owned(northfield), is(Map.of(
			"library", 1L, "agency", 1L, "location", 1L, "library_user_account", 1L, "library_contact", 1L,
			"library_group_member", 1L, "agency_group_member", 1L, "library_weekly_measure", 1L,
			"reference_value_mapping", 1L, "shelving_location", 1L)));
		assertThat(scenario.count("select count(*) from person where email = 'sam@westbrook.example'"), is(0L));
		assertThat(scenario.column("select internal_location_code from bib_availability_count where host_lms = $1",
			String.class, host.getId()), contains("NORTHFIELD-0"));

		// The requests stay without what the patron wrote, and the home identity without what names the patron;
		// the neighbour's, and its patron's virtual identity at the library, keep theirs
		assertThat(notes(westbrook), contains(nullValue(), nullValue()));
		assertThat(notes(northfield), contains(NOTE, NOTE));
		assertThat(scenario.column("select concat_ws('/', local_id, local_barcode, local_names) from patron_identity"
			+ " where id = $1", String.class, westbrook.identity().getId()), contains(""));
		assertThat(scenario.column("select local_id from patron_identity where id = $1", String.class, virtual.getId()),
			contains("virtual-at-westbrook"));
		assertThat(scenario.column("select local_names from patron_identity where id = $1", String.class,
			northfield.identity().getId()), contains(NAMES));

		// The change log records each anonymising batch, who ran it and why, and not the values cleared
		final var operation = stored(id).operationId();
		final var anonymised = scenario.column("""
			select changes::text from data_change_log
			where action_info = 'ANONYMISE' and operation_id = $1 order by entity_type""", String.class, operation);
		assertThat(anonymised, hasSize(2));
		assertThat(anonymised, everyItem(not(containsString(NOTE))));
		assertThat(anonymised, everyItem(not(containsString(NAMES))));
		assertThat(DeletionJsonForTests.field(anonymised.get(0), "fieldsCleared"),
			is(List.of("local_barcode", "local_names", "local_id")));
		assertThat(DeletionJsonForTests.field(anonymised.get(1), "fieldsCleared"), is(List.of("requester_note")));
		assertThat(scenario.column("""
			select concat_ws('|', entity_type, actor_issuer, actor_subject, last_edited_by, actor_system, reason, change_category)
			from data_change_log where action_info = 'ANONYMISE' and operation_id = $1 order by entity_type""",
			String.class, operation), contains(
				"patron_identity|" + ISSUER + "|subject-1|Robin Admin|deletion job|" + REASON + "|" + CATEGORY,
				"patron_request|" + ISSUER + "|subject-1|Robin Admin|deletion job|" + REASON + "|" + CATEGORY));

		// Nothing the job did can be undone one change at a time, and nothing is left to restore
		final var libraryDeleted = scenario.column("""
			select id from data_change_log where operation_id = $1 and entity_type = 'library' and action_info = 'DELETE'""",
			UUID.class, operation);
		final var undo = (Map<String, Object>) data(execute(UNDO_CHECK, Map.of("id", libraryDeleted.get(0).toString()),
			"ADMIN")).get("dataChangeUndoCheck");
		assertThat(undo.get("possible"), is(false));
		assertThat((String) undo.get("reason"), containsString("cannot be undone"));
		assertThat(first(restore(id, "CONSORTIUM_ADMIN").get("blockers")).get("code"), is("DELETION_FINISHED"));

		final var listed = (List<Map<String, Object>>) data(execute(JOBS, Map.of(), "CONSORTIUM_ADMIN")).get("deletionJobs");
		assertThat(listed.stream().map(listedJob -> listedJob.get("id")).toList(), contains(id.toString()));
	}

	@Test
	void aRequestArrivingAfterTheStartHoldsTheLibrarySwitchedOffUntilItSettles() {
		final var id = create(everything());
		final var late = scenario.suppliedTo(westbrook, northfield, "REQUEST_PLACED_AT_SUPPLYING_AGENCY");

		jobs.run(id).block();

		final var blocked = job(id);
		assertThat(blocked.get("state"), is("BLOCKED"));
		assertThat(first(blocked.get("blockers")).get("code"), is("REQUESTS_NOT_FINALISED"));
		// Switched off, so nothing new arrives, and nothing yet removed
		assertThat(scenario.column("select concat_ws('/', is_supplying_agency, is_borrowing_agency) from agency"
			+ " where id = $1", String.class, westbrook.agency().getId()), contains("f/f"));
		assertThat(scenario.count("select count(*) from location where agency_fk = $1 and is_pickup is true",
			westbrook.agency().getId()), is(0L));
		assertThat(libraryCount(westbrook), is(1L));

		// Still unsettled: a resume checks again and stays blocked
		heartbeatMinutesAgo(id, 3);
		jobs.resumeAll().block();
		assertThat(stored(id).state(), is(DeletionJobState.BLOCKED));

		scenario.settle(late);
		heartbeatMinutesAgo(id, 3);
		jobs.resumeAll().block();

		assertThat(stored(id).state(), is(DeletionJobState.FINISHED));
		assertThat(libraryCount(westbrook), is(0L));
	}

	/** With no identity provider in tests, the staff accounts stay disabled. */
	@Test
	void restoringABlockedDeletionSwitchesTheLibraryBackOn() {
		final var id = create(everything());
		scenario.suppliedTo(westbrook, northfield, "REQUEST_PLACED_AT_SUPPLYING_AGENCY");
		jobs.run(id).block();
		assertThat(stored(id).state(), is(DeletionJobState.BLOCKED));

		final var restored = restore(id, "CONSORTIUM_ADMIN");

		assertThat(restored.get("restored"), is(true));
		assertThat(restored.get("agencyParticipation"), is(true));
		assertThat(restored.get("pickupLocations"), is(2));
		assertThat(restored.get("staffAccounts"), is(0));
		assertThat((List<?>) restored.get("missing"), hasSize(0));
		assertThat(((Map<String, Object>) restored.get("job")).get("state"), is("CANCELLED"));
		assertThat(scenario.column("select concat_ws('/', is_supplying_agency, is_borrowing_agency) from agency"
			+ " where id = $1", String.class, westbrook.agency().getId()), contains("t/t"));
		assertThat(scenario.count("select count(*) from location where agency_fk = $1 and is_pickup is true",
			westbrook.agency().getId()), is(2L));
		assertThat(scenario.column("select status from library_user_account where library_id = $1", String.class,
			westbrook.library().getId()), contains("DISABLED"));
	}

	@Test
	void startsWhileAJobIsRecordedJoinItAndACancelledJobStartsAFreshRun() {
		final var results = Flux.merge(jobs.create(everything(), ACTOR), jobs.create(everything(), ACTOR),
			jobs.create(everything(), ACTOR)).collectList().block();

		assertThat(results.stream().filter(DeletionStartResult::started).count(), is(1L));
		final var id = results.get(0).job().id();
		assertThat(results.stream().map(result -> result.job().id()).distinct().toList(), contains(id));
		assertThat(jobCount(), is(1L));

		final var again = jobs.create(everything(), ACTOR).block();
		assertThat(again.started(), is(false));
		assertThat(again.blockers().get(0).code(), is(DeletionBlockerCode.DELETION_RUNNING));
		assertThat(again.blockers().get(0).jobId(), is(id));

		final var cancelled = (Map<String, Object>) data(execute(CANCEL, Map.of("id", id.toString()), "CONSORTIUM_ADMIN"))
			.get("cancelDeletion");
		assertThat(cancelled.get("state"), is("CANCELLED"));
		assertThat(libraryCount(westbrook), is(1L));
		assertThat(scenario.count("select count(*) from data_change_log where operation_id = $1"
			+ " and action_info = 'DELETION_CANCELLED'", stored(id).operationId()), is(1L));

		final var next = jobs.create(everything(), ACTOR).block();
		assertThat(next.started(), is(true));
		assertThat(next.job().id(), is(DeletionJobService.idOf("decommission:library:" + westbrook.library().getId() + ":run:2")));
	}

	@Test
	void aStartAfterAFailureResumesTheSameJobOnlyWithTheSameChoices() {
		final var id = create(everything());
		failed(id);

		final var otherChoices = jobs.start(new DeletionSettings(DeletionScope.CUSTOM, westbrook.library().getId(), null,
			EnumSet.of(DeletionCategory.LIBRARY_PROFILE, DeletionCategory.STAFF_ACCOUNTS, DeletionCategory.FINISHED_REQUESTS),
			FinishedRequestHandling.KEEP, true, REASON, CATEGORY), ACTOR).block();

		assertThat(otherChoices.started(), is(false));
		assertThat(otherChoices.blockers().get(0).code(), is(DeletionBlockerCode.DELETION_RUNNING));
		assertThat(otherChoices.blockers().get(0).jobId(), is(id));
		assertThat(stored(id).state(), is(DeletionJobState.FAILED));

		final var resumed = jobs.start(everything(), ACTOR).block();

		assertThat(resumed.started(), is(true));
		assertThat(resumed.job().id(), is(id));
		awaitState(id, "FINISHED");
		assertThat(stored(id).errorCode(), nullValue());
		assertThat(scenario.column("""
			select concat_ws('|', actor_subject, last_edited_by) from data_change_log
			where action_info = 'DELETION_RESUMED' and entity_id = $1""", String.class, id),
			contains("subject-1|Robin Admin"));
	}

	@Test
	void twoRunnersOnOneJobDoTheWorkOnce() {
		scenario.requests(westbrook, 1_001, "FINALISED");
		final var id = create(everything());

		Flux.merge(jobs.run(id), jobs.run(id), jobs.run(id)).blockLast();

		assertThat(stored(id).state(), is(DeletionJobState.FINISHED));
		// One entry for each batch of at most 1000, and no request in two of them
		final var batches = scenario.column("""
			select changes::text from data_change_log where action_info = 'ANONYMISE' and entity_type = 'patron_request'
			and operation_id = $1""", String.class, stored(id).operationId());
		assertThat(batches, hasSize(2));
		final var seen = new HashSet<String>();
		batches.forEach(batch -> DeletionJsonForTests.ids(batch).forEach(request -> assertThat(seen.add(request), is(true))));
		assertThat(seen, hasSize(1_001));
	}

	@Test
	void aCheckpointThisInstanceCannotReadStopsNoOtherJob() {
		final var unreadable = create(everything());
		final var readable = create(new DeletionSettings(DeletionScope.LIBRARY, northfield.library().getId(), null,
			Set.of(), FinishedRequestHandling.ANONYMISE, true, REASON, CATEGORY));
		// As a newer release would write it, with a step this one does not know
		scenario.run("update job_checkpoint set value = jsonb_set(value, '{steps,0,kind}', '\"A_LATER_STEP\"') where id = '%s'"
			.formatted(unreadable));

		jobs.resumeAll().block();

		assertThat(stored(readable).state(), is(DeletionJobState.FINISHED));
		assertThat(scenario.column("select value->>'state' from job_checkpoint where id = $1", String.class, unreadable),
			contains("WAITING"));
	}

	/** Tests allow one batch at a time: dcb.deletion.max-concurrent-batches in application-test.yaml. */
	@Test
	void aBatchWithNoSlotFreeChangesNothingAndWaitsForTheNextResume() {
		final var id = create(everything());

		final var held = Mono.from(operations.connectionFactory().create()).block();
		try {
			advisory(held, "select pg_advisory_lock($1, 0)");

			jobs.run(id).block();

			assertThat(stored(id).state(), is(DeletionJobState.WAITING));
			assertThat(scenario.column("select is_supplying_agency from agency where id = $1", Boolean.class,
				westbrook.agency().getId()), contains(true));
		}
		finally {
			advisory(held, "select pg_advisory_unlock($1, 0)");
			Mono.from(held.close()).block();
		}

		jobs.run(id).block();
		assertThat(stored(id).state(), is(DeletionJobState.FINISHED));
	}

	// ---- A Host LMS with its libraries ----

	@Test
	void deletingAHostLmsWithItsLibrariesRemovesThemAllUnlinksASecondSystemAndLeavesTheirRequests() {
		final var other = scenario.otherHostLms("OTHER_LMS");
		final var eastgate = onOtherHostLmsWithThisAsSecond(other);
		scenario.requests(westbrook, 2, "FINALISED");
		final var catalogue = scenario.catalogue(host, other, 2_500);
		final var request = hostAndLibraries();

		final var plan = preview(request);

		assertThat(plan.get("canStart"), is(true));
		assertThat(plan.get("targetName"), is(host.getName()));
		assertThat(categories(plan).get("STATISTICS"), startsWith("true/true/"));
		assertThat(categories(plan).keySet(), hasItem("HOST_LMS"));
		assertThat(categories(plan).keySet(), not(hasItem("CATALOGUE")));
		assertThat(((List<Map<String, Object>>) plan.get("libraries")).stream()
			.map(library -> library.get("name") + "/" + library.get("agencyCode") + "/" + library.get("unlinkedOnly"))
			.toList(), containsInAnyOrder(
				westbrook.library().getFullName() + "/" + WESTBROOK + "/false",
				northfield.library().getFullName() + "/" + NORTHFIELD + "/false",
				eastgate.library().getFullName() + "/EASTGATE/true"));

		final var id = startedId(start(request, (String) plan.get("planToken"), host.getCode(), "ADMIN"));
		awaitState(id, "FINISHED");

		assertThat(scenario.count("select count(*) from host_lms where id = $1", host.getId()), is(0L));
		assertThat(scenario.count("select count(*) from library where id in ($1, $2)", westbrook.library().getId(),
			northfield.library().getId()), is(0L));
		assertThat(scenario.count("select count(*) from agency where host_lms_id = $1", host.getId()), is(0L));
		assertThat(scenario.column("select second_host_lms_id from library where id = $1", UUID.class,
			eastgate.library().getId()), contains(nullValue()));
		assertThat(scenario.count("select count(*) from agency where id = $1", eastgate.agency().getId()), is(1L));

		// The requests stay, anonymised, without the identity the Host LMS held, whose purge is logged
		assertThat(scenario.count("select count(*) from patron_request where patron_id = $1"
			+ " and requesting_identity_id is null and requester_note is null", westbrook.identity().getPatron().getId()),
			is(2L));
		assertThat(scenario.count("select count(*) from patron_identity where host_lms_id = $1", host.getId()), is(0L));
		assertThat(scenario.count("select count(*) from data_change_log where action_info = 'PURGE'"
			+ " and entity_type = 'patron_identity' and changes::text like '%' || $1 || '%'",
			westbrook.identity().getId().toString()), is(1L));

		for (var owned : List.of(
			"select count(*) from bib_record where source_system_id = $1",
			"select count(*) from raw_source where host_lms_id = $1",
			"select count(*) from bib_availability_count where host_lms = $1",
			"select count(*) from shelving_location where host_system_id = $1",
			"select count(*) from process_state where context = $1",
			"select count(*) from dcb_profile_membership where host_lms_id = $1",
			"select count(*) from source_record where host_lms_id = $1")) {
			assertThat(owned, scenario.count(owned, host.getId()), is(0L));
		}
		assertThat(scenario.count("select count(*) from reference_value_mapping where from_context = $1", host.getCode()),
			is(0L));
		assertThat(scenario.count("select count(*) from numeric_range_mapping where context = $1", host.getCode()), is(0L));
		// Source records go in batches; their partition stays
		assertThat(phase(id, "HOST_SOURCE_RECORDS"), is("2500/2500"));
		assertThat(scenario.column("select to_regclass($1)::text", String.class, catalogue.sourceTable()),
			contains(catalogue.sourceTable()));
		assertCatalogueLeftItsClusters(catalogue);
	}

	@Test
	void aLibraryLeavingASharedHostLmsKeepsItsProfileAndRejoinsThroughAnAgencyMadeAgainWithItsCode() {
		final var other = scenario.otherHostLms("OTHER_LMS");
		scenario.requests(westbrook, 1, "FINALISED");
		scenario.catalogue(host, other, 3);
		final var request = library("LIBRARY");
		request.put("keepLibraryProfiles", true);

		final var plan = preview(request);

		assertThat(plan.get("canStart"), is(true));
		assertThat(categories(plan), is(Map.of(
			"LIBRARY_PROFILE", "false/false/0",
			"STAFF_ACCOUNTS", "false/true/0",
			"AGENCY_AND_LOCATIONS", "true/false/3",
			"FINISHED_REQUESTS", "true/false/1",
			"PATRONS", "true/true/1",
			"STATISTICS", "false/true/0")));

		awaitState(startedId(start(request, (String) plan.get("planToken"), westbrook.library().getFullName(),
			"CONSORTIUM_ADMIN")), "FINISHED");

		final var library = westbrook.library().getId();
		assertThat(scenario.count("select count(*) from agency where id = $1", westbrook.agency().getId()), is(0L));
		assertThat(scenario.column("select concat_ws('/', agency_code, agency_id::text) from library where id = $1",
			String.class, library), contains(WESTBROOK));
		assertThat(scenario.count("select count(*) from library_contact where library_id = $1", library), is(1L));
		assertThat(scenario.column("select status from library_user_account where library_id = $1", String.class, library),
			contains("ACTIVE"));
		assertThat(scenario.count("select count(*) from library_weekly_measure where agency_code = $1", WESTBROOK), is(1L));
		assertThat(scenario.count("select count(*) from patron_request where patron_id = $1 and requester_note is null",
			westbrook.identity().getPatron().getId()), is(1L));
		// The catalogue stays for the libraries still on the Host LMS
		assertThat(scenario.count("select count(*) from agency where id = $1", northfield.agency().getId()), is(1L));
		assertThat(scenario.count("select count(*) from bib_record where source_system_id = $1", host.getId()), is(2L));
		assertThat(scenario.count("select count(*) from source_record where host_lms_id = $1", host.getId()), is(3L));

		final var again = agencyFixture.defineAgency(WESTBROOK, "Westbrook on its new system", other);
		assertThat(Mono.from(libraries.findById(library)).flatMap(libraryGuard::agencyOf).block().getId(),
			is(again.getId()));
	}

	@Test
	void aHostLmsIsRefusedWhileItIsUsedWhenAnyOfItsLibrariesIsBlockedAndWhenALibraryJoinsAfterThePreview() {
		final var alone = preview(hostLmsAlone(host));
		assertThat(alone.get("canStart"), is(false));
		assertThat(first(alone.get("blockers")).get("code"), is("HOST_LMS_IN_USE"));
		assertThat(start(hostLmsAlone(host), (String) alone.get("planToken"), host.getCode(), "ADMIN").get("started"),
			is(false));

		final var token = (String) preview(hostAndLibraries()).get("planToken");
		scenario.member("SOUTHPORT", 1);
		assertThat(execute(START, startVariables(hostAndLibraries(), token, host.getCode()), "ADMIN").getErrors().toString(),
			containsString("changed since the preview"));

		scenario.requests(northfield, 1, "REQUEST_PLACED_AT_SUPPLYING_AGENCY");
		final var blocked = preview(hostAndLibraries());
		assertThat(blocked.get("canStart"), is(false));
		assertThat((List<?>) blocked.get("blockers"), hasSize(1));
		assertThat(first(blocked.get("blockers")).get("libraryName"), is(northfield.library().getFullName()));
		assertThat(start(hostAndLibraries(), (String) blocked.get("planToken"), host.getCode(), "ADMIN").get("started"),
			is(false));

		assertThat(scenario.count("select count(*) from host_lms where id = $1", host.getId()), is(1L));
		assertThat(jobCount(), is(0L));
	}

	@Test
	void aHostLmsDeletionInProgressBlocksDeletingOneOfItsLibrariesAndIsNotResumedByTheRestRoute() {
		final var id = create(new DeletionSettings(DeletionScope.LIBRARY_AND_HOST_LMS, null, host.getId(), Set.of(),
			FinishedRequestHandling.ANONYMISE, true, REASON, CATEGORY));

		assertThat(first(preview(library("LIBRARY")).get("blockers")).get("code"), is("DELETION_RUNNING"));

		failed(id);
		final var refused = jobs.startHostLmsAlone(host.getId(), ACTOR).block();

		assertThat(refused.started(), is(false));
		assertThat(refused.blockers().get(0).code(), is(DeletionBlockerCode.DELETION_RUNNING));
		assertThat(stored(id).state(), is(DeletionJobState.FAILED));
		assertThat(libraryCount(westbrook), is(1L));
	}

	// ---- A Host LMS alone ----

	@Test
	void anUnusedHostLmsIsDeletedWithItsCatalogueInBatchesAndWhatOnlyItHolds() {
		final var other = scenario.otherHostLms("OTHER_LMS");
		final var unused = hostLmsFixture.createSierraHostLms("GONE_LMS");
		final var catalogue = scenario.catalogue(unused, other, 3);
		scenario.run("delete from dcb_profile_membership where host_lms_id = '%s'".formatted(unused.getId()));
		// More than one batch of bibs
		scenario.bibs(unused, 251);
		final var importJob = UUIDUtils.nameUUIDFromNamespaceAndString(Job.NS, unused.getName() + " Source Record Import");
		final var orphanCount = randomUUID();
		final var hostOnly = randomUUID();
		final var kept = randomUUID();
		scenario.run(
			"insert into job_checkpoint (id, value) values ('%s', '{\"page\": 7}'::jsonb)".formatted(importJob),
			"""
				insert into alarm (id, code, created, last_seen, repeat_count, alarm_details)
				values (gen_random_uuid(), 'ILS.GONE_LMS.UNMAPPED_LOCATION', now(), now(), 0, '{}'::jsonb),
					(gen_random_uuid(), 'ILS.GONE_LMS_TOO.UNMAPPED_LOCATION', now(), now(), 0, '{}'::jsonb)""",
			"""
				insert into location (id, code, name, type, host_system_id, is_pickup, agency_fk)
				values ('%s', 'UNMAPPED-1', 'Unmapped branch', 'BRANCH', '%s', false, null),
					('%s', 'MAPPED-1', 'Mapped branch', 'BRANCH', '%s', false, '%s')"""
				.formatted(hostOnly, unused.getId(), kept, unused.getId(), westbrook.agency().getId()),
			"""
				insert into location_symbol (id, authority, code, owning_location_fk)
				values (gen_random_uuid(), 'TEST', 'UNMAPPED-1', '%s')""".formatted(hostOnly),
			// A count whose bib went before the job: only an index on host_lms, not taken, would find it
			"""
				insert into bib_availability_count (id, bib_id, host_lms, internal_location_code, count, status, last_updated)
				values ('%s', '%s', '%s', 'ORPHAN-0', 1, 'AVAILABLE', now())""".formatted(orphanCount, randomUUID(),
				unused.getId()));

		final var request = hostLmsAlone(unused);
		final var id = startedId(start(request, (String) preview(request).get("planToken"), unused.getCode(), "ADMIN"));
		awaitState(id, "FINISHED");

		assertThat(scenario.count("select count(*) from host_lms where id = $1", unused.getId()), is(0L));
		assertThat(scenario.count("select count(*) from host_lms where id = $1", host.getId()), is(1L));
		assertThat(scenario.count("select count(*) from bib_record where source_system_id = $1", unused.getId()), is(0L));
		assertThat(phase(id, "HOST_BIBS"), is("253/253"));
		assertThat(scenario.count("select count(*) from cluster_record where title = 'Bulk' and is_deleted is not true"),
			is(0L));
		assertCatalogueLeftItsClusters(catalogue);

		assertThat(scenario.count("select count(*) from bib_availability_count where host_lms = $1"
			+ " and internal_location_code = 'ELSEWHERE'", unused.getId()), is(0L));
		assertThat(scenario.count("select count(*) from bib_availability_count where id = $1", orphanCount), is(1L));
		assertThat(phaseNames(id), not(hasItem(endsWith("HOST_AVAILABILITY_COUNTS"))));

		assertThat(scenario.count("select count(*) from job_checkpoint where id = $1", importJob), is(0L));
		assertThat(scenario.column("select code from alarm where code like 'ILS.GONE_LMS%'", String.class),
			contains("ILS.GONE_LMS_TOO.UNMAPPED_LOCATION"));
		assertThat(scenario.count("select count(*) from location where id = $1", hostOnly), is(0L));
		assertThat(scenario.count("select count(*) from location_symbol where owning_location_fk = $1", hostOnly), is(0L));
		assertThat(scenario.count("select count(*) from location where id = $1", kept), is(1L));
	}

	@Test
	void aBatchRolledBackByAnotherWriterWaitsAndTooManyInARowFailTheJobForAPersonToRestart() {
		final var stuck = hostLmsFixture.createDummyHostLms("STUCK_LMS");
		scenario.bibs(stuck, 3);
		final var id = create(new DeletionSettings(DeletionScope.HOST_LMS, null, stuck.getId(), Set.of(),
			FinishedRequestHandling.ANONYMISE, true, REASON, CATEGORY));

		final var holder = holdClustersOf(stuck);
		try {
			jobs.run(id).block();

			assertThat(stored(id).state(), is(DeletionJobState.WAITING));
			assertThat(stored(id).errorCode(), nullValue());
			assertThat(checkpoint(id, "contended"), is(1L));

			// As if every resume since had been rolled back too
			scenario.run("update job_checkpoint set value = jsonb_set(value, '{contended}', to_jsonb(%d)) where id = '%s'"
				.formatted(DeletionJobService.MAX_CONTENDED - 1, id));
			jobs.run(id).block();

			final var failed = job(id);
			assertThat(failed.get("state"), is("FAILED"));
			assertThat(failed.get("errorCode"), is("CONTENDED"));
			assertThat((String) failed.get("errorMessage"), containsString(DeletionJobService.MAX_CONTENDED + " times in a row"));
			assertThat(scenario.count("select count(*) from bib_record where source_system_id = $1", stuck.getId()), is(3L));
		}
		finally {
			Mono.from(holder.rollbackTransaction()).block();
			Mono.from(holder.close()).block();
		}

		assertThat(jobs.startHostLmsAlone(stuck.getId(), ACTOR).block().started(), is(true));
		awaitState(id, "FINISHED");
		assertThat(checkpoint(id, "contended"), is(0L));
		assertThat(scenario.count("select count(*) from bib_record where source_system_id = $1", stuck.getId()), is(0L));
	}

	@Test
	void recordsIngestAddsBehindItsStepsFailTheJobForAPersonToRestart() {
		final var unused = scenario.otherHostLms("UNUSED_LMS");
		scenario.catalogue(unused, scenario.otherHostLms("OTHER_LMS"), 3);
		scenario.run("delete from dcb_profile_membership where host_lms_id = '%s'".formatted(unused.getId()));
		final var settings = new DeletionSettings(DeletionScope.HOST_LMS, null, unused.getId(), Set.of(),
			FinishedRequestHandling.ANONYMISE, true, REASON, CATEGORY);
		final var id = create(settings);
		// As if a harvest on another instance had added the whole catalogue once its steps had run; and as an
		// earlier release wrote the checkpoint, with no count of rolled back batches
		scenario.run("""
			update job_checkpoint set value = jsonb_set(value, '{stepIndex}', to_jsonb(jsonb_array_length(value->'steps') - 1))
				- 'contended'
			where id = '%s'""".formatted(id));

		jobs.run(id).block();
		jobs.resumeAll().block();

		final var failed = job(id);
		assertThat(failed.get("state"), is("FAILED"));
		assertThat(failed.get("errorCode"), is("STILL_REFERENCED"));
		assertThat((String) failed.get("errorMessage"), containsString("does not restart on its own"));
		assertThat(scenario.count("select count(*) from host_lms where id = $1", unused.getId()), is(1L));

		assertThat(jobs.start(settings, ACTOR).block().started(), is(true));
		awaitState(id, "FINISHED");

		assertThat(scenario.count("select count(*) from host_lms where id = $1", unused.getId()), is(0L));
		assertThat(scenario.count("select count(*) from source_record where host_lms_id = $1", unused.getId()), is(0L));
		final var phases = phaseNames(id);
		assertThat(phases.indexOf("UNUSED_LMS: HOST_SOURCE_RECORDS") < phases.indexOf("UNUSED_LMS: HOST_BIBS"), is(true));
	}

	// ---- A Host LMS's catalogue ----

	@Test
	void deletingACatalogueLeavesTheHostLmsItsLibraryAndTheirHistory() {
		final var other = scenario.otherHostLms("OTHER_LMS");
		participation(westbrook, false);
		participation(northfield, false);
		scenario.requests(westbrook, 2, "FINALISED");
		// Handed off to the library's own system, so settled as far as DCB is concerned
		scenario.requests(westbrook, 1, "HANDED_OFF_AS_LOCAL");
		final var catalogue = scenario.catalogue(host, other, 3);

		final var plan = preview(catalogueOf(host));

		assertThat(plan.get("canStart"), is(true));
		assertThat(categories(plan), is(Map.of("CATALOGUE", "true/true/2")));

		awaitState(startedId(start(catalogueOf(host), (String) plan.get("planToken"), host.getCode(), "ADMIN")), "FINISHED");

		assertThat(scenario.count("select count(*) from bib_record where source_system_id = $1", host.getId()), is(0L));
		assertThat(scenario.count("select count(*) from source_record where host_lms_id = $1", host.getId()), is(0L));
		assertThat(scenario.count("select count(*) from raw_source where host_lms_id = $1", host.getId()), is(0L));
		assertThat(scenario.column("select client_config->>'ingest' from host_lms where id = $1", String.class, host.getId()),
			contains("false"));
		assertCatalogueLeftItsClusters(catalogue);

		assertThat(scenario.count("select count(*) from host_lms where id = $1", host.getId()), is(1L));
		assertThat(libraryCount(westbrook), is(1L));
		assertThat(scenario.count("select count(*) from location where agency_fk = $1", westbrook.agency().getId()), is(2L));
		assertThat(scenario.count("select count(*) from patron_identity where id = $1 and local_barcode is not null",
			westbrook.identity().getId()), is(1L));
		assertThat(notes(westbrook), contains(NOTE, NOTE, NOTE));
		assertThat(scenario.count("select count(*) from reference_value_mapping where from_context = $1"
			+ " and from_category = 'ItemType'", host.getCode()), is(1L));
		assertThat(scenario.count("select count(*) from dcb_profile_membership where host_lms_id = $1", host.getId()), is(1L));
	}

	@Test
	void aCatalogueIsRefusedWhileALibraryOnItStillTakesPart() {
		final var other = scenario.otherHostLms("OTHER_LMS");
		final var eastgate = onOtherHostLmsWithThisAsSecond(other);
		participation(northfield, false);
		scenario.requests(northfield, 1, "REQUEST_PLACED_AT_SUPPLYING_AGENCY");
		scenario.catalogue(host, other, 1);

		final var plan = preview(catalogueOf(host));

		assertThat(plan.get("canStart"), is(false));
		assertThat(((List<Map<String, Object>>) plan.get("blockers")).stream()
			.map(blocker -> blocker.get("code") + "/" + blocker.get("libraryName"))
			.toList(), hasItems(
				"HOST_LMS_PARTICIPATING/" + westbrook.library().getFullName(),
				"HOST_LMS_PARTICIPATING/" + eastgate.library().getFullName(),
				"REQUESTS_NOT_FINALISED/" + northfield.library().getFullName()));
		assertThat(start(catalogueOf(host), (String) plan.get("planToken"), host.getCode(), "ADMIN").get("started"),
			is(false));
		assertThat(scenario.count("select count(*) from bib_record where source_system_id = $1", host.getId()), is(2L));
	}

	// ---- The REST route ----

	@Test
	void theRestRouteDeletesAnUnusedHostLmsAsADeletionJob() {
		final var unused = scenario.otherHostLms("UNUSED_LMS");
		scenario.catalogue(unused, scenario.otherHostLms("OTHER_LMS"), 3);
		scenario.run("delete from dcb_profile_membership where host_lms_id = '%s'".formatted(unused.getId()));

		final var response = client.toBlocking().exchange(HttpRequest.DELETE("/hostlmss/" + unused.getId())
			.bearerAuth(ADMIN_TOKEN));

		assertThat(response.getStatus(), is(ACCEPTED));
		final var location = response.getHeaders().get(HttpHeaders.LOCATION);
		assertThat(location, startsWith("/deletions/"));
		await().atMost(30, SECONDS).until(() -> "FINISHED".equals(restJob(location).get("state")));

		final var job = restJob(location);
		assertThat(job.get("scope"), is("HOST_LMS"));
		assertThat(job.get("startedBy"), is("subject-of-test-admin"));
		assertThat(scenario.count("select count(*) from host_lms where id = $1", unused.getId()), is(0L));
		assertThat(scenario.count("select count(*) from source_record where host_lms_id = $1", unused.getId()), is(0L));
	}

	/** Each library links to its agency by code alone, as the guard must still find. */
	@Test
	void theRestRouteRefusesAHostLmsStillInUseAndChangesNothing() {
		final var other = scenario.otherHostLms("OTHER_LMS");
		onOtherHostLmsWithThisAsSecond(other);
		scenario.catalogue(host, other, 3);

		final var refused = assertThrows(HttpClientResponseException.class, () -> client.toBlocking().exchange(
			HttpRequest.DELETE("/hostlmss/" + host.getId()).bearerAuth(ADMIN_TOKEN)));

		assertThat(refused.getStatus(), is(CONFLICT));
		final var body = refused.getResponse().getBody(Argument.mapOf(String.class, Object.class)).orElseThrow();
		final var message = (String) body.get("message");
		for (var blocker : List.of("2 agencies", "2 patron identities", "3 libraries", "1 DCB profile membership",
			"Nothing was changed")) {
			assertThat(message, containsString(blocker));
		}
		assertThat(((List<Map<String, Object>>) body.get("blockers")).get(0).get("code"), is("HOST_LMS_IN_USE"));
		assertThat(scenario.count("select count(*) from host_lms where id = $1", host.getId()), is(1L));
		assertThat(scenario.count("select count(*) from bib_record where source_system_id = $1", host.getId()), is(2L));
		assertThat(scenario.count("select count(*) from source_record where host_lms_id = $1", host.getId()), is(3L));
		assertThat(jobCount(), is(0L));
	}

	@Test
	void theRestRoutesAreForAdministratorsAndAnswerNotFoundForWhatDoesNotExist() {
		for (var token : List.of(CONSORTIUM_TOKEN, LIBRARY_TOKEN)) {
			assertThat(restStatus(HttpRequest.DELETE("/hostlmss/" + host.getId()).bearerAuth(token)), is(UNAUTHORIZED));
		}
		assertThat(restStatus(HttpRequest.GET("/deletions/" + randomUUID()).bearerAuth(LIBRARY_TOKEN)), is(UNAUTHORIZED));
		assertThat(restStatus(HttpRequest.GET("/deletions/" + randomUUID()).bearerAuth(CONSORTIUM_TOKEN)), is(NOT_FOUND));
		assertThat(restStatus(HttpRequest.DELETE("/hostlmss/" + randomUUID()).bearerAuth(ADMIN_TOKEN)), is(NOT_FOUND));
		assertThat(scenario.count("select count(*) from host_lms where id = $1", host.getId()), is(1L));
	}

	// ---- Who may do what ----

	@Test
	void libraryStaffMayDoNothingConsortiumStaffDeleteLibrariesAndOnlyAdministratorsHostLmss() {
		final var id = create(everything()).toString();

		for (var role : List.of("LIBRARY_ADMIN", "LIBRARY_READ_ONLY", "INTERNAL_API")) {
			for (var call : List.of(
				Map.entry(PREVIEW, Map.<String, Object>of("request", library("LIBRARY"))),
				Map.entry(START, startVariables(library("LIBRARY"), "token", westbrook.library().getFullName())),
				Map.entry(JOB, Map.<String, Object>of("id", id)),
				Map.entry(JOBS, Map.<String, Object>of()),
				Map.entry(CANCEL, Map.<String, Object>of("id", id)),
				Map.entry(RESTORE, Map.<String, Object>of("id", id)))) {

				assertThat(role + " " + call.getKey(), execute(call.getKey(), call.getValue(), role).getErrors().toString(),
					containsString("Access denied"));
			}
		}

		final var read = job(UUID.fromString(id), "CONSORTIUM_ADMIN");
		assertThat(read.get("state"), is("WAITING"));
		assertThat(read.get("startedBy"), is("Robin Admin"));
		// Consortium staff reach the job, which refuses: waiting to run, it has switched nothing off
		assertThat(first(restore(UUID.fromString(id), "CONSORTIUM_ADMIN").get("blockers")).get("code"),
			is("DELETION_RUNNING"));

		for (var request : List.of(hostAndLibraries(), hostLmsAlone(host), catalogueOf(host))) {
			assertThat(previewErrors(request, "CONSORTIUM_ADMIN"), containsString("Access denied"));
			assertThat(execute(START, startVariables(request, "token", host.getCode()), "CONSORTIUM_ADMIN").getErrors()
				.toString(), containsString("Access denied"));
			assertThat(previewErrors(request, "ADMIN"), not(containsString("Access denied")));
		}
		assertThat(stored(UUID.fromString(id)).state(), is(DeletionJobState.WAITING));
	}

	@Test
	void startsAreRateLimitedPerPerson() {
		final var subject = "rate-limited-" + randomUUID();

		for (int attempt = 0; attempt < 30; attempt++) {
			assertThat(executeAs(START, startVariables(library("LIBRARY"), "stale", "wrong"), "ADMIN", subject).getErrors()
				.toString(), containsString("The confirmation does not match"));
		}

		assertThat(executeAs(START, startVariables(library("LIBRARY"), "stale", "wrong"), "ADMIN", subject).getErrors()
			.toString(), containsString("Too many actions in a minute"));
	}

	// ---- The deleteLibrary mutation, outside a deletion job ----

	@Test
	void deleteLibraryRemovesALibraryWithNothingAttached() {
		final var bare = libraryFixture.saveLibrary(Library.builder()
			.id(randomUUID())
			.agencyCode("BARE")
			.fullName("Bare Library")
			.shortName("Bare")
			.abbreviatedName("BAR")
			.agency(agencyFixture.defineAgency("BARE", "Bare Library", host))
			.build());

		final var result = deleteLibrary(bare.getId());

		assertThat(result.get("success"), is(true));
		assertThat(scenario.count("select count(*) from library where id = $1", bare.getId()), is(0L));
	}

	/** A request involves the library as its borrower, its supplier now or earlier, or its pickup library. */
	@Test
	void deleteLibraryRefusesALibraryStillInUseAndChangesNothing() {
		scenario.requests(westbrook, 1, "REQUEST_PLACED_AT_SUPPLYING_AGENCY");
		scenario.suppliedTo(westbrook, northfield, "LOANED");
		scenario.pickupAt(westbrook, northfield, "PICKUP_TRANSIT");
		supplierRequestsFixture.saveSupplierRequest(SupplierRequest.builder()
			.id(randomUUID())
			.patronRequest(PatronRequest.builder().id(northfieldRequest()).build())
			.localItemId("item-1")
			.hostLmsCode(host.getCode())
			.localAgency(WESTBROOK)
			.isActive(true)
			.build());
		inactiveSupplierRequestsFixture.save(InactiveSupplierRequest.builder()
			.id(randomUUID())
			.patronRequest(PatronRequest.builder().id(northfieldRequest()).build())
			.localItemId("item-earlier")
			.hostLmsCode(host.getCode())
			.localAgency(WESTBROOK)
			.build());

		final var result = deleteLibrary(westbrook.library().getId());

		assertThat(result.get("success"), is(false));
		final var message = (String) result.get("message");
		for (var blocker : List.of("2 locations", "1 patron identity", "5 patron requests as borrower, supplier or pickup library",
			"1 staff account", "Nothing was changed")) {
			assertThat(message, containsString(blocker));
		}
		assertThat(scenario.column("select concat_ws('/', last_edited_by, reason) from library where id = $1", String.class,
			westbrook.library().getId()), contains(""));
	}

	// ---- Helpers ----

	private HashMap<String, Object> library(String scope) {
		return new HashMap<>(Map.of("scope", scope, "libraryId", westbrook.library().getId().toString()));
	}

	private HashMap<String, Object> hostAndLibraries() {
		return new HashMap<>(Map.of("scope", "LIBRARY_AND_HOST_LMS", "hostLmsId", host.getId().toString()));
	}

	private static HashMap<String, Object> hostLmsAlone(DataHostLms lms) {
		return new HashMap<>(Map.of("scope", "HOST_LMS", "hostLmsId", lms.getId().toString()));
	}

	private static HashMap<String, Object> catalogueOf(DataHostLms lms) {
		return new HashMap<>(Map.of("scope", "HOST_LMS_CATALOGUE", "hostLmsId", lms.getId().toString()));
	}

	private DeletionSettings everything() {
		return new DeletionSettings(DeletionScope.LIBRARY, westbrook.library().getId(), null, Set.of(),
			FinishedRequestHandling.ANONYMISE, true, REASON, CATEGORY);
	}

	/** Eastgate, on the other Host LMS, with this scenario's Host LMS as its second system. */
	private Member onOtherHostLmsWithThisAsSecond(DataHostLms other) {
		scenario.hostLms = other;
		final var eastgate = scenario.member("EASTGATE", 1);
		scenario.hostLms = host;
		scenario.run("update library set second_host_lms_id = '%s' where id = '%s'".formatted(host.getId(),
			eastgate.library().getId()));
		return eastgate;
	}

	/** Recorded, waiting for a runner; not yet run. */
	private UUID create(DeletionSettings settings) {
		return jobs.create(settings, ACTOR).block().job().id();
	}

	private void failed(UUID id) {
		scenario.run("""
			update job_checkpoint set value = value || jsonb_build_object('state', 'FAILED', 'errorCode', 'DATABASE')
			where id = '%s'""".formatted(id));
	}

	private void participation(Member member, boolean on) {
		scenario.run("update agency set is_supplying_agency = %s, is_borrowing_agency = %s where id = '%s'"
			.formatted(on, on, member.agency().getId()));
	}

	private UUID northfieldRequest() {
		final var id = randomUUID();
		scenario.run("""
			insert into patron_request (id, patron_id, requesting_identity_id, status_code, date_created, date_updated)
			values ('%s', '%s', '%s', 'REQUEST_PLACED_AT_SUPPLYING_AGENCY', now(), now())"""
			.formatted(id, northfield.identity().getPatron().getId(), northfield.identity().getId()));
		return id;
	}

	private void heartbeatMinutesAgo(UUID id, int minutes) {
		scenario.run("""
			update job_checkpoint set value = jsonb_set(value, '{heartbeatAt}',
				to_jsonb(to_char((now() - interval '%d minutes') at time zone 'utc', 'YYYY-MM-DD"T"HH24:MI:SS.US"Z"')))
			where id = '%s'""".formatted(minutes, id));
	}

	private Connection holdClustersOf(DataHostLms lms) {
		final var holder = Mono.from(operations.connectionFactory().create()).block();
		Mono.from(holder.beginTransaction()).block();
		Flux.from(holder.createStatement(
				"select 1 from cluster_record where id in (select contributes_to from bib_record where source_system_id = $1) for update")
				.bind("$1", lms.getId())
				.execute())
			.concatMap(result -> result.map((row, metadata) -> 1))
			.blockLast();
		return holder;
	}

	private static void advisory(Connection connection, String sql) {
		Flux.from(connection.createStatement(sql).bind("$1", BATCH_SLOT_NAMESPACE).execute())
			.concatMap(result -> result.map((row, metadata) -> String.valueOf(row.get(0))))
			.blockLast();
	}

	// The cluster it shared keeps the other system's bib, selected; its own is retired; both are due to be indexed again
	private void assertCatalogueLeftItsClusters(Catalogue catalogue) {
		assertThat(scenario.column("select selected_bib from cluster_record where id = $1", UUID.class,
			catalogue.sharedCluster()), contains(catalogue.otherBib()));
		assertThat(scenario.column("select concat_ws('/', coalesce(is_deleted, false)::text,"
			+ " (last_indexed is null or date_updated > last_indexed)::text) from cluster_record where id in ($1, $2)",
			String.class, catalogue.sharedCluster(), catalogue.ownCluster()), containsInAnyOrder("false/true", "true/true"));
	}

	private Map<String, Long> owned(Member member) {
		final var library = member.library().getId();
		final var agency = member.agency().getId();
		final var code = member.agency().getCode();

		return Map.of(
			"library", scenario.count("select count(*) from library where id = $1", library),
			"agency", scenario.count("select count(*) from agency where id = $1", agency),
			"location", Math.min(1L, scenario.count("select count(*) from location where agency_fk = $1", agency)),
			"library_user_account", scenario.count("select count(*) from library_user_account where library_id = $1", library),
			"library_contact", scenario.count("select count(*) from library_contact where library_id = $1", library),
			"library_group_member", scenario.count("select count(*) from library_group_member where library_id = $1", library),
			"agency_group_member", scenario.count("select count(*) from agency_group_member where agency_id = $1", agency),
			"library_weekly_measure", scenario.count("select count(*) from library_weekly_measure where agency_code = $1", code),
			"reference_value_mapping", scenario.count("select count(*) from reference_value_mapping where to_category = 'AGENCY'"
				+ " and to_value = $1", code),
			"shelving_location", scenario.count("select count(*) from shelving_location where agency_id = $1", agency));
	}

	private List<String> notes(Member member) {
		return scenario.column("select requester_note from patron_request where requesting_identity_id = $1"
			+ " and local_item_agency_code is null and pickup_location_code is null order by id", String.class,
			member.identity().getId());
	}

	private long libraryCount(Member member) {
		return scenario.count("select count(*) from library where id = $1", member.library().getId());
	}

	private long jobCount() {
		return scenario.count("select count(*) from job_checkpoint where value->>'kind' = 'deletion'");
	}

	private long checkpoint(UUID id, String field) {
		return scenario.count("select coalesce((value->>'" + field + "')::bigint, 0) from job_checkpoint where id = $1", id);
	}

	private DeletionCheckpoint stored(UUID id) {
		return DeletionJsonForTests.read(scenario.column("select value::text from job_checkpoint where id = $1",
			String.class, id).get(0));
	}

	private void awaitState(UUID id, String state) {
		await().atMost(60, SECONDS).until(() -> state.equals(job(id).get("state")));
	}

	private String phase(UUID id, String step) {
		return ((List<Map<String, Object>>) job(id).get("phases")).stream()
			.filter(found -> found.get("name").toString().endsWith(step))
			.map(found -> found.get("done") + "/" + found.get("total"))
			.findFirst().orElseThrow();
	}

	private List<String> phaseNames(UUID id) {
		return ((List<Map<String, Object>>) job(id).get("phases")).stream()
			.map(phase -> phase.get("name").toString())
			.toList();
	}

	private static Map<String, String> categories(Map<String, Object> plan) {
		final var found = new HashMap<String, String>();
		for (var category : (List<Map<String, Object>>) plan.get("categories")) {
			found.put((String) category.get("category"),
				category.get("included") + "/" + category.get("required") + "/" + category.get("rows"));
		}
		return found;
	}

	private static UUID startedId(Map<String, Object> started) {
		assertThat(started.get("started"), is(true));
		return UUID.fromString((String) ((Map<String, Object>) started.get("job")).get("id"));
	}

	private static Map<String, Object> first(Object list) {
		return ((List<Map<String, Object>>) list).get(0);
	}

	private Map<String, Object> preview(Map<String, Object> request) {
		return (Map<String, Object>) data(execute(PREVIEW, Map.of("request", request), "ADMIN")).get("previewDeletion");
	}

	private String previewErrors(Map<String, Object> request) {
		return previewErrors(request, "ADMIN");
	}

	private String previewErrors(Map<String, Object> request, String role) {
		return execute(PREVIEW, Map.of("request", request), role).getErrors().toString();
	}

	private Map<String, Object> start(Map<String, Object> request, String token, String confirmName, String role) {
		return (Map<String, Object>) data(execute(START, startVariables(request, token, confirmName), role))
			.get("startDeletion");
	}

	private Map<String, Object> job(UUID id) {
		return job(id, "ADMIN");
	}

	private Map<String, Object> job(UUID id, String role) {
		return (Map<String, Object>) data(execute(JOB, Map.of("id", id.toString()), role)).get("deletionJob");
	}

	private Map<String, Object> restore(UUID id, String role) {
		return (Map<String, Object>) data(execute(RESTORE, Map.of("id", id.toString()), role))
			.get("restoreLibraryParticipation");
	}

	private Map<String, Object> deleteLibrary(UUID id) {
		return (Map<String, Object>) data(execute(DELETE_LIBRARY,
			Map.of("input", Map.of("id", id.toString(), "reason", "Leaving the consortium")), "ADMIN")).get("deleteLibrary");
	}

	private Map<String, Object> restJob(String location) {
		return client.toBlocking().retrieve(HttpRequest.GET(location).bearerAuth(CONSORTIUM_TOKEN),
			Argument.mapOf(String.class, Object.class));
	}

	private io.micronaut.http.HttpStatus restStatus(HttpRequest<?> request) {
		return assertThrows(HttpClientResponseException.class, () -> client.toBlocking().exchange(request)).getStatus();
	}

	private static Map<String, Object> startVariables(Map<String, Object> request, String token, String confirmName) {
		return Map.of("request", request, "planToken", token, "confirmName", confirmName, "reason", REASON,
			"changeCategory", CATEGORY);
	}

	private static Map<String, Object> data(ExecutionResult result) {
		assertThat(result.getErrors().toString(), result.getErrors().isEmpty(), is(true));
		return result.getData();
	}

	private ExecutionResult execute(String query, Map<String, Object> variables, String role) {
		return executeAs(query, variables, role, "subject-1");
	}

	private ExecutionResult executeAs(String query, Map<String, Object> variables, String role, String subject) {
		return graphQL.execute(ExecutionInput.newExecutionInput()
			.query(query)
			.variables(variables)
			.graphQLContext(Map.of("roles", List.of(role), "userName", "Robin Admin",
				GraphQLAudit.ISSUER, ISSUER, GraphQLAudit.SUBJECT, subject,
				GraphQLSecurityContextCustomizer.AGENCY_CODES, List.of()))
			.build());
	}
}
