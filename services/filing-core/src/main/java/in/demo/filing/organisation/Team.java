package in.demo.filing.organisation;

import java.time.*;
import org.springframework.jdbc.core.JdbcTemplate;
import java.util.*;
import org.springframework.stereotype.Service;

@Service
class Team {
    enum Role { OWNER, ADMIN, ADVOCATE, CLERK, ACCOUNTANT, SUPPORT }
    record Grant(String user, Role role, String issuer, Instant expires, UUID id) {
        boolean active() { return expires == null; }
    }

    private final JdbcTemplate db;
    private final InstantSource clock;
    private final Scope scope;

    @org.springframework.beans.factory.annotation.Autowired
    Team(JdbcTemplate db, Scope scope) { this(db, scope, Clock.systemUTC()); }

    Team(JdbcTemplate db, Scope scope, InstantSource clock) {
        this.db = db;
        this.scope = scope;
        this.clock = clock;
    }

    private List<Grant> rows(Firm firm, String user) {
        return db.query("""
            select m.* from membership m join firm f on m.firm_id=f.id
            where f.code=? and (cast(? as text) is null or m.subject=?)
            """, (r, i) -> new Grant(r.getString("subject"), Role.valueOf(r.getString("role")),
                r.getString("issuer"), r.getTimestamp("expires") == null ? null : r.getTimestamp("expires").toInstant(),
                r.getObject("id", UUID.class)), firm.code(), user, user);
    }

    Role role(Firm firm, String user) {
        if (firm.owner().equals(user)) return Role.OWNER;
        Grant grant = rows(firm, user).stream().findFirst().orElse(null);
        return grant != null && grant.active() && !firm.archived() ? grant.role() : null;
    }

    private boolean manages(Role actor, Role target) {
        return target != Role.OWNER && (actor == Role.OWNER || actor == Role.ADMIN && target != Role.ADMIN);
    }

    List<Grant> list(Firm firm, String actor) {
        Role role = role(firm, actor);
        if (!manages(role, Role.CLERK)) throw new NoSuchElementException("Team unavailable");
        return rows(firm, null);
    }

    Grant invite(Firm firm, String actor, String user, Role target) {
        if (user == null || !user.matches("[a-zA-Z0-9-]{1,80}") || target == null)
            throw new IllegalArgumentException("Supply a Keycloak user ID and role");
        if (!manages(role(firm, actor), target)) throw new NoSuchElementException("Team unavailable");
        if (firm.archived() || firm.owner().equals(user)) throw new IllegalStateException("Unavailable target");
        Grant old = rows(firm, user).stream().findFirst().orElse(null);
        Instant now = clock.instant();
        if (old != null && (old.active() || now.isBefore(old.expires())))
            throw new IllegalStateException("Already invited or active");
        Grant grant = new Grant(user, target, actor, now.plus(Duration.ofHours(24)), UUID.randomUUID());
        UUID tenant = scope.bind(firm.code());
        db.update("""
            insert into membership(firm_id,subject,role,issuer,expires,id) values (?,?,?,?,?,?)
            on conflict (firm_id,subject) do update set role=excluded.role, issuer=excluded.issuer,
            expires=excluded.expires, id=excluded.id
            """, tenant, user, target.name(), actor, java.sql.Timestamp.from(grant.expires()), grant.id());
        scope.log(tenant, actor, "INVITE", grant.id());
        return grant;
    }

    Grant accept(Firm firm, String actor, UUID id) {
        Grant grant = rows(firm, actor).stream().findFirst().orElse(null);
        if (grant == null || !grant.id().equals(id)) throw new NoSuchElementException("Invitation unavailable");
        if (firm.archived() || grant.active() || !clock.instant().isBefore(grant.expires())
                || !manages(role(firm, grant.issuer()), grant.role()))
            throw new IllegalStateException("Invitation no longer valid");
        Grant active = new Grant(actor, grant.role(), grant.issuer(), null, id);
        UUID tenant = scope.bind(firm.code());
        if (db.update("update membership set expires=null where firm_id=? and id=? and expires is not null",
                tenant, id) != 1) throw new IllegalStateException("Invitation changed");
        scope.log(tenant, actor, "ACCEPT", id);
        return active;
    }

    Grant remove(Firm firm, String actor, UUID id) {
        Role role = role(firm, actor);
        Grant grant = list(firm, actor).stream().filter(g -> g.id().equals(id)).findFirst().orElseThrow();
        if (!manages(role, grant.role())) throw new NoSuchElementException("Grant unavailable");
        if (firm.archived()) throw new IllegalStateException("Archived firm");
        UUID tenant = scope.bind(firm.code());
        db.update("delete from membership where firm_id=? and (subject=? or (issuer=? and expires is not null))",
            tenant, grant.user(), grant.user());
        db.update("delete from assignment where firm_id=? and subject=?", tenant, grant.user());
        db.update("update matter set lead=null, version=version+1 where firm_id=? and lead=?", tenant, grant.user());
        scope.log(tenant, actor, "REVOKE", id);
        return grant;
    }
}
