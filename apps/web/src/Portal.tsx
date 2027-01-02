import { useEffect, useRef, useState } from "react";
import { request } from "./Firms";

type Props = { code:string; csrf:string };
type CaseProps = Props & { matter:string };
type Doc = { filename:string; revision:number; id:string };
type Grant = Doc & { purpose:string; expires:string; response?:string; reviewed_at?:string };
type History = Grant & { recipient:string; revoked?:string; comment?:string };
type Inbox = {
  shares:Grant[];
  notices:{id:string; kind:string; read_at?:string; created:string}[];
  requests:{id:string; category:string; state:string}[];
  portfolio:{department:string; title:string; status:string}[];
};
type Ops = {
  queue:{state:string; total:number}[];
  dead:{id:string; kind:string}[];
  intake:{id:string; category:string; applicant:string; summary:string}[];
  analyses:{model:string; total:number}[];
  reviews:{model:string; decision:string; total:number}[];
};
const base="/v1/portal/";

function usePanel<T>({code,csrf}:Props,path:string) {
  const [open,toggle]=useState(false);
  const [data,set]=useState<T>();
  const [error,warn]=useState("");
  const [busy,lock]=useState(false);
  const [epoch,reload]=useState(0);
  const key=useRef(crypto.randomUUID());
  useEffect(()=>{
    if (!open || !path) return;
    let live=true;
    let timer:number;
    async function refresh() {
      try {
        const result=await request(base+path,"GET",undefined,"",{"X-Firm":code});
        if (live) set(result);
      } catch {
        if (live) { set(undefined); warn("View unavailable. Check access and refresh."); }
      } finally {
        if (live) timer=window.setTimeout(refresh,6000);
      }
    }
    void refresh();
    return ()=>{ live=false; clearTimeout(timer); };
  },[open,code,path,epoch]);

  async function run(action:string,body?:object,download=false) {
    lock(true);
    warn("");
    try {
      if (download) {
        const response=await fetch(base+action,{headers:{"X-Firm":code},cache:"no-store"});
        if (!response.ok || !response.headers.get("Content-Type")?.startsWith("application/pdf"))
          throw new Error("Access unavailable");
        const link=document.createElement("a");
        link.href=URL.createObjectURL(await response.blob());
        link.download="revision.pdf";
        link.click();
        setTimeout(()=>URL.revokeObjectURL(link.href),1000);
      } else {
        await request(base+action,"POST",body,csrf,{"X-Firm":code});
        key.current=crypto.randomUUID();
        warn("Saved in portal.");
      }
    } catch (e) {
      warn(e instanceof Error ? e.message : "Request failed");
    } finally {
      lock(false);
      reload(x=>x+1);
    }
  }
  return {data,busy,run,key,feedback:<p aria-live="polite">{error}</p>,
    onToggle:(e:React.SyntheticEvent<HTMLDetailsElement>)=>toggle(e.currentTarget.open)};
}

export function Portal(props:Props) {
  const [telugu,language]=useState(false);
  const t=(en:string,te:string)=>telugu?te:en;
  const p=usePanel<Inbox>(props,"inbox");
  return <details className="portal" onToggle={p.onToggle} lang={telugu?"te":"en"}>
    <summary>{t("Client portal","క్లయింట్ పోర్టల్")}</summary>
    <button onClick={()=>language(!telugu)}>{telugu?"English":"తెలుగు"}</button>
    {p.feedback}
    {p.data && <fieldset disabled={p.busy}>
      <legend>{t("Shared with me","నాతో పంచుకున్నవి")}</legend>
      {!p.data.shares.length && t("No active shares","అందుబాటులో పత్రాలు లేవు")}
      {p.data.shares.map(s=><section key={s.id}>
        <h3>{s.filename} v{s.revision}</h3>
        <p>{s.purpose} · {t("Until","వరకు")} {new Date(s.expires).toLocaleString()}</p>
        <button onClick={()=>void p.run(s.id+"/pdf",undefined,true)}>{t("Download revision","పత్రాన్ని డౌన్‌లోడ్ చేయండి")}</button>
        {s.response ? <p>{s.response} · {s.reviewed_at?t("Reviewed","సమీక్షించారు"):t("Awaiting review","సమీక్ష కోసం వేచి ఉంది")}</p> :
          <form onSubmit={e=>{
            e.preventDefault();
            void p.run(s.id+"/reply",Object.fromEntries(new FormData(e.currentTarget)));
          }}>
            <label>{t("Decision","నిర్ణయం")}<select aria-label={t("Decision","నిర్ణయం")} name="decision" required defaultValue="">
              <option value="">—</option><option value="CONFIRM">{t("Confirm","నిర్ధారించండి")}</option>
              <option value="CORRECT">{t("Request correction","సవరణ కోరండి")}</option>
            </select></label>
            <label>{t("Note required for corrections","సవరణకు కారణం అవసరం")}<textarea name="comment" maxLength={500}/></label>
            <button>{t("Send final response","తుది సమాధానం పంపండి")}</button>
          </form>}
      </section>)}
      <h3>{t("Notifications","నోటిఫికేషన్లు")}</h3>
      {p.data.notices.map(n=><p key={n.id}>{n.kind} · {new Date(n.created).toLocaleString()}
        {!n.read_at && <button onClick={()=>void p.run("read/"+n.id)}>{t("Mark read","చదివాను")}</button>}</p>)}
      <h3>{t("Department portfolio","విభాగం కేసులు")}</h3>
      {p.data.portfolio.map((m,i)=><p key={i}>{m.department} · {m.title} · {m.status}</p>)}
      <h3>{t("Guided intake","దరఖాస్తు")}</h3>
      <p>{t("Use synthetic details only. Wait for staff verification. This does not file a case.",
        "నమూనా వివరాలు మాత్రమే ఇవ్వండి. సిబ్బంది ధృవీకరణ కోసం వేచి ఉండండి. ఇది కేసు దాఖలు చేయదు.")}</p>
      {p.data.requests.map(r=><p key={r.id}>{r.category} · {r.state}</p>)}
      <form onSubmit={e=>{
        e.preventDefault();
        void p.run("intake",{id:p.key.current,...Object.fromEntries(new FormData(e.currentTarget))});
      }}>
        <label>{t("1. Request type","1. అభ్యర్థన రకం")}<select name="category">
          <option value="NEW">{t("New","కొత్తది")}</option><option value="FOLLOWUP">{t("Follow up","తదుపరి సమాచారం")}</option>
        </select></label>
        <label>{t("2. Brief summary","2. సారాంశం")}<textarea name="summary" required maxLength={400}/></label>
        <button>{t("3. Request verification","3. ధృవీకరణ కోరండి")}</button>
      </form>
    </fieldset>}
  </details>;
}

export function Sharing(props:CaseProps & {docs:(Doc & {state:string})[]}) {
  const path="matter/"+props.matter;
  const p=usePanel<History[]>(props,path);
  return <details className="portal" onToggle={p.onToggle}>
    <summary>Share a revision and review replies</summary>
    {p.feedback}
    <fieldset disabled={p.busy}>
      <form onSubmit={e=>{
        e.preventDefault();
        const fields=new FormData(e.currentTarget);
        void p.run(path+"/shares",{...Object.fromEntries(fields),hours:Number(fields.get("hours")),id:p.key.current});
      }}>
        <label>Exact revision<select name="document" required defaultValue="">
          <option value="">Choose a PDF</option>
          {props.docs.filter(d=>d.state==="READY").map(d=><option key={d.id} value={d.id}>{d.filename} v{d.revision}</option>)}
        </select></label>
        <label>Verified client account ID<input name="recipient" required/></label>
        <label>Sharing purpose<input name="purpose" required maxLength={200}/></label>
        <label>Access hours<input name="hours" type="number" defaultValue={24} min={1} max={168} required/></label>
        <button>Share selected PDF</button>
      </form>
      {p.data?.map(s=><section key={s.id}>
        <strong>{s.filename} v{s.revision} · {s.recipient}</strong>
        <p>{s.purpose} · {s.revoked?"Revoked":"Expires "+new Date(s.expires).toLocaleString()}</p>
        <p>{s.response} {s.comment}</p>
        {s.response && !s.reviewed_at && <button onClick={()=>void p.run(path+"/"+s.id+"/review")}>Mark reviewed</button>}
        {!s.revoked && <button onClick={()=>void p.run(path+"/"+s.id+"/revoke")}>Revoke share</button>}
      </section>)}
    </fieldset>
  </details>;
}

export function Portfolio(props:CaseProps) {
  const p=usePanel(props,"");
  return <details className="portal">
    <summary>Department visibility</summary>
    {p.feedback}
    <form onSubmit={e=>{
      e.preventDefault();
      const {action,...body}=Object.fromEntries(new FormData(e.currentTarget));
      void p.run("matter/"+props.matter+"/portfolio/"+action,body);
    }}>
      <label>Department<input name="department" maxLength={60} required/></label>
      <label>Existing member ID<input name="subject" required/></label>
      <select aria-label="Portfolio change" name="action"><option value="grant">Grant</option><option value="remove">Remove</option></select>
      <button disabled={p.busy}>Update title and status visibility</button>
    </form>
  </details>;
}

export function Operations(props:Props) {
  const p=usePanel<Ops>(props,"operations");
  return <details className="portal" onToggle={p.onToggle}>
    <summary>Administrator · intake and notification jobs</summary>
    {p.feedback}
    {p.data && <fieldset disabled={p.busy}>
      {p.data.intake.map(i=><section key={i.id}>
        <p>{i.category} · {i.applicant} · {i.summary}</p>
        <button onClick={()=>void p.run("intake/"+i.id+"/verify")}>Verify demo intake</button>
        <button onClick={()=>void p.run("intake/"+i.id+"/decline")}>Decline</button>
      </section>)}
      {p.data.queue.map(q=><p key={q.state}>{q.state} · {q.total}</p>)}
      {p.data.dead.map(j=><button key={j.id} onClick={()=>void p.run("replay/"+j.id)}>Replay {j.kind} · {j.id}</button>)}
      <h3>Model activity</h3>
      {p.data.analyses.map(a=><p key={a.model}>{a.model} · {a.total} analyses</p>)}
      {p.data.reviews.map(r=><p key={r.model+r.decision}>{r.model} · {r.decision} · {r.total}</p>)}
    </fieldset>}
  </details>;
}
