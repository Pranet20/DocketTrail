# Day 4 source reader

[Run and verify](Day-4.md) · [Prior reader](Day-3-source.md)

Each file below is complete. The notes cover changed lines, grouping adjacent lines that form a single statement or control flow. Numbers start at one in each file. Blank lines separate blocks. Closing delimiters end the corresponding scope. Earlier readers cover unchanged code.

## [services/filing-core/src/main/java/in/demo/filing/organisation/Dispatch.java](../services/filing-core/src/main/java/in/demo/filing/organisation/Dispatch.java)

- **1–9** · Put the controller beside the existing package-private services. Principal supplies the verified identity. Collections and UUID support response rows and keys. HTTP types carry the download, JdbcTemplate binds values, transactions keep one connection, and MVC annotations bind the route.
- **10–13** · Return serialized bodies, prefix every route with /v1/dispatch and let Spring wrap each handler in one transaction. A thrown runtime exception rolls back the job and evidence together.
- **14–16** · Vendor describes a service account, Job freezes one target and packet, Event carries the revision the user saw. The actor is deliberately absent from the request records.
- **17–29** · Keep five final dependencies. JdbcTemplate runs queries, Scope binds and audits, FirmService locks the workspace, Team verifies roles and Matters verifies assignment. Spring injects the only constructor, so no field injection or manual database creation is needed.
- **31–39** · Lock by code before checking archive state. The manager flag adds an owner or admin check. Ordinary recipients may be outsiders. Binding the UUID only scopes rows and still requires the subject filters below.
- **41–45** · Check null before calling String methods. Reject blanks and oversized values and strip edge whitespace so identical requests compare consistently.
- **47–51** · Map a read request, bind a manager and list only roster fields in label order.
- **53–59** · Restrict the path to add or disable. Read the subject from the validated body and allow only services that need a vendor record.
- **60–68** · Insert once or switch an active row off. The update count detects repeat mutations. Write a scoped audit entry, then return JSON for the shared browser client.
- **70–75** · Resolve a current member, require ADVOCATE, then query the specific matter through assignment. A valid membership alone is insufficient.
- **77–84** · Empty inventory is allowed for nonphysical work. TreeSet rejects duplicate tags and sorts distinct IDs. Splitting with negative limit keeps a trailing empty tag visible to validation. Joining makes B,A equal A,B while A,A cannot stand in for A,B.
- **86–93** · Map a matter-scoped POST and authorize first. Normalize inventory, kind, recipient and instructions once for both replay and insertion.
- **94–97** · Require stable IDs and a different target. Reject unknown channels. Equality between physical and empty means either a missing physical list or an inappropriate digital list.
- **98–102** · Query the existing request key under the firm lock. A single boolean compares all normalized business fields. No row means this is the first attempt.
- **103–107** · INSERT SELECT derives tenant, matter and packet from the same open case. Bound parameters prevent user input from becoming SQL.
- **108–112** · Require an approved lifecycle stage, the exact version before the manifest newline and an active provider for offline work. A zero-row insert reports conflict.
- **113–116** · Append assignment only on first creation. A conflicting reuse fails. An exact replay returns its original ID without adding an event.
- **118–122** · Store revision, authenticated subject, operation and mandatory proof, then audit within the same transaction. A failure leaves neither partial record.
- **124–128** · Project operational fields and the digest. Compute current access using database time, open case, usable packet and current vendor status.
- **129–135** · Join by all tenant keys. LEFT JOIN permits ordinary recipients. LATERAL finds each job's most recent revision via its primary key. ACTIVE restricts worker reads to actionable stages.
- **137–141** · Filter by authenticated recipient before returning the inbox. Omit client data, matter keys, proof history and other targets. Earliest expiry comes first.
- **143–151** · Authorize the supervisor and return separate current and historical collections. Join events to the same firm and matter, then order by timestamp and revision for reconstruction.
- **153–163** · Require a current assignment and open matter. A returned packet produces one row until a usable successor exists. NULLS FIRST surfaces unknown legacy return times without inventing dates.
- **165–170** · Resolve a PDF through the same active assignment predicate. Match firm, actor, job and exact packet. No row maps to 404.
- **171–176** · Extract the bytes, recompute the manifest-bound digest, and audit only a successful read. Return a non-cacheable attachment with a fixed safe filename.
- **178–184** · Map the mutation, bind and lock the firm, load the current event and derive worker identity and availability on the server.
- **185–189** · Separate stored state, channel and requested action. Pending includes a retry. Only a recorded pickup counts as carrying inventory.
- **190–193** · Workers lose access immediately on expiry or completion. Other actors must qualify as assigned advocates. Compare the supplied revision after authorization to reject stale writes.
- **194–198** · Workers acknowledge or bounce electronic jobs, report or fail visits, and must pick up physical goods before handoff or return. Unknown channels fail closed.
- **199–206** · Supervisors can revoke pending or failed work, retry eligible failures or reports, assess reports, recover outstanding custody, or close reconciled goods. Each branch lists its permitted predecessors.
- **207–214** · Reject any other transition. Check every physical ID except when cancelling before pickup. Advance by one, validate proof through append and return the recorded operation.

```java
package in.demo.filing.organisation;

import java.security.Principal;
import java.util.*;
import org.springframework.http.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/v1/dispatch")
@Transactional
class Dispatch {
    record Vendor(String subject, String kind, String label) {}
    record Job(UUID id, UUID packet, String kind, String recipient, String instructions, String inventory) {}
    record Event(int revision, String action, String proof, String inventory) {}
    private final JdbcTemplate db;
    private final Scope scope;
    private final FirmService firms;
    private final Team team;
    private final Matters cases;

    Dispatch(JdbcTemplate db, Scope scope, FirmService firms, Team team, Matters cases) {
        this.db = db;
        this.scope = scope;
        this.firms = firms;
        this.team = team;
        this.cases = cases;
    }

    private UUID bind(String code, Principal actor, boolean manager) {
        var firm = firms.get(code);
        if (firm.archived()) throw new NoSuchElementException("Inactive workspace");
        if (manager) {
            var role = team.role(firm, actor.getName());
            if (role != Team.Role.OWNER && role != Team.Role.ADMIN) throw new NoSuchElementException("Manager required");
        }
        return scope.bind(code);
    }

    private static String required(String value, int limit) {
        if (value == null || value.isBlank() || value.length() > limit)
            throw new IllegalArgumentException("Missing or oversized field");
        return value.strip();
    }

    @GetMapping("/vendors")
    List<?> vendors(@RequestHeader("X-Firm") String code, Principal actor) {
        return db.queryForList("select subject,kind,label,active from vendor where firm_id=? order by label",
            bind(code, actor, true));
    }

    @PostMapping("/vendors/{action:add|disable}")
    Map<String,String> vendor(@RequestHeader("X-Firm") String code, Principal actor, @PathVariable String action,
                @RequestBody Vendor v) {
        UUID firm = bind(code, actor, true);
        String subject = required(v.subject(),160);
        if (!Set.of("PHYSICAL","PROCESS").contains(required(v.kind(),20)))
            throw new IllegalArgumentException("Choose a vendor service");
        int changed = action.equals("add")
            ? db.update("insert into vendor(firm_id,subject,kind,label) values (?,?,?,?) on conflict do nothing",
                firm,subject,v.kind(),required(v.label(),100))
            : db.update("update vendor set active=false where firm_id=? and subject=? and kind=? and active",
                firm,subject,v.kind());
        if (changed != 1) throw new IllegalStateException("Duplicate or inactive vendor");
        scope.log(firm,actor.getName(),"vendor."+action+"."+v.kind()+"."+subject,firm);
        return Map.of("action",action);
    }

    private Matters.Access advocate(String code, Principal actor, UUID matter) {
        var a = cases.access(code,actor);
        if (team.role(a.firm(),a.user()) != Team.Role.ADVOCATE) throw new NoSuchElementException("Advocate required");
        cases.detail(a,matter);
        return a;
    }

    private static String inventory(String input) {
        if (input == null || input.isBlank()) return "";
        var tags = new TreeSet<String>();
        for (String tag : required(input,500).split(",",-1))
            if (!tag.strip().matches("[A-Za-z0-9_-]{1,40}") || !tags.add(tag.strip()))
                throw new IllegalArgumentException("Use distinct comma-separated item IDs");
        return String.join(",",tags);
    }

    @PostMapping("/matter/{matter}")
    Map<String,UUID> create(@RequestHeader("X-Firm") String code, Principal actor, @PathVariable UUID matter,
                            @RequestBody Job j) {
        var a = advocate(code,actor,matter);
        String items = inventory(j.inventory());
        String kind = required(j.kind(),20);
        String target = required(j.recipient(),160);
        String note = required(j.instructions(),300);
        if (j.id()==null || j.packet()==null || target.equals(a.user())
                || !Set.of("ELECTRONIC","PHYSICAL","PROCESS").contains(kind)
                || kind.equals("PHYSICAL") == items.isEmpty())
            throw new IllegalArgumentException("Check assignment, packet and inventory");
        var prior = db.queryForList("""
            select (issuer=? and matter_id=? and packet_id=? and recipient=? and kind=? and instructions=?
                and inventory=?) from dispatch where firm_id=? and id=?
            """, Boolean.class,a.user(),matter,j.packet(),target,kind,note,items,a.tenant(),j.id());
        if (prior.isEmpty()) {
            int count = db.update("""
                insert into dispatch(firm_id,id,matter_id,packet_id,issuer,recipient,kind,instructions,inventory)
                select p.firm_id,?,p.matter_id,p.id,?,?,?,?,? from packet p join matter m
                on m.firm_id=p.firm_id and m.id=p.matter_id
                where p.firm_id=? and p.matter_id=? and p.id=? and m.status='OPEN'
                and p.stage in ('APPROVED','QUEUED','RECEIVED','REGISTERED')
                and split_part(p.manifest,'|',3) like m.version::text || chr(10) || '%'
                and (?='ELECTRONIC' or exists(select from vendor where firm_id=? and subject=? and kind=? and active))
                """,j.id(),a.user(),target,kind,note,items,a.tenant(),matter,j.packet(),kind,a.tenant(),target,kind);
            if (count!=1) throw new IllegalStateException("Check approval, version and vendor");
            append(a.tenant(),j.id(),actor,0,"ASSIGNED","Initial assignment");
        } else if (!prior.get(0)) throw new IllegalStateException("Request ID already used");
        return Map.of("id",j.id());
    }

    private void append(UUID firm, UUID id, Principal actor, int revision, String action, String proof) {
        db.update("insert into dispatch_event(firm_id,job,revision,actor,action,proof) values (?,?,?,?,?,?)",
            firm,id,revision,actor.getName(),action,required(proof,300));
        scope.log(firm,actor.getName(),"dispatch."+action,id);
    }

    private static final String JOBS = """
        select d.id,d.matter_id,d.packet_id,d.recipient,d.kind,d.instructions,d.inventory,d.expires,
            e.action,e.revision,p.digest,
            (d.expires>clock_timestamp() and m.status='OPEN' and p.stage not in ('RETURNED','SUPERSEDED')
            and (d.kind='ELECTRONIC' or coalesce(v.active,false))) as available
        from dispatch d join packet p on (p.firm_id,p.matter_id,p.id)=(d.firm_id,d.matter_id,d.packet_id)
        join matter m on (m.firm_id,m.id)=(d.firm_id,d.matter_id)
        left join vendor v on (v.firm_id,v.subject,v.kind)=(d.firm_id,d.recipient,d.kind)
        cross join lateral (select action,revision from dispatch_event where firm_id=d.firm_id and job=d.id
            order by revision desc limit 1) e where d.firm_id=?
        """;
    private static final String ACTIVE = " where available and action in ('ASSIGNED','RETRY','PICKUP')";

    @GetMapping("/inbox")
    List<?> inbox(@RequestHeader("X-Firm") String code, Principal actor) {
        return db.queryForList("select id,kind,instructions,inventory,expires,action,revision,digest from ("
            + JOBS + " and d.recipient=?) q" + ACTIVE + " order by expires",bind(code,actor,false),actor.getName());
    }

    @GetMapping("/matter/{matter}")
    Map<String,?> track(@RequestHeader("X-Firm") String code, Principal actor, @PathVariable UUID matter) {
        var a = advocate(code,actor,matter);
        return Map.of("jobs",db.queryForList(JOBS+" and d.matter_id=? order by d.expires",a.tenant(),matter),
            "history",db.queryForList("""
                select job,revision,actor,action,proof,recorded from dispatch_event e join dispatch d
                on d.firm_id=e.firm_id and d.id=e.job where d.firm_id=? and d.matter_id=? order by recorded,revision
                """,a.tenant(),matter));
    }

    @GetMapping("/reminders")
    List<?> reminders(@RequestHeader("X-Firm") String code, Principal actor) {
        var a = cases.access(code,actor);
        return db.queryForList("""
            select p.matter_id,p.id,p.returned_at from packet p join assignment g using(firm_id,matter_id)
            join matter m on m.firm_id=p.firm_id and m.id=p.matter_id
            where p.firm_id=? and g.subject=? and m.status='OPEN' and p.stage='RETURNED'
            and not exists(select from packet n where n.stage<>'SUPERSEDED' and (n.firm_id,n.matter_id,n.previous)=(p.firm_id,p.matter_id,p.id))
            order by p.returned_at nulls first
            """,a.tenant(),a.user());
    }

    @GetMapping("/{id}/copy")
    ResponseEntity<byte[]> copy(@RequestHeader("X-Firm") String code, Principal actor, @PathVariable UUID id) {
        UUID firm = bind(code,actor,false);
        var row = db.queryForList("select pdf,x.manifest,q.digest from ("+JOBS+" and d.id=? and d.recipient=?) q "
            +"join packet x on x.firm_id=? and x.id=q.packet_id and x.matter_id=q.matter_id"+ACTIVE,
            firm,id,actor.getName(),firm).stream().findFirst().orElseThrow();
        byte[] pdf = (byte[]) row.get("pdf");
        if (!Filing.packetDigest((String) row.get("manifest"),pdf).equals(row.get("digest"))) throw new IllegalStateException("Packet damaged");
        scope.log(firm,actor.getName(),"dispatch.read",id);
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).contentType(MediaType.APPLICATION_PDF)
            .header("Content-Disposition","attachment; filename=simulation.pdf").body(pdf);
    }

    @PostMapping("/{id}/events")
    Map<String,String> event(@RequestHeader("X-Firm") String code, Principal actor, @PathVariable UUID id,
               @RequestBody Event change) {
        UUID firm = bind(code,actor,false);
        var row = db.queryForList(JOBS+" and d.id=?",firm,id).stream().findFirst().orElseThrow();
        boolean worker = actor.getName().equals(row.get("recipient"));
        boolean available = Boolean.TRUE.equals(row.get("available"));
        String state = (String) row.get("action");
        String kind = (String) row.get("kind");
        String action = required(change.action(),30);
        boolean pending = Set.of("ASSIGNED","RETRY").contains(state);
        boolean carrying = state.equals("PICKUP");
        if (worker) {
            if (!available || !(pending || carrying)) throw new NoSuchElementException("Assignment unavailable");
        } else advocate(code,actor,(UUID) row.get("matter_id"));
        if (!Objects.equals(change.revision(),row.get("revision"))) throw new IllegalStateException("Refresh job");
        boolean allowed = worker ? switch (kind) {
            case "ELECTRONIC" -> Set.of("ACK","BOUNCE").contains(action);
            case "PROCESS" -> Set.of("REPORT","FAIL").contains(action);
            case "PHYSICAL" -> pending ? action.equals("PICKUP") : Set.of("HANDOFF","RETURN").contains(action);
            default -> false;
        } : switch (action) {
            case "REVOKE" -> pending || Set.of("BOUNCE","FAIL").contains(state);
            case "RETRY" -> available && Set.of("BOUNCE","FAIL","REPORT").contains(state);
            case "REVIEWED" -> state.equals("REPORT");
            case "RECOVER" -> carrying;
            case "CLOSE" -> Set.of("HANDOFF","RETURN","RECOVER").contains(state);
            default -> false;
        };
        if (!allowed) throw new IllegalStateException("Transition unavailable");
        if (kind.equals("PHYSICAL") && !action.equals("REVOKE")
                && !inventory(change.inventory()).equals(row.get("inventory")))
            throw new IllegalStateException("Reconcile every item first");
        append(firm,id,actor,change.revision()+1,action,change.proof());
        return Map.of("action",action);
    }
}
```

## [services/filing-core/src/main/resources/db/migration/V4__dispatch.sql](../services/filing-core/src/main/resources/db/migration/V4__dispatch.sql)

- **1–2** · Add a nullable return time and give the application only the new column update permission. Old return times remain unknown.
- **4–11** · Scope a vendor to firm, subject and service. Restrict the service, require a label and default to active. The composite key allows different service types for one person.
- **12–18** · Store a request UUID, parent matter, fixed packet and one recipient. Derive a null vendor key for electronic messages so ordinary users need no vendor row.
- **19–23** · Separate issuer and target. Require instructions and inventory exactly for physical work. Database time starts the 48-hour access window.
- **24–29** · Prevent cross-tenant links with composite foreign keys. Use one index per common lookup, by worker and expiry or by matter.
- **30–40** · Each event belongs to one job. Nonnegative revision, actor, action, proof and database time record the transition. The key forbids a second event at the same revision.
- **41–52** · Store scope, proposal author, source and extra checklist flag. A different publisher can close the proposal. Retirement may coincide with publication to represent rejection.
- **53–54** · Partial unique indexes allow historical rows but only one live revision and one pending draft per tenant and profile.
- **55–66** · Tie manual notes to a case, require an order or hearing, and distinguish the supplied calendar date from the time of recording. A note cannot create a registration.
- **67–68** · Permit reading and appending notes. Permit updates only to the rule decision fields.
- **69–77** · Loop over the five new relations. Quote identifiers with %I, force policies even for ordinary owners and compare firm_id with the transaction-local setting. An unset scope matches nothing.
- **78–79** · Allow only vendor active-state changes. The runtime login can read and append jobs and history without update or delete rights.

```sql
ALTER TABLE packet ADD COLUMN returned_at timestamptz;
GRANT UPDATE(returned_at) ON packet TO docket_app;

CREATE TABLE vendor (
    firm_id uuid REFERENCES firm,
    subject varchar(160),
    kind text CHECK (kind IN ('PHYSICAL','PROCESS')),
    label varchar(100) NOT NULL,
    active boolean NOT NULL DEFAULT true,
    PRIMARY KEY(firm_id,subject,kind)
);
CREATE TABLE dispatch (
    firm_id uuid,
    id uuid,
    matter_id uuid NOT NULL,
    packet_id uuid NOT NULL,
    kind text NOT NULL CHECK (kind IN ('ELECTRONIC','PHYSICAL','PROCESS')),
    recipient varchar(160) NOT NULL,
    vendor_kind text GENERATED ALWAYS AS (nullif(kind,'ELECTRONIC')) STORED,
    issuer text NOT NULL CHECK (issuer <> recipient),
    instructions varchar(300) NOT NULL,
    inventory varchar(500) NOT NULL CHECK ((kind='PHYSICAL')=(inventory<>'')),
    expires timestamptz NOT NULL DEFAULT (now()+interval '48 hours'),
    PRIMARY KEY(firm_id,id),
    FOREIGN KEY(firm_id,matter_id,packet_id) REFERENCES packet(firm_id,matter_id,id),
    FOREIGN KEY(firm_id,recipient,vendor_kind) REFERENCES vendor(firm_id,subject,kind)
);
CREATE INDEX worker_inbox ON dispatch(firm_id,recipient,expires);
CREATE INDEX matter_jobs ON dispatch(firm_id,matter_id);
CREATE TABLE dispatch_event (
    firm_id uuid,
    job uuid,
    revision int CHECK (revision>=0),
    actor text NOT NULL,
    action text NOT NULL,
    proof varchar(300) NOT NULL,
    recorded timestamptz NOT NULL DEFAULT clock_timestamp(),
    PRIMARY KEY(firm_id,job,revision),
    FOREIGN KEY(firm_id,job) REFERENCES dispatch(firm_id,id)
);
CREATE TABLE rule_revision (
    firm_id uuid REFERENCES firm,
    id uuid,
    profile text NOT NULL,
    author text NOT NULL,
    source varchar(1000) NOT NULL,
    extra boolean NOT NULL,
    publisher text CHECK (publisher<>author),
    published timestamptz,
    retired timestamptz CHECK (retired>=published),
    PRIMARY KEY(firm_id,id)
);
CREATE UNIQUE INDEX one_live ON rule_revision(firm_id,profile) WHERE published IS NOT NULL AND retired IS NULL;
CREATE UNIQUE INDEX one_draft ON rule_revision(firm_id,profile) WHERE published IS NULL;
CREATE TABLE matter_note (
    firm_id uuid,
    matter_id uuid,
    id uuid DEFAULT gen_random_uuid(),
    actor text NOT NULL,
    kind text NOT NULL CHECK (kind IN ('ORDER','HEARING')),
    event_date date NOT NULL,
    reference varchar(1000) NOT NULL,
    recorded timestamptz NOT NULL DEFAULT clock_timestamp(),
    PRIMARY KEY(firm_id,matter_id,id),
    FOREIGN KEY(firm_id,matter_id) REFERENCES matter(firm_id,id)
);
GRANT SELECT, INSERT ON matter_note TO docket_app;
GRANT SELECT, INSERT, UPDATE(publisher,published,retired) ON rule_revision TO docket_app;
DO $$
DECLARE t text;
BEGIN
    FOREACH t IN ARRAY ARRAY['vendor','dispatch','dispatch_event','rule_revision','matter_note'] LOOP
        EXECUTE format('ALTER TABLE %I ENABLE ROW LEVEL SECURITY', t);
        EXECUTE format('ALTER TABLE %I FORCE ROW LEVEL SECURITY', t);
        EXECUTE format('CREATE POLICY tenant ON %I USING (firm_id=nullif(current_setting(''docket.firm'',true),'''')::uuid)',t);
    END LOOP;
END $$;
GRANT SELECT, INSERT, UPDATE(active) ON vendor TO docket_app;
GRANT SELECT, INSERT ON dispatch,dispatch_event TO docket_app;
```

## [apps/web/src/Dispatch.tsx](../apps/web/src/Dispatch.tsx)

- **1–9** · Import state, a ref for retries and the existing request helper. Props distinguish supervision by matter from an inbox. Job, Entry, Vendor and Reminder describe the four server projections. Optional fields are absent from the restricted inbox.
- **11–16** · Give recipients the appropriate electronic, process or custody controls for their assignment. UI choices help users, while the server enforces permissions.
- **17–26** · Only offer retries while access remains available. Map the latest action to valid supervisor operations. A terminal state has no buttons.
- **28–34** · Destructure the session inputs. Keep jobs, evidence, roster, reminders, messages and busy state separate so a roster refresh cannot overwrite tracking.
- **35–39** · Keep a pending request key across renders. Build the base path and select matter or inbox. Send the firm code in a header.
- **40–46** · Default to refreshing the current view, disable repeat clicks and clear stale messages. Downloads need a binary fetch with a timeout and PDF type check.
- **47–53** · Create a temporary object URL, trigger an attachment download and release memory after the browser consumes it. Return before JSON processing.
- **54–60** · Send mutations with CSRF, forget a confirmed creation key and refresh the right list. The next read retrieves authoritative state.
- **61–72** · Set the relevant collection, show the count and clear stale data on failure. Finally always re-enables controls, including after a download.
- **74–79** · Present scope and privacy warnings before any assignment. Disable the fieldset during a request and label the refresh action according to role.
- **80–86** · Prevent native navigation, serialize form values and keep the same UUID for an unchanged unconfirmed request. Different data starts a new request.
- **87–96** · List eligible packet stages, then capture one channel, account, limited instructions and optional inventory. A single recipient per request permits independent evidence and revocation.
- **97–104** · Show redacted reminders and a separate manager section. Submit roster data through the same authenticated helper.
- **105–113** · Collect subject, display label and service type. Key the row by both subject and kind. Replace the disable control with disabled text after refresh.
- **114–120** · Count jobs awaiting attention. Key each section by job and revision so the old evidence form resets. Show the expiry and digest. Only the inbox offers this download path.
- **121–126** · Match ordered history to each job. Only render a form when choices remain. Submit the displayed revision so an outdated screen cannot overwrite newer work.
- **127–136** · Populate allowed operations, require a reason and request verified tags for physical jobs. Close the form and announce results in a status region.

```tsx
import { useRef, useState } from "react";
import { request } from "./Firms";

type Props = { code: string; csrf: string; matter?: string; packets?: { id: string; stage: string }[] };
type Job = { id: string; kind: string; instructions: string; inventory: string; expires: string;
  action: string; revision: number; recipient?: string; available?: boolean; digest: string };
type Entry = { job: string; action: string; actor: string; proof: string; recorded: string; revision: number };
type Vendor = { subject: string; kind: string; label: string; active: boolean };
type Reminder = { matter_id: string; id: string; returned_at: string | null };

function choices(j: Job, supervisor: boolean) {
  if (!supervisor) {
    if (j.kind === "ELECTRONIC") return ["ACK","BOUNCE"];
    if (j.kind === "PROCESS") return ["REPORT","FAIL"];
    return j.action === "PICKUP" ? ["HANDOFF","RETURN"] : ["PICKUP"];
  }
  const retry = j.available ? ["RETRY"] : [];
  switch (j.action) {
    case "ASSIGNED": case "RETRY": return ["REVOKE"];
    case "FAIL": case "BOUNCE": return [...retry,"REVOKE"];
    case "REPORT": return [...retry,"REVIEWED"];
    case "PICKUP": return ["RECOVER"];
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
      if (path.endsWith("/copy")) {
        const result = await fetch(root+path,{headers,signal:AbortSignal.timeout(30000)});
        if (!result.ok || !result.headers.get("content-type")?.includes("application/pdf"))
          throw new Error("Copy unavailable. Refresh your inbox.");
        const a = document.createElement("a");
        a.href = URL.createObjectURL(await result.blob());
        a.download = "simulation.pdf";
        a.click();
        setTimeout(() => URL.revokeObjectURL(a.href),30000);
        return;
      }
      if (body) {
        await request(root+path,"POST",body,csrf,headers);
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
        {!matter && <button onClick={() => void run(j.id+"/copy")}>Download assigned PDF</button>}
        {history.filter(h => h.job === j.id).map(h => <p key={h.revision}>
          {h.recorded} · {h.actor} · {h.action} · {h.proof}</p>)}
        {!!choices(j,!!matter).length && <form onSubmit={e => {
          e.preventDefault();
          void run(j.id+"/events",{...Object.fromEntries(new FormData(e.currentTarget)),revision:j.revision});
        }}>
          <label>Operation<select name="action">{choices(j,!!matter).map(a => <option key={a}>{a}</option>)}</select></label>
          <label>Proof reference or reason<input name="proof" required maxLength={300} /></label>
          {j.kind === "PHYSICAL" && <label>Verified item IDs<input name="inventory" /></label>}
          <button>Record action</button>
        </form>}
      </section>)}
    </fieldset>
    <p role="status">{message}</p>
  </details>;
}
```

## [services/filing-core/src/main/java/in/demo/filing/organisation/Filing.java](../services/filing-core/src/main/java/in/demo/filing/organisation/Filing.java)

- **21, 43–45** · Context now carries the resolved rule set and profile. The three records separate owner input, a dated manual event and computed checklist data.
- **47–54** · Choose a provisional title and release. Reject unknown profiles and start with the two common documents. Add the writ-specific affidavit.
- **55–61** · Read the unique current revision in this workspace. Append its ID to the release and require the additional document if selected.
- **62–66** · Label subsequent applications distinctly in both PDF and manifest. Return the resolved values as one record.
- **68–75** · Scope proposals to an assigned firm owner and the matter's profile. Generate a fresh server ID so the decision can reference an exact draft.
- **76–82** · Bind source and optional requirement. The partial unique index stops overlapping drafts. Audit and return the new ID.
- **84–92** · Restrict the route to publish or reject. Require an assigned advocate and an undecided matching proposal from a different actor.
- **93–98** · Block publication while any matching packet is queued. This avoids changing the exercise under pending receipt processing.
- **99–105** · Retire the old rule and supersede unsent packets in the same firm and profile. Leave historical submissions intact.
- **106–109** · Record the decision, using immediate retirement for rejection. Record the actor in the audit and return the action.
- **111–123** · Resolve an open assigned case, validate event type and date, create an ID, insert a bounded reference and log the operation. No packet stage changes.
- **128–130** · Take the profile and filing type from persisted case data so each later request re-evaluates current rules.
- **164–167** · Add the checklist, profile, manual timeline and rule history to the desk response. Date text preserves calendar dates across time zones.
- **269–272** · Share the original UTF-8 manifest plus PDF hash formula with the recipient handler. This prevents incompatible verification logic.
- **293, 313–314** · Pin the current release and matter version into the manifest. Require all selected checklist categories before assembly.
- **317–318, 325** · Pass the title to PDFBox, calculate the shared digest and persist the exact release alongside the PDF.
- **353, 420** · Recheck the resolved release at approval and queueing. Record actual database time on a return so the reminder queue can sort it.

```java
package in.demo.filing.organisation;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.Principal;
import java.util.*;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

@RestController
@RequestMapping("/v1/matters/{matter}/filing")
@Transactional
class Filing {
    record Start(UUID id, String name, String kind, int size, String digest) {}
    record Build(List<UUID> order, String resolution) {}
    record Decision(String action, String note, int page) {}
    record Context(UUID firm, UUID matter, String actor, long version, Team.Role role, Rules rules, String profile) {}
    static final String RELEASE = "TG-HC-WRIT-DEMO-2026-06-v1";
    private final Matters cases;
    private final JdbcTemplate db;
    private final Scope scope;
    private final Team team;
    private final Vault vault;
    private final String reviewer;
    private final boolean rehearsal;

    Filing(Matters cases, JdbcTemplate db, Scope scope, Team team, Vault vault,
           @Value("${docket.reviewer:}") String reviewer,
           @Value("${docket.zero-fee-rehearsal:false}") boolean rehearsal) {
        this.cases = cases;
        this.db = db;
        this.scope = scope;
        this.team = team;
        this.vault = vault;
        this.reviewer = reviewer;
        this.rehearsal = rehearsal;
    }

    record Proposal(String profile, String source, boolean extra) {}
    record Entry(String kind, java.time.LocalDate date, String reference) {}
    record Rules(String release, String title, List<String> checklist) {}

    private Rules rules(UUID firm, String profile, String type) {
        boolean district = profile.equals("district-civil-demo");
        if (!district && !profile.equals("telangana-writ-demo")) throw new IllegalStateException("Unknown profile");
        String title = district ? "District civil suit" : "Telangana High Court - Civil writ";
        String release = district ? "DISTRICT-DEMO-v1" : RELEASE;
        var checklist = new ArrayList<>(List.of("PETITION","ANNEXURE"));
        if (!district) checklist.add("AFFIDAVIT");
        var active = db.queryForList("""
            select id,extra from rule_revision where firm_id=? and profile=? and published is not null and retired is null
            """,firm,profile);
        if (!active.isEmpty()) {
            release += "-" + active.get(0).get("id");
            if ((boolean) active.get(0).get("extra")) checklist.add("VAKALATNAMA");
        }
        if ("SUBSEQUENT".equals(type)) {
            title += " follow-up";
            release += "-FOLLOWUP";
        }
        return new Rules(release,title,checklist);
    }

    @PostMapping("/rules")
    Map<String,UUID> propose(@RequestHeader("X-Firm") String code, @PathVariable UUID matter, Principal actor,
                             @RequestBody Proposal input) {
        var a = cases.access(code,actor);
        var detail = cases.detail(a,matter);
        if (team.role(a.firm(),a.user()) != Team.Role.OWNER || !detail.get("profile_id").equals(input.profile()))
            throw new NoSuchElementException("Assigned owner required");
        UUID id = UUID.randomUUID();
        if (db.update("""
            insert into rule_revision(firm_id,id,profile,author,source,extra) values (?,?,?,?,?,?) on conflict do nothing
            """,a.tenant(),id,input.profile(),a.user(),note(input.source()),input.extra())!=1)
            throw new IllegalStateException("Resolve pending proposal first");
        scope.log(a.tenant(),a.user(),"PROPOSE",id);
        return Map.of("id",id);
    }

    @PostMapping("/rules/{id}/{action:publish|reject}")
    Map<String,String> publish(@RequestHeader("X-Firm") String code, @PathVariable UUID matter, Principal actor,
                               @PathVariable UUID id, @PathVariable String action) {
        var a = cases.access(code,actor);
        var profile = cases.detail(a,matter).get("profile_id");
        if (team.role(a.firm(),a.user()) != Team.Role.ADVOCATE) throw new NoSuchElementException("Advocate required");
        one("select id from rule_revision where firm_id=? and id=? and profile=? and author<>? and published is null",
            a.tenant(),id,profile,a.user());
        boolean live = action.equals("publish");
        if (live) {
            if (Boolean.TRUE.equals(db.queryForObject("""
                select exists(select from packet p join matter m on p.matter_id=m.id and p.firm_id=m.firm_id
                where m.firm_id=? and m.profile_id=? and p.stage='QUEUED')
                """,Boolean.class,a.tenant(),profile))) throw new IllegalStateException("Resolve queued packets first");
            db.update("update rule_revision set retired=now() where firm_id=? and profile=? and published is not null and retired is null",
                a.tenant(),profile);
            db.update("""
                update packet p set stage='SUPERSEDED' from matter m where p.firm_id=m.firm_id and p.matter_id=m.id
                and m.firm_id=? and m.profile_id=? and p.stage in ('REVIEW','APPROVED')
                """,a.tenant(),profile);
        }
        db.update("update rule_revision set publisher=?,published=now(),retired=case when ? then null else now() end where firm_id=? and id=?",
            a.user(),live,a.tenant(),id);
        scope.log(a.tenant(),a.user(),action,id);
        return Map.of("action",action);
    }

    @PostMapping("/notes")
    Map<String,UUID> record(@RequestHeader("X-Firm") String code, @PathVariable UUID matter, Principal actor,
                            @RequestBody Entry input) {
        Context c = context(code,matter,actor);
        if (input.date()==null || !("ORDER".equals(input.kind()) || "HEARING".equals(input.kind())))
            throw new IllegalArgumentException("Select a date and event");
        UUID id = UUID.randomUUID();
        db.update("insert into matter_note(firm_id,matter_id,id,actor,kind,event_date,reference) values (?,?,?,?,?,?,?)",
            c.firm(),matter,id,c.actor(),input.kind(),input.date(),note(input.reference()));
        scope.log(c.firm(),c.actor(),input.kind(),id);
        return Map.of("id",id);
    }

    private Context context(String code, UUID matter, Principal actor) {
        var access = cases.access(code, actor);
        var detail = cases.detail(access, matter);
        if (!"OPEN".equals(detail.get("status"))) throw new IllegalStateException("Reopen the matter first");
        String profile = (String) detail.get("profile_id");
        return new Context(access.tenant(), matter, access.user(), (Long) detail.get("version"),
            team.role(access.firm(), access.user()),rules(access.tenant(),profile,(String)detail.get("filing_type")),profile);
    }

    private Map<String, Object> one(String sql, Object... args) {
        return db.queryForList(sql, args).stream().findFirst().orElseThrow();
    }

    private Map<String, Object> file(Context c, UUID id) {
        return one("select * from document_version where firm_id=? and matter_id=? and id=?", c.firm(), c.matter(), id);
    }

    private byte[] original(Map<String, Object> row) {
        if (!"READY".equals(row.get("state"))) throw new IllegalStateException("Not cleared for reading");
        return vault.read((String) row.get("storage_key"), (byte[]) row.get("data"), (String) row.get("digest"));
    }

    @GetMapping
    Map<String, Object> list(@RequestHeader("X-Firm") String code, @PathVariable UUID matter,
                             Principal actor, @RequestParam(defaultValue = "") String q) {
        Context c = context(code, matter, actor);
        if (q.length() > 100) throw new IllegalArgumentException("Shorten search");
        var docs = db.queryForList("""
            select id,filename,kind,revision,digest,total,state,pages,searchable,author,
            case when state='READY' then total else octet_length(data) end as received
            from document_version where firm_id=? and matter_id=? and
            (?='' or (state='READY' and (position(lower(?) in lower(filename))>0 or
            to_tsvector('simple',search_text) @@ plainto_tsquery('simple',?))))
            order by filename,revision desc
            """, c.firm(), matter, q, q, q);
        var packets = db.queryForList("""
            select id,previous,release,manifest,digest,stage,advocate,review_note,receipt,reviewer,
            defect,defect_page,resolution,registration,created from packet
            where firm_id=? and matter_id=? order by created desc
            """, c.firm(), matter);
        return Map.of("documents", docs, "packets", packets, "role", c.role(), "rehearsal", rehearsal, "release", c.rules().release(),
            "profile",c.profile(),"checklist",c.rules().checklist(),
            "notes",db.queryForList("select kind,event_date::text,reference,actor from matter_note where firm_id=? and matter_id=? order by event_date,recorded",c.firm(),matter),
            "rules",db.queryForList("select id,source,extra,published,retired from rule_revision where firm_id=? and profile=? order by published desc",c.firm(),c.profile()));
    }

    @PostMapping("/uploads")
    Map<String, Object> start(@RequestHeader("X-Firm") String code, @PathVariable UUID matter,
                              Principal actor, @RequestBody Start s) {
        Context c = context(code, matter, actor);
        if (s.id() == null || s.name() == null || !s.name().matches("[A-Za-z0-9_-]{1,41}\\.pdf")
                || s.size() < 1 || s.size() > 25000000 || s.digest() == null || !s.digest().matches("[0-9a-f]{64}")
                || s.kind() == null || !Set.of("PETITION","AFFIDAVIT","VAKALATNAMA","ANNEXURE").contains(s.kind()))
            throw new IllegalArgumentException("Check PDF name, category, SHA-256 and 25 MB quota");
        var previous = db.queryForList("""
            select filename,kind,total,digest,author from document_version where firm_id=? and matter_id=? and id=?
            """, c.firm(), matter, s.id());
        if (!previous.isEmpty()) {
            if (!previous.get(0).equals(Map.of("filename",s.name(),"kind",s.kind(),"total",s.size(),
                    "digest",s.digest(),"author",c.actor()))) throw new IllegalStateException("Upload ID already used");
        } else {
            db.update("""
                insert into document_version(firm_id,matter_id,id,filename,kind,revision,author,digest,total,state)
                select ?,?,?,?,?,coalesce(max(revision),0)+1,?,?,?,'UPLOADING' from document_version
                where firm_id=? and matter_id=? and filename=?
                """, c.firm(), matter, s.id(), s.name(), s.kind(), c.actor(), s.digest(), s.size(), c.firm(), matter, s.name());
            scope.log(c.firm(), c.actor(), "START_UPLOAD", s.id());
        }
        return progress(c, s.id());
    }

    private Map<String, Object> progress(Context c, UUID id) {
        return one("""
            select id,state,case when state='READY' then total else octet_length(data) end as received
            from document_version where firm_id=? and matter_id=? and id=?
            """, c.firm(), c.matter(), id);
    }

    @PutMapping(value="/uploads/{id}", consumes="application/octet-stream")
    Map<String, Object> append(@RequestHeader("X-Firm") String code, @PathVariable UUID matter,
                               @PathVariable UUID id, Principal actor, @RequestParam int offset,
                               jakarta.servlet.http.HttpServletRequest request) throws IOException {
        Context c = context(code, matter, actor);
        byte[] chunk = request.getInputStream().readNBytes(1048577);
        if (chunk.length == 0 || chunk.length > 1048576) throw new IllegalArgumentException("Use 1–1048576 bytes");
        if (db.update("""
            update document_version set data=data || ? where firm_id=? and matter_id=? and id=? and author=?
            and state='UPLOADING' and octet_length(data)=? and total-octet_length(data)>=?
            """, chunk, c.firm(), matter, id, c.actor(), offset, chunk.length) != 1)
            throw new IllegalStateException("Refresh upload offset");
        return progress(c, id);
    }

    @PostMapping("/uploads/{id}/finish")
    Map<String, Object> finish(@RequestHeader("X-Firm") String code, @PathVariable UUID matter,
                               @PathVariable UUID id, Principal actor) {
        Context c = context(code, matter, actor);
        var row = file(c, id);
        if (!c.actor().equals(row.get("author"))) throw new NoSuchElementException();
        if (Set.of("READY","REJECTED").contains(row.get("state"))) return progress(c, id);
        byte[] bytes = (byte[]) row.get("data");
        if (bytes.length != (int) row.get("total")) throw new IllegalStateException("Upload incomplete");
        String state = Vault.digest(bytes).equals(row.get("digest")) ? vault.scan(bytes) : "REJECTED";
        if ("CLEAN".equals(state)) {
            Papers.Check check = null;
            try { check = Papers.inspect(bytes); }
            catch (IOException | IllegalArgumentException ex) { state = "REJECTED"; }
            if (check != null) {
                String key = vault.store(c.firm() + "/" + matter + "/" + id + "/" + row.get("digest"), bytes);
                db.update("""
                    update document_version set storage_key=?,data=?,pages=?,searchable=?,search_text=?,state='READY'
                    where firm_id=? and matter_id=? and id=?
                    """, key, key == null ? bytes : new byte[0], check.pages(), check.searchable(), check.text(),
                    c.firm(), matter, id);
                db.update("""
                    update packet set stage='SUPERSEDED' where firm_id=? and matter_id=? and stage in ('REVIEW','APPROVED')
                    """, c.firm(), matter);
                state = "READY";
            }
        }
        if (!"READY".equals(state))
            db.update("update document_version set state=? where firm_id=? and matter_id=? and id=?",
                state, c.firm(), matter, id);
        scope.log(c.firm(), c.actor(), state, id);
        return progress(c, id);
    }

    private ResponseEntity<byte[]> download(byte[] bytes, String name) {
        return ResponseEntity.ok().contentType(MediaType.APPLICATION_PDF).cacheControl(CacheControl.noStore())
            .header("Content-Disposition", "attachment; filename=" + name).body(bytes);
    }

    @GetMapping("/documents/{id}")
    ResponseEntity<byte[]> document(@RequestHeader("X-Firm") String code, @PathVariable UUID matter,
                                     @PathVariable UUID id, Principal actor) {
        var row = file(context(code, matter, actor), id);
        return download(original(row), (String) row.get("filename"));
    }

    private String note(String value) {
        if (value == null || value.isBlank() || value.length() > 1000)
            throw new IllegalArgumentException("Record a reason of 1–1000 characters");
        return value.strip();
    }

    static String packetDigest(String manifest, byte[] pdf) {
        return Vault.digest((manifest + Vault.digest(pdf)).getBytes(StandardCharsets.UTF_8));
    }

    @PostMapping("/packets")
    ResponseEntity<Map<String, Object>> build(@RequestHeader("X-Firm") String code, @PathVariable UUID matter,
                                              Principal actor, @RequestBody Build input) {
        Context c = context(code, matter, actor);
        if (input.order() == null || input.order().isEmpty() || input.order().size() > 30)
            throw new IllegalArgumentException("Choose 1–30 versions in index order");
        var prior = db.queryForList("""
            select id,stage,manifest from packet where firm_id=? and matter_id=?
            and stage in ('QUEUED','RECEIVED','RETURNED','REGISTERED') order by created desc limit 1
            """, c.firm(), matter);
        UUID previous = null;
        String resolution = null;
        if (!prior.isEmpty()) {
            if (!"RETURNED".equals(prior.get(0).get("stage"))) throw new IllegalStateException("Attempt already sent");
            previous = (UUID) prior.get(0).get("id");
            resolution = note(input.resolution());
        }
        var parts = new ArrayList<Papers.Part>();
        var names = new HashSet<String>();
        var kinds = new HashSet<String>();
        var manifest = new StringBuilder(c.rules().release() + "|" + matter + "|" + c.version() + "\n");
        long size = 0;
        int page = 2;
        for (UUID id : input.order()) {
            var row = file(c, id);
            String name = (String) row.get("filename");
            String kind = (String) row.get("kind");
            if (!names.add(name)) throw new IllegalArgumentException("Choose one revision per filename");
            if (!Boolean.TRUE.equals(row.get("searchable")))
                throw new IllegalStateException(name + " needs scan, text, signature or interactive-content review");
            size += (int) row.get("total");
            if (size > 100000000) throw new IllegalStateException("Over 100 MB of input");
            String label = kind + " " + name + " v" + row.get("revision");
            int last = page + (int) row.get("pages") - 1;
            manifest.append(label).append(" pp. ").append(page).append("-").append(last)
                .append(" ").append(id).append(" ").append(row.get("digest")).append("\n");
            page = last + 1;
            kinds.add(kind);
            parts.add(new Papers.Part(label, original(row)));
        }
        if (!kinds.containsAll(c.rules().checklist()))
            throw new IllegalStateException("Demo checklist requires " + c.rules().checklist());
        if (previous != null && manifest.toString().equals(prior.get(0).get("manifest")))
            throw new IllegalStateException("Choose a corrected revision or change the index");
        byte[] pdf = Papers.assemble(parts,c.rules().title());
        String digest = packetDigest(manifest.toString(),pdf);
        UUID id = UUID.randomUUID();
        db.update("update packet set stage='SUPERSEDED' where firm_id=? and matter_id=? and stage in ('REVIEW','APPROVED')",
            c.firm(), matter);
        db.update("""
            insert into packet(firm_id,matter_id,id,previous,release,manifest,digest,pdf,stage,resolution)
            values (?,?,?,?,?,?,?,?,'REVIEW',?)
            """, c.firm(), matter, id, previous, c.rules().release(), manifest.toString(), digest, pdf, resolution);
        scope.log(c.firm(), c.actor(), "ASSEMBLE", id);
        return ResponseEntity.status(201).eTag(digest).body(Map.of("id",id,"digest",digest,"manifest",manifest.toString()));
    }

    private void advocate(Context c) {
        if (c.role() != Team.Role.ADVOCATE) throw new ResponseStatusException(HttpStatus.FORBIDDEN);
    }

    @GetMapping("/packets/{id}")
    ResponseEntity<byte[]> export(@RequestHeader("X-Firm") String code, @PathVariable UUID matter,
                                   @PathVariable UUID id, Principal actor) {
        Context c = context(code, matter, actor);
        advocate(c);
        var row = one("select pdf from packet where firm_id=? and matter_id=? and id=?", c.firm(), matter, id);
        return download((byte[]) row.get("pdf"), "SIMULATION-" + id + ".pdf");
    }

    @PostMapping("/packets/{id}/{action:approve|rehearse}")
    Map<String, Object> approve(@RequestHeader("X-Firm") String code, @PathVariable UUID matter, @PathVariable UUID id,
                                @PathVariable String action, Principal actor, @RequestHeader("If-Match") String tag,
                                @RequestBody(required=false) Decision decision) {
        Context c = context(code, matter, actor);
        advocate(c);
        var p = one("select stage,digest,manifest,advocate from packet where firm_id=? and matter_id=? and id=?",
            c.firm(), matter, id);
        String stage = (String) p.get("stage");
        if (!tag.equals("\"" + p.get("digest") + "\"") || "SUPERSEDED".equals(stage)
                || !p.get("manifest").toString().startsWith(c.rules().release() + "|" + matter + "|" + c.version() + "\n"))
            throw new ResponseStatusException(HttpStatus.PRECONDITION_FAILED);
        if (action.equals("approve")) {
            if (!"REVIEW".equals(stage)) throw new IllegalStateException("Not in review");
            db.update("update packet set stage='APPROVED',advocate=?,review_note=? where id=? and matter_id=? and firm_id=?",
                c.actor(), note(decision == null ? null : decision.note()), id, matter, c.firm());
            stage = "APPROVED";
        } else {
            if (!rehearsal || reviewer.isBlank() || !c.actor().equals(p.get("advocate")))
                throw new IllegalStateException("Only the approving advocate can use an enabled zero-fee rehearsal");
            if (Set.of("QUEUED","RECEIVED","RETURNED","REGISTERED").contains(stage))
                return Map.of("stage",stage,"id",id);
            if (!"APPROVED".equals(stage)) throw new IllegalStateException("Approval required");
            db.update("insert into filing_outbox(firm_id,matter_id,packet_id) values (?,?,?)", c.firm(), matter, id);
            db.update("update packet set stage='QUEUED' where firm_id=? and matter_id=? and id=?", c.firm(), matter, id);
            stage = "QUEUED";
        }
        scope.log(c.firm(), c.actor(), stage, id);
        return Map.of("stage",stage,"id",id);
    }

    private UUID registryFirm(String code, Principal actor) {
        if (!rehearsal || reviewer.isBlank() || !reviewer.equals(actor.getName()))
            throw new ResponseStatusException(HttpStatus.FORBIDDEN);
        var firm = one("select id,owner,archived from firm where code=? for update", code);
        UUID tenant = scope.bind(code);
        if ((boolean) firm.get("archived") || reviewer.equals(firm.get("owner")) ||
            db.queryForObject("select exists(select 1 from membership where firm_id=? and subject=?)",
                Boolean.class, tenant, reviewer)) throw new ResponseStatusException(HttpStatus.FORBIDDEN);
        return tenant;
    }

    @GetMapping("/packets/{id}/registry")
    ResponseEntity<byte[]> inspect(@RequestHeader("X-Firm") String code, @PathVariable UUID matter,
                                   @PathVariable UUID id, Principal actor) {
        UUID tenant = registryFirm(code, actor);
        var row = one("select pdf from packet where firm_id=? and matter_id=? and id=? and stage='RECEIVED'",
            tenant, matter, id);
        return download((byte[]) row.get("pdf"), "SIM-REVIEW-" + id + ".pdf");
    }

    @PostMapping("/packets/{id}/registry")
    Map<String, Object> registry(@RequestHeader("X-Firm") String code, @PathVariable UUID matter,
                                @PathVariable UUID id, Principal actor, @RequestBody Decision input) {
        UUID tenant = registryFirm(code, actor);
        var p = one("""
            select stage,receipt,registration,defect,defect_page,manifest from packet
            where firm_id=? and matter_id=? and id=?
            """, tenant, matter, id);
        String action = input.action();
        if ("RECEIVE".equals(action)) {
            if (p.get("receipt") != null) return p;
            if (!"QUEUED".equals(p.get("stage")) || db.update("""
                update filing_outbox set consumed=true where firm_id=? and matter_id=? and packet_id=? and not consumed
                """, tenant, matter, id) != 1) throw new IllegalStateException("No pending attempt");
            db.update("update packet set stage='RECEIVED',receipt=? where firm_id=? and matter_id=? and id=?",
                "SIM-R-" + id, tenant, matter, id);
        } else {
            boolean returned = "RETURN".equals(action);
            if (!returned && !"REGISTER".equals(action)) throw new IllegalArgumentException("Unknown decision");
            if (!returned && "REGISTERED".equals(p.get("stage"))) return p;
            if (!"RECEIVED".equals(p.get("stage"))) throw new IllegalStateException("Receipt required");
            if (returned) {
                String last = p.get("manifest").toString().stripTrailing();
                int pages = Integer.parseInt(last.substring(last.lastIndexOf(" pp. ") + 5).split(" ")[0].split("-")[1]);
                if (input.page() < 1 || input.page() > pages) throw new IllegalArgumentException("Invalid defect page");
                db.update("""
                    update packet set stage='RETURNED',returned_at=clock_timestamp(),reviewer=?,defect=?,defect_page=?
                    where firm_id=? and matter_id=? and id=?
                    """, reviewer, note(input.note()), input.page(), tenant, matter, id);
            } else {
                db.update("""
                    update packet set stage='REGISTERED',reviewer=?,registration=?
                    where firm_id=? and matter_id=? and id=?
                    """, reviewer, "SIM-REG-" + id, tenant, matter, id);
            }
        }
        scope.log(tenant, reviewer, "SIM_" + action, id);
        return one("select stage,receipt,registration,defect,defect_page,manifest from packet where firm_id=? and matter_id=? and id=?",
            tenant, matter, id);
    }
}
```

## [services/filing-core/src/main/java/in/demo/filing/organisation/Matters.java](../services/filing-core/src/main/java/in/demo/filing/organisation/Matters.java)

- **92–97** · A supplied parent must match a registered packet, current assignment, same client, profile and tenant. A failed lookup rejects intake before inserting the child.
- **149–153** · When closing, check the latest event for every job. Only acknowledged, reviewed, revoked or reconciled work permits closure. Reopening skips the check.

```java
package in.demo.filing.organisation;

import com.fasterxml.jackson.databind.JsonNode;
import java.security.Principal;
import java.util.*;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/v1")
@Transactional
class Matters {
    record Client(String name, long version) {}
    record Intake(UUID clientId, String title, String profileId, String filingType,
                  String parentRef, JsonNode parties) {}
    record Change(String status, long version) {}
    record Access(Firm firm, UUID tenant, String user) {}
    record Assignment(String user, boolean lead) {}

    private final JdbcTemplate db;
    private final FirmService firms;
    private final Team team;
    private final Scope scope;

    Matters(JdbcTemplate db, FirmService firms, Team team, Scope scope) {
        this.db = db;
        this.firms = firms;
        this.team = team;
        this.scope = scope;
    }

    private void eligible(Firm firm, String user) {
        Team.Role role = team.role(firm, user);
        if (firm.archived() || role == null || role == Team.Role.ADMIN)
            throw new NoSuchElementException("Workspace unavailable");
    }

    Access access(String code, Principal actor) {
        Firm firm = firms.get(code);
        eligible(firm, actor.getName());
        return new Access(firm, scope.bind(code), actor.getName());
    }

    private String text(String value, int max) {
        if (value == null || value.isBlank() || value.strip().length() > max)
            throw new IllegalArgumentException("Missing or oversized field");
        return value.strip();
    }

    @GetMapping("/clients")
    List<Map<String, Object>> clients(@RequestHeader("X-Firm") String code, Principal actor) {
        Access a = access(code, actor);
        return db.queryForList("select id,name,version from client where firm_id=? order by name,id", a.tenant());
    }

    @PostMapping("/clients")
    @ResponseStatus(HttpStatus.CREATED)
    Map<String, Object> client(@RequestHeader("X-Firm") String code, Principal actor, @RequestBody Client input) {
        Access a = access(code, actor);
        UUID id = UUID.randomUUID();
        db.update("insert into client(firm_id,id,name) values (?,?,?)", a.tenant(), id, text(input.name(), 120));
        scope.log(a.tenant(), a.user(), "CLIENT_CREATE", id);
        return Map.of("id", id);
    }

    @PutMapping("/clients/{id}")
    Map<String, Object> rename(@RequestHeader("X-Firm") String code, Principal actor,
                               @PathVariable UUID id, @RequestBody Client input) {
        Access a = access(code, actor);
        if (db.update("update client set name=?,version=version+1 where firm_id=? and id=? and version=?",
                text(input.name(), 120), a.tenant(), id, input.version()) != 1)
            throw new IllegalStateException("Refresh client list");
        scope.log(a.tenant(), a.user(), "CLIENT_EDIT", id);
        return Map.of("id", id, "version", input.version() + 1);
    }

    @PostMapping("/matters")
    @ResponseStatus(HttpStatus.CREATED)
    Map<String, UUID> create(@RequestHeader("X-Firm") String code, Principal actor, @RequestBody Intake input) {
        Access a = access(code, actor);
        if (!("NEW".equals(input.filingType()) || "SUBSEQUENT".equals(input.filingType()))
                || input.parties() == null || !input.parties().isArray() || input.parties().isEmpty()
                || input.parties().size() > 100 || input.parties().toString().length() > 32000)
            throw new IllegalArgumentException("Provide filing type and 1–100 parties");
        for (JsonNode party : input.parties()) {
            if (!party.path("name").isTextual()) throw new IllegalArgumentException("Party name required");
            text(party.path("name").asText(), 120);
        }
        String parent = "NEW".equals(input.filingType()) ? null : text(input.parentRef(), 100);
        if (parent != null && !Boolean.TRUE.equals(db.queryForObject("""
            select exists(select from packet p join assignment g using(firm_id,matter_id)
            join matter m on m.firm_id=p.firm_id and m.id=p.matter_id where p.firm_id=? and g.subject=?
            and m.client_id=? and m.profile_id=? and p.stage='REGISTERED' and p.registration=?)
            """,Boolean.class,a.tenant(),a.user(),input.clientId(),input.profileId(),parent)))
            throw new IllegalArgumentException("Use an assigned registered parent for this client and profile");
        UUID id = UUID.randomUUID();
        if (db.update("""
            insert into matter(firm_id,id,client_id,client_name,title,profile_id,filing_type,parent_ref,parties,author,lead)
            select firm_id,?,id,name,?,?,?,?,?::jsonb,?,? from client where firm_id=? and id=?
            """, id, text(input.title(), 160), text(input.profileId(), 80), input.filingType(), parent,
            input.parties().toString(), a.user(), a.user(), a.tenant(), input.clientId()) != 1)
            throw new NoSuchElementException("Client unavailable");
        grant(a, id, a.user());
        scope.log(a.tenant(), a.user(), "MATTER_CREATE", id);
        return Map.of("id", id);
    }

    private void grant(Access a, UUID id, String user) {
        db.update("insert into assignment(firm_id,matter_id,subject) values (?,?,?) on conflict do nothing",
            a.tenant(), id, user);
    }

    @GetMapping("/matters")
    Map<String, Object> list(@RequestHeader("X-Firm") String code, Principal actor,
                             @RequestParam(required = false) UUID cursor) {
        Access a = access(code, actor);
        var rows = db.queryForList("""
            select m.id,title,status,version,lead,client_name from matter m join assignment g
            on g.firm_id=m.firm_id and g.matter_id=m.id
            where m.firm_id=? and g.subject=? and (?::uuid is null or m.id>?) order by m.id limit 51
            """, a.tenant(), a.user(), cursor, cursor);
        if (rows.size() <= 50) return Map.of("items", rows);
        return Map.of("items", rows.subList(0, 50), "nextCursor", rows.get(49).get("id"));
    }

    Map<String, Object> detail(Access a, UUID id) {
        return db.queryForList("""
            select m.id,title,status,version,lead,author,client_name,client_id,profile_id,filing_type,
            parent_ref,parties::text as parties from matter m join assignment g
            on g.firm_id=m.firm_id and g.matter_id=m.id where m.firm_id=? and m.id=? and g.subject=?
            """, a.tenant(), id, a.user()).stream().findFirst().orElseThrow();
    }

    @GetMapping("/matters/{id}")
    Map<String, Object> get(@RequestHeader("X-Firm") String code, Principal actor, @PathVariable UUID id) {
        return detail(access(code, actor), id);
    }

    @PutMapping("/matters/{id}")
    Map<String, Object> change(@RequestHeader("X-Firm") String code, Principal actor,
                              @PathVariable UUID id, @RequestBody Change input) {
        Access a = access(code, actor);
        var old = detail(a, id);
        if (!a.user().equals(old.get("lead"))) throw new NoSuchElementException("Lead required");
        if (!("OPEN".equals(input.status()) || "CLOSED".equals(input.status())))
            throw new IllegalArgumentException("Unknown status");
        if ("CLOSED".equals(input.status()) && Boolean.TRUE.equals(db.queryForObject("""
            select exists(select from dispatch d where d.firm_id=? and d.matter_id=? and
                (select action from dispatch_event where firm_id=d.firm_id and job=d.id order by revision desc limit 1)
                not in ('REVOKE','ACK','REVIEWED','CLOSE'))
            """,Boolean.class,a.tenant(),id))) throw new IllegalStateException("Resolve outstanding dispatches first");
        if (db.update("update matter set status=?,version=version+1 where firm_id=? and id=? and version=? and status<>?",
                input.status(), a.tenant(), id, input.version(), input.status()) != 1)
            throw new IllegalStateException("Unchanged or stale matter");
        scope.log(a.tenant(), a.user(), input.status(), id);
        return detail(a, id);
    }

    @GetMapping("/matters/unassigned")
    List<Map<String, Object>> queue(@RequestHeader("X-Firm") String code, Principal actor) {
        Access a = access(code, actor);
        if (!a.user().equals(a.firm().owner())) throw new NoSuchElementException("Queue unavailable");
        return db.queryForList("select id,version from matter where firm_id=? and lead is null", a.tenant());
    }

    @PostMapping("/matters/{id}/assignments")
    Map<String, UUID> assign(@RequestHeader("X-Firm") String code, Principal actor,
                             @PathVariable UUID id, @RequestBody Assignment input) {
        Access a = access(code, actor);
        String user = text(input.user(), 100);
        boolean allowed = db.queryForObject("""
            select exists(select 1 from matter where firm_id=? and id=? and
            (lead=? or (lead is null and ? and ?)))
            """, Boolean.class, a.tenant(), id, a.user(), a.user().equals(a.firm().owner()), input.lead());
        if (!allowed) throw new NoSuchElementException("Assignment unavailable");
        eligible(a.firm(), user);
        grant(a, id, user);
        if (input.lead()) db.update("update matter set lead=?,version=version+1 where firm_id=? and id=?",
            user, a.tenant(), id);
        scope.log(a.tenant(), a.user(), input.lead() ? "TRANSFER" : "ASSIGN", id);
        return Map.of("id", id);
    }
}
```

## [services/filing-core/src/main/java/in/demo/filing/organisation/Papers.java](../services/filing-core/src/main/java/in/demo/filing/organisation/Papers.java)

- **38, 49** · Pass the resolved exercise title into assembly and place it after the simulation label. This prevents a district packet displaying the High Court title.

```java
package in.demo.filing.organisation;

import java.io.*;
import java.util.*;
import org.apache.pdfbox.Loader;
import org.apache.pdfbox.multipdf.PDFMergerUtility;
import org.apache.pdfbox.pdmodel.*;
import org.apache.pdfbox.pdmodel.common.PDRectangle;
import org.apache.pdfbox.pdmodel.font.*;
import org.apache.pdfbox.pdmodel.interactive.documentnavigation.outline.*;
import org.apache.pdfbox.text.PDFTextStripper;

final class Papers {
    record Check(int pages, boolean searchable, String text) {}
    record Part(String label, byte[] bytes) {}

    static Check inspect(byte[] bytes) throws IOException {
        try (var pdf = Loader.loadPDF(bytes)) {
            int count = pdf.getNumberOfPages();
            if (pdf.isEncrypted() || count < 1 || count > 500)
                throw new IOException("Page limit or encryption");
            var catalog = pdf.getDocumentCatalog();
            boolean ready = catalog.getAcroForm() == null && catalog.getOpenAction() == null
                && pdf.getSignatureDictionaries().isEmpty() && catalog.getNames() == null;
            var text = new StringBuilder();
            var stripper = new PDFTextStripper();
            for (int i = 1; i <= count; i++) {
                stripper.setStartPage(i);
                stripper.setEndPage(i);
                String page = stripper.getText(pdf);
                ready &= !page.isBlank() && pdf.getPage(i - 1).getAnnotations().isEmpty();
                if (text.length() < 200000) text.append(page.replace('\0', ' ')).append(' ');
            }
            return new Check(count, ready, text.substring(0, Math.min(text.length(), 200000)));
        }
    }

    static byte[] assemble(List<Part> parts, String title) {
        try (var result = new PDDocument(); var output = new ByteArrayOutputStream()) {
            var index = new PDPage(PDRectangle.A4);
            result.addPage(index);
            var merger = new PDFMergerUtility();
            var outline = new PDDocumentOutline();
            var font = new PDType1Font(Standard14Fonts.FontName.HELVETICA);
            try (var pen = new PDPageContentStream(result, index)) {
                pen.beginText();
                pen.setFont(font, 14);
                pen.newLineAtOffset(40, 790);
                pen.showText("SIMULATION ONLY - " + title);
                pen.setFont(font, 10);
                pen.newLineAtOffset(0, -28);
                pen.showText("Master index / Preparation copy / No court submission or signature");
                for (Part part : parts) {
                    int first = result.getNumberOfPages() + 1;
                    try (var source = Loader.loadPDF(part.bytes())) {
                        source.getDocumentCatalog().setDocumentOutline(null);
                        merger.appendDocument(result, source);
                    }
                    var bookmark = new PDOutlineItem();
                    bookmark.setTitle(part.label());
                    bookmark.setDestination(result.getPage(first - 1));
                    outline.addLast(bookmark);
                    pen.newLineAtOffset(0, -21);
                    pen.showText(part.label() + "    pp. " + first + "-" + result.getNumberOfPages());
                }
                pen.endText();
            }
            result.getDocumentCatalog().setDocumentOutline(outline);
            result.save(output);
            if (output.size() > 20000000) throw new IllegalStateException("Over 20 MB. Hold for split review.");
            return output.toByteArray();
        } catch (IOException ex) {
            throw new IllegalStateException("PDF assembly failed");
        }
    }
}
```

## [services/filing-core/src/main/java/in/demo/filing/organisation/FirmErrors.java](../services/filing-core/src/main/java/in/demo/filing/organisation/FirmErrors.java)

- **9** · Include Dispatch in the existing controller advice so validation, inaccessible records and conflicting state use consistent HTTP responses.

```java
package in.demo.filing.organisation;

import java.util.NoSuchElementException;
import org.springframework.http.ProblemDetail;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

@RestControllerAdvice(assignableTypes = {FirmController.class, Matters.class, Filing.class, Dispatch.class})
public class FirmErrors {
    @ExceptionHandler(IllegalArgumentException.class)
    ProblemDetail invalid(IllegalArgumentException error) {
        return ProblemDetail.forStatusAndDetail(HttpStatus.BAD_REQUEST, error.getMessage());
    }

    @ExceptionHandler(NoSuchElementException.class)
    ProblemDetail missing(NoSuchElementException error) {
        return ProblemDetail.forStatusAndDetail(HttpStatus.NOT_FOUND, error.getMessage());
    }

    @ExceptionHandler(IllegalStateException.class)
    ProblemDetail conflict(IllegalStateException error) {
        return ProblemDetail.forStatusAndDetail(HttpStatus.CONFLICT, error.getMessage());
    }
}
```

## [apps/web/src/Cases.tsx](../apps/web/src/Cases.tsx)

- **52–53** · Read the chosen profile and derive the filing type from a nonblank parent. Send the parent value so the backend can verify it.
- **59–63** · Offer the two demo profiles and an optional registration field. The first choice preserves the prior writ default.

```tsx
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
```

## [apps/web/src/Workspace.tsx](../apps/web/src/Workspace.tsx)

- **1, 73** · Import and mount the inbox outside the case list for recipients without memberships. Key it by firm so switching workspaces clears prior local state.

```tsx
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
        <label>Role <select name="role"><option>CLERK</option><option>ADVOCATE</option><option>ADMIN</option></select></label>
        <button disabled={!code}>Invite</button>
      </form>
      {team.map(g => <article key={g.id}>
        <p>{g.user} · {g.role}</p>
        <p>{g.expires ? `Invitation ID ${g.id} · expires ${g.expires}` : "Active"}</p>
        <button onClick={() => void run("remove", undefined, g.id)}>Revoke</button>
      </article>)}
    </fieldset>
    <p role="status">{message === "Checking session…" ? "" : message}</p>
    {code && <Dispatch key={"inbox"+code} code={code} csrf={me.csrf} />}
    {code && <Cases key={code} code={code} {...me} />}
  </section>;
}
```

## [apps/web/src/Filing.tsx](../apps/web/src/Filing.tsx)

- **1, 8–11** · Import dispatch and type the new profile, timeline and revision projections to catch mismatches during compilation.
- **78, 101–103** · Label both profiles provisional and warn about the scope of a rule decision.
- **104–111** · Only the owner sees the proposal form. Capture the source and checkbox, submit with the current profile, then refresh through the existing run helper.
- **112–119** · Display rule history and provide explicit decisions only for pending changes and advocates. Use the revision ID in the URL.
- **120–130** · Collect kind, date and reference. Submit the manual entry and display its actor with the returned timeline. Document rendering remains independent.
- **149, 158** · Show the effective checklist. Mount dispatch for an advocate with the matter ID and desk packet list.
- **163–166** · Follow the predecessor UUID to show the original index next to the replacement, preserving page ranges without claiming an automated content comparison.

```tsx
import { Dispatch } from "./Dispatch";
import { useState } from "react";

type DocumentRow = { id: string; filename: string; kind: string; state: string; revision: number;
  pages: number; searchable: boolean; digest: string; author: string; received: number; total: number };
type Packet = { id: string; stage: string; digest: string; manifest: string; previous?: string;
  defect?: string; defect_page?: number; resolution?: string; receipt?: string; registration?: string };
type Desk = { profile: string; checklist: string[];
  notes: {kind: string; event_date: string; actor: string; reference: string}[];
  rules: {id: string; source: string; extra: boolean; published?: string; retired?: string}[];
  documents: DocumentRow[]; packets: Packet[]; role: string; rehearsal: boolean; release: string };
type Props = { actor: string; code: string; csrf: string; matter: string };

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
            void run(() => api("/rules",{profile:desk.profile,source:data.get("source"),extra:data.has("extra")}));
          }}>
            <label>Provisional rule source<input required name="source" maxLength={300} /></label>
            <label><input type="checkbox" name="extra" /> Require Vakalatnama in this exercise</label>
            <button>Propose change</button>
          </form>}
          {desk.rules.map(r => <p key={r.id}>{r.source} · {r.extra ? "Extra document" : "Base checklist"} ·
            {r.retired ? "Archived" : r.published ?? "Pending"}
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
        {desk.documents.map(d => <div key={d.id}>
          <p>{d.filename} v{d.revision} · {d.kind} · {d.state} · {d.received}/{d.total} bytes</p>
          {d.state === "READY" && <>
            <button onClick={() => void run(() => api("/documents/" + d.id, undefined, undefined, d.filename))}>
              Original · {d.pages} pages</button>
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
          <textarea value={notes} onChange={e => setNotes(e.target.value)} maxLength={1000} />
        </label>
        <button disabled={!order.length} onClick={() => void run(async () => {
          await api("/packets", { order: order.map(x => x.id), resolution: notes });
          setNotes("");
        })}>Assemble review PDF</button>
        {desk.role === "ADVOCATE" && <Dispatch code={code} csrf={csrf} matter={matter} packets={desk.packets} />}
        {desk.packets.map(p => <article key={p.id}>
          <h4>{p.stage} · Simulation</h4>
          <p>Packet {p.id} · Matter {matter}</p>
          <pre>{p.manifest}</pre>
          {p.previous && <details><summary>Replaces {p.previous} · {p.resolution}</summary>
            <p>Prior index and page ranges</p>
            <pre>{desk.packets.find(x => x.id === p.previous)?.manifest}</pre>
          </details>}
          {p.defect && <p>Page {p.defect_page} · {p.defect}</p>}
          <p>{p.receipt} {p.registration}</p>
          {desk.role === "ADVOCATE" && <>
            <button onClick={() => void run(() => api("/packets/" + p.id, undefined, undefined,
              "SIMULATION-" + p.id + ".pdf"))}>Download review PDF</button>
            {p.stage === "REVIEW" && <button disabled={!notes.trim()} onClick={() => void run(() =>
              api("/packets/" + p.id + "/approve", { note: notes }, p.digest))}>Approve reviewed revision</button>}
            {p.stage === "APPROVED" && desk.rehearsal && <button onClick={() => void run(() =>
              api("/packets/" + p.id + "/rehearse", {}, p.digest))}>Queue zero-fee simulation</button>}
          </>}
        </article>)}
      </>}
    </fieldset>
    <p role="status">{message}</p>
  </details>;
}
```

## [services/filing-core/src/test/java/in/demo/filing/organisation/FilingTest.java](../services/filing-core/src/test/java/in/demo/filing/organisation/FilingTest.java)

- **60, 67** · Keep the actual fixture client ID for related intake tests.
- **156–158, 163** · Check that one return yields one redacted reminder, then confirm a corrected successor clears it.
- **173–179** · Reject an unknown parent. Use the simulator registration to create an independent follow-up and verify its release label.
- **218–229** · Define shared routes and test state. Upload three generated documents, build an actual PDF and approve using the exact returned ETag.
- **230–240** · Create one key per assignment. Provide inventory only for physical work. Deny a non-advocate and replay the same request twice to test idempotency.
- **241–245** · Submit a revision, action, proof and tags through MockMvc. Keep the expected status explicit at each call.
- **246–259** · Check unrelated users and an unknown firm cannot download. Compare the recipient's bytes with the advocate's and ensure the inbox omits internal packet keys.
- **260–272** · Record two receipts and one bounce. Check completed links disappear. Locate the failed recipient, retry, reject a stale revision, revoke and verify denial.
- **273–284** · Deny worker self-enrolment. Add a runner, block case closure and partial pickup, allow reordered complete tags and reject premature closure.
- **285–295** · Require complete reconciliation. Disable a runner during a second job and deny reads and handoffs before independent recovery and closure.
- **296–312** · Register a process agent. Keep two failures and retries before the report. Reject missing proof and self-review. Assert the exact ordered history.
- **313–324** · Propose a change, reject duplicate and self-publication, publish separately and verify the old approval is superseded and the checklist changes.
- **325–332** · Restrict timeline writes to assigned actors and assemble a district packet using only the two provisional documents.
- **333–344** · Insert an already-expired assignment and first event using transaction-local tenant scope. This tests time boundaries without waiting 48 hours.
- **345–350** · Deny expired downloads, inbox visibility and acknowledgement. Try an active ID against a second existing firm.
- **351–357** · Synchronize competing callers on a barrier. Build each authenticated CSRF-protected request separately so both send revision zero.
- **358–364** · Use two managed threads and require exactly one success and one conflict, independent of scheduling. Close the executor at block exit.

```java
package in.demo.filing.organisation;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.transaction.support.TransactionTemplate;
import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest(properties={"docket.reviewer=registry","docket.zero-fee-rehearsal=true"})
@AutoConfigureMockMvc
class FilingTest {
    @org.springframework.boot.test.context.TestConfiguration
    static class Fixtures {
        @org.springframework.context.annotation.Bean
        @org.springframework.context.annotation.Primary
        Vault fixtureVault() {
            if (System.getenv("TEST_SCANNER") != null)
                return new Vault(System.getenv("TEST_SCANNER"), "docket-private", System.getenv().getOrDefault("TEST_S3",""));
            return new Vault("", "", "") {
                @Override String scan(byte[] bytes) { return "CLEAN"; }
            };
        }
    }
    @Autowired MockMvc http;
    @Autowired ObjectMapper json;
    @Autowired JdbcTemplate db;
    @Autowired TransactionTemplate tx;
    @Autowired Scope scope;
    final String code = "f" + UUID.randomUUID().toString().substring(0, 10);
    final String root = "/v1/organisations";
    final String team = root + "/" + code + "/members";
    final String clients = "/v1/clients";
    final String cases = "/v1/matters";

    String call(MockHttpServletRequestBuilder req, String actor, String tenant, Object body, int expected) throws Exception {
        var response = http.perform(req.with(user(actor)).with(csrf()).header("X-Firm", tenant)
            .contentType("application/json").content(json.writeValueAsBytes(body)))
            .andExpect(status().is(expected)).andReturn().getResponse();
        return response.getContentAsString();
    }

    String id(String response) throws Exception {
        return json.readTree(response).get("id").asText();
    }

    void firm(String name) throws Exception {
        call(post(root), "owner", name, Map.of("code", name, "name", "Example"), 201);
    }

    private String url;
    private String client;

    @org.junit.jupiter.api.BeforeEach
    void setup() throws Exception {
        firm(code);
        String grant = id(call(post(team), "owner", code, Map.of("user","lawyer","role","ADVOCATE"), 200));
        call(post(team + "/" + grant + "/accept"), "lawyer", code, null, 200);
        client = id(call(post(clients), "owner", code, Map.of("name","Demo"), 201));
        String matter = id(call(post(cases), "owner", code, Map.of("clientId",client,"title","Synthetic writ",
            "profileId","telangana-writ-demo","filingType","NEW","parties",List.of(Map.of("name","Demo"))), 201));
        call(post(cases + "/" + matter + "/assignments"), "owner", code, Map.of("user","lawyer"), 200);
        url = cases + "/" + matter + "/filing";
    }

    static byte[] pdf(int pages) throws Exception {
        try (var file = new org.apache.pdfbox.pdmodel.PDDocument(); var bytes = new java.io.ByteArrayOutputStream()) {
            for (int i = 0; i < pages; i++) {
                var page = new org.apache.pdfbox.pdmodel.PDPage();
                file.addPage(page);
                try (var pen = new org.apache.pdfbox.pdmodel.PDPageContentStream(file, page)) {
                    pen.beginText();
                    pen.setFont(new org.apache.pdfbox.pdmodel.font.PDType1Font(
                        org.apache.pdfbox.pdmodel.font.Standard14Fonts.FontName.HELVETICA), 12);
                    pen.newLineAtOffset(30, 700);
                    pen.showText("Synthetic exhibit " + i);
                    pen.endText();
                }
            }
            file.save(bytes);
            return bytes.toByteArray();
        }
    }

    void chunk(String path, int offset, byte[] bytes, int expected) throws Exception {
        http.perform(put(path).param("offset", "" + offset).with(user("owner")).with(csrf())
            .header("X-Firm",code).contentType("application/octet-stream").content(bytes))
            .andExpect(status().is(expected));
    }

    String upload(String kind, int pages) throws Exception {
        byte[] bytes = pdf(pages);
        String key = UUID.randomUUID().toString();
        var start = Map.of("id",key,"name",kind + ".pdf","kind",kind,"digest",Vault.digest(bytes),"size",bytes.length);
        String path = url + "/uploads/" + key;
        call(post(url + "/uploads"),"owner",code,start,200);
        chunk(path,0,Arrays.copyOf(bytes,100),200);
        chunk(path,0,Arrays.copyOf(bytes,100),409);
        assertEquals(100,json.readTree(call(post(url + "/uploads"),"owner",code,start,200)).get("received").asInt());
        call(post(path + "/finish"),"owner",code,null,409);
        chunk(path,100,Arrays.copyOfRange(bytes,100,bytes.length),200);
        assertTrue(call(post(path + "/finish"),"owner",code,null,200).contains("READY"));
        var response = http.perform(get(url + "/documents/" + key).with(user("owner")).header("X-Firm",code))
            .andExpect(status().isOk()).andReturn().getResponse();
        assertArrayEquals(bytes, response.getContentAsByteArray());
        return key;
    }

    @Test
    void fullJourney() throws Exception {
        String petition = upload("PETITION",9);
        String affidavit = upload("AFFIDAVIT",1);
        String base = url + "/packets";
        call(post(base),"owner",code,Map.of("order",List.of(petition,affidavit)),409);
        String exhibit = upload("ANNEXURE",1);
        assertTrue(call(get(url).param("q","exhibit"),"owner",code,null,200).contains(exhibit));
        call(get(url),"outsider",code,null,404);
        call(get(url),"owner",code+"x",null,404);
        var build = Map.of("order",List.of(petition,affidavit,exhibit));
        String first = call(post(base),"owner",code,build,201);
        assertTrue(first.contains("pp. 12-12"));
        String path = base + "/" + id(first);
        String tag = json.readTree(first).get("digest").toString();
        var review = Map.of("note","Reviewed test checklist");
        call(post(path+"/approve").header("If-Match",tag),"owner",code,review,403);
        call(post(path+"/approve").header("If-Match","wrong"),"lawyer",code,review,412);
        call(post(path+"/approve").header("If-Match",tag),"lawyer",code,review,200);
        byte[] copy = http.perform(get(path).with(user("lawyer")).header("X-Firm",code))
            .andExpect(status().isOk()).andReturn().getResponse().getContentAsByteArray();
        try (var pdf = org.apache.pdfbox.Loader.loadPDF(copy)) {
            assertEquals(12, pdf.getNumberOfPages());
            var last = pdf.getDocumentCatalog().getDocumentOutline().getLastChild();
            assertEquals(11, pdf.getPages().indexOf(last.findDestinationPage(pdf)));
            assertTrue(new org.apache.pdfbox.text.PDFTextStripper().getText(pdf).contains("SIMULATION ONLY"));
        }
        for (int i=0;i<2;i++) call(post(path+"/rehearse").header("If-Match",tag),"lawyer",code,null,200);
        String registry = path + "/registry";
        var receive = Map.of("action","RECEIVE");
        call(post(registry),"lawyer",code,receive,403);
        call(get(registry),"registry",code,null,404);
        String receipt = call(post(registry),"registry",code,receive,200);
        call(get(registry),"registry",code,null,200);
        call(get(registry),"lawyer",code,null,403);
        assertEquals(receipt,call(post(registry),"registry",code,receive,200));
        call(post(registry),"registry",code,Map.of("action","RETURN","page",12),400);
        call(post(registry),"registry",code,Map.of("action","RETURN","page",12,"note","Clarify exhibit"),200);
        call(post(base),"owner",code,Map.of("order",build.get("order"),"resolution","No changes"),409);
        String reminders = call(get("/v1/dispatch/reminders"),"lawyer",code,null,200);
        assertEquals(1,json.readTree(reminders).size());
        assertFalse(reminders.contains("Clarify exhibit"));
        String replacement = upload("PETITION",10);
        String second = call(post(base),"owner",code,Map.of("order",List.of(replacement,affidavit,exhibit),
            "resolution","Added explanatory page"),201);
        assertTrue(second.contains("pp. 13-13"));
        assertEquals("[]",call(get("/v1/dispatch/reminders"),"lawyer",code,null,200));
        String revised = base + "/" + id(second);
        String next = json.readTree(second).get("digest").toString();
        call(post(revised+"/approve").header("If-Match",tag),"lawyer",code,review,412);
        call(post(revised+"/approve").header("If-Match",next),"lawyer",code,review,200);
        call(post(revised+"/rehearse").header("If-Match",next),"lawyer",code,null,200);
        call(post(revised+"/registry"),"registry",code,receive,200);
        var register = Map.of("action","REGISTER");
        String result = call(post(revised+"/registry"),"registry",code,register,200);
        assertTrue(result.contains("SIM-REG-"));
        var child = new HashMap<String,Object>(Map.of("clientId",client,"title","Follow-up",
            "profileId","telangana-writ-demo","filingType","SUBSEQUENT","parties",List.of(Map.of("name","Demo"))));
        child.put("parentRef","unknown");
        call(post(cases),"owner",code,child,400);
        child.put("parentRef",json.readTree(result).get("registration").asText());
        String childId = id(call(post(cases),"owner",code,child,201));
        assertTrue(call(get(cases+"/"+childId+"/filing"),"owner",code,null,200).contains("FOLLOWUP"));
        assertEquals(result,call(post(revised+"/registry"),"registry",code,register,200));
        assertTrue(call(get(url),"owner",code,null,200).contains("\"previous\":\"" + id(first)));
    }

    @Test
    void corruptOrUnavailable() throws Exception {
        assertEquals("QUARANTINED",new Vault("/unavailable/scanner","","").scan(pdf(1)));
        byte[] bytes = pdf(1);
        String key = UUID.randomUUID().toString();
        var body = Map.of("name","a.pdf","kind","ANNEXURE","digest","0".repeat(64),"size",bytes.length,"id",key);
        call(post(url+"/uploads"),"owner",code,body,200);
        chunk(url+"/uploads/"+key,0,bytes,200);
        assertTrue(call(post(url+"/uploads/"+key+"/finish"),"owner",code,null,200).contains("REJECTED"));
        call(get(url+"/documents/"+key),"owner",code,null,409);
    }

    @Test
    void limitsAndSupersession() throws Exception {
        var spec = new HashMap<String,Object>();
        spec.put("id",UUID.randomUUID());
        spec.put("name","x".repeat(42)+".pdf");
        spec.put("kind","PETITION");
        spec.put("size",1);
        spec.put("digest","0".repeat(64));
        call(post(url+"/uploads"),"owner",code,spec,400);
        spec.put("name","x".repeat(41)+".pdf");
        spec.put("size",25000001);
        call(post(url+"/uploads"),"owner",code,spec,400);
        spec.put("size",25000000);
        call(post(url+"/uploads"),"owner",code,spec,200);
        var files = List.of(upload("PETITION",1),upload("AFFIDAVIT",1),upload("ANNEXURE",1));
        String packet = call(post(url+"/packets"),"owner",code,Map.of("order",files),201);
        String path = url+"/packets/"+id(packet);
        String tag = json.readTree(packet).get("digest").toString();
        call(post(path+"/approve").header("If-Match",tag),"lawyer",code,Map.of("note","Reviewed"),200);
        upload("ANNEXURE",2);
        call(post(path+"/rehearse").header("If-Match",tag),"lawyer",code,null,412);
    }

    final String dispatch = "/v1/dispatch/";
    String jobs;
    String packet;

    void approvePacket() throws Exception {
        jobs = dispatch + "matter/" + url.split("/")[3];
        var build = Map.of("order",List.of(upload("PETITION",1),upload("AFFIDAVIT",1),upload("ANNEXURE",1)));
        String first = call(post(url+"/packets"),"owner",code,build,201);
        packet = id(first);
        call(post(url+"/packets/"+packet+"/approve").header("If-Match",json.readTree(first).get("digest").toString()),
            "lawyer",code,Map.of("note","Checked synthetic packet"),200);
    }

    String assign(String kind, String user) throws Exception {
        String key = UUID.randomUUID().toString();
        var job = Map.of("packet",packet,"id",key,"kind",kind,"recipient",user,"instructions","Desk A",
            "inventory",kind.equals("PHYSICAL") ? "A,B" : "");
        call(post(jobs),"owner",code,job,404);
        for (int i=0;i<2;i++) assertEquals(key,id(call(post(jobs),"lawyer",code,job,200)));
        return dispatch + key;
    }

    void step(String path, String actor, int rev, String action, String items, int status) throws Exception {
        call(post(path+"/events"),actor,code,Map.of("action",action,"revision",rev,"proof","REF-"+rev,
            "inventory",items),status);
    }

    @Test
    void delivery() throws Exception {
        approvePacket();
        for (String user : List.of("alice","bob","carol")) {
            String link = assign("ELECTRONIC",user);
            call(get(link+"/copy"),"intruder",code,null,404);
            call(get(link+"/copy"),user,code+"x",null,404);
            var copy = http.perform(get(link+"/copy").with(user(user)).header("X-Firm",code))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsByteArray();
            String inbox = call(get(dispatch+"inbox"),user,code,null,200);
            assertArrayEquals(http.perform(get(url+"/packets/"+packet).with(user("lawyer")).header("X-Firm",code))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsByteArray(),copy);
            assertFalse(inbox.contains(packet));
            step(link,user,0,user.equals("carol")?"BOUNCE":"ACK","",200);
            call(get(link+"/copy"),user,code,null,404);
        }
        var rows = json.readTree(call(get(jobs),"lawyer",code,null,200)).get("jobs");
        assertEquals(3,rows.size());
        assertEquals(2,rows.findValuesAsText("action").stream().filter("ACK"::equals).count());
        String path = dispatch+rows.findParents("action").stream()
            .filter(n -> n.get("action").asText().equals("BOUNCE")).findFirst().orElseThrow().get("id").asText();
        step(path,"lawyer",1,"RETRY","",200);
        step(path,"lawyer",1,"REVOKE","",409);
        step(path,"lawyer",2,"REVOKE","",200);
        call(get(path+"/copy"),"carol",code,null,404);
    }

    @Test
    void custody() throws Exception {
        approvePacket();
        var vendor = Map.of("subject","runner","kind","PHYSICAL","label","Local courier");
        call(post(dispatch+"vendors/add"),"runner",code,vendor,404);
        call(post(dispatch+"vendors/add"),"owner",code,vendor,200);
        String path = assign("PHYSICAL","runner");
        call(put(url.replace("/filing","")),"owner",code,Map.of("version",1,"status","CLOSED"),409);
        step(path,"runner",0,"PICKUP","A",409);
        step(path,"runner",0,"PICKUP","B,A",200);
        step(path,"lawyer",1,"CLOSE","A,B",409);
        step(path,"runner",1,"HANDOFF","A,B",200);
        step(path,"lawyer",2,"CLOSE","A",409);
        step(path,"lawyer",2,"CLOSE","A,B",200);
        String other = assign("PHYSICAL","runner");
        step(other,"runner",0,"PICKUP","A,B",200);
        call(post(dispatch+"vendors/disable"),"owner",code,vendor,200);
        call(get(other+"/copy"),"runner",code,null,404);
        step(other,"runner",1,"HANDOFF","A,B",404);
        step(other,"lawyer",1,"RECOVER","A,B",200);
        step(other,"lawyer",2,"CLOSE","A,B",200);
    }

    @Test
    void attempts() throws Exception {
        approvePacket();
        call(post(dispatch+"vendors/add"),"owner",code,Map.of("subject","agent","kind","PROCESS","label","Agent"),200);
        String path = assign("PROCESS","agent");
        step(path,"agent",0,"FAIL","",200);
        step(path,"lawyer",1,"RETRY","",200);
        step(path,"agent",2,"FAIL","",200);
        step(path,"lawyer",3,"RETRY","",200);
        step(path,"agent",4,"REPORT","",200);
        call(post(path+"/events"),"lawyer",code,Map.of("revision",5,"action","REVIEWED","proof"," "),400);
        step(path,"agent",5,"REVIEWED","",404);
        step(path,"lawyer",5,"REVIEWED","",200);
        assertEquals(List.of("ASSIGNED","FAIL","RETRY","FAIL","RETRY","REPORT","REVIEWED"),
            json.readTree(call(get(jobs),"lawyer",code,null,200)).get("history").findValuesAsText("action"));
    }

    @Test
    void profileAndTimeline() throws Exception {
        approvePacket();
        var input = Map.of("profile","telangana-writ-demo","extra",true,"source","Synthetic exercise B");
        String rule = url+"/rules/"+id(call(post(url+"/rules"),"owner",code,input,200));
        call(post(url+"/rules"),"owner",code,input,409);
        call(post(rule+"/publish"),"owner",code,null,404);
        call(post(rule+"/publish"),"lawyer",code,null,200);
        String desk = call(get(url),"lawyer",code,null,200);
        assertTrue(desk.contains("SUPERSEDED") && desk.contains("VAKALATNAMA"));
        var note = Map.of("kind","HEARING","date","2027-01-04","reference","Synthetic schedule");
        call(post(url+"/notes"),"outsider",code,note,404);
        call(post(url+"/notes"),"owner",code,note,200);
        assertTrue(call(get(url),"lawyer",code,null,200).contains("Synthetic schedule"));
        String district = id(call(post(cases),"owner",code,Map.of("clientId",client,"title","Suit",
            "profileId","district-civil-demo","filingType","NEW","parties",List.of(Map.of("name","Demo"))),201));
        url = cases+"/"+district+"/filing";
        call(post(url+"/packets"),"owner",code,Map.of("order",List.of(upload("PETITION",1),upload("ANNEXURE",1))),201);
    }

    @Test
    void expiryAndCompetingUpdates() throws Exception {
        approvePacket();
        UUID expired = UUID.randomUUID();
        tx.executeWithoutResult(status -> {
            UUID tenant = scope.bind(code);
            db.update("""
                insert into dispatch(firm_id,id,matter_id,packet_id,kind,recipient,issuer,instructions,inventory,expires)
                values (?,?,?,?,'ELECTRONIC','guest','lawyer','Synthetic','','2000-01-01')
                """,tenant,expired,UUID.fromString(url.split("/")[3]),UUID.fromString(packet));
            db.update("insert into dispatch_event(firm_id,job,revision,actor,action,proof) values (?,?,0,'lawyer','ASSIGNED','ref')",
                tenant,expired);
        });
        call(get(dispatch+expired+"/copy"),"guest",code,null,404);
        assertEquals("[]",call(get(dispatch+"inbox"),"guest",code,null,200));
        step(dispatch+expired,"guest",0,"ACK","",404);
        String path = assign("ELECTRONIC","guest");
        firm(code+"b");
        call(get(path+"/copy"),"guest",code+"b",null,404);
        var gate = new java.util.concurrent.CyclicBarrier(2);
        java.util.concurrent.Callable<Integer> revoke = () -> {
            gate.await(5,java.util.concurrent.TimeUnit.SECONDS);
            return http.perform(post(path+"/events").with(user("lawyer")).with(csrf()).header("X-Firm",code)
                .contentType("application/json").content(json.writeValueAsBytes(Map.of("revision",0,"action","REVOKE","proof","ref"))))
                .andReturn().getResponse().getStatus();
        };
        try (var workers = java.util.concurrent.Executors.newFixedThreadPool(2)) {
            var first = workers.submit(revoke);
            var second = workers.submit(revoke);
            assertEquals(Set.of(200,409),Set.of(first.get(),second.get()));
        }
    }
}
```

## [tests/membership.py](../tests/membership.py)

- **42–50** · Open vendor administration, add the second test identity, disable it, wait for the persisted state and assert the mobile page still fits.
- **113–119** · In the optional filing journey, read the owner's account ID and assign the approved packet from the advocate's browser. Wait for the recorded state and refresh the other session.
- **120–123** · Start listening before clicking download. Compare actual downloaded bytes against the advocate's file and fill a synthetic receipt reference.
- **124–128** · Record the acknowledgement, wait for download access to disappear and refresh supervisor tracking. Print success only after the ACK appears.

```py
import os
import secrets

from playwright.sync_api import sync_playwright

with sync_playwright() as p:
    b = p.chromium.launch(executable_path=os.getenv("CHROMIUM_PATH"))

    def signup():
        a = b.new_page(viewport={"width": 390, "height": 850})
        a.set_default_timeout(15000)
        a.goto("http://127.0.0.1:5173/")
        a.get_by_text("Sign in or register").click()
        a.get_by_text("Register", exact=True).click()
        n = "user" + secrets.token_hex(5)
        pw = secrets.token_urlsafe(20)
        for key, value in [
            ("firstName", "Test"),
            ("lastName", "Example"),
            ("email", n + "@example.org"),
            ("username", n),
            ("password", pw),
            ("password-confirm", pw),
        ]:
            a.locator('[name="' + key + '"]').fill(value)
        a.locator("input[type=submit],button[type=submit]").first.click()
        a.get_by_text("Your user ID", exact=False).wait_for()
        assert a.evaluate("document.documentElement.scrollWidth<=innerWidth")
        print("OIDC OK")
        return a

    a = signup()
    c = signup()
    uid = c.get_by_text("Your user ID").inner_text().split()[-1]
    firm = "demo" + secrets.token_hex(3)
    a.get_by_label("Workspace code").fill(firm)
    a.get_by_label("Firm name").fill("Sample Chambers")
    a.get_by_text("Create firm").click()
    a.get_by_text("Saved.").wait_for()
    for page in [a, c]:
        page.get_by_label("Firm code").fill(firm)
    a.get_by_text("Delivery inbox, reminders and vendors").click()
    a.get_by_text("Vendor administration").click()
    a.get_by_label("Vendor account ID").fill(uid)
    a.get_by_label("Vendor name").fill("Test courier")
    a.get_by_text("Add vendor", exact=True).click()
    a.get_by_text("Disable vendor", exact=True).click()
    a.get_by_text("Test courier").filter(has_text="Disabled").wait_for()
    assert a.evaluate("document.documentElement.scrollWidth<=innerWidth")
    print("Vendor add and disable OK")
    if os.getenv("TEST_FILING"):
        a.get_by_label("Role").select_option("ADVOCATE")
    a.get_by_label("Recipient user ID").fill(uid)
    a.get_by_text("Invite", exact=True).click()
    invite = a.locator("article").inner_text().split("Invitation ID ")[1].split()[0]
    assert "Sample Chambers" not in c.locator("body").inner_text()
    c.get_by_label("Invitation ID").fill(invite)
    c.get_by_text("Accept invitation").click()
    c.get_by_text("Sample Chambers", exact=False).wait_for()
    assert c.get_by_text("Edit", exact=True).count() == 0
    assert (
        c.request.post("http://127.0.0.1:5173/v1/organisations", data={}).status == 403
    )
    c.get_by_label("Firm code").fill(firm)
    a.get_by_label("Client name").fill("Example Client")
    a.get_by_text("Add client").click()
    a.get_by_label("Case title").fill("Example petition")
    a.get_by_label("Party name").fill("Example Client")
    a.get_by_text("Create case").click()
    a.get_by_text("Example petition").wait_for()
    c.get_by_text("Load cases").click()
    c.get_by_text("Case list refreshed.").wait_for()
    assert "Example petition" not in c.locator("body").inner_text()
    a.get_by_label("Member ID", exact=True).fill(uid)
    a.get_by_text("Assign member").click()
    a.get_by_text("Close case").wait_for()
    c.get_by_text("Load cases").click()
    c.get_by_text("Example petition").wait_for()
    if os.getenv("TEST_FILING"):
        from io import BytesIO

        from reportlab.pdfgen.canvas import Canvas

        c.get_by_text("Documents and filing").click()
        for kind in ("PETITION", "AFFIDAVIT", "ANNEXURE"):
            buffer = BytesIO()
            pdf = Canvas(buffer)
            pdf.drawString(60, 720, "Synthetic " + kind)
            pdf.save()
            c.get_by_label("Document class").select_option(kind)
            c.get_by_label("PDF file").set_input_files(
                {
                    "name": kind + ".pdf",
                    "mimeType": "application/pdf",
                    "buffer": buffer.getvalue(),
                }
            )
            c.get_by_text("Upload or resume", exact=True).click()
            row = c.locator(".filing div").filter(has_text=kind + ".pdf v1")
            row.get_by_text("Add to index").click()
        c.get_by_text("Assemble review PDF").click()
        c.get_by_text("REVIEW · Simulation", exact=True).wait_for()
        with c.expect_download() as download:
            c.get_by_text("Download review PDF").click()
        assert download.value.path().read_bytes().startswith(b"%PDF")
        c.get_by_label("Review evidence or correction explanation").fill(
            "Exercise copy reviewed"
        )
        c.get_by_text("Approve reviewed revision").click()
        c.get_by_text("APPROVED · Simulation", exact=True).wait_for()
        assert c.evaluate("document.documentElement.scrollWidth<=innerWidth")
        print("PASS three PDF uploads, assembly, download and approval")
        owner = a.get_by_text("Your user ID").inner_text().split()[-1]
        c.get_by_text("Dispatch approved packets").click()
        c.get_by_label("Target account ID").fill(owner)
        c.get_by_label("Instructions").fill("Review synthetic notice")
        c.get_by_text("Assign one delivery").click()
        c.get_by_text("ELECTRONIC · ASSIGNED").wait_for()
        a.get_by_text("Refresh my inbox").click()
        with a.expect_download() as assigned:
            a.get_by_text("Download assigned PDF").click()
        assert assigned.value.path().read_bytes() == download.value.path().read_bytes()
        a.get_by_label("Proof reference or reason").fill("Exercise receipt")
        a.get_by_text("Record action").click()
        a.get_by_text("Download assigned PDF").wait_for(state="detached")
        c.get_by_text("Track assignments").click()
        c.get_by_text("ELECTRONIC · ACK").wait_for()
        print("PASS assignment, exact download, receipt and tracking")
    a.get_by_text("Close case").click()
    a.get_by_text("Reopen case").click()
    a.get_by_text("Close case").wait_for()
    a.get_by_label("Firm code").fill(firm + "x")
    assert "Example petition" not in a.locator("body").inner_text()
    a.get_by_label("Firm code").fill(firm)
    print("PASS scoped case, assignment, close, reopen and switch")
    a.get_by_text("View team").click()
    a.get_by_text("Active", exact=True).wait_for()
    a.get_by_text("Revoke").click()
    a.locator("article").wait_for(state="detached")
    assert c.request.get("http://127.0.0.1:5173/v1/organisations/" + firm).status == 404
    c.reload()
    c.get_by_text("Directory refreshed.").wait_for()
    assert "Sample Chambers" not in c.locator("body").inner_text()
    c.get_by_text("End app session").click()
    c.get_by_text("Sign in or register").wait_for()
    assert c.request.get("http://127.0.0.1:5173/v1/me").status == 401
    print("PASS create invite accept revoke logout")
```
