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
