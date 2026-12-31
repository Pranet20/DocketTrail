# Days 1–2 • durable teams and assigned matters

[All changed source and line notes](Day-2-source.md) · [Trace register](trace.csv) · [Run and API](../README.md)

## Follow one case

Start two separate browser profiles. In the first, create a firm. Invite the second as CLERK. After acceptance enter the same firm code in each window. Add a client named Example, create a matter without a CNR and load cases in the second profile. It has the shared client directory but no case. Assign the second subject from the lead's panel and reload. Now close, reopen and revoke. Direct requests should lose access on the next call. The browser cannot retract text already seen.

A Spring transaction proxy surrounds each mapped operation on FirmController and Matters. MVC supplies the security principal. A workspace header selects a candidate firm. The actor comes from the session. PgFirms.find locks the firm with FOR UPDATE. Membership changes take the same lock before they can change the decision. The eligible check rejects missing grants, archived workspaces and administrative-only roles. Scope.bind sets the selected UUID for this transaction on the JDBC connection. Scope requires an existing transaction. Assignment queries separately restrict individual matters. A thrown unchecked exception rolls back the write and its audit event. Commit releases the lock and clears local settings.

```mermaid
erDiagram
    FIRM ||--o{ MEMBERSHIP : grants
    FIRM ||--o{ CLIENT : records
    CLIENT ||--o{ MATTER : identifies
    MATTER ||--|{ ASSIGNMENT : scopes
    FIRM ||--o{ AUDIT_EVENT : records
```

The owner lives in firm.owner. An assignment subject may be that owner or an active member. Application policy checks this union. No subject FK exists to Keycloak. Retain the same realm and subject identifiers. Existing in-memory records have no durable source to import. Flyway creates a new database history. Use a fresh database for tests. Some integration tests intentionally commit synthetic rows.

## Decisions and trade-offs

* **Explicit SQL.** Spring JDBC uses prepared parameters and transaction-aware pooling. The Session 3 architecture already has a repository port. JDBC makes lock clauses, composite keys and insert-select visible. Hibernate could reduce mapping code but would still need explicit tenant context and careful query review. JPA was not added. No storage or identity service was replaced.
* **Isolation.** The runtime login must not own tables or have superuser or BYPASSRLS. Client, matter, assignment and audit tables use forced row policies. The policy restricts both reads and writes by transaction setting. Missing or empty settings match no tenant. Firm and membership are lookup tables restricted by application SQL and policy, without row security. The setting is application-controlled. This boundary does not protect against a compromised database login or arbitrary SQL. Use a separate least-privilege migration job outside the application before production.
* **Concurrency.** A unique owner/request pair arbitrates retries. A competing insert waits for the winner or rollback. With the default read-committed isolation a second statement can read the winner. Only matching code and original cleaned name replay. The UI remembers its key only while mounted. A duplicate without a key conflicts. The firm row lock serialises even unrelated matters within one firm. This trades throughput for simple revocation ordering. Future work should separate read locks and narrow write locks after measuring contention. Updates also compare versions because a browser can remain open across transactions.
* **History.** Name snapshots deliberately duplicate a value so an old matter survives a directory rename. A separate assignment table models many readers. The lead controls state changes and further grants. Revocation removes assignments, cancels that user's pending invitations and detaches leads in one transaction while retaining authorship. An owner sees orphan IDs and versions and can appoint a successor. Transfer retains the old lead as a reader. Rejoining alone does not restore prior assignments. Audit rows capture action, actor, object and time. They lack correlation IDs, complete target details and an audited read API.
* **Cost.** Indexed key lookups are typically logarithmic. A page returns at most 50 records and reads one extra to detect continuation. The actual join cost depends on planner and distribution. Client listing still sorts the full firm directory and uses linear response memory. Team removal scans grants and updates all affected assignments and leads. No execution-plan or throughput numbers are claimed. Compare EXPLAIN (ANALYZE, BUFFERS) for sparse and large tenants before tuning. Apply a setting inside BEGIN and end with ROLLBACK in a disposable database.
* **Boundaries.** Parties are an intake JSON snapshot. The API checks name and size limits, not legal validity. The UI uses a single demonstration profile. The lifecycle is OPEN ↔ CLOSED, independent of court status. Unknown firm codes return a missing-resource response. Stale status updates return 409. After ambiguous writes refresh before retrying. Only onboarding has request keys. Owner recovery and directory rename are API-only. No permission to use real court or client records.

## Evidence

Linux, Java 21, Spring Boot 3.5.9, PostgreSQL 16.4, Flyway 11.7.2, Keycloak 26.4.7, Chromium 131. Run the README steps using separate development and test databases. In the API folder run ./mvnw test and repeat with SPRING_DATASOURCE_HIKARI_MAXIMUM_POOL_SIZE=1. In apps/web run npm ci and npm run build. With all three processes and PostgreSQL available run python tests/membership.py from the root after installing Playwright and Chromium.

The local runner used the previous lesson's direct Java compiler and JUnit Console method with the added JDBC, transaction, Hikari, PostgreSQL, Flyway, TOML and Gson jars. Copy the whole resource tree recursively. The final run passed 11/11. The earlier single-connection run passed the ten tests then present. Concurrent replay was added afterward and passed in the normal pool. A separate Flyway run migrated a fresh database to V1, inserted a firm and active clerk, upgraded to V2 and confirmed one joined membership. PostgreSQL rejected a wrong-tenant client insert and the earlier transaction write rolled back. Tests cover assignment, namesakes, snapshot, status conflicts, offboarding and reassignment. The original 32-way insert test is a memory adapter test. The new two-worker test uses real database transactions.

TypeScript/Vite built with installed dependencies. Ruff and Git whitespace checks passed. Real local Keycloak registration, invitation, case creation, denied list, assignment, close/reopen, code switch, revocation and logout passed in Chromium. A separate restart run stopped Spring after assignment, kept Keycloak and PostgreSQL running, restarted Spring and reauthenticated both browser profiles. Both saw the case before continuing. Reproduce by repeating that sequence manually. This does not exercise machine restart, backup recovery or identity-provider recovery. The browser run used an ephemeral realm. Local setup now recommends dev-file for stable accounts. The Windows commands remain untested.

Remaining gates include practitioner interviews, module-boundary checks, isolated schema upgrade automation, per-matter unassignment, broader negative tests, upload quarantine, document storage, search, assembly, legal review, performance, backup, security review and production deployment. Keep these separate from the verified case work.

## Debug and practise

1. Why does another clerk get an empty page? Follow the join between assignment and matter using both firm and matter identifiers. Grant access, then repeat in that profile.
2. Why is a tenant-qualified client FK important? A globally valid client ID may refer to a different firm. Exercise the existing negative intake test and inspect the empty result.
3. Why keep a version alongside a lock? The lock ends after a request. The version catches stale intent across requests. Save changes in two tabs and compare outcomes.
4. As a lab, extend the two-worker test with mismatched payloads. Expect one creation and one conflict. Add a test for isolated re-assignment after revoking a lead who belongs to two firms.
5. Engineering comparisons — Oracle transaction consistency corresponds to PgFirms.replace and MatterTest.concurrentReplay. Salesforce-style object permissions correspond to Matters.detail and boundariesAndSuccession. AWS operational reproducibility maps to checks.yml. See [reference links](Session-3.md). No endorsement is implied.

[PostgreSQL row security](https://www.postgresql.org/docs/16/ddl-rowsecurity.html) · [Session settings](https://www.postgresql.org/docs/16/functions-admin.html)

[GitHub Actions run 53005412715](https://github.com/Pranet20/DocketTrail/actions/runs/53005412715) passed the PostgreSQL Maven and frontend checks on implementation commit 4995bd9. Browser, restart and staged upgrade checks were local.
