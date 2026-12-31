package in.demo.filing.organisation;

import java.time.*;
import java.util.*;
import org.springframework.stereotype.Service;

@Service
class Team {
    enum Role { OWNER, ADMIN, ADVOCATE, CLERK }
    record Grant(String user, Role role, String issuer, Instant expires, UUID id) {
        boolean active() { return expires == null; }
    }

    private final Map<String, Map<String, Grant>> teams = new HashMap<>();
    private final InstantSource clock;

    Team() { this(Clock.systemUTC()); }
    Team(InstantSource clock) { this.clock = clock; }

    private Map<String, Grant> rows(Firm firm) {
        return teams.computeIfAbsent(firm.code(), key -> new HashMap<>());
    }

    Role role(Firm firm, String user) {
        if (firm.owner().equals(user)) return Role.OWNER;
        Grant grant = rows(firm).get(user);
        return grant != null && grant.active() && !firm.archived() ? grant.role() : null;
    }

    private boolean manages(Role actor, Role target) {
        return target != Role.OWNER && (actor == Role.OWNER || actor == Role.ADMIN && target != Role.ADMIN);
    }

    List<Grant> list(Firm firm, String actor) {
        Role role = role(firm, actor);
        if (!manages(role, Role.CLERK)) throw new NoSuchElementException("Team unavailable");
        return List.copyOf(rows(firm).values());
    }

    Grant invite(Firm firm, String actor, String user, Role target) {
        if (user == null || !user.matches("[a-zA-Z0-9-]{1,80}") || target == null)
            throw new IllegalArgumentException("Supply a Keycloak user ID and role");
        if (!manages(role(firm, actor), target)) throw new NoSuchElementException("Team unavailable");
        if (firm.archived() || firm.owner().equals(user)) throw new IllegalStateException("Unavailable target");
        Grant old = rows(firm).get(user);
        Instant now = clock.instant();
        if (old != null && (old.active() || now.isBefore(old.expires())))
            throw new IllegalStateException("Already invited or active");
        Grant grant = new Grant(user, target, actor, now.plus(Duration.ofHours(24)), UUID.randomUUID());
        rows(firm).put(user, grant);
        return grant;
    }

    Grant accept(Firm firm, String actor, UUID id) {
        Grant grant = rows(firm).get(actor);
        if (grant == null || !grant.id().equals(id)) throw new NoSuchElementException("Invitation unavailable");
        if (firm.archived() || grant.active() || !clock.instant().isBefore(grant.expires())
                || !manages(role(firm, grant.issuer()), grant.role()))
            throw new IllegalStateException("Invitation no longer valid");
        Grant active = new Grant(actor, grant.role(), grant.issuer(), null, id);
        rows(firm).put(actor, active);
        return active;
    }

    Grant remove(Firm firm, String actor, UUID id) {
        Role role = role(firm, actor);
        Grant grant = list(firm, actor).stream().filter(g -> g.id().equals(id)).findFirst().orElseThrow();
        if (!manages(role, grant.role())) throw new NoSuchElementException("Grant unavailable");
        if (firm.archived()) throw new IllegalStateException("Archived firm");
        rows(firm).remove(grant.user());
        rows(firm).values().removeIf(g -> !g.active() && g.issuer().equals(grant.user()));
        return grant;
    }
}
