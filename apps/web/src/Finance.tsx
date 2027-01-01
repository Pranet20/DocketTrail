import { useRef, useState } from "react";
import { request } from "./Firms";

type Bill = { id:string; packet_id:string; base:number; pages:number; rate:number; total:number;
  paid:number; waived:number; refunded:number; reserved:number; issued:string; stage:string };
type Order = { id:string; invoice_id?:string; component:string; kind:string; state:string; amount:number };
type Desk = { causes:{category:string;count:number}[]; invoices:Bill[]; orders:Order[]; events:{order_id:string;reference:string;result:string;reported:number;currency:string}[];
  journal:{order_id:string;debit:string;credit:string;paise:number;posted:string}[];
  balances:{debit:string;credit:string;paise:string}[];
  corrections:{open_returns:number;median_seconds:number|null};
  tickets:{job:string;revision:number;category:string;resolved:boolean}[];
  audit:{actor:string;action:string;object_id:string;occurred_at:string}[] };
type Props = {code:string;csrf:string;matter?:string;packet?:string};
const money = (n:number) => new Intl.NumberFormat("en-IN",{style:"currency",currency:"INR"}).format(n/100);

export function Finance({code,csrf,matter,packet}:Props) {
  const [data,setData]=useState<Desk>();
  const [tickets,setTickets]=useState<Desk["tickets"]>([]);
  const [busy,setBusy]=useState(false);
  const [message,setMessage]=useState("");
  const [comparison,setComparison]=useState<Record<string,string>>();
  const pending=useRef({key:"",id:""});
  const root="/v1/finance/";
  const headers={"X-Firm":code};

  async function refresh(path?:string,body?:object) {
    setComparison(undefined);
    setBusy(true);
    setMessage("");
    try {
      if (path && path!=="tickets") {
        const key=JSON.stringify([path,body]);
        if (pending.current.key!==key) pending.current={key,id:crypto.randomUUID()};
        const payload=body && !path.startsWith("tickets/") ? {...body,id:pending.current.id} : body;
        await request(root+path,"POST",payload,csrf,headers);
        pending.current.key="";
      }
      if (path?.startsWith("tickets")) {
        setTickets(await request(root+"tickets","GET",undefined,"",headers));
        setMessage("Tickets refreshed.");
        return;
      }
      if (matter) {
        const result=await request(root+"matter/"+matter+"/invoice/"+packet,"POST",{},csrf,headers);
        setData({...result,invoices:[result.invoice]});
      } else setData(await request(root+"desk","GET",undefined,"",headers));
      setMessage("Finance refreshed.");
    } catch (error) {
      setMessage(error instanceof Error ? error.message : "Check the current state before retrying.");
    } finally { setBusy(false); }
  }

  return <details>
    <summary>{matter?"Invoice and refunds":"Finance and support desk"}</summary>
    <p>INR simulation only. No money moves. Enter amounts in whole paise.</p>
    <fieldset disabled={busy}>
      <button onClick={()=>void refresh()}>{matter?"View invoice":"Refresh finance desk"}</button>
      {!matter && <button onClick={()=>void refresh("tickets")}>Support queue</button>}
      {tickets.map(t=><p key={t.job+t.revision}>{t.job} · {t.category} · {t.resolved?"Resolved":
        <button onClick={()=>void refresh("tickets/"+t.job+"/resolve",{revision:t.revision})}>Resolve ticket</button>}</p>)}
      {data?.invoices.map(b=>{
        const order="matter/"+matter+"/orders/"+b.id;
        const occupied=data.orders.some(o=>(matter || o.invoice_id===b.id) && o.kind!=="REFUND" &&
          !["FAILED","DECLINED"].includes(o.state));
        return <section key={b.id}>
          <h4>Exercise invoice · {money(b.total)}</h4>
          <p>{b.id} · {b.issued} · {b.stage} · Packet {b.packet_id}</p>
          <p>Base {money(b.base)} + {b.pages} pages × {money(b.rate)} = {money(b.total)}</p>
          <p>Paid {money(b.paid)} · Waived {money(b.waived)} · Reserved {money(b.reserved)} · Refunded {money(b.refunded)}</p>
          {b.total===0 && <p>Zero due. No payment required.</p>}
          {matter && b.stage==="APPROVED" && b.total>0 && !occupied && <>
            {["PAY","WAIVER"].map(kind=><button key={kind} onClick={()=>void refresh(order,
              {kind,amount:b.total,component:"TOTAL"})}>{kind==="PAY"?"Request payment":"Request waiver"}</button>)}
          </>}
          {matter && ["BASE","PAGES"].map(component=>{
            const rows=data.orders.filter(o=>o.component===component);
            const due=rows.filter(o=>o.state==="SETTLED").reduce((n,o)=>n+(o.kind==="REFUND"?o.amount:-o.amount),0);
            if (due<=0 || rows.some(o=>o.kind==="TOPUP" && ["PENDING","UNKNOWN"].includes(o.state))) return null;
            return <button key={component} onClick={()=>void refresh(order,{kind:"TOPUP",component,amount:due})}>
              Repay {component} · {money(due)}</button>;
          })}
          {matter && b.paid>b.refunded+b.reserved && <form onSubmit={e=>{
            e.preventDefault();
            const fields=new FormData(e.currentTarget);
            void refresh(order,{kind:"REFUND",component:fields.get("component"),amount:Number(fields.get("amount"))});
          }}>
            <label>Refund component<select name="component"><option>BASE</option><option>PAGES</option></select></label>
            <label>Refund paise<input type="number" min="1" required name="amount" /></label>
            <button>Reserve refund</button>
          </form>}
        </section>;
      })}
      {data?.orders.map(o=>{
        const path="orders/"+o.id+"/";
        const lookup=o.state==="UNKNOWN";
        const ref=data.events?.find(e=>e.order_id===o.id)?.reference;
        return <section key={o.id+o.state}>
          <h4>{o.kind} · {o.state} · {money(o.amount)}</h4>
          <p>{o.component} · {o.id} · {o.invoice_id}</p>
          {!matter && ["REFUND","WAIVER"].includes(o.kind) && o.state==="PENDING" && <>
            <button onClick={()=>void refresh(path+"approve")}>Approve {o.kind}</button>
            <button onClick={()=>void refresh(path+"decline")}>Decline {o.kind}</button>
          </>}
          {!matter && (lookup || (["PAY","TOPUP"].includes(o.kind) && o.state==="PENDING") ||
            (o.kind==="REFUND" && o.state==="APPROVED")) && <form onSubmit={e=>{
              e.preventDefault();
              const fields=new FormData(e.currentTarget);
              void refresh(path+(lookup?"lookup":"report"),{reference:fields.get("ref"),currency:"INR",
                amount:Number(fields.get("amount")),outcome:fields.get("outcome")});
            }}>
            <label>Simulation reference<input name="ref" required defaultValue={ref} readOnly={lookup} /></label>
            <label>Reported paise<input name="amount" required min="0" type="number" /></label>
            <label>Reported outcome<select required name="outcome"><option>UNKNOWN</option><option>SETTLED</option><option>FAILED</option></select></label>
            <button>{lookup?"Record lookup":"Record simulation"}</button>
          </form>}
        </section>;
      })}
      {!matter && data && <>
        <h4>Journal and reconciliation</h4>
        {data.balances.map(b=><p key={b.debit}>Dr {b.debit} · Cr {b.credit} · {b.paise} paise</p>)}
        {data.journal.map(j=><p key={j.order_id}>{j.posted} · {j.order_id} · Dr {j.debit} · Cr {j.credit} · {money(j.paise)}</p>)}
        {data.events.map((e,i)=><p key={i}>{e.reference} · {e.order_id} · {e.reported} {e.currency} minor units · {e.result}</p>)}
        <form onSubmit={e=>{
          e.preventDefault();
          const statement=String(new FormData(e.currentTarget).get("rows")).trim();
          const lines=statement ? statement.split(/\r?\n/).map(row=>{
            const [reference,currency,value,...extra]=row.trim().split(/\s+/);
            const signedPaise=Number(value);
            if (extra.length || !/^-?\d+$/.test(value) || !Number.isSafeInteger(signedPaise)) return null;
            return {reference,currency,signedPaise};
          }) : [];
          setBusy(true);
          setComparison(undefined);
          void request(root+"compare","POST",lines,csrf,headers).then(result=>{
            setComparison(result);
            setMessage("Comparison complete. No balances changed.");
          }).catch(()=>setMessage("Check statement format or permissions.")).finally(()=>setBusy(false));
        }}>
          <label>Full exercise statement · one reference, currency and signed paise per line
            <textarea name="rows" placeholder="PAY1 INR 50500" /></label>
          <button>Compare statement</button>
        </form>
        {comparison && Object.entries(comparison).map(([ref,result])=><p key={ref}>{ref} · {result}</p>)}
        <h4>Operations</h4>
        {data.causes.map(c=><p key={c.category}>{c.category} · {c.count} findings</p>)}
        <p>Open returns {data.corrections.open_returns} · Median correction time in seconds {data.corrections.median_seconds ?? "unavailable"}</p>
        <details><summary>Recent audit metadata</summary>
          {data.audit.map((a,i)=><p key={i}>{a.occurred_at} · {a.actor} · {a.action} · {a.object_id}</p>)}
        </details>
      </>}
    </fieldset>
    <p role="status">{message}</p>
  </details>;
}
