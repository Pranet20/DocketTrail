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
        if (firm.archived() || role == null || role == Team.Role.ADMIN || role == Team.Role.ACCOUNTANT || role == Team.Role.SUPPORT)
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
