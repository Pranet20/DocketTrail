package in.demo.filing.organisation;

import java.util.*;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.*;
import org.springframework.stereotype.Component;
import org.springframework.transaction.TransactionStatus;
import org.springframework.transaction.support.TransactionTemplate;

@Component
class Notices {
    private final Scope scope;
    private final JdbcTemplate db;
    private final TransactionTemplate tx;

    Notices(Scope scope,JdbcTemplate db,TransactionTemplate tx) {
        this.scope=scope;
        this.db=db;
        this.tx=tx;
    }

    void enqueue(UUID firm,String recipient,String kind,UUID source,int delayMinutes) {
        db.update("""
            insert into notice_job(firm_id,recipient,kind,source_id,due)
            values (?,?,?,?,clock_timestamp()+? * interval '1 minute') on conflict do nothing
            """,firm,recipient,kind,source,delayMinutes);
    }

    void poll() {
        for (String code:db.queryForList("select code from firm where not archived order by code",String.class)) {
            try { drain(code); }
            catch (RuntimeException failure) {
                System.getLogger("portal").log(System.Logger.Level.WARNING,"Notice batch rolled back");
            }
        }
    }

    void drain(String code) {
        tx.executeWithoutResult(status->{
            UUID firm=scope.bind(code);
            var jobs=db.queryForList("""
                select id,kind,recipient,source_id from notice_job where firm_id=? and state='PENDING'
                and due<=clock_timestamp() order by due,id limit 25 for update skip locked
                """,firm);
            for (var job:jobs) process(status,firm,job);
        });
    }

    private void process(TransactionStatus status,UUID firm,Map<String,Object> job) {
        Object savepoint=status.createSavepoint();
        Object id=job.get("id");
        try {
            String kind=(String)job.get("kind");
            boolean send=true;
            if (kind.equals("SHARED") || kind.equals("REMINDER")) {
                send=Boolean.TRUE.equals(db.queryForObject("""
                    select exists(select from client_share where firm_id=? and id=? and revoked is null
                    and expires>clock_timestamp() and response is null)
                    """,Boolean.class,firm,job.get("source_id")));
            }
            if (send) deliver(firm,job);
            db.update("update notice_job set state=? where firm_id=? and id=?",send?"DONE":"CANCELLED",firm,id);
        } catch (RuntimeException failure) {
            status.rollbackToSavepoint(savepoint);
            db.update("""
                update notice_job set attempts=attempts+1,state=case when attempts>=2 then 'DEAD' else 'PENDING' end,
                due=clock_timestamp()+interval '10 seconds' * (1 << attempts) where firm_id=? and id=?
                """,firm,id);
        } finally {
            status.releaseSavepoint(savepoint);
        }
    }

    void deliver(UUID firm,Map<String,Object> job) {
        db.update("insert into notification(firm_id,id,recipient,kind) values (?,?,?,?) on conflict do nothing",
            firm,job.get("id"),job.get("recipient"),job.get("kind"));
    }
}

@Component
@EnableScheduling
@ConditionalOnProperty(name="docket.notifications",matchIfMissing=true)
class NotificationTimer {
    private final Notices notices;
    NotificationTimer(Notices notices) { this.notices=notices; }

    @Scheduled(fixedDelayString="${docket.poll-ms:5000}")
    public void tick() { notices.poll(); }
}
