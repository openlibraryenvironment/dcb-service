# Agent Operating Notes

## Architecture First

Read `ARCHITECTURE.md` before substantial analysis or changes.

Keep `ARCHITECTURE.md` current when changing module ownership, dependency rules,
extension points, persistence ownership, external integration boundaries, or
known architectural rules.

Classify every new or changed HTTP entry point against the execution-boundary
rule in `ARCHITECTURE.md`; synchronous waits require explicit blocking dispatch
because their completion may need the Netty event loop occupied by the request.

## Persistence and Reuse

- Look for an existing service or repository method before adding one. Reuse
  operations that already enforce the required behavior. For example, find
  empty clusters through the repository and retire them through the existing
  `softDelete` service method so its side effects still run.
- Route access to each domain through its owning service. Use
  `BibRecordService` for bib records and `RecordClusteringService` for cluster
  records. Add missing methods to the domain service and keep repository
  imports and calls within that domain's service and persistence layer.
  If domain ownership is unclear, ask the operator before proceeding.
- Prefer Micronaut Data derived methods when the clauses yield a readable
  method name. Declare them in the shared interface and let Micronaut Data
  generate the implementation when it can.
- Put new hand-written repository SQL in the `Postgres*` implementation under
  `storage.postgres`. Keep new shared repository declarations SQL-free. Mark a
  declaration `@Vetoed` when the PostgreSQL implementation overrides it with a
  custom query.
- Preserve existing method visibility. Ask before widening it for reuse.
  Leave pre-existing SQL where it is unless the task explicitly calls for
  moving it.

## ADR First

Before making dependency or CI/test-run changes, review ADRs in `docs/ADRs/`.

Current required reference:

- `docs/ADRs/0001-full-suite-test-timeout-policy.md`

## Full Suite Test Policy

For full-suite test validation, use the command defined in the ADR:

```bash
GRADLE_USER_HOME="$PWD/.gradle-codex" timeout 30m ./gradlew test --no-daemon --no-build-cache --rerun-tasks
```

Do not terminate full-suite runs early unless there is a confirmed infrastructure/process issue.

## Regression Tests

Cover a DCB behaviour that can regress. Reuse an existing integration fixture when it can exercise that behaviour. A new application or container setup needs a test case that the existing fixture cannot cover.

## Definition Of Done

- Relevant tests or a clear reason they were not run.
- Documentation updated when architecture, module boundaries, extension points,
  persistence ownership, or external integration boundaries change.
- No database schema changes without explicit approval.
