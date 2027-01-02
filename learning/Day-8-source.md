# Day 8 • Implementation reader

[Setup, evidence and limits](Day-8.md) · [Day 7 source](Day-7-source.md)

The complete source of each changed implementation and test file follows its one-based notes. Related lines share explanations. Blank lines separate concerns. Closing delimiters end their enclosing blocks. Earlier lessons cover unchanged code.

## [.dockerignore](../.dockerignore)

- **1-4** · Exclude repository history, local environment credentials, installed JavaScript dependencies and Java build products. Images must build from clean inputs.
- **5-9** · Omit generated web bundles, downloaded provider trees, Python caches and private Terraform state or variable files from the build context.

~~~~
.git
**/.env*
**/node_modules
**/target
**/dist
**/.terraform
**/__pycache__
**/*.tfstate*
**/*.tfvars
~~~~

## [.github/workflows/platform.yml](../.github/workflows/platform.yml)

- **1-5** · Run on pushes and pull requests. Grant checkout read access and separate cloud planning from the container experiment.
- **6-11** · Run Terraform commands under the AWS module on an ephemeral runner with a bounded timeout.
- **12-18** · Fetch the revision without persisted Git credentials and install the pinned Terraform CLI.
- **19-20** · Enforce formatting, initialize locally without backend state, validate schemas and run isolated plan assertions. No apply action exists.
- **21-27** · Give the Docker drill a separate host and time budget. Remove persisted checkout credentials.
- **28-31** · Install the kind CLI only. The test chooses the cluster name, kubeconfig and lifetime.
- **32-38** · Exercise rollback first. Generate separate one-run credentials for PostgreSQL, the runtime and Grafana. Tear down only the disposable CI project and volumes on exit.
- **39-40** · Validate interpolation, build all active targets and wait for services. Print bounded startup diagnostics and fail the job on error.
- **41-43** · Fetch the readiness route and HTML through Nginx. Use the actual Prometheus binary to validate scrape and alert files.
- **44-47** · Create the drill database and mount its script only in a temporary relay container. Exercise recovery before testing the restored data with Kubernetes.

~~~~yml
name: Platform rehearsal
on: [push, pull_request]
permissions:
  contents: read
jobs:
  staging-plan:
    runs-on: ubuntu-latest
    timeout-minutes: 10
    defaults:
      run:
        working-directory: infra/aws
    steps:
      - uses: actions/checkout@v4
        with:
          persist-credentials: false
      - uses: hashicorp/setup-terraform@v3
        with:
          terraform_version: 1.10.5
      - run: terraform fmt -check && terraform init -backend=false
      - run: terraform validate && terraform test
  disposable-stack:
    runs-on: ubuntu-latest
    timeout-minutes: 20
    steps:
      - uses: actions/checkout@v4
        with:
          persist-credentials: false
      - uses: helm/kind-action@v1.12.0
        with:
          install_only: true
          version: v0.27.0
      - name: Verify rollback decisions and disposable deployment
        run: |
          bash tests/rollback.sh
          export MIGRATOR_PASSWORD=$(openssl rand -hex 24)
          export APP_PASSWORD=$(openssl rand -hex 24)
          export GRAFANA_PASSWORD=$(openssl rand -hex 24)
          trap 'docker compose down -v' EXIT
          docker compose config -q
          docker compose up -d --build --wait --wait-timeout 200 || { docker compose ps -a; docker compose logs --tail 25 identity core relay; exit 1; }
          curl -fsS --retry 5 --retry-connrefused http://127.0.0.1:5173/v1/system/ready
          curl -fsS http://127.0.0.1:5173/ | grep -q 'id="root"'
          docker compose exec -T prometheus promtool check config /etc/prometheus/prometheus.yml
          docker compose exec -T db createdb -U postgres docket_drill
          docker compose run --rm -T -e PGDATABASE=docket_drill -v "$PWD/infra/stream/drill.py:/stream/drill.py:ro" relay python drill.py
          bash tests/recovery.sh
          bash tests/cluster.sh
~~~~

## [.gitignore](../.gitignore)

- **10-13** · Keep provider downloads, local state and backups, variables and saved plans out of Git. The provider checksum lock stays tracked.

~~~~
node_modules/
dist/
target/
.env
.idea/
*.iml
__pycache__/
.venv/
.attach_pid*
.terraform/
*.tfstate*
*.tfvars
*.tfplan
~~~~

## [Dockerfile](../Dockerfile)

- **1-5** · Compile on Java 21 using Maven. Copy the POM and main sources into the builder. CI separately runs the tests, so the image assembly only packages the Spring executable.
- **6-8** · Start a smaller Java runtime. Install clamscan for the PDF gate and curl for readiness. Remove downloaded package lists in the same layer.
- **9-13** · Copy just the executable jar, drop root privileges and bind inside the container. Disable the external Python model because its native runtime is absent. Exec form lets Java receive termination signals.
- **14-18** · Build React from its checked lock file using Node 24. npm ci installs a clean tree, then TypeScript and Vite produce static assets.
- **19-22** · Serve the compiled output from an unprivileged Nginx image. Replace the default server configuration with the same-origin gateway.
- **23-30** · Build an independent Python runtime. Copy dependency pins before code to reuse the install layer. Run the relay without root and flush logs promptly.

~~~~
FROM maven:3.9-eclipse-temurin-21 AS build
WORKDIR /src
COPY services/filing-core/pom.xml .
COPY services/filing-core/src/main src/main
RUN mvn -B -DskipTests package

FROM eclipse-temurin:21-jre-jammy AS core
RUN apt-get update && apt-get install -y --no-install-recommends clamav curl && rm -rf /var/lib/apt/lists/*
WORKDIR /app
COPY --from=build /src/target/filing-core-*.jar app.jar
USER 10001
ENV SERVER_ADDRESS=0.0.0.0 DOCKET_AI_ENABLED=false
ENTRYPOINT ["java","-jar","app.jar"]

FROM node:24-alpine AS frontend
WORKDIR /web
COPY apps/web/ .
RUN npm ci && npm run build

FROM nginxinc/nginx-unprivileged:1.28-alpine AS gateway
COPY --from=frontend /web/dist/ /usr/share/nginx/html/
COPY infra/gateway.conf /etc/nginx/conf.d/default.conf

FROM python:3.12-slim AS relay
WORKDIR /stream
COPY infra/stream/requirements.txt .
RUN pip install --no-cache-dir -r requirements.txt
COPY infra/stream/relay.py .
USER 10001
CMD ["python","-u","relay.py"]
~~~~

## [apps/web/src/Filing.tsx](../apps/web/src/Filing.tsx)

- **11** · Accept an optional response so historical unanswered findings still render.
- **235** · Render submitted text as a proposed correction, retaining the original reason and source preview.

~~~~tsx
import { Sharing } from "./Portal";
import { Intelligence } from "./Intelligence";
import { Finance } from "./Finance";
import { Dispatch } from "./Dispatch";
import { useEffect, useState } from "react";

type DocumentRow = { id: string; filename: string; kind: string; state: string; revision: number;
  pages: number; searchable: boolean; digest: string; author: string; received: number; total: number };
type Packet = { id: string; stage: string; digest: string; manifest: string; previous?: string;
  defect?: string; defect_page?: number; resolution?: string; receipt?: string; registration?: string };
type Desk = { findings:{packet_id:string;ordinal:number;response?:string;category:string;page:number;reason:string;assignee:string}[];
  profile: string; checklist: string[];
  notes: {kind: string; event_date: string; actor: string; reference: string}[];
  rules: {id: string; source: string; valid_from?:string; valid_until?:string; extra: boolean; published?: string; retired?: string}[];
  documents: DocumentRow[]; packets: Packet[]; role: string; rehearsal: boolean; release: string };
type Props = { actor: string; code: string; csrf: string; matter: string };

function Preview({base,code,doc,start=1,label}:{start?:number;label?:string;base:string;code:string;doc:DocumentRow}) {
  const [page,setPage]=useState(0);
  const [image,setImage]=useState("");
  const [error,setError]=useState("");
  useEffect(()=>{
    setImage("");
    setError("");
    if (!page) return;
    const controller=new AbortController();
    let url="";
    void fetch(base+"/documents/"+doc.id+"/pages/"+page,{headers:{"X-Firm":code},signal:controller.signal})
      .then(async response=>{
        if (!response.ok || response.headers.get("Content-Type")!=="image/png") throw new Error();
        const blob=await response.blob();
        if (!controller.signal.aborted) {
          url=URL.createObjectURL(blob);
          setImage(url);
        }
      }).catch(()=>{if (!controller.signal.aborted) setError("Preview unavailable.");});
    return ()=>{controller.abort();if (url) URL.revokeObjectURL(url);};
  },[base,code,doc.id,page]);
  return <section>
    <button onClick={()=>setPage(page?0:start)}>{page?"Close preview":label??"Preview pages"}</button>
    {page>0 && <>
      <button disabled={page===1} onClick={()=>setPage(page-1)}>Previous page</button>
      <button disabled={page===doc.pages} onClick={()=>setPage(page+1)}>Next page</button>
      <p role="status">{doc.filename} · {page} / {doc.pages} {error}</p>
      {image && <img style={{maxWidth:"100%"}} src={image} alt={doc.filename+" page "+page} />}
    </>}
  </section>;
}

function Source({packet,page,docs,base,code}:{packet:Packet;page:number;docs:DocumentRow[];base:string;code:string}) {
  if (page===1) return <details><summary>Inspect index</summary><pre>{packet.manifest}</pre></details>;
  for (const line of packet.manifest.split("\n")) {
    const range=line.match(/ pp\. (\d+)-(\d+) ([a-f0-9-]{36}) /);
    if (!range || page<Number(range[1]) || page>Number(range[2])) continue;
    const doc=docs.find(d=>d.id===range[3]);
    const start=page-Number(range[1])+1;
    if (doc) return <Preview base={base} code={code} doc={doc} start={start}
      label={`Inspect ${doc.filename} v${doc.revision} page ${start}`} />;
  }
  return <p>Clear the document filter or inspect the full packet.</p>;
}

function differences(prior:string,current:string) {
  const ranges=(manifest:string)=>manifest.trim().split("\n").slice(1);
  const before=ranges(prior),after=ranges(current);
  return [...before.filter(row=>!after.includes(row)).map(row=>"Earlier · "+row),
    ...after.filter(row=>!before.includes(row)).map(row=>"Current · "+row)];
}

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
    <p>Provisional exercise · No court connection</p>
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
        <details><summary>Exercise rules and manual timeline</summary>
          <p>Profile-wide changes apply immediately to all unsent matters in this firm and require fresh review.</p>
          {desk.role === "OWNER" && <form onSubmit={e => {
            e.preventDefault();
            const data = new FormData(e.currentTarget);
            void run(() => api("/rules",{profile:desk.profile,source:data.get("source"),extra:data.has("extra"),
              start:data.get("start")||null,end:data.get("end")||null}));
          }}>
            <label>First valid IST date (optional)<input type="date" name="start" /></label>
            <label>First excluded IST date (optional)<input type="date" name="end" /></label>
            <label>Provisional rule source<input required name="source" maxLength={300} /></label>
            <label><input type="checkbox" name="extra" /> Require Vakalatnama in this exercise</label>
            <button>Propose change</button>
          </form>}
          {desk.rules.map(r => <p key={r.id}>{r.source} · {r.extra ? "Extra document" : "Base checklist"} ·
            {r.valid_from??"Unbounded"} to {r.valid_until??"unbounded"} · {r.retired ? "Archived" : r.published ?? "Pending"}
            {!r.published && desk.role === "ADVOCATE" && <>
              <button onClick={() => void run(() => api("/rules/"+r.id+"/publish",{}))}>Publish for firm</button>
              <button onClick={() => void run(() => api("/rules/"+r.id+"/reject",{}))}>Reject proposal</button>
            </>}
          </p>)}
          <form onSubmit={e => {
            e.preventDefault();
            const data = Object.fromEntries(new FormData(e.currentTarget));
            void run(() => api("/notes",data));
          }}>
            <label>Record type<select name="kind"><option>HEARING</option><option>ORDER</option></select></label>
            <label>Event date<input required name="date" type="date" /></label>
            <label>Manual reference<input required name="reference" maxLength={300} /></label>
            <button>Record manual event</button>
          </form>
          {desk.notes.map((n,i) => <p key={i}>{n.event_date} · {n.kind} · {n.reference} · {n.actor}</p>)}
        </details>
        <Intelligence key={desk.documents.map(d=>d.id+d.state).join()} code={code} csrf={csrf} matter={matter}
          docs={desk.documents} reviewer={desk.role==="ADVOCATE"} reload={()=>run()} />
        {desk.documents.map(d => <div key={d.id}>
          <p>{d.filename} v{d.revision} · {d.kind} · {d.state} · {d.received}/{d.total} bytes</p>
          {d.state === "READY" && <>
            <button onClick={() => void run(() => api("/documents/" + d.id, undefined, undefined, d.filename))}>
              Original · {d.pages} pages</button>
            <Preview base={base} code={code} doc={d} />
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
        <p>Include {desk.checklist.join(", ")}. Check signature evidence, typography, accessibility,
          handwriting, attachments and respondent notices manually.</p>
        <label>Review evidence or correction explanation
          <textarea placeholder="One resolution per line in finding order" value={notes} onChange={e => setNotes(e.target.value)} maxLength={1000} />
        </label>
        <button disabled={!order.length} onClick={() => void run(async () => {
          await api("/packets", { order: order.map(x => x.id), resolution: notes });
          setNotes("");
        })}>Assemble review PDF</button>
        {desk.role === "ADVOCATE" && <Sharing code={code} csrf={csrf} matter={matter} docs={desk.documents} />}
        {desk.role === "ADVOCATE" && <Dispatch code={code} csrf={csrf} matter={matter} packets={desk.packets} />}
        {desk.packets.map(p => <article key={p.id}>
          <h4>{p.stage} · Simulation</h4>
          <p>Packet {p.id} · Matter {matter}</p>
          <pre>{p.manifest}</pre>
          {p.previous && <details><summary>Replaces {p.previous} · {p.resolution}</summary>
            <p>Changed source entries and page ranges</p>
            <pre>{differences(desk.packets.find(x=>x.id===p.previous)?.manifest??"",p.manifest).join("\n")}</pre>
            <p>Prior index and page ranges</p>
            <pre>{desk.packets.find(x => x.id === p.previous)?.manifest}</pre>
          </details>}
          {p.defect && <p>Page {p.defect_page} · {p.defect}</p>}
          {desk.findings.filter(f=>f.packet_id===p.id).map(f=><section key={f.ordinal}>
            <p>{f.ordinal}. {f.category} · page {f.page} · {f.reason} · assigned to {f.assignee}</p>
            {f.response && <p>Proposed correction for review · {f.response}</p>}
            <Source packet={p} page={f.page} docs={desk.documents} base={base} code={code} />
            {desk.role==="ADVOCATE" && !desk.packets.some(n=>n.previous===p.id && n.stage!=="SUPERSEDED") &&
              <form onSubmit={e=>{
                e.preventDefault();
                const subject=new FormData(e.currentTarget).get("subject");
                void run(()=>api("/packets/"+p.id+"/findings/"+f.ordinal,{subject}));
              }}>
                <label>Assigned member ID<input name="subject" required /></label>
                <button>Delegate finding</button>
              </form>}
          </section>)}
          <p>{p.receipt} {p.registration}</p>
          {desk.role === "ADVOCATE" && p.stage !== "REVIEW" && <Finance code={code} csrf={csrf} matter={matter} packet={p.id} />}
          {desk.role === "ADVOCATE" && <>
            <button onClick={() => void run(() => api("/packets/" + p.id, undefined, undefined,
              "SIMULATION-" + p.id + ".pdf"))}>Download review PDF</button>
            {p.stage === "REVIEW" && <button disabled={!notes.trim()} onClick={() => void run(() =>
              api("/packets/" + p.id + "/approve", { note: notes }, p.digest))}>Approve reviewed revision</button>}
            {p.stage === "APPROVED" && desk.rehearsal && <button onClick={() => void run(() =>
              api("/packets/" + p.id + "/rehearse", {}, p.digest))}>Queue filing simulation</button>}
          </>}
        </article>)}
      </>}
    </fieldset>
    <p role="status">{message}</p>
  </details>;
}
~~~~

## [compose.yaml](../compose.yaml)

- **1-4** · Give the stack its own network and volume prefix. Choose a PostgreSQL 16 server for the existing schema.
- **5-8** · Select the initial database. Require separate migrator and application passwords before rendering the stack.
- **9-11** · Persist database files. Source the read-only bootstrap script only when creating a fresh volume.
- **12-16** · Test TCP availability so the temporary initialization server cannot count as healthy. Bound the retry window.
- **17-21** · Import the exercise realm into development Keycloak. Only loopback publishes the browser issuer port.
- **22-26** · Open a TCP descriptor in Bash, request the actual realm and check HTTP success. The doubled dollar escapes Compose substitution. Retry during realm import.
- **27-30** · Name the local core image and share the identity container network namespace. This lets Spring and the browser use the same loopback issuer URL.
- **31-34** · Wait for both dependencies and select the Keycloak profile.
- **35-40** · Pass the internal JDBC hostname and separate database identities. Mount scanner definitions read-only in the core container.
- **41-45** · Require readiness through the HTTP server and database, with bounded startup retries.
- **46-51** · An explicit scanner profile runs the database updater as the scanner user. Only this job needs write access to definitions.
- **52-56** · Build the gateway after core readiness and expose the existing local frontend port.
- **57-61** · Start one broker that also runs the KRaft controller. One node reduces lab overhead and has no redundancy.
- **62-67** · Bind the two listeners. Advertise internal DNS and configure the controller quorum, lab plaintext protocols and single-copy offsets.
- **68-73** · Build the separate relay. Retry a failed process. Require migrated tables before polling and let the Kafka client negotiate availability.
- **74-79** · Pass libpq variables for the restricted database user and the internal Kafka bootstrap address.
- **80-85** · Scrape from the internal network using read-only configuration. Bind the query interface to the local computer.
- **86-92** · Require a local Grafana administrator password, disable reporting, provision the data source and bind the UI on loopback.
- **93-95** · Name the durable database and scanner volumes. Other services are disposable.

~~~~yaml
name: docket-lab
services:
  db:
    image: postgres:16-alpine
    environment:
      POSTGRES_DB: docket
      POSTGRES_PASSWORD: ${MIGRATOR_PASSWORD:?set MIGRATOR_PASSWORD}
      DOCKET_PASSWORD: ${APP_PASSWORD:?set APP_PASSWORD}
    volumes:
      - pg:/var/lib/postgresql/data
      - ./infra/init.sh:/docker-entrypoint-initdb.d/init.sh:ro
    healthcheck:
      test: [CMD, pg_isready, -h, 127.0.0.1, -U, postgres, -d, docket]
      interval: 3s
      timeout: 3s
      retries: 30
  identity:
    image: quay.io/keycloak/keycloak:26.4.7
    command: [start-dev, --http-port=8180, --http-host=0.0.0.0, --import-realm]
    ports: ["127.0.0.1:8180:8180"]
    volumes: ["./infra/docket-realm.json:/opt/keycloak/data/import/docket-realm.json:ro"]
    healthcheck:
      test: [CMD, bash, -ec, "exec 3<>/dev/tcp/127.0.0.1/8180; printf 'GET /realms/docket HTTP/1.1\r\nHost: 127.0.0.1:8180\r\nConnection: close\r\n\r\n' >&3; read -r status <&3; [[ $$status == *200* ]]"]
      interval: 5s
      timeout: 4s
      retries: 36
  core:
    image: docket-core:lab
    build: {context: ., target: core}
    network_mode: service:identity
    depends_on:
      db: {condition: service_healthy}
      identity: {condition: service_healthy}
    environment:
      SPRING_PROFILES_ACTIVE: keycloak
      DOCKET_URL: jdbc:postgresql://db:5432/docket
      DOCKET_MIGRATOR: postgres
      DOCKET_MIGRATOR_PASSWORD: ${MIGRATOR_PASSWORD}
      DOCKET_PASSWORD: ${APP_PASSWORD}
    volumes: ["clam:/var/lib/clamav:ro"]
    healthcheck:
      test: [CMD, curl, -fsS, http://127.0.0.1:8080/v1/system/ready]
      interval: 5s
      timeout: 4s
      retries: 30
  definitions:
    build: {context: ., target: core}
    profiles: [scanner]
    user: clamav
    entrypoint: [freshclam, --stdout]
    volumes: ["clam:/var/lib/clamav"]
  gateway:
    build: {context: ., target: gateway}
    depends_on:
      core: {condition: service_healthy}
    ports: ["127.0.0.1:5173:8080"]
  kafka:
    image: apache/kafka:3.9.1
    environment:
      KAFKA_NODE_ID: 1
      KAFKA_PROCESS_ROLES: broker,controller
      KAFKA_LISTENERS: PLAINTEXT://:9092,CONTROLLER://:9093
      KAFKA_ADVERTISED_LISTENERS: PLAINTEXT://kafka:9092
      KAFKA_CONTROLLER_LISTENER_NAMES: CONTROLLER
      KAFKA_CONTROLLER_QUORUM_VOTERS: 1@kafka:9093
      KAFKA_LISTENER_SECURITY_PROTOCOL_MAP: CONTROLLER:PLAINTEXT,PLAINTEXT:PLAINTEXT
      KAFKA_OFFSETS_TOPIC_REPLICATION_FACTOR: 1
  relay:
    build: {context: ., target: relay}
    restart: on-failure
    depends_on:
      core: {condition: service_healthy}
      kafka: {condition: service_started}
    environment:
      PGHOST: db
      PGDATABASE: docket
      PGUSER: docket_app
      PGPASSWORD: ${APP_PASSWORD}
      BROKERS: kafka:9092
  prometheus:
    image: prom/prometheus:v3.4.1
    volumes:
      - ./infra/monitor/prometheus.yml:/etc/prometheus/prometheus.yml:ro
      - ./infra/monitor/alerts.yml:/etc/prometheus/alerts.yml:ro
    ports: ["127.0.0.1:9090:9090"]
  grafana:
    image: grafana/grafana:12.0.2
    environment:
      GF_SECURITY_ADMIN_PASSWORD: ${GRAFANA_PASSWORD:?set GRAFANA_PASSWORD}
      GF_ANALYTICS_REPORTING_ENABLED: "false"
    volumes: ["./infra/monitor/source.yml:/etc/grafana/provisioning/datasources/source.yml:ro"]
    ports: ["127.0.0.1:3000:3000"]
volumes:
  pg:
  clam:
~~~~

## [infra/aws/.terraform.lock.hcl](../infra/aws/.terraform.lock.hcl)

- **1-10** · Terraform generated these checksums for the chosen provider. Verify against the reviewed lock during initialization. Rebuild locks for additional platforms from trusted provider archives.

~~~~hcl
# This file is maintained automatically by "terraform init".
# Manual edits may be lost in future updates.

provider "registry.terraform.io/hashicorp/aws" {
  version     = "5.100.0"
  constraints = "5.100.0"
  hashes = [
    "h1:edXOJWE4ORX8Fm+dpVpICzMZJat4AX0VRCAy/xkcOc0=",
  ]
}
~~~~

## [infra/aws/main.tf](../infra/aws/main.tf)

- **1-9** · Constrain Terraform to the compatible major series. Select one exact AWS provider so plan tests are reproducible.
- **10-17** · Choose Mumbai and attach common ownership and stage tags to supported resources.
- **18-25** · Require a positive operator estimate inside the proposed 50 USD lab ceiling. This validates the supplied input, not a live pricing calculation.
- **26-30** · Mark the alert email sensitive in plan output. State still needs private storage.
- **31-36** · Define an account-level monthly cost budget in USD. The budget name labels the exercise and does not filter spending.
- **37-45** · Request an actual-spend email beyond 80 percent. A delayed alert cannot stop charges.
- **46-50** · Create an isolated IPv4 address space with DNS hostnames. No public gateway is declared.
- **51-58** · Create two private subnets in distinct zones. Add eight network bits and vary the subnet number. Disable automatic public IPs.
- **59-62** · Pass both subnet IDs to an RDS subnet group to constrain database placement.
- **63-66** · Give future application instances a dedicated security group identity.
- **67-76** · Admit only PostgreSQL TCP traffic from that application group on 5432.
- **77-84** · Define the complementary outbound rule on the application group using the database group as destination.
- **85-91** · Create the budget before requesting a single small PostgreSQL instance with 20 GiB storage.
- **92-98** · Choose database and owner names. Delegate password generation to RDS. Request encrypted private storage and the restricted subnet and firewall groups.
- **99-106** · Retain seven days of backups. Require service deletion protection, a final snapshot and Terraform destroy protection. A reused snapshot name must be reviewed before retirement.
- **107-113** · Reserve a repository for the core image. Keep tags immutable and request image scans on push.

~~~~tf
terraform {
  required_version = ">= 1.10, < 2.0"
  required_providers {
    aws = {
      source  = "hashicorp/aws"
      version = "5.100.0"
    }
  }
}

provider "aws" {
  region = "ap-south-1"
  default_tags {
    tags = { Project = "DocketTrail", Environment = "staging" }
  }
}

variable "reviewed_monthly_usd" {
  type = number
  validation {
    condition     = var.reviewed_monthly_usd > 0 && var.reviewed_monthly_usd <= 50
    error_message = "Review a positive estimate within the 50 USD lab limit."
  }
}

variable "alert_email" {
  type      = string
  sensitive = true
}

resource "aws_budgets_budget" "lab" {
  name         = "docket-staging"
  budget_type  = "COST"
  limit_amount = "50"
  limit_unit   = "USD"
  time_unit    = "MONTHLY"
  notification {
    comparison_operator        = "GREATER_THAN"
    threshold                  = 80
    threshold_type             = "PERCENTAGE"
    notification_type          = "ACTUAL"
    subscriber_email_addresses = [var.alert_email]
  }
}

resource "aws_vpc" "lab" {
  cidr_block           = "10.81.0.0/16"
  enable_dns_hostnames = true
}

resource "aws_subnet" "db" {
  for_each                = { "ap-south-1a" = 1, "ap-south-1b" = 2 }
  vpc_id                  = aws_vpc.lab.id
  availability_zone       = each.key
  cidr_block              = cidrsubnet(aws_vpc.lab.cidr_block, 8, each.value)
  map_public_ip_on_launch = false
}

resource "aws_db_subnet_group" "private" {
  subnet_ids = [for subnet in aws_subnet.db : subnet.id]
}

resource "aws_security_group" "app" {
  vpc_id = aws_vpc.lab.id
}

resource "aws_security_group" "db" {
  vpc_id = aws_vpc.lab.id
  ingress {
    protocol        = "tcp"
    from_port       = 5432
    to_port         = 5432
    security_groups = [aws_security_group.app.id]
  }
}

resource "aws_vpc_security_group_egress_rule" "database" {
  security_group_id            = aws_security_group.app.id
  referenced_security_group_id = aws_security_group.db.id
  ip_protocol                  = "tcp"
  from_port                    = 5432
  to_port                      = 5432
}

resource "aws_db_instance" "lab" {
  depends_on                  = [aws_budgets_budget.lab]
  identifier                  = "docket-staging"
  engine                      = "postgres"
  instance_class              = "db.t4g.micro"
  allocated_storage           = 20
  db_name                     = "docket"
  username                    = "docket_migrator"
  manage_master_user_password = true
  storage_encrypted           = true
  publicly_accessible         = false
  db_subnet_group_name        = aws_db_subnet_group.private.name
  vpc_security_group_ids      = [aws_security_group.db.id]
  backup_retention_period     = 7
  deletion_protection         = true
  skip_final_snapshot         = false
  final_snapshot_identifier   = "docket-staging-final"
  lifecycle {
    prevent_destroy = true
  }
}

resource "aws_ecr_repository" "core" {
  name                 = "docket-staging"
  image_tag_mutability = "IMMUTABLE"
  image_scanning_configuration {
    scan_on_push = true
  }
}
~~~~

## [infra/aws/staging.tftest.hcl](../infra/aws/staging.tftest.hcl)

- **1-5** · Replace the provider with a test double and supply a synthetic estimate and reserved example email. No AWS credentials or resources participate.
- **6-12** · Evaluate the plan and assert that the database stays private, encrypted and deletion protected.
- **13-19** · Set the test amount above the ceiling. Require the variable check itself to reject the configuration.

~~~~hcl
mock_provider "aws" {}
variables {
  reviewed_monthly_usd = 1
  alert_email          = "lab@example.invalid"
}
run "private_database" {
  command = plan
  assert {
    condition     = !aws_db_instance.lab.publicly_accessible && aws_db_instance.lab.storage_encrypted && aws_db_instance.lab.deletion_protection
    error_message = "Database exposure, encryption or deletion guard failed."
  }
}
run "reject_over_limit" {
  command = plan
  variables {
    reviewed_monthly_usd = 51
  }
  expect_failures = [var.reviewed_monthly_usd]
}
~~~~

## [infra/gateway.conf](../infra/gateway.conf)

- **1-6** · Listen on an unprivileged port. Avoid request access logs and keep only critical errors. Point to built assets and limit request size.
- **7-13** · Forward application and authentication routes through the shared identity namespace. Retain the browser host, overwrite forwarding metadata and forbid cached private responses even on errors.
- **14-16** · Cache fingerprinted public static resources only. A changed Vite asset has a different URL.
- **17-21** · Resolve local files and fall back to the client entry page. Revalidate HTML to discover new hashes.

~~~~conf
server {
    listen 8080;
    access_log off;
    error_log /dev/stderr crit;
    root /usr/share/nginx/html;
    client_max_body_size 26m;
    location ~ ^/(v1/|oauth2/|login/|logout$) {
        proxy_pass http://identity:8080;
        proxy_set_header Host $http_host;
        proxy_set_header X-Forwarded-For $remote_addr;
        proxy_cache off;
        add_header Cache-Control "private, no-store" always;
    }
    location /assets/ {
        add_header Cache-Control "public, max-age=31536000, immutable";
    }
    location / {
        try_files $uri /index.html;
        add_header Cache-Control no-cache;
    }
}
~~~~

## [infra/init.sh](../infra/init.sh)

- **1-4** · Stop on shell or SQL errors. Pass the application password as a psql variable and quote it as a SQL literal. Create a login without ownership privileges. Flyway assigns individual grants.

~~~~sh
set -eu
psql -v ON_ERROR_STOP=1 --username "$POSTGRES_USER" --dbname "$POSTGRES_DB" --set=app_password="$DOCKET_PASSWORD" <<'SQL'
CREATE ROLE docket_app LOGIN PASSWORD :'app_password';
SQL
~~~~

## [infra/k8s/canary.sh](../infra/k8s/canary.sh)

- **1-4** · Stop on failed transforms. Extract the deployment and service before the autoscaler. Rewrite top-level names, selectors and replica count so the candidate serves only its own traffic.

~~~~sh
set -euo pipefail
sed '/^apiVersion: autoscaling/q' infra/k8s/core.yaml |
  sed -e '/^apiVersion: autoscaling/d' -e 's/replicas: 2/replicas: 1/' \
      -e 's/^  name: core$/  name: canary/' -e 's/app: core/app: canary/g'
~~~~

## [infra/k8s/core.yaml](../infra/k8s/core.yaml)

- **1-10** · Declare two pods, require five stable seconds and roll one extra replica before draining a working pod.
- **11-17** · Match the template labels, turn off automatic service credentials and allow time for shutdown.
- **18-23** · Use the runtime syscall profile and a numeric non-root account. The container list begins here.
- **24-28** · Select the lab image, prefer a loaded copy and inject database settings through a precreated secret. Declare the internal application port.
- **29-34** · Forbid privilege escalation, drop extra capabilities and make the root filesystem read-only. Mount a dedicated writable scratch path.
- **35-37** · Reserve CPU and memory for scheduling. Bound the container to one CPU and 1 GiB.
- **38-41** · Give Spring up to roughly three minutes to start before applying normal health checks.
- **42-45** · Check database readiness before serving traffic. Slow readiness removes the endpoint from service routing.
- **46-51** · Liveness checks the process independently of database recovery. Limit scratch volume consumption.
- **52-60** · Publish a cluster-only service for matching pods. ClientIP affinity is a lab aid. A restarted pod can lose its local login session.
- **61-69** · Bind the autoscaler to this deployment. Bound requested replicas between two and four.
- **70-75** · Use CPU utilization relative to requests, with a target of 65 percent. A metrics provider must be installed to drive scaling.
- **76-83** · Select only stable core pods for the disruption budget and retain one available replica during voluntary evictions.

~~~~yaml
apiVersion: apps/v1
kind: Deployment
metadata:
  name: core
spec:
  replicas: 2
  minReadySeconds: 5
  strategy:
    rollingUpdate: {maxUnavailable: 0, maxSurge: 1}
  selector:
    matchLabels: {app: core}
  template:
    metadata:
      labels: {app: core}
    spec:
      automountServiceAccountToken: false
      terminationGracePeriodSeconds: 45
      securityContext:
        runAsNonRoot: true
        runAsUser: 10001
        seccompProfile: {type: RuntimeDefault}
      containers:
        - name: core
          image: docket-core:lab
          imagePullPolicy: IfNotPresent
          envFrom:
            - secretRef: {name: docket-core}
          ports: [{containerPort: 8080}]
          securityContext:
            allowPrivilegeEscalation: false
            readOnlyRootFilesystem: true
            capabilities: {drop: ["ALL"]}
          volumeMounts:
            - {name: tmp, mountPath: /tmp}
          resources:
            requests: {cpu: 250m, memory: 384Mi}
            limits: {cpu: "1", memory: 1Gi}
          startupProbe:
            httpGet: {path: /v1/system/status, port: 8080}
            failureThreshold: 36
            periodSeconds: 5
          readinessProbe:
            httpGet: {path: /v1/system/ready, port: 8080}
            periodSeconds: 5
            timeoutSeconds: 3
          livenessProbe:
            httpGet: {path: /v1/system/status, port: 8080}
            periodSeconds: 15
      volumes:
        - name: tmp
          emptyDir: {sizeLimit: 256Mi}
---
apiVersion: v1
kind: Service
metadata:
  name: core
spec:
  selector: {app: core}
  sessionAffinity: ClientIP
  ports: [{name: http, port: 8080, targetPort: 8080}]
---
apiVersion: autoscaling/v2
kind: HorizontalPodAutoscaler
metadata:
  name: core
spec:
  scaleTargetRef: {apiVersion: apps/v1, kind: Deployment, name: core}
  minReplicas: 2
  maxReplicas: 4
  metrics:
    - type: Resource
      resource:
        name: cpu
        target: {type: Utilization, averageUtilization: 65}
---
apiVersion: policy/v1
kind: PodDisruptionBudget
metadata:
  name: core
spec:
  minAvailable: 1
  selector:
    matchLabels: {app: core}
~~~~

## [infra/k8s/release.sh](../infra/k8s/release.sh)

- **1-4** · Fail on missing arguments or pipeline errors. Check an immutable SHA-256 image reference and constrain kubectl to an explicit context and lab namespace.
- **5-6** · Capture the exact current image before mutation. Refuse a tag-only baseline because rollback needs an immutable target.
- **7-10** · Wait for the rollout and request readiness through the Kubernetes service proxy. A failed rollout short-circuits the request.
- **11-12** · Update the separate candidate and require its probe before changing stable pods.
- **13-18** · Promote the same artifact. If the stable probe fails, restore the recorded image, verify it and report failure to the caller. Leave database history intact.

~~~~sh
set -euo pipefail
image=${1:?supply an immutable image}
[[ $image =~ ^[a-z0-9./:_-]+@sha256:[a-f0-9]{64}$ ]]
k() { kubectl --context "${LAB_CONTEXT:?}" -n docket-lab "$@"; }
previous=$(k get deployment core -o jsonpath='{.spec.template.spec.containers[0].image}')
[[ $previous =~ @sha256:[a-f0-9]{64}$ ]]
probe() {
  k rollout status deployment/"$1" --timeout=180s &&
  k get --raw "/api/v1/namespaces/docket-lab/services/http:$1:http/proxy/v1/system/ready" >/dev/null
}
k set image deployment/canary core="$image"
probe canary
k set image deployment/core core="$image"
if ! probe core; then
  k set image deployment/core core="$previous"
  probe core
  exit 1
fi
~~~~

## [infra/monitor/alerts.yml](../infra/monitor/alerts.yml)

- **1-6** · Group operational alerts. Wait for a minute of missed relay health to avoid paging for short restarts.
- **7-9** · Flag sustained unreceived signals after five minutes. This also fires on a continuously busy queue and does not measure the oldest event.

~~~~yml
groups:
  - name: delivery
    rules:
      - alert: RelayUnavailable
        expr: up{job="relay"} == 0
        for: 1m
      - alert: UnobservedSignals
        expr: docket_unreceived > 0
        for: 5m
~~~~

## [infra/monitor/prometheus.yml](../infra/monitor/prometheus.yml)

- **1-3** · Set a ten-second scrape interval and load the alert rules from the container mount.
- **4-7** · Discover the relay metrics endpoint by internal Compose DNS. No public metrics port is needed.

~~~~yml
global:
  scrape_interval: 10s
rule_files: [/etc/prometheus/alerts.yml]
scrape_configs:
  - job_name: relay
    static_configs:
      - targets: ["relay:9108"]
~~~~

## [infra/monitor/source.yml](../infra/monitor/source.yml)

- **1-7** · Provision a default Prometheus connection in Grafana. Proxy queries from the Grafana server to internal DNS, keeping browser configuration simple.

~~~~yml
apiVersion: 1
datasources:
  - name: Docket
    type: prometheus
    access: proxy
    url: http://prometheus:9090
    isDefault: true
~~~~

## [infra/stream/drill.py](../infra/stream/drill.py)

- **1-7** · Read the test environment, use a monotonic timer and generate unique Kafka topics. Import real production relay operations and broker administration.
- **8-13** · Require the disposable database. Create session-private copies of the two operational tables so the destructive reset cannot affect persistent data.
- **14-17** · Create a single-partition test topic with one replica. Wait for creation before opening the clients.
- **18-23** · Model an exception in the publish-to-commit window. Broker acknowledgements remain durable while the database transaction rolls back.
- **24-28** · Clear only the temporary tables and generate 25 fresh opaque events per mode.
- **29-36** · Exercise the metrics query and check the database for exactly one effect per input.
- **37-45** · Start timing after seeding. In replay mode intentionally interrupt the first publication. Only the planned exception is suppressed.
- **46-52** · Send the batch, wait for zero, 25 or 50 deliveries depending on mode and fail on incomplete consumption. Verify durable effects before printing elapsed time.
- **53-56** · Close both clients and delete only this run's random Kafka topic.

~~~~python
import os
import time
from uuid import uuid4

import relay
from confluent_kafka.admin import AdminClient, NewTopic

if os.environ["PGDATABASE"] != "docket_drill":
    raise RuntimeError("Use a disposable docket_drill database")
db = relay.connect()
with db, db.cursor() as cur:
    cur.execute("create temporary table signal_outbox(id uuid primary key default gen_random_uuid(), trace uuid, created timestamptz default now(), published timestamptz)")
    cur.execute("create temporary table signal_receipt(id uuid primary key)")
topic = "drill-" + str(uuid4())
admin = AdminClient({"bootstrap.servers": os.environ["BROKERS"]})
admin.create_topics([NewTopic(topic, 1, 1)])[topic].result(20)
producer, consumer = relay.clients(topic)


def crash():
    raise InterruptedError("Injected failure after acknowledgement")


def load():
    with db, db.cursor() as cur:
        cur.execute("truncate pg_temp.signal_receipt,pg_temp.signal_outbox")
        cur.execute("insert into signal_outbox(trace) select gen_random_uuid() from generate_series(1,25)")


def verify():
    relay.measure(db)
    with db, db.cursor() as cur:
        cur.execute("select count(*) from signal_receipt")
        assert cur.fetchone()[0] == 25


try:
    for mode in ("direct", "broker", "replay"):
        load()
        start = time.monotonic()
        if mode == "replay":
            try:
                relay.publish(db, producer, topic, crash)
            except InterruptedError:
                pass
        relay.publish(db, None if mode == "direct" else producer, topic)
        remaining = {"direct": 0, "broker": 25, "replay": 50}[mode]
        while remaining and time.monotonic() - start < 40:
            remaining -= relay.consume(db, consumer)
        assert remaining == 0
        verify()
        print(mode, round(time.monotonic() - start, 3), "seconds", flush=True)
finally:
    consumer.close()
    db.close()
    admin.delete_topics([topic])[topic].result(20)
~~~~

## [infra/stream/relay.py](../infra/stream/relay.py)

- **1-7** · Read deployment configuration from the environment. Parse opaque UUIDs, access PostgreSQL and Kafka and expose numeric metrics.
- **8-14** · Name a versioned event stream. Track current queue sizes with gauges and observations with counters. Avoid subject, matter, filename and other high-cardinality labels.
- **15-19** · The driver reads standard PG variables. Bound connection and statement time so dependency failures cannot leave the relay waiting indefinitely.
- **20-23** · Share broker addresses. Limit client logging and enable idempotent producer retries. Bound each record's delivery window.
- **24-28** · Assign one durable projection group per topic. Consume from the start on first use and require explicit commits after database success.
- **29-36** · Insert a receipt only for an existing source event. The unique receipt key absorbs replays. Increment a process counter for the attempted outcome. Durable counts come from PostgreSQL.
- **37-43** · Enter a transaction. Lock an ordered batch of at most 25 pending rows, skipping other workers. Collect broker callback failures in a local list.
- **44-49** · The direct control writes receipts locally. The broker path sends only event and trace UUIDs. The callback records delivery errors for the whole batch.
- **50-53** · Flush and verify acknowledgements. Raise before stamping publication on any failure. The optional test hook interrupts precisely after acknowledgement.
- **54-57** · Stamp successfully handled events and return their count. The transaction context commits normal returns and rolls back exceptions.
- **58-63** · Fetch up to 50 messages at a time. Raise on broker errors so the restart policy retries from committed offsets.
- **64-69** · Parse both UUIDs and require the exact pair in the outbox. An unknown pair cannot manufacture a receipt.
- **70-73** · Commit the idempotent database effect before synchronously advancing its Kafka offset. Log the canonical trace alone. An interruption between the commits can repeat delivery safely.
- **74-84** · Count unpublished and unmatched rows using the outbox and a left join. Update the gauges after a successful read.
- **85-91** · Open the metrics endpoint, broker clients and database connection. Run until stopped.
- **92-99** · Measure lag, send a batch and handle arrivals. On failure report a generic event and exit with a failure so the container restarts. Do not print the payload.
- **100-106** · Close resources during unwinding. The module guard permits the drill to import the very same functions without starting the worker.

~~~~python
import os
from uuid import UUID

import psycopg2
from confluent_kafka import Consumer, Producer
from prometheus_client import Counter, Gauge, start_http_server

TOPIC = "docket.notice.created.v1"
backlog = Gauge("docket_unpublished", "Waiting signals")
pending = Gauge("docket_unreceived", "Signals without receipts")
errors = Counter("docket_relay_errors", "Relay failures")
effects = Counter("docket_receipts", "First observations")
duplicates = Counter("docket_duplicates", "Replayed signals")


def connect():
    return psycopg2.connect(connect_timeout=4, options="-c statement_timeout=5000")


def clients(topic=TOPIC):
    common = {"bootstrap.servers": os.environ["BROKERS"], "log_level": 0}
    producer = Producer({**common, "enable.idempotence": True, "message.timeout.ms": 8000})
    consumer = Consumer({**common, "group.id": topic + ".projection",
                         "enable.auto.commit": False, "auto.offset.reset": "earliest"})
    consumer.subscribe([topic])
    return producer, consumer


def project(cur, event):
    cur.execute("""insert into signal_receipt(id) select id from signal_outbox
                   where id=%s on conflict do nothing""", (event,))
    if cur.rowcount:
        effects.inc()
    else:
        duplicates.inc()


def publish(db, producer, topic=TOPIC, after_ack=None):
    with db, db.cursor() as cur:
        cur.execute("""select id::text,trace::text from signal_outbox where published is null
                       order by created,id limit 25 for update skip locked""")
        batch = cur.fetchall()
        failed = []
        for event, trace in batch:
            if producer is None:
                project(cur, event)
            else:
                producer.produce(topic, key=event, value=trace,
                                 on_delivery=lambda err, msg: failed.append(err) if err else None)
        if producer is not None and (producer.flush(10) or failed):
            raise RuntimeError("Broker acknowledgement incomplete")
        if batch and after_ack:
            after_ack()
        cur.executemany("update signal_outbox set published=now() where id=%s",
                        [(event,) for event, _ in batch])
        return len(batch)


def consume(db, consumer):
    messages = consumer.consume(50, timeout=0.4)
    for msg in messages:
        if msg.error():
            raise RuntimeError("Broker unavailable")
        event = str(UUID(msg.key().decode()))
        trace = str(UUID(msg.value().decode()))
        with db, db.cursor() as cur:
            cur.execute("select 1 from signal_outbox where id=%s and trace=%s", (event, trace))
            if not cur.fetchone():
                raise ValueError("Unknown signal")
            project(cur, event)
        consumer.commit(message=msg, asynchronous=False)
        print("projected trace=" + trace, flush=True)
    return len(messages)


def measure(db):
    with db, db.cursor() as cur:
        cur.execute("""select count(*) filter(where published is null),
                       count(*) filter(where r.id is null) from signal_outbox s
                       left join signal_receipt r using(id)""")
        waiting, missing = cur.fetchone()
        backlog.set(waiting)
        pending.set(missing)


def main():
    start_http_server(9108)
    producer, consumer = clients()
    db = connect()
    try:
        while True:
            try:
                measure(db)
                publish(db, producer)
                consume(db, consumer)
            except Exception:
                errors.inc()
                print("relay interrupted", flush=True)
                raise
    finally:
        consumer.close()
        db.close()


if __name__ == "__main__":
    main()
~~~~

## [infra/stream/requirements.txt](../infra/stream/requirements.txt)

- **1-3** · Pin the native Kafka binding for delivery callbacks, the PostgreSQL client for transactions and the Prometheus client for scrape output.

~~~~txt
confluent-kafka==2.8.2
psycopg2-binary==2.9.10
prometheus-client==0.21.1
~~~~

## [services/filing-core/src/main/java/in/demo/filing/organisation/Access.java](../services/filing-core/src/main/java/in/demo/filing/organisation/Access.java)

- **21** · Allow unauthenticated process and readiness probes without returning private details. The internal GET route performs its own firm-bound bearer check in References. All ordinary routes retain the session requirement.

~~~~java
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
                .requestMatchers("/v1/system/status", "/v1/system/ready", "/v1/internal/receipts/*").permitAll()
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
~~~~

## [services/filing-core/src/main/java/in/demo/filing/organisation/Filing.java](../services/filing-core/src/main/java/in/demo/filing/organisation/Filing.java)

- **176** · Fetch reference and proposed response with each finding for the existing assigned staff desk.

~~~~java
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
    record Finding(String category,String note,int page) {}
    record Decision(String action, String note, int page, String category, List<Finding> extra) {}
    record Delegate(String subject) {}
    record Context(UUID firm, UUID matter, String actor, long version, Team.Role role, Rules rules, String profile) {}
    static final String RELEASE = "TG-HC-WRIT-DEMO-2026-06-v1";
    private final Matters cases;
    private final Billing billing;
    private final JdbcTemplate db;
    private final Scope scope;
    private final Team team;
    private final Vault vault;
    private final String reviewer;
    private final boolean rehearsal;

    Filing(Billing billing, Matters cases, JdbcTemplate db, Scope scope, Team team, Vault vault,
           @Value("${docket.reviewer:}") String reviewer,
           @Value("${docket.zero-fee-rehearsal:false}") boolean rehearsal) {
        this.cases = cases;
        this.billing = billing;
        this.db = db;
        this.scope = scope;
        this.team = team;
        this.vault = vault;
        this.reviewer = reviewer;
        this.rehearsal = rehearsal;
    }

    record Proposal(String profile, String source, boolean extra, java.time.LocalDate start, java.time.LocalDate end) {}
    record Entry(String kind, java.time.LocalDate date, String reference) {}
    record Rules(String release, String title, List<String> checklist) {}

    private Rules rules(UUID firm, String profile, String type) {
        boolean district = profile.equals("district-civil-demo");
        if (!district && !profile.equals("telangana-writ-demo")) throw new IllegalStateException("Unknown profile");
        String title = district ? "District civil suit" : "Telangana High Court - Civil writ";
        String release = district ? "DISTRICT-DEMO-v1" : RELEASE;
        var checklist = new ArrayList<>(List.of("PETITION","ANNEXURE"));
        if (!district) checklist.add("AFFIDAVIT");
        var active = db.queryForList("""
            select id,extra,coalesce(daterange(valid_from,valid_until,'[)') @>
            (current_timestamp at time zone 'Asia/Kolkata')::date,false) as valid from rule_revision where firm_id=? and profile=? and published is not null and retired is null
            """,firm,profile);
        if (active.size()>1 || active.size()==1 && !Boolean.TRUE.equals(active.get(0).get("valid")))
            return new Rules("PAUSED_REVIEW",title,List.of());
        if (!active.isEmpty()) {
            release += "-" + active.get(0).get("id");
            if ((boolean) active.get(0).get("extra")) checklist.add("VAKALATNAMA");
        }
        if ("SUBSEQUENT".equals(type)) {
            title += " follow-up";
            release += "-FOLLOWUP";
        }
        return new Rules(release,title,checklist);
    }

    @PostMapping("/rules")
    Map<String,UUID> propose(@RequestHeader("X-Firm") String code, @PathVariable UUID matter, Principal actor,
                             @RequestBody Proposal input) {
        var a = cases.access(code,actor);
        var detail = cases.detail(a,matter);
        if (team.role(a.firm(),a.user()) != Team.Role.OWNER || !detail.get("profile_id").equals(input.profile()))
            throw new NoSuchElementException("Assigned owner required");
        if (input.start()!=null && input.end()!=null && !input.start().isBefore(input.end()))
            throw new IllegalArgumentException("End must follow start");
        UUID id = UUID.randomUUID();
        if (db.update("""
            insert into rule_revision(firm_id,id,profile,author,source,extra,valid_from,valid_until) values (?,?,?,?,?,?,?,?) on conflict do nothing
            """,a.tenant(),id,input.profile(),a.user(),note(input.source()),input.extra(),input.start(),input.end())!=1)
            throw new IllegalStateException("Resolve pending proposal first");
        scope.log(a.tenant(),a.user(),"PROPOSE",id);
        return Map.of("id",id);
    }

    @PostMapping("/rules/{id}/{action:publish|reject}")
    Map<String,String> publish(@RequestHeader("X-Firm") String code, @PathVariable UUID matter, Principal actor,
                               @PathVariable UUID id, @PathVariable String action) {
        var a = cases.access(code,actor);
        var profile = cases.detail(a,matter).get("profile_id");
        if (team.role(a.firm(),a.user()) != Team.Role.ADVOCATE) throw new NoSuchElementException("Advocate required");
        one("select id from rule_revision where firm_id=? and id=? and profile=? and author<>? and published is null",
            a.tenant(),id,profile,a.user());
        boolean live = action.equals("publish");
        if (live) {
            if (Boolean.TRUE.equals(db.queryForObject("""
                select exists(select from packet p join matter m on p.matter_id=m.id and p.firm_id=m.firm_id
                where m.firm_id=? and m.profile_id=? and p.stage='QUEUED')
                """,Boolean.class,a.tenant(),profile))) throw new IllegalStateException("Resolve queued packets first");
            db.update("update rule_revision set retired=now() where firm_id=? and profile=? and published is not null and retired is null",
                a.tenant(),profile);
            db.update("""
                update packet p set stage='SUPERSEDED' from matter m where p.firm_id=m.firm_id and p.matter_id=m.id
                and m.firm_id=? and m.profile_id=? and p.stage in ('REVIEW','APPROVED')
                """,a.tenant(),profile);
        }
        db.update("update rule_revision set publisher=?,published=now(),retired=case when ? then null else now() end where firm_id=? and id=?",
            a.user(),live,a.tenant(),id);
        scope.log(a.tenant(),a.user(),action,id);
        return Map.of("action",action);
    }

    @PostMapping("/notes")
    Map<String,UUID> record(@RequestHeader("X-Firm") String code, @PathVariable UUID matter, Principal actor,
                            @RequestBody Entry input) {
        Context c = context(code,matter,actor);
        if (input.date()==null || !("ORDER".equals(input.kind()) || "HEARING".equals(input.kind())))
            throw new IllegalArgumentException("Select a date and event");
        UUID id = UUID.randomUUID();
        db.update("insert into matter_note(firm_id,matter_id,id,actor,kind,event_date,reference) values (?,?,?,?,?,?,?)",
            c.firm(),matter,id,c.actor(),input.kind(),input.date(),note(input.reference()));
        scope.log(c.firm(),c.actor(),input.kind(),id);
        return Map.of("id",id);
    }

    private Context context(String code, UUID matter, Principal actor) {
        var access = cases.access(code, actor);
        var detail = cases.detail(access, matter);
        if (!"OPEN".equals(detail.get("status"))) throw new IllegalStateException("Reopen the matter first");
        String profile = (String) detail.get("profile_id");
        return new Context(access.tenant(), matter, access.user(), (Long) detail.get("version"),
            team.role(access.firm(), access.user()),rules(access.tenant(),profile,(String)detail.get("filing_type")),profile);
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
        return Map.of("documents", docs, "packets", packets, "role", c.role(), "rehearsal", rehearsal, "release", c.rules().release(),
            "profile",c.profile(),"checklist",c.rules().checklist(),
            "findings",db.queryForList("""
                select packet_id,ordinal,page,category,reason,assignee,reference,response from filing_finding
                where firm_id=? and matter_id=? order by packet_id,ordinal
                """,c.firm(),matter),
            "notes",db.queryForList("select kind,event_date::text,reference,actor from matter_note where firm_id=? and matter_id=? order by event_date,recorded",c.firm(),matter),
            "rules",db.queryForList("select id,source,extra,published,retired,valid_from,valid_until from rule_revision where firm_id=? and profile=? order by published desc",c.firm(),c.profile()));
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

    @GetMapping("/documents/{id}/pages/{number}")
    ResponseEntity<byte[]> preview(@RequestHeader("X-Firm") String code,@PathVariable UUID matter,
                                   @PathVariable UUID id,@PathVariable int number,Principal actor) {
        Context c=context(code,matter,actor);
        var row=file(c,id);
        byte[] bytes=original(row);
        if (number<1 || number>(int)row.get("pages")) throw new IllegalArgumentException("Page outside document");
        try (var pdf=org.apache.pdfbox.Loader.loadPDF(bytes);var output=new java.io.ByteArrayOutputStream()) {
            var box=pdf.getPage(number-1).getCropBox();
            float size=Math.max(box.getWidth(),box.getHeight());
            if (!Float.isFinite(size) || size<=0) throw new IllegalArgumentException("Invalid dimensions");
            var image=new org.apache.pdfbox.rendering.PDFRenderer(pdf).renderImage(number-1,Math.min(2f,1400f/size));
            javax.imageio.ImageIO.write(image,"png",output);
            scope.log(c.firm(),c.actor(),"PREVIEW_"+number,id);
            return ResponseEntity.ok().cacheControl(CacheControl.noStore()).contentType(MediaType.IMAGE_PNG)
                .body(output.toByteArray());
        } catch (IOException error) {
            throw new IllegalStateException("Preview unavailable");
        }
    }

    private String note(String value) {
        if (value == null || value.isBlank() || value.length() > 1000)
            throw new IllegalArgumentException("Record a reason of 1–1000 characters");
        return value.strip();
    }

    static String packetDigest(String manifest, byte[] pdf) {
        return Vault.digest((manifest + Vault.digest(pdf)).getBytes(StandardCharsets.UTF_8));
    }

    @PostMapping("/packets/{id}/findings/{ordinal}")
    Map<String,String> delegate(@RequestHeader("X-Firm") String code, Principal actor, @PathVariable UUID matter,
                                @PathVariable UUID id,@PathVariable int ordinal,@RequestBody Delegate input) {
        Context c=context(code,matter,actor);
        advocate(c);
        if (db.update("""
            update filing_finding set assignee=? where firm_id=? and matter_id=? and packet_id=? and ordinal=?
            and exists(select from assignment where firm_id=? and matter_id=? and subject=?)
            and not exists(select from packet where firm_id=? and matter_id=? and previous=? and stage<>'SUPERSEDED')
            """,input.subject(),c.firm(),matter,id,ordinal,c.firm(),matter,input.subject(),c.firm(),matter,id)!=1)
            throw new IllegalStateException("Choose an assigned user and an unresolved finding");
        scope.log(c.firm(),c.actor(),"DELEGATE_"+ordinal,id);
        return Map.of("subject",input.subject());
    }

    @PostMapping("/packets")
    ResponseEntity<Map<String, Object>> build(@RequestHeader("X-Firm") String code, @PathVariable UUID matter,
                                              Principal actor, @RequestBody Build input) {
        Context c = context(code, matter, actor);
        if ("PAUSED_REVIEW".equals(c.rules().release())) throw new IllegalStateException("Review rule dates before filing");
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
            int count=db.queryForObject("select count(*) from filing_finding where firm_id=? and matter_id=? and packet_id=?",
                Integer.class,c.firm(),matter,previous);
            if (count>1 && resolution.lines().filter(line->!line.isBlank()).count()!=count)
                throw new IllegalArgumentException("Give one resolution line per finding in order");
        }
        var parts = new ArrayList<Papers.Part>();
        var names = new HashSet<String>();
        var kinds = new HashSet<String>();
        var manifest = new StringBuilder(c.rules().release() + "|" + matter + "|" + c.version() + "\n");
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
        var missing=new ArrayList<>(c.rules().checklist());
        missing.removeAll(kinds);
        if (!missing.isEmpty()) throw new IllegalStateException("Missing from master index on page 1: "+missing);
        if (previous != null && manifest.toString().equals(prior.get(0).get("manifest")))
            throw new IllegalStateException("Choose a corrected revision or change the index");
        byte[] pdf = Papers.assemble(parts,c.rules().title());
        String digest = packetDigest(manifest.toString(),pdf);
        UUID id = UUID.randomUUID();
        db.update("update packet set stage='SUPERSEDED' where firm_id=? and matter_id=? and stage in ('REVIEW','APPROVED')",
            c.firm(), matter);
        db.update("""
            insert into packet(firm_id,matter_id,id,previous,release,manifest,digest,pdf,stage,resolution)
            values (?,?,?,?,?,?,?,?,'REVIEW',?)
            """, c.firm(), matter, id, previous, c.rules().release(), manifest.toString(), digest, pdf, resolution);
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
        if ("PAUSED_REVIEW".equals(c.rules().release())) throw new IllegalStateException("Review rule dates before filing");
        if (!tag.equals("\"" + p.get("digest") + "\"") || "SUPERSEDED".equals(stage)
                || !p.get("manifest").toString().startsWith(c.rules().release() + "|" + matter + "|" + c.version() + "\n"))
            throw new ResponseStatusException(HttpStatus.PRECONDITION_FAILED);
        if (action.equals("approve")) {
            if (!"REVIEW".equals(stage)) throw new IllegalStateException("Not in review");
            db.update("update packet set stage='APPROVED',advocate=?,review_note=? where id=? and matter_id=? and firm_id=?",
                c.actor(), note(decision == null ? null : decision.note()), id, matter, c.firm());
            stage = "APPROVED";
            billing.issue(c.firm(),matter,id,(String)p.get("manifest"));
        } else {
            if (!rehearsal || reviewer.isBlank() || !c.actor().equals(p.get("advocate")))
                throw new IllegalStateException("Only the approving advocate can use an enabled rehearsal");
            if (Set.of("QUEUED","RECEIVED","RETURNED","REGISTERED").contains(stage))
                return Map.of("stage",stage,"id",id);
            if (!"APPROVED".equals(stage)) throw new IllegalStateException("Approval required");
            billing.requireClear(c.firm(),matter,id);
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
                var findings=new ArrayList<Finding>();
                findings.add(new Finding(input.category()==null?"OTHER":input.category(),input.note(),input.page()));
                if (input.extra()!=null) findings.addAll(input.extra());
                if (findings.size()>20) throw new IllegalArgumentException("Use at most 20 findings");
                for (int i=0;i<findings.size();i++) {
                    var finding=findings.get(i);
                    if (finding==null || finding.page()<1 || finding.page()>pages || finding.category()==null ||
                            !Set.of("INDEX","PARTY","DOCUMENT","OTHER").contains(finding.category()))
                        throw new IllegalArgumentException("Check finding category and page");
                    db.update("""
                        insert into filing_finding(firm_id,matter_id,packet_id,ordinal,category,page,reason,assignee)
                        select firm_id,id,?,?,?,?,?,lead from matter where firm_id=? and id=?
                        """,id,i+1,finding.category(),finding.page(),note(finding.note()),tenant,matter);
                }
                db.update("""
                    update packet set stage='RETURNED',returned_at=clock_timestamp(),reviewer=?,defect=?,defect_page=?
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
~~~~

## [services/filing-core/src/main/java/in/demo/filing/organisation/Readiness.java](../services/filing-core/src/main/java/in/demo/filing/organisation/Readiness.java)

- **1-10** · Register a REST controller and inject the same restricted database client used by the application.
- **11-16** · Test an actual migrated table under the runtime role. An empty table is valid and the response has no body.
- **17-21** · Convert data access failure to 503 without returning connection or SQL details. Liveness remains independent.

~~~~java
package in.demo.filing.organisation;

import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.*;

@RestController
class Readiness {
    private final JdbcTemplate db;
    Readiness(JdbcTemplate db) { this.db = db; }

    @GetMapping("/v1/system/ready")
    ResponseEntity<Void> ready() {
        try {
            db.queryForList("select id from signal_outbox limit 1");
            return ResponseEntity.noContent().build();
        } catch (org.springframework.dao.DataAccessException unavailable) {
            return ResponseEntity.status(503).build();
        }
    }
}
~~~~

## [services/filing-core/src/main/java/in/demo/filing/organisation/References.java](../services/filing-core/src/main/java/in/demo/filing/organisation/References.java)

- **1-13** · Import request binding, credential comparison, configuration and database abstractions. Open a transaction for each adapter.
- **14-21** · Define the reason body and declare collaborators for row access, case authorization, tenant policy, archive checks and service settings.
- **22-29** · Constructor injection makes every dependency explicit. Reuse the same services as the existing case and portal controllers.
- **30-37** · Map missing resources to a generic structured error with the request trace. Avoid disclosing private identifiers or SQL.
- **38-45** · Reuse assigned case access. Match one upload or packet UUID in this firm. Calculate received bytes as an integer percentage with widened multiplication. Completed processing can include rejection.
- **46-53** · Reject unknown or ambiguous IDs. Require assignment before returning any result. Select the ordered findings for that precise packet.
- **54-57** · Return status, progress, versionId and findings using the original JSON names.
- **58-63** · Map a response to the current principal. Require a nonempty, single-line explanation of bounded length.
- **64-71** · Atomically require an unanswered finding assigned to this member in an open case with a current assignment. Exclude superseded work once a replacement is active.
- **72-76** · Reject failed updates. Audit the responsible actor. A proposed response awaits professional review and cannot approve a revised filing.
- **77-81** · The service route has a separate trust boundary. Check the firm syntax and configured single-firm scope before touching a receipt.
- **82-84** · Deny missing or short service secrets and compare the bearer bytes with the configured value. An ordinary session is insufficient.
- **85-90** · Reject archived firms, bind the tenant, match the exact simulated receipt and return the minimum response only.

~~~~java
package in.demo.filing.organisation;

import java.nio.charset.StandardCharsets;
import java.security.*;
import java.util.*;
import org.springframework.core.env.Environment;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;

@RestController
@Transactional
class References {
    record Reason(String reason) {}
    private final JdbcTemplate db;
    private final Matters cases;
    private final Scope scope;
    private final FirmService firms;
    private final Environment env;

    References(JdbcTemplate db, Matters cases, Scope scope, FirmService firms, Environment env) {
        this.db=db;
        this.cases=cases;
        this.scope=scope;
        this.firms=firms;
        this.env=env;
    }

    private ResponseEntity<?> error(int status) {
        return ResponseEntity.status(status).body(Map.of("code","REF_"+status,
            "message","Request unavailable","traceId",String.valueOf(TraceFilter.current.get())));
    }

    @ExceptionHandler(NoSuchElementException.class)
    ResponseEntity<?> missing() { return error(404); }

    @GetMapping("/v1/jobs/{id}")
    ResponseEntity<?> job(@RequestHeader("X-Firm") String code, Principal user, @PathVariable UUID id) {
        var a=cases.access(code,user);
        var row=db.queryForList("""
            select matter_id,state as status,case when state='UPLOADING' then octet_length(data)*100::bigint/total else 100 end as progress
            from document_version where firm_id=? and id=?
            union all select matter_id,stage,100 from packet where firm_id=? and id=?
            """,a.tenant(),id,a.tenant(),id);
        if (row.size()!=1) return error(404);
        var item=row.get(0);
        UUID matter=(UUID)item.get("matter_id");
        cases.detail(a,matter);
        var findings=db.queryForList("""
            select reference as id,page,reason,response from filing_finding
            where firm_id=? and matter_id=? and packet_id=? order by ordinal
            """,a.tenant(),matter,id);
        return ResponseEntity.ok(Map.of("status",item.get("status"),"progress",item.get("progress"),
            "versionId",id.toString(),"findings",findings));
    }

    @PostMapping("/v1/findings/{id}/resolve")
    ResponseEntity<?> resolve(@RequestHeader("X-Firm") String code, Principal user,
                              @PathVariable UUID id, @RequestBody Reason body) {
        var a=cases.access(code,user);
        String reason=Objects.toString(body.reason(),"").strip();
        if (reason.isEmpty() || reason.length()>1000 || reason.lines().count()!=1) return error(400);
        int changed=db.update("""
            update filing_finding f set response=?,responder=? from matter m
            where f.firm_id=? and f.reference=? and f.assignee=? and f.response is null
            and m.firm_id=f.firm_id and m.id=f.matter_id and m.status='OPEN'
            and exists(select from assignment where firm_id=f.firm_id and matter_id=f.matter_id and subject=f.assignee)
            and not exists(select from packet where firm_id=f.firm_id and matter_id=f.matter_id
                           and previous=f.packet_id and stage<>'SUPERSEDED')
            """,reason,a.user(),a.tenant(),id,a.user());
        if (changed!=1) return error(404);
        scope.log(a.tenant(),a.user(),"FINDING_RESPONSE",id);
        return ResponseEntity.ok(Map.of("status","PENDING_REVIEW"));
    }

    @GetMapping("/v1/internal/receipts/{id}")
    ResponseEntity<?> receipt(@RequestHeader("X-Firm") String code, @PathVariable String id,
                              @RequestHeader(value="Authorization",defaultValue="") String header) {
        if (!code.matches("[a-z][a-z0-9-]{2,31}") || !code.equals(env.getProperty("docket.receipt-firm")))
            return error(401);
        String token=env.getProperty("docket.receipt-token","");
        if (token.length()<32 || !MessageDigest.isEqual(("Bearer "+token).getBytes(StandardCharsets.UTF_8),
                header.getBytes(StandardCharsets.UTF_8))) return error(401);
        if (firms.get(code).archived()) return error(404);
        var found=db.queryForList("select stage from packet where firm_id=? and receipt=?",String.class,scope.bind(code),id);
        if (found.size()!=1) return error(404);
        return ResponseEntity.ok(Map.of("receiptId",id,"status",found.get(0)));
    }
}
~~~~

## [services/filing-core/src/main/java/in/demo/filing/organisation/Scope.java](../services/filing-core/src/main/java/in/demo/filing/organisation/Scope.java)

- **17-18** · Copy the current request trace into a transaction-local PostgreSQL setting during tenant binding. Background work without a servlet request relies on database-generated IDs.

~~~~java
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
        UUID trace = TraceFilter.current.get();
        if (trace != null) db.queryForObject("select set_config('docket.trace',?,true)",String.class,trace.toString());
        String id = db.queryForObject("select set_config('docket.firm',id::text,true) from firm where code=?",
            String.class, code);
        return UUID.fromString(id);
    }

    void log(UUID firm, String actor, String action, UUID object) {
        db.update("insert into audit_event(firm_id,actor,action,object_id) values (?,?,?,?)",
            firm, actor, action, object);
    }
}
~~~~

## [services/filing-core/src/main/java/in/demo/filing/organisation/TraceFilter.java](../services/filing-core/src/main/java/in/demo/filing/organisation/TraceFilter.java)

- **1-11** · Implement a Spring servlet filter that runs once during normal request handling.
- **12-16** · Keep an opaque per-thread value for synchronous JDBC work. Accept the servlet chain and propagate the declared failures.
- **17-21** · Generate a fresh random reference without trusting caller headers. Expose it in the response for debugging and pass control onward.
- **22-26** · Clear the thread-local even on exceptions. Servlet threads may later serve a different firm.

~~~~java
package in.demo.filing.organisation;

import jakarta.servlet.*;
import jakarta.servlet.http.*;
import java.io.IOException;
import java.util.UUID;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

@Component
class TraceFilter extends OncePerRequestFilter {
    static final ThreadLocal<UUID> current = new ThreadLocal<>();

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        UUID trace = UUID.randomUUID();
        current.set(trace);
        response.setHeader("X-Docket-Trace",trace.toString());
        try {
            chain.doFilter(request,response);
        } finally {
            current.remove();
        }
    }
}
~~~~

## [services/filing-core/src/main/resources/db/migration/V11__telemetry.sql](../services/filing-core/src/main/resources/db/migration/V11__telemetry.sql)

- **1-7** · Give each operational event an independent random identity, correlation value and timestamps. The partial index prioritizes waiting work.
- **8-13** · Reference the event from a unique effect row and grant the runtime only the required operations. The global operational tables omit tenant metadata.
- **14-18** · Generate a signal inside the same transaction as the notice. Prefer the current trace. Convert a missing or reset setting into a new random UUID.
- **19-21** · Register an after-insert trigger. Job updates and retries cannot enqueue a second creation signal.

~~~~sql
CREATE TABLE signal_outbox (
    id uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    trace uuid NOT NULL,
    created timestamptz NOT NULL DEFAULT clock_timestamp(),
    published timestamptz
);
CREATE INDEX waiting_signal ON signal_outbox(created,id) WHERE published IS NULL;
CREATE TABLE signal_receipt (
    id uuid PRIMARY KEY REFERENCES signal_outbox,
    received timestamptz NOT NULL DEFAULT clock_timestamp()
);
GRANT INSERT,SELECT,UPDATE(published) ON signal_outbox TO docket_app;
GRANT SELECT,INSERT ON signal_receipt TO docket_app;

CREATE FUNCTION emit_signal() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    INSERT INTO signal_outbox(trace)
    VALUES(coalesce(nullif(current_setting('docket.trace',true),'')::uuid,gen_random_uuid()));
    RETURN NULL;
END $$;
CREATE TRIGGER signal_created AFTER INSERT ON notice_job FOR EACH ROW EXECUTE FUNCTION emit_signal();
~~~~

## [services/filing-core/src/main/resources/db/migration/V12__finding_response.sql](../services/filing-core/src/main/resources/db/migration/V12__finding_response.sql)

- **1-6** · Add opaque per-firm finding references, a bounded proposed answer and the actor. Grant updates on just the new response fields. Original registry reasons remain unchanged.

~~~~sql
ALTER TABLE filing_finding
    ADD COLUMN reference uuid NOT NULL DEFAULT gen_random_uuid(),
    ADD COLUMN response varchar(1000),
    ADD COLUMN responder text,
    ADD UNIQUE (firm_id,reference);
GRANT UPDATE(response,responder) ON filing_finding TO docket_app;
~~~~

## [services/filing-core/src/test/java/in/demo/filing/organisation/FilingTest.java](../services/filing-core/src/test/java/in/demo/filing/organisation/FilingTest.java)

- **38** · Inject the test context so a synthetic service credential can be scoped to this randomly generated firm.
- **161-165** · Check the returned job and percentage as an assigned advocate and verify a structured error for a stranger.
- **166-171** · Resolve the second finding by its public reference. Reject a different assignee, empty reason and second write. Verify the pending review state.
- **172-179** · Generate an ephemeral credential. Reject missing credentials and the wrong firm. Confirm that a valid service request without an app session reads only the correct status.

~~~~java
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
    @Autowired org.springframework.context.ConfigurableApplicationContext context;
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

    String url;
    private String client;

    @org.junit.jupiter.api.BeforeEach
    void setup() throws Exception {
        firm(code);
        String grant = id(call(post(team), "owner", code, Map.of("user","lawyer","role","ADVOCATE"), 200));
        call(post(team + "/" + grant + "/accept"), "lawyer", code, null, 200);
        client = id(call(post(clients), "owner", code, Map.of("name","Demo"), 201));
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
                    pen.newLineAtOffset(0,-20);
                    pen.showText("Petitioner: Mira Sen");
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
        call(post(registry),"registry",code,Map.of("action","RETURN","page",12,"note","Clarify exhibit",
            "extra",List.of(Map.of("category","INDEX","page",1,"note","Correct index"))),200);
        call(post(path+"/findings/2"),"lawyer",code,Map.of("subject","outsider"),409);
        call(post(path+"/findings/2"),"lawyer",code,Map.of("subject","lawyer"),200);
        String job="/v1/jobs/"+id(first);
        var statusRow=json.readTree(call(get(job),"lawyer",code,null,200));
        assertEquals("RETURNED",statusRow.get("status").asText());
        assertEquals(100,statusRow.get("progress").asInt());
        assertTrue(call(get(job),"stranger",code,null,404).contains("traceId"));
        String resolve="/v1/findings/"+statusRow.at("/findings/1/id").asText()+"/resolve";
        var answer=Map.of("reason","Update page reference");
        call(post(resolve),"owner",code,answer,404);
        call(post(resolve),"lawyer",code,Map.of("reason"," "),400);
        assertTrue(call(post(resolve),"lawyer",code,answer,200).contains("PENDING_REVIEW"));
        call(post(resolve),"lawyer",code,answer,404);
        String token=UUID.randomUUID().toString();
        org.springframework.boot.test.util.TestPropertyValues.of("docket.receipt-firm="+code,"docket.receipt-token="+token).applyTo(context);
        String lookup="/v1/internal/receipts/SIM-R-"+id(first);
        http.perform(get(lookup).header("X-Firm",code)).andExpect(status().isUnauthorized());
        http.perform(get(lookup).header("X-Firm",code+"x").header("Authorization","Bearer "+token)).andExpect(status().isUnauthorized());
        var resultRow=http.perform(get(lookup).header("X-Firm",code).header("Authorization","Bearer "+token))
            .andExpect(status().isOk()).andReturn().getResponse();
        assertEquals("RETURNED",json.readTree(resultRow.getContentAsString()).get("status").asText());
        assertEquals(2,json.readTree(call(get(url),"lawyer",code,null,200)).get("findings").size());
        assertTrue(call(get("/v1/finance/desk"),"owner",code,null,200).contains("INDEX"));
        call(post(base),"owner",code,Map.of("order",build.get("order"),"resolution","No changes"),400);
        call(post(base),"owner",code,Map.of("order",build.get("order"),"resolution","Nothing\nNo changes"),409);
        String reminders = call(get("/v1/dispatch/reminders"),"lawyer",code,null,200);
        assertEquals(1,json.readTree(reminders).size());
        assertFalse(reminders.contains("Clarify exhibit"));
        String replacement = upload("PETITION",10);
        String second = call(post(base),"owner",code,Map.of("order",List.of(replacement,affidavit,exhibit),
            "resolution","Added explanatory page\nFixed index"),201);
        assertTrue(second.contains("pp. 13-13"));
        assertEquals("[]",call(get("/v1/dispatch/reminders"),"lawyer",code,null,200));
        String revised = base + "/" + id(second);
        String next = json.readTree(second).get("digest").toString();
        call(post(revised+"/approve").header("If-Match",tag),"lawyer",code,review,412);
        call(post(revised+"/approve").header("If-Match",next),"lawyer",code,review,200);
        call(post(revised+"/rehearse").header("If-Match",next),"lawyer",code,null,200);
        call(post(revised+"/registry"),"registry",code,receive,200);
        var register = Map.of("action","REGISTER");
        String result = call(post(revised+"/registry"),"registry",code,register,200);
        assertTrue(result.contains("SIM-REG-"));
        var child = new HashMap<String,Object>(Map.of("clientId",client,"title","Follow-up",
            "profileId","telangana-writ-demo","filingType","SUBSEQUENT","parties",List.of(Map.of("name","Demo"))));
        child.put("parentRef","unknown");
        call(post(cases),"owner",code,child,400);
        child.put("parentRef",json.readTree(result).get("registration").asText());
        String childId = id(call(post(cases),"owner",code,child,201));
        assertTrue(call(get(cases+"/"+childId+"/filing"),"owner",code,null,200).contains("FOLLOWUP"));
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

    final String dispatch = "/v1/dispatch/";
    String jobs;
    String packet;

    void approvePacket() throws Exception {
        jobs = dispatch + "matter/" + url.split("/")[3];
        var build = Map.of("order",List.of(upload("PETITION",1),upload("AFFIDAVIT",1),upload("ANNEXURE",1)));
        String first = call(post(url+"/packets"),"owner",code,build,201);
        packet = id(first);
        call(post(url+"/packets/"+packet+"/approve").header("If-Match",json.readTree(first).get("digest").toString()),
            "lawyer",code,Map.of("note","Checked synthetic packet"),200);
    }

    String assign(String kind, String user) throws Exception {
        String key = UUID.randomUUID().toString();
        var job = Map.of("packet",packet,"id",key,"kind",kind,"recipient",user,"instructions","Desk A",
            "inventory",kind.equals("PHYSICAL") ? "A,B" : "");
        call(post(jobs),"owner",code,job,404);
        for (int i=0;i<2;i++) assertEquals(key,id(call(post(jobs),"lawyer",code,job,200)));
        return dispatch + key;
    }

    void step(String path, String actor, int rev, String action, String items, int status) throws Exception {
        call(post(path+"/events"),actor,code,Map.of("action",action,"revision",rev,"proof","REF-"+rev,
            "inventory",items),status);
    }

    @Test
    void delivery() throws Exception {
        approvePacket();
        for (String user : List.of("alice","bob","carol")) {
            String link = assign("ELECTRONIC",user);
            call(get(link+"/copy"),"intruder",code,null,404);
            call(get(link+"/copy"),user,code+"x",null,404);
            var copy = http.perform(get(link+"/copy").with(user(user)).header("X-Firm",code))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsByteArray();
            String inbox = call(get(dispatch+"inbox"),user,code,null,200);
            assertArrayEquals(http.perform(get(url+"/packets/"+packet).with(user("lawyer")).header("X-Firm",code))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsByteArray(),copy);
            assertFalse(inbox.contains(packet));
            step(link,user,0,user.equals("carol")?"BOUNCE":"ACK","",200);
            call(get(link+"/copy"),user,code,null,404);
        }
        var rows = json.readTree(call(get(jobs),"lawyer",code,null,200)).get("jobs");
        assertEquals(3,rows.size());
        assertEquals(2,rows.findValuesAsText("action").stream().filter("ACK"::equals).count());
        String path = dispatch+rows.findParents("action").stream()
            .filter(n -> n.get("action").asText().equals("BOUNCE")).findFirst().orElseThrow().get("id").asText();
        step(path,"lawyer",1,"RETRY","",200);
        step(path,"lawyer",1,"REVOKE","",409);
        step(path,"lawyer",2,"REVOKE","",200);
        call(get(path+"/copy"),"carol",code,null,404);
    }

    @Test
    void custody() throws Exception {
        approvePacket();
        var vendor = Map.of("subject","runner","kind","PHYSICAL","label","Local courier");
        call(post(dispatch+"vendors/add"),"runner",code,vendor,404);
        call(post(dispatch+"vendors/add"),"owner",code,vendor,200);
        String path = assign("PHYSICAL","runner");
        call(put(url.replace("/filing","")),"owner",code,Map.of("version",1,"status","CLOSED"),409);
        step(path,"runner",0,"PICKUP","A",409);
        step(path,"runner",0,"PICKUP","B,A",200);
        step(path,"lawyer",1,"CLOSE","A,B",409);
        step(path,"runner",1,"HANDOFF","A,B",200);
        step(path,"lawyer",2,"CLOSE","A",409);
        step(path,"lawyer",2,"CLOSE","A,B",200);
        String other = assign("PHYSICAL","runner");
        step(other,"runner",0,"PICKUP","A,B",200);
        call(post(dispatch+"vendors/disable"),"owner",code,vendor,200);
        call(get(other+"/copy"),"runner",code,null,404);
        step(other,"runner",1,"HANDOFF","A,B",404);
        step(other,"lawyer",1,"RECOVER","A,B",200);
        step(other,"lawyer",2,"CLOSE","A,B",200);
        call(post(dispatch+"vendors/add"),"owner",code,Map.of("subject","driver","kind","PHYSICAL","label","Driver"),200);
        String split = assign("PHYSICAL","driver");
        step(split,"driver",0,"PICKUP","A,B",200);
        step(split,"driver",1,"PARTIAL","B",200);
        step(split,"driver",2,"PARTIAL","B",409);
        step(split,"lawyer",2,"CLOSE","A,B",409);
        step(split,"driver",2,"RETURN","A",200);
        step(split,"lawyer",3,"CLOSE","A,B",200);
    }

    @Test
    void attempts() throws Exception {
        approvePacket();
        call(post(dispatch+"vendors/add"),"owner",code,Map.of("subject","agent","kind","PROCESS","label","Agent"),200);
        String path = assign("PROCESS","agent");
        step(path,"agent",0,"FAIL","",200);
        step(path,"lawyer",1,"RETRY","",200);
        step(path,"agent",2,"FAIL","",200);
        step(path,"lawyer",3,"RETRY","",200);
        step(path,"agent",4,"REPORT","",200);
        call(post(path+"/events"),"lawyer",code,Map.of("revision",5,"action","REVIEWED","proof"," "),400);
        step(path,"agent",5,"REVIEWED","",404);
        step(path,"lawyer",5,"REVIEWED","",200);
        assertEquals(List.of("ASSIGNED","FAIL","RETRY","FAIL","RETRY","REPORT","REVIEWED"),
            json.readTree(call(get(jobs),"lawyer",code,null,200)).get("history").findValuesAsText("action"));
    }

    @Test
    void profileAndTimeline() throws Exception {
        approvePacket();
        var input = Map.of("profile","telangana-writ-demo","extra",true,"source","Synthetic exercise B");
        String rule = url+"/rules/"+id(call(post(url+"/rules"),"owner",code,input,200));
        call(post(url+"/rules"),"owner",code,input,409);
        call(post(rule+"/publish"),"owner",code,null,404);
        call(post(rule+"/publish"),"lawyer",code,null,200);
        String desk = call(get(url),"lawyer",code,null,200);
        assertTrue(desk.contains("SUPERSEDED") && desk.contains("VAKALATNAMA"));
        var note = Map.of("kind","HEARING","date","2027-01-04","reference","Synthetic schedule");
        call(post(url+"/notes"),"outsider",code,note,404);
        call(post(url+"/notes"),"owner",code,note,200);
        assertTrue(call(get(url),"lawyer",code,null,200).contains("Synthetic schedule"));
        String district = id(call(post(cases),"owner",code,Map.of("clientId",client,"title","Suit",
            "profileId","district-civil-demo","filingType","NEW","parties",List.of(Map.of("name","Demo"))),201));
        url = cases+"/"+district+"/filing";
        call(post(url+"/packets"),"owner",code,Map.of("order",List.of(upload("PETITION",1),upload("ANNEXURE",1))),201);
    }

    @Test
    void expiryAndCompetingUpdates() throws Exception {
        approvePacket();
        UUID expired = UUID.randomUUID();
        tx.executeWithoutResult(status -> {
            UUID tenant = scope.bind(code);
            db.update("""
                insert into dispatch(firm_id,id,matter_id,packet_id,kind,recipient,issuer,instructions,inventory,expires)
                values (?,?,?,?,'ELECTRONIC','guest','lawyer','Synthetic','','2000-01-01')
                """,tenant,expired,UUID.fromString(url.split("/")[3]),UUID.fromString(packet));
            db.update("insert into dispatch_event(firm_id,job,revision,actor,action,proof) values (?,?,0,'lawyer','ASSIGNED','ref')",
                tenant,expired);
        });
        call(get(dispatch+expired+"/copy"),"guest",code,null,404);
        assertEquals("[]",call(get(dispatch+"inbox"),"guest",code,null,200));
        step(dispatch+expired,"guest",0,"ACK","",404);
        String path = assign("ELECTRONIC","guest");
        firm(code+"b");
        call(get(path+"/copy"),"guest",code+"b",null,404);
        var gate = new java.util.concurrent.CyclicBarrier(2);
        java.util.concurrent.Callable<Integer> revoke = () -> {
            gate.await(5,java.util.concurrent.TimeUnit.SECONDS);
            return http.perform(post(path+"/events").with(user("lawyer")).with(csrf()).header("X-Firm",code)
                .contentType("application/json").content(json.writeValueAsBytes(Map.of("revision",0,"action","REVOKE","proof","ref"))))
                .andReturn().getResponse().getStatus();
        };
        try (var workers = java.util.concurrent.Executors.newFixedThreadPool(2)) {
            var first = workers.submit(revoke);
            var second = workers.submit(revoke);
            assertEquals(Set.of(200,409),Set.of(first.get(),second.get()));
        }
    }

    @Test
    void evidenceAndZeroFee() throws Exception {
        approvePacket();
        String path=assign("ELECTRONIC","recipient");
        var bill=json.readTree(call(post("/v1/finance/matter/"+url.split("/")[3]+"/invoice/"+packet),"lawyer",code,null,200));
        assertEquals(0,bill.at("/invoice/total").asLong());
        assertEquals(0,bill.get("orders").size());
        String order="/v1/finance/matter/"+url.split("/")[3]+"/orders/"+bill.at("/invoice/id").asText();
        call(post(order),"lawyer",code,Map.of("id",UUID.randomUUID(),"kind","PAY","amount",1,"component","TOTAL"),409);
        byte[] valid=pdf(1);
        for (byte[] bytes:List.of(new byte[]{1,2,3},valid)) {
            var change=new org.springframework.mock.web.MockMultipartFile("change","","application/json",
                json.writeValueAsBytes(Map.of("action","ACK","revision",0,"proof","Receipt")));
            http.perform(multipart(path+"/evidence").file("file",bytes).file(change).with(user("recipient"))
                .with(csrf()).header("X-Firm",code)).andExpect(status().is(bytes==valid?200:400));
        }
        String proof=path+"/evidence/1";
        call(get(proof),"recipient",code,null,404);
        assertArrayEquals(valid,http.perform(get(proof).with(user("lawyer")).header("X-Firm",code))
            .andExpect(status().isOk()).andReturn().getResponse().getContentAsByteArray());
        assertTrue(call(get(jobs),"lawyer",code,null,200).contains(Vault.digest(valid)));
    }

    @Test
    void manualPartyReviewAndIsolation() throws Exception {
        approvePacket();
        var docs=json.readTree(call(get(url),"lawyer",code,null,200)).get("documents");
        String doc=docs.get(0).get("id").asText();
        String ai=url.replace("/filing","/intelligence");
        var manual=Map.of("version",1,"party",0,"page",1,"decision","MANUAL","value","Verified Person");
        call(get(ai+"/review"),"owner",code,null,404);
        call(post(ai+"/"+doc+"/review"),"owner",code,manual,404);
        call(post(ai+"/"+doc+"/analyze"),"outsider",code,null,404);
        call(post(ai+"/"+doc+"/review"),"lawyer",code,manual,200);
        call(post(ai+"/"+doc+"/review"),"lawyer",code,manual,409);
        var desk=json.readTree(call(get(ai+"/review"),"lawyer",code,null,200));
        assertEquals("Verified Person",desk.at("/parties/0/name").asText());
        assertEquals(2,desk.get("version").asInt());
        assertTrue(call(get(url),"lawyer",code,null,200).contains("SUPERSEDED"));
        assertThrows(IllegalStateException.class,()->new LocalModel(json,"/missing/python","none").run(Map.of()));
    }

    @Test
    @org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable(named="TEST_AI", matches="1")
    void localIntelligence() throws Exception {
        String doc=upload("PETITION",1);
        String ai=url.replace("/filing","/intelligence");
        var result=json.readTree(call(post(ai+"/"+doc+"/analyze"),"lawyer",code,null,200));
        assertEquals("Mira Sen",result.at("/pages/0/entities/0/value").asText());
        assertEquals(result,json.readTree(call(post(ai+"/"+doc+"/analyze"),"owner",code,null,200)));
        var query=Map.of("query","claimant","rules",false);
        String hit=call(post(ai+"/search"),"lawyer",code,query,200);
        assertTrue(hit.contains(doc+"#p1") && hit.contains("Mira Sen"));
        firm(code+"b");
        call(post(ai+"/search"),"lawyer",code+"b",query,404);
        var accept=Map.of("version",1,"party",0,"page",1,"entity",0,"decision","ACCEPT","value","Forged");
        assertTrue(call(post(ai+"/"+doc+"/review"),"lawyer",code,accept,200).contains("Mira Sen"));
        call(post(ai+"/"+doc+"/review"),"lawyer",code,accept,409);
        upload("PETITION",1);
        call(post(ai+"/"+doc+"/analyze"),"lawyer",code,null,404);
        assertFalse(call(post(ai+"/search"),"lawyer",code,query,200).contains(doc));
    }

    @Test
    void scopedPagePreview() throws Exception {
        String path=url+"/documents/"+upload("ANNEXURE",2)+"/pages/";
        call(get(path+"1"),"outsider",code,null,404);
        call(get(path+"3"),"lawyer",code,null,400);
        var result=http.perform(get(path+"2").with(user("lawyer")).header("X-Firm",code))
            .andExpect(status().isOk()).andReturn().getResponse();
        assertEquals("image/png",result.getContentType());
        var image=javax.imageio.ImageIO.read(new java.io.ByteArrayInputStream(result.getContentAsByteArray()));
        assertTrue(image.getHeight()<=1400 && image.getWidth()<=1400);
    }

    @Test
    @org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable(named="TEST_AI",matches="1")
    void lateJobAfterCorrection(@Autowired Matters cases,@Autowired Team roles,@Autowired Vault vault) throws Exception {
        String doc=upload("PETITION",1);
        var ai=url.replace("/filing","/intelligence");
        LocalModel delayed=new LocalModel(json,System.getenv().getOrDefault("DOCKET_PYTHON","python3"),
                System.getenv().getOrDefault("DOCKET_WORKER","../intelligence/worker.py")) {
            @Override com.fasterxml.jackson.databind.JsonNode run(Object job) {
                var result=super.run(job);
                try {
                    call(post(ai+"/"+doc+"/review"),"lawyer",code,
                        Map.of("version",1,"party",0,"page",1,"decision","MANUAL","value","Human revision"),200);
                } catch (Exception e) { throw new AssertionError(e); }
                return result;
            }
        };
        var controller=new Intelligence(cases,roles,scope,vault,delayed,db,json,tx);
        var conflict=assertThrows(IllegalStateException.class,()->controller.analyze(code,
            UUID.fromString(url.split("/")[3]),UUID.fromString(doc),()->"lawyer"));
        assertTrue(conflict.getMessage().contains("Stale result"));
        assertTrue(call(get(ai+"/review"),"lawyer",code,null,200).contains("Human revision"));
        tx.executeWithoutResult(s->assertEquals(0,db.queryForObject("select count(*) from analysis where firm_id=?",
            Integer.class,scope.bind(code))));
    }
}
~~~~

## [services/filing-core/src/test/java/in/demo/filing/organisation/PortalTest.java](../services/filing-core/src/test/java/in/demo/filing/organisation/PortalTest.java)

- **153-157** · Verify anonymous readiness and upload an actual synthetic PDF. Seed a distinctive private marker in its purpose.
- **158-163** · Try to supply the same marker as a trace. Require a successful share and parse the independent server-generated trace as a UUID.
- **164-167** · Match the immediate and reminder events, check both for redaction and verify the thread has been cleared.
- **168-172** · Remove the actual advocate membership and verify the recipient can no longer download through the prior grant.

~~~~java
package in.demo.filing.organisation;

import java.util.*;
import java.util.concurrent.*;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.config.AutowireCapableBeanFactory;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;

@SpringBootTest(properties="docket.notifications=false")
@AutoConfigureMockMvc
@Import(FilingTest.Fixtures.class)
class PortalTest {
    @Autowired AutowireCapableBeanFactory factory;
    final FilingTest f=new FilingTest();
    @Autowired Notices notices;
    final String root="/v1/portal/";
    final UUID id=UUID.randomUUID();
    String matter, desk;

    @BeforeEach void setup() throws Exception {
        factory.autowireBean(f);
        f.setup();
        matter=f.url.split("/")[3];
        desk=root+"matter/"+matter+"/";
    }

    String inbox(String actor) throws Exception {
        return f.call(get(root+"inbox"),actor,f.code,null,200);
    }

    String issue() throws Exception {
        String doc=f.upload("PETITION",1);
        var grant=Map.of("id",id,"recipient","guest","document",doc,"hours",1,"purpose","Check dates");
        for (int i=0;i<2;i++) f.call(post(desk+"shares"),"lawyer",f.code,grant,204);
        f.call(post(desk+"shares"),"owner",f.code,grant,404);
        return doc;
    }

    @Test void pinnedRevisionAndReview() throws Exception {
        String doc=issue();
        f.upload("PETITION",2);
        String pdf=root+id+"/pdf";
        assertEquals(1,f.json.readTree(inbox("guest")).get("shares").size());
        assertFalse(inbox("other").contains("Check dates"));
        f.firm(f.code+"b");
        f.call(get(pdf),"guest",f.code+"b",null,404);
        f.call(get(pdf),"other",f.code,null,404);
        var response=f.http.perform(get(pdf).with(user("guest")).header("X-Firm",f.code)).andReturn().getResponse();
        assertTrue(response.getHeader("Cache-Control").contains("no-store"));
        assertArrayEquals(f.http.perform(get(f.url+"/documents/"+doc).with(user("owner")).header("X-Firm",f.code))
            .andReturn().getResponse().getContentAsByteArray(),response.getContentAsByteArray());
        String reply=root+id+"/reply";
        f.call(post(reply),"guest",f.code,Map.of("decision","CORRECT"),400);
        f.call(post(reply),"guest",f.code,Map.of("decision","CORRECT","comment","Wrong date"),204);
        f.call(post(reply),"guest",f.code,Map.of("decision","CONFIRM"),409);
        assertTrue(f.call(get(desk.substring(0,desk.length()-1)),"lawyer",f.code,null,200).contains("Wrong date"));
        f.call(post(desk+id+"/review"),"lawyer",f.code,null,204);
        f.call(post(desk+id+"/revoke"),"lawyer",f.code,null,204);
        f.call(get(pdf),"guest",f.code,null,404);
        f.call(post(reply),"guest",f.code,Map.of("decision","CONFIRM"),404);
        due();
        notices.drain(f.code);
        assertFalse(inbox("guest").contains("REMINDER"));
        assertTrue(inbox("lawyer").contains("RESPONSE"));
    }

    void due() {
        f.tx.executeWithoutResult(s->f.db.update("update notice_job set due=now() where firm_id=? and state='PENDING'",f.scope.bind(f.code)));
    }

    @Test void rollbackReplayAndCompetingWorkers() throws Exception {
        issue();
        Notices broken=new Notices(f.scope,f.db,f.tx) {
            @Override void deliver(UUID tenant,Map<String,Object> job) {
                super.deliver(tenant,job);
                if ("SHARED".equals(job.get("kind"))) throw new IllegalStateException();
            }
        };
        for (int i=0;i<3;i++) {
            due();
            broken.drain(f.code);
            assertFalse(inbox("guest").contains("SHARED"));
        }
        String ops=f.call(get(root+"operations"),"owner",f.code,null,200);
        String job=f.json.readTree(ops).get("dead").get(0).get("id").asText();
        f.call(post(root+"replay/"+job),"guest",f.code,null,404);
        f.call(post(root+"replay/"+job),"owner",f.code,null,204);
        try (var pool=Executors.newFixedThreadPool(2)) {
            var first=pool.submit(()->notices.drain(f.code));
            notices.drain(f.code);
            first.get();
        }
        var feed=f.json.readTree(inbox("guest")).get("notices");
        assertEquals(2,feed.size());
        assertFalse(feed.toString().contains("Check dates"));
        f.call(post(root+"read/"+job),"other",f.code,null,404);
        f.call(post(root+"read/"+job),"guest",f.code,null,204);
    }

    @Test void expiryAndReopening() throws Exception {
        String doc=issue();
        UUID expired=UUID.randomUUID();
        f.tx.executeWithoutResult(s->f.db.update("""
            insert into client_share(firm_id,id,matter_id,document_id,issuer,recipient,purpose,hours,expires)
            values (?,?,?,?,'lawyer','guest','Expired',1,now()-interval '1 minute')
            """,f.scope.bind(f.code),expired,UUID.fromString(matter),UUID.fromString(doc)));
        f.call(get(root+expired+"/pdf"),"guest",f.code,null,404);
        f.call(put(f.cases+"/"+matter),"owner",f.code,Map.of("status","CLOSED","version",1),200);
        f.call(put(f.cases+"/"+matter),"owner",f.code,Map.of("status","OPEN","version",2),200);
        f.call(get(root+id+"/pdf"),"guest",f.code,null,404);
    }

    @Test void intakeAndExplicitPortfolio() throws Exception {
        f.call(post(root+"intake"),"guest",f.code,Map.of("id",id,"category","NEW","summary","Example"),204);
        assertTrue(inbox("guest").contains("UNVERIFIED"));
        f.call(get(root+"operations"),"guest",f.code,null,404);
        f.call(post(root+"intake/"+id+"/verify"),"owner",f.code,null,204);
        f.call(get(f.url),"guest",f.code,null,404);
        var grant=Map.of("department","Tax","subject","lawyer");
        f.call(post(desk+"portfolio/grant"),"lawyer",f.code,grant,404);
        f.call(post(desk+"portfolio/grant"),"owner",f.code,grant,204);
        assertTrue(inbox("lawyer").contains("Tax"));
        assertFalse(inbox("guest").contains("Tax"));
        f.call(post(desk+"portfolio/remove"),"owner",f.code,grant,204);
        assertFalse(inbox("lawyer").contains("Tax"));
        LocalModel paused=new LocalModel(f.json,"python3","unused");
        paused.enabled=false;
        assertTrue(assertThrows(IllegalStateException.class,()->paused.run(Map.of())).getMessage().contains("paused"));
    }

    @Test void halfOpenRuleWindow() throws Exception {
        var today=java.time.LocalDate.now(java.time.ZoneId.of("Asia/Kolkata"));
        var rules=f.url+"/rules";
        for (int offset:new int[]{-1,0,1}) {
            var start=today.plusDays(offset);
            var proposal=Map.of("profile","telangana-writ-demo","source","Example","start",start,"end",start.plusDays(1));
            String revision=f.id(f.call(post(rules),"owner",f.code,proposal,200));
            f.call(post(rules+"/"+revision+"/publish"),"lawyer",f.code,null,200);
            String release=f.json.readTree(f.call(get(f.url),"lawyer",f.code,null,200)).get("release").asText();
            if (offset==0) assertTrue(release.contains(revision));
            else {
                assertEquals("PAUSED_REVIEW",release);
                f.call(post(f.url+"/packets"),"owner",f.code,Map.of("order",List.of()),409);
            }
        }
    }

    @Test void traceWithoutPayloadAndRevokeIssuer() throws Exception {
        var ready=f.http.perform(get("/v1/system/ready")).andReturn().getResponse();
        assertEquals(204,ready.getStatus());
        String doc=f.upload("PETITION",1);
        var grant=Map.of("id",id,"recipient","guest","document",doc,"hours",1,"purpose","PRIVATE_MARKER");
        var response=f.http.perform(post(desk+"shares").with(user("lawyer")).with(csrf())
            .header("X-Firm",f.code).header("X-Docket-Trace","PRIVATE_MARKER")
            .contentType("application/json").content(f.json.writeValueAsBytes(grant))).andReturn().getResponse();
        assertEquals(204,response.getStatus());
        UUID trace=UUID.fromString(response.getHeader("X-Docket-Trace"));
        var rows=f.db.queryForList("select * from signal_outbox where trace=?",trace);
        assertEquals(2,rows.size());
        assertFalse(rows.toString().contains("PRIVATE_MARKER"));
        assertNull(TraceFilter.current.get());
        UUID member=f.db.queryForObject("select m.id from membership m join firm f on f.id=m.firm_id where f.code=? and m.subject='lawyer'",
            UUID.class,f.code);
        f.call(delete(f.team+"/"+member),"owner",f.code,null,200);
        f.call(get(root+id+"/pdf"),"guest",f.code,null,404);
    }
}
~~~~

## [tests/cluster.sh](../tests/cluster.sh)

- **1-5** · Require a hosted test environment. Use a separate kubeconfig, create a short-lived kind cluster and clean it up on exit.
- **6-10** · Load the built image into the node. Attach the disposable database container to the cluster network and discover its private IP.
- **11-15** · Limit operations to a lab namespace and provide credentials through a Secret. Target the restored copy instead of the original database.
- **16-18** · Apply the manifests and wait for health. Remove the CPU controller so it cannot race the deterministic manual scaling drill.
- **19-23** · Request two, three and two pods, wait for each rollout and check the exact ready count at each plateau.
- **24-27** · Send ten identical health requests via the service at each size and check the simulation marker. This measures availability, not throughput.

~~~~sh
set -euo pipefail
[[ ${GITHUB_ACTIONS:-} == true ]]
export KUBECONFIG="$RUNNER_TEMP/lab-kubeconfig"
kind create cluster --name docket --wait 120s --kubeconfig "$KUBECONFIG"
trap 'kind delete cluster --name docket' EXIT
docker tag "$(docker compose images -q core)" docket-core:lab
kind load docker-image docket-core:lab --name docket
db=$(docker compose ps -q db)
docker network connect kind "$db"
ip=$(docker inspect -f '{{.NetworkSettings.Networks.kind.IPAddress}}' "$db")
kubectl create namespace docket-lab
k() { kubectl -n docket-lab "$@"; }
k create secret generic docket-core --from-literal=DOCKET_URL="jdbc:postgresql://$ip:5432/docket_restore" \
  --from-literal=DOCKET_MIGRATOR=postgres --from-literal=DOCKET_MIGRATOR_PASSWORD="$MIGRATOR_PASSWORD" \
  --from-literal=DOCKET_PASSWORD="$APP_PASSWORD"
k apply -f infra/k8s/core.yaml
k rollout status deployment/core --timeout=240s
k delete hpa core
for target in 2 3 2; do
  k scale deployment/core --replicas="$target"
  k rollout status deployment/core --timeout=180s
  k get deployment core
  [[ $(k get deployment core -o jsonpath='{.status.readyReplicas}') == "$target" ]]
  for i in {1..10}; do
    k get --raw /api/v1/namespaces/docket-lab/services/http:core:http/proxy/v1/system/status | grep -q SIMULATION
  done
done
~~~~

## [tests/recovery.sh](../tests/recovery.sh)

- **1-5** · Bind PostgreSQL commands to the disposable database container. Create a separate restore target and require a UUID-shaped marker before SQL interpolation.
- **6-11** · Wait for a matching broker receipt. Bound the wait and fail if the durable effect is missing.
- **12-13** · Stream a custom-format backup directly into a new database. Verify a single preserved receipt, without overwriting the original.
- **14-15** · Query Prometheus and check that the relay is actually scrapeable, rather than merely running.

~~~~sh
set -euo pipefail
db() { docker compose exec -T db "$@"; }
db createdb -U postgres docket_restore
marker=$(db psql -U postgres -d docket -Atq -c 'insert into signal_outbox(trace) values(gen_random_uuid()) returning id')
[[ $marker =~ ^[0-9a-f-]{36}$ ]]
for attempt in {1..60}; do
  count=$(db psql -U postgres -d docket -Atq -c "select count(*) from signal_receipt where id='$marker'")
  if [[ $count == 1 ]]; then break; fi
  sleep 2
done
[[ $count == 1 ]]
db pg_dump -U postgres -Fc docket | db pg_restore -U postgres -e -d docket_restore
db psql -U postgres -d docket_restore -Atq -c "select count(*) from signal_receipt where id='$marker'" | grep -qx 1
curl -fsS --retry 5 'http://127.0.0.1:9090/api/v1/query?query=up' |
  python -c 'import json,sys; assert any(x["metric"]["job"]=="relay" and x["value"][1]=="1" for x in json.load(sys.stdin)["data"]["result"])'
~~~~

## [tests/rollback.sh](../tests/rollback.sh)

- **1-6** · Create disposable state and two distinct synthetic image references. Clean up temporary files at shell exit.
- **7-14** · Put a recording kubectl double in the temporary directory. Return a previous digest and reject the first stable rollout until the old digest is restored.
- **15-19** · Scope the double to the release invocation. Require a failed release, a promotion, a rollback and a final health request.

~~~~sh
set -euo pipefail
tmp=$(mktemp -d)
trap 'rm -rf "$tmp"' EXIT
export LAB_CONTEXT=fixture LOG="$tmp/log"
export PREVIOUS="example/core@sha256:$(printf 'a%.0s' {1..64})"
candidate="example/core@sha256:$(printf 'b%.0s' {1..64})"
cat >"$tmp/kubectl" <<'SCRIPT'
#!/bin/bash
echo "$*" >>"$LOG"
case "$*" in
  *"get deployment core"*) echo "$PREVIOUS" ;;
  *"rollout status deployment/core"*) grep -q "core=$PREVIOUS" "$LOG" ;;
esac
SCRIPT
chmod +x "$tmp/kubectl"
if PATH="$tmp:$PATH" bash infra/k8s/release.sh "$candidate"; then exit 1; fi
grep -q "deployment/core core=$candidate" "$LOG"
grep -q "deployment/core core=$PREVIOUS" "$LOG"
grep -q "services/http:core:http" "$LOG"
~~~~
