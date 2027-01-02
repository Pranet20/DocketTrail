package in.demo.filing.organisation;

import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.*;

@RestController
class Readiness {
    private final JdbcTemplate db;
    Readiness(JdbcTemplate db) { this.db = db; }

    @GetMapping("/v1/system/ready")
    ResponseEntity<Void> ready() {
        try {
            db.queryForList("select id from signal_outbox limit 1");
            return ResponseEntity.noContent().build();
        } catch (org.springframework.dao.DataAccessException unavailable) {
            return ResponseEntity.status(503).build();
        }
    }
}
