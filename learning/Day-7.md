# Day 7 • Client review and asynchronous work

[All 14 source files and line notes](Day-7-source.md) · [Acceptance register](trace.csv) · [Day 6 setup](Day-6.md) · [Previous gap review](Day-6-audit.md)

The goal is to let an authenticated person outside a law firm comment on one PDF without joining the case team. The client can keep a downloaded copy. Withdrawal prevents a new download. It cannot erase existing copies or stop a response already in flight. Use synthetic data and a disposable local realm only.

## Reproduce on Windows

1. Follow the [README](../README.md) for the local database and restricted runtime role, Keycloak, scanner and web server. Keep the [Day 5](Day-5.md) demo amounts and [Day 6](Day-6.md) Python worker settings. Restart Spring to apply V9 and V10 with Flyway. Use a fresh test database or back up before changing a development database. Existing rule dates default to unbounded.
2. Use separate browser profiles for owner, assigned advocate and client. Create a firm as owner, invite the advocate, accept, create a matter and assign it. The client signs in and enters the firm code without joining. No application-level identity verification provider is connected. The advocate must independently check the intended account ID. A mistyped valid ID can disclose a document to the wrong person.
3. Open Client portal. Enter a short fictional request. Check UNVERIFIED. Have a different owner or admin open Administrator → intake and notification jobs and verify or decline. The decision grants no powers. The firm code is a routing value. Any authenticated user who knows it can submit intake. Add invitation controls, quotas and abuse monitoring before wider access.
4. Upload a cleared test PDF under Documents and filing. In Share a revision and review replies choose that revision, its recipient, purpose and 1–168 hours. Save once. A client receives a generic SHARED event. At 75% of the lifetime an outstanding response can generate REMINDER. The worker waits five seconds between polls and an open panel refreshes six seconds after each fetch. These are intervals, not delivery guarantees.
5. Upload a newer version. Check the client's earlier file remains unchanged. Switch to Telugu, inspect the original purpose and download. Send CONFIRM or CORRECT with a note. Staff mark a reply reviewed or revoke the grant. This never changes a packet or constitutes a signature. To correct the underlying record use the existing revision workflow.
6. As lead open Department visibility. Choose an accepted member, department and grant. The recipient gets only that title and status through the portfolio. Remove the same pair to withdraw. Existing case assignments are independent. The department is a label for explicit per-person grants. There is no automatic group membership.
7. To investigate a returned packet, tab to its finding. Inspect index shows the manifest for page one. Other findings map the packet page to the recorded revision and source page. For example, a source covering pages 4–7 maps packet page 6 to source page 3. Clear a restrictive document filter if the source is absent.

## Runtime and failure model

A Spring transaction starts before controller work. The firm row lock orders case changes and grants in this exercise. Scope binds the tenant only for that transaction. PostgreSQL row policies separate firms. Each query must also check the recipient or staff assignment inside the firm. An ID identifies a record. It does not authorize the caller.

The request writes business state and durable work together. For example, a crash before commit leaves neither grant nor reminder. A crash after commit leaves a pending job. A scheduler claims due rows with FOR UPDATE SKIP LOCKED. A second worker can claim other rows. A savepoint around each job rolls back a partial delivery. An inbox row and the final status commit together. The job key prevents duplicate inbox rows. A failed transaction releases locks. Repeated failures within a job retry after 10 and 20 seconds, then enter DEAD. Inspect the cause before administrator replay. Replay retains the job identity. An unavailable database can prevent failure accounting itself. Monitor process logs as well as queue counts.

A database trigger covers case closure, issuer assignment removal, packet return, dispatch creation and payment order transitions in their existing transactions. Generic in-app event codes carry no document or message payload. Already delivered history may remain after withdrawal. No email, SMS, push provider, court or bank receives a request. External delivery would require provider idempotency, consent, status callbacks and a distinct recovery policy.

## API reference

Use the authenticated session and X-Firm header under /v1/portal. POST requires the existing CSRF token and returns 204 on success. GET returns JSON except the PDF route. Typical rejections are 400 for invalid input, 404 for hidden resources and 409 for conflicting transitions. JSON identifiers below represent UUIDs except account subjects.

| Method and suffix | Caller and inputs | Result |
| --- | --- | --- |
| GET /inbox | Signed-in user | Personal shares, notices, intake states and portfolio |
| POST /read/{id} | Notice recipient | Preserve first read time |
| GET /matter/{matter} | Assigned advocate | History and replies |
| POST /matter/{matter}/shares | Assigned advocate with id, document, recipient, purpose, hours | Issue exact revision or replay identical request |
| GET /{id}/pdf | Active recipient | Digest-checked attachment with no-store |
| POST /{id}/reply | Recipient with decision and optional comment, mandatory for CORRECT | Final response |
| POST /matter/{matter}/{id}/review or /revoke | Assigned advocate other than recipient | Review or withdraw |
| POST /intake | Signed-in user with id, category NEW or FOLLOWUP and summary | Pending review |
| POST /intake/{id}/verify or /decline | Independent owner or admin | Decision and notice |
| POST /matter/{matter}/portfolio/grant or /remove | Lead with department and subject | Change summary visibility |
| GET /operations | Owner or admin | Queue counts, dead jobs, pending requests and model aggregates |
| POST /replay/{id} | Owner or admin | Requeue dead job |

For debugging, inspect the browser Network panel and the server audit event for the opaque grant ID. For 404 compare login subject, firm, assignment, status, expiry and recipient. For 409 compare the original request ID and payload. A fresh form mount creates a fresh UUID. If a request timed out, inspect history before submitting again. Never log the file, full session headers or client response.

## Why PostgreSQL here

One application and one inbox need atomic writes more than broker fan-out. A due-time index makes a typical batch lookup roughly O(log N + B) with B up to 25 per tenant, excluding locked or filtered rows. A poll visits every active firm. Notifications are capped at 100 per view, while history, intake and metrics can still scan or aggregate large sets. PDF download time and heap scale linearly with file bytes. The firm lock serializes access during storage reads. A larger deployment needs measured query plans, pagination, rate limits, retention, bounded streaming and narrower locking. A separate broker becomes useful when independent consumers or sustained queue lag justify it.

Set DOCKET_NOTIFICATIONS=false and restart to pause scheduled processing while writes continue. Re-enable to drain due work. DOCKET_POLL_MS adjusts the delay. DOCKET_AI_ENABLED=false pauses new local inference on restart. Existing results remain visible. Model activity counts are operational signals, not accuracy measurements. To revert inference use a previously tested compatible worker and Java model version together and rerun both evaluation scripts before enabling. Never remove applied migrations to undo a switch.

## What was tested

From the repository root with a dedicated test database, development services and dependencies from previous guides, use the following PowerShell sequence. Run database tests separately from the browser service if sharing ports.

~~~powershell
$env:TEST_AI = "1"
Push-Location services/filing-core
.\mvnw.cmd test
Pop-Location
Push-Location apps/web
npm ci
npm run build
Pop-Location
& $env:DOCKET_PYTHON services/intelligence/evaluate.py
& $env:DOCKET_PYTHON services/intelligence/holdout.py
$env:TEST_FILING = "1"
$env:TEST_FINANCE = "1"
& $env:DOCKET_PYTHON -m pip install playwright reportlab
& $env:DOCKET_PYTHON -m playwright install chromium
& $env:DOCKET_PYTHON tests/membership.py
~~~

Local evidence on 2 January 2027 used Java 21 compilation and JUnit Console with PostgreSQL 16.4, separate from the Maven CI path. All 29 earlier tests passed before the new tests. All 34 passed after the changes with no skips. The TypeScript check and Vite production build passed. Both Python reports matched the committed results exactly. The local English retrieval exercise scored 36/40 and abstained on 20/20 unrelated prompts. These are synthetic examples.

The Chromium journey used Keycloak 26.4.7, Spring, PostgreSQL and Vite with generated PDFs and a test-only clean scanner fixture. The first run timed out locating the decision selector. Adding an explicit translated accessible label fixed the rerun. The full journey passed including three accounts, portal polling, intake, translation, CSS zoom width checks, download, correction, review, revocation, AI review, assembly, simulated payment, proof, refund, reconciliation, closure, firm switching and logout. CSS width checks at a 390-pixel viewport do not establish accessibility or translation quality. Java separately verified byte identity, tenant denial, expiry, replay, competing drains, rollback after insertion and rule dates. Real process crashes, every supported browser, disaster recovery and load were not exercised.

## Days 1–6 follow-up

| Day | Work verified or added | Still outstanding |
| --- | --- | --- |
| 1 | Login, invitation lifecycle and logout rerun | Interviews with three advocates and two clerks, identity and professional verification |
| 2 | Revision pinning, scope, close and reopen regression | Live malware scanner and private object store validation, large bundles, recovery drill and original readJob contract |
| 3 | Added optional inclusive start and exclusive end dates in IST. A gap pauses assembly, approval and rehearsal. Existing unique publication constraint prevents parallel live releases. Added keyboard source links | Publishing replaces the prior release immediately, even for a future start. No automatic schedule, practitioner rule sign-off, independent correction sign-off, complete jurisdiction resolver, legacy resolveFinding or lookupReference compatibility, or official court integration |
| 4 | Added automatic in-app events and reran dispatch, receipt and proof | Vendor onboarding evidence, provider tracking, consented external messaging and legal proof of service |
| 5 | Added order-state notices and reran payment, partial refund and statement flows | Real payment rails, official fee data, authenticated provider callbacks and accounting validation |
| 6 | Added inference pause, aggregate model activity and regression checks | Independent representative corpus, multilingual OCR benchmarks, isolated parser deployment, drift alerts and release automation |

Day 7 still needs a timed practitioner correction exercise, translation review and broader accessibility testing. The trace register keeps these open or partial. A successful local simulation does not authorize use with real cases.
