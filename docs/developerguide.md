# Developer Guide

DCB Profile NCIP2.02+ registration lives under
`org.olf.dcb.request.lifecycle.ncip.profile`. Keep controllers thin; application orchestration owns
validation, transactions, synchronization, and revocation. Directory/JWKS network pulls must finish
before redemption starts its database transaction.

Profile directory pulls request the bounded `self=true` view. Preserve the canonical directory URL
for proof claims and membership state; apply the criterion only to the HTTP fetch URI.

`InvitationPolicy.authProfile` is the default. Optional `allowedAuthProfiles` constrains explicit
`RegistrationRequest.authProfile` selections. Keep explicit selections in the canonical descriptor;
legacy omitted selections must retain their historical descriptor shape and use the server-owned default.

Run:

```bash
GRADLE_USER_HOME="$PWD/.gradle-codex" timeout 30m ./gradlew test --no-daemon --no-build-cache --rerun-tasks
```

Cross-system acceptance is in `dcb-ops/docker-local/qa-local.sh
smoke-fallback-host-dcb-request`.

## Tests

Tests share one Testcontainers PostgreSQL instance per Gradle test worker. Each Micronaut context has a two-connection R2DBC pool and a two-connection JDBC pool. R2DBC starts empty, evicts idle connections after two seconds, and fails an acquisition after 30 seconds. Fixture cleanup uses one connection to stream rows and one to delete them sequentially. Do not replace this with an unbounded read or delete fan-out. CI logs each started test so a stalled suite has a last known test.

DCB defaults to Micronaut's R2DBC transaction implementation. Set
`dcb.r2dbc.legacy-transaction-operations.enabled=true` only as a restart-required
diagnostic fallback while investigating a regression. Reactive work uses R2DBC
operations; blocking JDBC work uses `DefaultDataSourceConnectionOperations`.
Do not inject the generic contextual `DataSource`: with both transaction systems
present it cannot choose a connection-operations bean. A test report containing a
dropped R2DBC `The connection is closed` error fails Gradle.

Electronic availability is transient. Add fields only to `AvailabilityResponseViewV2`; never extend the fragile legacy view.

## HTTP-client metrics

HTTP-client timers use URI templates rather than individual record paths. The default
`k-int.metrics.static-templates` list groups Koha public and staff bibliography-item reads,
Sierra harvesting/item/hold calls, and Polaris harvesting/item/hold/workflow calls
by operation; requests without a template use `UNKNOWN`, retaining destination, method and
outcome labels. Additional templates must be fixed patterns, never expanded IDs. Deployment
overrides of the list replace the defaults. A release starts a fresh metric registry;
existing per-record timers are not removed from an already running process.

Sierra item-ID patterns match numbers only, keeping `items/query` and `items/checkouts`
out of that category. API-prefix parameters and Polaris workflow IDs are placeholders;
protected PAPI paths also replace the inserted authentication token with `{token}`.
Workflow types sharing the same path remain aggregated. HTTP method and status still
distinguish reads, writes and failures. The default list contains 15 templates.

## Availability backfill

The scheduled availability backfill refreshes the location facets. Its ISO-8601 grace periods are
`dcb.jobs.availability.mapped-recheck-grace-period` (`P60D`) and
`dcb.jobs.availability.recheck-grace-period` (`P14D`). Set either per deployment to control the
refresh/load trade-off.

## OAI-PMH checkpoints

`OaiPmhIngestSource` defaults to `HIGHEST_TIMESTAMP`: after the final resumption-token page, the next
inclusive `from` is the greatest record datestamp observed across the harvest. Boundary records replay
by design. `FolioOaiPmhIngestSource2` overrides this with `INTERNAL_CLOCK`, preserving established FOLIO
behaviour for feeds where many records can share one second-resolution datestamp. New OAI adapters should
use the default unless their provider has a documented equivalent constraint.

Set `DCB_SOURCE_IMPORT_SKIP_UNCHANGED_RECORDS=true` to keep successfully processed source records out
of the ingest queue when a delta harvest returns identical JSON. Full harvests still queue every
record. The setting defaults to `false`. To restore the original import behavior, set it to
`false` and roll the DCB deployment. Both settings use the existing harvest checkpoints.

## Discovery metadata rebuild

New MARC mappings require reharvest, reprocess and shared-index rebuild; deployment alone does not enrich
existing clusters.

1. Record deployed revisions, source/index counts, the fixed physical index and sample cluster JSON. Copy
   the current index to a uniquely named backup with Elasticsearch `_reindex`; verify its source document
   count and retain it until acceptance passes. DCB currently has no shared-index alias rollback.
2. For each approved test Host LMS, reset its checkpoint with
   `POST /admin/sourceImport/{hostLmsCode}/resetCheckpoint?reason=discovery-metadata-rebuild`. Do not run this
   against production without a separate operational approval.
3. Let the scheduled import finish; monitor `GET /admin/sourceImport/status` and compare source counts.
4. Run `POST /admin/reprocess?criteria=ALL`; wait for housekeeping status to become inactive.
5. Run `POST /admin/reindex/START`; verify completion, document count, non-empty rich metadata and member
   objects, then validate the legacy availability endpoint.
6. On failure, stop the rebuild and retain both the database and backup index. Restoring the fixed primary
   index requires a separately approved destructive replacement: recreate its normal mapping, reindex the
   backup `_source`, verify counts, then restart consumers. Never delete the backup before acceptance.
