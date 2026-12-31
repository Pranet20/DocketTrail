package in.demo.filing.organisation;

import java.util.*;
import org.springframework.jdbc.core.*;
import org.springframework.stereotype.Repository;

@Repository
class PgFirms implements FirmRepository {
    private final JdbcTemplate db;
    private final RowMapper<Firm> map = (r, i) -> new Firm(r.getString("code"), r.getString("name"),
        r.getString("owner"), r.getBoolean("archived"), r.getLong("version"));

    PgFirms(JdbcTemplate db) { this.db = db; }

    public Optional<Firm> find(String code) {
        return db.query("select * from firm where code=? for update", map, code).stream().findFirst();
    }

    public List<Firm> all(String user) {
        return db.query("""
            select f.* from firm f where owner=? or (not archived and exists
            (select 1 from membership where firm_id=f.id and subject=? and expires is null))
            order by code
            """, map, user, user);
    }

    public boolean insert(Firm firm, UUID key) {
        int count = db.update("""
            insert into firm(code,name,owner,request_id,original_name) values (?,?,?,?,?)
            on conflict do nothing
            """, firm.code(), firm.name(), firm.owner(), key, firm.name());
        return count == 1;
    }

    public Optional<Firm> replay(Firm firm, UUID key) {
        return db.query("select * from firm where owner=? and request_id=? and code=? and original_name=?",
            map, firm.owner(), key, firm.code(), firm.name()).stream().findFirst();
    }

    public boolean replace(Firm before, Firm after) {
        return db.update("update firm set name=?, archived=?, version=version+1 where code=? and version=?",
            after.name(), after.archived(), before.code(), before.version()) == 1;
    }
}
