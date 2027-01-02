# Day 7 • Complete code and line guide

[Runtime walkthrough and tests](Day-7.md) · [Previous guide](Day-6-source.md)

Each file is reproduced in full at implementation commit 77939fb. The notes use one-based file lines. Adjacent lines share a note when they form a single statement or operation. Empty lines separate responsibilities and closing braces end the enclosing block. Earlier code retains its earlier lesson.

## [services/filing-core/src/main/java/in/demo/filing/organisation/Portal.java](../services/filing-core/src/main/java/in/demo/filing/organisation/Portal.java)

- **1-9** · Use the existing organisation package to reuse scoped services. Principal supplies the login subject. UUID, lists, HTTP types, SQL and MVC annotations define the boundary.
- **10-13** · Spring discovers the JSON controller and applies a transaction around each route. PostgreSQL tenant settings, writes and audit entries share that transaction.
- **14-17** · Records describe four distinct JSON bodies. Clients supply request IDs for intake and sharing. Actor, reviewer, expiry timestamp and tenant come from the server.
- **18-26** · Keep service references final. Matters handles assignment, FirmService locks the organisation, Team resolves roles, Scope binds row policies, JDBC executes SQL, Notices queues work and Vault checks bytes.
- **27-36** · Constructor injection exposes every dependency to Spring and prevents an endpoint from creating its own database connection.
- **37-41** · A client can be outside the team. Lock and check the firm, then set the transaction-local tenant before exposing any scoped rows.
- **42-48** · Operations has its own gate. Only an active owner or administrator may inspect submissions or replay jobs. Missing authority uses the same response as a missing record.
- **49-55** · Enforce a current advocate role plus an assignment to the open matter. The short circuit prevents other roles from probing case detail.
- **56-59** · Join by all key parts so identical UUIDs in different firms cannot connect. Recheck the issuing assignment on every use.
- **60-63** · Test the exact recipient, live database time, revocation, scan status and open case together. Reusing this predicate keeps listing, reading and responding consistent.
- **64-68** · Bind first and take the user from the authenticated session. Map keys define separate client panels.
- **69-73** · Return revision metadata without storage paths. Sort unread notices first and bound the feed to 100. Omit the document and response text from notifications.
- **74-81** · Only the applicant sees personal intake status. Require a matching grant and accepted membership for department summaries. Return title and state without a route to the file.
- **82-88** · Bind a UUID from the path and use COALESCE to preserve the original read timestamp. A different recipient cannot mark this notice. Successful writes use an empty 204 response.
- **89-97** · The staff history includes the client reply and exact revision, even after access ends. Scope it to one assigned matter and order newest first.
- **98-104** · Validate the stable key, revision, subject syntax, separation from issuer, duration and purpose before attempting a grant.
- **105-109** · INSERT SELECT copies only an eligible document identity. The server computes expiry from elapsed hours. Question marks bind values separately from SQL.
- **110-117** · A zero row count may mean a missing document or duplicate key. Compare the full original request before accepting a retry. An identical retry leaves the deadline alone.
- **118-123** · Queue an immediate notice and a reminder after 45 minutes per granted hour. Record the actor and grant ID. Transaction failure rolls back all three writes.
- **124-128** · Add the specific grant ID to the active predicate. Fail closed if no row matches even when the caller knows the URL.
- **129-134** · Vault reads local or object storage and compares the digest. Log the download, forbid HTTP storage and return a PDF attachment using a neutral name.
- **135-143** · Strip whitespace, enforce the comment limit and require a reason for corrections. Resolve the intended notification recipient from the active grant.
- **144-151** · The conditional update permits a single decision. A second submission conflicts. Queue a generic response event and audit the decision without editing document bytes.
- **152-159** · Restrict action names in the route, check the current advocate and bind both matter and grant before reading the recipient.
- **160-165** · Disallow the recipient from handling their own decision. Mark an existing reply reviewed once, or timestamp revocation independently.
- **166-172** · Only a state change emits a notice and an audit row. Repeated clicks leave the previous timestamps intact.
- **173-179** · Require a known category, short nonempty description and retry ID. Applicant identity comes from the login.
- **180-185** · Let the table default pause the application. Accept only a matching replay and log only the first submission. No membership write occurs.
- **186-191** · Gate operations and group counts by state, model and decision. Counts help locate a change in activity without exposing OCR text.
- **192-195** · List failed jobs by identifier and kind. Pending intake includes the minimum submitted context for staff review.
- **196-202** · Restrict the two possible transitions and map them to a known persisted state.
- **203-208** · UPDATE RETURNING enforces independent, one-time review and provides the notification target in one statement. Write an audit event.
- **209-217** · Only a dead job can reset its attempts and due time. Preserve its ID for duplicate protection and record the administrative action.
- **218-224** · Require the current lead and reject an empty or oversized department and missing subject.
- **225-233** · Require active membership. Choose between two fixed parameterized SQL statements. Granting or removing affects one department, one person and one case. Log only real changes.

~~~~java
package in.demo.filing.organisation;

import java.security.Principal;
import java.util.*;
import org.springframework.http.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/v1/portal")
@Transactional
class Portal {
    record Share(UUID id, UUID document, String recipient, String purpose, int hours) {}
    record Reply(String decision, String comment) {}
    record Intake(UUID id, String category, String summary) {}
    record Group(String department, String subject) {}

    private final Matters cases;
    private final FirmService firms;
    private final Team team;
    private final Scope scope;
    private final JdbcTemplate db;
    private final Notices notices;
    private final Vault vault;

    Portal(Matters cases, FirmService firms, Team team, Scope scope, JdbcTemplate db, Notices notices, Vault vault) {
        this.cases=cases;
        this.firms=firms;
        this.team=team;
        this.scope=scope;
        this.db=db;
        this.notices=notices;
        this.vault=vault;
    }

    private UUID bind(String code) {
        if (firms.get(code).archived()) throw new NoSuchElementException();
        return scope.bind(code);
    }

    private UUID admin(String code, Principal actor) {
        UUID tenant=bind(code);
        var role=team.role(firms.get(code),actor.getName());
        if (role!=Team.Role.OWNER && role!=Team.Role.ADMIN) throw new NoSuchElementException();
        return tenant;
    }

    private UUID advocate(String code, Principal actor, UUID matter) {
        var a=cases.access(code,actor);
        if (team.role(a.firm(),a.user())!=Team.Role.ADVOCATE ||
            !"OPEN".equals(cases.detail(a,matter).get("status"))) throw new NoSuchElementException();
        return a.tenant();
    }

    private static final String ACTIVE="""
         from client_share s join document_version d on (s.firm_id,s.matter_id,s.document_id)=(d.firm_id,d.matter_id,d.id)
         join matter m on (m.firm_id,m.id)=(s.firm_id,s.matter_id)
         join assignment a on (a.firm_id,a.matter_id,a.subject)=(s.firm_id,s.matter_id,s.issuer)
         where s.firm_id=? and s.recipient=? and s.revoked is null and s.expires>clock_timestamp()
         and d.state='READY' and m.status='OPEN'
        """;

    @GetMapping("/inbox")
    Map<String,Object> inbox(@RequestHeader("X-Firm") String code, Principal actor) {
        UUID tenant=bind(code);
        String user=actor.getName();
        return Map.of(
            "shares",db.queryForList("select s.id,d.filename,d.revision,s.purpose,s.expires,s.response,s.reviewed_at "+ACTIVE,tenant,user),
            "notices",db.queryForList("""
                select id,kind,created,read_at from notification where firm_id=? and recipient=?
                order by read_at nulls first,created desc limit 100
                """,tenant,user),
            "requests",db.queryForList("select id,category,state from intake_request where firm_id=? and applicant=?",tenant,user),
            "portfolio",db.queryForList("""
                select p.department,m.title,m.status from portfolio p join matter m on m.id=p.matter_id and m.firm_id=p.firm_id
                join membership g on g.firm_id=p.firm_id and g.subject=p.subject and g.expires is null
                where p.firm_id=? and p.subject=? order by department,title
                """,tenant,user));
    }

    @PostMapping("/read/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void read(@RequestHeader("X-Firm") String code, Principal actor, @PathVariable UUID id) {
        if (db.update("update notification set read_at=coalesce(read_at,now()) where firm_id=? and recipient=? and id=?",
                bind(code),actor.getName(),id)!=1) throw new NoSuchElementException();
    }

    @GetMapping("/matter/{matter}")
    List<Map<String,Object>> history(@RequestHeader("X-Firm") String code, Principal actor, @PathVariable UUID matter) {
        return db.queryForList("""
            select s.id,d.filename,d.revision,s.recipient,s.purpose,s.expires,s.revoked,s.response,s.comment,s.reviewed_at
            from client_share s join document_version d on (s.firm_id,s.matter_id,s.document_id)=(d.firm_id,d.matter_id,d.id)
            where s.firm_id=? and s.matter_id=? order by s.created desc
            """,advocate(code,actor,matter),matter);
    }

    @PostMapping("/matter/{matter}/shares")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void issue(@RequestHeader("X-Firm") String code, Principal actor, @PathVariable UUID matter, @RequestBody Share s) {
        UUID tenant=advocate(code,actor,matter);
        String user=actor.getName();
        if (s.id()==null || s.document()==null || s.recipient()==null || !s.recipient().matches("[A-Za-z0-9-]{1,100}")
            || user.equals(s.recipient()) || s.hours()<1 || s.hours()>168 || s.purpose()==null ||
            s.purpose().isBlank() || s.purpose().length()>200) throw new IllegalArgumentException("Invalid grant");
        int created=db.update("""
            insert into client_share(firm_id,id,matter_id,document_id,issuer,recipient,purpose,hours,expires)
            select firm_id,?,matter_id,id,?,?,?,?,clock_timestamp()+? * interval '1 hour' from document_version
            where firm_id=? and matter_id=? and id=? and state='READY' on conflict do nothing
            """,s.id(),user,s.recipient(),s.purpose(),s.hours(),s.hours(),tenant,matter,s.document());
        if (created==0) {
            if (db.queryForList("""
                select id from client_share where firm_id=? and id=? and matter_id=? and document_id=?
                and issuer=? and recipient=? and purpose=? and hours=?
                """,tenant,s.id(),matter,s.document(),user,s.recipient(),s.purpose(),s.hours()).isEmpty())
                throw new IllegalStateException("Unavailable revision or reused request ID");
            return;
        }
        notices.enqueue(tenant,s.recipient(),"SHARED",s.id(),0);
        notices.enqueue(tenant,s.recipient(),"REMINDER",s.id(),45*s.hours());
        scope.log(tenant,user,"SHARE",s.id());
    }

    @GetMapping("/{id}/pdf")
    ResponseEntity<byte[]> download(@RequestHeader("X-Firm") String code, Principal actor, @PathVariable UUID id) {
        UUID tenant=bind(code);
        var row=db.queryForList("select d.storage_key,d.data,d.digest "+ACTIVE+" and s.id=?",tenant,actor.getName(),id)
            .stream().findFirst().orElseThrow();
        byte[] data=vault.read((String)row.get("storage_key"),(byte[])row.get("data"),(String)row.get("digest"));
        scope.log(tenant,actor.getName(),"SHARE_DOWNLOAD",id);
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).contentType(MediaType.APPLICATION_PDF)
            .header("Content-Disposition","attachment; filename=revision.pdf").body(data);
    }

    @PostMapping("/{id}/reply")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void reply(@RequestHeader("X-Firm") String code, Principal actor, @PathVariable UUID id, @RequestBody Reply r) {
        UUID tenant=bind(code);
        String user=actor.getName();
        String note=Objects.toString(r.comment(),"").strip();
        if (note.length()>500 || !("CONFIRM".equals(r.decision()) || "CORRECT".equals(r.decision()) && !note.isEmpty()))
            throw new IllegalArgumentException("Request a correction with a note or confirm");
        var row=db.queryForList("select s.issuer "+ACTIVE+" and s.id=?",tenant,user,id).stream().findFirst().orElseThrow();
        if (db.update("""
            update client_share set response=?,comment=?,responded=now() where firm_id=? and id=? and response is null
            and revoked is null and expires>clock_timestamp()
            """,r.decision(),note,tenant,id)!=1) throw new IllegalStateException("Response closed");
        notices.enqueue(tenant,(String)row.get("issuer"),"RESPONSE",id,0);
        scope.log(tenant,user,r.decision(),id);
    }

    @PostMapping("/matter/{matter}/{id}/{action:review|revoke}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void decide(@RequestHeader("X-Firm") String code, Principal actor, @PathVariable UUID matter,
                @PathVariable UUID id, @PathVariable String action) {
        UUID tenant=advocate(code,actor,matter);
        String user=actor.getName();
        String recipient=db.queryForList("select recipient from client_share where firm_id=? and matter_id=? and id=?",
            String.class,tenant,matter,id).stream().findFirst().orElseThrow();
        if (recipient.equals(user)) throw new NoSuchElementException();
        boolean review=action.equals("review");
        int changed=review ? db.update("""
            update client_share set reviewed_at=now(),reviewed_by=? where firm_id=? and id=?
            and response is not null and reviewed_at is null
            """,user,tenant,id) : db.update("update client_share set revoked=now() where firm_id=? and id=? and revoked is null",tenant,id);
        if (changed==1) {
            String event=review?"REVIEWED":"REVOKED";
            notices.enqueue(tenant,recipient,event,id,0);
            scope.log(tenant,user,event,id);
        }
    }

    @PostMapping("/intake")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void intake(@RequestHeader("X-Firm") String code, Principal actor, @RequestBody Intake i) {
        UUID tenant=bind(code);
        if (i.id()==null || !("NEW".equals(i.category()) || "FOLLOWUP".equals(i.category())) ||
            i.summary()==null || i.summary().isBlank() || i.summary().length()>400)
            throw new IllegalArgumentException("Choose a category and enter a short summary");
        if (db.update("insert into intake_request(firm_id,id,applicant,category,summary) values (?,?,?,?,?) on conflict do nothing",
                tenant,i.id(),actor.getName(),i.category(),i.summary())==1) scope.log(tenant,actor.getName(),"INTAKE",i.id());
        else if (db.queryForList("select id from intake_request where firm_id=? and id=? and applicant=? and category=? and summary=?",
            tenant,i.id(),actor.getName(),i.category(),i.summary()).isEmpty()) throw new IllegalStateException("Request ID in use");
    }

    @GetMapping("/operations")
    Map<String,Object> operations(@RequestHeader("X-Firm") String code, Principal actor) {
        UUID tenant=admin(code,actor);
        return Map.of("queue",db.queryForList("select state,count(*) as total from notice_job where firm_id=? group by state",tenant),
            "analyses",db.queryForList("select model,count(*) as total from analysis where firm_id=? group by model",tenant),
            "reviews",db.queryForList("select model,decision,count(*) as total from party_review where firm_id=? group by model,decision",tenant),
            "dead",db.queryForList("select id,kind from notice_job where firm_id=? and state='DEAD'",tenant),
            "intake",db.queryForList("select id,category,applicant,summary from intake_request where firm_id=? and state='UNVERIFIED'",tenant));
    }

    @PostMapping("/intake/{id}/{action:verify|decline}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void verify(@RequestHeader("X-Firm") String code, Principal actor, @PathVariable UUID id, @PathVariable String action) {
        UUID tenant=admin(code,actor);
        String state=action.equals("verify")?"VERIFIED":"DECLINED";
        String applicant=db.queryForList("""
            update intake_request set reviewer=?,state=? where firm_id=? and id=? and applicant<>?
            and state='UNVERIFIED' returning applicant
            """,String.class,actor.getName(),state,tenant,id,actor.getName()).stream().findFirst().orElseThrow();
        notices.enqueue(tenant,applicant,state,id,0);
        scope.log(tenant,actor.getName(),state,id);
    }

    @PostMapping("/replay/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void replay(@RequestHeader("X-Firm") String code, Principal actor, @PathVariable UUID id) {
        UUID tenant=admin(code,actor);
        if (db.update("update notice_job set state='PENDING',attempts=0,due=now() where firm_id=? and id=? and state='DEAD'",
            tenant,id)!=1) throw new NoSuchElementException();
        scope.log(tenant,actor.getName(),"REPLAY",id);
    }

    @PostMapping("/matter/{matter}/portfolio/{action:grant|remove}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void portfolio(@RequestHeader("X-Firm") String code, Principal actor, @PathVariable UUID matter,
                   @PathVariable String action, @RequestBody Group g) {
        var a=cases.access(code,actor);
        if (!a.user().equals(cases.detail(a,matter).get("lead"))) throw new NoSuchElementException();
        if (g.department()==null || g.department().isBlank() || g.department().length()>60 || g.subject()==null)
            throw new IllegalArgumentException("Enter department and member");
        if (team.role(a.firm(),g.subject())==null || g.subject().equals(a.firm().owner())) throw new NoSuchElementException();
        int changed=db.update(action.equals("grant")?
            "insert into portfolio(firm_id,matter_id,department,subject) values (?,?,?,?) on conflict do nothing":
            "delete from portfolio where firm_id=? and matter_id=? and department=? and subject=?",
            a.tenant(),matter,g.department(),g.subject());
        if (changed==1) scope.log(a.tenant(),a.user(),"PORTFOLIO_"+action,matter);
    }
}
~~~~

## [services/filing-core/src/main/java/in/demo/filing/organisation/Notices.java](../services/filing-core/src/main/java/in/demo/filing/organisation/Notices.java)

- **1-10** · Import the scheduling, JDBC and transaction tools. A transaction template lets a scheduled call set explicit commit boundaries.
- **11-22** · Register one injectable worker with three dependencies. It holds no recipient or tenant state across invocations.
- **23-29** · Persist work in the caller transaction. Add minutes to database time. The unique event key makes retrying an enqueue safe.
- **30-38** · Scan active organisations. A failed tenant batch rolls back and logs a generic warning while later organisations still run.
- **39-44** · Start a transaction, set tenant scope, filter due pending work and lock up to 25 rows. SKIP LOCKED lets a second worker take different rows.
- **45-49** · Iterate claimed work before releasing locks at transaction end.
- **50-55** · Save a rollback point before writing a single notice. Keep the job ID for both success and recovery.
- **56-61** · A delayed sharing event may now be obsolete. Test live expiry, revocation and absence of a response in the same tenant.
- **62-63** · Only deliver eligible jobs. Finalize a successful job or cancel an obsolete one in the same transaction.
- **64-69** · Roll back the partial item first. Compute the next wait using the prior attempt count, yielding 10 then 20 seconds before retries. The third failure goes dead.
- **70-74** · Release the savepoint on both paths. If recovery itself fails, the outer transaction rolls back.
- **75-80** · Reuse the job ID as the inbox primary key. Duplicate attempts cannot create a second copy. Only generic kind and recipient travel to the inbox.
- **81-87** · Register a separate scheduler bean so tests can disable automatic execution and still call the worker directly.
- **88-90** · Wait five seconds after a completed poll by default. Configuration can change that interval.

~~~~java
package in.demo.filing.organisation;

import java.util.*;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.*;
import org.springframework.stereotype.Component;
import org.springframework.transaction.TransactionStatus;
import org.springframework.transaction.support.TransactionTemplate;

@Component
class Notices {
    private final Scope scope;
    private final JdbcTemplate db;
    private final TransactionTemplate tx;

    Notices(Scope scope,JdbcTemplate db,TransactionTemplate tx) {
        this.scope=scope;
        this.db=db;
        this.tx=tx;
    }

    void enqueue(UUID firm,String recipient,String kind,UUID source,int delayMinutes) {
        db.update("""
            insert into notice_job(firm_id,recipient,kind,source_id,due)
            values (?,?,?,?,clock_timestamp()+? * interval '1 minute') on conflict do nothing
            """,firm,recipient,kind,source,delayMinutes);
    }

    void poll() {
        for (String code:db.queryForList("select code from firm where not archived order by code",String.class)) {
            try { drain(code); }
            catch (RuntimeException failure) {
                System.getLogger("portal").log(System.Logger.Level.WARNING,"Notice batch rolled back");
            }
        }
    }

    void drain(String code) {
        tx.executeWithoutResult(status->{
            UUID firm=scope.bind(code);
            var jobs=db.queryForList("""
                select id,kind,recipient,source_id from notice_job where firm_id=? and state='PENDING'
                and due<=clock_timestamp() order by due,id limit 25 for update skip locked
                """,firm);
            for (var job:jobs) process(status,firm,job);
        });
    }

    private void process(TransactionStatus status,UUID firm,Map<String,Object> job) {
        Object savepoint=status.createSavepoint();
        Object id=job.get("id");
        try {
            String kind=(String)job.get("kind");
            boolean send=true;
            if (kind.equals("SHARED") || kind.equals("REMINDER")) {
                send=Boolean.TRUE.equals(db.queryForObject("""
                    select exists(select from client_share where firm_id=? and id=? and revoked is null
                    and expires>clock_timestamp() and response is null)
                    """,Boolean.class,firm,job.get("source_id")));
            }
            if (send) deliver(firm,job);
            db.update("update notice_job set state=? where firm_id=? and id=?",send?"DONE":"CANCELLED",firm,id);
        } catch (RuntimeException failure) {
            status.rollbackToSavepoint(savepoint);
            db.update("""
                update notice_job set attempts=attempts+1,state=case when attempts>=2 then 'DEAD' else 'PENDING' end,
                due=clock_timestamp()+interval '10 seconds' * (1 << attempts) where firm_id=? and id=?
                """,firm,id);
        } finally {
            status.releaseSavepoint(savepoint);
        }
    }

    void deliver(UUID firm,Map<String,Object> job) {
        db.update("insert into notification(firm_id,id,recipient,kind) values (?,?,?,?) on conflict do nothing",
            firm,job.get("id"),job.get("recipient"),job.get("kind"));
    }
}

@Component
@EnableScheduling
@ConditionalOnProperty(name="docket.notifications",matchIfMissing=true)
class NotificationTimer {
    private final Notices notices;
    NotificationTimer(Notices notices) { this.notices=notices; }

    @Scheduled(fixedDelayString="${docket.poll-ms:5000}")
    public void tick() { notices.poll(); }
}
~~~~

## [services/filing-core/src/main/resources/db/migration/V9__portal.sql](../services/filing-core/src/main/resources/db/migration/V9__portal.sql)

- **1-8** · Identify the tenant, grant, matter and document. Store both parties and a bounded purpose. The issuer cannot also be the recipient.
- **9-17** · Limit hours, timestamp creation, and keep expiration, withdrawal, client decision and staff review distinct. An absent timestamp means that step has yet to happen.
- **18-22** · Scope the grant key by tenant and bind the full document key. Partial and chronological indexes support recipient and review views.
- **23-33** · Store intake independently of cases. Limit categories and decisions, pause new rows by default and prevent self-review.
- **34-42** · Each subject gets one explicit grant per matter and department. Both foreign keys include the firm. Membership deletion clears prior visibility.
- **43-50** · Generate a job identity, store an opaque source, set due time and bound failures. Avoid copying private payloads.
- **51-55** · Constrain lifecycle states, deduplicate events per recipient and source, and index only outstanding work.
- **56-66** · A delivered item references its original job, has its own read time and supports lookup by firm, subject and creation time.
- **67-75** · Loop over fixed table identifiers. Force row policies even for ordinary table owners. Missing or empty tenant context cannot match a firm.
- **76-82** · Allow reads and inserts. Limit updates to transition fields and deletion to portfolio grants. The application cannot rewrite a share to point at another revision.
- **83-90** · Assignment removal withdraws issuer grants. Case closure withdraws all grants so reopening cannot restore them.
- **91-94** · Insert generic correction work for each assigned subject on a returned packet. A duplicate source has no extra effect.
- **95-101** · Dispatch selects the recipient. Finance uses the requester and a state label. Neither branch places identifying case content in the event.
- **102-110** · Wire the trigger after each relevant write. The trigger return value is ignored. Any failure aborts the associated business transaction.

~~~~sql
CREATE TABLE client_share (
    firm_id uuid,
    id uuid,
    matter_id uuid NOT NULL,
    document_id uuid NOT NULL,
    issuer text NOT NULL,
    recipient text NOT NULL CHECK (recipient<>issuer),
    purpose varchar(200) NOT NULL CHECK (length(trim(purpose))>0),
    hours int NOT NULL CHECK (hours BETWEEN 1 AND 168),
    created timestamptz NOT NULL DEFAULT clock_timestamp(),
    expires timestamptz NOT NULL,
    revoked timestamptz,
    response text CHECK (response IN ('CONFIRM','CORRECT')),
    comment varchar(500),
    responded timestamptz,
    reviewed_by text,
    reviewed_at timestamptz,
    PRIMARY KEY(firm_id,id),
    FOREIGN KEY(firm_id,matter_id,document_id) REFERENCES document_version(firm_id,matter_id,id)
);
CREATE INDEX client_inbox ON client_share(firm_id,recipient,expires) WHERE revoked IS NULL;
CREATE INDEX share_review ON client_share(firm_id,matter_id,created);
CREATE TABLE intake_request (
    firm_id uuid REFERENCES firm,
    id uuid,
    applicant text NOT NULL,
    category text NOT NULL CHECK (category IN ('NEW','FOLLOWUP')),
    summary varchar(400) NOT NULL,
    state text NOT NULL DEFAULT 'UNVERIFIED' CHECK (state IN ('UNVERIFIED','VERIFIED','DECLINED')),
    reviewer text CHECK (reviewer<>applicant),
    created timestamptz NOT NULL DEFAULT clock_timestamp(),
    PRIMARY KEY(firm_id,id)
);
CREATE TABLE portfolio (
    firm_id uuid,
    matter_id uuid,
    department varchar(60) NOT NULL,
    subject text,
    PRIMARY KEY(firm_id,matter_id,department,subject),
    FOREIGN KEY(firm_id,matter_id) REFERENCES matter(firm_id,id),
    FOREIGN KEY(firm_id,subject) REFERENCES membership(firm_id,subject) ON DELETE CASCADE
);
CREATE TABLE notice_job (
    firm_id uuid REFERENCES firm,
    id uuid DEFAULT gen_random_uuid(),
    recipient text NOT NULL,
    kind varchar(32) NOT NULL,
    source_id uuid NOT NULL,
    due timestamptz NOT NULL DEFAULT clock_timestamp(),
    attempts int NOT NULL DEFAULT 0 CHECK (attempts BETWEEN 0 AND 3),
    state text NOT NULL DEFAULT 'PENDING' CHECK (state IN ('PENDING','DONE','DEAD','CANCELLED')),
    PRIMARY KEY(firm_id,id),
    UNIQUE(firm_id,recipient,kind,source_id)
);
CREATE INDEX due_notice ON notice_job(firm_id,due,id) WHERE state='PENDING';
CREATE TABLE notification (
    firm_id uuid,
    id uuid,
    recipient text NOT NULL,
    kind varchar(32) NOT NULL,
    created timestamptz NOT NULL DEFAULT clock_timestamp(),
    read_at timestamptz,
    PRIMARY KEY(firm_id,id),
    FOREIGN KEY(firm_id,id) REFERENCES notice_job(firm_id,id)
);
CREATE INDEX personal_feed ON notification(firm_id,recipient,created DESC);
DO $$
DECLARE t text;
BEGIN
    FOREACH t IN ARRAY ARRAY['client_share','intake_request','portfolio','notice_job','notification'] LOOP
        EXECUTE format('ALTER TABLE %I ENABLE ROW LEVEL SECURITY',t);
        EXECUTE format('ALTER TABLE %I FORCE ROW LEVEL SECURITY',t);
        EXECUTE format('CREATE POLICY tenant ON %I USING (firm_id=nullif(current_setting(''docket.firm'',true),'''')::uuid)',t);
    END LOOP;
END $$;
GRANT SELECT,INSERT ON client_share,intake_request,portfolio,notice_job,notification TO docket_app;
GRANT UPDATE(revoked,response,comment,responded,reviewed_by,reviewed_at) ON client_share TO docket_app;
GRANT UPDATE(state,reviewer) ON intake_request TO docket_app;
GRANT DELETE ON portfolio TO docket_app;
GRANT UPDATE(state,due,attempts) ON notice_job TO docket_app;
GRANT UPDATE(read_at) ON notification TO docket_app;

CREATE FUNCTION portal_lifecycle() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    IF TG_TABLE_NAME='assignment' THEN
        UPDATE client_share SET revoked=clock_timestamp()
        WHERE firm_id=OLD.firm_id AND matter_id=OLD.matter_id AND issuer=OLD.subject AND revoked IS NULL;
    ELSIF TG_TABLE_NAME='matter' THEN
        UPDATE client_share SET revoked=clock_timestamp()
        WHERE firm_id=NEW.firm_id AND matter_id=NEW.id AND revoked IS NULL;
    ELSIF TG_TABLE_NAME='packet' THEN
        INSERT INTO notice_job(firm_id,recipient,kind,source_id)
        SELECT NEW.firm_id,subject,'CORRECTION',NEW.id FROM assignment
        WHERE firm_id=NEW.firm_id AND matter_id=NEW.matter_id ON CONFLICT DO NOTHING;
    ELSIF TG_TABLE_NAME='dispatch' THEN
        INSERT INTO notice_job(firm_id,recipient,kind,source_id)
        VALUES(NEW.firm_id,NEW.recipient,'DELIVERY',NEW.id) ON CONFLICT DO NOTHING;
    ELSIF TG_TABLE_NAME='money_order' THEN
        INSERT INTO notice_job(firm_id,recipient,kind,source_id)
        VALUES(NEW.firm_id,NEW.requester,'FINANCE_'||NEW.state,NEW.id) ON CONFLICT DO NOTHING;
    END IF;
    RETURN NULL;
END $$;
CREATE TRIGGER disable_issuer AFTER DELETE ON assignment FOR EACH ROW EXECUTE FUNCTION portal_lifecycle();
CREATE TRIGGER disable_closed AFTER UPDATE OF status ON matter FOR EACH ROW
    WHEN (NEW.status='CLOSED') EXECUTE FUNCTION portal_lifecycle();
CREATE TRIGGER notify_return AFTER UPDATE OF stage ON packet FOR EACH ROW
    WHEN (NEW.stage='RETURNED') EXECUTE FUNCTION portal_lifecycle();
CREATE TRIGGER notify_dispatch AFTER INSERT ON dispatch FOR EACH ROW EXECUTE FUNCTION portal_lifecycle();
CREATE TRIGGER notify_finance AFTER UPDATE OF state ON money_order FOR EACH ROW EXECUTE FUNCTION portal_lifecycle();
~~~~

## [services/filing-core/src/main/resources/db/migration/V10__rule_window.sql](../services/filing-core/src/main/resources/db/migration/V10__rule_window.sql)

- **1-4** · Add two nullable calendar bounds so historical rules remain usable. Reject empty and reversed ranges independently of application checks.

~~~~sql
ALTER TABLE rule_revision
    ADD COLUMN valid_from date,
    ADD COLUMN valid_until date,
    ADD CONSTRAINT rule_window CHECK (valid_from IS NULL OR valid_until IS NULL OR valid_from < valid_until);
~~~~

## [apps/web/src/Portal.tsx](../apps/web/src/Portal.tsx)

- **1-7** · Import state, lifecycle, retry storage and the existing HTTP helper. Reuse common props and extend the document shape for grants and staff history.
- **8-14** · Define the four personal collections. Optional timestamps separate open decisions and unread notices from finished ones.
- **15-22** · Keep administrator totals, recovery rows, intake and model metrics separate. All paths share one relative origin.
- **23-30** · A generic hook lets each panel declare the expected response type. Track disclosure, records, feedback, pending writes and refresh generation. Keep an ID across retries using a ref.
- **31-36** · A closed disclosure or action-only panel needs no network requests. Track liveness and a single timer per open effect.
- **37-41** · Pass the selected firm in a header. Discard stale completions. Empty the display after read failures so stale permissions are not assumed.
- **42-47** · Schedule the next fetch only after the previous one settles. On unmount or dependency change prevent stale updates and cancel the timer.
- **48-52** · Disable repeated submissions and clear previous feedback as an action begins.
- **53-56** · Binary responses need a separate fetch. Require success and a PDF content type so login markup cannot become a downloaded PDF.
- **57-62** · Convert the response to a temporary browser URL. Trigger the attachment and release the URL once the click has started.
- **63-67** · Use the CSRF-aware helper for writes. Generate a fresh key after success so an ambiguous network failure can be retried with the same key.
- **68-73** · Surface errors, unlock controls and trigger a reload even if a response was lost.
- **74-77** · Expose shared actions, a polite screen reader announcement and a disclosure handler.
- **78-85** · Keep language local to the client surface. Switch interface strings while preserving all document names, descriptions and state codes.
- **86-92** · Render the active grants by stable ID, provide an empty state and show expiry in browser local time. Only the grant identifier enters the download URL.
- **93-98** · Replace the form with the recorded decision after submission. Send form values to the reply route without navigating away.
- **99-105** · Require an explicit decision, present both supported choices and cap note length. The server also rejects blank corrections.
- **106-110** · Render redacted event codes and local timestamps. Offer acknowledgement only while unread. Department rows are text only.
- **111-119** · Explain that review pauses intake. List previous outcomes. Attach the current request key to the new category and summary.
- **120-128** · Offer two categories, enforce the input length and submit within the client fieldset.
- **129-140** · Scope the staff panel to one matter. Keep history polling independent of the document upload form. Convert hours to a number.
- **141-149** · Offer only cleared revision IDs and display filename and version. Require a recipient, purpose and bounded lifetime. Server checks remain authoritative.
- **150-160** · Display each original grant, response and expiry. Expose review only after a reply and hide withdrawal after revocation.
- **161-170** · The lead needs a write-only form. Extract the action for the path and send only department and subject as the body.
- **171-178** · Require both values. Limit the operation to grant or remove and explain the limited fields the member will see.
- **179-187** · Open an independent administrator panel. Render pending submissions with applicant context and offer verification or decline.
- **188-192** · Display job counts. Build one replay button per dead job using its ID. No failure injection control exists.
- **193-197** · Group model counts by release and human feedback by decision. Stable keys keep render updates predictable.

~~~~tsx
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
~~~~

## [apps/web/src/Cases.tsx](../apps/web/src/Cases.tsx)

- **1** · Import the department form from the portal module.
- **72** · Place it inside the current lead branch and pass the selected matter and session settings.

~~~~tsx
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
~~~~

## [apps/web/src/Workspace.tsx](../apps/web/src/Workspace.tsx)

- **1** · Import the client and administrator panels.
- **75-76** · Render for a selected code. Different prefixed keys unmount old state on firm switches and prevent data carrying over.

~~~~tsx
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
~~~~

## [apps/web/src/style.css](../apps/web/src/style.css)

- **23** · Give each disclosure vertical space and wrap long IDs on narrow screens.
- **24** · Signal interactive headings with pointer, weight and colour.
- **25** · Include borders in the textarea width and inherit the surrounding font.
- **26** · Restrict button width, add vertical gaps and allow translated labels to wrap.
- **27** · Make keyboard focus visible around summaries and controls with a separated outline.

~~~~css
body { margin: 0; background: #eef3f6; color: #102d49; font: 1rem/1.6 system-ui; }
main { max-width: 32rem; margin: 12vh auto; background: white; padding: clamp(1.5rem, 6vw, 4rem); border-top: 5px solid #08695f; }
header { color: #08695f; font-size: .8rem; font-weight: 700; letter-spacing: .12em; }
h1 { font-size: clamp(1.8rem, 5vw, 2.6rem); line-height: 1.15; }
[role="status"] { font-weight: 700; border-left: 4px solid currentColor; padding-left: .7rem; }
.Connected { color: #066257; }
.Unavailable { color: #9c302a; }
button { font: inherit; background: #102d49; color: white; border: 0; padding: .75rem 1.2rem; border-radius: .4rem; cursor: pointer; }
button:disabled { opacity: .65; cursor: wait; }
footer { color: #506476; margin-top: 2rem; font-size: .9rem; }
section { border-top: 1px solid #b7ccd4; margin-top: 1.5rem; overflow-wrap: anywhere; }
label { display: block; margin: .6rem 0; }
input:not([type=checkbox]) { font: inherit; width: 100%; box-sizing: border-box; padding: .5rem; }
form button { margin: .3rem .4rem .3rem 0; }
.firm { display: flex; align-items: center; justify-content: space-between; gap: .6rem; padding: .7rem 0; border-top: 1px solid #ccdce0; }
fieldset { min-width: 0; margin: 0; border: 1px solid #b7ccd4; }
select { max-width: 100%; font: inherit; }
.filing summary { color: #08695f; cursor: pointer; font-weight: 700; padding: .7rem 0; }
.filing pre { white-space: pre-wrap; overflow-wrap: anywhere; }
.filing textarea { box-sizing: border-box; width: 100%; min-height: 5rem; }
.filing button { margin: .25rem; padding: .45rem .65rem; }
.filing article { border-top: 1px solid #b7ccd4; }
.portal { margin: 1rem 0; overflow-wrap: anywhere; }
.portal summary { color: #08695f; cursor: pointer; font-weight: bold; }
.portal textarea { box-sizing: border-box; width: 100%; font: inherit; }
.portal button { max-width: 100%; margin-block: .25rem; overflow-wrap: anywhere; }
.portal :focus-visible, summary:focus-visible { outline: 3px solid #bd6000; outline-offset: 2px; }
~~~~

## [apps/web/src/Filing.tsx](../apps/web/src/Filing.tsx)

- **1** · Import the matter-specific sharing panel.
- **14** · Read nullable rule bounds alongside the existing draft and publication fields.
- **18** · A caller may supply a start page and meaningful button label. Ordinary previews still begin at one.
- **40** · Toggle between closed and the specified page. Fall back to the original label when absent.
- **50-53** · Receive a packet and finding page. Page one contains the index. For later pages iterate the stored manifest of that packet.
- **54-57** · Capture the inclusive range and immutable document ID. Skip other ranges, find the exact version and translate the packet offset into a one-based source page.
- **58-62** · Reuse the authenticated preview with the computed page. If the corresponding revision is filtered out, explain how to restore it.
- **162-163** · Include both optional dates in the rule proposal. Convert empty form entries to null.
- **165-166** · Native date controls distinguish inclusive start from exclusive end in IST.
- **172** · Show the bounds beside each release, including historical open ranges.
- **220** · Pass the current document list, case and session to sharing only in advocate mode.
- **235** · Render the source jump directly after the returned finding for keyboard access.

~~~~tsx
import { Sharing } from "./Portal";
import { Intelligence } from "./Intelligence";
import { Finance } from "./Finance";
import { Dispatch } from "./Dispatch";
import { useEffect, useState } from "react";

type DocumentRow = { id: string; filename: string; kind: string; state: string; revision: number;
  pages: number; searchable: boolean; digest: string; author: string; received: number; total: number };
type Packet = { id: string; stage: string; digest: string; manifest: string; previous?: string;
  defect?: string; defect_page?: number; resolution?: string; receipt?: string; registration?: string };
type Desk = { findings:{packet_id:string;ordinal:number;category:string;page:number;reason:string;assignee:string}[];
  profile: string; checklist: string[];
  notes: {kind: string; event_date: string; actor: string; reference: string}[];
  rules: {id: string; source: string; valid_from?:string; valid_until?:string; extra: boolean; published?: string; retired?: string}[];
  documents: DocumentRow[]; packets: Packet[]; role: string; rehearsal: boolean; release: string };
type Props = { actor: string; code: string; csrf: string; matter: string };

function Preview({base,code,doc,start=1,label}:{start?:number;label?:string;base:string;code:string;doc:DocumentRow}) {
  const [page,setPage]=useState(0);
  const [image,setImage]=useState("");
  const [error,setError]=useState("");
  useEffect(()=>{
    setImage("");
    setError("");
    if (!page) return;
    const controller=new AbortController();
    let url="";
    void fetch(base+"/documents/"+doc.id+"/pages/"+page,{headers:{"X-Firm":code},signal:controller.signal})
      .then(async response=>{
        if (!response.ok || response.headers.get("Content-Type")!=="image/png") throw new Error();
        const blob=await response.blob();
        if (!controller.signal.aborted) {
          url=URL.createObjectURL(blob);
          setImage(url);
        }
      }).catch(()=>{if (!controller.signal.aborted) setError("Preview unavailable.");});
    return ()=>{controller.abort();if (url) URL.revokeObjectURL(url);};
  },[base,code,doc.id,page]);
  return <section>
    <button onClick={()=>setPage(page?0:start)}>{page?"Close preview":label??"Preview pages"}</button>
    {page>0 && <>
      <button disabled={page===1} onClick={()=>setPage(page-1)}>Previous page</button>
      <button disabled={page===doc.pages} onClick={()=>setPage(page+1)}>Next page</button>
      <p role="status">{doc.filename} · {page} / {doc.pages} {error}</p>
      {image && <img style={{maxWidth:"100%"}} src={image} alt={doc.filename+" page "+page} />}
    </>}
  </section>;
}

function Source({packet,page,docs,base,code}:{packet:Packet;page:number;docs:DocumentRow[];base:string;code:string}) {
  if (page===1) return <details><summary>Inspect index</summary><pre>{packet.manifest}</pre></details>;
  for (const line of packet.manifest.split("\n")) {
    const range=line.match(/ pp\. (\d+)-(\d+) ([a-f0-9-]{36}) /);
    if (!range || page<Number(range[1]) || page>Number(range[2])) continue;
    const doc=docs.find(d=>d.id===range[3]);
    const start=page-Number(range[1])+1;
    if (doc) return <Preview base={base} code={code} doc={doc} start={start}
      label={`Inspect ${doc.filename} v${doc.revision} page ${start}`} />;
  }
  return <p>Clear the document filter or inspect the full packet.</p>;
}

function differences(prior:string,current:string) {
  const ranges=(manifest:string)=>manifest.trim().split("\n").slice(1);
  const before=ranges(prior),after=ranges(current);
  return [...before.filter(row=>!after.includes(row)).map(row=>"Earlier · "+row),
    ...after.filter(row=>!before.includes(row)).map(row=>"Current · "+row)];
}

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
            void run(() => api("/rules",{profile:desk.profile,source:data.get("source"),extra:data.has("extra"),
              start:data.get("start")||null,end:data.get("end")||null}));
          }}>
            <label>First valid IST date (optional)<input type="date" name="start" /></label>
            <label>First excluded IST date (optional)<input type="date" name="end" /></label>
            <label>Provisional rule source<input required name="source" maxLength={300} /></label>
            <label><input type="checkbox" name="extra" /> Require Vakalatnama in this exercise</label>
            <button>Propose change</button>
          </form>}
          {desk.rules.map(r => <p key={r.id}>{r.source} · {r.extra ? "Extra document" : "Base checklist"} ·
            {r.valid_from??"Unbounded"} to {r.valid_until??"unbounded"} · {r.retired ? "Archived" : r.published ?? "Pending"}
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
        <Intelligence key={desk.documents.map(d=>d.id+d.state).join()} code={code} csrf={csrf} matter={matter}
          docs={desk.documents} reviewer={desk.role==="ADVOCATE"} reload={()=>run()} />
        {desk.documents.map(d => <div key={d.id}>
          <p>{d.filename} v{d.revision} · {d.kind} · {d.state} · {d.received}/{d.total} bytes</p>
          {d.state === "READY" && <>
            <button onClick={() => void run(() => api("/documents/" + d.id, undefined, undefined, d.filename))}>
              Original · {d.pages} pages</button>
            <Preview base={base} code={code} doc={d} />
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
          <textarea placeholder="One resolution per line in finding order" value={notes} onChange={e => setNotes(e.target.value)} maxLength={1000} />
        </label>
        <button disabled={!order.length} onClick={() => void run(async () => {
          await api("/packets", { order: order.map(x => x.id), resolution: notes });
          setNotes("");
        })}>Assemble review PDF</button>
        {desk.role === "ADVOCATE" && <Sharing code={code} csrf={csrf} matter={matter} docs={desk.documents} />}
        {desk.role === "ADVOCATE" && <Dispatch code={code} csrf={csrf} matter={matter} packets={desk.packets} />}
        {desk.packets.map(p => <article key={p.id}>
          <h4>{p.stage} · Simulation</h4>
          <p>Packet {p.id} · Matter {matter}</p>
          <pre>{p.manifest}</pre>
          {p.previous && <details><summary>Replaces {p.previous} · {p.resolution}</summary>
            <p>Changed source entries and page ranges</p>
            <pre>{differences(desk.packets.find(x=>x.id===p.previous)?.manifest??"",p.manifest).join("\n")}</pre>
            <p>Prior index and page ranges</p>
            <pre>{desk.packets.find(x => x.id === p.previous)?.manifest}</pre>
          </details>}
          {p.defect && <p>Page {p.defect_page} · {p.defect}</p>}
          {desk.findings.filter(f=>f.packet_id===p.id).map(f=><section key={f.ordinal}>
            <p>{f.ordinal}. {f.category} · page {f.page} · {f.reason} · assigned to {f.assignee}</p>
            <Source packet={p} page={f.page} docs={desk.documents} base={base} code={code} />
            {desk.role==="ADVOCATE" && !desk.packets.some(n=>n.previous===p.id && n.stage!=="SUPERSEDED") &&
              <form onSubmit={e=>{
                e.preventDefault();
                const subject=new FormData(e.currentTarget).get("subject");
                void run(()=>api("/packets/"+p.id+"/findings/"+f.ordinal,{subject}));
              }}>
                <label>Assigned member ID<input name="subject" required /></label>
                <button>Delegate finding</button>
              </form>}
          </section>)}
          <p>{p.receipt} {p.registration}</p>
          {desk.role === "ADVOCATE" && p.stage !== "REVIEW" && <Finance code={code} csrf={csrf} matter={matter} packet={p.id} />}
          {desk.role === "ADVOCATE" && <>
            <button onClick={() => void run(() => api("/packets/" + p.id, undefined, undefined,
              "SIMULATION-" + p.id + ".pdf"))}>Download review PDF</button>
            {p.stage === "REVIEW" && <button disabled={!notes.trim()} onClick={() => void run(() =>
              api("/packets/" + p.id + "/approve", { note: notes }, p.digest))}>Approve reviewed revision</button>}
            {p.stage === "APPROVED" && desk.rehearsal && <button onClick={() => void run(() =>
              api("/packets/" + p.id + "/rehearse", {}, p.digest))}>Queue filing simulation</button>}
          </>}
        </article>)}
      </>}
    </fieldset>
    <p role="status">{message}</p>
  </details>;
}
~~~~

## [services/filing-core/src/main/java/in/demo/filing/organisation/Filing.java](../services/filing-core/src/main/java/in/demo/filing/organisation/Filing.java)

- **47** · Calendar dates avoid accidentally shifting a business day through UTC timestamps.
- **59-60** · Ask PostgreSQL whether the current IST date is in the published half-open date range. Null endpoints are unbounded.
- **62-63** · Preserve desk access for repairs but return a hold state if the rule does not apply or selection is ambiguous.
- **82-83** · Reject reversed and empty bounded windows before persistence.
- **86-87** · Bind both dates as parameters on the original proposal so the approving advocate reviews those same values.
- **180** · Include the two dates in the existing tenant and profile filtered history.
- **326** · Stop assembly before creating bytes or writing a new packet in a gap.
- **407** · Recheck on approval and rehearsal to handle a day change after assembly.

~~~~java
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
    record Finding(String category,String note,int page) {}
    record Decision(String action, String note, int page, String category, List<Finding> extra) {}
    record Delegate(String subject) {}
    record Context(UUID firm, UUID matter, String actor, long version, Team.Role role, Rules rules, String profile) {}
    static final String RELEASE = "TG-HC-WRIT-DEMO-2026-06-v1";
    private final Matters cases;
    private final Billing billing;
    private final JdbcTemplate db;
    private final Scope scope;
    private final Team team;
    private final Vault vault;
    private final String reviewer;
    private final boolean rehearsal;

    Filing(Billing billing, Matters cases, JdbcTemplate db, Scope scope, Team team, Vault vault,
           @Value("${docket.reviewer:}") String reviewer,
           @Value("${docket.zero-fee-rehearsal:false}") boolean rehearsal) {
        this.cases = cases;
        this.billing = billing;
        this.db = db;
        this.scope = scope;
        this.team = team;
        this.vault = vault;
        this.reviewer = reviewer;
        this.rehearsal = rehearsal;
    }

    record Proposal(String profile, String source, boolean extra, java.time.LocalDate start, java.time.LocalDate end) {}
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
            select id,extra,coalesce(daterange(valid_from,valid_until,'[)') @>
            (current_timestamp at time zone 'Asia/Kolkata')::date,false) as valid from rule_revision where firm_id=? and profile=? and published is not null and retired is null
            """,firm,profile);
        if (active.size()>1 || active.size()==1 && !Boolean.TRUE.equals(active.get(0).get("valid")))
            return new Rules("PAUSED_REVIEW",title,List.of());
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
        if (input.start()!=null && input.end()!=null && !input.start().isBefore(input.end()))
            throw new IllegalArgumentException("End must follow start");
        UUID id = UUID.randomUUID();
        if (db.update("""
            insert into rule_revision(firm_id,id,profile,author,source,extra,valid_from,valid_until) values (?,?,?,?,?,?,?,?) on conflict do nothing
            """,a.tenant(),id,input.profile(),a.user(),note(input.source()),input.extra(),input.start(),input.end())!=1)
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
            "findings",db.queryForList("""
                select packet_id,ordinal,page,category,reason,assignee from filing_finding
                where firm_id=? and matter_id=? order by packet_id,ordinal
                """,c.firm(),matter),
            "notes",db.queryForList("select kind,event_date::text,reference,actor from matter_note where firm_id=? and matter_id=? order by event_date,recorded",c.firm(),matter),
            "rules",db.queryForList("select id,source,extra,published,retired,valid_from,valid_until from rule_revision where firm_id=? and profile=? order by published desc",c.firm(),c.profile()));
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

    @GetMapping("/documents/{id}/pages/{number}")
    ResponseEntity<byte[]> preview(@RequestHeader("X-Firm") String code,@PathVariable UUID matter,
                                   @PathVariable UUID id,@PathVariable int number,Principal actor) {
        Context c=context(code,matter,actor);
        var row=file(c,id);
        byte[] bytes=original(row);
        if (number<1 || number>(int)row.get("pages")) throw new IllegalArgumentException("Page outside document");
        try (var pdf=org.apache.pdfbox.Loader.loadPDF(bytes);var output=new java.io.ByteArrayOutputStream()) {
            var box=pdf.getPage(number-1).getCropBox();
            float size=Math.max(box.getWidth(),box.getHeight());
            if (!Float.isFinite(size) || size<=0) throw new IllegalArgumentException("Invalid dimensions");
            var image=new org.apache.pdfbox.rendering.PDFRenderer(pdf).renderImage(number-1,Math.min(2f,1400f/size));
            javax.imageio.ImageIO.write(image,"png",output);
            scope.log(c.firm(),c.actor(),"PREVIEW_"+number,id);
            return ResponseEntity.ok().cacheControl(CacheControl.noStore()).contentType(MediaType.IMAGE_PNG)
                .body(output.toByteArray());
        } catch (IOException error) {
            throw new IllegalStateException("Preview unavailable");
        }
    }

    private String note(String value) {
        if (value == null || value.isBlank() || value.length() > 1000)
            throw new IllegalArgumentException("Record a reason of 1–1000 characters");
        return value.strip();
    }

    static String packetDigest(String manifest, byte[] pdf) {
        return Vault.digest((manifest + Vault.digest(pdf)).getBytes(StandardCharsets.UTF_8));
    }

    @PostMapping("/packets/{id}/findings/{ordinal}")
    Map<String,String> delegate(@RequestHeader("X-Firm") String code, Principal actor, @PathVariable UUID matter,
                                @PathVariable UUID id,@PathVariable int ordinal,@RequestBody Delegate input) {
        Context c=context(code,matter,actor);
        advocate(c);
        if (db.update("""
            update filing_finding set assignee=? where firm_id=? and matter_id=? and packet_id=? and ordinal=?
            and exists(select from assignment where firm_id=? and matter_id=? and subject=?)
            and not exists(select from packet where firm_id=? and matter_id=? and previous=? and stage<>'SUPERSEDED')
            """,input.subject(),c.firm(),matter,id,ordinal,c.firm(),matter,input.subject(),c.firm(),matter,id)!=1)
            throw new IllegalStateException("Choose an assigned user and an unresolved finding");
        scope.log(c.firm(),c.actor(),"DELEGATE_"+ordinal,id);
        return Map.of("subject",input.subject());
    }

    @PostMapping("/packets")
    ResponseEntity<Map<String, Object>> build(@RequestHeader("X-Firm") String code, @PathVariable UUID matter,
                                              Principal actor, @RequestBody Build input) {
        Context c = context(code, matter, actor);
        if ("PAUSED_REVIEW".equals(c.rules().release())) throw new IllegalStateException("Review rule dates before filing");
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
            int count=db.queryForObject("select count(*) from filing_finding where firm_id=? and matter_id=? and packet_id=?",
                Integer.class,c.firm(),matter,previous);
            if (count>1 && resolution.lines().filter(line->!line.isBlank()).count()!=count)
                throw new IllegalArgumentException("Give one resolution line per finding in order");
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
        var missing=new ArrayList<>(c.rules().checklist());
        missing.removeAll(kinds);
        if (!missing.isEmpty()) throw new IllegalStateException("Missing from master index on page 1: "+missing);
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
        if ("PAUSED_REVIEW".equals(c.rules().release())) throw new IllegalStateException("Review rule dates before filing");
        if (!tag.equals("\"" + p.get("digest") + "\"") || "SUPERSEDED".equals(stage)
                || !p.get("manifest").toString().startsWith(c.rules().release() + "|" + matter + "|" + c.version() + "\n"))
            throw new ResponseStatusException(HttpStatus.PRECONDITION_FAILED);
        if (action.equals("approve")) {
            if (!"REVIEW".equals(stage)) throw new IllegalStateException("Not in review");
            db.update("update packet set stage='APPROVED',advocate=?,review_note=? where id=? and matter_id=? and firm_id=?",
                c.actor(), note(decision == null ? null : decision.note()), id, matter, c.firm());
            stage = "APPROVED";
            billing.issue(c.firm(),matter,id,(String)p.get("manifest"));
        } else {
            if (!rehearsal || reviewer.isBlank() || !c.actor().equals(p.get("advocate")))
                throw new IllegalStateException("Only the approving advocate can use an enabled rehearsal");
            if (Set.of("QUEUED","RECEIVED","RETURNED","REGISTERED").contains(stage))
                return Map.of("stage",stage,"id",id);
            if (!"APPROVED".equals(stage)) throw new IllegalStateException("Approval required");
            billing.requireClear(c.firm(),matter,id);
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
                var findings=new ArrayList<Finding>();
                findings.add(new Finding(input.category()==null?"OTHER":input.category(),input.note(),input.page()));
                if (input.extra()!=null) findings.addAll(input.extra());
                if (findings.size()>20) throw new IllegalArgumentException("Use at most 20 findings");
                for (int i=0;i<findings.size();i++) {
                    var finding=findings.get(i);
                    if (finding==null || finding.page()<1 || finding.page()>pages || finding.category()==null ||
                            !Set.of("INDEX","PARTY","DOCUMENT","OTHER").contains(finding.category()))
                        throw new IllegalArgumentException("Check finding category and page");
                    db.update("""
                        insert into filing_finding(firm_id,matter_id,packet_id,ordinal,category,page,reason,assignee)
                        select firm_id,id,?,?,?,?,?,lead from matter where firm_id=? and id=?
                        """,id,i+1,finding.category(),finding.page(),note(finding.note()),tenant,matter);
                }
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
~~~~

## [services/filing-core/src/main/java/in/demo/filing/organisation/FirmErrors.java](../services/filing-core/src/main/java/in/demo/filing/organisation/FirmErrors.java)

- **9** · Include portal controllers in the existing advice so invalid input, hidden resources and conflicting writes use the same problem response format.

~~~~java
package in.demo.filing.organisation;

import java.util.NoSuchElementException;
import org.springframework.http.ProblemDetail;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

@RestControllerAdvice(assignableTypes = {FirmController.class, Matters.class, Filing.class, Dispatch.class, Finance.class, Intelligence.class, Portal.class})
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
~~~~

## [services/filing-core/src/main/java/in/demo/filing/organisation/LocalModel.java](../services/filing-core/src/main/java/in/demo/filing/organisation/LocalModel.java)

- **25-27** · Spring reads the feature flag at startup. The true default also preserves direct construction in worker tests.
- **29** · Fail before acquiring a slot or launching Python when inference is paused. Manual document handling remains separate.

~~~~java
package in.demo.filing.organisation;

import com.fasterxml.jackson.databind.*;
import java.io.*;
import java.util.*;
import java.util.concurrent.*;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

@Component
class LocalModel {
    static final String VERSION="local-en-v2";
    private final ObjectMapper mapper;
    private final String python;
    private final String script;
    private final Semaphore slots=new Semaphore(2);

    LocalModel(ObjectMapper mapper,@Value("${docket.python:python3}") String python,
               @Value("${docket.worker:../intelligence/worker.py}") String script) {
        this.mapper=mapper;
        this.python=python;
        this.script=script;
    }

    @Value("${docket.ai-enabled:true}")
    boolean enabled=true;

    JsonNode run(Object input) {
        if (!enabled) throw new IllegalStateException("Analysis paused. Use manual review.");
        if (!slots.tryAcquire()) throw new IllegalStateException("Analysis busy. Manual review remains available.");
        Process child=null;
        try {
            var builder=new ProcessBuilder(python,"-I",script).redirectError(ProcessBuilder.Redirect.DISCARD);
            var env=builder.environment();
            env.keySet().removeIf(k->!Set.of("PATH","Path","SYSTEMROOT","SystemRoot","TMPDIR","TMP","TEMP","LANG").contains(k));
            env.put("OMP_THREAD_LIMIT","1");
            env.put("OPENBLAS_NUM_THREADS","1");
            child=builder.start();
            Process process=child;
            FutureTask<JsonNode> task=new FutureTask<>(()->{
                try (var out=process.getOutputStream()) { mapper.writeValue(out,input); }
                try (var in=process.getInputStream()) {
                    byte[] bytes=in.readNBytes(2000001);
                    if (bytes.length>2000000 || process.waitFor()!=0) throw new IOException();
                    return mapper.readTree(bytes);
                }
            });
            Thread.startVirtualThread(task);
            return task.get(45,TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Analysis interrupted");
        } catch (IOException | ExecutionException | TimeoutException e) {
            throw new IllegalStateException("Local analysis unavailable. Check limits and worker setup or review manually.");
        } finally {
            if (child!=null && child.isAlive()) {
                child.descendants().forEach(ProcessHandle::destroyForcibly);
                child.destroyForcibly();
            }
            slots.release();
        }
    }
}
~~~~

## [services/filing-core/src/test/java/in/demo/filing/organisation/PortalTest.java](../services/filing-core/src/test/java/in/demo/filing/organisation/PortalTest.java)

- **1-14** · Bring in JUnit assertions, thread pools, Spring test setup, mock authentication and HTTP request builders. No network recipient is required.
- **15-21** · Disable the scheduler so tests choose exact delivery times. Import the existing synthetic scanner fixture and inject dependencies for database and queue tests.
- **22-31** · Create independent IDs and a fresh firm with an assigned advocate for every test. Derive paths from the actual case created by the fixture.
- **32-35** · Read through the real controller as a chosen test identity.
- **36-44** · Upload a real generated PDF and submit the same grant twice. The owner without advocate authority must be denied.
- **45-51** · Add a later revision, then assert the client sees one row and another user sees no purpose. Create an unrelated firm.
- **52-58** · Exercise the wrong firm and wrong recipient. Check no-store and compare the authorized bytes with the original revision.
- **59-65** · Require a correction reason, reject a subsequent conflicting reply, check staff visibility and record review and withdrawal.
- **66-72** · After revocation test read and reply denial. Advance queued work to test reminder cancellation while the issuer still receives a response notice.
- **73-76** · Set due times only for pending jobs inside the bound test firm. This avoids sleeping through backoff.
- **77-84** · Override delivery only in the test. Throw after SQL insertion so a surviving partial write would be observable.
- **85-92** · Drive three attempts, check for leakage each time and retrieve the dead job ID through the operations API.
- **93-100** · Deny client replay, allow owner replay and join competing drains so exceptions propagate back to JUnit.
- **101-105** · Expect one reminder and one recovered notice. Verify redaction and recipient-only read permission.
- **106-113** · Insert an expired fixture using the same valid revision. It must fail independently of the valid grant.
- **114-118** · Close and reopen through the versioned case API. A revoked grant must stay revoked.
- **119-124** · Pause a new request, deny access to operations, verify as owner and confirm the applicant gained no filing access.
- **125-131** · Deny a non-lead grant. Check explicit visibility, separation and removal.
- **132-136** · Force the AI switch off and verify the pause occurs before process creation.
- **137-143** · Compute today in the business timezone. Exercise yesterday, today and tomorrow as single-day windows.
- **144-153** · Publish with a different account. Only today's release is usable. The other two leave the desk readable but block assembly.

~~~~java
package in.demo.filing.organisation;

import java.util.*;
import java.util.concurrent.*;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.config.AutowireCapableBeanFactory;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;

@SpringBootTest(properties="docket.notifications=false")
@AutoConfigureMockMvc
@Import(FilingTest.Fixtures.class)
class PortalTest {
    @Autowired AutowireCapableBeanFactory factory;
    final FilingTest f=new FilingTest();
    @Autowired Notices notices;
    final String root="/v1/portal/";
    final UUID id=UUID.randomUUID();
    String matter, desk;

    @BeforeEach void setup() throws Exception {
        factory.autowireBean(f);
        f.setup();
        matter=f.url.split("/")[3];
        desk=root+"matter/"+matter+"/";
    }

    String inbox(String actor) throws Exception {
        return f.call(get(root+"inbox"),actor,f.code,null,200);
    }

    String issue() throws Exception {
        String doc=f.upload("PETITION",1);
        var grant=Map.of("id",id,"recipient","guest","document",doc,"hours",1,"purpose","Check dates");
        for (int i=0;i<2;i++) f.call(post(desk+"shares"),"lawyer",f.code,grant,204);
        f.call(post(desk+"shares"),"owner",f.code,grant,404);
        return doc;
    }

    @Test void pinnedRevisionAndReview() throws Exception {
        String doc=issue();
        f.upload("PETITION",2);
        String pdf=root+id+"/pdf";
        assertEquals(1,f.json.readTree(inbox("guest")).get("shares").size());
        assertFalse(inbox("other").contains("Check dates"));
        f.firm(f.code+"b");
        f.call(get(pdf),"guest",f.code+"b",null,404);
        f.call(get(pdf),"other",f.code,null,404);
        var response=f.http.perform(get(pdf).with(user("guest")).header("X-Firm",f.code)).andReturn().getResponse();
        assertTrue(response.getHeader("Cache-Control").contains("no-store"));
        assertArrayEquals(f.http.perform(get(f.url+"/documents/"+doc).with(user("owner")).header("X-Firm",f.code))
            .andReturn().getResponse().getContentAsByteArray(),response.getContentAsByteArray());
        String reply=root+id+"/reply";
        f.call(post(reply),"guest",f.code,Map.of("decision","CORRECT"),400);
        f.call(post(reply),"guest",f.code,Map.of("decision","CORRECT","comment","Wrong date"),204);
        f.call(post(reply),"guest",f.code,Map.of("decision","CONFIRM"),409);
        assertTrue(f.call(get(desk.substring(0,desk.length()-1)),"lawyer",f.code,null,200).contains("Wrong date"));
        f.call(post(desk+id+"/review"),"lawyer",f.code,null,204);
        f.call(post(desk+id+"/revoke"),"lawyer",f.code,null,204);
        f.call(get(pdf),"guest",f.code,null,404);
        f.call(post(reply),"guest",f.code,Map.of("decision","CONFIRM"),404);
        due();
        notices.drain(f.code);
        assertFalse(inbox("guest").contains("REMINDER"));
        assertTrue(inbox("lawyer").contains("RESPONSE"));
    }

    void due() {
        f.tx.executeWithoutResult(s->f.db.update("update notice_job set due=now() where firm_id=? and state='PENDING'",f.scope.bind(f.code)));
    }

    @Test void rollbackReplayAndCompetingWorkers() throws Exception {
        issue();
        Notices broken=new Notices(f.scope,f.db,f.tx) {
            @Override void deliver(UUID tenant,Map<String,Object> job) {
                super.deliver(tenant,job);
                if ("SHARED".equals(job.get("kind"))) throw new IllegalStateException();
            }
        };
        for (int i=0;i<3;i++) {
            due();
            broken.drain(f.code);
            assertFalse(inbox("guest").contains("SHARED"));
        }
        String ops=f.call(get(root+"operations"),"owner",f.code,null,200);
        String job=f.json.readTree(ops).get("dead").get(0).get("id").asText();
        f.call(post(root+"replay/"+job),"guest",f.code,null,404);
        f.call(post(root+"replay/"+job),"owner",f.code,null,204);
        try (var pool=Executors.newFixedThreadPool(2)) {
            var first=pool.submit(()->notices.drain(f.code));
            notices.drain(f.code);
            first.get();
        }
        var feed=f.json.readTree(inbox("guest")).get("notices");
        assertEquals(2,feed.size());
        assertFalse(feed.toString().contains("Check dates"));
        f.call(post(root+"read/"+job),"other",f.code,null,404);
        f.call(post(root+"read/"+job),"guest",f.code,null,204);
    }

    @Test void expiryAndReopening() throws Exception {
        String doc=issue();
        UUID expired=UUID.randomUUID();
        f.tx.executeWithoutResult(s->f.db.update("""
            insert into client_share(firm_id,id,matter_id,document_id,issuer,recipient,purpose,hours,expires)
            values (?,?,?,?,'lawyer','guest','Expired',1,now()-interval '1 minute')
            """,f.scope.bind(f.code),expired,UUID.fromString(matter),UUID.fromString(doc)));
        f.call(get(root+expired+"/pdf"),"guest",f.code,null,404);
        f.call(put(f.cases+"/"+matter),"owner",f.code,Map.of("status","CLOSED","version",1),200);
        f.call(put(f.cases+"/"+matter),"owner",f.code,Map.of("status","OPEN","version",2),200);
        f.call(get(root+id+"/pdf"),"guest",f.code,null,404);
    }

    @Test void intakeAndExplicitPortfolio() throws Exception {
        f.call(post(root+"intake"),"guest",f.code,Map.of("id",id,"category","NEW","summary","Example"),204);
        assertTrue(inbox("guest").contains("UNVERIFIED"));
        f.call(get(root+"operations"),"guest",f.code,null,404);
        f.call(post(root+"intake/"+id+"/verify"),"owner",f.code,null,204);
        f.call(get(f.url),"guest",f.code,null,404);
        var grant=Map.of("department","Tax","subject","lawyer");
        f.call(post(desk+"portfolio/grant"),"lawyer",f.code,grant,404);
        f.call(post(desk+"portfolio/grant"),"owner",f.code,grant,204);
        assertTrue(inbox("lawyer").contains("Tax"));
        assertFalse(inbox("guest").contains("Tax"));
        f.call(post(desk+"portfolio/remove"),"owner",f.code,grant,204);
        assertFalse(inbox("lawyer").contains("Tax"));
        LocalModel paused=new LocalModel(f.json,"python3","unused");
        paused.enabled=false;
        assertTrue(assertThrows(IllegalStateException.class,()->paused.run(Map.of())).getMessage().contains("paused"));
    }

    @Test void halfOpenRuleWindow() throws Exception {
        var today=java.time.LocalDate.now(java.time.ZoneId.of("Asia/Kolkata"));
        var rules=f.url+"/rules";
        for (int offset:new int[]{-1,0,1}) {
            var start=today.plusDays(offset);
            var proposal=Map.of("profile","telangana-writ-demo","source","Example","start",start,"end",start.plusDays(1));
            String revision=f.id(f.call(post(rules),"owner",f.code,proposal,200));
            f.call(post(rules+"/"+revision+"/publish"),"lawyer",f.code,null,200);
            String release=f.json.readTree(f.call(get(f.url),"lawyer",f.code,null,200)).get("release").asText();
            if (offset==0) assertTrue(release.contains(revision));
            else {
                assertEquals("PAUSED_REVIEW",release);
                f.call(post(f.url+"/packets"),"owner",f.code,Map.of("order",List.of()),409);
            }
        }
    }
}
~~~~

## [tests/membership.py](../tests/membership.py)

- **104-107** · Create a third independent browser session and select the same firm without accepting team membership. Open the portal using Enter.
- **108-113** · Submit synthetic intake and wait for the pending state. An independent owner verifies it. The client observes the result through polling.
- **114-119** · As advocate select one revision and enter the separate account ID and purpose. Wait for the actual scheduler and inbox refresh.
- **120-126** · Translate the controls, enlarge the client panel and compare its scroll and client widths in both languages. Restore English.
- **127-129** · Observe an actual browser download and check the PDF signature. Java tests separately compare complete bytes.
- **130-135** · Choose correction, supply a reason, send the reply, review as staff, wait for acknowledgement and withdraw access.
- **136-138** · Wait until the client has no active grants, close the independent context and report the completed journey.

~~~~python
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
            if os.getenv("TEST_AI"):
                pdf.drawString(60, 690, "Petitioner: Mira Sen")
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
        if os.getenv("TEST_AI"):
            guest = signup()
            client = guest.get_by_text("Your user ID").inner_text().split()[-1]
            guest.get_by_label("Firm code").fill(firm)
            guest.get_by_text("Client portal", exact=True).press("Enter")
            guest.get_by_label("2. Brief summary").fill("Test only")
            guest.get_by_text("3. Request verification").click()
            guest.get_by_text("NEW · UNVERIFIED").wait_for()
            a.get_by_text("Administrator · intake and notification jobs").click()
            a.get_by_text("Verify demo intake").click()
            guest.get_by_text("NEW · VERIFIED").wait_for()
            c.get_by_text("Share a revision and review replies").click()
            c.get_by_label("Exact revision").select_option(label="PETITION.pdf v1")
            c.get_by_label("Verified client account ID").fill(client)
            c.get_by_label("Sharing purpose").fill("Check date")
            c.get_by_text("Share selected PDF").click()
            guest.get_by_text("SHARED ·").wait_for(timeout=25000)
            guest.get_by_text("తెలుగు", exact=True).click()
            guest.get_by_text("పత్రాన్ని డౌన్‌లోడ్ చేయండి").wait_for()
            for language in ("English", "తెలుగు"):
                guest.locator(".portal").first.evaluate("e=>e.style.zoom='200%'")
                assert guest.locator(".portal").first.evaluate("e=>e.scrollWidth<=e.clientWidth+1")
                guest.get_by_text(language, exact=True).click()
            guest.get_by_text("English", exact=True).click()
            with guest.expect_download() as event:
                guest.get_by_text("Download revision").click()
            assert event.value.path().read_bytes().startswith(b"%PDF")
            guest.get_by_label("Decision", exact=True).select_option("CORRECT")
            guest.get_by_label("Note required").fill("Review the date")
            guest.get_by_text("Send final response").click()
            c.get_by_text("Mark reviewed", exact=True).click()
            guest.get_by_text("CORRECT · Reviewed").wait_for()
            c.get_by_text("Revoke share", exact=True).click()
            guest.get_by_text("No active shares").wait_for()
            guest.close()
            print("Intake, bilingual portal, scheduled delivery, revision, reply and revoke OK")
            preview = c.get_by_text("Preview pages", exact=True).first
            preview.press("Enter")
            c.locator(".filing img").first.wait_for()
            c.get_by_text("Close preview", exact=True).first.press("Enter")
            c.get_by_text("Document intelligence", exact=True).click()
            c.get_by_text("Analyze document", exact=True).click()
            c.get_by_text("Apply Mira Sen to selected party").click(timeout=60000)
            c.get_by_text("ACCEPT · Example Client").wait_for()
            c.get_by_label("Search analyzed pages").fill("claimant")
            c.get_by_text("Find evidence").click()
            c.get_by_text("#p1 · similarity").wait_for(timeout=60000)
            c.get_by_label("Search exercise instructions").check()
            c.get_by_label("Search analyzed pages").fill("waiver approval")
            c.get_by_text("Find evidence").click()
            c.get_by_text("According to D5-waiver").wait_for(timeout=60000)
            print("PASS local analysis, review, synonym search and grounded answer")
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
        if os.getenv("TEST_FINANCE"):
            c.get_by_text("Invoice and refunds", exact=True).click()
            c.get_by_text("View invoice", exact=True).click()
            c.get_by_text("Request payment", exact=True).click()
            c.get_by_text("PAY · PENDING").wait_for()
            a.get_by_text("Finance and support desk", exact=True).click()
            a.get_by_text("Refresh finance desk", exact=True).click()
            a.get_by_label("Simulation reference").fill("TEST-PAY")
            a.get_by_label("Reported paise").fill("50499")
            a.get_by_label("Reported outcome").select_option("SETTLED")
            a.get_by_text("Record simulation", exact=True).click()
            a.get_by_text("PAY · UNKNOWN").wait_for()
            a.get_by_label("Reported paise").fill("50500")
            a.get_by_label("Reported outcome").select_option("SETTLED")
            a.get_by_text("Record lookup", exact=True).click()
            a.get_by_text("PAY · SETTLED").wait_for()
            c.get_by_text("View invoice", exact=True).click()
            c.get_by_text("PAY · SETTLED").wait_for()
            print("PASS payment, mismatch and lookup")
        owner = a.get_by_text("Your user ID").inner_text().split()[-1]
        c.get_by_text("Dispatch approved packets").click()
        c.get_by_label("Target account ID").fill(owner)
        c.get_by_label("Instructions", exact=True).fill("Review synthetic notice")
        c.get_by_text("Assign one delivery").click()
        c.get_by_text("ELECTRONIC · ASSIGNED").wait_for()
        a.get_by_text("Refresh my inbox").click()
        with a.expect_download() as assigned:
            a.get_by_text("Download assigned PDF").click()
        assert assigned.value.path().read_bytes() == download.value.path().read_bytes()
        a.get_by_label("Proof reference or reason").fill("Exercise receipt")
        a.get_by_label("Optional searchable proof PDF").set_input_files(
            {"name": "proof.pdf", "mimeType": "application/pdf", "buffer": buffer.getvalue()}
        )
        a.get_by_text("Record action").click()
        a.get_by_text("Download assigned PDF").wait_for(state="detached")
        c.get_by_text("Track assignments").click()
        c.get_by_text("ELECTRONIC · ACK").wait_for()
        with c.expect_download() as proof:
            c.get_by_text("Download proof 1").click()
        assert proof.value.path().read_bytes() == buffer.getvalue()
        print("PASS assignment, exact download, receipt, proof and tracking")
        if os.getenv("TEST_FINANCE"):
            c.get_by_label("Refund paise").fill("40000")
            c.get_by_text("Reserve refund", exact=True).click()
            c.get_by_text("REFUND · PENDING").wait_for()
            a.get_by_text("Refresh finance desk", exact=True).click()
            a.get_by_text("Approve REFUND", exact=True).click()
            a.get_by_label("Simulation reference").fill("TEST-REFUND")
            a.get_by_label("Reported paise").fill("40000")
            a.get_by_label("Reported outcome").select_option("SETTLED")
            a.get_by_text("Record simulation", exact=True).click()
            a.get_by_text("REFUND · SETTLED").wait_for()
            a.get_by_text("Dr CLIENT_FUNDS · Cr CASH · 40000 paise", exact=True).wait_for()
            assert a.evaluate("document.documentElement.scrollWidth<=innerWidth")
            a.get_by_label("Full exercise statement").fill("TEST-PAY INR 50500\nTEST-REFUND INR -40000")
            a.get_by_text("Compare statement").click()
            a.get_by_text("TEST-REFUND · MATCH").wait_for()
            a.get_by_text("TEST-PAY · MATCH").wait_for()
            print("PASS partial refund, reversal, statement and mobile layout")
    if os.getenv("TEST_AI") and os.getenv("TEST_FILING"):
        a.get_by_text("Load cases", exact=True).click()
        a.get_by_text("OPEN · v2", exact=False).wait_for()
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
~~~~
