# DocketTrail

A local simulation for Indian law firms to practise preparing and correcting court filings. The first workflow under development is a Telangana civil writ. The long-term goal is to trace a returned packet back to its reviewed documents, assigned corrections and replacement receipt.

**Day 8 · Infrastructure and recovery lab.** Run a Docker gateway and Spring application, compare direct processing with a Kafka relay, observe redacted signals, and rehearse Kubernetes scaling and a guarded AWS plan. No live cloud provisioning.

[Run the lab, interpret results and review gaps](learning/Day-8.md) · [Complete changed sources and line guide](learning/Day-8-source.md)

**Day 7 · Client portal and notifications.** Share a single cleared PDF, receive a reply, review or revoke access and recover failed in-app notifications. Includes English and Telugu client controls, guided intake, department summaries, IST rule windows and an inference pause switch.

[Three-account walkthrough, tests and remaining gaps](learning/Day-7.md) · [Full code and line guide](learning/Day-7-source.md)

**Day 6 · Local English document intelligence.** Analyze synthetic PDFs, inspect page evidence, compare filing revisions, confirm a party correction and search by concept. Includes role-separated support, accounting and component top-ups.

[Setup and measured results](learning/Day-6.md) · [Complete listings and line notes](learning/Day-6-source.md) · [Earlier work and outstanding validation](learning/Day-6-audit.md)

**Day 5 · Exercise finance.** Approve a packet, inspect its itemised invoice, practise a payment or waiver, review a partial refund and compare the signed statement with the journal. Day 4 also gains split handoffs, proof PDFs and restricted tickets. Defaults remain zero. No live money or court connection.

[Run the two-account exercise](learning/Day-5.md) · [Complete changed code and line guide](learning/Day-5-source.md)

**Day 4 · In-app dispatch simulation.** Deliver a fixed revision, track acknowledgements, register runners, reconcile inventory and independently review process attempts. Use fictional accounts. No real courier, email or court service is performed.

[Walkthrough and limitations](learning/Day-4.md) · [Complete code and line notes](learning/Day-4-source.md)

**Days 2–3.** Prepare an indexed PDF for a fictional Telangana High Court civil writ, record advocate review and practise a return or registration with a separate simulator account. No live court submission, signature, fee determination or payment. Use synthetic data only.

[Workflow and local setup](learning/Day-3.md) · [Complete changed code and line guide](learning/Day-3-source.md) · [Acceptance register](learning/trace.csv)

### Before trying document uploads

Install ClamAV and update its definitions. Set DOCKET_SCANNER to the absolute path of clamscan before starting Spring. Unavailability leaves document bytes quarantined. A separate development option uses a private S3-compatible bucket for finished originals. The default stores bytes in PostgreSQL. The simulator queue stays disabled unless explicitly configured. See the workflow guide for storage and reviewer setup.

## Run locally

Install PostgreSQL 16 locally. In psql as a local administrator, create separate logins and a fresh development database once. Use interactive password prompts and local-only credentials. Repeat with a separate docket_test database owned by docket_migrator for tests.

    CREATE ROLE docket_migrator LOGIN;
    CREATE ROLE docket_app LOGIN;
    \password docket_migrator
    \password docket_app
    CREATE DATABASE docket OWNER docket_migrator;
    CREATE DATABASE docket_test OWNER docket_migrator;

Install JDK 21, Node.js 24 and a fresh Keycloak 26.4.7 distribution for this isolated exercise. From the repository root start three PowerShell terminals. In the first, replace the example Keycloak path with your own. Keep this Keycloak data directory so user subjects survive restarts.

    $kc = "C:\tools\keycloak-26.4.7"
    New-Item -ItemType Directory -Force "$kc\data\import"
    Copy-Item infra\docket-realm.json "$kc\data\import\"
    & "$kc\bin\kc.bat" start-dev --db=dev-file --http-host=127.0.0.1 --http-port=8180 --import-realm

Wait for port 8180 before starting the API in terminal two. Start the web commands in terminal three.

    Set-Location services/filing-core
    $env:DOCKET_MIGRATOR = "docket_migrator"
    $env:DOCKET_MIGRATOR_PASSWORD = (Get-Credential -UserName docket_migrator -Message "Migration login").GetNetworkCredential().Password
    $env:DOCKET_PASSWORD = (Get-Credential -UserName docket_app -Message "Runtime login").GetNetworkCredential().Password
    $env:DOCKET_URL = "jdbc:postgresql://127.0.0.1:5432/docket_test"
    .\mvnw.cmd test
    $env:DOCKET_URL = "jdbc:postgresql://127.0.0.1:5432/docket"
    .\mvnw.cmd spring-boot:run "-Dspring-boot.run.profiles=keycloak"

    Set-Location apps/web
    npm.cmd ci
    npm.cmd run build
    npm.cmd run dev

On macOS/Linux use cd, ./mvnw and npm. Visit http://127.0.0.1:5173, choose Sign in or register, register a fictional account and create hyd-demo with the name Example Chambers. Use Edit to rename, archive or restore. Click Refresh directory after a conflict. See [environment setup](docs/Setup.md) and [annotated lesson](docs/Session-2.html) (open the HTML locally).

Use separate browser profiles for owner and recipient. Copy the recipient ID into the owner’s Team access form. Send the firm code and invitation ID manually to the recipient. Accept in the second profile, then refresh the owner’s team view. Revoke and refresh the recipient directory. End app session clears the Spring session only. Close the isolated browser profile to clear Keycloak SSO. Restarting the API preserves PostgreSQL data. Keep the same identity realm. Never expose this HTTP demo publicly. Without the keycloak profile protected routes stay closed.

See [ten-day tracker](learning/README.md), [Session 3 lesson](learning/Session-3.md) and [annotated source](learning/Source.md). Earlier lessons describe their original unauthenticated snapshots.

## Cases

Enter an active firm code under Team access. Load cases, add a fictional client, choose the correct ID, enter a title and party and create the case. Assign an active clerk or advocate by subject. Only assigned users can read the case. The lead can close, reopen or transfer it. An owner can recover an orphan via the API. Switching codes discards the case panel.

[Day 2 lesson and verification](learning/Day-2.md) · [Complete source and line guide](learning/Day-2-source.md)

## API

All client and matter requests need X-Firm with the workspace code and the existing session. Send X-CSRF-TOKEN on writes.

| Request | Body or response |
| --- | --- |
| GET /v1/clients | Firm directory for eligible staff |
| POST /v1/clients | {"name":"Example"} |
| PUT /v1/clients/{id} | {"name":"Updated","version":1} |
| POST /v1/matters | {"clientId":"UUID","title":"Demo","profileId":"telangana-writ-demo","filingType":"NEW","parties":[{"name":"Example"}]} |
| GET /v1/matters | Assigned items and optional nextCursor. Pass cursor on next read |
| GET /v1/matters/{id} | Detail including snapshot and parties encoded as a JSON string |
| PUT /v1/matters/{id} | {"status":"CLOSED","version":1} or OPEN with latest version |
| POST /v1/matters/{id}/assignments | {"user":"subject","lead":false} or true for transfer |
| GET /v1/matters/unassigned | Owner-only IDs for lead recovery |

SUBSEQUENT intake requires parentRef. Profile IDs are stored as supplied. Court rules are not validated here. A transfer retains the old lead as an assigned reader until offboarding.


| Request | Result |
| --- | --- |
| GET /v1/me | Signed-in subject and CSRF token for X-CSRF-TOKEN on writes |
| POST /logout | 204 ends application session |
| GET /v1/organisations/{code}/members | Owner or admin lists non-owner grants |
| POST /v1/organisations/{code}/members | Invite with {"user":"recipient-subject","role":"CLERK"} |
| POST /v1/organisations/{code}/members/{id}/accept | Recipient accepts once within 24 hours |
| DELETE /v1/organisations/{code}/members/{id} | Revoke grant and cancel outstanding invitations from that member |
| GET /v1/system/status | Session 1 simulation check |
| POST /v1/organisations | 201 with Location and version 1 |
| GET /v1/organisations | 200 ordered by workspace code |
| GET /v1/organisations/hyd-demo | 200 or 404 |
| PUT /v1/organisations/hyd-demo | 200 with incremented version, 409 on stale update |

Create with `{"code":"hyd-demo","name":"Example Chambers"}`. Edit with `{"name":"Example Chambers","archived":true,"version":1}`. Send false with the next version to restore. Invalid input returns 400. Send an optional UUID Idempotency-Key header to repeat a create with the same owner, workspace code and cleaned name. A valid replay returns the current firm. A conflicting payload or unkeyed duplicate returns 409.

## Nine development phases after discovery

1. Foundation and first Spring/React workflow (current)
2. Backend modules, API contracts and business policies
3. PostgreSQL, migrations, constraints and transactions
4. Authentication and tenant isolation
5. Team workspaces, accessible frontend and permissions
6. Filing, documents, approvals, fees and Registry Simulator
7. Reliable events, reconciliation and measured service extraction
8. OCR, document intelligence and evaluation
9. Cloud, deployment, observability and recovery

The starter client and API let us run the first workflow early. Modules in later phases are planned. Test names and expected outcomes appear in the lesson.
