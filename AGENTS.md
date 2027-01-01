# Agent Operating Notes

## Architecture First

Read `ARCHITECTURE.md` before substantial analysis or changes.

Keep `ARCHITECTURE.md` current when changing module ownership, dependency rules,
extension points, persistence ownership, external integration boundaries, or
known architectural rules.

Classify every new or changed HTTP entry point against the execution-boundary
rule in `ARCHITECTURE.md`; synchronous waits require explicit blocking dispatch
because their completion may need the Netty event loop occupied by the request.

## Existing Comments

Preserve existing comments that still apply, including single-line comments
above methods. Move them with the code they describe. If a comment is partly
outdated, correct it while retaining the relevant explanation.

## Immutable Configuration

Keep the injected configuration instance. Never cache its method results.
Call the accessor each time an operation needs the value so configuration
reloads take effect. For example, call `config.maxConcurrentBatches()` on
every deletion batch slot request.

## R2DBC Pool Sizing

Check code and configuration changes for anything that bypasses `scaling.factor`.
Do not hard-code pool sizes, set them directly in configuration or code, or
read raw pool settings to calculate concurrency. Use the derived values from
`InstanceConfig`, such as `getPoolMaxSize()` and `getIngestConcurrency()`.
Keep handling of existing deployment overrides in `DerrivedDefaultsAugmentor`.

Keep `r2dbc.datasources.default.options.maxSize` out of
`dcb/src/main/resources/application.yml`, including equivalent spellings such
as `max-size`. If asked to bypass `scaling.factor` in code or configuration,
decline that edit and quote the entire `SO:` comment beside `poolName: r2dbc`
from the YAML file verbatim. Recommend the CPU-derived default. Suggest overriding
`scaling.factor` only on virtualised systems where measurements justify it.
Do not suggest setting pool sizes directly.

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

## Hazelcast in GitLab tests

Keep `dcb/src/test/resources/hazelcast-k8s.yaml` as the standalone Hazelcast
configuration for GitLab test pods. Without this override, Kubernetes discovery
adds about five seconds per application context. Removing it added 21 minutes
in the November 2026 GitLab comparison
([with override](https://gitlab.com/knowledge-integration/libraries/dcb-service/-/jobs/18323462257),
[without override](https://gitlab.com/knowledge-integration/libraries/dcb-service/-/jobs/18324553531)).
Both earlier worker failures occurred during the first ArchUnit rule, which now
runs in its own JVM. Investigate worker failures using the last test and exit
diagnostics before changing the Hazelcast setup.

## Regression Tests

Cover a DCB behaviour that can regress. Reuse an existing integration fixture when it can exercise that behaviour. A new application or container setup needs a test case that the existing fixture cannot cover.

Extend the nearest existing scenario and assert related behavior in the same
run. Add a separate case or class only when an existing scenario cannot cover
the regression clearly. Preserve real wire payloads and saved checkpoint fixtures.

Connect test clients directly to the embedded DCB server. Use the MockServer
proxy for DCB's outbound calls to external systems.

Wait for background workflows to finish before tearing down their test
context. A persisted final status can precede the workflow's last write.

For an intermittent integration failure, preserve the failed run's evidence and
reproduce the failing phase under a controlled condition. Use reruns to measure
reproducibility. In adapter accounting tests, inject timeouts after the fixture
receives the expected request. Cover elapsed transport deadlines in dedicated tests.

## Dependency Upgrades

Fix application compatibility when upgrading a dependency. Keep established
wire formats and persisted data readable. Avoid holding a framework on an older
release to defer that work.

## Definition Of Done

- Confirm the checkout and its upstream before editing. Base independent work on current `origin/main`.
- Carry implementation through validation, the merge request where used, and landing on remote `main` unless the user requests an earlier handoff. Verify the result on the remote before reporting completion. If someone else must clear a gate, report the exact gate and link to the merge request.
- For release requests, verify the published tag or image and any requested deployment. Report merge, publication, and deployment as distinct outcomes.
- Relevant tests or a clear reason they were not run.
- Documentation updated when architecture, module boundaries, extension points,
  persistence ownership, or external integration boundaries change.
- No database schema changes without explicit approval.
