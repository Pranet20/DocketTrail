# Phase 1 • Coding Session 3

[Source with line notes](Source.md) · [Execution plan](README.md) · [Run on Windows](../README.md)

## The problem

Session 2 treated every caller as demo-owner. Opening two browser profiles exposed the same directory. We need an authenticated subject and a fresh decision for every firm. Someone might own one firm, be a clerk elsewhere and have no access to a third. A global role on the account would mix those contexts.

```mermaid
sequenceDiagram
 participant R as React
 participant S as Spring Security
 participant K as Keycloak
 participant F as FirmController
 participant T as Team
 R->>S: GET /v1/me
 S-->>R: 401 before login
 R->>S: Start OAuth login
 S->>K: Redirect for authentication
 K-->>S: Browser returns code
 S->>K: Exchange code using PKCE
 S-->>R: Session and redirect
 R->>S: GET /v1/me then write with CSRF header
 S->>F: Authenticated principal and JSON
 F->>T: Check current grant
 alt Authorised
 T-->>F: Updated grant
 F-->>R: JSON
 else No permission
 F-->>R: 404
 end
```

## Decisions

The servlet filter chain runs before MVC. Boot sees the registration properties and creates a client repository under the keycloak profile. Spring builds the chain from a bean method. The browser visits Keycloak to register or authenticate. The application receives an authorisation code, uses a verifier for PKCE and creates a server session. A cookie accompanies same-origin requests. Token validation and protocol handling stay in Spring. There is no password database in this application. A single issuer makes subject sufficient for this exercise. Store the issuer and subject together before adding another realm. Self-registration does not verify legal credentials.

The controller is a singleton. Its synchronized methods take one reentrant monitor around the read, policy check and update. Nested get calls can take that same lock. This keeps HTTP operations serial in one process. Direct calls into Team have no independent lock. Avoid adding a second writer. ConcurrentHashMap alone cannot make a check across two entries atomic. Replace the controller lock with transactional service checks, a unique firm/subject constraint, locked invitation and inviter rows, conditional version updates and an audit event in the same PostgreSQL transaction before adding replicas.

Owner comes from the existing firm record. A second owner row could drift. A pending Grant is immutable and has a deadline. Acceptance replaces the record after verifying caller, identifier, deadline, firm state and current inviter authority. An active grant has no deadline. Removing a grant cancels pending invitations issued by that user. Existing active downstream members stay active. Every invitation requires an existing recipient subject in practice, but the app accepts syntactically valid unknown IDs until expiry. No emails are sent. Roles confer no document permissions here.

|Action|Owner|Admin|Advocate or clerk|Outsider|
|---|---|---|---|---|
|Read active firm|Yes|Yes|Yes|No|
|Rename, archive or restore|Yes|No|No|No|
|List non-owner grants|Yes|Yes|No|No|
|Manage admins|Yes|No|No|No|
|Manage advocates and clerks|Yes|Yes|No|No|
|Accept pending grant|Only matching recipient with valid invitation||||

An archived firm is visible only to its owner. No grant changes until restore. Previously active members regain visibility on restore. Review that policy before real use. Team controls are visible even when a user lacks permission. Server-side checks decide. Previously rendered text can remain on screen until refresh. Global workspace-code conflicts can reveal that a code is reserved.

For F firms and M grants in a firm, listing sorts before filtering in O(F log F) time and O(F) extra memory. Role lookup, invitation and acceptance average O(1). Team listing and revocation cost O(M) time and snapshot space. State costs O(F + total grants). No SQL runs. Index the future reverse lookup on subject and firm. For queued work, repeat the policy decision at execution and record the actor. Never use stale role caches for dispatch.

## Verification and troubleshooting

Run the README setup. For Linux, place infra/docket-realm.json under the distribution's data/import and run bin/kc.sh start-dev --db=dev-mem --http-host=127.0.0.1 --http-port=8180 --import-realm. Run ./mvnw test and ./mvnw spring-boot:run -Dspring-boot.run.profiles=keycloak from services/filing-core. In apps/web run npm ci, npm run build and npm run dev. From repository root, use a disposable environment.

```sh
python -m pip install playwright
python -m playwright install chromium
python tests/membership.py
```

Observed locally on Linux, Java 21, Spring Boot 3.5.9, Spring Security 6.5.7, Keycloak 26.4.7, Vite 7.3.2 and Chromium 131. Seven JUnit passes including the status check, invalid-name and 32-way insertion tests, anonymous denial, firm lifecycle, invitation lifecycle and exact expiry. The clock is an InstantSource so the existing interface-only mock maker works. MockMvc exercises filters without a socket. Playwright separately exercised two real registrations on a disposable realm at width 390, creation, invitation, acceptance, absence of edit for the clerk, CSRF 403, revoke, direct 404, refresh and application logout 401. That is one browser path and a width check, not an accessibility audit. Tests create synthetic users.

The Maven wrapper download failed and standalone Maven encountered a proxy trust failure. The observed Java checks used Maven Central jars downloaded by curl and the following commands from services/filing-core with jars under /tmp/lib. A normal Maven build, Windows execution and dependency scan remain unverified. The actual frontend command was npm run build with existing dependencies. The browser used CHROMIUM_PATH=/tmp/chromium python tests/membership.py. Python passed ruff check tests after formatting. Git diff whitespace check passed. No project Java or JS linter configured.

```sh
mkdir -p /tmp/c3
java -m jdk.compiler/com.sun.tools.javac.Main -parameters -cp $(echo /tmp/lib/*.jar | tr ' ' ':') -d /tmp/c3 $(find src/main -name '*.java')
cp src/main/resources/* /tmp/c3/
cp -r src/test/resources/* /tmp/c3/
java -m jdk.compiler/com.sun.tools.javac.Main -parameters -cp /tmp/c3:$(echo /tmp/lib/*.jar | tr ' ' ':') -d /tmp/c3 $(find src/test -name '*.java')
java -cp '/tmp/c3:/tmp/lib/*' org.junit.platform.console.ConsoleLauncher execute --scan-classpath=/tmp/c3
java -cp '/tmp/c3:/tmp/lib/*' in.demo.filing.FilingApplication --spring.profiles.active=keycloak
```

For an invalid redirect inspect the registered callback host, port and path. An initial test generated port 8080, so the local callback is now explicit at 5173. Use 127.0.0.1 consistently. A 401 suggests a missing session. A 403 on writes warrants checking the CSRF header after logging in again. A 404 may be a missing firm or scope denial. A 409 requires rereading the current state before retrying. Never log tokens or cookies. Local HTTP, the development realm, manual IDs and volatile grants are unsuitable for production. Add TLS, authenticated logout across providers, recovery and account controls, request limits, redacted audit records, negative integration tests and durable tenant boundaries.

## Interview and lab

1. Why does a valid invitation ID fail for another user? The server looks up the signed-in subject first and then compares the ID. Exercise this in a third profile.
2. What happens at exactly 24 hours? The check is strictly before expiry. Change the clock test by one second and predict the outcome.
3. Why check issuer authority again? An administrator can lose access between issuance and redemption. Revoke the inviter and retry.
4. Why avoid Kafka here? The decision and response need a current result. A transactional outbox becomes useful for notifications after commit. Test an unavailable consumer without losing the grant.
5. How would you test two simultaneous accepts? Start two authenticated requests behind a barrier. Assert one activation, one conflict and one event. This remains an exercise.

## Public engineering references and evidence

These are learning comparisons. No company endorsement or internal practice is implied. Java paths below start at services/filing-core/src/main/java/in/demo/filing/organisation. FirmTest.java is at the matching src/test/java path.

|Reference|Application|Evidence or gap|
|---|---|---|
|[AWS](https://docs.aws.amazon.com/wellarchitected/latest/framework/welcome.html)|Operational ownership and repeatable checks in tests/membership.py|Browser pass. No cloud deployment|
|[Google](https://sre.google/sre-book/service-level-objectives/)|Define authenticated read success and latency separately from process status in ../StatusController.java|StatusTest only. No measured SLO|
|[Microsoft](https://learn.microsoft.com/en-us/azure/architecture/guide/multitenant/considerations/identity)|Access.java establishes identity and FirmController.java scopes reads|FirmTest and two-profile test|
|[Oracle](https://docs.oracle.com/en/database/oracle/oracle-database/19/cncpt/data-concurrency-and-consistency.html)|MemoryFirmRepository.java conditional replace illustrates lost-update prevention|Stale write rejected. No SQL transaction tested|
|[Salesforce](https://developer.salesforce.com/docs/platform/lwc/guide/apex-security.html)|Team.java checks role and object together|TeamTest denies peer admin grant|
|[IBM](https://www.ibm.com/think/topics/ai-governance)|Review model suggestions and record lineage|learning/trace.csv P37–40 open. No model evidence|
|[MassMutual](https://www.massmutual.com/legal/privacy)|Limit disclosure in FirmController.java|Directory and revoked read checks. Financial reconciliation P25 pending|

[Spring CSRF](https://docs.spring.io/spring-security/reference/servlet/exploits/csrf.html) · [Keycloak realm import](https://www.keycloak.org/server/importExport)
