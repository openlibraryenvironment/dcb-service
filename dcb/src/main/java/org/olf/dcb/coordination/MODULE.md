# coordination

- Jobs use `FederatedLockService`. Each subscription attempts the named lock.
  Contention completes empty, while backend errors propagate. Keep each job's
  key and protected work in the calling module.
- Startup, shutdown, the heartbeat task and `/info` use `NodePresenceRegistry`.
  The roster uses `NodePresence`. The info layer owns its JSON projection.
- Micronaut defaults both ports to Hazelcast.
  `dcb.federation.lock-provider=local` selects process-local locks and leaves
  node presence on Hazelcast.
- Application code imports the contracts in `coordination`. Adapter and
  Hazelcast dependencies are checked by `AdapterArchitectureTests`.
