# Days 1–2 • source companion

Every implementation, configuration and test file changed in this batch is reproduced below. Read numbered ranges against the file immediately below them. Adjacent lines forming one statement share an explanation. [Prior lines from Session 3](Source.md) · [Concepts, exercises and evidence](Day-2.md).

## [.github/workflows/checks.yml](../.github/workflows/checks.yml)

1–5 Name the check, trigger pushes and pull requests, and allow only repository reads. The workflow does not deploy.

6–15 Run one job on Ubuntu with a time limit. Start PostgreSQL 16 with a disposable database and password. Map its port and wait for pg_isready to avoid a startup race.

16–26 Check out without retained credentials. Select Temurin 21 and Node 24 to match the project.

27–37 Use the backend working directory. Provide psql and Flyway the disposable owner credentials. Give the app a separate login. Stop SQL execution on errors, create that runtime role and run Maven in batch mode.

38–40 Change to the web project. Restore the lockfile dependencies, then build only after install succeeds. The job has no Keycloak browser step.

```yml
name: PostgreSQL and web checks
on: [push, pull_request]
permissions:
  contents: read
jobs:
  verify:
    runs-on: ubuntu-latest
    timeout-minutes: 15
    services:
      postgres:
        image: postgres:16
        env:
          POSTGRES_DB: docket
          POSTGRES_PASSWORD: disposable-ci-owner
        ports: ["5432:5432"]
        options: --health-cmd "pg_isready -U postgres" --health-interval 5s --health-retries 10
    steps:
      - uses: actions/checkout@v4
        with:
          persist-credentials: false
      - uses: actions/setup-java@v4
        with:
          distribution: temurin
          java-version: '21'
      - uses: actions/setup-node@v4
        with:
          node-version: '24'
      - name: Create restricted runtime login and run Java tests
        working-directory: services/filing-core
        env:
          PGPASSWORD: disposable-ci-owner
          DOCKET_MIGRATOR: postgres
          DOCKET_MIGRATOR_PASSWORD: disposable-ci-owner
          DOCKET_PASSWORD: disposable-ci-app
        run: |
          psql -h 127.0.0.1 -U postgres -d docket -v ON_ERROR_STOP=1 -c "CREATE ROLE docket_app LOGIN PASSWORD 'disposable-ci-app'"
          ./mvnw -B test
      - name: Type check and build
        working-directory: apps/web
        run: npm ci && npm run build
```

## [apps/web/src/Cases.tsx](../apps/web/src/Cases.tsx)

1–6 Import the state hook and the shared authenticated request helper. Client and Matter describe API responses. The nullable lead permits offboarding. Props carry workspace code, CSRF value and current subject.

7–14 Independent state stores clients, assigned matters, live feedback, disabled state and cursor. The local helper prefixes /v1 and attaches X-Firm to all methods.

16–23 sync can read or mutate. Disable controls and clear previous data before awaiting requests. A path requests a mutation first.

24–29 Read the directory and the selected case page. Encode the cursor for a query string. Update state only after both responses. Missing nextCursor hides pagination.

30–34 Normalise errors to text and always release the busy state.

36–46 Display the selected code. Disable the fieldset during work. Load cases explicitly. Prevent native form submission and send the required bounded client name.

47–58 Render intake only with a client. Read form values synchronously. Send selected ID, title, demo profile, filing type and one named party. Show both name and identifier to distinguish namesakes.

59–65 Stable IDs key articles. Display snapshot, state and version. Only show lead actions to the matching user. Toggle status with the version through PUT.

66–76 Prevent navigation, extract the subject and checkbox and POST assignment intent. End the lead-only fragment and case iteration.

77–81 Only show the next-page action if the API supplied a cursor. Omit the mutation path to perform a read. Announce results in a live status region.

```tsx
import { useState } from "react";
import { request } from "./Firms";

type Client = { id: string; name: string; version: number };
type Matter = { id: string; title: string; client_name: string; status: string; version: number; lead: string | null };

export function Cases({ code, csrf, id }: { code: string; csrf: string; id: string }) {
  const [clients, setClients] = useState<Client[]>([]);
  const [cases, setCases] = useState<Matter[]>([]);
  const [message, setMessage] = useState("");
  const [busy, setBusy] = useState(false);
  const [next, setNext] = useState("");
  const api = (path: string, method = "GET", data?: object) =>
    request("/v1/" + path, method, data, csrf, { "X-Firm": code });

  async function sync(path?: string, data?: object, method = "POST", cursor = "") {
    setBusy(true);
    setClients([]);
    setCases([]);
    setNext("");
    try {
      if (path) await api(path, method, data);
      const directory = await api("clients");
      const page = await api("matters" + (cursor ? "?cursor=" + encodeURIComponent(cursor) : ""));
      setClients(directory);
      setCases(page.items);
      setNext(page.nextCursor ?? "");
      setMessage("Case list refreshed.");
    } catch (error) {
      setMessage(error instanceof Error ? error.message : "Reload this firm.");
    } finally {
      setBusy(false);
    }
  }

  return <section>
    <h2>Cases · {code}</h2>
    <fieldset disabled={busy}>
      <button onClick={() => void sync()}>Load cases</button>
      <form onSubmit={e => {
        e.preventDefault();
        void sync("clients", { name: new FormData(e.currentTarget).get("name") });
      }}>
        <label>Client name<input name="name" required maxLength={120} /></label>
        <button>Add client</button>
      </form>
      {clients.length > 0 && <form onSubmit={e => {
        e.preventDefault();
        const data = new FormData(e.currentTarget);
        void sync("matters", { clientId: data.get("client"), title: data.get("title"),
          profileId: "telangana-writ-demo", filingType: "NEW", parties: [{ name: data.get("party") }] });
      }}>
        <label>Client <select name="client">{clients.map(c =>
          <option key={c.id} value={c.id}>{c.name} · {c.id}</option>)}</select></label>
        <label>Case title<input required name="title" maxLength={160} /></label>
        <label>Party name<input required name="party" maxLength={120} /></label>
        <button>Create case</button>
      </form>}
      {cases.map(m => <article key={m.id}>
        <h3>{m.title}</h3>
        <p>{m.client_name} · {m.status} · v{m.version}</p>
        {m.lead === id && <>
          <button onClick={() => void sync("matters/" + m.id, {
            status: m.status === "OPEN" ? "CLOSED" : "OPEN", version: m.version
          }, "PUT")}>{m.status === "OPEN" ? "Close case" : "Reopen case"}</button>
          <form onSubmit={e => {
            e.preventDefault();
            const fields = new FormData(e.currentTarget);
            void sync("matters/" + m.id + "/assignments", { user: fields.get("user"), lead: fields.has("lead") });
          }}>
            <label>Member ID<input required name="user" /></label>
            <label><input type="checkbox" name="lead" /> Transfer lead</label>
            <button>Assign member</button>
          </form>
        </>}
      </article>)}
      {next && <button onClick={() => void sync(undefined, undefined, "GET", next)}>Next cases</button>}
    </fieldset>
    <p role="status">{message}</p>
  </section>;
}
```

## [apps/web/src/Firms.tsx](../apps/web/src/Firms.tsx)

Import useRef to retain an onboarding key across renders. The optional extra header record passes X-Firm for reads and merges it or Idempotency-Key with the JSON and CSRF headers on writes. The pending ref starts empty. Serialise the submission to compare with the last attempt. Generate crypto.randomUUID only for changed input. POST with the retained key and clear after success. A failed request leaves the key available for retry while mounted. The notice now explains persistence.

```tsx
import { useEffect, useState, useRef } from "react";

type Firm = { owner: string; code: string; name: string; archived: boolean; version: number };
const url = "/v1/organisations";

export async function request(path: string, method = "GET", body?: object, csrf = "", extra: Record<string, string> = {}) {
  const result = await fetch(path, {
    method, signal: AbortSignal.timeout(8000),
    headers: method === "GET" ? extra : { ...extra, "Content-Type": "application/json", "X-CSRF-TOKEN": csrf },
    body: JSON.stringify(body),
  });
  if (!result.ok) {
    const problem = await result.json().catch(() => null);
    throw new Error(problem?.detail ?? "Request failed. Refresh before retrying.");
  }
  return result.status === 204 ? null : result.json();
}

export function Firms({ csrf, id }: { csrf: string; id: string }) {
  const pending = useRef({ payload: "", key: "" });
  const [rows, setRows] = useState<Firm[]>([]);
  const [edit, setEdit] = useState<Firm | null>(null);
  const [busy, setBusy] = useState(true);
  const [message, setMessage] = useState("");

  async function sync(change?: {code: string; name: string; archived: boolean}) {
    setBusy(true);
    try {
      if (change) {
        if (edit) await request(url + "/" + edit.code, "PUT", { ...change, version: edit.version }, csrf);
        else {
          const payload = JSON.stringify(change);
          if (pending.current.payload !== payload) pending.current = { payload, key: crypto.randomUUID() };
          await request(url, "POST", { code: change.code, name: change.name }, csrf,
            { "Idempotency-Key": pending.current.key });
          pending.current = { payload: "", key: "" };
        }
      }
      const list = await request(url);
      if (!Array.isArray(list) || list.some(f => !f || typeof f.code !== "string" || typeof f.name !== "string" ||
          typeof f.archived !== "boolean" || !Number.isInteger(f.version))) throw new Error("Invalid firm list");
      setRows(list);
      setEdit(null);
      setMessage(change ? "Saved." : "Directory refreshed.");
    } catch (error) {
      setMessage(error instanceof Error ? error.message : "Refresh before retrying.");
    } finally {
      setBusy(false);
    }
  }

  useEffect(() => { void sync(); }, []);
  return (
    <section aria-label="Firm management">
      <h2>Law firms</h2>
      <p>Use fictional data. PostgreSQL retains firms across restarts.</p>
      <form key={edit?.code ?? "new-firm:"} onSubmit={event => {
        event.preventDefault();
        const fields = new FormData(event.currentTarget);
        void sync({ code: String(fields.get("code")), name: String(fields.get("name")), archived: fields.has("archived") });
      }}>
        <label>Workspace code<input name="code" required readOnly={!!edit} defaultValue={edit?.code} placeholder="hyd-demo" /></label>
        <label>Firm name<input name="name" required defaultValue={edit?.name} placeholder="Example Chambers" /></label>
        {edit && <label><input name="archived" type="checkbox" defaultChecked={edit.archived} /> Archived</label>}
        <button disabled={busy}>{edit ? "Save changes" : "Create firm"}</button>
        <button type="button" disabled={busy} onClick={() => void sync()}>Refresh directory</button>
      </form>
      <p role="status">{message}</p>
      {rows.map(f => <div className="firm" key={f.code}>
        <span>{f.name} · {f.code} · {f.archived ? "Archived" : "Active"} · v{f.version}</span>
        {f.owner === id && <button disabled={busy} onClick={() => setEdit(f)}>Edit</button>}
      </div>)}
    </section>
  );
}
```

## [apps/web/src/Workspace.tsx](../apps/web/src/Workspace.tsx)

Import Cases from its own module. Conditional mounting waits for a nonempty code. Changing the React key destroys prior case state and late responses target the old component. Spread the signed-in account and pass the firm code separately.

```tsx
import { Cases } from "./Cases";
import { useEffect, useState } from "react";
import { Firms, request } from "./Firms";

type Account = { id: string; csrf: string };
type Grant = { id: string; user: string; role: string; expires: string | null };

export function Workspace() {
  const [me, setMe] = useState<Account>();
  const [message, setMessage] = useState("Checking session…");
  const [team, setTeam] = useState<Grant[]>([]);
  const [code, setCode] = useState("");
  const [busy, setBusy] = useState(false);
  useEffect(() => {
    request("/v1/me").then(setMe).catch(() => setMessage("Sign in with the local Keycloak realm."));
  }, []);
  if (!me) return <section><p>{message}</p><a href="/oauth2/authorization/keycloak">Sign in or register</a></section>;
  const account = me;
  const url = "/v1/organisations/" + encodeURIComponent(code) + "/members";

  async function run(action: string, fields?: FormData, id?: string) {
    setBusy(true);
    setTeam([]);
    try {
      if (action === "logout") await request("/logout", "POST", undefined, account.csrf);
      if (action === "accept") {
        const token = encodeURIComponent(String(fields?.get("invite")));
        await request(url + "/" + token + "/accept", "POST", undefined, account.csrf);
      }
      if (action === "accept" || action === "logout") return location.reload();
      if (action === "invite") {
        await request(url, "POST", { user: fields?.get("user"), role: fields?.get("role") }, account.csrf);
      }
      if (action === "remove") await request(url + "/" + id, "DELETE", undefined, account.csrf);
      setTeam(await request(url));
      setMessage("Team refreshed.");
    } catch (error) {
      setMessage(error instanceof Error ? error.message : "Refresh and retry.");
    } finally {
      setBusy(false);
    }
  }

  return <section>
    <h2>Account</h2>
    <p>Your user ID · {me.id}</p>
    <button disabled={busy} onClick={() => void run("logout")}>End app session</button>
    <Firms {...me} />
    <h2>Team access</h2>
    <p>Share your ID with a firm owner. To join, enter the firm code and invitation ID.</p>
    <fieldset disabled={busy}>
      <label>Firm code<input value={code} onChange={e => { setCode(e.target.value); setTeam([]); }} /></label>
      <button disabled={!code} onClick={() => void run("list")}>View team</button>
      <form onSubmit={e => { e.preventDefault(); void run("accept", new FormData(e.currentTarget)); }}>
        <label>Invitation ID<input name="invite" required /></label>
        <button disabled={!code}>Accept invitation</button>
      </form>
      <form onSubmit={e => { e.preventDefault(); void run("invite", new FormData(e.currentTarget)); }}>
        <label>Recipient user ID<input name="user" required /></label>
        <label>Role <select name="role"><option>CLERK</option><option>ADVOCATE</option><option>ADMIN</option></select></label>
        <button disabled={!code}>Invite</button>
      </form>
      {team.map(g => <article key={g.id}>
        <p>{g.user} · {g.role}</p>
        <p>{g.expires ? `Invitation ID ${g.id} · expires ${g.expires}` : "Active"}</p>
        <button onClick={() => void run("remove", undefined, g.id)}>Revoke</button>
      </article>)}
    </fieldset>
    <p role="status">{message === "Checking session…" ? "" : message}</p>
    {code && <Cases key={code} code={code} {...me} />}
  </section>;
}
```

## [apps/web/src/style.css](../apps/web/src/style.css)

Limit selects to their parent so UUIDs cannot stretch the page. Inherit typography for readability.

```css
body { margin: 0; background: #eef3f6; color: #102d49; font: 1rem/1.6 system-ui; }
main { max-width: 32rem; margin: 12vh auto; background: white; padding: clamp(1.5rem, 6vw, 4rem); border-top: 5px solid #08695f; }
header { color: #08695f; font-size: .8rem; font-weight: 700; letter-spacing: .12em; }
h1 { font-size: clamp(1.8rem, 5vw, 2.6rem); line-height: 1.15; }
[role="status"] { font-weight: 700; border-left: 4px solid currentColor; padding-left: .7rem; }
.Connected { color: #066257; }
.Unavailable { color: #9c302a; }
button { font: inherit; background: #102d49; color: white; border: 0; padding: .75rem 1.2rem; border-radius: .4rem; cursor: pointer; }
button:disabled { opacity: .65; cursor: wait; }
footer { color: #506476; margin-top: 2rem; font-size: .9rem; }
section { border-top: 1px solid #b7ccd4; margin-top: 1.5rem; overflow-wrap: anywhere; }
label { display: block; margin: .6rem 0; }
input:not([type=checkbox]) { font: inherit; width: 100%; box-sizing: border-box; padding: .5rem; }
form button { margin: .3rem .4rem .3rem 0; }
.firm { display: flex; align-items: center; justify-content: space-between; gap: .6rem; padding: .7rem 0; border-top: 1px solid #ccdce0; }
fieldset { min-width: 0; margin: 0; border: 1px solid #b7ccd4; }
select { max-width: 100%; font: inherit; }
```

## [services/filing-core/pom.xml](../services/filing-core/pom.xml)

Each dependency pairs a group with an artifact under Spring Boot dependency management. The JDBC starter supplies JdbcTemplate, Spring transactions and Hikari. The PostgreSQL driver speaks the server protocol. Flyway core discovers and records migrations. Its PostgreSQL extension understands this database. Remaining web, login and test dependencies are unchanged.

```xml
<project xmlns="http://maven.apache.org/POM/4.0.0">
  <modelVersion>4.0.0</modelVersion>
  <parent>
    <groupId>org.springframework.boot</groupId>
    <artifactId>spring-boot-starter-parent</artifactId>
    <version>3.5.9</version>
    <relativePath/>
  </parent>
  <groupId>in.demo</groupId>
  <artifactId>filing-core</artifactId>
  <version>0.1.0-SNAPSHOT</version>
  <properties>
    <java.version>21</java.version>
  </properties>
  <dependencies>
    <dependency>
      <groupId>org.springframework.boot</groupId>
      <artifactId>spring-boot-starter-jdbc</artifactId>
    </dependency>
    <dependency>
      <groupId>org.postgresql</groupId>
      <artifactId>postgresql</artifactId>
    </dependency>
    <dependency>
      <groupId>org.flywaydb</groupId>
      <artifactId>flyway-core</artifactId>
    </dependency>
    <dependency>
      <groupId>org.flywaydb</groupId>
      <artifactId>flyway-database-postgresql</artifactId>
    </dependency>
    <dependency>
      <groupId>org.springframework.boot</groupId>
      <artifactId>spring-boot-starter-oauth2-client</artifactId>
    </dependency>
    <dependency>
      <groupId>org.springframework.security</groupId>
      <artifactId>spring-security-test</artifactId>
      <scope>test</scope>
    </dependency>
    <dependency>
      <groupId>org.springframework.boot</groupId>
      <artifactId>spring-boot-starter-web</artifactId>
    </dependency>
    <dependency>
      <groupId>org.springframework.boot</groupId>
      <artifactId>spring-boot-starter-test</artifactId>
      <scope>test</scope>
    </dependency>
  </dependencies>
  <build>
    <plugins>
      <plugin>
        <groupId>org.springframework.boot</groupId>
        <artifactId>spring-boot-maven-plugin</artifactId>
      </plugin>
    </plugins>
  </build>
</project>
```

## [services/filing-core/src/main/java/in/demo/filing/organisation/FirmController.java](../services/filing-core/src/main/java/in/demo/filing/organisation/FirmController.java)

Class-level Transactional wraps mapped calls in Spring transactions. Removing synchronized shifts competing requests from the process-wide monitor to per-firm database locks. Pass the principal into list so the database filters before returning. The create header is optional and UUID-typed to support previous callers and reject malformed keys. Pass it to service.create. The existing response includes the resource location. Member routes still delegate after loading a locked firm, including acceptance before a grant is active.

```java
package in.demo.filing.organisation;

import java.net.URI;
import java.security.Principal;
import java.util.*;

import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

@org.springframework.transaction.annotation.Transactional
@RestController
@RequestMapping("/v1/organisations")
public class FirmController {
    record Create(String code, String name) {}
    record Edit(String name, Boolean archived, Long version) {}
    private final FirmService service;

    private final Team team;

    public FirmController(FirmService service, Team team) {
        this.team = team;
        this.service = service;
    }

    @GetMapping
    public List<Firm> list(Principal actor) {
        return service.list(actor.getName());
    }

    @GetMapping("/{code}")
    public Firm get(Principal actor, @PathVariable("code") String code) {
        Firm firm = service.get(code);
        if (team.role(firm, actor.getName()) == null) throw new NoSuchElementException("Firm not found");
        return firm;
    }

    @PostMapping
    public ResponseEntity<Firm> create(Principal actor, @RequestBody Create input,
            @RequestHeader(value = "Idempotency-Key", required = false) UUID key) {
        var result = service.create(input.code(), input.name(), actor.getName(), key);
        return ResponseEntity.created(URI.create("/v1/organisations/" + result.code())).body(result);
    }

    @PutMapping("/{code}")
    public Firm edit(Principal actor, @PathVariable("code") String code, @RequestBody Edit input) {
        if (!get(actor, code).owner().equals(actor.getName())) throw new NoSuchElementException("Firm not found");
        return service.update(code, input.name(), input.archived(), input.version());
    }

    record Invite(String user, Team.Role role) {}

    @GetMapping("/{code}/members")
    List<Team.Grant> members(Principal actor, @PathVariable String code) {
        return team.list(get(actor, code), actor.getName());
    }

    @PostMapping("/{code}/members")
    Team.Grant invite(Principal actor, @PathVariable String code, @RequestBody Invite input) {
        return team.invite(get(actor, code), actor.getName(), input.user(), input.role());
    }

    @PostMapping("/{code}/members/{id}/accept")
    Team.Grant accept(Principal actor, @PathVariable String code, @PathVariable UUID id) {
        return team.accept(service.get(code), actor.getName(), id);
    }

    @DeleteMapping("/{code}/members/{id}")
    Team.Grant remove(Principal actor, @PathVariable String code, @PathVariable UUID id) {
        return team.remove(get(actor, code), actor.getName(), id);
    }
}
```

## [services/filing-core/src/main/java/in/demo/filing/organisation/FirmErrors.java](../services/filing-core/src/main/java/in/demo/filing/organisation/FirmErrors.java)

The assignableTypes array adds Matters to the same scoped error advice. Invalid arguments become 400, missing or hidden rows become 404 and state conflicts become 409. Framework-level JSON binding failures still follow Spring defaults.

```java
package in.demo.filing.organisation;

import java.util.NoSuchElementException;
import org.springframework.http.ProblemDetail;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

@RestControllerAdvice(assignableTypes = {FirmController.class, Matters.class})
public class FirmErrors {
    @ExceptionHandler(IllegalArgumentException.class)
    ProblemDetail invalid(IllegalArgumentException error) {
        return ProblemDetail.forStatusAndDetail(HttpStatus.BAD_REQUEST, error.getMessage());
    }

    @ExceptionHandler(NoSuchElementException.class)
    ProblemDetail missing(NoSuchElementException error) {
        return ProblemDetail.forStatusAndDetail(HttpStatus.NOT_FOUND, error.getMessage());
    }

    @ExceptionHandler(IllegalStateException.class)
    ProblemDetail conflict(IllegalStateException error) {
        return ProblemDetail.forStatusAndDetail(HttpStatus.CONFLICT, error.getMessage());
    }
}
```

## [services/filing-core/src/main/java/in/demo/filing/organisation/FirmRepository.java](../services/filing-core/src/main/java/in/demo/filing/organisation/FirmRepository.java)

Find still returns Optional. The all method now takes a subject to filter inside PostgreSQL. Insert accepts a nullable UUID. Replay separates a repeated request from a conflicting insert. Replace retains optimistic semantics.

```java
package in.demo.filing.organisation;

import java.util.List;
import java.util.Optional;

public interface FirmRepository {
    Optional<Firm> find(String code);
    List<Firm> all(String user);
    boolean insert(Firm firm, java.util.UUID key);
    Optional<Firm> replay(Firm firm, java.util.UUID key);
    boolean replace(Firm before, Firm after);
}
```

## [services/filing-core/src/main/java/in/demo/filing/organisation/FirmService.java](../services/filing-core/src/main/java/in/demo/filing/organisation/FirmService.java)

Remove the comparator because PgFirms orders visible rows. Supply the signed-in actor to all. Create now takes a key and passes it with the validated Firm into insert. On conflict ask the repository to match the original payload. Return the saved record on a match, otherwise throw an IllegalStateException for HTTP 409. Invalid codes and names still fail before SQL. Existing update validates archive and version then delegates the conditional write.

```java
package in.demo.filing.organisation;

import java.util.List;
import java.util.NoSuchElementException;
import org.springframework.stereotype.Service;

@Service
public class FirmService {
    private final FirmRepository repository;

    public FirmService(FirmRepository repository) {
        this.repository = repository;
    }

    public List<Firm> list(String actor) {
        return repository.all(actor);
    }

    public Firm get(String code) {
        return repository.find(code).orElseThrow(() -> new NoSuchElementException("Firm not found"));
    }

    public Firm create(String code, String name, String owner, java.util.UUID key) {
        if (code == null || !code.matches("[a-z][a-z0-9-]{2,31}")) {
            throw new IllegalArgumentException("Use 3–32 lowercase letters, digits or hyphens, starting with a letter.");
        }
        var firm = new Firm(code, clean(name), owner, false, 1);
        if (!repository.insert(firm, key)) {
            return repository.replay(firm, key).orElseThrow(() -> new IllegalStateException("Code or request key already used."));
        }
        return firm;
    }

    public Firm update(String code, String name, Boolean archived, Long version) {
        if (archived == null || version == null) {
            throw new IllegalArgumentException("Include archived and version.");
        }
        var old = get(code);
        var next = new Firm(code, clean(name), old.owner(), archived, old.version() + 1);
        if (version != old.version() || !repository.replace(old, next)) {
            throw new IllegalStateException("Firm changed. Refresh before editing.");
        }
        return next;
    }

    private String clean(String name) {
        String value = name == null ? "" : name.strip();
        if (value.length() < 2 || value.length() > 100 || value.isBlank()) {
            throw new IllegalArgumentException("Enter a firm name of 2–100 characters.");
        }
        return value;
    }
}
```

## [services/filing-core/src/main/java/in/demo/filing/organisation/Matters.java](../services/filing-core/src/main/java/in/demo/filing/organisation/Matters.java)

1–9 Package with Team for policy reuse. JsonNode handles party input. Principal exposes session identity. Util provides UUID, collections and missing-row exceptions. HttpStatus supplies 201. JDBC runs bound SQL. Transactional and MVC annotations supply interception and routing.

11–20 Map JSON requests beneath /v1. Client and Change carry versions. Intake names client, profile, filing type, optional parent and parties. Access holds only server-derived context. Assignment distinguishes a second reader from a lead transfer.

22–32 Constructor injection binds JDBC, firm lookup, membership policy and tenant context. All four are immutable references.

34–38 Resolve the current role. Refuse archived, absent and administrative-only users. This is a workspace eligibility check, not an individual case grant.

40–44 Get the locked firm, validate the actor and bind the tenant. Return all three values together to avoid relying on user-supplied actor IDs.

46–50 Reject null, blank and oversized strings with a client error. Strip surrounding whitespace.

52–56 Load firm-scoped clients with IDs and versions. Order by name then ID so namesakes remain separate.

58–66 Mark the POST as 201. Resolve scope, generate client ID, validate name, insert, append audit record and return only ID.

68–77 Bind the path UUID and edit fields. Compare firm, client and version. Increment the database version, reject zero matches, audit and return the new version.

79–86 The creation route reads intake and requires an eligible actor, a recognised filing type and a bounded, nonempty party array. Fail before inserting anything.

87–91 Every party must have a bounded textual name. NEW ignores a parent. SUBSEQUENT requires one.

92–102 Generate an ID. INSERT SELECT copies the current client name directly from this firm. Use JSONB for parties. Bind author and lead to the current actor. A foreign client produces no inserted rows. Add the first assignment and event and return the case ID.

104–107 The assignment triple is unique. Inserting it again does not create a duplicate.

109–120 Bind the optional cursor as UUID. Join assignments on both key columns. Restrict the authenticated subject and seek past the previous ID. Read one extra row. Return up to 50 and the last displayed ID when more exist.

122–128 The detail query includes intake and snapshot fields only for a matching assignment. Return party JSON as text. A missing join becomes 404.

130–133 Resolve scope before delegating the detail lookup. The path supplies only the case UUID.

135–148 Re-read authorised detail and require the lead. Validate the desired state. Update only a matching version in a different state. Reject stale or unchanged requests. Write the event and read the resulting record inside the transaction.

150–155 The orphan queue requires the owner and returns just IDs and versions for cases with no lead.

157–165 Validate the proposed recipient. A bound EXISTS checks that the caller leads this case or is its firm owner recovering an orphan with a replacement lead.

166–173 Deny an unmatched case. Require the recipient to be eligible. Add the assignment, optionally replace the lead and increment version. Distinguish transfer from assignment in the audit event. Return the ID.

```java
package in.demo.filing.organisation;

import com.fasterxml.jackson.databind.JsonNode;
import java.security.Principal;
import java.util.*;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/v1")
@Transactional
class Matters {
    record Client(String name, long version) {}
    record Intake(UUID clientId, String title, String profileId, String filingType,
                  String parentRef, JsonNode parties) {}
    record Change(String status, long version) {}
    record Access(Firm firm, UUID tenant, String user) {}
    record Assignment(String user, boolean lead) {}

    private final JdbcTemplate db;
    private final FirmService firms;
    private final Team team;
    private final Scope scope;

    Matters(JdbcTemplate db, FirmService firms, Team team, Scope scope) {
        this.db = db;
        this.firms = firms;
        this.team = team;
        this.scope = scope;
    }

    private void eligible(Firm firm, String user) {
        Team.Role role = team.role(firm, user);
        if (firm.archived() || role == null || role == Team.Role.ADMIN)
            throw new NoSuchElementException("Workspace unavailable");
    }

    private Access access(String code, Principal actor) {
        Firm firm = firms.get(code);
        eligible(firm, actor.getName());
        return new Access(firm, scope.bind(code), actor.getName());
    }

    private String text(String value, int max) {
        if (value == null || value.isBlank() || value.strip().length() > max)
            throw new IllegalArgumentException("Missing or oversized field");
        return value.strip();
    }

    @GetMapping("/clients")
    List<Map<String, Object>> clients(@RequestHeader("X-Firm") String code, Principal actor) {
        Access a = access(code, actor);
        return db.queryForList("select id,name,version from client where firm_id=? order by name,id", a.tenant());
    }

    @PostMapping("/clients")
    @ResponseStatus(HttpStatus.CREATED)
    Map<String, Object> client(@RequestHeader("X-Firm") String code, Principal actor, @RequestBody Client input) {
        Access a = access(code, actor);
        UUID id = UUID.randomUUID();
        db.update("insert into client(firm_id,id,name) values (?,?,?)", a.tenant(), id, text(input.name(), 120));
        scope.log(a.tenant(), a.user(), "CLIENT_CREATE", id);
        return Map.of("id", id);
    }

    @PutMapping("/clients/{id}")
    Map<String, Object> rename(@RequestHeader("X-Firm") String code, Principal actor,
                               @PathVariable UUID id, @RequestBody Client input) {
        Access a = access(code, actor);
        if (db.update("update client set name=?,version=version+1 where firm_id=? and id=? and version=?",
                text(input.name(), 120), a.tenant(), id, input.version()) != 1)
            throw new IllegalStateException("Refresh client list");
        scope.log(a.tenant(), a.user(), "CLIENT_EDIT", id);
        return Map.of("id", id, "version", input.version() + 1);
    }

    @PostMapping("/matters")
    @ResponseStatus(HttpStatus.CREATED)
    Map<String, UUID> create(@RequestHeader("X-Firm") String code, Principal actor, @RequestBody Intake input) {
        Access a = access(code, actor);
        if (!("NEW".equals(input.filingType()) || "SUBSEQUENT".equals(input.filingType()))
                || input.parties() == null || !input.parties().isArray() || input.parties().isEmpty()
                || input.parties().size() > 100 || input.parties().toString().length() > 32000)
            throw new IllegalArgumentException("Provide filing type and 1–100 parties");
        for (JsonNode party : input.parties()) {
            if (!party.path("name").isTextual()) throw new IllegalArgumentException("Party name required");
            text(party.path("name").asText(), 120);
        }
        String parent = "NEW".equals(input.filingType()) ? null : text(input.parentRef(), 100);
        UUID id = UUID.randomUUID();
        if (db.update("""
            insert into matter(firm_id,id,client_id,client_name,title,profile_id,filing_type,parent_ref,parties,author,lead)
            select firm_id,?,id,name,?,?,?,?,?::jsonb,?,? from client where firm_id=? and id=?
            """, id, text(input.title(), 160), text(input.profileId(), 80), input.filingType(), parent,
            input.parties().toString(), a.user(), a.user(), a.tenant(), input.clientId()) != 1)
            throw new NoSuchElementException("Client unavailable");
        grant(a, id, a.user());
        scope.log(a.tenant(), a.user(), "MATTER_CREATE", id);
        return Map.of("id", id);
    }

    private void grant(Access a, UUID id, String user) {
        db.update("insert into assignment(firm_id,matter_id,subject) values (?,?,?) on conflict do nothing",
            a.tenant(), id, user);
    }

    @GetMapping("/matters")
    Map<String, Object> list(@RequestHeader("X-Firm") String code, Principal actor,
                             @RequestParam(required = false) UUID cursor) {
        Access a = access(code, actor);
        var rows = db.queryForList("""
            select m.id,title,status,version,lead,client_name from matter m join assignment g
            on g.firm_id=m.firm_id and g.matter_id=m.id
            where m.firm_id=? and g.subject=? and (?::uuid is null or m.id>?) order by m.id limit 51
            """, a.tenant(), a.user(), cursor, cursor);
        if (rows.size() <= 50) return Map.of("items", rows);
        return Map.of("items", rows.subList(0, 50), "nextCursor", rows.get(49).get("id"));
    }

    private Map<String, Object> detail(Access a, UUID id) {
        return db.queryForList("""
            select m.id,title,status,version,lead,author,client_name,client_id,profile_id,filing_type,
            parent_ref,parties::text as parties from matter m join assignment g
            on g.firm_id=m.firm_id and g.matter_id=m.id where m.firm_id=? and m.id=? and g.subject=?
            """, a.tenant(), id, a.user()).stream().findFirst().orElseThrow();
    }

    @GetMapping("/matters/{id}")
    Map<String, Object> get(@RequestHeader("X-Firm") String code, Principal actor, @PathVariable UUID id) {
        return detail(access(code, actor), id);
    }

    @PutMapping("/matters/{id}")
    Map<String, Object> change(@RequestHeader("X-Firm") String code, Principal actor,
                              @PathVariable UUID id, @RequestBody Change input) {
        Access a = access(code, actor);
        var old = detail(a, id);
        if (!a.user().equals(old.get("lead"))) throw new NoSuchElementException("Lead required");
        if (!("OPEN".equals(input.status()) || "CLOSED".equals(input.status())))
            throw new IllegalArgumentException("Unknown status");
        if (db.update("update matter set status=?,version=version+1 where firm_id=? and id=? and version=? and status<>?",
                input.status(), a.tenant(), id, input.version(), input.status()) != 1)
            throw new IllegalStateException("Unchanged or stale matter");
        scope.log(a.tenant(), a.user(), input.status(), id);
        return detail(a, id);
    }

    @GetMapping("/matters/unassigned")
    List<Map<String, Object>> queue(@RequestHeader("X-Firm") String code, Principal actor) {
        Access a = access(code, actor);
        if (!a.user().equals(a.firm().owner())) throw new NoSuchElementException("Queue unavailable");
        return db.queryForList("select id,version from matter where firm_id=? and lead is null", a.tenant());
    }

    @PostMapping("/matters/{id}/assignments")
    Map<String, UUID> assign(@RequestHeader("X-Firm") String code, Principal actor,
                             @PathVariable UUID id, @RequestBody Assignment input) {
        Access a = access(code, actor);
        String user = text(input.user(), 100);
        boolean allowed = db.queryForObject("""
            select exists(select 1 from matter where firm_id=? and id=? and
            (lead=? or (lead is null and ? and ?)))
            """, Boolean.class, a.tenant(), id, a.user(), a.user().equals(a.firm().owner()), input.lead());
        if (!allowed) throw new NoSuchElementException("Assignment unavailable");
        eligible(a.firm(), user);
        grant(a, id, user);
        if (input.lead()) db.update("update matter set lead=?,version=version+1 where firm_id=? and id=?",
            user, a.tenant(), id);
        scope.log(a.tenant(), a.user(), input.lead() ? "TRANSFER" : "ASSIGN", id);
        return Map.of("id", id);
    }
}
```

## [services/filing-core/src/main/java/in/demo/filing/organisation/PgFirms.java](../services/filing-core/src/main/java/in/demo/filing/organisation/PgFirms.java)

1–8 Organisation package keeps this adapter behind FirmRepository. Util supplies containers and UUID. JDBC supplies statements and result mapping. Repository makes the implementation injectable.

9–13 Retain the transaction-aware template. A row mapper reads named columns into the original Firm record. The second lambda parameter is the row index. Constructor injection leaves dependencies fixed.

15–17 Bind the code parameter. FOR UPDATE locks the firm until transaction completion. Convert zero or one result into Optional.

19–25 Bind the actor twice. Return owned firms including archived ones, otherwise require an active grant and a live workspace. EXISTS avoids duplicate firms. Sort before returning.

27–33 Insert the original name alongside the editable name and optional key. Conflict suppression avoids poisoning the transaction. An update count of one identifies a fresh insert.

35–38 Match original owner, key, code and payload before returning current state. Null equality never matches an unkeyed duplicate.

40–43 Compare the prior version and increment inside one update. Zero affected rows signal a conflict.

```java
package in.demo.filing.organisation;

import java.util.*;
import org.springframework.jdbc.core.*;
import org.springframework.stereotype.Repository;

@Repository
class PgFirms implements FirmRepository {
    private final JdbcTemplate db;
    private final RowMapper<Firm> map = (r, i) -> new Firm(r.getString("code"), r.getString("name"),
        r.getString("owner"), r.getBoolean("archived"), r.getLong("version"));

    PgFirms(JdbcTemplate db) { this.db = db; }

    public Optional<Firm> find(String code) {
        return db.query("select * from firm where code=? for update", map, code).stream().findFirst();
    }

    public List<Firm> all(String user) {
        return db.query("""
            select f.* from firm f where owner=? or (not archived and exists
            (select 1 from membership where firm_id=f.id and subject=? and expires is null))
            order by code
            """, map, user, user);
    }

    public boolean insert(Firm firm, UUID key) {
        int count = db.update("""
            insert into firm(code,name,owner,request_id,original_name) values (?,?,?,?,?)
            on conflict do nothing
            """, firm.code(), firm.name(), firm.owner(), key, firm.name());
        return count == 1;
    }

    public Optional<Firm> replay(Firm firm, UUID key) {
        return db.query("select * from firm where owner=? and request_id=? and code=? and original_name=?",
            map, firm.owner(), key, firm.code(), firm.name()).stream().findFirst();
    }

    public boolean replace(Firm before, Firm after) {
        return db.update("update firm set name=?, archived=?, version=version+1 where code=? and version=?",
            after.name(), after.archived(), before.code(), before.version()) == 1;
    }
}
```

## [services/filing-core/src/main/java/in/demo/filing/organisation/Scope.java](../services/filing-core/src/main/java/in/demo/filing/organisation/Scope.java)

1–7 UUID represents the tenant key. JdbcTemplate obtains the transaction connection. Component enables injection. Propagation and Transactional control transaction participation.

9–14 Mandatory propagation rejects an accidental call outside the current transaction. Constructor captures the shared template.

16–20 Resolve the previously authorised code from firm, convert UUID to text and set a transaction-local setting using true. Read the resulting string back as UUID for explicit SQL predicates.

22–25 Bind event fields rather than concatenating them. Insert on the same connection so state and audit commit or roll back together.

```java
package in.demo.filing.organisation;

import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@Component
@Transactional(propagation = Propagation.MANDATORY)
class Scope {
    private final JdbcTemplate db;

    Scope(JdbcTemplate db) { this.db = db; }

    UUID bind(String code) {
        String id = db.queryForObject("select set_config('docket.firm',id::text,true) from firm where code=?",
            String.class, code);
        return UUID.fromString(id);
    }

    void log(UUID firm, String actor, String action, UUID object) {
        db.update("insert into audit_event(firm_id,actor,action,object_id) values (?,?,?,?)",
            firm, actor, action, object);
    }
}
```

## [services/filing-core/src/main/java/in/demo/filing/organisation/Team.java](../services/filing-core/src/main/java/in/demo/filing/organisation/Team.java)

4 Import JDBC for SQL operations. 15–17 Replace the mutable map with the database template, keep the injectable clock and add scope for tenant rows and audit.

19–26 Select the normal constructor explicitly because a second one accepts a test clock. The delegating call supplies real UTC time. Store dependencies once.

28–35 Query grants through the firm code. A typed null permits the team list, otherwise match one recipient. Convert the role string to an enum, handle nullable timestamps before converting to Instant, and decode the UUID. Bind code then the subject twice.

39, 50, 58, 74 A single subject lookup returns the first grant or null. Only authorised managers may pass null to get a whole list. The existing issuer, duplicate, expiry and role checks still run before writes.

63–70 Bind the current firm. Insert a pending grant or replace the expired row under the compound key. Excluded values refer to the proposed new record. Use the enum name, timestamp and generated ID as bound values. Record INVITE before returning.

80–84 Update only a pending grant in this firm by its unique handle. Require exactly one transition. Record ACCEPT using the authenticated subject.

92–98 Delete the member and pending invitations issued by that subject. Delete current case assignments. Null the lead and advance the version wherever necessary. Record REVOKE and return the removed snapshot. A later rejoin cannot resurrect deleted assignments.

```java
package in.demo.filing.organisation;

import java.time.*;
import org.springframework.jdbc.core.JdbcTemplate;
import java.util.*;
import org.springframework.stereotype.Service;

@Service
class Team {
    enum Role { OWNER, ADMIN, ADVOCATE, CLERK }
    record Grant(String user, Role role, String issuer, Instant expires, UUID id) {
        boolean active() { return expires == null; }
    }

    private final JdbcTemplate db;
    private final InstantSource clock;
    private final Scope scope;

    @org.springframework.beans.factory.annotation.Autowired
    Team(JdbcTemplate db, Scope scope) { this(db, scope, Clock.systemUTC()); }

    Team(JdbcTemplate db, Scope scope, InstantSource clock) {
        this.db = db;
        this.scope = scope;
        this.clock = clock;
    }

    private List<Grant> rows(Firm firm, String user) {
        return db.query("""
            select m.* from membership m join firm f on m.firm_id=f.id
            where f.code=? and (cast(? as text) is null or m.subject=?)
            """, (r, i) -> new Grant(r.getString("subject"), Role.valueOf(r.getString("role")),
                r.getString("issuer"), r.getTimestamp("expires") == null ? null : r.getTimestamp("expires").toInstant(),
                r.getObject("id", UUID.class)), firm.code(), user, user);
    }

    Role role(Firm firm, String user) {
        if (firm.owner().equals(user)) return Role.OWNER;
        Grant grant = rows(firm, user).stream().findFirst().orElse(null);
        return grant != null && grant.active() && !firm.archived() ? grant.role() : null;
    }

    private boolean manages(Role actor, Role target) {
        return target != Role.OWNER && (actor == Role.OWNER || actor == Role.ADMIN && target != Role.ADMIN);
    }

    List<Grant> list(Firm firm, String actor) {
        Role role = role(firm, actor);
        if (!manages(role, Role.CLERK)) throw new NoSuchElementException("Team unavailable");
        return rows(firm, null);
    }

    Grant invite(Firm firm, String actor, String user, Role target) {
        if (user == null || !user.matches("[a-zA-Z0-9-]{1,80}") || target == null)
            throw new IllegalArgumentException("Supply a Keycloak user ID and role");
        if (!manages(role(firm, actor), target)) throw new NoSuchElementException("Team unavailable");
        if (firm.archived() || firm.owner().equals(user)) throw new IllegalStateException("Unavailable target");
        Grant old = rows(firm, user).stream().findFirst().orElse(null);
        Instant now = clock.instant();
        if (old != null && (old.active() || now.isBefore(old.expires())))
            throw new IllegalStateException("Already invited or active");
        Grant grant = new Grant(user, target, actor, now.plus(Duration.ofHours(24)), UUID.randomUUID());
        UUID tenant = scope.bind(firm.code());
        db.update("""
            insert into membership(firm_id,subject,role,issuer,expires,id) values (?,?,?,?,?,?)
            on conflict (firm_id,subject) do update set role=excluded.role, issuer=excluded.issuer,
            expires=excluded.expires, id=excluded.id
            """, tenant, user, target.name(), actor, java.sql.Timestamp.from(grant.expires()), grant.id());
        scope.log(tenant, actor, "INVITE", grant.id());
        return grant;
    }

    Grant accept(Firm firm, String actor, UUID id) {
        Grant grant = rows(firm, actor).stream().findFirst().orElse(null);
        if (grant == null || !grant.id().equals(id)) throw new NoSuchElementException("Invitation unavailable");
        if (firm.archived() || grant.active() || !clock.instant().isBefore(grant.expires())
                || !manages(role(firm, grant.issuer()), grant.role()))
            throw new IllegalStateException("Invitation no longer valid");
        Grant active = new Grant(actor, grant.role(), grant.issuer(), null, id);
        UUID tenant = scope.bind(firm.code());
        if (db.update("update membership set expires=null where firm_id=? and id=? and expires is not null",
                tenant, id) != 1) throw new IllegalStateException("Invitation changed");
        scope.log(tenant, actor, "ACCEPT", id);
        return active;
    }

    Grant remove(Firm firm, String actor, UUID id) {
        Role role = role(firm, actor);
        Grant grant = list(firm, actor).stream().filter(g -> g.id().equals(id)).findFirst().orElseThrow();
        if (!manages(role, grant.role())) throw new NoSuchElementException("Grant unavailable");
        if (firm.archived()) throw new IllegalStateException("Archived firm");
        UUID tenant = scope.bind(firm.code());
        db.update("delete from membership where firm_id=? and (subject=? or (issuer=? and expires is not null))",
            tenant, grant.user(), grant.user());
        db.update("delete from assignment where firm_id=? and subject=?", tenant, grant.user());
        db.update("update matter set lead=null, version=version+1 where firm_id=? and lead=?", tenant, grant.user());
        scope.log(tenant, actor, "REVOKE", id);
        return grant;
    }
}
```

## [services/filing-core/src/main/resources/application.properties](../services/filing-core/src/main/resources/application.properties)

1 Bind Tomcat to local IPv4. 3 Allow a local JDBC URL override for tests with a development default. 4–5 Select the restricted runtime login and obtain its password externally. 6–7 Configure independent migration credentials so normal queries do not run with schema-owner rights. 8 Bound concurrent pool connections. This is a starting cap, not a tuned capacity.

```properties
server.address=127.0.0.1

spring.datasource.url=${DOCKET_URL:jdbc:postgresql://127.0.0.1:5432/docket}
spring.datasource.username=docket_app
spring.datasource.password=${DOCKET_PASSWORD}
spring.flyway.user=${DOCKET_MIGRATOR}
spring.flyway.password=${DOCKET_MIGRATOR_PASSWORD}
spring.datasource.hikari.maximum-pool-size=6
```

## [services/filing-core/src/main/resources/db/migration/V1__firms.sql](../services/filing-core/src/main/resources/db/migration/V1__firms.sql)

1–3 Create the directory. Generate an independent UUID and require a unique routing code with the same length and alphabet as the service.

4–7 Bound and check the display name. Keep one immutable owner subject. Default to active and start optimistic versioning at one.

8–11 Optional request ID supports legacy callers. Save the initial name independently of later edits. Reject duplicate non-null keys per owner.

12 Index owner and code to help directory access.

14–20 Membership references a firm. Subject identifies recipient. Role restricts delegated privileges. Issuer supports cancellation, expiry distinguishes pending grants and a unique UUID is the invite handle.

21–23 One current row per tenant and subject. Index only accepted grants for reverse lookups.

24–25 Grant runtime reads and creation. Limit firm edits to display, archive and version. Membership replacement and revocation require update and delete.

```sql
CREATE TABLE firm (
    id uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    code varchar(32) UNIQUE NOT NULL CHECK (code ~ '^[a-z][a-z0-9-]{2,31}$'),
    name varchar(100) NOT NULL CHECK (length(trim(name)) >= 2),
    owner text NOT NULL,
    archived boolean NOT NULL DEFAULT false,
    version bigint NOT NULL DEFAULT 1 CHECK (version > 0),
    request_id uuid,
    original_name text NOT NULL,
    UNIQUE (owner, request_id)
);
CREATE INDEX firm_owner ON firm(owner, code);

CREATE TABLE membership (
    firm_id uuid NOT NULL REFERENCES firm,
    subject text NOT NULL,
    role text NOT NULL CHECK (role IN ('ADMIN','ADVOCATE','CLERK')),
    issuer text NOT NULL,
    expires timestamptz,
    id uuid UNIQUE NOT NULL,
    PRIMARY KEY (firm_id, subject)
);
CREATE INDEX member_directory ON membership(subject, firm_id) WHERE expires IS NULL;
GRANT SELECT, INSERT, UPDATE(name,archived,version) ON firm TO docket_app;
GRANT SELECT, INSERT, UPDATE, DELETE ON membership TO docket_app;
```

## [services/filing-core/src/main/resources/db/migration/V2__matters.sql](../services/filing-core/src/main/resources/db/migration/V2__matters.sql)

1–7 Each client belongs to a firm. Generate a UUID, validate the bounded name and start the version. Composite identity allows namesakes.

8–13 A matter carries tenant and object IDs, the client pointer and immutable client name snapshot. Require a nonblank bounded title.

14–18 Store the demonstration profile, constrain filing type, allow a parent reference and retain a nonempty JSON party array. Preserve authorship even after offboarding.

19–25 Lead may become null when revoked. Status is open or closed. A positive version supports stale-edit detection. Require a parent on subsequent work. The composite foreign key prevents a different tenant’s client from being attached.

26–34 Index the orphan queue. Assignment stores tenant, matter and subject. Its triple key prevents duplicate readers. Composite FK keeps assignments local. Reverse index supports subject-specific pages.

35–42 Audit has an independent ID, tenant, actor, action, target and database timestamp. The target may belong to different tables, so it is not a single-table FK.

43–46 The anonymous SQL block loops over a constant table allowlist and stores each identifier in rel.

47–49 Quote identifiers with %I, enable and force row policies. The missing-ok setting lookup yields null if absent. Convert empty post-transaction values to null before casting. Equality fails closed. With no separate WITH CHECK the policy also checks new rows.

50–54 End the block. Clients and matters cannot be deleted by the application. Assignment has insert and delete. Audit has insert only.

```sql
CREATE TABLE client (
    firm_id uuid NOT NULL REFERENCES firm,
    id uuid DEFAULT gen_random_uuid(),
    name varchar(120) NOT NULL CHECK (length(trim(name)) > 0),
    version bigint NOT NULL DEFAULT 1 CHECK (version > 0),
    PRIMARY KEY (firm_id, id)
);
CREATE TABLE matter (
    firm_id uuid NOT NULL REFERENCES firm,
    id uuid DEFAULT gen_random_uuid(),
    client_id uuid NOT NULL,
    client_name text NOT NULL,
    title varchar(160) NOT NULL CHECK (length(trim(title)) > 0),
    profile_id text NOT NULL,
    filing_type text NOT NULL CHECK (filing_type IN ('NEW','SUBSEQUENT')),
    parent_ref varchar(100),
    parties jsonb NOT NULL CHECK (jsonb_array_length(parties) > 0),
    author text NOT NULL,
    lead text,
    status text NOT NULL DEFAULT 'OPEN' CHECK (status IN ('OPEN','CLOSED')),
    version bigint NOT NULL DEFAULT 1 CHECK (version > 0),
    CHECK (filing_type = 'NEW' OR coalesce(length(trim(parent_ref)),0) > 0),
    PRIMARY KEY (firm_id, id),
    FOREIGN KEY (firm_id, client_id) REFERENCES client(firm_id, id)
);
CREATE INDEX lead_queue ON matter(firm_id, lead, id);
CREATE TABLE assignment (
    firm_id uuid NOT NULL,
    matter_id uuid NOT NULL,
    subject text NOT NULL,
    PRIMARY KEY (firm_id, matter_id, subject),
    FOREIGN KEY (firm_id, matter_id) REFERENCES matter(firm_id, id)
);
CREATE INDEX assigned ON assignment(firm_id, subject, matter_id);
CREATE TABLE audit_event (
    id uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    firm_id uuid NOT NULL REFERENCES firm,
    actor text NOT NULL,
    action text NOT NULL,
    object_id uuid NOT NULL,
    occurred_at timestamptz NOT NULL DEFAULT clock_timestamp()
);
DO $$
DECLARE rel text;
BEGIN
    FOREACH rel IN ARRAY ARRAY['client','matter','assignment','audit_event'] LOOP
        EXECUTE format('ALTER TABLE %I ENABLE ROW LEVEL SECURITY', rel);
        EXECUTE format('ALTER TABLE %I FORCE ROW LEVEL SECURITY', rel);
        EXECUTE format('CREATE POLICY tenant ON %I USING (firm_id = nullif(current_setting(''docket.firm'', true), '''')::uuid)', rel);
    END LOOP;
END $$;
GRANT SELECT, INSERT, UPDATE ON client, matter TO docket_app;
GRANT SELECT, INSERT, DELETE ON assignment TO docket_app;
GRANT INSERT ON audit_event TO docket_app;
```

## [services/filing-core/src/test/java/in/demo/filing/organisation/FirmTest.java](../services/filing-core/src/test/java/in/demo/filing/organisation/FirmTest.java)

Pass null on tests exercising old unkeyed calls. Wrap the organisation lifecycle in rollback and randomise the code and outsider subject to avoid collisions. Derive the path from that code. TeamTest now loads Spring with rollback. Inject the runtime JDBC template, construct the team with the controlled instant source, and insert the matching unit firm before each method. The original negative invitation and deadline assertions now use SQL-backed grants.

```java
package in.demo.filing.organisation;

import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;
import java.time.*;
import java.util.NoSuchElementException;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.security.test.context.support.WithMockUser;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;
import static in.demo.filing.organisation.Team.Role.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class FirmUnitTest {
    @Test
    void invalidNameNeverWrites() {
        var repo = mock(FirmRepository.class);
        var service = new FirmService(repo);
        assertThrows(IllegalArgumentException.class, () -> service.create("hyd", "  ", "owner", null));
        verifyNoInteractions(repo);
    }

    @Test
    void singleWinner() {
        var repo = new MemoryFirmRepository();
        var firm = new Firm("hyd", "Demo", "demo-owner", false, 1);
        long winners = IntStream.range(0, 32).parallel().filter(i -> repo.insert(firm, null)).count();
        assertEquals(1, winners);
    }
}

@SpringBootTest
@AutoConfigureMockMvc
@org.springframework.transaction.annotation.Transactional
class FirmTest {
    @Autowired MockMvc http;
    final String url = "/v1/organisations";
    final String code = "t" + java.util.UUID.randomUUID().toString().substring(0, 10);
    final String body = "{\"code\":\"" + code + "\",\"name\":\" Demo \"}";

    @Test
    void anonymous() throws Exception {
        http.perform(get(url)).andExpect(status().isUnauthorized());
    }

    @Test
    @WithMockUser("owner")
    void lifecycle() throws Exception {
        http.perform(post(url)).andExpect(status().isForbidden());
        http.perform(post(url).with(csrf()).contentType("application/json").content("{}"))
            .andExpect(status().isBadRequest());
        http.perform(post(url).with(csrf()).contentType("application/json").content(body))
            .andExpect(status().isCreated()).andExpect(content().string(org.hamcrest.Matchers.containsString("\"Demo\"")));
        http.perform(post(url).with(csrf()).contentType("application/json").content(body))
            .andExpect(status().isConflict());
        String item = url + "/" + code;
        http.perform(get(url).with(user("other" + code))).andExpect(content().string("[]"));
        http.perform(get(item).with(user("other" + code))).andExpect(status().isNotFound());
        http.perform(get(url + "/absent")).andExpect(status().isNotFound());
        String edit = "{\"name\":\"City Demo\",\"archived\":true,\"version\":1}";
        http.perform(put(item).with(csrf()).contentType("application/json").content(edit))
            .andExpect(status().isOk()).andExpect(content().string(org.hamcrest.Matchers.containsString("\"version\":2")));
        http.perform(put(item).with(csrf()).contentType("application/json").content(edit))
            .andExpect(status().isConflict());
        http.perform(put(item).with(csrf()).contentType("application/json")
            .content(edit.replace("true", "false").replace("1", "2")))
            .andExpect(status().isOk()).andExpect(content().string(org.hamcrest.Matchers.containsString("\"archived\":false")));
    }
}

@SpringBootTest
@org.springframework.transaction.annotation.Transactional
class TeamTest {
    @Autowired org.springframework.jdbc.core.JdbcTemplate db;
    Team team;
    @org.junit.jupiter.api.BeforeEach void setup() {
        team = new Team(db, new Scope(db), clock);
        db.update("insert into firm(code,name,owner,original_name) values ('unit','Demo','owner','Demo')");
    }
    InstantSource clock = mock(InstantSource.class);
    Firm firm = new Firm("unit", "Demo", "owner", false, 1);

    @Test
    void scopedLifecycle() {
        when(clock.instant()).thenReturn(Instant.EPOCH);
        var invite = team.invite(firm, "owner", "admin", ADMIN);
        assertNull(team.role(firm, "admin"));
        assertThrows(NoSuchElementException.class, () -> team.accept(firm, "wrong", invite.id()));
        team.accept(firm, "admin", invite.id());
        assertEquals(ADMIN, team.role(firm, "admin"));
        assertThrows(IllegalStateException.class, () -> team.accept(firm, "admin", invite.id()));
        assertThrows(NoSuchElementException.class, () -> team.invite(firm, "admin", "peer", ADMIN));
        var pending = team.invite(firm, "admin", "clerk", CLERK);
        team.remove(firm, "owner", invite.id());
        assertNull(team.role(firm, "admin"));
        assertThrows(NoSuchElementException.class, () -> team.accept(firm, "clerk", pending.id()));
    }

    @Test
    void expiryBoundary() {
        when(clock.instant()).thenReturn(Instant.EPOCH, Instant.EPOCH.plusSeconds(86400));
        var invite = team.invite(firm, "owner", "lawyer", ADVOCATE);
        assertThrows(IllegalStateException.class, () -> team.accept(firm, "lawyer", invite.id()));
    }
}
```

## [services/filing-core/src/test/java/in/demo/filing/organisation/MatterTest.java](../services/filing-core/src/test/java/in/demo/filing/organisation/MatterTest.java)

1–16 ObjectMapper handles JSON. Java utilities provide identifiers and request data. JUnit runs examples. Spring injects a full context, MockMvc, JDBC and programmatic transaction support. Static helpers build authenticated requests, CSRF tokens and assertions.

18–30 Enable MockMvc and inject its collaborators. A fresh code per test isolates fixtures. Define the collection, team, client and case paths once.

32–41 Attach test identity, CSRF, workspace header and encoded body. Assert the expected HTTP status, return raw text and extract a generated ID when needed.

43–51 Helpers create an owned firm and invite then activate a clerk. Return the grant ID for revocation.

53–64 Create two firms and two clerks. Create two namesakes and require distinct IDs. Build one valid intake and reject reuse of its client in the other tenant.

65–72 Create a matter. Check the unassigned clerk and different firm cannot read it. Verify list filtering, assign the second clerk, rename the client and verify the original snapshot.

73–85 Reject an unauthorised close, accept the lead’s close and reject stale reopening. Remove the lead and verify denial. Recover via the restricted queue. Version four reflects close, offboarding and transfer. Reopen, check authorship, rejoin and ensure no old access.

87–99 Query an ID without an explicit tenant predicate. Assert absent scope hides it, matching scope exposes it and another scope hides it again.

100–108 Start a new transaction. Write a valid row then deliberately violate tenant policy. Require an SQL exception and confirm rollback and cleared context.

110–118 Replay an identical keyed create twice and require one row. Reject a changed name using the same key.

120–136 Start two worker threads with a bounded barrier. Submit the same owner and key. Compare both returned bodies, close the executor and confirm one database row.

```java
package in.demo.filing.organisation;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.transaction.support.TransactionTemplate;
import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
class MatterTest {
    @Autowired MockMvc http;
    @Autowired ObjectMapper json;
    @Autowired JdbcTemplate db;
    @Autowired TransactionTemplate tx;
    @Autowired Scope scope;
    final String code = "f" + UUID.randomUUID().toString().substring(0, 10);
    final String root = "/v1/organisations";
    final String team = root + "/" + code + "/members";
    final String clients = "/v1/clients";
    final String cases = "/v1/matters";

    String call(MockHttpServletRequestBuilder req, String actor, String tenant, Object body, int expected) throws Exception {
        var response = http.perform(req.with(user(actor)).with(csrf()).header("X-Firm", tenant)
            .contentType("application/json").content(json.writeValueAsBytes(body)))
            .andExpect(status().is(expected)).andReturn().getResponse();
        return response.getContentAsString();
    }

    String id(String response) throws Exception {
        return json.readTree(response).get("id").asText();
    }

    void firm(String name) throws Exception {
        call(post(root), "owner", name, Map.of("code", name, "name", "Example"), 201);
    }

    String join(String actor) throws Exception {
        String grant = id(call(post(team), "owner", code, Map.of("user", actor, "role", "CLERK"), 200));
        call(post(team + "/" + grant + "/accept"), actor, code, null, 200);
        return grant;
    }

    @Test
    void boundariesAndSuccession() throws Exception {
        firm(code);
        String other = code + "x";
        firm(other);
        String grant = join("first");
        join("second");
        String client = id(call(post(clients), "first", code, Map.of("name", "Alex"), 201));
        assertNotEquals(client, id(call(post(clients), "first", code, Map.of("name", "Alex"), 201)));
        var intake = Map.of("clientId", client, "title", "Petition", "profileId", "demo",
            "filingType", "NEW", "parties", List.of(Map.of("name", "Alex")));
        call(post(cases), "owner", other, intake, 404);
        String matter = id(call(post(cases), "first", code, intake, 201));
        String path = cases + "/" + matter;
        call(get(path), "second", code, null, 404);
        call(get(path), "owner", other, null, 404);
        assertFalse(call(get(cases), "second", code, null, 200).contains(matter));
        call(post(path + "/assignments"), "first", code, Map.of("user", "second"), 200);
        call(put(clients + "/" + client), "first", code, Map.of("name", "Changed", "version", 1), 200);
        assertEquals("Alex", json.readTree(call(get(path), "second", code, null, 200)).get("client_name").asText());
        var close = Map.of("status", "CLOSED", "version", 1);
        call(put(path), "second", code, close, 404);
        call(put(path), "first", code, close, 200);
        call(put(path), "first", code, Map.of("status", "OPEN", "version", 1), 409);
        call(delete(team + "/" + grant), "owner", code, null, 200);
        call(get(path), "first", code, null, 404);
        assertTrue(call(get(cases + "/unassigned"), "owner", code, null, 200).contains(matter));
        call(post(path + "/assignments"), "owner", code, Map.of("user", "second", "lead", true), 200);
        String reopened = call(put(path), "second", code, Map.of("status", "OPEN", "version", 4), 200);
        assertEquals("first", json.readTree(reopened).get("author").asText());
        join("first");
        call(get(path), "first", code, null, 404);
    }

    @Test
    void rowPolicyAndRollback() throws Exception {
        firm(code);
        firm(code + "x");
        String client = id(call(post(clients), "owner", code, Map.of("name", "Scoped"), 201));
        String count = "select count(*) from client where id=?::uuid";
        tx.executeWithoutResult(s -> {
            assertEquals(0, db.queryForObject(count, Integer.class, client));
            scope.bind(code);
            assertEquals(1, db.queryForObject(count, Integer.class, client));
            scope.bind(code + "x");
            assertEquals(0, db.queryForObject(count, Integer.class, client));
        });
        assertThrows(org.springframework.dao.DataAccessException.class, () -> tx.executeWithoutResult(s -> {
            UUID firm = scope.bind(code);
            db.update("insert into client(firm_id,name) values (?,?)", firm, "Rollback");
            scope.bind(code + "x");
            db.update("insert into client(firm_id,name) values (?,?)", firm, "Forbidden");
        }));
        assertFalse(call(get(clients), "owner", code, null, 200).contains("Rollback"));
        assertEquals(0, db.queryForObject(count, Integer.class, client));
    }

    @Test
    void onboardingReplay() throws Exception {
        String key = UUID.randomUUID().toString();
        var body = Map.of("code", code, "name", "Example");
        for (int i = 0; i < 2; i++)
            call(post(root).header("Idempotency-Key", key), "owner", code, body, 201);
        call(post(root).header("Idempotency-Key", key), "owner", code, Map.of("code", code, "name", "Other"), 409);
        assertEquals(1, db.queryForObject("select count(*) from firm where code=?", Integer.class, code));
    }

    @Test
    void concurrentReplay() throws Exception {
        String key = UUID.randomUUID().toString();
        var body = Map.of("code", code, "name", "Example");
        var start = new java.util.concurrent.CyclicBarrier(2);
        try (var workers = java.util.concurrent.Executors.newFixedThreadPool(2)) {
            java.util.concurrent.Callable<String> create = () -> {
                start.await(10, java.util.concurrent.TimeUnit.SECONDS);
                return call(post(root).header("Idempotency-Key", key), "owner", code, body, 201);
            };
            var first = workers.submit(create);
            var second = workers.submit(create);
            assertEquals(first.get(), second.get());
        }
        assertEquals(1, db.queryForObject("select count(*) from firm where code=?", Integer.class, code));
    }
}
```

## [services/filing-core/src/test/java/in/demo/filing/organisation/MemoryFirmRepository.java](../services/filing-core/src/test/java/in/demo/filing/organisation/MemoryFirmRepository.java)

Moved to test sources only. Remove Spring discovery so this cannot be selected at runtime. Accept the expanded interface parameters for the existing insertion race fixture. Replay returns empty since this fixture exercises only putIfAbsent. PostgreSQL tests cover real key reuse and filtering.

```java
package in.demo.filing.organisation;

import java.util.List;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

public class MemoryFirmRepository implements FirmRepository {
    private final ConcurrentHashMap<String, Firm> rows = new ConcurrentHashMap<>();

    public Optional<Firm> find(String code) {
        return Optional.ofNullable(rows.get(code));
    }

    public List<Firm> all(String user) {
        return List.copyOf(rows.values());
    }

    public boolean insert(Firm firm, java.util.UUID key) {
        return rows.putIfAbsent(firm.code(), firm) == null;
    }

    public Optional<Firm> replay(Firm firm, java.util.UUID key) { return Optional.empty(); }

    public boolean replace(Firm before, Firm after) {
        return rows.replace(before.code(), before, after);
    }
}
```

## [tests/membership.py](../tests/membership.py)

After acceptance select the same firm in the second window. Add a client and fill title and party fields in the first window. Wait for the new case. Load the second directory and assert the title is absent. Assign that user and wait for controls to return. Reload the second list and require visibility. Close and reopen as lead. Switch codes, check old text vanished, restore the code and continue the existing revoke, refresh and logout checks. Each wait is tied to the UI state required by the next action.

```py
import os
import secrets

from playwright.sync_api import sync_playwright

with sync_playwright() as p:
    b = p.chromium.launch(executable_path=os.getenv("CHROMIUM_PATH"))

    def signup():
        a = b.new_page(viewport={"width": 390, "height": 850})
        a.set_default_timeout(15000)
        a.goto("http://127.0.0.1:5173/")
        a.get_by_text("Sign in or register").click()
        a.get_by_text("Register", exact=True).click()
        n = "user" + secrets.token_hex(5)
        pw = secrets.token_urlsafe(20)
        for key, value in [
            ("firstName", "Test"),
            ("lastName", "Example"),
            ("email", n + "@example.org"),
            ("username", n),
            ("password", pw),
            ("password-confirm", pw),
        ]:
            a.locator('[name="' + key + '"]').fill(value)
        a.locator("input[type=submit],button[type=submit]").first.click()
        a.get_by_text("Your user ID", exact=False).wait_for()
        assert a.evaluate("document.documentElement.scrollWidth<=innerWidth")
        print("OIDC OK")
        return a

    a = signup()
    c = signup()
    uid = c.get_by_text("Your user ID").inner_text().split()[-1]
    firm = "demo" + secrets.token_hex(3)
    a.get_by_label("Workspace code").fill(firm)
    a.get_by_label("Firm name").fill("Sample Chambers")
    a.get_by_text("Create firm").click()
    a.get_by_text("Saved.").wait_for()
    for page in [a, c]:
        page.get_by_label("Firm code").fill(firm)
    a.get_by_label("Recipient user ID").fill(uid)
    a.get_by_text("Invite", exact=True).click()
    invite = a.locator("article").inner_text().split("Invitation ID ")[1].split()[0]
    assert "Sample Chambers" not in c.locator("body").inner_text()
    c.get_by_label("Invitation ID").fill(invite)
    c.get_by_text("Accept invitation").click()
    c.get_by_text("Sample Chambers", exact=False).wait_for()
    assert c.get_by_text("Edit", exact=True).count() == 0
    assert (
        c.request.post("http://127.0.0.1:5173/v1/organisations", data={}).status == 403
    )
    c.get_by_label("Firm code").fill(firm)
    a.get_by_label("Client name").fill("Example Client")
    a.get_by_text("Add client").click()
    a.get_by_label("Case title").fill("Example petition")
    a.get_by_label("Party name").fill("Example Client")
    a.get_by_text("Create case").click()
    a.get_by_text("Example petition").wait_for()
    c.get_by_text("Load cases").click()
    c.get_by_text("Case list refreshed.").wait_for()
    assert "Example petition" not in c.locator("body").inner_text()
    a.get_by_label("Member ID", exact=True).fill(uid)
    a.get_by_text("Assign member").click()
    a.get_by_text("Close case").wait_for()
    c.get_by_text("Load cases").click()
    c.get_by_text("Example petition").wait_for()
    a.get_by_text("Close case").click()
    a.get_by_text("Reopen case").click()
    a.get_by_text("Close case").wait_for()
    a.get_by_label("Firm code").fill(firm + "x")
    assert "Example petition" not in a.locator("body").inner_text()
    a.get_by_label("Firm code").fill(firm)
    print("PASS scoped case, assignment, close, reopen and switch")
    a.get_by_text("View team").click()
    a.get_by_text("Active", exact=True).wait_for()
    a.get_by_text("Revoke").click()
    a.locator("article").wait_for(state="detached")
    assert c.request.get("http://127.0.0.1:5173/v1/organisations/" + firm).status == 404
    c.reload()
    c.get_by_text("Directory refreshed.").wait_for()
    assert "Sample Chambers" not in c.locator("body").inner_text()
    c.get_by_text("End app session").click()
    c.get_by_text("Sign in or register").wait_for()
    assert c.request.get("http://127.0.0.1:5173/v1/me").status == 401
    print("PASS create invite accept revoke logout")
```
