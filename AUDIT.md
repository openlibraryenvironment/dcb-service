# DCB Service delivery effort audit

This cumulative ledger records conventional-equivalent developer-days for
delivered work. Add each contribution under a stable audit ID with its
assessment, rationale and verification evidence. Use `TBC` for unknown
effort. Link future source contributions with the `Audit-Item` and
`Audit-Role` commit trailers.

## DCB-OCI-PUBLICATION-RECEIPT: Record the candidate build published by CI

Effort-Days: TBC
Effort-Status: unresolved

Record the exact source revision, image repository, tag and manifest digest
after publishing the JVM candidate. Check that the Harbor manifest points to
the image built by the same workflow before uploading the receipt.

## DCB-CLUSTERING-TRANSACTIONS: Preserve clustering transaction boundaries

Effort-Days: 3.25
Effort-Status: partial

Dependencies: None.

Corrects: None.

Delivered in [v9.4.2](https://gitlab.com/knowledge-integration/libraries/dcb-service/-/tags/v9.4.2).
The change separates bounded matching reads from process-audit writes while
preserving transaction rollback for clustering and its audit records.
The [tagged integration tests](https://gitlab.com/knowledge-integration/libraries/dcb-service/-/blob/v9.4.2/dcb/src/test/java/org/olf/dcb/core/clustering/LowConfidenceClusteringIntegrationTests.java)
cover cluster selection, audit attribution and rollback.

| Activity | Developer-days | Basis |
| --- | ---: | --- |
| Transaction analysis | 0.50 | Trace clustering reads and audit writes on the same connection |
| Implementation | 1.75 | Page matching and audit operations and preserve the transaction boundary |
| Regression coverage | 1.00 | Exercise cluster selection, audit attribution and rollback |
| Product-owner analysis | TBC | |
| **Known total** | **3.25** | |

## DCB-POSTGRESQL-COORDINATION: Add PostgreSQL job locks and node presence

Effort-Days: 6.00
Effort-Status: partial

Dependencies: None.

Corrects: None.

Merged in [!653](https://gitlab.com/knowledge-integration/libraries/dcb-service/-/merge_requests/653).
The coordination ports allow PostgreSQL to provide opt-in job locking and
node presence while preserving the `/info` roster contract.
The [implementation notes](docs/ADRs/0003-postgresql-job-locks-and-node-presence.md)
record provider selection and rollback. The [integration tests](dcb/src/test/java/org/olf/dcb/coordination/adapter/postgres/PostgresCoordinationTests.java)
cover jobs stopping on lock-session loss and roster recovery after heartbeat
expiry.

| Activity | Developer-days | Basis |
| --- | ---: | --- |
| Design and port extraction | 1.00 | Preserve scheduler and roster contracts across providers |
| Job lock adapter | 2.00 | Handle contention, cancellation and session loss |
| Node presence adapter | 1.50 | Persist heartbeat and expiry and project the roster |
| Regression coverage and rollout notes | 1.50 | Exercise both providers and document provider selection and rollback |
| Product-owner analysis | TBC | |
| **Known total** | **6.00** | |
