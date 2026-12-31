import { useEffect, useState } from "react";
import { createRoot } from "react-dom/client";
import "./style.css";
import { Workspace } from "./Workspace";

type Connection = "Checking" | "Connected" | "Unavailable";

function App() {
  const [connection, setConnection] = useState<Connection>("Checking");
  const [attempt, setAttempt] = useState(0);

  useEffect(() => {
    const controller = new AbortController();
    const timer = setTimeout(() => controller.abort(), 5000);
    let active = true;

    async function check() {
      setConnection("Checking");
      try {
        const response = await fetch("/v1/system/status", {
          signal: controller.signal,
          cache: "no-store",
        });
        if (!response.ok) throw new Error("Status request failed");
        const data: unknown = await response.json();
        if (typeof data !== "object" || data === null ||
            !("status" in data && data.status === "UP") ||
            !("mode" in data && data.mode === "SIMULATION") ||
            !("service" in data && data.service === "filing-core")) {
          throw new Error("Unexpected status response");
        }
        if (active) setConnection("Connected");
      } catch {
        if (active) setConnection("Unavailable");
      } finally {
        clearTimeout(timer);
      }
    }

    void check();
    return () => {
      active = false;
      controller.abort();
      clearTimeout(timer);
    };
  }, [attempt]);

  return (
    <main>
      <header>DocketTrail &nbsp; / &nbsp; LOCAL DEMO</header>
      <h1>Workspace connection</h1>
      <p role="status" className={connection}>{connection}</p>
      <p>{connection === "Connected"
        ? "filing-core · SIMULATION"
        : connection === "Checking"
          ? "Contacting the local Java service…"
          : "Check that Spring Boot is running on port 8080, then retry."}</p>
      <button disabled={connection === "Checking"} onClick={() => setAttempt(n => n + 1)}>
        Check connection
      </button>
      {connection === "Connected" && <Workspace />}
      <footer>Last check only · No live court connection</footer>
    </main>
  );
}

createRoot(document.getElementById("root")!).render(<App />);
