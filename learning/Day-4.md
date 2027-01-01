# Day 3 follow-up and Day 4 • who has the packet?

[All twelve source and test files with line notes](Day-4-source.md) · [Setup](../README.md) · [Day 3 background](Day-3.md) · [Acceptance register](trace.csv)

Use fictional data in the local Keycloak realm. This is a rehearsal with no legal effect. The in-app inbox is the delivery channel. No mail, court API, courier booking, agent verification, GPS, payment or legal certification occurs. Reports and proof references are manual claims. They need independent verification outside the application.

## Run the exercise

1. Start PostgreSQL, Keycloak, Spring and Vite as described in the README. Use a separate development database. Flyway applies V4. A working ClamAV installation is required for normal uploads. Register separate owner, advocate, recipient, runner and process-agent accounts. Copy the displayed subject IDs exactly. Only the advocate needs a team invitation for this exercise.
2. As owner, create a client and matter and assign the advocate. For a new matter leave parent blank. To practise a child application, enter a simulation registration from a case assigned to you in the same firm, client and profile. The child gets its own documents. No fees are copied.
3. Open Documents and filing and load documents. Inspect Exercise rules and manual timeline. The district exercise starts with petition and annexure. The writ adds affidavit. An owner can propose a profile-wide Vakalatnama requirement. An assigned advocate can publish or reject it. Publication blocks while a packet is queued and supersedes all unsent reviews and approvals for that profile. Reassemble and review again. Sources are exercise inputs, unverified by practitioners. Only immediate changes are supported. A hearing or order entry records a date and reference without changing registration.
4. Build a searchable indexed packet using the checklist, download the review copy and approve as advocate. For a return use the separate registry rehearsal described in Day 3. Check returned packets from the firm panel. One redacted reminder appears per unresolved revision. An active successor removes it. Old returns with unknown dates sort first. Expand Replaces to compare index entries and page ranges.
5. As owner or admin, enter Firm code and expand Delivery inbox, reminders and vendors → Vendor administration. Register a PHYSICAL runner or PROCESS agent using their account ID. Adding a vendor never grants team membership. Disabling a vendor blocks further work of that kind. This version has no reactivation flow.
6. As advocate, open Dispatch approved packets. Verify identity and permission to share every page. Pick the packet, channel, target subject and minimal directions. For a physical job enter distinct package IDs such as BOX1,BOX2. Assign once per target. Tell the recipient the firm code separately.
7. Each recipient signs in, enters the firm code, refreshes their inbox and downloads their assigned simulation PDF. A recipient gets the full approved PDF, including its contents, but no general case or client access. Access ends after 48 hours or earlier on completion, revocation, supersession or loss of eligibility. Downloaded files cannot be recalled. Refresh to see updates. There are no push notifications.
8. Enter the evidence reference or failure reason and select an operation. As advocate use Track assignments to inspect history. The follow-up count flags bounces, failed visits and reports awaiting assessment. Review all expired and disabled jobs manually.

| Channel | Assigned actor | Assigned advocate |
| --- | --- | --- |
| Electronic | ACK records an acknowledgement. BOUNCE reports failure. | RETRY reopens an eligible bounce within the original expiry. REVOKE ends pending or failed work. |
| Process | FAIL records an unsuccessful visit. REPORT records a claimed outcome. | RETRY keeps earlier attempts. REVIEWED records a human assessment of a report. Record the actual decision in the reference. |
| Physical | PICKUP requires every ID. HANDOFF or RETURN requires the same set. Include the receiving custodian and receipt reference in the proof. | RECOVER records independently recovered custody, including after disablement. CLOSE requires the complete set after handoff, return or recovery. |

For partial or lost inventory, leave the job open for investigation. No automatic completion is available. Revoke expired pending or failed jobs before issuing replacements. Only terminal jobs permit matter closure. A different assigned advocate can supervise if the issuer leaves. An assignee cannot supervise their own delivery.

## Why this structure

Spring maps JSON into Java records and obtains the actor from the authenticated session. Each request carries X-Firm. The application locks that firm's row and binds the tenant on the same transaction connection. PostgreSQL policies restrict rows and composite keys prevent cross-firm links. The server independently checks assignment and role. The firm lock serializes unrelated work inside one firm, a throughput cost worth measuring before adopting finer locks.

A new UUID identifies a request. Reusing it with the same fields returns the job. Changed fields conflict. The UI retains the key only while mounted and until the server confirms creation. After an uncertain response, inspect tracking before resubmitting. Each transition supplies the last revision. The latest immutable event is authoritative. Two competing updates cannot both append revision one. The audit and event commit together. Querying these rows on refresh avoids running a broker for this small workflow. Growth would require pagination, load measurements and a transactional notification outbox for external delivery.

The PDF check hashes the UTF-8 manifest concatenated with the hexadecimal PDF digest. This binds order, source versions and case version to the bytes. A raw PDF digest alone cannot reproduce this identifier. Integrity checking cannot establish author identity or legal validity.

## API practice

Use the existing authenticated browser session. GET requests require the workspace header. For POST include JSON and the session CSRF header. Paths below start at /v1/dispatch.

| Method and path | Input or result |
| --- | --- |
| GET /vendors | Manager roster including disabled entries |
| POST /vendors/add or /vendors/disable | subject, kind and label for creation |
| POST /matter/{matter} | id and packet UUIDs, kind, recipient, instructions and inventory |
| GET /matter/{matter} | Current jobs and ordered history |
| GET /inbox or /reminders | Active assignments or unresolved assigned returns |
| GET /{id}/copy | Attachment with no-store caching |
| POST /{id}/events | revision, action, proof and inventory |

For filing additions use /v1/matters/{matter}/filing with POST /rules (profile, source, extra), /rules/{id}/publish or /reject and /notes (kind, ISO date, reference). GET the filing desk to refresh. Invalid fields normally return 400. Inaccessible records return 404. Stale transitions and incomplete custody return 409. A stale approval tag returns 412.

## Verification and limits

Run the README test setup against a disposable PostgreSQL database, then run the web build. FilingTest exercises a test-only clean scanner fixture by default. Its corrupt-input test separately checks quarantine. The test fixture is not proof of malware detection. For the browser script use Python Playwright and Chromium with local services running. TEST_FILING=1 additionally requires reportlab and working test uploads.

Local Java 21 and PostgreSQL 16.4 ran 19 tests with zero failures or skips via the JUnit console. TypeScript and Vite built. A 390 px Chromium test exercised Keycloak registration, vendor controls, assignments, workspace switching, revocation and logout. See the pull request for the CI results.

Remaining work includes multiple structured defects with independent owners, true page-level comparison, scheduled rule ranges, automated outbox delivery, proof-file storage and verification, split custody, verified vendor onboarding and full browser coverage of failure paths. The ten-day target covers a demonstration. Production and practitioner acceptance remain open.

The additional browser run exercised upload, assembly, advocate approval, assignment, byte-for-byte download equality, acknowledgement and history refresh. A temporary test launcher loaded FilingTest.Fixtures into the local Spring process for that run only. The deployed application never bypasses the scanner.
