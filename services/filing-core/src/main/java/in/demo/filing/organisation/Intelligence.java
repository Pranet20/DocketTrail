package in.demo.filing.organisation;

import com.fasterxml.jackson.databind.*;
import java.security.Principal;
import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/v1/matters/{matter}/intelligence")
class Intelligence {
    record Input(UUID firm,long version,String digest,byte[] pdf,JsonNode cached) {}
    record Query(String query,boolean rules) {}
    record Review(long version,int party,int page,int entity,String decision,String value) {}
    private final Matters cases;
    private final Team team;
    private final Scope scope;
    private final Vault vault;
    private final LocalModel worker;
    private final JdbcTemplate db;
    private final ObjectMapper json;
    private final TransactionTemplate tx;

    Intelligence(Matters cases,Team team,Scope scope,Vault vault,LocalModel worker,JdbcTemplate db,
                 ObjectMapper json,TransactionTemplate tx) {
        this.cases=cases;
        this.team=team;
        this.scope=scope;
        this.vault=vault;
        this.worker=worker;
        this.db=db;
        this.json=json;
        this.tx=tx;
    }

    private JsonNode parse(Object text) {
        try { return json.readTree(text.toString()); }
        catch (java.io.IOException e) { throw new IllegalStateException("Invalid stored result"); }
    }

    private Matters.Access access(String code,UUID matter,Principal actor,boolean review) {
        var a=cases.access(code,actor);
        if (review && team.role(a.firm(),a.user())!=Team.Role.ADVOCATE) throw new NoSuchElementException();
        if (!"OPEN".equals(cases.detail(a,matter).get("status"))) throw new IllegalStateException("Matter closed");
        return a;
    }

    private static final String CURRENT="""
        from document_version d left join analysis a on a.firm_id=d.firm_id and a.matter_id=d.matter_id
        and a.document_id=d.id and a.digest=d.digest and a.model=?
        where d.firm_id=? and d.matter_id=? and d.state='READY' and not exists
        (select from document_version n where n.firm_id=d.firm_id and n.matter_id=d.matter_id
         and n.filename=d.filename and n.revision>d.revision and n.state='READY')
        """;

    private Input source(Matters.Access a,UUID matter,UUID id,boolean bytes) {
        String data=bytes?",d.data,d.storage_key":"";
        var row=db.queryForList("select d.digest,d.pages,a.result::text"+data+" "+CURRENT+" and d.id=?",
            LocalModel.VERSION,a.tenant(),matter,id).stream().findFirst().orElseThrow();
        if (bytes && (int)row.get("pages")>12) throw new IllegalArgumentException("Analyze up to 12 pages");
        String hash=(String)row.get("digest");
        JsonNode cached=row.get("result")==null?null:parse(row.get("result"));
        byte[] pdf=bytes && cached==null?vault.read((String)row.get("storage_key"),(byte[])row.get("data"),hash):null;
        return new Input(a.tenant(),(long)cases.detail(a,matter).get("version"),hash,pdf,cached);
    }

    @PostMapping("/{id}/analyze")
    JsonNode analyze(@RequestHeader("X-Firm") String code,@PathVariable UUID matter,@PathVariable UUID id,Principal actor) {
        Input start=tx.execute(s->source(access(code,matter,actor,false),matter,id,true));
        if (start.cached()!=null) return start.cached();
        JsonNode result=worker.run(Map.of("pdf",start.pdf()));
        if (!LocalModel.VERSION.equals(result.path("model").asText()) || !result.path("pages").isArray())
            throw new IllegalStateException("Unexpected model output");
        return tx.execute(s->{
            var a=access(code,matter,actor,false);
            var now=source(a,matter,id,false);
            if (now.version()!=start.version() || !now.firm().equals(start.firm()) || !now.digest().equals(start.digest()))
                throw new IllegalStateException("Stale result. Refresh the matter.");
            if (now.cached()!=null) return now.cached();
            db.update("""
                insert into analysis(firm_id,matter_id,document_id,model,digest,result) values (?,?,?,?,?,?::jsonb)
                """,a.tenant(),matter,id,LocalModel.VERSION,start.digest(),result.toString());
            scope.log(a.tenant(),a.user(),"ANALYZE",id);
            return result;
        });
    }

    private Map<String,?> snapshot(String code,UUID matter,Principal actor,boolean rules) {
        var a=access(code,matter,actor,false);
        var pages=new ArrayList<Map<String,Object>>();
        if (!rules) {
            var rows=db.queryForList("select d.id,a.result::text "+CURRENT+
                " and a.result is not null order by d.id limit 21",LocalModel.VERSION,a.tenant(),matter);
            if (rows.size()>20) throw new IllegalStateException("Local search supports 20 current analyzed documents");
            for (var row:rows) for (var p:parse(row.get("result")).path("pages"))
                pages.add(Map.of("document",row.get("id"),"page",p.get("page").asInt(),"text",p.get("text").asText()));
        }
        return Map.of("pages",pages,"version",cases.detail(a,matter).get("version"),"firm",a.tenant());
    }

    @PostMapping("/search")
    JsonNode search(@RequestHeader("X-Firm") String code,@PathVariable UUID matter,Principal actor,@RequestBody Query q) {
        if (q.query()==null || q.query().isBlank() || q.query().length()>300)
            throw new IllegalArgumentException("Use a question of 1–300 characters");
        var before=tx.execute(s->snapshot(code,matter,actor,q.rules()));
        var result=worker.run(Map.of("pages",before.get("pages"),"rules",q.rules(),"query",q.query()));
        return tx.execute(s->{
            if (!before.equals(snapshot(code,matter,actor,q.rules()))) throw new IllegalStateException("Sources changed");
            scope.log((UUID)before.get("firm"),actor.getName(),"SEARCH",matter);
            return result;
        });
    }

    @GetMapping("/review")
    Map<String,?> desk(@RequestHeader("X-Firm") String code,@PathVariable UUID matter,Principal actor) {
        return tx.execute(s->{
            var a=access(code,matter,actor,true);
            var detail=cases.detail(a,matter);
            return Map.of("version",detail.get("version"),"parties",parse(detail.get("parties")),
                "history",db.queryForList("""
                    select document_id,model,page,decision,reviewer,party_index,old_value,new_value,field,source_version
                    from party_review where firm_id=? and matter_id=? order by recorded desc
                    """,a.tenant(),matter));
        });
    }

    @PostMapping("/{id}/review")
    Map<String,?> review(@RequestHeader("X-Firm") String code,@PathVariable UUID matter,@PathVariable UUID id,
                         Principal actor,@RequestBody Review change) {
        return tx.execute(s->{
            var a=access(code,matter,actor,true);
            var input=source(a,matter,id,false);
            if (input.version()!=change.version()) throw new IllegalStateException("Stale matter version");
            var parties=parse(cases.detail(a,matter).get("parties"));
            String old=parties.path(change.party()).path("name").textValue();
            if (old==null || change.page()<1 || change.decision()==null
                    || !Set.of("ACCEPT","REJECT","MANUAL").contains(change.decision()))
                throw new IllegalArgumentException("Check party, decision and page");
            String field="manual",value=change.value(),model=null;
            if (change.decision().equals("MANUAL")) {
                int count=db.queryForObject("select pages from document_version where firm_id=? and matter_id=? and id=?",
                    Integer.class,a.tenant(),matter,id);
                if (change.page()>count) throw new IllegalArgumentException("Page outside document");
            } else {
                if (input.cached()==null) throw new IllegalStateException("Analyze this document first");
                model=LocalModel.VERSION;
                var entity=input.cached().path("pages").path(change.page()-1).path("entities").path(change.entity());
                field=entity.path("field").asText();
                if (!Set.of("petitioner","respondent","applicant").contains(field))
                    throw new IllegalArgumentException("Choose a party suggestion");
                if ("ACCEPT".equals(change.decision()) && !"label match".equals(entity.path("confidence").asText()))
                    throw new IllegalStateException("Verify uncertain text manually");
                value="REJECT".equals(change.decision())?old:entity.path("value").asText();
            }
            if (value==null || value.isBlank() || value.length()>120) throw new IllegalArgumentException("Check name");
            value=value.strip();
            if (!old.equals(value)) {
                if (db.update("""
                    update matter set parties=jsonb_set(parties,array[?::text,'name'],to_jsonb(?::text)),version=version+1
                    where firm_id=? and id=? and version=? and not exists
                    (select from packet where firm_id=? and matter_id=? and stage in ('QUEUED','RECEIVED','REGISTERED'))
                    """,change.party(),value,a.tenant(),matter,change.version(),a.tenant(),matter)!=1)
                    throw new IllegalStateException("Submitted matters cannot be edited here");
                db.update("""
                    update packet set stage='SUPERSEDED' where firm_id=? and matter_id=? and stage in ('REVIEW','APPROVED')
                    """,a.tenant(),matter);
            }
            db.update("""
                insert into party_review(firm_id,matter_id,document_id,model,page,decision,reviewer,party_index,
                old_value,new_value,source_version,field) values (?,?,?,?,?,?,?,?,?,?,?,?)
                """,a.tenant(),matter,id,model,change.page(),change.decision(),a.user(),change.party(),old,value,
                change.version(),field);
            scope.log(a.tenant(),a.user(),"PARTY_"+change.decision(),id);
            return Map.of("name",value,"decision",change.decision());
        });
    }
}
