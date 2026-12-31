# DocketTrail

A local simulation for Indian law firms to practise preparing and correcting court filings. The first workflow under development is a Telangana civil writ. The long-term goal is to trace a returned packet back to its reviewed documents, assigned corrections and replacement receipt.

**Current milestone · Phase 1, Session 3.** Sign in through local Keycloak, invite a user and revoke access. Check the connection, create a fictional firm, view the directory, change a name, archive a workspace or restore it. No live court integrations or filings exist.

## Run locally

Install JDK 21, Node.js 24 and a fresh Keycloak 26.4.7 distribution for this isolated exercise. From the repository root start three PowerShell terminals. In the first, replace the example Keycloak path with your own. The development realm resets when this process stops.

    $kc = "C:\tools\keycloak-26.4.7"
    New-Item -ItemType Directory -Force "$kc\data\import"
    Copy-Item infra\docket-realm.json "$kc\data\import\"
    & "$kc\bin\kc.bat" start-dev --db=dev-mem --http-host=127.0.0.1 --http-port=8180 --import-realm

Wait for port 8180 before starting the API in terminal two. Start the web commands in terminal three.

    Set-Location services/filing-core
    .\mvnw.cmd test
    .\mvnw.cmd spring-boot:run "-Dspring-boot.run.profiles=keycloak"

    Set-Location apps/web
    npm.cmd ci
    npm.cmd run build
    npm.cmd run dev

On macOS/Linux use cd, ./mvnw and npm. Visit http://127.0.0.1:5173, choose Sign in or register, register a fictional account and create hyd-demo with the name Example Chambers. Use Edit to rename, archive or restore. Click Refresh directory after a conflict. See [environment setup](docs/Setup.md) and [annotated lesson](docs/Session-2.html) (open the HTML locally).

Use separate browser profiles for owner and recipient. Copy the recipient ID into the owner’s Team access form. Send the firm code and invitation ID manually to the recipient. Accept in the second profile, then refresh the owner’s team view. Revoke and refresh the recipient directory. End app session clears the Spring session only. Close the isolated browser profile to clear Keycloak SSO. Restart both servers together to reset. Never expose this HTTP demo publicly. Without the keycloak profile protected routes stay closed.

See [ten-day tracker](learning/README.md), [Session 3 lesson](learning/Session-3.md) and [annotated source](learning/Source.md). Earlier lessons describe their original unauthenticated snapshots.

## API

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

Create with `{"code":"hyd-demo","name":"Example Chambers"}`. Edit with `{"name":"Example Chambers","archived":true,"version":1}`. Send false with the next version to restore. Invalid input returns 400. Duplicate codes return 409, even on a repeated POST. A lost response should be checked by reading the code. Onboarding replay by request key and a separate membership table are future work.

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
