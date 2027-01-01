package in.demo.filing.organisation;

import java.util.*;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.*;

@Component
@Transactional(propagation=Propagation.MANDATORY)
class Billing {
    private final JdbcTemplate db;
    private final long base;
    private final long rate;

    Billing(JdbcTemplate db, @Value("${docket.demo-base:0}") long base,
            @Value("${docket.demo-page:0}") long rate) {
        if (base<0 || base>1000000000 || rate<0 || rate>1000000)
            throw new IllegalArgumentException("Invalid exercise rates in paise");
        this.db = db;
        this.base = base;
        this.rate = rate;
    }

    void issue(UUID firm, UUID matter, UUID packet, String manifest) {
        String last = manifest.stripTrailing();
        int pages = Integer.parseInt(last.substring(last.lastIndexOf(" pp. ")+5).split(" ")[0].split("-")[1]);
        db.update("""
            insert into invoice(firm_id,matter_id,packet_id,base,pages,rate)
            values (?,?,?,?,?,?) on conflict (firm_id,matter_id,packet_id) do nothing
            """,firm,matter,packet,base,pages,rate);
    }

    static final String SUMMARY = """
        select i.*,p.stage,
          coalesce(sum(o.amount) filter(where o.kind in ('PAY','TOPUP') and o.state='SETTLED'),0)::bigint paid,
          coalesce(sum(o.amount) filter(where o.kind='WAIVER' and o.state='APPROVED'),0)::bigint waived,
          coalesce(sum(o.amount) filter(where o.kind='REFUND' and o.state='SETTLED'),0)::bigint refunded,
          coalesce(sum(o.amount) filter(where o.kind='REFUND' and o.state in ('PENDING','APPROVED','UNKNOWN')),0)::bigint reserved
        from invoice i join packet p on (p.firm_id,p.matter_id,p.id)=(i.firm_id,i.matter_id,i.packet_id)
        left join money_order o on o.firm_id=i.firm_id and o.invoice_id=i.id
        where i.firm_id=?
        """;
    static final String GROUP = " group by i.firm_id,i.id,p.stage ";

    void requireClear(UUID firm, UUID matter, UUID packet) {
        var p = db.queryForList("select manifest,stage from packet where firm_id=? and matter_id=? and id=?",
            firm,matter,packet).stream().findFirst().orElseThrow();
        if (!Set.of("APPROVED","QUEUED","RECEIVED","REGISTERED").contains(p.get("stage")))
            throw new IllegalStateException("Approval required");
        issue(firm,matter,packet,(String)p.get("manifest"));
        var bill = db.queryForMap(SUMMARY+" and i.matter_id=? and i.packet_id=?"+GROUP,firm,matter,packet);
        if ((long)bill.get("paid")+(long)bill.get("waived")-(long)bill.get("reserved")
                -(long)bill.get("refunded")!=(long)bill.get("total"))
            throw new IllegalStateException("Resolve the invoice before dispatch");
    }
}
