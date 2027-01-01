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
that registry. The adapter release precedes the dual-publishing bridge.

## Rollout and rollback

1. Obtain schema approval. Deploy a bridge release that publishes presence to
   both backends under the same Hazelcast member UUID. Keep reads and locks on
   Hazelcast until all replicas run the bridge.
2. Switch `/info` reads to PostgreSQL after verifying roster parity, response
   shape and crash expiry. Switch reads back independently during dual publishing.
3. Pause protected schedules and manual reindex. Drain active jobs and delayed
   index cleanup. Switch every replica to PostgreSQL locking before resuming.
   Reverse the same sequence for lock rollback. The two backends grant locks
   independently.
4. After the rollback window, remove Hazelcast and dual publishing. For a later
   rollback, restore the bridge fleet-wide with PostgreSQL selected before
   switching either capability back. Verify the Hazelcast roster before
   switching presence reads.

## Consequences

PostgreSQL availability governs job coordination and the shared roster.
Advisory locks prevent overlap while held. External LMS and index operations
still need idempotency where an in-flight call can outlive its lock. Validate
contention, cancellation, process loss and database failover with two replicas
before removing Hazelcast.
