# coordination

- Jobs use `FederatedLockService`. Each subscription attempts the named lock.
  Contention completes empty, while backend errors propagate. Keep each job's
  key and protected work in the calling module.
- Startup, shutdown, the heartbeat task and `/info` use `NodePresenceRegistry`.
  The roster uses `NodePresence`. The info layer owns its JSON projection.
- Micronaut defaults both ports to Hazelcast. Set
  `dcb.federation.lock-provider=postgres` and
  `dcb.federation.presence-provider=postgres` independently.
  `dcb.federation.lock-provider=local` selects process-local locks.
- Application code imports the contracts in `coordination`. Adapter and
  Hazelcast dependencies are checked by `AdapterArchitectureTests`.

## PostgreSQL

- Use the same writable PostgreSQL database across replicas. The lock session
  requires a pinned backend connection through to disconnect. Drain protected
  jobs and switch the lock provider across the fleet before resuming. Each
  presence provider lists the replicas registered with it.
- Each replica opens one shared physical lock session outside the application
  pool. It serializes commands on that session, keeps one owner per job key,
  and releases each completed job's lock individually. The adapter checks all
  held locks every five seconds. Session or ownership loss cancels the jobs
  it protected. The session must close before a replacement can open.
- Presence uses the application pool. The database clock sets expiry at three
  heartbeat intervals. PostgreSQL filters expired nodes on read and removes
  up to 100 expired rows per heartbeat.
