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
