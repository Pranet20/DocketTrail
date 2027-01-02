import { Portfolio } from "./Portal";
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
          profileId: data.get("profile"), filingType: String(data.get("parent")).trim() ? "SUBSEQUENT" : "NEW",
          parentRef: data.get("parent"), parties: [{ name: data.get("party") }] });
      }}>
        <label>Client <select name="client">{clients.map(c =>
          <option key={c.id} value={c.id}>{c.name} · {c.id}</option>)}</select></label>
        <label>Case title<input required name="title" maxLength={160} /></label>
        <label>Party name<input required name="party" maxLength={120} /></label>
        <label>Exercise profile<select name="profile">
          <option value="telangana-writ-demo">Telangana civil writ</option>
          <option value="district-civil-demo">District civil suit · provisional</option>
        </select></label>
        <label>Parent simulation registration · leave blank for new matters<input name="parent" /></label>
        <button>Create case</button>
      </form>}
      {cases.map(m => <article key={m.id}>
        <h3>{m.title}</h3>
        <p>{m.client_name} · {m.status} · v{m.version}</p>
        {m.status === "OPEN" && <Filing actor={id} code={code} csrf={csrf} matter={m.id} />}
        {m.lead === id && <>
          <Portfolio code={code} csrf={csrf} matter={m.id} />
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
