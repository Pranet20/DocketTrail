package in.demo.filing.organisation;

import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@Component
@Transactional(propagation = Propagation.MANDATORY)
class Scope {
    private final JdbcTemplate db;

    Scope(JdbcTemplate db) { this.db = db; }

    UUID bind(String code) {
        UUID trace = TraceFilter.current.get();
        if (trace != null) db.queryForObject("select set_config('docket.trace',?,true)",String.class,trace.toString());
        String id = db.queryForObject("select set_config('docket.firm',id::text,true) from firm where code=?",
            String.class, code);
        return UUID.fromString(id);
    }

    void log(UUID firm, String actor, String action, UUID object) {
        db.update("insert into audit_event(firm_id,actor,action,object_id) values (?,?,?,?)",
            firm, actor, action, object);
    }
}
