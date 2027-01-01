import { useRef, useState } from "react";
import { request } from "./Firms";

type Props = { code: string; csrf: string; matter?: string; packets?: { id: string; stage: string }[] };
type Job = { remaining:string; id: string; kind: string; instructions: string; inventory: string; expires: string;
  action: string; revision: number; recipient?: string; available?: boolean; digest: string };
type Entry = { evidence?:string; remaining?:string; job: string; action: string; actor: string; proof: string; recorded: string; revision: number };
type Vendor = { subject: string; kind: string; label: string; active: boolean };
type Reminder = { matter_id: string; id: string; returned_at: string | null };

function choices(j: Job, supervisor: boolean) {
  if (!supervisor) {
    if (j.kind === "ELECTRONIC") return ["ACK","BOUNCE"];
    if (j.kind === "PROCESS") return ["REPORT","FAIL"];
    return ["PICKUP","PARTIAL"].includes(j.action) ? ["HANDOFF","PARTIAL","RETURN"] : ["PICKUP"];
  }
  const retry = j.available ? ["RETRY"] : [];
  switch (j.action) {
    case "ASSIGNED": case "RETRY": return ["REVOKE"];
    case "FAIL": case "BOUNCE": return [...retry,"REVOKE"];
    case "REPORT": return [...retry,"REVIEWED"];
    case "PARTIAL": case "PICKUP": return ["RECOVER"];
    case "HANDOFF": case "RETURN": case "RECOVER": return ["CLOSE"];
    default: return [];
  }
}

export function Dispatch({code,csrf,matter,packets}: Props) {
  const [jobs,setJobs] = useState<Job[]>([]);
  const [history,setHistory] = useState<Entry[]>([]);
  const [vendors,setVendors] = useState<Vendor[]>([]);
  const [alerts,setAlerts] = useState<Reminder[]>([]);
  const [message,setMessage] = useState("");
  const [busy,setBusy] = useState(false);
  const pending = useRef({body:"",id:""});
  const root = "/v1/dispatch/";
  const route = matter ? "matter/"+matter : "inbox";
  const headers = {"X-Firm":code};

  async function run(path = route, body?: object) {
    setBusy(true);
    setMessage("");
    try {
      if (path.endsWith("/copy") || path.includes("/evidence/")) {
        const result = await fetch(root+path,{headers,signal:AbortSignal.timeout(30000)});
        if (!result.ok || !result.headers.get("content-type")?.includes("application/pdf"))
          throw new Error("Copy unavailable. Refresh your inbox.");
        const a = document.createElement("a");
        a.href = URL.createObjectURL(await result.blob());
        a.download = path.endsWith("/copy") ? "simulation.pdf" : "proof.pdf";
        a.click();
        setTimeout(() => URL.revokeObjectURL(a.href),30000);
        return;
      }
      if (body) {
        if (body instanceof FormData) {
          const response=await fetch(root+path,{method:"POST",body,headers:{...headers,"X-CSRF-TOKEN":csrf},
            signal:AbortSignal.timeout(90000)});
          if (!response.ok) throw new Error("Check evidence, scanner and current job revision.");
        } else await request(root+path,"POST",body,csrf,headers);
        if (path === route) pending.current.body = "";
      }
      const list = path.startsWith("vendors") ? "vendors" : path === "reminders" ? path : route;
      const data = await request(root+list,"GET",undefined,"",headers);
      if (list === "vendors") setVendors(data);
      else if (list === "reminders") setAlerts(data);
      else {
        setJobs(matter ? data.jobs : data);
        setHistory(data.history ?? []);
      }
      setMessage("Refreshed · "+(data.jobs ?? data).length+" records");
    } catch (error) {
      setJobs([]); setHistory([]); setVendors([]); setAlerts([]);
      setMessage(error instanceof Error ? error.message : "Refresh and retry.");
    } finally { setBusy(false); }
  }

  return <details>
    <summary>{matter ? "Dispatch approved packets" : "Delivery inbox, reminders and vendors"}</summary>
    <p>Simulation only. Verify the account before sharing the entire PDF. Access lasts up to 48 hours.
      Use synthetic instructions and proof references. No action establishes legal service.</p>
    <fieldset disabled={busy}>
      <button onClick={() => void run()}>{matter ? "Track assignments" : "Refresh my inbox"}</button>
      {matter ? <form onSubmit={e => {
        e.preventDefault();
        const data = Object.fromEntries(new FormData(e.currentTarget));
        const body = JSON.stringify(data);
        if (pending.current.body !== body) pending.current = {body,id:crypto.randomUUID()};
        void run(route,{...data,id:pending.current.id});
      }}>
        <label>Approved packet<select name="packet" required>
          {packets?.filter(p => ["APPROVED","QUEUED","RECEIVED","REGISTERED"].includes(p.stage))
            .map(p => <option key={p.id} value={p.id}>{p.stage} · {p.id}</option>)}
        </select></label>
        <label>Channel<select name="kind"><option>ELECTRONIC</option><option>PHYSICAL</option><option>PROCESS</option></select></label>
        <label>Target account ID<input required name="recipient" /></label>
        <label>Instructions<input required name="instructions" maxLength={300} /></label>
        <label>Physical only · comma-separated item IDs<input name="inventory" maxLength={500} /></label>
        <button>Assign one delivery</button>
      </form> : <>
        <button onClick={() => void run("reminders")}>Check returned packets</button>
        {alerts.map(a => <p key={a.id}>Matter {a.matter_id} · returned {a.returned_at ?? "before tracking began"}</p>)}
        <details><summary>Vendor administration</summary>
          <button onClick={() => void run("vendors")}>List vendors</button>
          <form onSubmit={e => {
            e.preventDefault();
            void run("vendors/add",Object.fromEntries(new FormData(e.currentTarget)));
          }}>
            <label>Vendor account ID<input required name="subject" /></label>
            <label>Vendor name<input required name="label" /></label>
            <label>Service type<select name="kind"><option>PHYSICAL</option><option>PROCESS</option></select></label>
            <button>Add vendor</button>
          </form>
          {vendors.map(v => <p key={v.subject+v.kind}>{v.label} · {v.kind} · {v.subject}
            {v.active ? <button onClick={() => void run("vendors/disable",v)}>Disable vendor</button> : " · Disabled"}</p>)}
        </details>
      </>}
      {matter && jobs.some(j => ["BOUNCE","FAIL","REPORT"].includes(j.action)) &&
        <p role="status">Follow-up required · {jobs.filter(j => ["BOUNCE","FAIL","REPORT"].includes(j.action)).length} assignments</p>}
      {jobs.map(j => <section key={j.id+":"+j.revision}>
        <h4>{j.kind} · {j.action} {j.available === false && "· Access unavailable"}</h4>
        <p>{j.id} · {j.recipient} · {j.instructions} · {j.inventory}</p>
        <p>Expires {new Date(j.expires).toLocaleString()} · Packet digest {j.digest}</p>
        {j.kind==="PHYSICAL" && <p>Outstanding IDs · {j.remaining || "None"} · CLOSE requires the original list.</p>}
        {!matter && <form onSubmit={e=>{
          e.preventDefault();
          setBusy(true);
          void request("/v1/finance/tickets/"+j.id+"/open","POST",
            {category:new FormData(e.currentTarget).get("category"),revision:j.revision},csrf,headers)
            .then(()=>setMessage("Ticket opened.")).catch(()=>setMessage("Check ticket or assignment status."))
            .finally(()=>setBusy(false));
        }}>
          <label>Issue category<select name="category"><option>ACCESS</option><option>INVENTORY</option><option>DELIVERY</option></select></label>
          <button>Open support ticket</button>
        </form>}
        {!matter && <button onClick={() => void run(j.id+"/copy")}>Download assigned PDF</button>}
        {history.filter(h => h.job === j.id).map(h => <p key={h.revision}>
          {h.recorded} · {h.actor} · {h.action} · {h.proof} · {h.remaining}
          {h.evidence && <button onClick={()=>void run(j.id+"/evidence/"+h.revision)}>Download proof {h.revision}</button>}</p>)}
        {!!choices(j,!!matter).length && <form onSubmit={e => {
          e.preventDefault();
          const fields=new FormData(e.currentTarget);
          const file=fields.get("file");
          fields.delete("file");
          const change={...Object.fromEntries(fields),revision:j.revision};
          if (file instanceof File && file.name) {
            const body=new FormData();
            body.append("file",file);
            body.append("change",new Blob([JSON.stringify(change)],{type:"application/json"}));
            void run(j.id+"/evidence",body);
          } else void run(j.id+"/events",change);
        }}>
          <label>Operation<select name="action">{choices(j,!!matter).map(a => <option key={a}>{a}</option>)}</select></label>
          <label>Proof reference or reason<input name="proof" required maxLength={300} /></label>
          {j.kind === "PHYSICAL" && <label>Verified item IDs<input name="inventory" /></label>}
          <label>Optional searchable proof PDF · 1 MB maximum<input type="file" name="file" accept=".pdf" /></label>
          <button>Record action</button>
        </form>}
      </section>)}
    </fieldset>
    <p role="status">{message}</p>
  </details>;
}
