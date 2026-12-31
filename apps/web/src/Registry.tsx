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
