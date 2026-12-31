# DocketTrail engineering log • 31 December 2026

Start with [Session 3](Session-3.md), [full code and line notes](Source.md), [acceptance register](trace.csv) and [prior walkthrough](../docs/Session-2.html). The register is a crosswalk, not a percentage. P01–68 are the Phase 0 estimates. I01–38 are original issues with proposed T identifiers. BR pairs carry 50 examples for W01–25. F01–06 are the SRS journey. Operation names refer to the original 20 OpenAPI entries. L rows require practitioner review and R rows track 14 risks. Repeated references describe overlapping work. An open row has no verified end-to-end acceptance. Partial means some evidence only. Proposal IDs are not executed tests.

## Ten calendar days • India

The 24-week PRD sequence M1–M8 and later service work remain in scope. Discovery sessions 1–2 covered courts and providers, 3 actors, 4 workflows, 5 priority, 6–7 business rules and engineering preparation. Revisit these on D1, D3 and D9. Coding sessions 1–3 are the connection check, firms and memberships on D1. No authoritative numbered list of future sessions was found. These are proposed daily batches. Hours are the original backlog totals assigned to each day, not predictions of elapsed time. A ten-hour daily capacity scenario leaves 428 hours uncovered even before new work.

|Day|Date|Milestone / development phase|Baseline h|Exit evidence required|
|---|---|---|---:|---|
|1|Dec 31|M1–2 / 1,2,4,5|35|Practitioner interviews, clean build, authentication, owner creation, invite, scope, revoke and reassign|
|2|Jan 1|M2–3 / 2,3,6|56|PostgreSQL migration and tenant tests, clients, matters, resumable private uploads, malware gate, versioned search and indexed packet|
|3|Jan 2|M3,6 / 2,6|105|Versioned Telangana and district profiles, intake, review, approval, export, simulated receipt, return, corrections, reapproval and follow-up|
|4|Jan 3|M6 and later / 6,7|41|Delivery evidence, notifications, vendor assignments, runner custody and service attempts with exception paths|
|5|Jan 4|M4 / 3,6,7|50|Integer paise ledger, invoice, waiver, refund, duplicate reconciliation, audit, admin reports and fee gate on dispatch|
|6|Jan 5|M5 / 8|54|Licensed or synthetic benchmark set, OCR, classification, fields, model versions, confidence, human review, abstentions and worker outage|
|7|Jan 6|M6 / 5|47|Responsive integrated journeys, English/Telugu, keyboard, client and corporate scope, self-represented intake|
|8|Jan 7|M4,7 / 7,9|67|Outbox, Kafka replay, gateway and caching experiments, load balancing, container build, Terraform plan, CI, SLOs, traces and rollback|
|9|Jan 8|M7–8 / 3,4,7,9|65|Review court sources, isolate tenants, scan dependencies, recover ambiguous receipts, stress, restore, regression, usability and incident drills|
|10|Jan 9|M8 / all|8|Reproduce demo, audit acceptance gaps, deployment smoke evidence if available, ER/API/security reports, benchmark evidence, resume and interview review|

Critical path starts with authenticated actor → durable owner and grant transaction → matter scope → immutable versions → approval digest → payment clearance → outbox → simulator → linked correction. D3 may prepare and export packets. Keep dispatch closed until the D5 fee gate and durable attempt are verified. Start the outbox with the attempt, then benchmark broker delivery on D8. Practitioner validation, authorised interfaces and real provider credentials are separate gates. Keep all local activity synthetic. No live service, court submission, signature or payment. No paid infrastructure, destructive migration or public deployment without approval.

## Days 2–3 checkpoint

[Packet preparation, review and simulator](Day-3.md) · [Indexed code and explanations](Day-3-source.md). Continue on feature/telangana-packets, stacked on PR 3. Use synthetic data. Runtime scanner and private bucket qualification, hostile-file isolation, profile publishing, richer findings and defect handling remain open. Carry these gates into the next batch. The simulation has no credential or connector for court submission.

## Day 2 checkpoint (historical)

[Database, cases and evidence](Day-2.md) · [Implementation and teaching notes](Day-2-source.md). Continue on feature/postgres-matters. The new branch supersedes the memory storage and missing CI described below. Next address document upload, isolation, quarantine and immutable versions before assembling a filing. See the acceptance register for open gates.

## Day 1 checkpoint (historical)

Original PRD, 12 engineering specifications, Phase 0 BRD package, workflow examples, source controls and repository were reconciled at ID level. Some prose requirements such as accessibility thresholds, retention, account recovery and new invoice contracts still need independent executable tests. The original dates and rules are design inputs pending fresh court-specific verification.

Session 1 status, Session 2 directory and Session 3 identity flow work locally. No repository workflow configured at inspection. Registration is delegated to local Keycloak. Firm owner is derived from its subject. Member invitations are manually conveyed. No profile editing, verified email, MFA, session revocation at the identity provider, active firm selector, matter reassignment, row security, persistent audit or replay-safe onboarding yet. No security certification, production readiness or benchmark claim.

Next work begins on feature/memberships. Review PR 1 before merging the stacked PR. Preserve its commits when possible. First add actor-scoped onboarding keys with mismatched-body rejection and race tests. Then migrate to PostgreSQL and move policy and locks into transactional services. Exercise two tenants with reused local record identifiers before accepting document uploads. Keep account and role administration separate from matter and file grants. For each batch append commands, outcomes, failures, remaining gates and commit references. Run only local or free work unless authorised. Usage balance unknown.

Resume evidence so far — Built a Spring Boot and React firm workspace with Keycloak sign-in, recipient-bound invitations and revocation. Exercised a two-account lifecycle in Chromium. No user, latency or deployment figures inferred.
