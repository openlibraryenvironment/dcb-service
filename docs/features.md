# Features

- Catalogue ingest, clustering, availability, and request orchestration.
- HTTP-client timing by URI template for selected Koha, Sierra and Polaris operations, with an `UNKNOWN` fallback for untemplated requests.
- Versioned electronic-item availability with an unchanged legacy contract.
- Source-aware OAI-PMH checkpoint policies with observed-timestamp resumption by default and preserved
  FOLIO clock semantics.
- Rich, structured MARC discovery metadata and serialized cluster-member holding summaries.
- NCIP v2.02 host integration with reciprocal JWT/JWKS authentication.
- DCB Profile NCIP2.02+ invitation issuance, constrained authentication-profile selection,
  non-consuming preflight, and atomic redemption.
- 15-minute server-filtered self-directory synchronization with sensitive-change review.
- Membership revocation that disables participation while preserving history.
- Notes and tags on patron requests, attributed to a library or the consortium rather than a
  person, readable by every library involved in the request.

The registration REST contract is generated from
`/api/v1/dcb-profile-ncip2`; see the deployed OpenAPI document.
