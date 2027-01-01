# dcb-service Architecture

This is a high-level starting model for developers. Keep implementation details
in focused docs or module notes.

## Main Modules

- `core.model`: persisted domain records and shared value objects.
- `storage`: repository interfaces and persistence adapters.
- `coordination`: job-lock and node-presence ports. See
  `dcb/src/main/java/org/olf/dcb/coordination/MODULE.md`.
- `request.workflow`: DCB request state machine transitions.
- `request.fulfilment`: request orchestration and host-facing fulfilment work.
- `request.lifecycle`: lifecycle strategy and evidence boundaries. See
  `dcb/src/main/java/org/olf/dcb/request/lifecycle/MODULE.md`.
- `request.lifecycle.placement`: imperative/declarative placement strategy
  selection and placement result projection.
- `request.lifecycle.ncip`: NCIP protocol adapter.
- `tracking`: scheduled polling, host-state change detection, and tracking
  evidence adaptation. See `dcb/src/main/java/org/olf/dcb/tracking/MODULE.md`.
- `core.interaction`: host LMS client contracts and implementations.
- `core.api` and `graphql`: external HTTP/GraphQL APIs.
- `ingest`, `indexing`, `availability`: bibliographic and availability data
  pipelines.
- `request.notes`: notes and tags staff add to a patron request. Depends on
  `storage` and `security` only, never on workflow; GraphQL exposes it through
  `PatronRequestNoteDataFetchers`.

Add `MODULE.md` files under significant modules when local ownership rules,
extension points, or constraints need more detail than this overview.

## Ownership

- `request.workflow` owns DCB patron request state transitions.
- `request.lifecycle` owns strategy selection and lifecycle evidence boundaries.
- Protocol adapters own protocol parsing, validation, authentication, and
  acknowledgement.
- Host LMS clients own external system calls and system-specific status mapping.
- Repositories own database access. Application services should not bypass them.
- Admin and GraphQL layers expose state; they should not own workflow decisions.
- `security.RequestInvolvement` owns which libraries may read a patron request
  (borrower, current supplier, pickup); `PatronRequestAccessGuard` owns the narrower
  rule for acting on its workflow.
- `core.deletion` owns library and Host LMS deletion. A deletion job is a
  `job_checkpoint` row, run in batches of at most 1,000 rows by
  `ReactiveJobRunnerService`. `DeletionChunkProcessor` fences each batch in the
  runner's transaction: the job's row locked without waiting, its `seq` unchanged,
  and one of `dcb.deletion.max-concurrent-batches` advisory locks free. Any
  instance may run any job; a job that waits, or whose runner has not written for
  two minutes, is resumed by the next instance's one-minute schedule.

## Dependency Rules

- Workflow must not depend on protocol packages such as
  `request.lifecycle.ncip`.
- Domain models must not depend on protocol packages or host LMS implementations.
- Protocol adapters must map external messages into lifecycle abstractions; they
  must not directly decide DCB request state.
- Host LMS implementations must not depend on workflow transitions.
- Persistence remains behind repositories in `storage`.
- Jobs and node-roster consumers depend on coordination ports. Hazelcast
  dependencies belong in `coordination.adapter.hazelcast`. The PostgreSQL
  adapters use dedicated stores in `storage.postgres`.
- New cross-module dependencies need an explicit architecture note or backlog
  item.
- `core.HostLmsDeletionGuard` reads `DcbProfileMembershipRepository` in
  `request.lifecycle.ncip.profile.persistence` to count the memberships bound to
  a Host LMS before it is deleted. It is the only dependency from `core` on that
  package, and it reads one count only.
- `storage.DeletionBatchRepository` holds the deletion job's reads, and its writes
  to the tables no service owns, each one bounded batch on the connection the
  batch commits on, naming the index it reads by; its interface lists those
  tables. A table with an owning service is written through that service: a
  bounded method in the domain's `Postgres*` repository, exposed by a service
  method that requires the transaction already open, so the write commits or
  rolls back with the batch's fenced transaction and runs under its statement
  limits. `core.deletion` therefore uses `AgencyService`, `LocationService`,
  `ReferenceValueMappingService`, `HostLmsService`, `ProcessStateService`,
  `AlarmsService`, `LibraryUserProvisioningService`, `PatronRequestService`,
  `SupplierRequestService` and `DcbProfileRegistrationService`. Bibs go through
  `BibRecordService`, so each leaves its cluster and an emptied cluster is
  retired through the clustering service.

## Extension Points

- Placement strategy selection:

  ```text
  workflow transition
    -> lifecycle placement strategy service
    -> imperative or declarative adapter
    -> placement result projection
  ```

- Lifecycle evidence ingestion:

  ```text
  polling or protocol inbound message
    -> canonical lifecycle evidence
    -> evidence projection and audit
    -> workflow progression when the caller is reactive
  ```

  `LifecycleEvidenceProjector` owns projection/audit. `LifecycleEvidenceIngestor`
  wraps it for reactive inbound messages and then runs workflow progression.
  Polling may use the projector directly because `TrackingService` already runs
  workflow progression after checking all systems.
  Projection is based on canonical lifecycle fields such as role, resource,
  operation, and status. Polling resource names are compatibility metadata only.

- Host LMS support: implement or extend `HostLmsClient` capability slices.
- Protocol support: add protocol adapters below `request.lifecycle.<protocol>`
  and map to lifecycle abstractions.
- Supplier refusals: when a supplier's own configuration refuses a supplier
  hold, the adapter raises `core.interaction.SupplierRefusedRequestProblem`,
  titled with the library and the cause. Placement then re-resolves the request
  or ends it in ERROR, as the consortium's settings decide; core code never
  tests for one library system's refusal.

## Persistence

Persistence is owned by repositories in `storage` and implementations in
`storage.postgres`.

Ingest commits each bib, its clustering changes and its process audit together.
Clustering must finish consuming a query before waiting for writes triggered by
its rows on the same R2DBC connection. Otherwise the write can block the read
it depends on. Match queries read up to 500 points at a time in bib ID and
match-point ID order. `ProcessAuditService.auditQueryResults` timestamps each
high-confidence hit as it arrives and inserts the individual entries after
reading that page. Finish cluster lookups, comparisons and audit writes for
the page before starting the next query on the same connection. Carry the
last bib of a full page forward until all its match points have been read.
Page boundaries do not commit or release the connection.
Each distinct matching bib contributes one vote to its cluster, even when
its identifiers span pages. Low-confidence comparisons use all the evidence
for each bib and skip clusters that already matched.

Reactor, ingest and the R2DBC pool share `scaling.factor`. Keep the default,
which uses the JVM's available processor count with a minimum of two.
Override it only on virtualised systems where measured throughput shows
that the instance can sustain more work than the CPU allocation suggests.
An invalid value logs a warning and falls back to two. Before the full
application context starts, Reactor setup reads the environment and calls
the same static calculation as the immutable `InstanceConfig` interface.

The recommended pool maximum is `max(4, scaling.factor + 1)`. The initial size
defaults to the smaller of five and the pool maximum. Ingest limits source
conversion and record processing to half the recommendation per stage,
rounded down. R2DBC still reads existing pool overrides directly. They do
not change the concurrency limits calculated from `scaling.factor`.

`DeletionConfig` binds `dcb.deletion.max-concurrent-batches` and limits deletion
to half the same recommended maximum as ingest. The default is two batches,
with an upper bound of 16. Each active batch holds a database connection
until the runner commits its checkpoint.

Ingest and deletion retain their immutable configuration instances and read
the current limits for each page, processing chunk and batch slot request.
This lets new work pick up configuration reloads. A running ingest stage
keeps the limit it started with.

The pool waits up to 20 seconds per acquisition attempt. Monitor
`r2dbc.pool.pending` alongside `r2dbc.pool.acquired` and `r2dbc.pool.max.allocated`.

`PatronRequest.status` records workflow state. `PatronRequest.outcome` separately
records the business result (`SUPPLIED`, `NOT_SUPPLIED`, `CANCELLED`, or
`UNKNOWN`) so finalisation does not erase whether fulfilment succeeded.

`PatronRequest.dcbBibId` records the submitted cluster's selected DCB bib at
placement. Workflow and GraphQL resolve its current cluster through catalogue
membership. The submitted cluster ID stays in `bib_cluster_id` for fallback
and historical queries. Cluster retirement copies the selected bib ID to
older requests that lack it before clearing the cluster's selected bib.
Housekeeping locates empty clusters through the repository and retires them
through the same clustering service used during reclustering.

No database schema changes are permitted without explicit approval. This includes
new tables, columns, indexes, migrations, and changes to persisted domain model
shape.

## External Integrations

External system details are isolated in:

- `core.interaction.*` for LMS APIs.
- `request.lifecycle.ncip` for NCIP.
- API/controller packages for inbound service APIs.
- ingest/indexing packages for bibliographic data sources and search systems.

Generic OAI-PMH ingest checkpoints from the greatest source datestamp observed and accepts inclusive
boundary replay. FOLIO OAI is the explicit exception: it retains the internal-clock checkpoint because
FOLIO's second-resolution datestamps can place more than a page of records on one boundary.

Do not leak protocol DTOs, XML models, or host-specific response objects into
workflow transitions.

The `indexing` module owns shared-index settings. Deployments configure the
replica count with `dcb.index.number-of-replicas` (default `1`); DCB applies it
when creating an index and reconciles the current version at startup.

## Boundary Rules

- Imperative HTTP routes that synchronously wait on database, HTTP, filesystem or
  equivalent work must dispatch at the controller boundary with
  `@ExecuteOn(TaskExecutors.BLOCKING)`. This keeps Netty event loops available for
  the completions on which that work may depend. Reactive routes remain on the
  event loop only when every reachable operation is non-blocking; reactive return
  types alone are not proof. Do not replace this classification with a global
  `micronaut.server.thread-selection` change.
- `DELETE /hostlmss/{id}` dispatches to the blocking executor. `GET /deletions/{jobId}`
  reads one `job_checkpoint` row and one data change log entry through R2DBC and stays on
  the event loop.
- Live availability fans out to every contributing library's LMS. `/items/availability`
  answers for one cluster, so N clusters is N inbound requests this service cannot see as
  one page of one list. `/items/availability/batch` exists to give that a bound: a cap on
  clusters per request (`dcb.live-availability.batch.max-clusters`) and an explicit
  concurrency across them (`dcb.live-availability.batch.concurrency`). Outbound concurrency
  is that second number times the members of a cluster. **Neither route is authenticated**,
  so the ingress rate limit is still required.
- A Host LMS that cannot answer a patron-facing question leaves the `HostLmsClient` method
  unimplemented, so the capability is ABSENT rather than reported as zero. `countHoldsForPatron`
  and `getLocalPatronAccount` both work this way: an empty Mono means "this system will not
  say", and every caller must render that differently from "there is nothing". Do not give
  either a default that returns a value.
- DCB request state changes belong in `Handle...` workflow transitions.
- DCB state-model documentation is generated from `PatronRequestStateTransition`
  beans through `StateModelService`. Do not maintain a parallel static state
  model file.
- `request.workflow` transitions decide DCB state movement from projected
  evidence. They must not call `HostLmsService` or `HostLmsClient` directly.
  Host side effects must sit behind lifecycle, placement, or fulfilment ports so
  declarative and imperative host strategies remain interchangeable.
- `Handle...` workflow transitions are the application reaction layer. They
  consume projected peer state and decide what DCB should do next.
- Incoming notifications update peer evidence, not DCB request state directly.
- Polling and reactive inbound messages should converge at the lifecycle
  evidence boundary before projection, audit, and workflow progression.
- `TrackingServiceV3` is the default polling implementation. `TrackingServiceV4`
  is selected only with `dcb.tracking.service=v4` and routes polling state
  changes through lifecycle evidence projection.
- `TrackingScheduler` owns scheduled tracking task registration. Tracking
  service implementations are invoked through the `TrackingService` interface
  and must not register their own scheduled tasks.
- `RequestTrackingPolicy` owns per-role automatic-poll eligibility across the
  request lifecycle. Mixed-mode requests poll only scheduled roles.
- Admin transaction history must explain state changes consistently regardless
  of whether evidence came from polling or an inbound protocol message.
- Event-driven tracking must have explicit idempotency and retry semantics.
