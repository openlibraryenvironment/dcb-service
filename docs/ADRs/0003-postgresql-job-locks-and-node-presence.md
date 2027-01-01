# ADR 0003: PostgreSQL job locks and node presence

- Status: Proposed
- Date: 2026-12-31

## Context

Hazelcast prevents overlapping tracking, harvest, watchdog, ingest,
availability, cluster housekeeping and index jobs across replicas. It also
supplies the node roster in `/info`. PostgreSQL already stores job checkpoints.

## Decision

**Job coordination.** Narrow `FederatedLockService` to a reactive
run-if-acquired operation. Preserve the existing job keys and skip semantics.
Keep the Hazelcast adapter during migration. The PostgreSQL adapter uses
`pg_try_advisory_lock` with reserved, stable keys in the database shared by the
replicas. Share one physical session per replica outside the application
pool. Serialize commands and admit each job key once locally because
PostgreSQL advisory locks are reentrant within a session. Release each job's
lock on completion, error or cancellation. If ownership is lost or release
cannot be confirmed, discard the session and stop every job it protected.
Work keeps its existing transactions.
[PostgreSQL advisory locks](https://www.postgresql.org/docs/current/explicit-locking.html#ADVISORY-LOCKS)

**Node presence.** Use a separate registry port backed by `dcb_node_presence`.

| Column | Type |
| --- | --- |
| `node_id` | `uuid` primary key, one per process |
| `name` | `text` |
| `node_start` | `text`, existing display format |
| `scheduled_tasks` | `boolean` |
| `last_heartbeat_at` | `timestamptz`, nullable |
| `expires_at` | `timestamptz`, indexed |

Register at startup, upsert on each heartbeat and remove the row on graceful
shutdown. Heartbeat even when scheduled jobs are disabled. Set expiry using
the database clock and three heartbeat intervals (15 minutes by default).
Filter expired rows in SQL and prune them in bounded batches.

`/info` keeps `dcbNodes` as an object keyed by UUID. Each entry exposes `name`,
`nodeStart` and `scheduledTasks` as strings. `lastHeartbeat` remains absent
until the first heartbeat and is then an epoch-millisecond string.
[Current projection](../../dcb/src/main/java/org/olf/dcb/info/DcbInfoSource.java#L84)

## Provider settings

Both providers default to Hazelcast. Set `dcb.federation.lock-provider=postgres`
and `dcb.federation.presence-provider=postgres` independently. The presence
table is created by `V9_4_004`. PostgreSQL presence shows the replicas using
that registry.

## Rollout and rollback

1. For each current single-replica deployment, let active jobs and delayed index
   cleanup finish. Stop DCB, then start it with both providers set to PostgreSQL.
2. Check that `/info` shows the running node with the existing response shape
   and verify a scheduled job runs. After verification, remove Hazelcast from
   the build and retain the previous image for rollback.
3. To roll back, stop DCB and start the Hazelcast-capable image with both
   providers set to Hazelcast.

## Consequences

PostgreSQL availability governs job coordination and the shared roster.
Advisory locks prevent overlap while held. External LMS and index operations
still need idempotency where an in-flight call can outlive its lock.
