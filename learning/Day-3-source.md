# Days 2–3 • implementation reader

[Workflow and verification](Day-3.md) · [Prior code](Day-2-source.md). Every changed code, test and configuration file is listed in full. Line ranges count from one in each listing. Adjacent statements with one purpose share a note. Previous lines in existing files retain their earlier explanations.

## [apps/web/src/Cases.tsx](../apps/web/src/Cases.tsx)

Import Filing as a child of the existing case list. Mount one instance only for each open matter. Pass the authenticated user ID, current firm, CSRF value and specific matter ID. Closing the matter or switching workspaces removes the corresponding component. The server still checks eligibility independently.

```tsx
import { Filing } from "./Filing";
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
        {m.status === "OPEN" && <Filing actor={id} code={code} csrf={csrf} matter={m.id} />}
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

## [apps/web/src/Filing.tsx](../apps/web/src/Filing.tsx)

1–9 Import React state. Describe server document metadata, packet history, optional return fields and current role. Props identify the actor for resume keys, the firm, the CSRF token and the case.

10–16 Keep the server snapshot, explicit order, status, busy state and notes independent. Construct the matter-specific base route once per render.

18–25 The request helper distinguishes binary chunks, JSON actions and reads. Include firm and CSRF headers. Quote the digest when supplied. Select the correct media type and send raw Blob bytes or a JSON encoding. Abort a stalled request after 90 seconds.

26–30 Decode structured errors when present. Otherwise expose the HTTP status and recovery hint. For ordinary calls parse the JSON result.

31–36 Convert a downloaded blob into a temporary object URL, set an attachment name, trigger the browser save action and release memory later.

38–50 Disable controls during work. Run an optional mutation before refreshing the list. Encode search input and update the server snapshot. Announce errors and always clear busy.

52–57 Extract the browser File, check size, hash its bytes using Web Crypto and format lowercase hex. Read the selected class.

58–62 Build a tab-local resume key from case, firm, name, category, digest and actor. Retain the same UUID after a failed request. Ask the server for the authoritative offset.

63–70 Slice the next MiB from that offset, display percent and replace progress with the response. Finalise when the expected total arrives. Keep the retry key on quarantine and discard it after other terminal results.

72–82 Native details keeps the drawer keyboard-operable. Display simulation scope. Disable the fieldset while busy. The search form prevents navigation and passes a query without mutating data.

83–94 Capture FormData before awaiting. Present the four supported categories and a required PDF chooser, show naming constraints and invoke resumable upload.

95–105 After loading, show release and role. Key revisions by UUID. Display progress and status. Ready files expose verified original downloads. Only eligible files can enter the index, and filenames already selected are disabled.

106–115 Render current order as a numbered list. Copy the array before swapping adjacent entries. Disable movement for the first position. Remove by UUID without deleting the stored version.

116–124 Display manual review topics, bind evidence and correction text to a bounded textarea, send the ordered IDs and resolution, then clear the completed note.

125–132 Render packet stages, IDs, ordered manifest, predecessor, defect location and simulator references. These values are React text nodes, not injected HTML.

133–144 Show the download and approval controls only for the advocate. Require evidence text before sending a digest-bound approval. The queue button appears for approved packets only when rehearsal is enabled. Announce results outside the disabled fieldset.

```tsx
import { useState } from "react";

type DocumentRow = { id: string; filename: string; kind: string; state: string; revision: number;
  pages: number; searchable: boolean; digest: string; author: string; received: number; total: number };
type Packet = { id: string; stage: string; digest: string; manifest: string; previous?: string;
  defect?: string; defect_page?: number; resolution?: string; receipt?: string; registration?: string };
type Desk = { documents: DocumentRow[]; packets: Packet[]; role: string; rehearsal: boolean; release: string };
type Props = { actor: string; code: string; csrf: string; matter: string };

export function Filing({ actor, code, csrf, matter }: Props) {
  const [desk, setDesk] = useState<Desk>();
  const [order, setOrder] = useState<DocumentRow[]>([]);
  const [message, setMessage] = useState("");
  const [busy, setBusy] = useState(false);
  const [notes, setNotes] = useState("");
  const base = "/v1/matters/" + matter + "/filing";

  async function api(path: string, data?: object, tag?: string, save?: string) {
    const chunk = data instanceof Blob;
    const response = await fetch(base + path, {
      method: chunk ? "PUT" : data ? "POST" : "GET",
      headers: { "X-Firm": code, "X-CSRF-TOKEN": csrf, ...(tag ? { "If-Match": '"' + tag + '"' } : {}),
        "Content-Type": chunk ? "application/octet-stream" : "application/json" },
      body: chunk ? data : JSON.stringify(data), signal: AbortSignal.timeout(90000)
    });
    if (!response.ok) {
      const problem = await response.json().catch(() => null);
      throw new Error(problem?.detail || "Request failed (" + response.status + "). Refresh and check permissions.");
    }
    if (!save) return response.json();
    const link = document.createElement("a");
    link.href = URL.createObjectURL(await response.blob());
    link.download = save;
    link.click();
    setTimeout(() => URL.revokeObjectURL(link.href), 30000);
  }

  async function run(work?: () => Promise<unknown>, query = "") {
    setBusy(true);
    setMessage("Working…");
    try {
      if (work) await work();
      setDesk(await api("?q=" + encodeURIComponent(query)));
      setMessage("Workspace refreshed.");
    } catch (error) {
      setMessage(error instanceof Error ? error.message : "Refresh and retry.");
    } finally {
      setBusy(false);
    }
  }

  async function upload(form: FormData) {
    const file = form.get("pdf") as File;
    if (!file.size || file.size > 25000000) throw new Error("Use a PDF up to 25 MB.");
    const hash = await crypto.subtle.digest("SHA-256", await file.arrayBuffer());
    const digest = Array.from(new Uint8Array(hash), x => x.toString(16).padStart(2, "0")).join("");
    const kind = String(form.get("kind"));
    const key = JSON.stringify([base, code, file.name, kind, digest, actor]);
    const id = sessionStorage.getItem(key) ?? crypto.randomUUID();
    sessionStorage.setItem(key, id);
    const path = "/uploads/" + id;
    let progress = await api("/uploads", { id, name: file.name, size: file.size, kind, digest });
    while (progress.received < file.size) {
      const offset = progress.received;
      setMessage("Uploading " + Math.floor(offset * 100 / file.size) + "%");
      progress = await api(path + "?offset=" + offset, file.slice(offset, offset + 1048576));
    }
    const result = await api(path + "/finish", {});
    if (result.state !== "QUARANTINED") sessionStorage.removeItem(key);
  }

  return <details className="filing">
    <summary>Documents and filing</summary>
    <p>Telangana civil writ simulation · No court connection</p>
    <fieldset disabled={busy}>
      <form onSubmit={e => {
        e.preventDefault();
        void run(undefined, String(new FormData(e.currentTarget).get("q")));
      }}>
        <label>Search names or PDF text<input name="q" /></label>
        <button>Load documents</button>
      </form>
      <form onSubmit={e => {
        e.preventDefault();
        const form = new FormData(e.currentTarget);
        void run(() => upload(form));
      }}>
        <label>Document class<select name="kind">
          {["PETITION","AFFIDAVIT","ANNEXURE","VAKALATNAMA"].map(k => <option key={k}>{k}</option>)}
        </select></label>
        <label>PDF file<input type="file" name="pdf" required accept=".pdf" /></label>
        <small>Use letters, digits, underscores or hyphens before .pdf. Select the same file again to resume.</small>
        <button>Upload or resume</button>
      </form>
      {desk && <>
        <p>{desk.release} · {desk.role}</p>
        {desk.documents.map(d => <div key={d.id}>
          <p>{d.filename} v{d.revision} · {d.kind} · {d.state} · {d.received}/{d.total} bytes</p>
          {d.state === "READY" && <>
            <button onClick={() => void run(() => api("/documents/" + d.id, undefined, undefined, d.filename))}>
              Original · {d.pages} pages</button>
            {d.searchable ? <button disabled={order.some(x => x.filename === d.filename)}
              onClick={() => setOrder([...order,d])}>Add to index</button> : <p>Manual review required. Assembly blocked.</p>}
          </>}
        </div>)}
        <h4>Master index</h4>
        <ol>{order.map((d,i) => <li key={d.id}>{d.filename} v{d.revision}
          <button disabled={!i} onClick={() => {
            const copy = [...order];
            [copy[i-1],copy[i]] = [copy[i],copy[i-1]];
            setOrder(copy);
          }}>Move up</button>
          <button onClick={() => setOrder(order.filter(x => x.id !== d.id))}>Remove</button>
        </li>)}</ol>
        <p>Include a petition, affidavit and annexure. Check signature evidence, typography, accessibility,
          handwriting, attachments and respondent notices manually.</p>
        <label>Review evidence or correction explanation
          <textarea value={notes} onChange={e => setNotes(e.target.value)} maxLength={1000} />
        </label>
        <button disabled={!order.length} onClick={() => void run(async () => {
          await api("/packets", { order: order.map(x => x.id), resolution: notes });
          setNotes("");
        })}>Assemble review PDF</button>
        {desk.packets.map(p => <article key={p.id}>
          <h4>{p.stage} · Simulation</h4>
          <p>Packet {p.id} · Matter {matter}</p>
          <pre>{p.manifest}</pre>
          {p.previous && <p>Replaces {p.previous} · {p.resolution}</p>}
          {p.defect && <p>Page {p.defect_page} · {p.defect}</p>}
          <p>{p.receipt} {p.registration}</p>
          {desk.role === "ADVOCATE" && <>
            <button onClick={() => void run(() => api("/packets/" + p.id, undefined, undefined,
              "SIMULATION-" + p.id + ".pdf"))}>Download review PDF</button>
            {p.stage === "REVIEW" && <button disabled={!notes.trim()} onClick={() => void run(() =>
              api("/packets/" + p.id + "/approve", { note: notes }, p.digest))}>Approve reviewed revision</button>}
            {p.stage === "APPROVED" && desk.rehearsal && <button onClick={() => void run(() =>
              api("/packets/" + p.id + "/rehearse", {}, p.digest))}>Queue zero-fee simulation</button>}
          </>}
        </article>)}
      </>}
    </fieldset>
    <p role="status">{message}</p>
  </details>;
}
```

## [apps/web/src/Registry.tsx](../apps/web/src/Registry.tsx)

1–5 Initialise an independent form with busy and result state. Only a CSRF token enters through props.

6–12 Clear stale feedback, encode both UUID path segments and decide whether the selected operation is a PDF read.

13–19 Use GET for inspection and POST for decisions. Supply the code, CSRF and JSON content type. Convert the page to a number and bound the network wait.

20–29 Reject failures with a scoped message. For a PDF create a temporary download link and release its URL. Otherwise format the response as readable JSON.

30–34 Catch thrown errors and re-enable controls even after cancellation.

35–42 Use a labelled disclosure panel. Prevent native navigation, inspect the clicked submit button and pass its action and form fields together.

43–54 Require workspace, matter and packet identifiers. Expose separate receive, inspect, return and register buttons. The return page and reason are validated on the server for that action.

55–58 Show the response in a wrapping preformatted live region and close the component.

```tsx
import { useState } from "react";

export function Registry({ csrf }: { csrf: string }) {
  const [busy, setBusy] = useState(false);
  const [result, setResult] = useState("");
  async function decide(form: FormData, action: string) {
    setBusy(true);
    setResult("");
    try {
      const matter = encodeURIComponent(String(form.get("matter")));
      const packet = encodeURIComponent(String(form.get("packet")));
      const route = "/v1/matters/" + matter + "/filing/packets/" + packet + "/registry";
      const read = action === "PDF";
      const response = await fetch(route, {
        method: read ? "GET" : "POST",
        headers: { "X-Firm": String(form.get("firm")), "X-CSRF-TOKEN": csrf, "Content-Type": "application/json" },
        body: read ? undefined : JSON.stringify({ action, note: form.get("reason"), page: Number(form.get("page")) }),
        signal: AbortSignal.timeout(30000)
      });
      if (!response.ok) throw new Error("Review unavailable. Check identity, stage and inputs (" + response.status + ").");
      if (read) {
        const link = document.createElement("a");
        link.href = URL.createObjectURL(await response.blob());
        link.download = "SIM-REVIEW-" + packet + ".pdf";
        link.click();
        setTimeout(() => URL.revokeObjectURL(link.href), 30000);
        setResult("Review copy downloaded.");
      } else setResult(JSON.stringify(await response.json(), null, 2));
    } catch (error) {
      setResult(error instanceof Error ? error.message : "Review failed");
    } finally {
      setBusy(false);
    }
  }
  return <details className="filing">
    <summary>Registry simulator · independent reviewer</summary>
    <p>Local exercise only. Receive the queued attempt, inspect its PDF and record one decision.</p>
    <form onSubmit={e => {
      e.preventDefault();
      const button = (e.nativeEvent as SubmitEvent).submitter as HTMLButtonElement | null;
      if (button) void decide(new FormData(e.currentTarget), button.value);
    }}>
      <fieldset disabled={busy}>
        <label>Review workspace<input required name="firm" /></label>
        <label>Matter UUID<input required name="matter" /></label>
        <label>Packet UUID<input required name="packet" /></label>
        <button value="RECEIVE">Receive attempt</button>
        <button value="PDF">Inspect PDF</button>
        <label>Defect page<input type="number" min="1" name="page" /></label>
        <label>Return reason<textarea name="reason" maxLength={1000} /></label>
        <button value="RETURN">Return for correction</button>
        <button value="REGISTER">Register in simulator</button>
      </fieldset>
    </form>
    <pre role="status">{result}</pre>
  </details>;
}
```

## [apps/web/src/Workspace.tsx](../apps/web/src/Workspace.tsx)

Import Registry and render it after the firm directory. Give it the authenticated CSRF token. It does not use a selected team member identity because the reviewer must be independent. The visible form does not confer permission.

```tsx
import { Registry } from "./Registry";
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
    <Registry csrf={me.csrf} />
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

The first rule makes the native disclosure control prominent and clickable. The second keeps long hashes and manifests inside narrow viewports. The third sizes textareas to the available area and gives notes vertical space. The fourth separates compact action buttons. The final rule visually divides historical attempts.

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
.filing summary { color: #08695f; cursor: pointer; font-weight: 700; padding: .7rem 0; }
.filing pre { white-space: pre-wrap; overflow-wrap: anywhere; }
.filing textarea { box-sizing: border-box; width: 100%; min-height: 5rem; }
.filing button { margin: .25rem; padding: .45rem .65rem; }
.filing article { border-top: 1px solid #b7ccd4; }
```

## [services/filing-core/pom.xml](../services/filing-core/pom.xml)

Two dependency entries tell Maven to fetch Apache PDFBox 3.0.7 for PDF reading, text extraction, outline generation and merging, and io.minio 8.5.17 for the S3-compatible client. Group identifies publisher, artifact identifies library, explicit version fixes the direct dependency. These run in the application. Earlier JDBC, Flyway, identity, web and test entries are explained in the Day 2 and Session 3 guides.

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
      <groupId>org.apache.pdfbox</groupId>
      <artifactId>pdfbox</artifactId>
      <version>3.0.7</version>
    </dependency>
    <dependency>
      <groupId>io.minio</groupId>
      <artifactId>minio</artifactId>
      <version>8.5.17</version>
    </dependency>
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

## [services/filing-core/src/main/java/in/demo/filing/organisation/Filing.java](../services/filing-core/src/main/java/in/demo/filing/organisation/Filing.java)

1–12 Package access permits reuse of case checks. IOException handles chunk and parser failures. UTF-8 fixes the manifest byte encoding. Principal comes from Spring Security. Java utilities supply UUIDs and collections. Spring supplies values, HTTP responses, JDBC, transactions, request binding and explicit status errors.

14–17 Expose JSON and PDF endpoints beneath a matter. Spring wraps mapped operations in transactions so the existing lock and tenant setting span each request.

18–22 Start describes an upload reservation. Build captures ordered revision identifiers and resolution. Decision reuses note and page fields for explicit endpoints. Context holds trusted scope, subject, matter version and role. RELEASE names this exercise policy.

23–41 Keep case access, database, scope, role lookup and storage dependencies final. Inject the reviewer subject and a default-off exercise flag. The constructor stores these inputs without doing network IO.

43–51 Resolve firm access and individual assignment before reading documents. Require an open matter and the supported profile and intake type. Return tenant, case, actor, current version and current role for subsequent checks.

53–59 A small helper runs a bound query, returns the first result or throws a missing-record exception. File lookup supplies all three key components so UUID knowledge alone is insufficient.

61–64 Block every non-ready row before passing local bytes, optional key and checksum to the storage adapter.

66–71 Bind workspace, matter, session and optional search. Establish access before reading data. Bound the query length to 100.

72–78 Return processing metadata without raw bytes. Complete external files report total size even if staging bytes were cleared. Empty search shows all states. A nonempty query searches only ready rows by literal case-insensitive filename or PostgreSQL text vector. Order by family and newest revision.

79–85 Select timeline metadata, never packet bytes. Order newest first. Return documents, packet history, current role, rehearsal configuration and release in one response.

87–94 Start an upload only after actor resolution. Require ID, name, supported extension, length, positive declared size, lowercase SHA-256 and a known class. Return a client error for invalid input.

95–101 Look up an existing scoped ID. A retry must match filename, class, size, checksum and authenticated author. A mismatch cannot replace the prior upload.

102–110 For a new ID insert a revision number one beyond the largest for that filename. The firm lock serialises reservations. Bind identity and payload, record the start event and return the durable offset for either branch.

112–117 Read state and offset. A ready document may have moved to object storage, so use its declared length.

119–125 Restrict the PUT content type. Bind offset separately. Read at most one byte above 1 MiB to recognise oversize requests without reading an unbounded body. Reject empty chunks.

126–132 Concatenate only for the correct actor, firm, matter, ID and UPLOADING state. Require exact current offset and room for the new bytes. A stale replay cannot duplicate data. Return progress.

134–142 Recheck assignment and ownership, let finished attempts replay safely and refuse incomplete uploads.

143–148 Compare server digest before invoking the scanner. Only CLEAN reaches PDFBox. Structural IO or argument errors become rejected input.

149–159 Generate an object key from trusted scope, UUID and digest. Keep either local bytes or a storage reference. Record page data and extracted text and mark ready. Supersede unsent reviews and approvals in that matter. Already queued packets retain their immutable payloads.

161–166 Store other outcomes, audit the resulting state and return progress even for rejection or quarantine. Clients must inspect state rather than relying solely on HTTP success.

168–178 Set PDF media type, no-store caching and attachment disposition. Fetch the authorised original through the same readiness and digest checks. Validated ASCII names avoid arbitrary response header content.

180–184 Require a bounded nonempty reason and strip outer whitespace for audit and correction fields.

186–191 Build from an explicit ordered list. The cap of 30 entries keeps the fixed-height master index on one page.

192–202 Find the newest dispatched or returned attempt. An outstanding or registered attempt blocks another submission. A return supplies the predecessor ID and requires resolution text.

203–208 Initialise ordered PDF inputs, filename and class sets and a manifest beginning with profile, matter and version. Track cumulative input size with a long. Source pages start at 2 because page 1 is the index.

209–216 Load each exact version in scope. Refuse a second version of the same filename and block unreviewable content before merging. Accumulate selected size.

217–225 Enforce the input quota. Build a readable class, filename and revision label. Compute inclusive page ranges and append exact source identifiers and hashes. Advance the next page, record the class and obtain verified bytes.

226–232 Check required exercise classes. Reject an identical returned manifest. Assemble the PDF. Hash the UTF-8 manifest and output digest together. Generate an independent packet ID.

233–241 Retire unsent drafts in this transaction. Insert the new packet, policy, digest, frozen bytes, parent and correction reason. Record the audit event. Return 201 and a quoted HTTP ETag.

243–254 Require the current ADVOCATE role in addition to case assignment. Read the scoped derivative by ID and send a simulation-labelled download. A download never creates a receipt.

256–264 Only approve and rehearse are valid route actions. Bind If-Match and optional request body. Require current advocate access and load the packet state, digest, manifest and approving subject.

265–267 Compare quoted digest, supersession state, policy, case and current version. Reject stale intent with 412 before any mutation.

268–273 Approval requires REVIEW and a bounded reason. Save the authenticated advocate and review evidence, then report APPROVED.

274–282 Queue only when explicitly enabled with a configured reviewer and the same approving subject. Repeated requests on an already dispatched packet reuse its state. Insert one outbox reference and advance the approved packet to QUEUED in the same transaction.

283–285 Audit the transition and return the scoped attempt ID and stage.

287–296 The simulator checks the configured subject before looking up a firm. Lock and bind that firm, reject archived workspaces, owners and any membership for the reviewer. Return tenant only on success.

298–305 The independent reviewer may inspect PDF bytes only after simulated receipt and before a decision. Return an attachment with a simulation filename.

307–315 Accept the typed action after repeating the independent reviewer guard. Load only the target packet’s stage and decision metadata.

316–323 RECEIVE reuses a previous receipt if available. Otherwise require a queued packet and consume its single pending outbox row. Write a deterministic simulation reference and move to RECEIVED.

324–328 Accept only RETURN or REGISTER. A repeated registration reuses the previous result. Other decisions require a received attempt.

329–337 Parse the last internal page range to bound the defect location. Require a valid page and nonempty reason. Record the simulated return, actor and defect together. A typed total-page column would reduce coupling to the manifest format.

338–347 Registration writes a unique synthetic reference and reviewer. Audit each newly applied action and reread the committed-intent metadata for the response. The framework commits when the method returns.

```java
package in.demo.filing.organisation;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.Principal;
import java.util.*;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

@RestController
@RequestMapping("/v1/matters/{matter}/filing")
@Transactional
class Filing {
    record Start(UUID id, String name, String kind, int size, String digest) {}
    record Build(List<UUID> order, String resolution) {}
    record Decision(String action, String note, int page) {}
    record Context(UUID firm, UUID matter, String actor, long version, Team.Role role) {}
    static final String RELEASE = "TG-HC-WRIT-DEMO-2026-06-v1";
    private final Matters cases;
    private final JdbcTemplate db;
    private final Scope scope;
    private final Team team;
    private final Vault vault;
    private final String reviewer;
    private final boolean rehearsal;

    Filing(Matters cases, JdbcTemplate db, Scope scope, Team team, Vault vault,
           @Value("${docket.reviewer:}") String reviewer,
           @Value("${docket.zero-fee-rehearsal:false}") boolean rehearsal) {
        this.cases = cases;
        this.db = db;
        this.scope = scope;
        this.team = team;
        this.vault = vault;
        this.reviewer = reviewer;
        this.rehearsal = rehearsal;
    }

    private Context context(String code, UUID matter, Principal actor) {
        var access = cases.access(code, actor);
        var detail = cases.detail(access, matter);
        if (!"OPEN".equals(detail.get("status"))) throw new IllegalStateException("Reopen the matter first");
        if (!"telangana-writ-demo".equals(detail.get("profile_id")) || !"NEW".equals(detail.get("filing_type")))
            throw new IllegalStateException("No matching new Telangana civil writ profile");
        return new Context(access.tenant(), matter, access.user(), (Long) detail.get("version"),
            team.role(access.firm(), access.user()));
    }

    private Map<String, Object> one(String sql, Object... args) {
        return db.queryForList(sql, args).stream().findFirst().orElseThrow();
    }

    private Map<String, Object> file(Context c, UUID id) {
        return one("select * from document_version where firm_id=? and matter_id=? and id=?", c.firm(), c.matter(), id);
    }

    private byte[] original(Map<String, Object> row) {
        if (!"READY".equals(row.get("state"))) throw new IllegalStateException("Not cleared for reading");
        return vault.read((String) row.get("storage_key"), (byte[]) row.get("data"), (String) row.get("digest"));
    }

    @GetMapping
    Map<String, Object> list(@RequestHeader("X-Firm") String code, @PathVariable UUID matter,
                             Principal actor, @RequestParam(defaultValue = "") String q) {
        Context c = context(code, matter, actor);
        if (q.length() > 100) throw new IllegalArgumentException("Shorten search");
        var docs = db.queryForList("""
            select id,filename,kind,revision,digest,total,state,pages,searchable,author,
            case when state='READY' then total else octet_length(data) end as received
            from document_version where firm_id=? and matter_id=? and
            (?='' or (state='READY' and (position(lower(?) in lower(filename))>0 or
            to_tsvector('simple',search_text) @@ plainto_tsquery('simple',?))))
            order by filename,revision desc
            """, c.firm(), matter, q, q, q);
        var packets = db.queryForList("""
            select id,previous,release,manifest,digest,stage,advocate,review_note,receipt,reviewer,
            defect,defect_page,resolution,registration,created from packet
            where firm_id=? and matter_id=? order by created desc
            """, c.firm(), matter);
        return Map.of("documents", docs, "packets", packets, "role", c.role(), "rehearsal", rehearsal, "release", RELEASE);
    }

    @PostMapping("/uploads")
    Map<String, Object> start(@RequestHeader("X-Firm") String code, @PathVariable UUID matter,
                              Principal actor, @RequestBody Start s) {
        Context c = context(code, matter, actor);
        if (s.id() == null || s.name() == null || !s.name().matches("[A-Za-z0-9_-]{1,41}\\.pdf")
                || s.size() < 1 || s.size() > 25000000 || s.digest() == null || !s.digest().matches("[0-9a-f]{64}")
                || s.kind() == null || !Set.of("PETITION","AFFIDAVIT","VAKALATNAMA","ANNEXURE").contains(s.kind()))
            throw new IllegalArgumentException("Check PDF name, category, SHA-256 and 25 MB quota");
        var previous = db.queryForList("""
            select filename,kind,total,digest,author from document_version where firm_id=? and matter_id=? and id=?
            """, c.firm(), matter, s.id());
        if (!previous.isEmpty()) {
            if (!previous.get(0).equals(Map.of("filename",s.name(),"kind",s.kind(),"total",s.size(),
                    "digest",s.digest(),"author",c.actor()))) throw new IllegalStateException("Upload ID already used");
        } else {
            db.update("""
                insert into document_version(firm_id,matter_id,id,filename,kind,revision,author,digest,total,state)
                select ?,?,?,?,?,coalesce(max(revision),0)+1,?,?,?,'UPLOADING' from document_version
                where firm_id=? and matter_id=? and filename=?
                """, c.firm(), matter, s.id(), s.name(), s.kind(), c.actor(), s.digest(), s.size(), c.firm(), matter, s.name());
            scope.log(c.firm(), c.actor(), "START_UPLOAD", s.id());
        }
        return progress(c, s.id());
    }

    private Map<String, Object> progress(Context c, UUID id) {
        return one("""
            select id,state,case when state='READY' then total else octet_length(data) end as received
            from document_version where firm_id=? and matter_id=? and id=?
            """, c.firm(), c.matter(), id);
    }

    @PutMapping(value="/uploads/{id}", consumes="application/octet-stream")
    Map<String, Object> append(@RequestHeader("X-Firm") String code, @PathVariable UUID matter,
                               @PathVariable UUID id, Principal actor, @RequestParam int offset,
                               jakarta.servlet.http.HttpServletRequest request) throws IOException {
        Context c = context(code, matter, actor);
        byte[] chunk = request.getInputStream().readNBytes(1048577);
        if (chunk.length == 0 || chunk.length > 1048576) throw new IllegalArgumentException("Use 1–1048576 bytes");
        if (db.update("""
            update document_version set data=data || ? where firm_id=? and matter_id=? and id=? and author=?
            and state='UPLOADING' and octet_length(data)=? and total-octet_length(data)>=?
            """, chunk, c.firm(), matter, id, c.actor(), offset, chunk.length) != 1)
            throw new IllegalStateException("Refresh upload offset");
        return progress(c, id);
    }

    @PostMapping("/uploads/{id}/finish")
    Map<String, Object> finish(@RequestHeader("X-Firm") String code, @PathVariable UUID matter,
                               @PathVariable UUID id, Principal actor) {
        Context c = context(code, matter, actor);
        var row = file(c, id);
        if (!c.actor().equals(row.get("author"))) throw new NoSuchElementException();
        if (Set.of("READY","REJECTED").contains(row.get("state"))) return progress(c, id);
        byte[] bytes = (byte[]) row.get("data");
        if (bytes.length != (int) row.get("total")) throw new IllegalStateException("Upload incomplete");
        String state = Vault.digest(bytes).equals(row.get("digest")) ? vault.scan(bytes) : "REJECTED";
        if ("CLEAN".equals(state)) {
            Papers.Check check = null;
            try { check = Papers.inspect(bytes); }
            catch (IOException | IllegalArgumentException ex) { state = "REJECTED"; }
            if (check != null) {
                String key = vault.store(c.firm() + "/" + matter + "/" + id + "/" + row.get("digest"), bytes);
                db.update("""
                    update document_version set storage_key=?,data=?,pages=?,searchable=?,search_text=?,state='READY'
                    where firm_id=? and matter_id=? and id=?
                    """, key, key == null ? bytes : new byte[0], check.pages(), check.searchable(), check.text(),
                    c.firm(), matter, id);
                db.update("""
                    update packet set stage='SUPERSEDED' where firm_id=? and matter_id=? and stage in ('REVIEW','APPROVED')
                    """, c.firm(), matter);
                state = "READY";
            }
        }
        if (!"READY".equals(state))
            db.update("update document_version set state=? where firm_id=? and matter_id=? and id=?",
                state, c.firm(), matter, id);
        scope.log(c.firm(), c.actor(), state, id);
        return progress(c, id);
    }

    private ResponseEntity<byte[]> download(byte[] bytes, String name) {
        return ResponseEntity.ok().contentType(MediaType.APPLICATION_PDF).cacheControl(CacheControl.noStore())
            .header("Content-Disposition", "attachment; filename=" + name).body(bytes);
    }

    @GetMapping("/documents/{id}")
    ResponseEntity<byte[]> document(@RequestHeader("X-Firm") String code, @PathVariable UUID matter,
                                     @PathVariable UUID id, Principal actor) {
        var row = file(context(code, matter, actor), id);
        return download(original(row), (String) row.get("filename"));
    }

    private String note(String value) {
        if (value == null || value.isBlank() || value.length() > 1000)
            throw new IllegalArgumentException("Record a reason of 1–1000 characters");
        return value.strip();
    }

    @PostMapping("/packets")
    ResponseEntity<Map<String, Object>> build(@RequestHeader("X-Firm") String code, @PathVariable UUID matter,
                                              Principal actor, @RequestBody Build input) {
        Context c = context(code, matter, actor);
        if (input.order() == null || input.order().isEmpty() || input.order().size() > 30)
            throw new IllegalArgumentException("Choose 1–30 versions in index order");
        var prior = db.queryForList("""
            select id,stage,manifest from packet where firm_id=? and matter_id=?
            and stage in ('QUEUED','RECEIVED','RETURNED','REGISTERED') order by created desc limit 1
            """, c.firm(), matter);
        UUID previous = null;
        String resolution = null;
        if (!prior.isEmpty()) {
            if (!"RETURNED".equals(prior.get(0).get("stage"))) throw new IllegalStateException("Attempt already sent");
            previous = (UUID) prior.get(0).get("id");
            resolution = note(input.resolution());
        }
        var parts = new ArrayList<Papers.Part>();
        var names = new HashSet<String>();
        var kinds = new HashSet<String>();
        var manifest = new StringBuilder(RELEASE + "|" + matter + "|" + c.version() + "\n");
        long size = 0;
        int page = 2;
        for (UUID id : input.order()) {
            var row = file(c, id);
            String name = (String) row.get("filename");
            String kind = (String) row.get("kind");
            if (!names.add(name)) throw new IllegalArgumentException("Choose one revision per filename");
            if (!Boolean.TRUE.equals(row.get("searchable")))
                throw new IllegalStateException(name + " needs scan, text, signature or interactive-content review");
            size += (int) row.get("total");
            if (size > 100000000) throw new IllegalStateException("Over 100 MB of input");
            String label = kind + " " + name + " v" + row.get("revision");
            int last = page + (int) row.get("pages") - 1;
            manifest.append(label).append(" pp. ").append(page).append("-").append(last)
                .append(" ").append(id).append(" ").append(row.get("digest")).append("\n");
            page = last + 1;
            kinds.add(kind);
            parts.add(new Papers.Part(label, original(row)));
        }
        if (!kinds.containsAll(Set.of("PETITION","AFFIDAVIT","ANNEXURE")))
            throw new IllegalStateException("Demo checklist requires petition, affidavit and annexure");
        if (previous != null && manifest.toString().equals(prior.get(0).get("manifest")))
            throw new IllegalStateException("Choose a corrected revision or change the index");
        byte[] pdf = Papers.assemble(parts);
        String digest = Vault.digest((manifest.toString() + Vault.digest(pdf)).getBytes(StandardCharsets.UTF_8));
        UUID id = UUID.randomUUID();
        db.update("update packet set stage='SUPERSEDED' where firm_id=? and matter_id=? and stage in ('REVIEW','APPROVED')",
            c.firm(), matter);
        db.update("""
            insert into packet(firm_id,matter_id,id,previous,release,manifest,digest,pdf,stage,resolution)
            values (?,?,?,?,?,?,?,?,'REVIEW',?)
            """, c.firm(), matter, id, previous, RELEASE, manifest.toString(), digest, pdf, resolution);
        scope.log(c.firm(), c.actor(), "ASSEMBLE", id);
        return ResponseEntity.status(201).eTag(digest).body(Map.of("id",id,"digest",digest,"manifest",manifest.toString()));
    }

    private void advocate(Context c) {
        if (c.role() != Team.Role.ADVOCATE) throw new ResponseStatusException(HttpStatus.FORBIDDEN);
    }

    @GetMapping("/packets/{id}")
    ResponseEntity<byte[]> export(@RequestHeader("X-Firm") String code, @PathVariable UUID matter,
                                   @PathVariable UUID id, Principal actor) {
        Context c = context(code, matter, actor);
        advocate(c);
        var row = one("select pdf from packet where firm_id=? and matter_id=? and id=?", c.firm(), matter, id);
        return download((byte[]) row.get("pdf"), "SIMULATION-" + id + ".pdf");
    }

    @PostMapping("/packets/{id}/{action:approve|rehearse}")
    Map<String, Object> approve(@RequestHeader("X-Firm") String code, @PathVariable UUID matter, @PathVariable UUID id,
                                @PathVariable String action, Principal actor, @RequestHeader("If-Match") String tag,
                                @RequestBody(required=false) Decision decision) {
        Context c = context(code, matter, actor);
        advocate(c);
        var p = one("select stage,digest,manifest,advocate from packet where firm_id=? and matter_id=? and id=?",
            c.firm(), matter, id);
        String stage = (String) p.get("stage");
        if (!tag.equals("\"" + p.get("digest") + "\"") || "SUPERSEDED".equals(stage)
                || !p.get("manifest").toString().startsWith(RELEASE + "|" + matter + "|" + c.version() + "\n"))
            throw new ResponseStatusException(HttpStatus.PRECONDITION_FAILED);
        if (action.equals("approve")) {
            if (!"REVIEW".equals(stage)) throw new IllegalStateException("Not in review");
            db.update("update packet set stage='APPROVED',advocate=?,review_note=? where id=? and matter_id=? and firm_id=?",
                c.actor(), note(decision == null ? null : decision.note()), id, matter, c.firm());
            stage = "APPROVED";
        } else {
            if (!rehearsal || reviewer.isBlank() || !c.actor().equals(p.get("advocate")))
                throw new IllegalStateException("Only the approving advocate can use an enabled zero-fee rehearsal");
            if (Set.of("QUEUED","RECEIVED","RETURNED","REGISTERED").contains(stage))
                return Map.of("stage",stage,"id",id);
            if (!"APPROVED".equals(stage)) throw new IllegalStateException("Approval required");
            db.update("insert into filing_outbox(firm_id,matter_id,packet_id) values (?,?,?)", c.firm(), matter, id);
            db.update("update packet set stage='QUEUED' where firm_id=? and matter_id=? and id=?", c.firm(), matter, id);
            stage = "QUEUED";
        }
        scope.log(c.firm(), c.actor(), stage, id);
        return Map.of("stage",stage,"id",id);
    }

    private UUID registryFirm(String code, Principal actor) {
        if (!rehearsal || reviewer.isBlank() || !reviewer.equals(actor.getName()))
            throw new ResponseStatusException(HttpStatus.FORBIDDEN);
        var firm = one("select id,owner,archived from firm where code=? for update", code);
        UUID tenant = scope.bind(code);
        if ((boolean) firm.get("archived") || reviewer.equals(firm.get("owner")) ||
            db.queryForObject("select exists(select 1 from membership where firm_id=? and subject=?)",
                Boolean.class, tenant, reviewer)) throw new ResponseStatusException(HttpStatus.FORBIDDEN);
        return tenant;
    }

    @GetMapping("/packets/{id}/registry")
    ResponseEntity<byte[]> inspect(@RequestHeader("X-Firm") String code, @PathVariable UUID matter,
                                   @PathVariable UUID id, Principal actor) {
        UUID tenant = registryFirm(code, actor);
        var row = one("select pdf from packet where firm_id=? and matter_id=? and id=? and stage='RECEIVED'",
            tenant, matter, id);
        return download((byte[]) row.get("pdf"), "SIM-REVIEW-" + id + ".pdf");
    }

    @PostMapping("/packets/{id}/registry")
    Map<String, Object> registry(@RequestHeader("X-Firm") String code, @PathVariable UUID matter,
                                @PathVariable UUID id, Principal actor, @RequestBody Decision input) {
        UUID tenant = registryFirm(code, actor);
        var p = one("""
            select stage,receipt,registration,defect,defect_page,manifest from packet
            where firm_id=? and matter_id=? and id=?
            """, tenant, matter, id);
        String action = input.action();
        if ("RECEIVE".equals(action)) {
            if (p.get("receipt") != null) return p;
            if (!"QUEUED".equals(p.get("stage")) || db.update("""
                update filing_outbox set consumed=true where firm_id=? and matter_id=? and packet_id=? and not consumed
                """, tenant, matter, id) != 1) throw new IllegalStateException("No pending attempt");
            db.update("update packet set stage='RECEIVED',receipt=? where firm_id=? and matter_id=? and id=?",
                "SIM-R-" + id, tenant, matter, id);
        } else {
            boolean returned = "RETURN".equals(action);
            if (!returned && !"REGISTER".equals(action)) throw new IllegalArgumentException("Unknown decision");
            if (!returned && "REGISTERED".equals(p.get("stage"))) return p;
            if (!"RECEIVED".equals(p.get("stage"))) throw new IllegalStateException("Receipt required");
            if (returned) {
                String last = p.get("manifest").toString().stripTrailing();
                int pages = Integer.parseInt(last.substring(last.lastIndexOf(" pp. ") + 5).split(" ")[0].split("-")[1]);
                if (input.page() < 1 || input.page() > pages) throw new IllegalArgumentException("Invalid defect page");
                db.update("""
                    update packet set stage='RETURNED',reviewer=?,defect=?,defect_page=?
                    where firm_id=? and matter_id=? and id=?
                    """, reviewer, note(input.note()), input.page(), tenant, matter, id);
            } else {
                db.update("""
                    update packet set stage='REGISTERED',reviewer=?,registration=?
                    where firm_id=? and matter_id=? and id=?
                    """, reviewer, "SIM-REG-" + id, tenant, matter, id);
            }
        }
        scope.log(tenant, reviewer, "SIM_" + action, id);
        return one("select stage,receipt,registration,defect,defect_page,manifest from packet where firm_id=? and matter_id=? and id=?",
            tenant, matter, id);
    }
}
```

## [services/filing-core/src/main/java/in/demo/filing/organisation/FirmErrors.java](../services/filing-core/src/main/java/in/demo/filing/organisation/FirmErrors.java)

The controller advice type list now includes Filing. This reuses the existing exception-to-ProblemDetail mapping for invalid input (400), hidden records (404) and state conflicts (409). Explicit ResponseStatusException handles role denial and stale tags separately.

```java
package in.demo.filing.organisation;

import java.util.NoSuchElementException;
import org.springframework.http.ProblemDetail;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

@RestControllerAdvice(assignableTypes = {FirmController.class, Matters.class, Filing.class})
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

## [services/filing-core/src/main/java/in/demo/filing/organisation/Matters.java](../services/filing-core/src/main/java/in/demo/filing/organisation/Matters.java)

The access and detail methods become package-visible. No new HTTP mapping is introduced. Filing calls access for actor eligibility and transaction-local scope, followed by detail for the assignment join. This reuses the exact checks used by the case workspace. The existing public request methods still perform their own checks. A shared policy service is a future extraction if more modules need these rules.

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

    Access access(String code, Principal actor) {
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

    Map<String, Object> detail(Access a, UUID id) {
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

## [services/filing-core/src/main/java/in/demo/filing/organisation/Papers.java](../services/filing-core/src/main/java/in/demo/filing/organisation/Papers.java)

1–12 The imports supply streams, lists, Loader, PDFMergerUtility, document and page objects, A4 sizing, built-in fonts, outline items and the text stripper. A final utility class holds only stateless PDF logic.

14–15 Check returns page count, combined eligibility and searchable text. Part pairs a validated label with source bytes, preserving caller order.

17–21 Open with try-with-resources. Count pages. Reject encrypted, empty and over-500-page inputs before extraction.

22–24 Inspect catalog, forms, document-open action, signature dictionaries and named resources. The conservative boolean also gates assembly. It does not detect every kind of active content.

25–30 Accumulate extracted text and reuse a stripper. Its page interval is one-based. Limit both ends to the same page before reading.

31–34 Require visible extractable text and no page annotations on every zero-indexed page. Strip NUL for PostgreSQL. Cap retained text at 200000 Java characters. Return metadata and close the input document.

38–44 Allocate a separate output document and stream. Insert the index first, construct the merger and outline, then choose built-in Helvetica for the restricted ASCII labels.

45–52 Open an index content stream and begin a text block. Set heading size, start near the top of A4, mark the copy as a simulation and add the master-index disclaimer below.

53–58 Iterate in selected order. The next one-based page equals current count plus one. Load each source separately, suppress imported outlines on the in-memory copy and append its pages. Close source resources.

59–64 Create one bookmark for the item, assign the label and convert its first page to PDFBox’s zero-based index. Add it to the outline. Move the index pen down one line and print the inclusive range through the new output count.

65–69 End text and close the stream before saving. Attach the rebuilt outline to the catalog, then serialise the derivative.

70–75 Hold an oversize packet instead of emitting a misleading partial file. Return bytes on success. Convert PDF IO errors to a workflow conflict that rolls back the transaction.

```java
package in.demo.filing.organisation;

import java.io.*;
import java.util.*;
import org.apache.pdfbox.Loader;
import org.apache.pdfbox.multipdf.PDFMergerUtility;
import org.apache.pdfbox.pdmodel.*;
import org.apache.pdfbox.pdmodel.common.PDRectangle;
import org.apache.pdfbox.pdmodel.font.*;
import org.apache.pdfbox.pdmodel.interactive.documentnavigation.outline.*;
import org.apache.pdfbox.text.PDFTextStripper;

final class Papers {
    record Check(int pages, boolean searchable, String text) {}
    record Part(String label, byte[] bytes) {}

    static Check inspect(byte[] bytes) throws IOException {
        try (var pdf = Loader.loadPDF(bytes)) {
            int count = pdf.getNumberOfPages();
            if (pdf.isEncrypted() || count < 1 || count > 500)
                throw new IOException("Page limit or encryption");
            var catalog = pdf.getDocumentCatalog();
            boolean ready = catalog.getAcroForm() == null && catalog.getOpenAction() == null
                && pdf.getSignatureDictionaries().isEmpty() && catalog.getNames() == null;
            var text = new StringBuilder();
            var stripper = new PDFTextStripper();
            for (int i = 1; i <= count; i++) {
                stripper.setStartPage(i);
                stripper.setEndPage(i);
                String page = stripper.getText(pdf);
                ready &= !page.isBlank() && pdf.getPage(i - 1).getAnnotations().isEmpty();
                if (text.length() < 200000) text.append(page.replace('\0', ' ')).append(' ');
            }
            return new Check(count, ready, text.substring(0, Math.min(text.length(), 200000)));
        }
    }

    static byte[] assemble(List<Part> parts) {
        try (var result = new PDDocument(); var output = new ByteArrayOutputStream()) {
            var index = new PDPage(PDRectangle.A4);
            result.addPage(index);
            var merger = new PDFMergerUtility();
            var outline = new PDDocumentOutline();
            var font = new PDType1Font(Standard14Fonts.FontName.HELVETICA);
            try (var pen = new PDPageContentStream(result, index)) {
                pen.beginText();
                pen.setFont(font, 14);
                pen.newLineAtOffset(40, 790);
                pen.showText("SIMULATION ONLY - Telangana High Court - Civil writ");
                pen.setFont(font, 10);
                pen.newLineAtOffset(0, -28);
                pen.showText("Master index / Preparation copy / No court submission or signature");
                for (Part part : parts) {
                    int first = result.getNumberOfPages() + 1;
                    try (var source = Loader.loadPDF(part.bytes())) {
                        source.getDocumentCatalog().setDocumentOutline(null);
                        merger.appendDocument(result, source);
                    }
                    var bookmark = new PDOutlineItem();
                    bookmark.setTitle(part.label());
                    bookmark.setDestination(result.getPage(first - 1));
                    outline.addLast(bookmark);
                    pen.newLineAtOffset(0, -21);
                    pen.showText(part.label() + "    pp. " + first + "-" + result.getNumberOfPages());
                }
                pen.endText();
            }
            result.getDocumentCatalog().setDocumentOutline(outline);
            result.save(output);
            if (output.size() > 20000000) throw new IllegalStateException("Over 20 MB. Hold for split review.");
            return output.toByteArray();
        } catch (IOException ex) {
            throw new IllegalStateException("PDF assembly failed");
        }
    }
}
```

## [services/filing-core/src/main/java/in/demo/filing/organisation/Vault.java](../services/filing-core/src/main/java/in/demo/filing/organisation/Vault.java)

1–10 Organisation namespace keeps this adapter close to the workflow. MinIO imports client and request builders. IO provides streams and checked failures. NIO provides private temporary files. Security provides MessageDigest. Util provides hex encoding. TimeUnit bounds the wait. Value and Component allow configuration and injection.

12–16 Spring manages one adapter. Final fields hold the scanner executable, bucket and optional client between requests.

18–25 Value reads the configured scanner, bucket and endpoint with defaults. Store the first two. A blank endpoint selects local database bytes. Otherwise construct one MinIO client using external credentials. No application secrets are committed.

27–33 Compute SHA-256 on the exact array and encode lowercase hex to match the browser. Convert an unavailable algorithm into an explicit failure. This checks byte equality only.

35–39 Initialise a path for cleanup. Generate a temporary filename independently of user input and write the received bytes for the scanner.

40–44 Pass each argument separately to ProcessBuilder. Suppress summaries, set a file limit above the product maximum, ask for limit alerts and discard scanner output. Clear inherited environment variables to avoid forwarding credentials. Use an absolute scanner path when possible.

45–49 Start the child, wait up to 45 seconds, request forced termination on timeout and return a non-readable state.

50–54 Exit 0 permits structural checks. Exit 1 rejects the upload. Other exit codes retain quarantine so an operator can restore service.

55–65 IO failures also quarantine. On interruption restore the Java thread flag. Finally remove the temporary file if created. Cleanup failures surface rather than silently accumulating temporary content.

67–77 A null key means retain PostgreSQL bytes. Otherwise upload a bounded byte stream under a server-generated key and declare PDF content. Return only the key. Avoid exposing endpoint errors and secrets to the caller.

79–86 Default to local bytes. With a key, open a private object stream, read one byte past the product cap and close on all paths. Fail if the object cannot be fetched.

87–90 Check the bytes against the retained digest before returning them. Application reads never trust a key alone.

```java
package in.demo.filing.organisation;

import io.minio.*;
import java.io.*;
import java.nio.file.*;
import java.security.*;
import java.util.*;
import java.util.concurrent.TimeUnit;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

@Component
class Vault {
    private final String scanner;
    private final String bucket;
    private final MinioClient client;

    Vault(@Value("${docket.scanner:clamscan}") String scanner,
          @Value("${docket.bucket:docket-private}") String bucket,
          @Value("${docket.s3:}") String endpoint) {
        this.scanner = scanner;
        this.bucket = bucket;
        client = endpoint.isBlank() ? null : MinioClient.builder().endpoint(endpoint)
            .credentials(System.getenv("DOCKET_ACCESS"), System.getenv("DOCKET_SECRET")).build();
    }

    static String digest(byte[] bytes) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException("SHA-256 unavailable");
        }
    }

    String scan(byte[] bytes) {
        Path file = null;
        try {
            file = Files.createTempFile("docket-", ".pdf");
            Files.write(file, bytes);
            ProcessBuilder command = new ProcessBuilder(scanner, "--no-summary", "--max-filesize=26M",
                "--alert-exceeds-max=yes", file.toString()).redirectErrorStream(true)
                .redirectOutput(ProcessBuilder.Redirect.DISCARD);
            command.environment().clear();
            Process process = command.start();
            if (!process.waitFor(45, TimeUnit.SECONDS)) {
                process.destroyForcibly();
                return "QUARANTINED";
            }
            return switch (process.exitValue()) {
                case 0 -> "CLEAN";
                case 1 -> "REJECTED";
                default -> "QUARANTINED";
            };
        } catch (IOException ex) {
            return "QUARANTINED";
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            return "QUARANTINED";
        } finally {
            if (file != null) {
                try { Files.deleteIfExists(file); }
                catch (IOException ex) { throw new IllegalStateException("Quarantine cleanup failed"); }
            }
        }
    }

    String store(String key, byte[] bytes) {
        if (client == null) return null;
        try {
            client.putObject(PutObjectArgs.builder().bucket(bucket).object(key)
                .stream(new ByteArrayInputStream(bytes), bytes.length, -1).contentType("application/pdf").build());
            return key;
        } catch (Exception ex) {
            throw new IllegalStateException("Private storage unavailable");
        }
    }

    byte[] read(String key, byte[] local, String hash) {
        byte[] bytes = local;
        if (key != null) {
            try (var stream = client.getObject(GetObjectArgs.builder().bucket(bucket).object(key).build())) {
                bytes = stream.readNBytes(25000001);
            } catch (Exception ex) {
                throw new IllegalStateException("Private storage unavailable");
            }
        }
        if (!hash.equals(digest(bytes))) throw new IllegalStateException("Original checksum mismatch");
        return bytes;
    }
}
```

## [services/filing-core/src/main/resources/db/migration/V3__packets.sql](../services/filing-core/src/main/resources/db/migration/V3__packets.sql)

1–4 Create a version table with firm, case and upload UUIDs. This allows an independent resume address inside each tenant and case.

5–8 Bound the filename and retain class, positive revision and actor. Filenames identify revision families within one matter.

9–12 Store the expected SHA-256 hex digest and declared size. Reserve an empty binary value initially. A nullable key points at external storage once transferred.

13–16 Page count, eligibility and extracted text stay unset until inspection. A state check limits legal database labels, while Java enforces transitions.

17–20 Key the stored version by scope and ID. Reject duplicate revision numbers and cross-firm case references.

21 Index the exact simple-language vector used by the search query. The filename predicate is separate.

22–27 Create a distinct packet identity and optional predecessor. Pin a release and retain the ordered manifest to reconstruct review context.

28–30 Save the combined digest, assembled bytes and one of the explicit stages. Bytes and manifest are excluded from runtime update privileges.

31–36 Capture approving subject, reasoning, unique simulated receipt, independent decision maker, reason and page. Nullable fields allow a draft to exist before decisions.

37–40 Keep correction text, unique registration and actual creation timestamp. Unlike a counter, a timestamp supports chronological history across revisions.

41–44 Scope the packet key and both references. Previous must point into this exact firm and matter.

45–46 The partial unique index permits old superseded and returned rows plus one current workflow. A registered case cannot start another attempt here.

47–54 The outbox stores only scoped identifiers and a consumption flag. The triple key enforces one queued event per packet and its FK anchors the frozen payload.

55–58 Declare a local table variable and loop over a fixed allowlist to avoid repeating security definitions.

59–63 Quote each identifier, enable and force row security, then require equality with transaction-local scope. Absent or empty settings match nothing. End the loop and anonymous block.

64–66 Give the runtime only required table permissions. Document processing fields can change, but identity and expected digest cannot. Packet updates exclude the PDF, manifest, predecessor and resolution. Outbox consumers can only update consumed. There is no runtime DELETE grant.

```sql
CREATE TABLE document_version (
    firm_id uuid NOT NULL,
    matter_id uuid NOT NULL,
    id uuid NOT NULL,
    filename varchar(45) NOT NULL,
    kind text NOT NULL,
    revision int NOT NULL CHECK (revision > 0),
    author text NOT NULL,
    digest char(64) NOT NULL,
    total int NOT NULL CHECK (total BETWEEN 1 AND 25000000),
    data bytea NOT NULL DEFAULT '',
    storage_key text,
    pages int,
    searchable boolean,
    search_text text,
    state text NOT NULL CHECK (state IN ('UPLOADING','QUARANTINED','REJECTED','READY')),
    PRIMARY KEY(firm_id,matter_id,id),
    UNIQUE(firm_id,matter_id,filename,revision),
    FOREIGN KEY(firm_id,matter_id) REFERENCES matter(firm_id,id)
);
CREATE INDEX doc_search ON document_version USING gin(to_tsvector('simple',search_text));
CREATE TABLE packet (
    firm_id uuid NOT NULL,
    matter_id uuid NOT NULL,
    id uuid NOT NULL,
    previous uuid,
    release text NOT NULL,
    manifest text NOT NULL,
    digest char(64) NOT NULL,
    pdf bytea NOT NULL,
    stage text NOT NULL CHECK (stage IN ('REVIEW','APPROVED','QUEUED','RECEIVED','RETURNED','REGISTERED','SUPERSEDED')),
    advocate text,
    review_note text,
    receipt text UNIQUE,
    reviewer text,
    defect text,
    defect_page int,
    resolution text,
    registration text UNIQUE,
    created timestamptz NOT NULL DEFAULT clock_timestamp(),
    PRIMARY KEY(firm_id,matter_id,id),
    FOREIGN KEY(firm_id,matter_id) REFERENCES matter(firm_id,id),
    FOREIGN KEY(firm_id,matter_id,previous) REFERENCES packet(firm_id,matter_id,id)
);
CREATE UNIQUE INDEX current_packet ON packet(firm_id,matter_id)
    WHERE stage NOT IN ('SUPERSEDED','RETURNED');
CREATE TABLE filing_outbox (
    firm_id uuid NOT NULL,
    matter_id uuid NOT NULL,
    packet_id uuid NOT NULL,
    consumed boolean NOT NULL DEFAULT false,
    PRIMARY KEY(firm_id,matter_id,packet_id),
    FOREIGN KEY(firm_id,matter_id,packet_id) REFERENCES packet(firm_id,matter_id,id)
);
DO $$
DECLARE t text;
BEGIN
    FOREACH t IN ARRAY ARRAY['document_version','packet','filing_outbox'] LOOP
        EXECUTE format('ALTER TABLE %I ENABLE ROW LEVEL SECURITY', t);
        EXECUTE format('ALTER TABLE %I FORCE ROW LEVEL SECURITY', t);
        EXECUTE format('CREATE POLICY tenant ON %I USING (firm_id=nullif(current_setting(''docket.firm'',true),'''')::uuid)',t);
    END LOOP;
END $$;
GRANT SELECT, INSERT, UPDATE(data,storage_key,pages,searchable,search_text,state) ON document_version TO docket_app;
GRANT SELECT, INSERT, UPDATE(stage,advocate,review_note,receipt,reviewer,defect,defect_page,registration) ON packet TO docket_app;
GRANT SELECT, INSERT, UPDATE(consumed) ON filing_outbox TO docket_app;
```

## [services/filing-core/src/test/java/in/demo/filing/organisation/FilingTest.java](../services/filing-core/src/test/java/in/demo/filing/organisation/FilingTest.java)

1–20 Reuse Jackson, JUnit, Spring Boot, MockMvc, CSRF, security principal and assertion helpers from the case suite. Enable the rehearsal flag and configure an independent test subject only for this context.

21–32 Primary test configuration uses an explicitly supplied executable and optional S3 endpoint for local integration. Otherwise a deterministic scanner double isolates workflow logic in CI. It is under test sources only.

33–43 Inject the servlet harness and JSON mapper. The shared case fixture also declares database helpers. Generate a unique firm code and build reusable URI strings.

44–59 The request helper binds identity, CSRF, firm, content type and JSON and asserts the expected status. Decode returned IDs and provide a firm creation helper. Keep a per-test filing path.

61–71 Before each scenario create a firm, invite and activate the advocate, create client and case, assign that advocate and compute the nested route.

73–90 Construct an in-memory PDF with the requested number of pages. On each page begin a text stream, position a standard font and write synthetic content. Close resources, save and return the exact fixture bytes.

92–97 Send a raw chunk with explicit offset and authenticated owner context, checking the transport result.

98–114 Generate bytes and UUID, reserve the correct digest and size, append a prefix and reject its duplicate. Restart the reservation and require offset 100. Refuse early finish. Append the remaining bytes, finalise and compare downloaded bytes to the original.

116–125 Create nine petition pages and one affidavit page. Confirm a missing annexure blocks assembly. Add an exhibit, find it through text search and check outsider and missing-workspace denial.

126–136 Build in declared order. Assert exhibit page 12. Extract ID and quoted digest. Deny a non-advocate and stale ETag. Approve and export with the advocate.

137–142 Reopen the output independently. Count pages, follow the last bookmark to zero-based index 11 and confirm the simulation label is extractable.

143–154 Retry queueing, deny the advocate reviewer rights, deny pre-receipt inspection, receive and inspect as the reviewer, reject the wrong reader and compare repeat responses. Reject empty return, record a defect and refuse identical resubmission.

155–170 Change petition length while retaining the other versions. Require page 13 and fresh approval. Requeue, receive and register. Assert the simulation prefix, replay equality and predecessor link.

172–182 Exercise unavailable scanner behaviour directly. Submit a false digest, finish to REJECTED and confirm the original cannot be downloaded.

184–206 Vary filename and declared size across the accepted boundaries. Reserve a valid maximum declaration. Build and approve a packet, upload a replacement and require 412 on the old attempt. This checks metadata limits rather than a full 25 MB transfer.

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

@SpringBootTest(properties={"docket.reviewer=registry","docket.zero-fee-rehearsal=true"})
@AutoConfigureMockMvc
class FilingTest {
    @org.springframework.boot.test.context.TestConfiguration
    static class Fixtures {
        @org.springframework.context.annotation.Bean
        @org.springframework.context.annotation.Primary
        Vault fixtureVault() {
            if (System.getenv("TEST_SCANNER") != null)
                return new Vault(System.getenv("TEST_SCANNER"), "docket-private", System.getenv().getOrDefault("TEST_S3",""));
            return new Vault("", "", "") {
                @Override String scan(byte[] bytes) { return "CLEAN"; }
            };
        }
    }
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

    private String url;

    @org.junit.jupiter.api.BeforeEach
    void setup() throws Exception {
        firm(code);
        String grant = id(call(post(team), "owner", code, Map.of("user","lawyer","role","ADVOCATE"), 200));
        call(post(team + "/" + grant + "/accept"), "lawyer", code, null, 200);
        String client = id(call(post(clients), "owner", code, Map.of("name","Demo"), 201));
        String matter = id(call(post(cases), "owner", code, Map.of("clientId",client,"title","Synthetic writ",
            "profileId","telangana-writ-demo","filingType","NEW","parties",List.of(Map.of("name","Demo"))), 201));
        call(post(cases + "/" + matter + "/assignments"), "owner", code, Map.of("user","lawyer"), 200);
        url = cases + "/" + matter + "/filing";
    }

    static byte[] pdf(int pages) throws Exception {
        try (var file = new org.apache.pdfbox.pdmodel.PDDocument(); var bytes = new java.io.ByteArrayOutputStream()) {
            for (int i = 0; i < pages; i++) {
                var page = new org.apache.pdfbox.pdmodel.PDPage();
                file.addPage(page);
                try (var pen = new org.apache.pdfbox.pdmodel.PDPageContentStream(file, page)) {
                    pen.beginText();
                    pen.setFont(new org.apache.pdfbox.pdmodel.font.PDType1Font(
                        org.apache.pdfbox.pdmodel.font.Standard14Fonts.FontName.HELVETICA), 12);
                    pen.newLineAtOffset(30, 700);
                    pen.showText("Synthetic exhibit " + i);
                    pen.endText();
                }
            }
            file.save(bytes);
            return bytes.toByteArray();
        }
    }

    void chunk(String path, int offset, byte[] bytes, int expected) throws Exception {
        http.perform(put(path).param("offset", "" + offset).with(user("owner")).with(csrf())
            .header("X-Firm",code).contentType("application/octet-stream").content(bytes))
            .andExpect(status().is(expected));
    }

    String upload(String kind, int pages) throws Exception {
        byte[] bytes = pdf(pages);
        String key = UUID.randomUUID().toString();
        var start = Map.of("id",key,"name",kind + ".pdf","kind",kind,"digest",Vault.digest(bytes),"size",bytes.length);
        String path = url + "/uploads/" + key;
        call(post(url + "/uploads"),"owner",code,start,200);
        chunk(path,0,Arrays.copyOf(bytes,100),200);
        chunk(path,0,Arrays.copyOf(bytes,100),409);
        assertEquals(100,json.readTree(call(post(url + "/uploads"),"owner",code,start,200)).get("received").asInt());
        call(post(path + "/finish"),"owner",code,null,409);
        chunk(path,100,Arrays.copyOfRange(bytes,100,bytes.length),200);
        assertTrue(call(post(path + "/finish"),"owner",code,null,200).contains("READY"));
        var response = http.perform(get(url + "/documents/" + key).with(user("owner")).header("X-Firm",code))
            .andExpect(status().isOk()).andReturn().getResponse();
        assertArrayEquals(bytes, response.getContentAsByteArray());
        return key;
    }

    @Test
    void fullJourney() throws Exception {
        String petition = upload("PETITION",9);
        String affidavit = upload("AFFIDAVIT",1);
        String base = url + "/packets";
        call(post(base),"owner",code,Map.of("order",List.of(petition,affidavit)),409);
        String exhibit = upload("ANNEXURE",1);
        assertTrue(call(get(url).param("q","exhibit"),"owner",code,null,200).contains(exhibit));
        call(get(url),"outsider",code,null,404);
        call(get(url),"owner",code+"x",null,404);
        var build = Map.of("order",List.of(petition,affidavit,exhibit));
        String first = call(post(base),"owner",code,build,201);
        assertTrue(first.contains("pp. 12-12"));
        String path = base + "/" + id(first);
        String tag = json.readTree(first).get("digest").toString();
        var review = Map.of("note","Reviewed test checklist");
        call(post(path+"/approve").header("If-Match",tag),"owner",code,review,403);
        call(post(path+"/approve").header("If-Match","wrong"),"lawyer",code,review,412);
        call(post(path+"/approve").header("If-Match",tag),"lawyer",code,review,200);
        byte[] copy = http.perform(get(path).with(user("lawyer")).header("X-Firm",code))
            .andExpect(status().isOk()).andReturn().getResponse().getContentAsByteArray();
        try (var pdf = org.apache.pdfbox.Loader.loadPDF(copy)) {
            assertEquals(12, pdf.getNumberOfPages());
            var last = pdf.getDocumentCatalog().getDocumentOutline().getLastChild();
            assertEquals(11, pdf.getPages().indexOf(last.findDestinationPage(pdf)));
            assertTrue(new org.apache.pdfbox.text.PDFTextStripper().getText(pdf).contains("SIMULATION ONLY"));
        }
        for (int i=0;i<2;i++) call(post(path+"/rehearse").header("If-Match",tag),"lawyer",code,null,200);
        String registry = path + "/registry";
        var receive = Map.of("action","RECEIVE");
        call(post(registry),"lawyer",code,receive,403);
        call(get(registry),"registry",code,null,404);
        String receipt = call(post(registry),"registry",code,receive,200);
        call(get(registry),"registry",code,null,200);
        call(get(registry),"lawyer",code,null,403);
        assertEquals(receipt,call(post(registry),"registry",code,receive,200));
        call(post(registry),"registry",code,Map.of("action","RETURN","page",12),400);
        call(post(registry),"registry",code,Map.of("action","RETURN","page",12,"note","Clarify exhibit"),200);
        call(post(base),"owner",code,Map.of("order",build.get("order"),"resolution","No changes"),409);
        String replacement = upload("PETITION",10);
        String second = call(post(base),"owner",code,Map.of("order",List.of(replacement,affidavit,exhibit),
            "resolution","Added explanatory page"),201);
        assertTrue(second.contains("pp. 13-13"));
        String revised = base + "/" + id(second);
        String next = json.readTree(second).get("digest").toString();
        call(post(revised+"/approve").header("If-Match",tag),"lawyer",code,review,412);
        call(post(revised+"/approve").header("If-Match",next),"lawyer",code,review,200);
        call(post(revised+"/rehearse").header("If-Match",next),"lawyer",code,null,200);
        call(post(revised+"/registry"),"registry",code,receive,200);
        var register = Map.of("action","REGISTER");
        String result = call(post(revised+"/registry"),"registry",code,register,200);
        assertTrue(result.contains("SIM-REG-"));
        assertEquals(result,call(post(revised+"/registry"),"registry",code,register,200));
        assertTrue(call(get(url),"owner",code,null,200).contains("\"previous\":\"" + id(first)));
    }

    @Test
    void corruptOrUnavailable() throws Exception {
        assertEquals("QUARANTINED",new Vault("/unavailable/scanner","","").scan(pdf(1)));
        byte[] bytes = pdf(1);
        String key = UUID.randomUUID().toString();
        var body = Map.of("name","a.pdf","kind","ANNEXURE","digest","0".repeat(64),"size",bytes.length,"id",key);
        call(post(url+"/uploads"),"owner",code,body,200);
        chunk(url+"/uploads/"+key,0,bytes,200);
        assertTrue(call(post(url+"/uploads/"+key+"/finish"),"owner",code,null,200).contains("REJECTED"));
        call(get(url+"/documents/"+key),"owner",code,null,409);
    }

    @Test
    void limitsAndSupersession() throws Exception {
        var spec = new HashMap<String,Object>();
        spec.put("id",UUID.randomUUID());
        spec.put("name","x".repeat(42)+".pdf");
        spec.put("kind","PETITION");
        spec.put("size",1);
        spec.put("digest","0".repeat(64));
        call(post(url+"/uploads"),"owner",code,spec,400);
        spec.put("name","x".repeat(41)+".pdf");
        spec.put("size",25000001);
        call(post(url+"/uploads"),"owner",code,spec,400);
        spec.put("size",25000000);
        call(post(url+"/uploads"),"owner",code,spec,200);
        var files = List.of(upload("PETITION",1),upload("AFFIDAVIT",1),upload("ANNEXURE",1));
        String packet = call(post(url+"/packets"),"owner",code,Map.of("order",files),201);
        String path = url+"/packets/"+id(packet);
        String tag = json.readTree(packet).get("digest").toString();
        call(post(path+"/approve").header("If-Match",tag),"lawyer",code,Map.of("note","Reviewed"),200);
        upload("ANNEXURE",2);
        call(post(path+"/rehearse").header("If-Match",tag),"lawyer",code,null,412);
    }
}
```

## [tests/membership.py](../tests/membership.py)

The optional TEST_FILING branch selects ADVOCATE before invitation. When enabled, import BytesIO and ReportLab inside the branch so baseline membership tests need no PDF dependency. Open the assigned case panel. For each required class generate one synthetic page, serialise it to a browser file, choose the class, upload and wait for its version-specific Add button. Select in order. Assemble and wait for REVIEW. Listen for a download before clicking and verify its PDF header. Fill evidence, approve and wait for APPROVED. Assert the narrow layout still fits. The original close, reopen, workspace switch, revoke and logout checks continue afterward.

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
    if os.getenv("TEST_FILING"):
        a.get_by_label("Role").select_option("ADVOCATE")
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
    if os.getenv("TEST_FILING"):
        from io import BytesIO

        from reportlab.pdfgen.canvas import Canvas

        c.get_by_text("Documents and filing").click()
        for kind in ("PETITION", "AFFIDAVIT", "ANNEXURE"):
            buffer = BytesIO()
            pdf = Canvas(buffer)
            pdf.drawString(60, 720, "Synthetic " + kind)
            pdf.save()
            c.get_by_label("Document class").select_option(kind)
            c.get_by_label("PDF file").set_input_files(
                {
                    "name": kind + ".pdf",
                    "mimeType": "application/pdf",
                    "buffer": buffer.getvalue(),
                }
            )
            c.get_by_text("Upload or resume", exact=True).click()
            row = c.locator(".filing div").filter(has_text=kind + ".pdf v1")
            row.get_by_text("Add to index").click()
        c.get_by_text("Assemble review PDF").click()
        c.get_by_text("REVIEW · Simulation", exact=True).wait_for()
        with c.expect_download() as download:
            c.get_by_text("Download review PDF").click()
        assert download.value.path().read_bytes().startswith(b"%PDF")
        c.get_by_label("Review evidence or correction explanation").fill(
            "Exercise copy reviewed"
        )
        c.get_by_text("Approve reviewed revision").click()
        c.get_by_text("APPROVED · Simulation", exact=True).wait_for()
        assert c.evaluate("document.documentElement.scrollWidth<=innerWidth")
        print("PASS three PDF uploads, assembly, download and approval")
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
