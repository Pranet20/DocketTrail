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
        if (firm.archived() || !(role==Team.Role.OWNER || role==Team.Role.ADMIN || role==Team.Role.ACCOUNTANT))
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
        if (r.id()==null || r.kind()==null || !Set.of("PAY","WAIVER","REFUND","TOPUP").contains(r.kind())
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
        if ("TOPUP".equals(r.kind())) {
            long outstanding=db.queryForObject("""
                select coalesce(sum(case when kind='REFUND' then amount else -amount end),0)
                from money_order where firm_id=? and invoice_id=? and component=?
                and kind in ('REFUND','TOPUP') and state='SETTLED'
                """,Long.class,firm,invoice,r.component());
            if (r.amount()!=outstanding || !Set.of("APPROVED","QUEUED","RECEIVED","REGISTERED").contains(bill.get("stage")))
                throw new IllegalStateException("Repay only the settled component deficit on a usable packet");
        } else if ("REFUND".equals(r.kind())) {
            long limit=switch(r.component()) {
                case "BASE" -> (long)bill.get("base");
                case "PAGES" -> (long)bill.get("total")-(long)bill.get("base");
                default -> throw new IllegalArgumentException("Select a refundable component");
            };
            long used=db.queryForObject("""
                select coalesce(sum(case when kind='REFUND' then amount else -amount end),0) from money_order where firm_id=? and invoice_id=?
                and component=? and ((kind='REFUND' and state not in ('DECLINED','FAILED')) or (kind='TOPUP' and state='SETTLED'))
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

    private UUID support(String code, Principal actor) {
        var firm=firms.get(code);
        var role=team.role(firm,actor.getName());
        if (firm.archived() || role==null || !Set.of(Team.Role.OWNER,Team.Role.ADMIN,Team.Role.SUPPORT).contains(role))
            throw new NoSuchElementException("Ticket access unavailable");
        return scope.bind(code);
    }

    @GetMapping("/tickets")
    List<?> tickets(@RequestHeader("X-Firm") String code, Principal actor) {
        return db.queryForList("select job,revision,category,resolved from job_ticket where firm_id=?",support(code,actor));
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
            "causes",db.queryForList("select category,count(*) as count from filing_finding where firm_id=? group by category",firm),
            "corrections",db.queryForMap("""
                select count(*) filter(where n.created is null) as open_returns,
                  percentile_cont(0.5) within group(order by extract(epoch from n.created-p.returned_at)) as median_seconds
                from packet p left join lateral
                (select min(created) created from packet where firm_id=p.firm_id and matter_id=p.matter_id
                 and previous=p.id and stage<>'SUPERSEDED') n on true where p.firm_id=? and p.stage='RETURNED'
                """,firm),
            "tickets",team.role(firms.get(code),actor.getName())==Team.Role.ACCOUNTANT?List.of():db.queryForList("select job,revision,category,resolved from job_ticket where firm_id=?",firm));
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
            firm=support(code,actor);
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
