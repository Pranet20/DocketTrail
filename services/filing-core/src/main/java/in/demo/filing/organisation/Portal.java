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
