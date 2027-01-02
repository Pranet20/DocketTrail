import { Portal, Operations } from "./Portal";
import { Finance } from "./Finance";
import { Dispatch } from "./Dispatch";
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
        <label>Role <select name="role"><option>CLERK</option><option>ADVOCATE</option><option>ADMIN</option><option>ACCOUNTANT</option><option>SUPPORT</option></select></label>
        <button disabled={!code}>Invite</button>
      </form>
      {team.map(g => <article key={g.id}>
        <p>{g.user} · {g.role}</p>
        <p>{g.expires ? `Invitation ID ${g.id} · expires ${g.expires}` : "Active"}</p>
        <button onClick={() => void run("remove", undefined, g.id)}>Revoke</button>
      </article>)}
    </fieldset>
    <p role="status">{message === "Checking session…" ? "" : message}</p>
    {code && <Portal key={"portal"+code} code={code} csrf={me.csrf} />}
    {code && <Operations key={"ops"+code} code={code} csrf={me.csrf} />}
    {code && <Finance key={"finance"+code} code={code} csrf={me.csrf} />}
    {code && <Dispatch key={"inbox"+code} code={code} csrf={me.csrf} />}
    {code && <Cases key={code} code={code} {...me} />}
  </section>;
}
