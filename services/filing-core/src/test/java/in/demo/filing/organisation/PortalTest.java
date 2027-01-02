package in.demo.filing.organisation;

import java.util.*;
import java.util.concurrent.*;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.config.AutowireCapableBeanFactory;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;

@SpringBootTest(properties="docket.notifications=false")
@AutoConfigureMockMvc
@Import(FilingTest.Fixtures.class)
class PortalTest {
    @Autowired AutowireCapableBeanFactory factory;
    final FilingTest f=new FilingTest();
    @Autowired Notices notices;
    final String root="/v1/portal/";
    final UUID id=UUID.randomUUID();
    String matter, desk;

    @BeforeEach void setup() throws Exception {
        factory.autowireBean(f);
        f.setup();
        matter=f.url.split("/")[3];
        desk=root+"matter/"+matter+"/";
    }

    String inbox(String actor) throws Exception {
        return f.call(get(root+"inbox"),actor,f.code,null,200);
    }

    String issue() throws Exception {
        String doc=f.upload("PETITION",1);
        var grant=Map.of("id",id,"recipient","guest","document",doc,"hours",1,"purpose","Check dates");
        for (int i=0;i<2;i++) f.call(post(desk+"shares"),"lawyer",f.code,grant,204);
        f.call(post(desk+"shares"),"owner",f.code,grant,404);
        return doc;
    }

    @Test void pinnedRevisionAndReview() throws Exception {
        String doc=issue();
        f.upload("PETITION",2);
        String pdf=root+id+"/pdf";
        assertEquals(1,f.json.readTree(inbox("guest")).get("shares").size());
        assertFalse(inbox("other").contains("Check dates"));
        f.firm(f.code+"b");
        f.call(get(pdf),"guest",f.code+"b",null,404);
        f.call(get(pdf),"other",f.code,null,404);
        var response=f.http.perform(get(pdf).with(user("guest")).header("X-Firm",f.code)).andReturn().getResponse();
        assertTrue(response.getHeader("Cache-Control").contains("no-store"));
        assertArrayEquals(f.http.perform(get(f.url+"/documents/"+doc).with(user("owner")).header("X-Firm",f.code))
            .andReturn().getResponse().getContentAsByteArray(),response.getContentAsByteArray());
        String reply=root+id+"/reply";
        f.call(post(reply),"guest",f.code,Map.of("decision","CORRECT"),400);
        f.call(post(reply),"guest",f.code,Map.of("decision","CORRECT","comment","Wrong date"),204);
        f.call(post(reply),"guest",f.code,Map.of("decision","CONFIRM"),409);
        assertTrue(f.call(get(desk.substring(0,desk.length()-1)),"lawyer",f.code,null,200).contains("Wrong date"));
        f.call(post(desk+id+"/review"),"lawyer",f.code,null,204);
        f.call(post(desk+id+"/revoke"),"lawyer",f.code,null,204);
        f.call(get(pdf),"guest",f.code,null,404);
        f.call(post(reply),"guest",f.code,Map.of("decision","CONFIRM"),404);
        due();
        notices.drain(f.code);
        assertFalse(inbox("guest").contains("REMINDER"));
        assertTrue(inbox("lawyer").contains("RESPONSE"));
    }

    void due() {
        f.tx.executeWithoutResult(s->f.db.update("update notice_job set due=now() where firm_id=? and state='PENDING'",f.scope.bind(f.code)));
    }

    @Test void rollbackReplayAndCompetingWorkers() throws Exception {
        issue();
        Notices broken=new Notices(f.scope,f.db,f.tx) {
            @Override void deliver(UUID tenant,Map<String,Object> job) {
                super.deliver(tenant,job);
                if ("SHARED".equals(job.get("kind"))) throw new IllegalStateException();
            }
        };
        for (int i=0;i<3;i++) {
            due();
            broken.drain(f.code);
            assertFalse(inbox("guest").contains("SHARED"));
        }
        String ops=f.call(get(root+"operations"),"owner",f.code,null,200);
        String job=f.json.readTree(ops).get("dead").get(0).get("id").asText();
        f.call(post(root+"replay/"+job),"guest",f.code,null,404);
        f.call(post(root+"replay/"+job),"owner",f.code,null,204);
        try (var pool=Executors.newFixedThreadPool(2)) {
            var first=pool.submit(()->notices.drain(f.code));
            notices.drain(f.code);
            first.get();
        }
        var feed=f.json.readTree(inbox("guest")).get("notices");
        assertEquals(2,feed.size());
        assertFalse(feed.toString().contains("Check dates"));
        f.call(post(root+"read/"+job),"other",f.code,null,404);
        f.call(post(root+"read/"+job),"guest",f.code,null,204);
    }

    @Test void expiryAndReopening() throws Exception {
        String doc=issue();
        UUID expired=UUID.randomUUID();
        f.tx.executeWithoutResult(s->f.db.update("""
            insert into client_share(firm_id,id,matter_id,document_id,issuer,recipient,purpose,hours,expires)
            values (?,?,?,?,'lawyer','guest','Expired',1,now()-interval '1 minute')
            """,f.scope.bind(f.code),expired,UUID.fromString(matter),UUID.fromString(doc)));
        f.call(get(root+expired+"/pdf"),"guest",f.code,null,404);
        f.call(put(f.cases+"/"+matter),"owner",f.code,Map.of("status","CLOSED","version",1),200);
        f.call(put(f.cases+"/"+matter),"owner",f.code,Map.of("status","OPEN","version",2),200);
        f.call(get(root+id+"/pdf"),"guest",f.code,null,404);
    }

    @Test void intakeAndExplicitPortfolio() throws Exception {
        f.call(post(root+"intake"),"guest",f.code,Map.of("id",id,"category","NEW","summary","Example"),204);
        assertTrue(inbox("guest").contains("UNVERIFIED"));
        f.call(get(root+"operations"),"guest",f.code,null,404);
        f.call(post(root+"intake/"+id+"/verify"),"owner",f.code,null,204);
        f.call(get(f.url),"guest",f.code,null,404);
        var grant=Map.of("department","Tax","subject","lawyer");
        f.call(post(desk+"portfolio/grant"),"lawyer",f.code,grant,404);
        f.call(post(desk+"portfolio/grant"),"owner",f.code,grant,204);
        assertTrue(inbox("lawyer").contains("Tax"));
        assertFalse(inbox("guest").contains("Tax"));
        f.call(post(desk+"portfolio/remove"),"owner",f.code,grant,204);
        assertFalse(inbox("lawyer").contains("Tax"));
        LocalModel paused=new LocalModel(f.json,"python3","unused");
        paused.enabled=false;
        assertTrue(assertThrows(IllegalStateException.class,()->paused.run(Map.of())).getMessage().contains("paused"));
    }

    @Test void halfOpenRuleWindow() throws Exception {
        var today=java.time.LocalDate.now(java.time.ZoneId.of("Asia/Kolkata"));
        var rules=f.url+"/rules";
        for (int offset:new int[]{-1,0,1}) {
            var start=today.plusDays(offset);
            var proposal=Map.of("profile","telangana-writ-demo","source","Example","start",start,"end",start.plusDays(1));
            String revision=f.id(f.call(post(rules),"owner",f.code,proposal,200));
            f.call(post(rules+"/"+revision+"/publish"),"lawyer",f.code,null,200);
            String release=f.json.readTree(f.call(get(f.url),"lawyer",f.code,null,200)).get("release").asText();
            if (offset==0) assertTrue(release.contains(revision));
            else {
                assertEquals("PAUSED_REVIEW",release);
                f.call(post(f.url+"/packets"),"owner",f.code,Map.of("order",List.of()),409);
            }
        }
    }

    @Test void traceWithoutPayloadAndRevokeIssuer() throws Exception {
        var ready=f.http.perform(get("/v1/system/ready")).andReturn().getResponse();
        assertEquals(204,ready.getStatus());
        String doc=f.upload("PETITION",1);
        var grant=Map.of("id",id,"recipient","guest","document",doc,"hours",1,"purpose","PRIVATE_MARKER");
        var response=f.http.perform(post(desk+"shares").with(user("lawyer")).with(csrf())
            .header("X-Firm",f.code).header("X-Docket-Trace","PRIVATE_MARKER")
            .contentType("application/json").content(f.json.writeValueAsBytes(grant))).andReturn().getResponse();
        assertEquals(204,response.getStatus());
        UUID trace=UUID.fromString(response.getHeader("X-Docket-Trace"));
        var rows=f.db.queryForList("select * from signal_outbox where trace=?",trace);
        assertEquals(2,rows.size());
        assertFalse(rows.toString().contains("PRIVATE_MARKER"));
        assertNull(TraceFilter.current.get());
        UUID member=f.db.queryForObject("select m.id from membership m join firm f on f.id=m.firm_id where f.code=? and m.subject='lawyer'",
            UUID.class,f.code);
        f.call(delete(f.team+"/"+member),"owner",f.code,null,200);
        f.call(get(root+id+"/pdf"),"guest",f.code,null,404);
    }

    @Test void rejectAmbiguousInputAndMissingCsrf() throws Exception {
        String body="{\"category\":\"SECRET_MARKER\",\"category\":\"NEW\",\"summary\":\"demo\",\"id\":\""+id+"\"}";
        var result=f.http.perform(post(root+"intake").with(user("guest")).with(csrf())
            .header("X-Firm",f.code).contentType("application/json").content(body)).andReturn().getResponse();
        assertEquals(400,result.getStatus());
        assertFalse(result.getContentAsString().contains("SECRET_MARKER"));
        assertEquals(403,f.http.perform(post(root+"intake").with(user("guest")).header("X-Firm",f.code)
            .contentType("application/json").content("{}")).andReturn().getResponse().getStatus());
        assertFalse(inbox("guest").contains("UNVERIFIED"));
    }
}
