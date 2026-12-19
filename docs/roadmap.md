# Roadmap

- Verify HTTP-client metric counts stay bounded under sustained Koha, Sierra and Polaris activity, then qualify
  Prometheus collection and memory/pool correlation dashboards.

- Merge and release `/items/availability-v2`; keep legacy response compatibility.

- [Add DCB Admin NCIP onboarding readiness and invitation issuance](backlog/current/dcb-ncip-onboarding.md).
- Add administration for membership synchronization, sensitive-change review and revocation.
- Allow bound clients to query remote status securely.
- Consider an optional application/approval admission mode.
- Add origin allow-list policy and richer synchronization audit.
- Monitor OAI-PMH boundary replay volumes and provider-specific timestamp granularity.
- Review real Discovery records and tune presentation without removing canonical transport fields.
