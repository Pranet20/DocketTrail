import {useState} from "react";

type Doc={id:string;filename:string;revision:number;state:string};
type Props={code:string;matter:string;csrf:string;docs:Doc[];reviewer:boolean;reload:()=>Promise<void>};
type Page={page:number;method:string;text:string;flags:string[];
  entities:{field:string;value:string;evidence:string;confidence:string}[]};
type Analysis={model:string;kind:string;score:number;pages:Page[]};
type Desk={version:number;parties:{name:string}[];history:{reviewer:string;decision:string;
  old_value:string;new_value:string;page:number;source_version:number}[]};
type Results={answer:string|null;hits:{source:string;quote:string;score:number}[]};

export function Intelligence({code,matter,csrf,docs,reviewer,reload}:Props) {
  const [busy,setBusy]=useState(false);
  const [message,setMessage]=useState("");
  const [selected,setSelected]=useState("");
  const [result,setResult]=useState<Analysis>();
  const [desk,setDesk]=useState<Desk>();
  const [party,setParty]=useState(0);
  const [hits,setHits]=useState<Results>();
  const current=docs.filter(d=>d.state==="READY" && !docs.some(n=>
    n.filename===d.filename && n.state==="READY" && n.revision>d.revision));
  const id=selected || current[0]?.id;

  async function api(path:string,body?:object) {
    const res=await fetch("/v1/matters/"+matter+"/intelligence/"+path,{
      method:body?"POST":"GET",body:JSON.stringify(body),signal:AbortSignal.timeout(60000),
      headers:{"X-Firm":code,"Content-Type":"application/json","X-CSRF-TOKEN":csrf}
    });
    if (!res.ok) throw new Error((await res.json().catch(()=>null))?.detail || "Refresh sources and check access.");
    return res.json();
  }

  async function run(work:()=>Promise<void>) {
    setBusy(true);
    setMessage("Working locally…");
    try {
      await work();
      setMessage("Updated. Verify the original before using suggestions.");
    } catch(error) {
      setResult(undefined);
      setDesk(undefined);
      setHits(undefined);
      setMessage(error instanceof Error?error.message:"Refresh and retry.");
    } finally { setBusy(false); }
  }

  function decide(decision:string,page:number,entity:number,value?:string) {
    void run(async()=>{
      await api(id+"/review",{version:desk?.version,party,page,entity,decision,value});
      setDesk(await api("review"));
      await reload();
    });
  }

  return <details>
    <summary>Document intelligence</summary>
    <p>Local English exercise · 12 pages per PDF. Text and scores are suggestions.
      OCR does not change the original or remove filing restrictions.</p>
    <fieldset disabled={busy}>
      <label>Current document<select value={id??""} onChange={e=>{
        setSelected(e.target.value);
        setResult(undefined);
        setDesk(undefined);
      }}>{current.map(d=><option key={d.id} value={d.id}>{d.filename} v{d.revision}</option>)}</select></label>
      <button disabled={!id} onClick={()=>void run(async()=>{
        setResult(await api(id+"/analyze",{}));
        if (reviewer) setDesk(await api("review"));
      })}>Analyze document</button>
      {reviewer && <button disabled={!id} onClick={()=>void run(async()=>{
        setDesk(await api("review"));
      })}>Manual party review</button>}
      {desk && <>
        <label>Party to update<select value={party} onChange={e=>setParty(Number(e.target.value))}>
          {desk.parties.map((p,i)=><option key={i} value={i}>{p.name}</option>)}
        </select></label>
        <p>Changing the selected name supersedes unsent approvals. Check the page and identity first.</p>
        <form onSubmit={e=>{
          e.preventDefault();
          const fields=new FormData(e.currentTarget);
          decide("MANUAL",Number(fields.get("page")),-1,String(fields.get("name")));
        }}>
          <label>Verified page<input name="page" type="number" min="1" required /></label>
          <label>Verified party name<input name="name" maxLength={120} required /></label>
          <button>Save verified name</button>
        </form>
        {desk.history.map((h,i)=><p key={i}>{h.decision} · {h.old_value} → {h.new_value} · page {h.page}
          · {h.reviewer} · matter v{h.source_version}</p>)}
      </>}
      {result && <>
        <h4>{result.kind} · model score {result.score} · {result.model}</h4>
        {result.pages.map(p=><section key={p.page}>
          <h4>Page {p.page} · {p.method} · {p.flags.join(", ")}</h4>
          {p.entities.map((e,i)=><p key={i}>{e.evidence} · {e.confidence}
            {desk && ["petitioner","respondent","applicant"].includes(e.field) && <>
              <button disabled={e.confidence!=="label match"} onClick={()=>decide("ACCEPT",p.page,i)}>
                Apply {e.value} to selected party</button>
              <button onClick={()=>decide("REJECT",p.page,i)}>Reject suggestion</button>
            </>}</p>)}
          <details><summary>Extracted text</summary><pre>{p.text}</pre></details>
        </section>)}
      </>}
      <form onSubmit={e=>{
        e.preventDefault();
        const fields=new FormData(e.currentTarget);
        void run(async()=>setHits(await api("search",{query:fields.get("q"),rules:fields.has("rules")})));
      }}>
        <label>Search analyzed pages<input name="q" required maxLength={300} /></label>
        <label><input name="rules" type="checkbox" /> Search exercise instructions instead</label>
        <button>Find evidence</button>
      </form>
      {hits && <>
        <p>{hits.answer??"No confident answer. Check the sources."}</p>
        {hits.hits.map((h,i)=><p key={i}>{h.source} · similarity {h.score} · {h.quote}</p>)}
      </>}
    </fieldset>
    <p role="status">{message}</p>
  </details>;
}
