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
