package in.demo.filing.organisation;

import java.nio.charset.StandardCharsets;
import java.security.*;
import java.util.*;
import org.springframework.core.env.Environment;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;

@RestController
@Transactional
class References {
    record Reason(String reason) {}
    private final JdbcTemplate db;
    private final Matters cases;
    private final Scope scope;
    private final FirmService firms;
    private final Environment env;

    References(JdbcTemplate db, Matters cases, Scope scope, FirmService firms, Environment env) {
        this.db=db;
        this.cases=cases;
        this.scope=scope;
        this.firms=firms;
        this.env=env;
    }

    private ResponseEntity<?> error(int status) {
        return ResponseEntity.status(status).body(Map.of("code","REF_"+status,
            "message","Request unavailable","traceId",String.valueOf(TraceFilter.current.get())));
    }

    @ExceptionHandler(NoSuchElementException.class)
    ResponseEntity<?> missing() { return error(404); }

    @GetMapping("/v1/jobs/{id}")
    ResponseEntity<?> job(@RequestHeader("X-Firm") String code, Principal user, @PathVariable UUID id) {
        var a=cases.access(code,user);
        var row=db.queryForList("""
            select matter_id,state as status,case when state='UPLOADING' then octet_length(data)*100::bigint/total else 100 end as progress
            from document_version where firm_id=? and id=?
            union all select matter_id,stage,100 from packet where firm_id=? and id=?
            """,a.tenant(),id,a.tenant(),id);
        if (row.size()!=1) return error(404);
        var item=row.get(0);
        UUID matter=(UUID)item.get("matter_id");
        cases.detail(a,matter);
        var findings=db.queryForList("""
            select reference as id,page,reason,response from filing_finding
            where firm_id=? and matter_id=? and packet_id=? order by ordinal
            """,a.tenant(),matter,id);
        return ResponseEntity.ok(Map.of("status",item.get("status"),"progress",item.get("progress"),
            "versionId",id.toString(),"findings",findings));
    }

    @PostMapping("/v1/findings/{id}/resolve")
    ResponseEntity<?> resolve(@RequestHeader("X-Firm") String code, Principal user,
                              @PathVariable UUID id, @RequestBody Reason body) {
        var a=cases.access(code,user);
        String reason=Objects.toString(body.reason(),"").strip();
        if (reason.isEmpty() || reason.length()>1000 || reason.lines().count()!=1) return error(400);
        int changed=db.update("""
            update filing_finding f set response=?,responder=? from matter m
            where f.firm_id=? and f.reference=? and f.assignee=? and f.response is null
            and m.firm_id=f.firm_id and m.id=f.matter_id and m.status='OPEN'
            and exists(select from assignment where firm_id=f.firm_id and matter_id=f.matter_id and subject=f.assignee)
            and not exists(select from packet where firm_id=f.firm_id and matter_id=f.matter_id
                           and previous=f.packet_id and stage<>'SUPERSEDED')
            """,reason,a.user(),a.tenant(),id,a.user());
        if (changed!=1) return error(404);
        scope.log(a.tenant(),a.user(),"FINDING_RESPONSE",id);
        return ResponseEntity.ok(Map.of("status","PENDING_REVIEW"));
    }

    @GetMapping("/v1/internal/receipts/{id}")
    ResponseEntity<?> receipt(@RequestHeader("X-Firm") String code, @PathVariable String id,
                              @RequestHeader(value="Authorization",defaultValue="") String header) {
        if (!code.matches("[a-z][a-z0-9-]{2,31}") || !code.equals(env.getProperty("docket.receipt-firm")))
            return error(401);
        String token=env.getProperty("docket.receipt-token","");
        if (token.length()<32 || !MessageDigest.isEqual(("Bearer "+token).getBytes(StandardCharsets.UTF_8),
                header.getBytes(StandardCharsets.UTF_8))) return error(401);
        if (firms.get(code).archived()) return error(404);
        var found=db.queryForList("select stage from packet where firm_id=? and receipt=?",String.class,scope.bind(code),id);
        if (found.size()!=1) return error(404);
        return ResponseEntity.ok(Map.of("receiptId",id,"status",found.get(0)));
    }
}
