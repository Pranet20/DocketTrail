# Session 3 • complete implementation files

Line references count from one inside each listing. Adjacent lines share notes where they form one statement. Unchanged sections are covered in [Session 2](../docs/Session-2.html). [Design and execution](Session-3.md).

## [apps/web/src/Firms.tsx](../apps/web/src/Firms.tsx)

3 Add owner to the firm type for conditional rendering. 6 Export request and accept an optional CSRF value. 9 Leave reads unchanged and attach JSON type and token for writes. 16 Avoid parsing an empty logout response. 19 Destructure typed props. 29–30 Pass CSRF on both update and creation. 64 Show Edit only to owners. The API independently rejects unauthorised edits. Other lines retain the Session 2 behaviour.

```tsx
import { useEffect, useState } from "react";

type Firm = { owner: string; code: string; name: string; archived: boolean; version: number };
const url = "/v1/organisations";

export async function request(path: string, method = "GET", body?: object, csrf = "") {
  const result = await fetch(path, {
    method, signal: AbortSignal.timeout(8000),
    headers: method === "GET" ? {} : { "Content-Type": "application/json", "X-CSRF-TOKEN": csrf },
    body: JSON.stringify(body),
  });
  if (!result.ok) {
    const problem = await result.json().catch(() => null);
    throw new Error(problem?.detail ?? "Request failed. Refresh before retrying.");
  }
  return result.status === 204 ? null : result.json();
}

export function Firms({ csrf, id }: { csrf: string; id: string }) {
  const [rows, setRows] = useState<Firm[]>([]);
  const [edit, setEdit] = useState<Firm | null>(null);
  const [busy, setBusy] = useState(true);
  const [message, setMessage] = useState("");

  async function sync(change?: {code: string; name: string; archived: boolean}) {
    setBusy(true);
    try {
      if (change) {
        if (edit) await request(url + "/" + edit.code, "PUT", { ...change, version: edit.version }, csrf);
        else await request(url, "POST", { code: change.code, name: change.name }, csrf);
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
      <p>Use fictional data. Restarting Java clears every firm.</p>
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

1–5 React hooks drive effects and state. Import the existing request helper and directory. Account and Grant describe session and team JSON. Null expiry represents active membership.

7–12 Export the component. State pairs hold account, feedback, grants, current workspace code and in-flight flag. Missing account starts the sign-in path.

13–16 Fetch once on mount. Store a successful account, otherwise show the sign-in link. This error path also catches network failures.

17–18 Capture a defined account for async closures. Encode the workspace as one URL component.

20–23 One async handler shares busy state and error handling. Optional form and record ID fit different actions. Clear stale rows first.

24–29 Send logout or encode the entered invitation ID for acceptance. Both POST with CSRF and reload on success to discard stale account or directory state.

30–35 Invite sends recipient and role. Revoke addresses the grant ID. All remaining actions including list read the latest server snapshot and announce completion.

36–41 Narrow unknown errors to Error for a useful message. Finally re-enable controls even if a request failed.

43–49 Display account subject, offer local logout, spread the two account properties into Firms and explain the manual exchange.

50–52 Disable the fieldset during requests. Clear previous results when code changes. Require a code before listing.

53–56 Prevent browser form navigation, read the current form synchronously, require the invitation ID and submit acceptance.

57–61 A second form captures the subject and one permitted role. Clerk is first. Server rechecks every selection.

62–66 Render keyed articles so React tracks each grant. Show recipient, role and expiry or active label. Pass the exact ID to revoke.

67–70 Close controls and announce feedback through a live status region. Suppress the initial checking text once signed in.

```tsx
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
  </section>;
}
```

## [apps/web/src/main.tsx](../apps/web/src/main.tsx)

Replace the direct Firms import and render site with Workspace. A successful status check now opens the account gate before loading firms. The status timeout and connection checks remain unchanged.

```tsx
import { useEffect, useState } from "react";
import { createRoot } from "react-dom/client";
import "./style.css";
import { Workspace } from "./Workspace";

type Connection = "Checking" | "Connected" | "Unavailable";

function App() {
  const [connection, setConnection] = useState<Connection>("Checking");
  const [attempt, setAttempt] = useState(0);

  useEffect(() => {
    const controller = new AbortController();
    const timer = setTimeout(() => controller.abort(), 5000);
    let active = true;

    async function check() {
      setConnection("Checking");
      try {
        const response = await fetch("/v1/system/status", {
          signal: controller.signal,
          cache: "no-store",
        });
        if (!response.ok) throw new Error("Status request failed");
        const data: unknown = await response.json();
        if (typeof data !== "object" || data === null ||
            !("status" in data && data.status === "UP") ||
            !("mode" in data && data.mode === "SIMULATION") ||
            !("service" in data && data.service === "filing-core")) {
          throw new Error("Unexpected status response");
        }
        if (active) setConnection("Connected");
      } catch {
        if (active) setConnection("Unavailable");
      } finally {
        clearTimeout(timer);
      }
    }

    void check();
    return () => {
      active = false;
      controller.abort();
      clearTimeout(timer);
    };
  }, [attempt]);

  return (
    <main>
      <header>DocketTrail &nbsp; / &nbsp; LOCAL DEMO</header>
      <h1>Workspace connection</h1>
      <p role="status" className={connection}>{connection}</p>
      <p>{connection === "Connected"
        ? "filing-core · SIMULATION"
        : connection === "Checking"
          ? "Contacting the local Java service…"
          : "Check that Spring Boot is running on port 8080, then retry."}</p>
      <button disabled={connection === "Checking"} onClick={() => setAttempt(n => n + 1)}>
        Check connection
      </button>
      {connection === "Connected" && <Workspace />}
      <footer>Last check only · No live court connection</footer>
    </main>
  );
}

createRoot(document.getElementById("root")!).render(<App />);
```

## [apps/web/src/style.css](../apps/web/src/style.css)

The new fieldset rule permits shrinking below intrinsic content width, resets browser margins and adds a thin boundary to group team controls.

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
```

## [apps/web/vite.config.js](../apps/web/vite.config.js)

Keep loopback and strict port. Match API, login initiation, callback and logout using an anchored expression. Proxy to Spring on 8080 and preserve the original host so cookies and redirects use the frontend origin.

```js
export default {
  server: {
    host: "127.0.0.1",
    strictPort: true,
    proxy: { "^/(v1/|oauth2/|login/|logout$)": { target: "http://127.0.0.1:8080", changeOrigin: false } }
  }
}
```

## [infra/docket-realm.json](../infra/docket-realm.json)

2–5 Name and enable a disposable realm, allow self-registration and declare the clients array. 6–9 Match the Spring identifier, use a public client, enable code flow and disable direct password grants. 10 Permit exactly one callback. 11 Require S256 PKCE for code redemption. Closing brackets end the client and realm.

```json
{
  "realm": "docket",
  "enabled": true,
  "registrationAllowed": true,
  "clients": [{
    "clientId": "docket-web",
    "publicClient": true,
    "standardFlowEnabled": true,
    "directAccessGrantsEnabled": false,
    "redirectUris": ["http://127.0.0.1:5173/login/oauth2/code/keycloak"],
    "attributes": {"pkce.code.challenge.method": "S256"}
  }]
}
```

## [services/filing-core/pom.xml](../services/filing-core/pom.xml)

The first new dependency uses Spring Boot's managed OAuth client starter to supply security, client and token processing. The second uses Spring Security test support for mock users, request users and CSRF. Test scope excludes fixtures from runtime. Parent dependency management supplies versions.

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

## [services/filing-core/src/main/java/in/demo/filing/organisation/Access.java](../services/filing-core/src/main/java/in/demo/filing/organisation/Access.java)

1–11 The organisation package keeps account helpers local. ObjectProvider delays optional client lookup. Context provides Configuration and Bean, HttpSecurity builds rules, ClientRegistrationRepository supplies providers and SecurityFilterChain handles servlet requests. CsrfToken exposes the request token. MVC annotations route HTTP. Principal carries authenticated identity and Map becomes JSON.

13–16 Configuration registers the class. Bean asks Spring to construct a single chain using injected dependencies. Propagating setup errors prevents partial startup.

17–19 Only install login when a client exists. Send success to the UI regardless of saved requests and failures back with a query marker.

20–22 Order matters. Permit the status route before requiring a session everywhere else.

23–25 Return 401 for unauthenticated access so fetch receives a status. Logout returns empty 204 after Spring invalidation. Build finalises filters with CSRF enabled.

29–33 RestController serialises Account responses. GetMapping exposes the session. MVC supplies principal and CSRF objects, then Map.of sends only subject and token.

```java
package in.demo.filing.organisation;

import org.springframework.beans.factory.ObjectProvider;
import org.springframework.context.annotation.*;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.oauth2.client.registration.ClientRegistrationRepository;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.csrf.CsrfToken;
import org.springframework.web.bind.annotation.*;
import java.security.Principal;
import java.util.Map;

@Configuration
class Access {
    @Bean
    SecurityFilterChain chain(HttpSecurity http, ObjectProvider<ClientRegistrationRepository> clients) throws Exception {
        if (clients.getIfAvailable() != null) {
            http.oauth2Login(login -> login.defaultSuccessUrl("/", true).failureUrl("/?login=failed"));
        }
        return http.authorizeHttpRequests(rules -> rules
                .requestMatchers("/v1/system/status").permitAll()
                .anyRequest().authenticated())
            .exceptionHandling(errors -> errors.authenticationEntryPoint((req, res, ex) -> res.setStatus(401)))
            .logout(logout -> logout.logoutSuccessHandler((req, res, auth) -> res.setStatus(204)))
            .build();
    }
}

@RestController
class Account {
    @GetMapping("/v1/me")
    Map<String, String> me(Principal user, CsrfToken csrf) {
        return Map.of("id", user.getName(), "csrf", csrf.getToken());
    }
}
```

## [services/filing-core/src/main/java/in/demo/filing/organisation/FirmController.java](../services/filing-core/src/main/java/in/demo/filing/organisation/FirmController.java)

1–11 Principal comes from the filter chain. URI creates Location. Util covers List, UUID and NoSuchElementException. ResponseEntity controls HTTP status. MVC annotations bind the collection path and serialise results.

12–21 Create and Edit keep owner out of input. Spring injects one FirmService and Team through the constructor. Final references keep dependencies stable.

23–26 GET sorts through the existing service and retains only visible firms. Synchronized serialises HTTP operations on the singleton.

29–34 Bind the route code, fetch the firm, hide inaccessible rows behind the same missing-firm error and return permitted details.

36–40 POST reads JSON and derives owner from the principal. Return 201, resource URI and created body.

42–46 PUT checks ownership before forwarding the name, archive flag and version to the existing stale-write guard.

48–53 Invite accepts only user and role. GET members passes a scoped firm and caller to the management check.

55–58 POST binds path and payload separately. The policy decides if the requested grant is allowed.

60–63 Match UUID from the route. Fetch directly because an invitee lacks membership until accept verifies subject and ID.

65–68 DELETE resolves the scoped firm and delegates revocation. The returned record is a snapshot.

```java
package in.demo.filing.organisation;

import java.net.URI;
import java.security.Principal;
import java.util.*;

import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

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
    public synchronized List<Firm> list(Principal actor) {
        return service.list().stream().filter(f -> team.role(f, actor.getName()) != null).toList();
    }

    @GetMapping("/{code}")
    public synchronized Firm get(Principal actor, @PathVariable("code") String code) {
        Firm firm = service.get(code);
        if (team.role(firm, actor.getName()) == null) throw new NoSuchElementException("Firm not found");
        return firm;
    }

    @PostMapping
    public synchronized ResponseEntity<Firm> create(Principal actor, @RequestBody Create input) {
        var result = service.create(input.code(), input.name(), actor.getName());
        return ResponseEntity.created(URI.create("/v1/organisations/" + result.code())).body(result);
    }

    @PutMapping("/{code}")
    public synchronized Firm edit(Principal actor, @PathVariable("code") String code, @RequestBody Edit input) {
        if (!get(actor, code).owner().equals(actor.getName())) throw new NoSuchElementException("Firm not found");
        return service.update(code, input.name(), input.archived(), input.version());
    }

    record Invite(String user, Team.Role role) {}

    @GetMapping("/{code}/members")
    synchronized List<Team.Grant> members(Principal actor, @PathVariable String code) {
        return team.list(get(actor, code), actor.getName());
    }

    @PostMapping("/{code}/members")
    synchronized Team.Grant invite(Principal actor, @PathVariable String code, @RequestBody Invite input) {
        return team.invite(get(actor, code), actor.getName(), input.user(), input.role());
    }

    @PostMapping("/{code}/members/{id}/accept")
    synchronized Team.Grant accept(Principal actor, @PathVariable String code, @PathVariable UUID id) {
        return team.accept(service.get(code), actor.getName(), id);
    }

    @DeleteMapping("/{code}/members/{id}")
    synchronized Team.Grant remove(Principal actor, @PathVariable String code, @PathVariable UUID id) {
        return team.remove(get(actor, code), actor.getName(), id);
    }
}
```

## [services/filing-core/src/main/java/in/demo/filing/organisation/FirmService.java](../services/filing-core/src/main/java/in/demo/filing/organisation/FirmService.java)

The create signature now takes owner from the authenticated controller. Firm construction passes that subject instead of a fixed literal. Code validation, name trimming, atomic insertion, conflict handling, sorting and versioned update follow Session 2 unchanged.

```java
package in.demo.filing.organisation;

import java.util.Comparator;
import java.util.List;
import java.util.NoSuchElementException;
import org.springframework.stereotype.Service;

@Service
public class FirmService {
    private final FirmRepository repository;

    public FirmService(FirmRepository repository) {
        this.repository = repository;
    }

    public List<Firm> list() {
        return repository.all().stream().sorted(Comparator.comparing(Firm::code)).toList();
    }

    public Firm get(String code) {
        return repository.find(code).orElseThrow(() -> new NoSuchElementException("Firm not found"));
    }

    public Firm create(String code, String name, String owner) {
        if (code == null || !code.matches("[a-z][a-z0-9-]{2,31}")) {
            throw new IllegalArgumentException("Use 3–32 lowercase letters, digits or hyphens, starting with a letter.");
        }
        var firm = new Firm(code, clean(name), owner, false, 1);
        if (!repository.insert(firm)) {
            throw new IllegalStateException("Code already exists. Refresh the directory.");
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

## [services/filing-core/src/main/java/in/demo/filing/organisation/Team.java](../services/filing-core/src/main/java/in/demo/filing/organisation/Team.java)

1–8 Time supplies Instant, Clock, Duration and InstantSource. Util supplies collections, UUID and lookup exceptions. Service creates a shared Spring component in the organisation package.

9–11 Enum limits role choices. Record stores recipient, role, inviter, deadline and unique invitation. A null deadline means active, avoiding contradictory flags.

14–18 Index first by firm and then subject. Final protects references. Use UTC in the default constructor and inject a controllable time source in tests.

20–21 Allocate a missing firm map lazily. Even a read can initialise an empty map.

24–27 Resolve the owner first so they can restore a firm. Read the subject's grant and require an active grant and unarchived firm. Null denies access.

30–31 Reject owner targets. Owners may manage all other roles. Admins can only manage lower roles. A null actor matches neither.

34–37 Resolve current authority and use the lowest management threshold. Deny via 404. Copy values to prevent later mutation of a response.

40–42 Separate actor from intended user. Bound identifier length and alphabet and require a role. Invalid input reaches FirmErrors as 400.

43–44 Enforce the target ceiling and reject archived firms or an invitation to the owner.

45–48 Read prior state and time once. Short-circuit active grants before touching a nullable expiry. An expired invite may be replaced.

49–51 Generate an unpredictable identifier and a 24-hour deadline. Store by subject and return the pending grant for manual delivery.

54–56 Look up the authenticated recipient inside this firm. Both a missing record and wrong identifier fail without activation.

57–59 Reject archive, replay, expiry including equality and lack of current issuer permission. State conflicts map to 409.

60–62 Preserve role, issuer and ID. Clear expiry and replace the old immutable value in one controller critical section.

65–68 Determine actor scope, search only a permitted snapshot by ID, fail on absence and check authority over that particular role.

69–72 Block archived changes, delete the subject, cancel just their outstanding invitations and return the removed snapshot.

```java
package in.demo.filing.organisation;

import java.time.*;
import java.util.*;
import org.springframework.stereotype.Service;

@Service
class Team {
    enum Role { OWNER, ADMIN, ADVOCATE, CLERK }
    record Grant(String user, Role role, String issuer, Instant expires, UUID id) {
        boolean active() { return expires == null; }
    }

    private final Map<String, Map<String, Grant>> teams = new HashMap<>();
    private final InstantSource clock;

    Team() { this(Clock.systemUTC()); }
    Team(InstantSource clock) { this.clock = clock; }

    private Map<String, Grant> rows(Firm firm) {
        return teams.computeIfAbsent(firm.code(), key -> new HashMap<>());
    }

    Role role(Firm firm, String user) {
        if (firm.owner().equals(user)) return Role.OWNER;
        Grant grant = rows(firm).get(user);
        return grant != null && grant.active() && !firm.archived() ? grant.role() : null;
    }

    private boolean manages(Role actor, Role target) {
        return target != Role.OWNER && (actor == Role.OWNER || actor == Role.ADMIN && target != Role.ADMIN);
    }

    List<Grant> list(Firm firm, String actor) {
        Role role = role(firm, actor);
        if (!manages(role, Role.CLERK)) throw new NoSuchElementException("Team unavailable");
        return List.copyOf(rows(firm).values());
    }

    Grant invite(Firm firm, String actor, String user, Role target) {
        if (user == null || !user.matches("[a-zA-Z0-9-]{1,80}") || target == null)
            throw new IllegalArgumentException("Supply a Keycloak user ID and role");
        if (!manages(role(firm, actor), target)) throw new NoSuchElementException("Team unavailable");
        if (firm.archived() || firm.owner().equals(user)) throw new IllegalStateException("Unavailable target");
        Grant old = rows(firm).get(user);
        Instant now = clock.instant();
        if (old != null && (old.active() || now.isBefore(old.expires())))
            throw new IllegalStateException("Already invited or active");
        Grant grant = new Grant(user, target, actor, now.plus(Duration.ofHours(24)), UUID.randomUUID());
        rows(firm).put(user, grant);
        return grant;
    }

    Grant accept(Firm firm, String actor, UUID id) {
        Grant grant = rows(firm).get(actor);
        if (grant == null || !grant.id().equals(id)) throw new NoSuchElementException("Invitation unavailable");
        if (firm.archived() || grant.active() || !clock.instant().isBefore(grant.expires())
                || !manages(role(firm, grant.issuer()), grant.role()))
            throw new IllegalStateException("Invitation no longer valid");
        Grant active = new Grant(actor, grant.role(), grant.issuer(), null, id);
        rows(firm).put(actor, active);
        return active;
    }

    Grant remove(Firm firm, String actor, UUID id) {
        Role role = role(firm, actor);
        Grant grant = list(firm, actor).stream().filter(g -> g.id().equals(id)).findFirst().orElseThrow();
        if (!manages(role, grant.role())) throw new NoSuchElementException("Grant unavailable");
        if (firm.archived()) throw new IllegalStateException("Archived firm");
        rows(firm).remove(grant.user());
        rows(firm).values().removeIf(g -> !g.active() && g.issuer().equals(grant.user()));
        return grant;
    }
}
```

## [services/filing-core/src/main/resources/application-keycloak.properties](../services/filing-core/src/main/resources/application-keycloak.properties)

1 Select the one trusted local realm for discovery. 2 Match its client ID. 3 Use a public client without embedded secret. 4 Request the code flow. 5 Pin the exact Vite callback with provider name substituted. 6 Request identity and basic profile scopes.

```properties
spring.security.oauth2.client.provider.keycloak.issuer-uri=http://127.0.0.1:8180/realms/docket
spring.security.oauth2.client.registration.keycloak.client-id=docket-web
spring.security.oauth2.client.registration.keycloak.client-authentication-method=none
spring.security.oauth2.client.registration.keycloak.authorization-grant-type=authorization_code
spring.security.oauth2.client.registration.keycloak.redirect-uri=http://127.0.0.1:5173/login/oauth2/code/{registrationId}
spring.security.oauth2.client.registration.keycloak.scope=openid,profile
```

## [services/filing-core/src/test/java/in/demo/filing/organisation/FirmTest.java](../services/filing-core/src/test/java/in/demo/filing/organisation/FirmTest.java)

1–17 Import time fixtures and missing-resource exceptions, Spring context and MockMvc wiring, mock users, CSRF and request builders, response matchers, enum constants, assertions and Mockito. IntStream drives the existing parallel insert test.

18–36 Invalid names fail before repository access. Supply an explicit owner to the updated method. The original race fixture still requires one successful insert.

37–46 Load the application and filter chain, inject MockMvc and keep a shared URL and JSON fixture. Anonymous reads must fail.

47–57 WithMockUser establishes the owner. Missing CSRF is rejected. An empty object fails validation. Creation trims whitespace and a duplicate conflicts.

58–72 Switch users to prove list filtering and direct denial. Check absence, archive, version increment, stale rejection and restore with the new version.

74–77 Mock the InstantSource interface, construct an isolated Team and supply an owner fixture.

79–86 Freeze time, invite an admin and check pending access is absent. Wrong subject fails. Correct acceptance grants admin.

87–92 Reject replay and peer elevation. Issue a clerk invitation then revoke its issuer. Both current role and outstanding invitation must disappear.

95–99 Return epoch at creation and exactly 86400 seconds later at acceptance. Expect a conflict on the boundary.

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
        assertThrows(IllegalArgumentException.class, () -> service.create("hyd", "  ", "owner"));
        verifyNoInteractions(repo);
    }

    @Test
    void singleWinner() {
        var repo = new MemoryFirmRepository();
        var firm = new Firm("hyd", "Demo", "demo-owner", false, 1);
        long winners = IntStream.range(0, 32).parallel().filter(i -> repo.insert(firm)).count();
        assertEquals(1, winners);
    }
}

@SpringBootTest
@AutoConfigureMockMvc
class FirmTest {
    @Autowired MockMvc http;
    final String url = "/v1/organisations";
    final String body = "{\"code\":\"hyd\",\"name\":\" Demo \"}";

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
        String item = url + "/hyd";
        http.perform(get(url).with(user("other"))).andExpect(content().string("[]"));
        http.perform(get(item).with(user("other"))).andExpect(status().isNotFound());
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

class TeamTest {
    InstantSource clock = mock(InstantSource.class);
    Team team = new Team(clock);
    Firm firm = new Firm("hyd", "Demo", "owner", false, 1);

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

## [tests/membership.py](../tests/membership.py)

1–7 OS selects an optional browser executable, secrets generates throwaway data and Playwright manages browser lifetime.

9–14 Make an isolated page and narrow viewport per signup. Set a 15 second wait, open the app, follow sign-in and select registration.

15–25 Randomise username and password, pair fictional names with a reserved example address, confirm password and fill matching fields by name.

26–30 Submit the first matching registration control, wait for authenticated UI, check initial horizontal overflow, report progress and return the page.

32–39 Create two independent profiles, read the second subject, randomise firm code, complete the owner form and await confirmation.

40–45 Select the same code in both windows, invite the recipient, extract the invitation ID and check the second page has no firm text yet.

46–52 Accept as recipient, wait for the firm, ensure Edit is hidden and directly assert that a missing CSRF token returns 403.

53–57 Reload owner grants, verify active, revoke and wait for row removal. Probe the firm immediately in the second session expecting 404.

58–64 Reload the directory and ensure the firm disappears. End the application session, confirm sign-in is offered and assert a direct account read returns 401 before printing success.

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
