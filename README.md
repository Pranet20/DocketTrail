# DocketTrail

A local simulation for Indian law firms to practise preparing and correcting court filings. The first workflow under development is a Telangana civil writ. The long-term goal is to trace a returned packet back to its reviewed documents, assigned corrections and replacement receipt.

**Current milestone · Phase 1, Session 2.** Check the connection, create a fictional firm, view the directory, change a name, archive a workspace or restore it. No live court integrations or filings exist.

## Run locally

Install JDK 21 and Node.js 24. From the repository root start two PowerShell terminals.

    Set-Location services/filing-core
    .\mvnw.cmd test
    .\mvnw.cmd spring-boot:run

    Set-Location apps/web
    npm.cmd ci
    npm.cmd run build
    npm.cmd run dev

On macOS/Linux use cd, ./mvnw and npm. Visit http://127.0.0.1:5173 and create hyd-demo with the name Example Chambers. Use Edit to rename, archive or restore. Click Refresh directory after a conflict. See [environment setup](docs/Setup.md) and [annotated lesson](docs/Session-2.html) (open the HTML locally).

This exercise uses a single fixed demo owner. All local callers share one directory. Restarting Spring removes all entries. Use only synthetic names and keep both servers on loopback. There is no authentication, durable storage or tenant isolation yet.

## API

| Request | Result |
| --- | --- |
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
