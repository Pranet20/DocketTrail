# Day 5 implementation reader

[Exercise, decisions and limits](Day-5.md) · [Earlier code](Day-4-source.md)

Each changed source, configuration and test file appears in full. Notes use one-based line numbers. Lines that form one statement or decision share an explanation. Empty lines separate blocks. Closing delimiters finish the corresponding scope. Earlier guides explain unchanged lines.

## [services/filing-core/src/main/resources/db/migration/V5__finance.sql](../services/filing-core/src/main/resources/db/migration/V5__finance.sql)

- **1–5** · Give every invoice a random UUID under a firm and retain exact case and packet keys. A later revision receives its own quote.
- **6–9** · Keep base and page rate in bounded integer paise. Require a positive page count. PostgreSQL computes and stores the total, so no browser can provide a different arithmetic result.
- **10–14** · Use database time. Composite primary and foreign keys enforce tenant ownership. The second unique key prevents two invoices for one packet.
- **15–20** · An order has an idempotency UUID and a parent invoice. Constrain kind and component separately and require a positive amount.
- **21–25** · Store requester and optional reviewer. A reviewer cannot be the requester. Restrict lifecycle values, record creation time and identify the order within the tenant.
- **26–29** · Require an invoice in the same firm and require a component precisely when refunding. Payment and waiver must use TOTAL.
- **30–32** · The partial unique index excludes failed or declined requests, so a replacement may be opened. Refunds have their own component lookup index.
- **33–40** · A separate event records the operator, transaction reference, reported currency and outcome. The event UUID identifies a delivery of information. The order UUID identifies the business request.
- **41–46** · Keep reported paise and interpreted state separately for mismatch investigation. Tie the record to an order and prevent duplicate event IDs.
- **47–48** · Restrict final references and final outcomes per order. Multiple UNKNOWN observations may precede a single final observation.
- **49–54** · Store both sides of a posting in the same row. Distinct account names and one positive amount keep the two sides balanced.
- **55–58** · Timestamp each posting and allow only one posting per order. A refund has a separate order, preserving the original debit.
- **59–67** · Tie a support ticket to a specific dispatch revision. Restrict input to fixed categories to avoid leaking free text. One revision gets one ticket.
- **68–76** · Bind one bounded PDF and digest to an actual event. The composite key also prevents attachment substitution by a second insert.
- **77–85** · Iterate only over the six new tables. Quote identifiers with %I. Enable and force row-level security. Compare the current tenant setting to each firm ID. A missing setting matches no rows.
- **86–89** · Runtime privileges allow appending. Restrict updates to order decisions and ticket resolution. The desk needs a tenant-scoped audit read, further filtered in Java.
- **90** · Add a nullable remaining-inventory snapshot. The reader handles old events without inventing a migration history.

```sql
CREATE TABLE invoice (
    firm_id uuid,
    id uuid DEFAULT gen_random_uuid(),
    matter_id uuid NOT NULL,
    packet_id uuid NOT NULL,
    base bigint NOT NULL CHECK (base BETWEEN 0 AND 1000000000),
    pages int NOT NULL CHECK (pages BETWEEN 1 AND 20000),
    rate bigint NOT NULL CHECK (rate BETWEEN 0 AND 1000000),
    total bigint GENERATED ALWAYS AS (base+pages*rate) STORED,
    issued timestamptz NOT NULL DEFAULT clock_timestamp(),
    PRIMARY KEY(firm_id,id),
    UNIQUE(firm_id,matter_id,packet_id),
    FOREIGN KEY(firm_id,matter_id,packet_id) REFERENCES packet(firm_id,matter_id,id)
);
CREATE TABLE money_order (
    firm_id uuid,
    id uuid,
    invoice_id uuid NOT NULL,
    kind text NOT NULL CHECK (kind IN ('PAY','REFUND','WAIVER')),
    component text NOT NULL CHECK (component IN ('BASE','PAGES','TOTAL')),
    amount bigint NOT NULL CHECK (amount>0),
    requester text NOT NULL,
    reviewer text CHECK (reviewer<>requester),
    state text NOT NULL CHECK (state IN ('PENDING','APPROVED','UNKNOWN','SETTLED','DECLINED','FAILED')),
    created timestamptz NOT NULL DEFAULT clock_timestamp(),
    PRIMARY KEY(firm_id,id),
    FOREIGN KEY(firm_id,invoice_id) REFERENCES invoice(firm_id,id),
    CHECK ((kind='REFUND')=(component<>'TOTAL'))
);
CREATE UNIQUE INDEX one_payment ON money_order(firm_id,invoice_id)
    WHERE kind<>'REFUND' AND state NOT IN ('DECLINED','FAILED');
CREATE INDEX refund_lookup ON money_order(firm_id,invoice_id,component);
CREATE TABLE money_event (
    firm_id uuid,
    id uuid,
    order_id uuid NOT NULL,
    actor text NOT NULL,
    outcome text NOT NULL,
    reference varchar(100) NOT NULL,
    currency varchar(8) NOT NULL,
    reported bigint NOT NULL,
    result text NOT NULL,
    recorded timestamptz NOT NULL DEFAULT clock_timestamp(),
    PRIMARY KEY(firm_id,id),
    FOREIGN KEY(firm_id,order_id) REFERENCES money_order(firm_id,id)
);
CREATE UNIQUE INDEX final_reference ON money_event(firm_id,reference) WHERE result IN ('SETTLED','FAILED');
CREATE UNIQUE INDEX one_final ON money_event(firm_id,order_id) WHERE result IN ('SETTLED','FAILED');
CREATE TABLE journal (
    firm_id uuid,
    order_id uuid,
    debit text NOT NULL CHECK (debit IN ('CASH','CLIENT_FUNDS')),
    credit text NOT NULL CHECK (credit IN ('CASH','CLIENT_FUNDS') AND debit<>credit),
    paise bigint NOT NULL CHECK (paise>0),
    posted timestamptz NOT NULL DEFAULT clock_timestamp(),
    PRIMARY KEY(firm_id,order_id),
    FOREIGN KEY(firm_id,order_id) REFERENCES money_order(firm_id,id)
);
CREATE TABLE job_ticket (
    firm_id uuid,
    job uuid,
    revision int,
    category text NOT NULL CHECK (category IN ('ACCESS','INVENTORY','DELIVERY')),
    resolved boolean NOT NULL DEFAULT false,
    PRIMARY KEY(firm_id,job,revision),
    FOREIGN KEY(firm_id,job,revision) REFERENCES dispatch_event(firm_id,job,revision)
);
CREATE TABLE delivery_proof (
    firm_id uuid,
    job uuid,
    revision int,
    digest char(64) NOT NULL,
    pdf bytea NOT NULL CHECK (octet_length(pdf) BETWEEN 1 AND 1000000),
    PRIMARY KEY(firm_id,job,revision),
    FOREIGN KEY(firm_id,job,revision) REFERENCES dispatch_event(firm_id,job,revision)
);
DO $$
DECLARE t text;
BEGIN
    FOREACH t IN ARRAY ARRAY['invoice','money_order','money_event','journal','job_ticket','delivery_proof'] LOOP
        EXECUTE format('ALTER TABLE %I ENABLE ROW LEVEL SECURITY',t);
        EXECUTE format('ALTER TABLE %I FORCE ROW LEVEL SECURITY',t);
        EXECUTE format('CREATE POLICY tenant ON %I USING (firm_id=nullif(current_setting(''docket.firm'',true),'''')::uuid)',t);
    END LOOP;
END $$;
GRANT SELECT,INSERT ON invoice,money_event,journal,money_order,job_ticket,delivery_proof TO docket_app;
GRANT UPDATE(state,reviewer) ON money_order TO docket_app;
GRANT UPDATE(resolved) ON job_ticket TO docket_app;
GRANT SELECT ON audit_event TO docket_app;
ALTER TABLE dispatch_event ADD COLUMN remaining varchar(500);
```

## [services/filing-core/src/main/java/in/demo/filing/organisation/Billing.java](../services/filing-core/src/main/java/in/demo/filing/organisation/Billing.java)

- **1–7** · Use the existing organisation package. Import UUID and collections, Spring property injection, JDBC, component discovery and transaction control.
- **9–11** · Register a shared component and require an existing transaction. This ensures approval and invoice creation share one commit and tenant binding.
- **12–14** · Keep one JDBC dependency and two immutable rate inputs. Long represents whole paise with room for page multiplication.
- **16–23** · Inject the two exercise rates with zero defaults. Reject negative or excessive settings at startup. Match the database bounds. Assign only after validation.
- **25–27** · Take the trusted assembly manifest. Strip the trailing newline, locate the final page range and read its end page. The index starts at page one. This depends on the current manifest format and must change alongside the assembler.
- **28–32** · Insert a rate snapshot with bound arguments. On an exact packet collision preserve the first invoice, including its original tariff.
- **34–35** · Start one shared invoice projection including packet state. Reuse it for reads, requests and dispatch checks so balance formulas stay consistent.
- **36–39** · Sum only settled payments, approved waivers, settled refunds and active refund reservations in their respective columns. COALESCE maps an empty group to zero and the bigint cast gives Java a Long.
- **40–44** · Join the exact tenant packet. A left join keeps zero-order invoices visible. Filter by firm before grouping, leaving room for narrower predicates.
- **46–50** · Load the packet under the same tenant and case. Refuse unapproved or stale stages before calculating eligibility.
- **51–52** · Ensure pre-migration approvals have a quote and retrieve the single invoice summary.
- **53–57** · Subtract reserved and refunded amounts from the paid or waived value. Require equality with the invoice. An exception rolls the enclosing dispatch transaction back.

```java
package in.demo.filing.organisation;

import java.util.*;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.*;

@Component
@Transactional(propagation=Propagation.MANDATORY)
class Billing {
    private final JdbcTemplate db;
    private final long base;
    private final long rate;

    Billing(JdbcTemplate db, @Value("${docket.demo-base:0}") long base,
            @Value("${docket.demo-page:0}") long rate) {
        if (base<0 || base>1000000000 || rate<0 || rate>1000000)
            throw new IllegalArgumentException("Invalid exercise rates in paise");
        this.db = db;
        this.base = base;
        this.rate = rate;
    }

    void issue(UUID firm, UUID matter, UUID packet, String manifest) {
        String last = manifest.stripTrailing();
        int pages = Integer.parseInt(last.substring(last.lastIndexOf(" pp. ")+5).split(" ")[0].split("-")[1]);
        db.update("""
            insert into invoice(firm_id,matter_id,packet_id,base,pages,rate)
            values (?,?,?,?,?,?) on conflict (firm_id,matter_id,packet_id) do nothing
            """,firm,matter,packet,base,pages,rate);
    }

    static final String SUMMARY = """
        select i.*,p.stage,
          coalesce(sum(o.amount) filter(where o.kind='PAY' and o.state='SETTLED'),0)::bigint paid,
          coalesce(sum(o.amount) filter(where o.kind='WAIVER' and o.state='APPROVED'),0)::bigint waived,
          coalesce(sum(o.amount) filter(where o.kind='REFUND' and o.state='SETTLED'),0)::bigint refunded,
          coalesce(sum(o.amount) filter(where o.kind='REFUND' and o.state in ('PENDING','APPROVED','UNKNOWN')),0)::bigint reserved
        from invoice i join packet p on (p.firm_id,p.matter_id,p.id)=(i.firm_id,i.matter_id,i.packet_id)
        left join money_order o on o.firm_id=i.firm_id and o.invoice_id=i.id
        where i.firm_id=?
        """;
    static final String GROUP = " group by i.firm_id,i.id,p.stage ";

    void requireClear(UUID firm, UUID matter, UUID packet) {
        var p = db.queryForList("select manifest,stage from packet where firm_id=? and matter_id=? and id=?",
            firm,matter,packet).stream().findFirst().orElseThrow();
        if (!Set.of("APPROVED","QUEUED","RECEIVED","REGISTERED").contains(p.get("stage")))
            throw new IllegalStateException("Approval required");
        issue(firm,matter,packet,(String)p.get("manifest"));
        var bill = db.queryForMap(SUMMARY+" and i.matter_id=? and i.packet_id=?"+GROUP,firm,matter,packet);
        if ((long)bill.get("paid")+(long)bill.get("waived")-(long)bill.get("reserved")
                -(long)bill.get("refunded")!=(long)bill.get("total"))
            throw new IllegalStateException("Resolve the invoice before dispatch");
    }
}
```

## [services/filing-core/src/main/java/in/demo/filing/organisation/Finance.java](../services/filing-core/src/main/java/in/demo/filing/organisation/Finance.java)

- **1–8** · Use the application's package, authenticated Principal, collection and UUID types, bound SQL, transaction boundary and Spring MVC annotations.
- **9–12** · Publish JSON routes under /v1/finance. The transaction proxy holds the existing firm lock until all writes and audit entries complete.
- **13–15** · Request describes a proposed order. Report represents one observation. Ticket contains only a revision and category. The authenticated user is never accepted in JSON.
- **16–21** · Declare final dependencies for queries, tenant control, firm locking, roles, matter assignment and shared pricing.
- **23–30** · Spring selects the sole constructor. Store each collaborator once so all operations use the same services as filing and dispatch.
- **32–38** · Resolve and lock the firm. Check owner or administrator membership and archive status. Bind the tenant only after verification. Managers need no document access to reconcile.
- **40–45** · Require current membership, advocate role and assignment to the requested case before invoice access. Return the verified tenant.
- **47–49** · Use parameterized SQL and translate missing rows through the controller advice. Callers supply unique predicates.
- **51–56** · POST supports lazy invoice creation for legacy approvals. Match all keys and reject a packet without recorded approval.
- **57–62** · Issue idempotently, fetch totals and expose only the order fields needed by the advocate. The order list follows creation time.
- **64–68** · Use matter and invoice path variables, then fetch that exact aggregate after authorizing. The firm lock is already held.
- **69–71** · Reject missing request ID, unsupported kind, absent component and zero or negative paise before insertion.
- **72–79** · Compare every normalized business field against any existing request under this key. Return the ID on exact replay. Reject a changed amount, component, invoice, requester or kind.
- **80–85** · Resolve the refund cap from the original invoice. BASE uses the fixed fee. PAGES uses total minus base. TOTAL is invalid for a component refund.
- **86–92** · Add up settled, pending, approved and uncertain refunds. Declined and failed orders release capacity. A waiver provides no refundable cash. Compare before writing while the lock is held.
- **93–95** · For payment or waiver, require a current approved packet and the entire quoted total. This blocks partial payments and arbitrary client pricing.
- **96–103** · Create one pending order using bound values. A uniqueness conflict yields 409. Audit only a successful insert and return its key.
- **105–109** · Restrict the decision route to approve or decline. Require a manager and compute the next state from the URL.
- **110–117** · Update exactly one pending waiver or refund. The SQL checks requester inequality in the same statement. A second decision fails. Log the decision and return JSON.
- **119–123** · Distinguish the initial report from a later lookup. Capture the current manager identity on the server.
- **124–127** · Validate event UUID, constrained reference, currency shape, nonnegative amount and outcome. A well-formed foreign currency is retained as a discrepancy.
- **128–136** · Load an order independently of its requester. A replay must match the original actor, order, amount, reference, currency and outcome. Return its earlier interpretation without another credit.
- **137–140** · Lookup requires UNKNOWN. An initial payment needs PENDING. An initial refund needs APPROVED. A waiver never has a settlement report.
- **141–145** · Enforce the same transaction reference across lookups and prevent one reference being reused for another order in this firm.
- **146** · Feed only exact INR and amount matches into the requested outcome. Otherwise preserve UNKNOWN, even for a reported success.
- **147–151** · Append what the operator supplied alongside the computed result, then update the current order state in the same transaction.
- **152–155** · Post only a final settlement. Receive into CASH against CLIENT_FUNDS. Reverse the pair for a refund. The database enforces one pair per order.
- **156–158** · Record the decision in the audit stream and return the computed state. A successful HTTP response may still contain UNKNOWN.
- **160–166** · The manager desk collects invoices, order states, reports and journal rows in reverse time order. Queries exclude affidavit text and PDF bytes.
- **167–169** · Group by accounting direction and return the aggregate as text so a large sum avoids JavaScript numeric rounding.
- **170–173** · Return only recent matching audit metadata. Limit the result to 100 rows and exclude notes.
- **174–181** · Find the earliest usable successor per return. Count missing successors, then compute the median elapsed seconds for linked corrections. Null times do not create zero-duration observations.
- **182–183** · Include a minimal support projection with no case narrative.
- **184–193** · Opening and resolving have separate permissions. Validate a fixed issue type, lock a live firm and bind its tenant for the assigned worker.
- **194–204** · Insert from a real assignment and its latest event. Match actor, revision, packet eligibility, expiry, active state and vendor permission. A duplicate or inaccessible row changes nothing.
- **205–211** · Only a manager may mark an unresolved ticket resolved. Require one changed row and log the action without copying proof text.
- **213–218** · A statement row uses signed paise. Restrict comparison to managers and cap input size.
- **219–224** · Build a sorted reference map from settled journal entries only. Debit cash produces a positive statement entry and credit cash produces a negative one.
- **225–229** · Validate every statement row. Reject missing fields and duplicate keys to prevent a second row silently overwriting a result.
- **230–233** · Remove a matched internal reference. Report external-only, exact INR match or disagreement. No posting changes occur.
- **234–238** · Unconsumed ledger keys are missing from the statement. Record the audit event and return the comparison map.

```java
package in.demo.filing.organisation;

import java.security.Principal;
import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/v1/finance")
@Transactional
class Finance {
    record Request(UUID id, String kind, String component, Long amount) {}
    record Report(UUID id, String reference, String currency, Long amount, String outcome) {}
    record Ticket(int revision, String category) {}
    private final JdbcTemplate db;
    private final Scope scope;
    private final FirmService firms;
    private final Team team;
    private final Matters cases;
    private final Billing billing;

    Finance(JdbcTemplate db, Scope scope, FirmService firms, Team team, Matters cases, Billing billing) {
        this.db=db;
        this.scope=scope;
        this.firms=firms;
        this.team=team;
        this.cases=cases;
        this.billing=billing;
    }

    private UUID manager(String code, Principal actor) {
        var firm=firms.get(code);
        var role=team.role(firm,actor.getName());
        if (firm.archived() || !(role==Team.Role.OWNER || role==Team.Role.ADMIN))
            throw new NoSuchElementException("Finance review unavailable");
        return scope.bind(code);
    }

    private UUID advocate(String code, Principal actor, UUID matter) {
        var a=cases.access(code,actor);
        if (team.role(a.firm(),a.user())!=Team.Role.ADVOCATE) throw new NoSuchElementException("Advocate required");
        cases.detail(a,matter);
        return a.tenant();
    }

    private Map<String,Object> one(String sql,Object... args) {
        return db.queryForList(sql,args).stream().findFirst().orElseThrow();
    }

    @PostMapping("/matter/{matter}/invoice/{packet}")
    Map<String,?> invoice(@RequestHeader("X-Firm") String code, Principal actor,
                          @PathVariable UUID matter, @PathVariable UUID packet) {
        UUID firm=advocate(code,actor,matter);
        var p=one("select manifest,advocate from packet where firm_id=? and matter_id=? and id=?",firm,matter,packet);
        if (p.get("advocate")==null) throw new IllegalStateException("Approval required");
        billing.issue(firm,matter,packet,(String)p.get("manifest"));
        var bill=one(Billing.SUMMARY+" and i.matter_id=? and i.packet_id=?"+Billing.GROUP,firm,matter,packet);
        return Map.of("invoice",bill,"orders",db.queryForList("""
            select id,kind,component,amount,state from money_order where firm_id=? and invoice_id=? order by created
            """,firm,bill.get("id")));
    }

    @PostMapping("/matter/{matter}/orders/{invoice}")
    Map<String,UUID> request(@RequestHeader("X-Firm") String code, Principal actor,
                             @PathVariable UUID matter, @PathVariable UUID invoice, @RequestBody Request r) {
        UUID firm=advocate(code,actor,matter);
        var bill=one(Billing.SUMMARY+" and i.matter_id=? and i.id=?"+Billing.GROUP,firm,matter,invoice);
        if (r.id()==null || r.kind()==null || !Set.of("PAY","WAIVER","REFUND").contains(r.kind())
                || r.amount()==null || r.amount()<=0 || r.component()==null)
            throw new IllegalArgumentException("Use a positive number of paise and an order ID");
        var replay=db.queryForList("""
            select invoice_id=? and requester=? and kind=? and component=? and amount=?
            from money_order where firm_id=? and id=?
            """,Boolean.class,invoice,actor.getName(),r.kind(),r.component(),r.amount(),firm,r.id());
        if (!replay.isEmpty()) {
            if (!replay.get(0)) throw new IllegalStateException("Conflicting order ID");
            return Map.of("id",r.id());
        }
        if ("REFUND".equals(r.kind())) {
            long limit=switch(r.component()) {
                case "BASE" -> (long)bill.get("base");
                case "PAGES" -> (long)bill.get("total")-(long)bill.get("base");
                default -> throw new IllegalArgumentException("Select a refundable component");
            };
            long used=db.queryForObject("""
                select coalesce(sum(amount),0) from money_order where firm_id=? and invoice_id=?
                and component=? and kind='REFUND' and state not in ('DECLINED','FAILED')
                """,Long.class,firm,invoice,r.component());
            if ((long)bill.get("paid")==0 || r.amount()>limit-used)
                throw new IllegalStateException("Insufficient refundable balance");
        } else if (!"TOTAL".equals(r.component()) || !r.amount().equals(bill.get("total"))
                   || !"APPROVED".equals(bill.get("stage"))) {
            throw new IllegalStateException("Only the full current approved quote can be requested");
        }
        if (db.update("""
            insert into money_order(firm_id,id,invoice_id,kind,component,amount,requester,state)
            values (?,?,?,?,?,?,?,'PENDING') on conflict do nothing
            """,firm,r.id(),invoice,r.kind(),r.component(),r.amount(),actor.getName())!=1)
            throw new IllegalStateException("Resolve the current order first");
        scope.log(firm,actor.getName(),"REQUEST_"+r.kind(),r.id());
        return Map.of("id",r.id());
    }

    @PostMapping("/orders/{id}/{action:approve|decline}")
    Map<String,String> decide(@RequestHeader("X-Firm") String code, Principal actor,
                              @PathVariable UUID id, @PathVariable String action) {
        UUID firm=manager(code,actor);
        String state=action.equals("approve")?"APPROVED":"DECLINED";
        if (db.update("""
            update money_order set reviewer=?,state=? where firm_id=? and id=? and requester<>?
            and state='PENDING' and kind in ('REFUND','WAIVER')
            """,actor.getName(),state,firm,id,actor.getName())!=1)
            throw new IllegalStateException("Independent review of a pending request required");
        scope.log(firm,actor.getName(),state,id);
        return Map.of("state",state);
    }

    @PostMapping("/orders/{id}/{action:report|lookup}")
    Map<String,String> reconcile(@RequestHeader("X-Firm") String code, Principal actor, @PathVariable UUID id,
                                 @PathVariable String action, @RequestBody Report r) {
        UUID firm=manager(code,actor);
        String user=actor.getName();
        if (r.id()==null || r.reference()==null || !r.reference().matches("[A-Za-z0-9_-]{1,100}")
                || r.currency()==null || !r.currency().matches("[A-Z]{3}") || r.amount()==null || r.amount()<0
                || r.outcome()==null || !Set.of("SETTLED","FAILED","UNKNOWN").contains(r.outcome()))
            throw new IllegalArgumentException("Supply event UUID, reference, currency, paise and outcome");
        var order=one("select * from money_order where firm_id=? and id=? and requester<>?",firm,id,user);
        var prior=db.queryForList("select * from money_event where firm_id=? and id=?",firm,r.id());
        if (!prior.isEmpty()) {
            var e=prior.get(0);
            if (!id.equals(e.get("order_id")) || !user.equals(e.get("actor")) || !r.reference().equals(e.get("reference"))
                    || !r.currency().equals(e.get("currency")) || !r.amount().equals(e.get("reported"))
                    || !r.outcome().equals(e.get("outcome"))) throw new IllegalStateException("Conflicting event ID");
            return Map.of("state",(String)e.get("result"));
        }
        boolean refund="REFUND".equals(order.get("kind"));
        String expected=action.equals("lookup")?"UNKNOWN":refund?"APPROVED":"PENDING";
        if ("WAIVER".equals(order.get("kind")) || !expected.equals(order.get("state")))
            throw new IllegalStateException("Check review status or use lookup for an unknown outcome");
        if (Boolean.TRUE.equals(db.queryForObject("""
            select exists(select from money_event where firm_id=? and
              ((reference=? and order_id<>?) or (order_id=? and reference<>?)))
            """,Boolean.class,firm,r.reference(),id,id,r.reference())))
            throw new IllegalStateException("Reference already bound to a different transaction");
        String result="INR".equals(r.currency()) && r.amount().equals(order.get("amount"))?r.outcome():"UNKNOWN";
        db.update("""
            insert into money_event(firm_id,id,order_id,actor,outcome,reference,currency,reported,result)
            values (?,?,?,?,?,?,?,?,?)
            """,firm,r.id(),id,user,r.outcome(),r.reference(),r.currency(),r.amount(),result);
        db.update("update money_order set state=? where firm_id=? and id=?",result,firm,id);
        if ("SETTLED".equals(result)) {
            db.update("insert into journal(firm_id,order_id,debit,credit,paise) values (?,?,?,?,?)",
                firm,id,refund?"CLIENT_FUNDS":"CASH",refund?"CASH":"CLIENT_FUNDS",r.amount());
        }
        scope.log(firm,user,"DEMO_"+result,id);
        return Map.of("state",result);
    }

    @GetMapping("/desk")
    Map<String,?> desk(@RequestHeader("X-Firm") String code, Principal actor) {
        UUID firm=manager(code,actor);
        return Map.of("invoices",db.queryForList(Billing.SUMMARY+Billing.GROUP+" order by issued desc",firm),
            "orders",db.queryForList("select * from money_order where firm_id=? order by created desc",firm),
            "events",db.queryForList("select * from money_event where firm_id=? order by recorded desc",firm),
            "journal",db.queryForList("select * from journal where firm_id=? order by posted desc",firm),
            "balances",db.queryForList("""
                select debit,credit,sum(paise)::text as paise from journal where firm_id=? group by debit,credit
                """,firm),
            "audit",db.queryForList("""
                select actor,action,object_id,occurred_at from audit_event where firm_id=? and
                action ~ '^(REQUEST_|DEMO_|APPROVED$|DECLINED$|TICKET_)' order by occurred_at desc limit 100
                """,firm),
            "corrections",db.queryForMap("""
                select count(*) filter(where n.created is null) as open_returns,
                  percentile_cont(0.5) within group(order by extract(epoch from n.created-p.returned_at)) as median_seconds
                from packet p left join lateral
                (select min(created) created from packet where firm_id=p.firm_id and matter_id=p.matter_id
                 and previous=p.id and stage<>'SUPERSEDED') n on true where p.firm_id=? and p.stage='RETURNED'
                """,firm),
            "tickets",db.queryForList("select job,revision,category,resolved from job_ticket where firm_id=?",firm));
    }

    @PostMapping("/tickets/{job}/{action:open|resolve}")
    Map<String,String> ticket(@RequestHeader("X-Firm") String code, Principal actor, @PathVariable UUID job,
                              @PathVariable String action, @RequestBody Ticket t) {
        boolean open=action.equals("open");
        UUID firm;
        if (open) {
            if (t.category()==null || !Set.of("ACCESS","INVENTORY","DELIVERY").contains(t.category()))
                throw new IllegalArgumentException("Select a support category");
            if (firms.get(code).archived()) throw new NoSuchElementException("Inactive workspace");
            firm=scope.bind(code);
            if (db.update("""
                insert into job_ticket(firm_id,job,revision,category)
                select d.firm_id,d.id,e.revision,? from dispatch d join dispatch_event e
                on e.firm_id=d.firm_id and e.job=d.id where d.firm_id=? and d.id=? and d.recipient=?
                and e.revision=? and e.revision=(select max(revision) from dispatch_event where firm_id=d.firm_id and job=d.id)
                and exists(select from packet p where p.firm_id=d.firm_id and p.matter_id=d.matter_id and p.id=d.packet_id and p.stage not in ('SUPERSEDED','RETURNED')) and d.expires>clock_timestamp() and e.action in ('ASSIGNED','RETRY','PICKUP','PARTIAL')
                and (d.kind='ELECTRONIC' or exists(select from vendor where firm_id=d.firm_id and subject=d.recipient
                    and kind=d.kind and active)) on conflict do nothing
                """,t.category(),firm,job,actor.getName(),t.revision())!=1)
                throw new IllegalStateException("Unavailable or duplicate ticket");
        } else {
            firm=manager(code,actor);
            if (db.update("update job_ticket set resolved=true where firm_id=? and job=? and revision=? and not resolved",
                    firm,job,t.revision())!=1) throw new IllegalStateException("No open ticket");
        }
        scope.log(firm,actor.getName(),"TICKET_"+action,job);
        return Map.of("action",action);
    }

    record Line(String reference, String currency, Long signedPaise) {}

    @PostMapping("/compare")
    Map<String,String> compare(@RequestHeader("X-Firm") String code, Principal actor, @RequestBody List<Line> lines) {
        UUID firm=manager(code,actor);
        if (lines.size()>1000) throw new IllegalArgumentException("Maximum 1000 statement rows");
        var expected=new TreeMap<String,Long>();
        db.query("""
            select e.reference,case when j.debit='CASH' then j.paise else -j.paise end as amount
            from journal j join money_event e using(firm_id,order_id)
            where j.firm_id=? and e.result='SETTLED'
            """,rs->{ expected.put(rs.getString(1),rs.getLong(2)); },firm);
        var results=new TreeMap<String,String>();
        for (Line line:lines) {
            if (line==null || line.reference()==null || !line.reference().matches("[A-Za-z0-9_-]{1,100}")
                    || results.containsKey(line.reference()) || line.signedPaise()==null || line.currency()==null)
                throw new IllegalArgumentException("Check statement fields and duplicate references");
            Long amount=expected.remove(line.reference());
            results.put(line.reference(),amount==null?"EXTERNAL_ONLY":
                ("INR".equals(line.currency()) && amount.equals(line.signedPaise())?"MATCH":"MISMATCH"));
        }
        expected.keySet().forEach(ref->results.put(ref,"LEDGER_ONLY"));
        scope.log(firm,actor.getName(),"DEMO_COMPARE",firm);
        return results;
    }
}
```

## [services/filing-core/src/main/java/in/demo/filing/organisation/Dispatch.java](../services/filing-core/src/main/java/in/demo/filing/organisation/Dispatch.java)

- **22–32** · Add Billing and Vault to the existing constructor. One supplies the shared balance check, the other reuses the scanner.
- **107** · Gate only new assignments. Replaying the original request cannot create another job after a refund.
- **118, 123–125** · Initialise remaining inventory to the full manifest. Store a snapshot in the same append-only row as each transition and proof reference.
- **131, 137, 140, 144** · Select the latest remaining IDs, falling back to original tags for legacy events. Keep a partial handoff active and show the worker what remains.
- **153–155** · Project a digest for the exact event when evidence exists. The history response stays small and the PDF requires a separate authorized download.
- **196, 204** · A partial handoff still means custody. Permit another partial handoff or completion only after pickup.
- **215–220** · Normalize tags. A partial delivery must be a nonempty proper subset of items currently held. Previously transferred IDs cannot be repeated.
- **221–225** · Remove transferred tags and keep sorted order. For closure verify all original IDs. For other handoffs verify exactly the remaining IDs.
- **226–230** · Empty the snapshot when the runner relinquishes the remaining goods. Append the next revision and its proof reference atomically.
- **233–238** · Bind multipart JSON and file fields. Call the normal event handler inside the same outer transaction. If inspection fails, no transition survives. Bound the upload to one million bytes.
- **239–245** · Read the file, require a clean scanner result and static searchable PDF checks, then store its digest and bytes against the newly appended event.
- **246–250** · Translate unreadable PDFs into a validation exception for rollback. Successful uploads return the normal event result.
- **252–258** · Resolve the job to its matter and check the current advocate assignment before reading file bytes.
- **259–265** · Look up the exact revision, verify its checksum, audit access and send a fixed-name no-store PDF attachment.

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
    private final Billing billing;
    private final Vault vault;

    Dispatch(Vault vault, Billing billing, JdbcTemplate db, Scope scope, FirmService firms, Team team, Matters cases) {
        this.db = db;
        this.scope = scope;
        this.firms = firms;
        this.team = team;
        this.cases = cases;
        this.billing = billing;
        this.vault = vault;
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
            billing.requireClear(a.tenant(),matter,j.packet());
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
            append(a.tenant(),j.id(),actor,0,"ASSIGNED","Initial assignment",items);
        } else if (!prior.get(0)) throw new IllegalStateException("Request ID already used");
        return Map.of("id",j.id());
    }

    private void append(UUID firm, UUID id, Principal actor, int revision, String action, String proof, String remaining) {
        db.update("insert into dispatch_event(firm_id,job,revision,actor,action,proof,remaining) values (?,?,?,?,?,?,?)",
            firm,id,revision,actor.getName(),action,required(proof,300),remaining);
        scope.log(firm,actor.getName(),"dispatch."+action,id);
    }

    private static final String JOBS = """
        select d.id,d.matter_id,d.packet_id,d.recipient,d.kind,d.instructions,d.inventory,d.expires,
            e.action,e.revision,p.digest,coalesce(e.remaining,d.inventory) as remaining,
            (d.expires>clock_timestamp() and m.status='OPEN' and p.stage not in ('RETURNED','SUPERSEDED')
            and (d.kind='ELECTRONIC' or coalesce(v.active,false))) as available
        from dispatch d join packet p on (p.firm_id,p.matter_id,p.id)=(d.firm_id,d.matter_id,d.packet_id)
        join matter m on (m.firm_id,m.id)=(d.firm_id,d.matter_id)
        left join vendor v on (v.firm_id,v.subject,v.kind)=(d.firm_id,d.recipient,d.kind)
        cross join lateral (select action,revision,remaining from dispatch_event where firm_id=d.firm_id and job=d.id
            order by revision desc limit 1) e where d.firm_id=?
        """;
    private static final String ACTIVE = " where available and action in ('ASSIGNED','RETRY','PICKUP','PARTIAL')";

    @GetMapping("/inbox")
    List<?> inbox(@RequestHeader("X-Firm") String code, Principal actor) {
        return db.queryForList("select id,kind,instructions,inventory,remaining,expires,action,revision,digest from ("
            + JOBS + " and d.recipient=?) q" + ACTIVE + " order by expires",bind(code,actor,false),actor.getName());
    }

    @GetMapping("/matter/{matter}")
    Map<String,?> track(@RequestHeader("X-Firm") String code, Principal actor, @PathVariable UUID matter) {
        var a = advocate(code,actor,matter);
        return Map.of("jobs",db.queryForList(JOBS+" and d.matter_id=? order by d.expires",a.tenant(),matter),
            "history",db.queryForList("""
                select job,revision,actor,action,proof,recorded,remaining,
                    (select digest from delivery_proof where firm_id=e.firm_id and job=e.job and revision=e.revision) as evidence
                from dispatch_event e join dispatch d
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
        boolean carrying = Set.of("PICKUP","PARTIAL").contains(state);
        if (worker) {
            if (!available || !(pending || carrying)) throw new NoSuchElementException("Assignment unavailable");
        } else advocate(code,actor,(UUID) row.get("matter_id"));
        if (!Objects.equals(change.revision(),row.get("revision"))) throw new IllegalStateException("Refresh job");
        boolean allowed = worker ? switch (kind) {
            case "ELECTRONIC" -> Set.of("ACK","BOUNCE").contains(action);
            case "PROCESS" -> Set.of("REPORT","FAIL").contains(action);
            case "PHYSICAL" -> pending ? action.equals("PICKUP") : Set.of("HANDOFF","RETURN","PARTIAL").contains(action);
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
        String remaining=(String)row.get("remaining");
        if (kind.equals("PHYSICAL") && !action.equals("REVOKE")) {
            String items=inventory(change.inventory());
            if (action.equals("PARTIAL")) {
                var tags=new TreeSet<>(List.of(remaining.split(",")));
                if (items.isEmpty() || !tags.containsAll(List.of(items.split(","))) || remaining.equals(items))
                    throw new IllegalStateException("Hand off a proper subset of outstanding items");
                tags.removeAll(List.of(items.split(",")));
                remaining=String.join(",",tags);
            } else {
                if (!items.equals(action.equals("CLOSE") ? row.get("inventory") : remaining))
                    throw new IllegalStateException("Reconcile every outstanding item first");
                if (carrying) remaining="";
            }
        }
        append(firm,id,actor,change.revision()+1,action,change.proof(),remaining);
        return Map.of("action",action);
    }

    @PostMapping(value="/{id}/evidence",consumes=MediaType.MULTIPART_FORM_DATA_VALUE)
    Map<String,String> attach(@RequestHeader("X-Firm") String code, Principal actor, @PathVariable UUID id,
                              @RequestPart Event change, @RequestPart org.springframework.web.multipart.MultipartFile file) {
        var result=event(code,actor,id,change);
        if (file.isEmpty() || file.getSize()>1000000) throw new IllegalArgumentException("Use a PDF up to 1 MB");
        try {
            byte[] bytes=file.getBytes();
            if (!"CLEAN".equals(vault.scan(bytes))) throw new IllegalStateException("Evidence scan unavailable or failed");
            if (!Papers.inspect(bytes).searchable()) throw new IllegalArgumentException("Use a searchable static PDF");
            db.update("insert into delivery_proof(firm_id,job,revision,digest,pdf) values (?,?,?,?,?)",
                scope.bind(code),id,change.revision()+1,Vault.digest(bytes),bytes);
        } catch (java.io.IOException error) {
            throw new IllegalArgumentException("Unreadable proof PDF");
        }
        return result;
    }

    @GetMapping("/{id}/evidence/{revision}")
    ResponseEntity<byte[]> proof(@RequestHeader("X-Firm") String code, Principal actor, @PathVariable UUID id,
                                 @PathVariable int revision) {
        UUID firm=bind(code,actor,false);
        UUID matter=db.queryForList("select matter_id from dispatch where firm_id=? and id=?",UUID.class,firm,id)
            .stream().findFirst().orElseThrow();
        advocate(code,actor,matter);
        var row=db.queryForList("select digest,pdf from delivery_proof where firm_id=? and job=? and revision=?",
            firm,id,revision).stream().findFirst().orElseThrow();
        byte[] bytes=(byte[])row.get("pdf");
        if (!Vault.digest(bytes).equals(row.get("digest"))) throw new IllegalStateException("Proof checksum mismatch");
        scope.log(firm,actor.getName(),"dispatch.proof",id);
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).contentType(MediaType.APPLICATION_PDF)
            .header("Content-Disposition","attachment; filename=proof.pdf").body(bytes);
    }
}
```

## [services/filing-core/src/main/java/in/demo/filing/organisation/Filing.java](../services/filing-core/src/main/java/in/demo/filing/organisation/Filing.java)

- **24, 32, 36** · Inject the shared Billing component. Both filing and dispatch use the same invoice rules.
- **362** · Create the invoice as part of advocate approval. A failed invoice also rolls back the approval.
- **365, 369** · Update the rehearsal error text and gate new queue entries on a clear invoice. Older successful replays still return their recorded stage.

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

## [services/filing-core/src/main/java/in/demo/filing/organisation/FirmErrors.java](../services/filing-core/src/main/java/in/demo/filing/organisation/FirmErrors.java)

- **9** · Include Finance in the existing exception advice. Malformed business inputs, hidden resources and conflicting operations receive consistent HTTP errors.

```java
package in.demo.filing.organisation;

import java.util.NoSuchElementException;
import org.springframework.http.ProblemDetail;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

@RestControllerAdvice(assignableTypes = {FirmController.class, Matters.class, Filing.class, Dispatch.class, Finance.class})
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

## [services/filing-core/src/main/resources/application.properties](../services/filing-core/src/main/resources/application.properties)

- **9** · Disable Jackson conversion of decimal numbers into integer fields application-wide. Otherwise a fractional paise input could silently be truncated. Fractional revisions and other integer fields also fail.

```properties
server.address=127.0.0.1

spring.datasource.url=${DOCKET_URL:jdbc:postgresql://127.0.0.1:5432/docket}
spring.datasource.username=docket_app
spring.datasource.password=${DOCKET_PASSWORD}
spring.flyway.user=${DOCKET_MIGRATOR}
spring.flyway.password=${DOCKET_MIGRATOR_PASSWORD}
spring.datasource.hikari.maximum-pool-size=6
spring.jackson.deserialization.accept-float-as-int=false
```

## [apps/web/src/Finance.tsx](../apps/web/src/Finance.tsx)

- **1–3** · Import state for rendering, a ref for retry keys and the existing CSRF-aware HTTP helper.
- **4–6** · Type the immutable invoice amounts, summary and order lifecycle fields. Amounts stay in paise.
- **7–12** · Describe the manager projection, including nullable correction time, tickets and redacted audit entries. Keep aggregate sums as strings.
- **13–15** · A matter and packet select the advocate view. Format INR in Indian grouping only at display time.
- **16–23** · Store response data, busy state, status, comparison and the pending request key. Set the tenant header and API prefix once per render.
- **25–29** · Clear an old comparison when refreshing. Disable duplicate clicks while the request is in progress.
- **30–36** · Bind the retry UUID to the path and submitted fields. Preserve it until a successful write. Decisions and tickets do not need a generated order ID.
- **37–45** · Request the specific invoice or manager projection. Refresh the screen from server state. Report errors and always release the fieldset.
- **47–51** · Label the exercise and keep the two account views distinct. Load on demand.
- **52–56** · Render each invoice under a stable key. A pending, successful or uncertain payment or waiver occupies the single full-payment slot.
- **57–61** · Display issue time, packet, price components and balances. A zero quote has no payment control.
- **62–65** · For a current unoccupied positive quote, use its exact server total for PAY or WAIVER. Both are validated again on the server.
- **66–75** · Offer refund reservation while some paid amount remains. Read the selected component and whole paise. An over-limit component is rejected by the server.
- **76–83** · Derive each order path, whether lookup is required and the original reference. Key the form by current state so a transition resets inputs.
- **84–87** · Present independent approve and decline actions for pending waivers and refunds only on the manager desk.
- **88–94** · Offer a report for a pending payment, approved refund or unknown transaction. Send INR, entered amount and selected outcome to the correct operation.
- **95–101** · Keep the original reference read-only during lookup. Default to UNKNOWN to avoid recording a success accidentally.
- **102–106** · Show gross postings by direction, individual debit and credit pairs, references and interpreted report results.
- **107–115** · Prevent page navigation and parse a full statement by lines and whitespace. Reject extra tokens, noninteger amounts and unsafe numbers through server validation of invalid rows.
- **116–122** · Reset comparison, submit JSON and expose the result or a validation message. The server performs the accounting comparison.
- **123–127** · Label the input with the expected format and render each comparison state by reference.
- **128–134** · Display open returns, median or unavailable, permission-checked ticket resolution and a collapsible audit history.
- **135–139** · Close the fieldset and announce status changes to assistive technology.

```tsx
import { useRef, useState } from "react";
import { request } from "./Firms";

type Bill = { id:string; packet_id:string; base:number; pages:number; rate:number; total:number;
  paid:number; waived:number; refunded:number; reserved:number; issued:string; stage:string };
type Order = { id:string; invoice_id?:string; component:string; kind:string; state:string; amount:number };
type Desk = { invoices:Bill[]; orders:Order[]; events:{order_id:string;reference:string;result:string;reported:number;currency:string}[];
  journal:{order_id:string;debit:string;credit:string;paise:number;posted:string}[];
  balances:{debit:string;credit:string;paise:string}[];
  corrections:{open_returns:number;median_seconds:number|null};
  tickets:{job:string;revision:number;category:string;resolved:boolean}[];
  audit:{actor:string;action:string;object_id:string;occurred_at:string}[] };
type Props = {code:string;csrf:string;matter?:string;packet?:string};
const money = (n:number) => new Intl.NumberFormat("en-IN",{style:"currency",currency:"INR"}).format(n/100);

export function Finance({code,csrf,matter,packet}:Props) {
  const [data,setData]=useState<Desk>();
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
      if (path) {
        const key=JSON.stringify([path,body]);
        if (pending.current.key!==key) pending.current={key,id:crypto.randomUUID()};
        const payload=body && !path.startsWith("tickets/") ? {...body,id:pending.current.id} : body;
        await request(root+path,"POST",payload,csrf,headers);
        pending.current.key="";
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
          {!matter && o.kind!=="PAY" && o.state==="PENDING" && <>
            <button onClick={()=>void refresh(path+"approve")}>Approve {o.kind}</button>
            <button onClick={()=>void refresh(path+"decline")}>Decline {o.kind}</button>
          </>}
          {!matter && (lookup || (o.kind==="PAY" && o.state==="PENDING") ||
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
        <p>Open returns {data.corrections.open_returns} · Median correction time in seconds {data.corrections.median_seconds ?? "unavailable"}</p>
        {data.tickets.map(t=><p key={t.job+t.revision}>{t.job} · {t.category} · {t.resolved?"Resolved":
          <button onClick={()=>void refresh("tickets/"+t.job+"/resolve",{revision:t.revision})}>Resolve ticket</button>}</p>)}
        <details><summary>Recent audit metadata</summary>
          {data.audit.map((a,i)=><p key={i}>{a.occurred_at} · {a.actor} · {a.action} · {a.object_id}</p>)}
        </details>
      </>}
    </fieldset>
    <p role="status">{message}</p>
  </details>;
}
```

## [apps/web/src/Dispatch.tsx](../apps/web/src/Dispatch.tsx)

- **5, 7** · Add the remaining inventory and optional evidence digest to typed responses.
- **15, 22** · Treat PARTIAL as ongoing custody. Offer workers handoff, partial delivery or return and supervisors recovery.
- **44, 50** · Route proof and packet downloads through the existing binary path with distinct filenames.
- **56–60** · Send multipart requests directly so the browser constructs the boundary. Include CSRF and workspace headers. Allow time for scanning. Retain the JSON helper for ordinary requests.
- **124–135** · Render outstanding tags and the closure rule. A recipient can submit only the current job revision and a predefined category. Disable controls until the request finishes.
- **138–139** · Display remaining tags in history. Offer an advocate a proof download only for an event with recorded evidence.
- **142–151** · Separate the file from form values. Serialize the event as a JSON Blob beside the PDF when supplied. Otherwise use the existing event endpoint.
- **156** · Label the optional document picker and show its size limit. Server inspection still determines acceptance.

```tsx
import { useRef, useState } from "react";
import { request } from "./Firms";

type Props = { code: string; csrf: string; matter?: string; packets?: { id: string; stage: string }[] };
type Job = { remaining:string; id: string; kind: string; instructions: string; inventory: string; expires: string;
  action: string; revision: number; recipient?: string; available?: boolean; digest: string };
type Entry = { evidence?:string; remaining?:string; job: string; action: string; actor: string; proof: string; recorded: string; revision: number };
type Vendor = { subject: string; kind: string; label: string; active: boolean };
type Reminder = { matter_id: string; id: string; returned_at: string | null };

function choices(j: Job, supervisor: boolean) {
  if (!supervisor) {
    if (j.kind === "ELECTRONIC") return ["ACK","BOUNCE"];
    if (j.kind === "PROCESS") return ["REPORT","FAIL"];
    return ["PICKUP","PARTIAL"].includes(j.action) ? ["HANDOFF","PARTIAL","RETURN"] : ["PICKUP"];
  }
  const retry = j.available ? ["RETRY"] : [];
  switch (j.action) {
    case "ASSIGNED": case "RETRY": return ["REVOKE"];
    case "FAIL": case "BOUNCE": return [...retry,"REVOKE"];
    case "REPORT": return [...retry,"REVIEWED"];
    case "PARTIAL": case "PICKUP": return ["RECOVER"];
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
      if (path.endsWith("/copy") || path.includes("/evidence/")) {
        const result = await fetch(root+path,{headers,signal:AbortSignal.timeout(30000)});
        if (!result.ok || !result.headers.get("content-type")?.includes("application/pdf"))
          throw new Error("Copy unavailable. Refresh your inbox.");
        const a = document.createElement("a");
        a.href = URL.createObjectURL(await result.blob());
        a.download = path.endsWith("/copy") ? "simulation.pdf" : "proof.pdf";
        a.click();
        setTimeout(() => URL.revokeObjectURL(a.href),30000);
        return;
      }
      if (body) {
        if (body instanceof FormData) {
          const response=await fetch(root+path,{method:"POST",body,headers:{...headers,"X-CSRF-TOKEN":csrf},
            signal:AbortSignal.timeout(90000)});
          if (!response.ok) throw new Error("Check evidence, scanner and current job revision.");
        } else await request(root+path,"POST",body,csrf,headers);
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
        {j.kind==="PHYSICAL" && <p>Outstanding IDs · {j.remaining || "None"} · CLOSE requires the original list.</p>}
        {!matter && <form onSubmit={e=>{
          e.preventDefault();
          setBusy(true);
          void request("/v1/finance/tickets/"+j.id+"/open","POST",
            {category:new FormData(e.currentTarget).get("category"),revision:j.revision},csrf,headers)
            .then(()=>setMessage("Ticket opened.")).catch(()=>setMessage("Check ticket or assignment status."))
            .finally(()=>setBusy(false));
        }}>
          <label>Issue category<select name="category"><option>ACCESS</option><option>INVENTORY</option><option>DELIVERY</option></select></label>
          <button>Open support ticket</button>
        </form>}
        {!matter && <button onClick={() => void run(j.id+"/copy")}>Download assigned PDF</button>}
        {history.filter(h => h.job === j.id).map(h => <p key={h.revision}>
          {h.recorded} · {h.actor} · {h.action} · {h.proof} · {h.remaining}
          {h.evidence && <button onClick={()=>void run(j.id+"/evidence/"+h.revision)}>Download proof {h.revision}</button>}</p>)}
        {!!choices(j,!!matter).length && <form onSubmit={e => {
          e.preventDefault();
          const fields=new FormData(e.currentTarget);
          const file=fields.get("file");
          fields.delete("file");
          const change={...Object.fromEntries(fields),revision:j.revision};
          if (file instanceof File && file.name) {
            const body=new FormData();
            body.append("file",file);
            body.append("change",new Blob([JSON.stringify(change)],{type:"application/json"}));
            void run(j.id+"/evidence",body);
          } else void run(j.id+"/events",change);
        }}>
          <label>Operation<select name="action">{choices(j,!!matter).map(a => <option key={a}>{a}</option>)}</select></label>
          <label>Proof reference or reason<input name="proof" required maxLength={300} /></label>
          {j.kind === "PHYSICAL" && <label>Verified item IDs<input name="inventory" /></label>}
          <label>Optional searchable proof PDF · 1 MB maximum<input type="file" name="file" accept=".pdf" /></label>
          <button>Record action</button>
        </form>}
      </section>)}
    </fieldset>
    <p role="status">{message}</p>
  </details>;
}
```

## [apps/web/src/Filing.tsx](../apps/web/src/Filing.tsx)

- **1, 170, 177** · Import Finance, mount the invoice view inside advocate packet details after review, and remove the outdated zero-fee wording from the queue button. The server validates the approval.

```tsx
import { Finance } from "./Finance";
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
```

## [apps/web/src/Workspace.tsx](../apps/web/src/Workspace.tsx)

- **1, 74** · Mount the manager desk for the selected firm. Key the component by firm so React discards previous financial state when the code changes. The endpoint enforces authorization.

```tsx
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
    {code && <Finance key={"finance"+code} code={code} csrf={me.csrf} />}
    {code && <Dispatch key={"inbox"+code} code={code} csrf={me.csrf} />}
    {code && <Cases key={code} code={code} {...me} />}
  </section>;
}
```

## [services/filing-core/src/test/java/in/demo/filing/organisation/FinanceTest.java](../services/filing-core/src/test/java/in/demo/filing/organisation/FinanceTest.java)

- **1–13** · Import the test framework, MockMvc builders, CSRF helpers, assertions, concurrency tools and Spring injection API.
- **14–18** · Start a separate application context with a ₹500 base and ₹1.25 per page. Import the test-only scanner fixture. Production beans stay unchanged.
- **19–25** · Reuse the existing filing journey as test setup. Store route strings and the approval digest for assertions.
- **26–32** · Inject test dependencies into the helper, create two roles and prepare an approved packet. Extract matter and packet IDs from the actual result.
- **33–37** · Check the four-page total is 50500 and derive order and rehearsal routes from real responses.
- **39–45** · Generate a new order ID, send a request and repeat successes with the same ID to exercise replay handling.
- **47–54** · Construct independent report IDs and queue the exact reviewed revision using its quoted digest.
- **55–63** · Use a second tenant and an unauthorized reader, submit fractional paise and a wrong total, then initiate a correct payment.
- **64–70** · Deny self-reporting and a different firm. An incorrect amount must yield UNKNOWN and block filing, assignment and a second payment.
- **71–81** · Reject an incorrect operation and changed reference. Replay the successful lookup twice. Verify queueing succeeds and only one journal row exists. Exclude affidavit details.
- **82–93** · Try self-approval, decline a waiver, observe a blocked queue, then independently approve another waiver. A waiver has no refundable cash.
- **94–103** · Create a delivery, reject an outsider and a duplicate ticket, resolve as manager and verify no journal posting.
- **104–114** · Settle the original charge. Synchronize two worker threads before they send separate 40000-paise refund reservations.
- **115–122** · Require one HTTP 200 and one 409, then locate the successful refund order. This tests the actual PostgreSQL lock.
- **123–130** · Deny settlement before approval and a reused payment reference. Hold an unknown refund against capacity. Repeat final lookup to test idempotency.
- **131–139** · Reserve the remaining base and page capacity separately. Block dispatch. Verify the reversed journal direction, two postings and exact reserved and refunded amounts.
- **140–150** · Treat the wrong currency as UNKNOWN. Resolve failure, open a replacement payment and settle an independently approved refund.
- **151–158** · Construct positive payment and negative refund statement lines. Deny the wrong role and duplicate references. Assert both correct matches.
- **159–166** · Compare a changed amount, omitted refund and extra reference to distinguish all three discrepancy types.

```java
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

@SpringBootTest(properties={"docket.demo-base=50000","docket.demo-page=125","docket.zero-fee-rehearsal=true","docket.reviewer=registry"})
@AutoConfigureMockMvc
@Import(FilingTest.Fixtures.class)
class FinanceTest {
    @Autowired AutowireCapableBeanFactory factory;
    final FilingTest f=new FilingTest();
    final String root="/v1/finance/";
    String orders;
    String bill;
    String tag;

    @BeforeEach
    void setup() throws Exception {
        factory.autowireBean(f);
        f.setup();
        f.approvePacket();
        String path=root+"matter/"+f.url.split("/")[3]+"/";
        bill=path+"invoice/"+f.packet;
        String data=f.call(post(bill),"lawyer",f.code,null,200);
        assertEquals(50500,f.json.readTree(data).at("/invoice/total").asInt());
        orders=path+"orders/"+f.json.readTree(data).at("/invoice/id").asText();
        tag=f.json.readTree(f.call(get(f.url),"lawyer",f.code,null,200)).at("/packets/0/digest").toString();
    }

    String request(String kind,String component,int amount,int status) throws Exception {
        String id=UUID.randomUUID().toString();
        var input=Map.of("id",id,"kind",kind,"component",component,"amount",amount);
        f.call(post(orders),"lawyer",f.code,input,status);
        if (status==200) f.call(post(orders),"lawyer",f.code,input,200);
        return root+"orders/"+id;
    }

    Map<String,Object> report(int amount,String ref,String outcome) {
        return Map.of("id",UUID.randomUUID(),"amount",amount,"currency","INR","reference",ref,"outcome",outcome);
    }

    void queue(int status) throws Exception {
        f.call(post(f.url+"/packets/"+f.packet+"/rehearse").header("If-Match",tag),"lawyer",f.code,null,status);
    }

    @Test
    void mismatchLookupReplayAndIsolation() throws Exception {
        f.firm(f.code+"b");
        f.call(post(bill),"lawyer",f.code+"b",null,404);
        f.call(get(root+"desk"),"lawyer",f.code,null,404);
        f.call(post(orders),"lawyer",f.code,Map.of("id",UUID.randomUUID(),"kind","PAY","component","TOTAL","amount",50500.2),400);
        request("PAY","TOTAL",40000,409);
        String pay=request("PAY","TOTAL",50500,200);
        var mismatch=report(50499,"ref1","SETTLED");
        f.call(post(pay+"/report"),"lawyer",f.code,mismatch,404);
        f.call(post(pay+"/report"),"owner",f.code+"b",mismatch,404);
        assertTrue(f.call(post(pay+"/report"),"owner",f.code,mismatch,200).contains("UNKNOWN"));
        queue(409);
        f.call(post(f.jobs),"lawyer",f.code,Map.of("id",UUID.randomUUID(),"packet",f.packet,"kind","ELECTRONIC",
            "recipient","guest","instructions","Review"),409);
        request("PAY","TOTAL",50500,409);
        var settled=report(50500,"ref1","SETTLED");
        f.call(post(pay+"/report"),"owner",f.code,settled,409);
        f.call(post(pay+"/lookup"),"owner",f.code,report(50500,"wrong","SETTLED"),409);
        for(int i=0;i<2;i++) f.call(post(pay+"/lookup"),"owner",f.code,settled,200);
        queue(200);
        var desk=f.json.readTree(f.call(get(root+"desk"),"owner",f.code,null,200));
        assertEquals(1,desk.get("journal").size());
        assertEquals(50500,desk.at("/journal/0/paise").asInt());
        assertFalse(desk.toString().contains("AFFIDAVIT"));
    }

    @Test
    void waiverAndTickets() throws Exception {
        String first=request("WAIVER","TOTAL",50500,200);
        f.call(post(first+"/approve"),"lawyer",f.code,null,404);
        f.call(post(first+"/decline"),"owner",f.code,null,200);
        queue(409);
        String next=request("WAIVER","TOTAL",50500,200);
        f.call(post(next+"/approve"),"owner",f.code,null,200);
        queue(200);
        request("REFUND","BASE",1,409);
        String job=f.assign("ELECTRONIC","guest");
        String ticket=root+"tickets/"+job.substring(job.lastIndexOf('/')+1);
        var issue=Map.of("revision",0,"category","ACCESS");
        f.call(post(ticket+"/open"),"outsider",f.code,issue,409);
        f.call(post(ticket+"/open"),"guest",f.code,issue,200);
        f.call(post(ticket+"/open"),"guest",f.code,issue,409);
        f.call(post(ticket+"/resolve"),"owner",f.code,issue,200);
        var desk=f.json.readTree(f.call(get(root+"desk"),"owner",f.code,null,200));
        assertTrue(desk.at("/tickets/0/resolved").asBoolean());
        assertEquals(0,desk.get("journal").size());
    }

    @Test
    void competingRefunds() throws Exception {
        String pay=request("PAY","TOTAL",50500,200);
        f.call(post(pay+"/report"),"owner",f.code,report(50500,"P1","SETTLED"),200);
        var gate=new CyclicBarrier(2);
        Callable<Integer> reserve=()->{
            gate.await(5,TimeUnit.SECONDS);
            return f.http.perform(post(orders).with(user("lawyer")).with(csrf()).header("X-Firm",f.code)
                .contentType("application/json").content(f.json.writeValueAsBytes(Map.of("id",UUID.randomUUID(),
                    "kind","REFUND","component","BASE","amount",40000)))).andReturn().getResponse().getStatus();
        };
        try(var pool=Executors.newFixedThreadPool(2)) {
            var a=pool.submit(reserve);
            var b=pool.submit(reserve);
            assertEquals(Set.of(200,409),Set.of(a.get(),b.get()));
        }
        var desk=f.json.readTree(f.call(get(root+"desk"),"owner",f.code,null,200));
        String refund=root+"orders/"+desk.at("/orders/0/id").asText();
        var settled=report(40000,"R1","SETTLED");
        f.call(post(refund+"/report"),"owner",f.code,settled,409);
        f.call(post(refund+"/approve"),"owner",f.code,null,200);
        f.call(post(refund+"/report"),"owner",f.code,report(40000,"P1","SETTLED"),409);
        f.call(post(refund+"/report"),"owner",f.code,report(40000,"R1","UNKNOWN"),200);
        request("REFUND","BASE",10001,409);
        for(int i=0;i<2;i++) f.call(post(refund+"/lookup"),"owner",f.code,settled,200);
        request("REFUND","BASE",10000,200);
        request("REFUND","PAGES",501,409);
        request("REFUND","PAGES",500,200);
        queue(409);
        desk=f.json.readTree(f.call(get(root+"desk"),"owner",f.code,null,200));
        assertEquals(2,desk.get("journal").size());
        assertEquals("CLIENT_FUNDS",desk.at("/journal/0/debit").asText());
        assertEquals(40000,desk.at("/invoices/0/refunded").asInt());
        assertEquals(10500,desk.at("/invoices/0/reserved").asInt());
    }

    @Test
    void failedPaymentAndStatement() throws Exception {
        String first=request("PAY","TOTAL",50500,200);
        var wrong=new HashMap<>(report(50500,"A","SETTLED"));
        wrong.put("currency","USD");
        assertTrue(f.call(post(first+"/report"),"owner",f.code,wrong,200).contains("UNKNOWN"));
        f.call(post(first+"/lookup"),"owner",f.code,report(50500,"A","FAILED"),200);
        String next=request("PAY","TOTAL",50500,200);
        f.call(post(next+"/report"),"owner",f.code,report(50500,"B","SETTLED"),200);
        String refund=request("REFUND","BASE",100,200);
        f.call(post(refund+"/approve"),"owner",f.code,null,200);
        f.call(post(refund+"/report"),"owner",f.code,report(100,"C","SETTLED"),200);
        var b=new Finance.Line("B","INR",50500L);
        var c=new Finance.Line("C","INR",-100L);
        var path=root+"compare";
        f.call(post(path),"lawyer",f.code,List.of(b),404);
        f.call(post(path),"owner",f.code,List.of(b,b),400);
        var match=f.json.readTree(f.call(post(path),"owner",f.code,List.of(b,c),200));
        assertEquals("MATCH",match.get("B").asText());
        assertEquals("MATCH",match.get("C").asText());
        var diff=f.json.readTree(f.call(post(path),"owner",f.code,List.of(
            new Finance.Line("B","INR",50499L),new Finance.Line("D","INR",500L)),200));
        assertEquals("LEDGER_ONLY",diff.get("C").asText());
        assertEquals("EXTERNAL_ONLY",diff.get("D").asText());
        assertEquals("MISMATCH",diff.get("B").asText());
    }
}
```

## [services/filing-core/src/test/java/in/demo/filing/organisation/FilingTest.java](../services/filing-core/src/test/java/in/demo/filing/organisation/FilingTest.java)

- **59** · Let a sibling test reuse the generated matter route within the same Java package.
- **294–301** · Add a second runner, pick up A and B, transfer B, reject a repeated transfer and premature close, return A and reconcile both.
- **373–383** · Create a zero-fee packet and verify that no order exists. Reject payment on a zero quote. Prepare one valid PDF and one corrupt byte sequence.
- **384–390** · Send each as multipart evidence with the same starting revision. Success on the second attempt proves the invalid first file did not advance the job.
- **391–395** · Reject the recipient's proof download. Compare actual advocate bytes and the history digest with the input.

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

    String url;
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
        call(post(dispatch+"vendors/add"),"owner",code,Map.of("subject","driver","kind","PHYSICAL","label","Driver"),200);
        String split = assign("PHYSICAL","driver");
        step(split,"driver",0,"PICKUP","A,B",200);
        step(split,"driver",1,"PARTIAL","B",200);
        step(split,"driver",2,"PARTIAL","B",409);
        step(split,"lawyer",2,"CLOSE","A,B",409);
        step(split,"driver",2,"RETURN","A",200);
        step(split,"lawyer",3,"CLOSE","A,B",200);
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

    @Test
    void evidenceAndZeroFee() throws Exception {
        approvePacket();
        String path=assign("ELECTRONIC","recipient");
        var bill=json.readTree(call(post("/v1/finance/matter/"+url.split("/")[3]+"/invoice/"+packet),"lawyer",code,null,200));
        assertEquals(0,bill.at("/invoice/total").asLong());
        assertEquals(0,bill.get("orders").size());
        String order="/v1/finance/matter/"+url.split("/")[3]+"/orders/"+bill.at("/invoice/id").asText();
        call(post(order),"lawyer",code,Map.of("id",UUID.randomUUID(),"kind","PAY","amount",1,"component","TOTAL"),409);
        byte[] valid=pdf(1);
        for (byte[] bytes:List.of(new byte[]{1,2,3},valid)) {
            var change=new org.springframework.mock.web.MockMultipartFile("change","","application/json",
                json.writeValueAsBytes(Map.of("action","ACK","revision",0,"proof","Receipt")));
            http.perform(multipart(path+"/evidence").file("file",bytes).file(change).with(user("recipient"))
                .with(csrf()).header("X-Firm",code)).andExpect(status().is(bytes==valid?200:400));
        }
        String proof=path+"/evidence/1";
        call(get(proof),"recipient",code,null,404);
        assertArrayEquals(valid,http.perform(get(proof).with(user("lawyer")).header("X-Firm",code))
            .andExpect(status().isOk()).andReturn().getResponse().getContentAsByteArray());
        assertTrue(call(get(jobs),"lawyer",code,null,200).contains(Vault.digest(valid)));
    }
}
```

## [tests/membership.py](../tests/membership.py)

- **113–119** · Run the priced journey only when enabled. Open the invoice in the advocate session and find its pending request in the owner session.
- **120–126** · Enter an incorrect amount and wait for UNKNOWN. Perform a lookup with the exact amount.
- **127–131** · Confirm the manager and advocate both see settlement before dispatch.
- **143–145** · Attach a synthetic searchable PDF to the receipt through the real browser file input.
- **150–153** · Listen for the advocate's download before clicking, then compare all bytes with the receipt fixture.
- **154–161** · Submit a partial refund from the advocate's browser and approve it independently from the owner session.
- **162–166** · Report the refund and assert settlement, the reversed journal entry and mobile viewport fit.
- **167–171** · Compare a positive charge and negative refund against internal entries. Wait for both MATCH labels before printing success.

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
        c.get_by_label("Instructions").fill("Review synthetic notice")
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
