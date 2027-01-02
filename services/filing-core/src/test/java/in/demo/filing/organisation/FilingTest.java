package in.demo.filing.organisation;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.transaction.support.TransactionTemplate;
import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest(properties={"docket.reviewer=registry","docket.zero-fee-rehearsal=true"})
@AutoConfigureMockMvc
class FilingTest {
    @org.springframework.boot.test.context.TestConfiguration
    static class Fixtures {
        @org.springframework.context.annotation.Bean
        @org.springframework.context.annotation.Primary
        Vault fixtureVault() {
            if (System.getenv("TEST_SCANNER") != null)
                return new Vault(System.getenv("TEST_SCANNER"), "docket-private", System.getenv().getOrDefault("TEST_S3",""));
            return new Vault("", "", "") {
                @Override String scan(byte[] bytes) { return "CLEAN"; }
            };
        }
    }
    @Autowired MockMvc http;
    @Autowired ObjectMapper json;
    @Autowired JdbcTemplate db;
    @Autowired TransactionTemplate tx;
    @Autowired Scope scope;
    @Autowired org.springframework.context.ConfigurableApplicationContext context;
    final String code = "f" + UUID.randomUUID().toString().substring(0, 10);
    final String root = "/v1/organisations";
    final String team = root + "/" + code + "/members";
    final String clients = "/v1/clients";
    final String cases = "/v1/matters";

    String call(MockHttpServletRequestBuilder req, String actor, String tenant, Object body, int expected) throws Exception {
        var response = http.perform(req.with(user(actor)).with(csrf()).header("X-Firm", tenant)
            .contentType("application/json").content(json.writeValueAsBytes(body)))
            .andExpect(status().is(expected)).andReturn().getResponse();
        return response.getContentAsString();
    }

    String id(String response) throws Exception {
        return json.readTree(response).get("id").asText();
    }

    void firm(String name) throws Exception {
        call(post(root), "owner", name, Map.of("code", name, "name", "Example"), 201);
    }

    String url;
    private String client;

    @org.junit.jupiter.api.BeforeEach
    void setup() throws Exception {
        firm(code);
        String grant = id(call(post(team), "owner", code, Map.of("user","lawyer","role","ADVOCATE"), 200));
        call(post(team + "/" + grant + "/accept"), "lawyer", code, null, 200);
        client = id(call(post(clients), "owner", code, Map.of("name","Demo"), 201));
        String matter = id(call(post(cases), "owner", code, Map.of("clientId",client,"title","Synthetic writ",
            "profileId","telangana-writ-demo","filingType","NEW","parties",List.of(Map.of("name","Demo"))), 201));
        call(post(cases + "/" + matter + "/assignments"), "owner", code, Map.of("user","lawyer"), 200);
        url = cases + "/" + matter + "/filing";
    }

    static byte[] pdf(int pages) throws Exception {
        try (var file = new org.apache.pdfbox.pdmodel.PDDocument(); var bytes = new java.io.ByteArrayOutputStream()) {
            for (int i = 0; i < pages; i++) {
                var page = new org.apache.pdfbox.pdmodel.PDPage();
                file.addPage(page);
                try (var pen = new org.apache.pdfbox.pdmodel.PDPageContentStream(file, page)) {
                    pen.beginText();
                    pen.setFont(new org.apache.pdfbox.pdmodel.font.PDType1Font(
                        org.apache.pdfbox.pdmodel.font.Standard14Fonts.FontName.HELVETICA), 12);
                    pen.newLineAtOffset(30, 700);
                    pen.showText("Synthetic exhibit " + i);
                    pen.newLineAtOffset(0,-20);
                    pen.showText("Petitioner: Mira Sen");
                    pen.endText();
                }
            }
            file.save(bytes);
            return bytes.toByteArray();
        }
    }

    void chunk(String path, int offset, byte[] bytes, int expected) throws Exception {
        http.perform(put(path).param("offset", "" + offset).with(user("owner")).with(csrf())
            .header("X-Firm",code).contentType("application/octet-stream").content(bytes))
            .andExpect(status().is(expected));
    }

    String upload(String kind, int pages) throws Exception {
        byte[] bytes = pdf(pages);
        String key = UUID.randomUUID().toString();
        var start = Map.of("id",key,"name",kind + ".pdf","kind",kind,"digest",Vault.digest(bytes),"size",bytes.length);
        String path = url + "/uploads/" + key;
        call(post(url + "/uploads"),"owner",code,start,200);
        chunk(path,0,Arrays.copyOf(bytes,100),200);
        chunk(path,0,Arrays.copyOf(bytes,100),409);
        assertEquals(100,json.readTree(call(post(url + "/uploads"),"owner",code,start,200)).get("received").asInt());
        call(post(path + "/finish"),"owner",code,null,409);
        chunk(path,100,Arrays.copyOfRange(bytes,100,bytes.length),200);
        assertTrue(call(post(path + "/finish"),"owner",code,null,200).contains("READY"));
        var response = http.perform(get(url + "/documents/" + key).with(user("owner")).header("X-Firm",code))
            .andExpect(status().isOk()).andReturn().getResponse();
        assertArrayEquals(bytes, response.getContentAsByteArray());
        return key;
    }

    @Test
    void fullJourney() throws Exception {
        String petition = upload("PETITION",9);
        String affidavit = upload("AFFIDAVIT",1);
        String base = url + "/packets";
        call(post(base),"owner",code,Map.of("order",List.of(petition,affidavit)),409);
        String exhibit = upload("ANNEXURE",1);
        assertTrue(call(get(url).param("q","exhibit"),"owner",code,null,200).contains(exhibit));
        call(get(url),"outsider",code,null,404);
        call(get(url),"owner",code+"x",null,404);
        var build = Map.of("order",List.of(petition,affidavit,exhibit));
        String first = call(post(base),"owner",code,build,201);
        assertTrue(first.contains("pp. 12-12"));
        String path = base + "/" + id(first);
        String tag = json.readTree(first).get("digest").toString();
        var review = Map.of("note","Reviewed test checklist");
        call(post(path+"/approve").header("If-Match",tag),"owner",code,review,403);
        call(post(path+"/approve").header("If-Match","wrong"),"lawyer",code,review,412);
        call(post(path+"/approve").header("If-Match",tag),"lawyer",code,review,200);
        byte[] copy = http.perform(get(path).with(user("lawyer")).header("X-Firm",code))
            .andExpect(status().isOk()).andReturn().getResponse().getContentAsByteArray();
        try (var pdf = org.apache.pdfbox.Loader.loadPDF(copy)) {
            assertEquals(12, pdf.getNumberOfPages());
            var last = pdf.getDocumentCatalog().getDocumentOutline().getLastChild();
            assertEquals(11, pdf.getPages().indexOf(last.findDestinationPage(pdf)));
            assertTrue(new org.apache.pdfbox.text.PDFTextStripper().getText(pdf).contains("SIMULATION ONLY"));
        }
        for (int i=0;i<2;i++) call(post(path+"/rehearse").header("If-Match",tag),"lawyer",code,null,200);
        String registry = path + "/registry";
        var receive = Map.of("action","RECEIVE");
        call(post(registry),"lawyer",code,receive,403);
        call(get(registry),"registry",code,null,404);
        String receipt = call(post(registry),"registry",code,receive,200);
        String serviceKey=UUID.randomUUID().toString();
        org.springframework.boot.test.util.TestPropertyValues.of("docket.receipt-firm="+code,"docket.receipt-token="+serviceKey).applyTo(context);
        var recovered=http.perform(get("/v1/internal/receipts/SIM-R-"+id(first)).header("X-Firm",code)
            .header("Authorization","Bearer "+serviceKey)).andExpect(status().isOk()).andReturn().getResponse();
        assertEquals("RECEIVED",json.readTree(recovered.getContentAsString()).get("status").asText());
        assertEquals("SIM-R-"+id(first),json.readTree(recovered.getContentAsString()).get("receiptId").asText());
        call(get(registry),"registry",code,null,200);
        call(get(registry),"lawyer",code,null,403);
        assertEquals(receipt,call(post(registry),"registry",code,receive,200));
        call(post(registry),"registry",code,Map.of("action","RETURN","page",12),400);
        call(post(registry),"registry",code,Map.of("action","RETURN","page",12,"note","Clarify exhibit",
            "extra",List.of(Map.of("category","INDEX","page",1,"note","Correct index"))),200);
        call(post(path+"/findings/2"),"lawyer",code,Map.of("subject","outsider"),409);
        call(post(path+"/findings/2"),"lawyer",code,Map.of("subject","lawyer"),200);
        String job="/v1/jobs/"+id(first);
        var statusRow=json.readTree(call(get(job),"lawyer",code,null,200));
        assertEquals("RETURNED",statusRow.get("status").asText());
        assertEquals(100,statusRow.get("progress").asInt());
        assertTrue(call(get(job),"stranger",code,null,404).contains("traceId"));
        String resolve="/v1/findings/"+statusRow.at("/findings/1/id").asText()+"/resolve";
        var answer=Map.of("reason","Update page reference");
        call(post(resolve),"owner",code,answer,404);
        call(post(resolve),"lawyer",code,Map.of("reason"," "),400);
        assertTrue(call(post(resolve),"lawyer",code,answer,200).contains("PENDING_REVIEW"));
        call(post(resolve),"lawyer",code,answer,404);
        String token=serviceKey;
        String lookup="/v1/internal/receipts/SIM-R-"+id(first);
        http.perform(get(lookup).header("X-Firm",code)).andExpect(status().isUnauthorized());
        http.perform(get(lookup).header("X-Firm",code+"x").header("Authorization","Bearer "+token)).andExpect(status().isUnauthorized());
        var resultRow=http.perform(get(lookup).header("X-Firm",code).header("Authorization","Bearer "+token))
            .andExpect(status().isOk()).andReturn().getResponse();
        assertEquals("RETURNED",json.readTree(resultRow.getContentAsString()).get("status").asText());
        assertEquals(2,json.readTree(call(get(url),"lawyer",code,null,200)).get("findings").size());
        assertTrue(call(get("/v1/finance/desk"),"owner",code,null,200).contains("INDEX"));
        call(post(base),"owner",code,Map.of("order",build.get("order"),"resolution","No changes"),400);
        call(post(base),"owner",code,Map.of("order",build.get("order"),"resolution","Nothing\nNo changes"),409);
        String reminders = call(get("/v1/dispatch/reminders"),"lawyer",code,null,200);
        assertEquals(1,json.readTree(reminders).size());
        assertFalse(reminders.contains("Clarify exhibit"));
        String replacement = upload("PETITION",10);
        String second = call(post(base),"owner",code,Map.of("order",List.of(replacement,affidavit,exhibit),
            "resolution","Added explanatory page\nFixed index"),201);
        assertTrue(second.contains("pp. 13-13"));
        assertEquals("[]",call(get("/v1/dispatch/reminders"),"lawyer",code,null,200));
        String revised = base + "/" + id(second);
        String next = json.readTree(second).get("digest").toString();
        call(post(revised+"/approve").header("If-Match",tag),"lawyer",code,review,412);
        call(post(revised+"/approve").header("If-Match",next),"lawyer",code,review,200);
        call(post(revised+"/rehearse").header("If-Match",next),"lawyer",code,null,200);
        call(post(revised+"/registry"),"registry",code,receive,200);
        var register = Map.of("action","REGISTER");
        String result = call(post(revised+"/registry"),"registry",code,register,200);
        assertTrue(result.contains("SIM-REG-"));
        var child = new HashMap<String,Object>(Map.of("clientId",client,"title","Follow-up",
            "profileId","telangana-writ-demo","filingType","SUBSEQUENT","parties",List.of(Map.of("name","Demo"))));
        child.put("parentRef","unknown");
        call(post(cases),"owner",code,child,400);
        child.put("parentRef",json.readTree(result).get("registration").asText());
        String childId = id(call(post(cases),"owner",code,child,201));
        assertTrue(call(get(cases+"/"+childId+"/filing"),"owner",code,null,200).contains("FOLLOWUP"));
        assertEquals(result,call(post(revised+"/registry"),"registry",code,register,200));
        assertTrue(call(get(url),"owner",code,null,200).contains("\"previous\":\"" + id(first)));
    }

    @Test
    void corruptOrUnavailable() throws Exception {
        assertEquals("QUARANTINED",new Vault("/unavailable/scanner","","").scan(pdf(1)));
        byte[] bytes = pdf(1);
        String key = UUID.randomUUID().toString();
        var body = Map.of("name","a.pdf","kind","ANNEXURE","digest","0".repeat(64),"size",bytes.length,"id",key);
        call(post(url+"/uploads"),"owner",code,body,200);
        chunk(url+"/uploads/"+key,0,bytes,200);
        assertTrue(call(post(url+"/uploads/"+key+"/finish"),"owner",code,null,200).contains("REJECTED"));
        call(get(url+"/documents/"+key),"owner",code,null,409);
    }

    @Test
    void limitsAndSupersession() throws Exception {
        var spec = new HashMap<String,Object>();
        spec.put("id",UUID.randomUUID());
        spec.put("name","x".repeat(42)+".pdf");
        spec.put("kind","PETITION");
        spec.put("size",1);
        spec.put("digest","0".repeat(64));
        call(post(url+"/uploads"),"owner",code,spec,400);
        spec.put("name","x".repeat(41)+".pdf");
        spec.put("size",25000001);
        call(post(url+"/uploads"),"owner",code,spec,400);
        spec.put("size",25000000);
        call(post(url+"/uploads"),"owner",code,spec,200);
        var files = List.of(upload("PETITION",1),upload("AFFIDAVIT",1),upload("ANNEXURE",1));
        String packet = call(post(url+"/packets"),"owner",code,Map.of("order",files),201);
        String path = url+"/packets/"+id(packet);
        String tag = json.readTree(packet).get("digest").toString();
        call(post(path+"/approve").header("If-Match",tag),"lawyer",code,Map.of("note","Reviewed"),200);
        upload("ANNEXURE",2);
        call(post(path+"/rehearse").header("If-Match",tag),"lawyer",code,null,412);
    }

    final String dispatch = "/v1/dispatch/";
    String jobs;
    String packet;

    void approvePacket() throws Exception {
        jobs = dispatch + "matter/" + url.split("/")[3];
        var build = Map.of("order",List.of(upload("PETITION",1),upload("AFFIDAVIT",1),upload("ANNEXURE",1)));
        String first = call(post(url+"/packets"),"owner",code,build,201);
        packet = id(first);
        call(post(url+"/packets/"+packet+"/approve").header("If-Match",json.readTree(first).get("digest").toString()),
            "lawyer",code,Map.of("note","Checked synthetic packet"),200);
    }

    String assign(String kind, String user) throws Exception {
        String key = UUID.randomUUID().toString();
        var job = Map.of("packet",packet,"id",key,"kind",kind,"recipient",user,"instructions","Desk A",
            "inventory",kind.equals("PHYSICAL") ? "A,B" : "");
        call(post(jobs),"owner",code,job,404);
        for (int i=0;i<2;i++) assertEquals(key,id(call(post(jobs),"lawyer",code,job,200)));
        return dispatch + key;
    }

    void step(String path, String actor, int rev, String action, String items, int status) throws Exception {
        call(post(path+"/events"),actor,code,Map.of("action",action,"revision",rev,"proof","REF-"+rev,
            "inventory",items),status);
    }

    @Test
    void delivery() throws Exception {
        approvePacket();
        for (String user : List.of("alice","bob","carol")) {
            String link = assign("ELECTRONIC",user);
            call(get(link+"/copy"),"intruder",code,null,404);
            call(get(link+"/copy"),user,code+"x",null,404);
            var copy = http.perform(get(link+"/copy").with(user(user)).header("X-Firm",code))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsByteArray();
            String inbox = call(get(dispatch+"inbox"),user,code,null,200);
            assertArrayEquals(http.perform(get(url+"/packets/"+packet).with(user("lawyer")).header("X-Firm",code))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsByteArray(),copy);
            assertFalse(inbox.contains(packet));
            step(link,user,0,user.equals("carol")?"BOUNCE":"ACK","",200);
            call(get(link+"/copy"),user,code,null,404);
        }
        var rows = json.readTree(call(get(jobs),"lawyer",code,null,200)).get("jobs");
        assertEquals(3,rows.size());
        assertEquals(2,rows.findValuesAsText("action").stream().filter("ACK"::equals).count());
        String path = dispatch+rows.findParents("action").stream()
            .filter(n -> n.get("action").asText().equals("BOUNCE")).findFirst().orElseThrow().get("id").asText();
        step(path,"lawyer",1,"RETRY","",200);
        step(path,"lawyer",1,"REVOKE","",409);
        step(path,"lawyer",2,"REVOKE","",200);
        call(get(path+"/copy"),"carol",code,null,404);
    }

    @Test
    void custody() throws Exception {
        approvePacket();
        var vendor = Map.of("subject","runner","kind","PHYSICAL","label","Local courier");
        call(post(dispatch+"vendors/add"),"runner",code,vendor,404);
        call(post(dispatch+"vendors/add"),"owner",code,vendor,200);
        String path = assign("PHYSICAL","runner");
        call(put(url.replace("/filing","")),"owner",code,Map.of("version",1,"status","CLOSED"),409);
        step(path,"runner",0,"PICKUP","A",409);
        step(path,"runner",0,"PICKUP","B,A",200);
        step(path,"lawyer",1,"CLOSE","A,B",409);
        step(path,"runner",1,"HANDOFF","A,B",200);
        step(path,"lawyer",2,"CLOSE","A",409);
        step(path,"lawyer",2,"CLOSE","A,B",200);
        String other = assign("PHYSICAL","runner");
        step(other,"runner",0,"PICKUP","A,B",200);
        call(post(dispatch+"vendors/disable"),"owner",code,vendor,200);
        call(get(other+"/copy"),"runner",code,null,404);
        step(other,"runner",1,"HANDOFF","A,B",404);
        step(other,"lawyer",1,"RECOVER","A,B",200);
        step(other,"lawyer",2,"CLOSE","A,B",200);
        call(post(dispatch+"vendors/add"),"owner",code,Map.of("subject","driver","kind","PHYSICAL","label","Driver"),200);
        String split = assign("PHYSICAL","driver");
        step(split,"driver",0,"PICKUP","A,B",200);
        step(split,"driver",1,"PARTIAL","B",200);
        step(split,"driver",2,"PARTIAL","B",409);
        step(split,"lawyer",2,"CLOSE","A,B",409);
        step(split,"driver",2,"RETURN","A",200);
        step(split,"lawyer",3,"CLOSE","A,B",200);
    }

    @Test
    void attempts() throws Exception {
        approvePacket();
        call(post(dispatch+"vendors/add"),"owner",code,Map.of("subject","agent","kind","PROCESS","label","Agent"),200);
        String path = assign("PROCESS","agent");
        step(path,"agent",0,"FAIL","",200);
        step(path,"lawyer",1,"RETRY","",200);
        step(path,"agent",2,"FAIL","",200);
        step(path,"lawyer",3,"RETRY","",200);
        step(path,"agent",4,"REPORT","",200);
        call(post(path+"/events"),"lawyer",code,Map.of("revision",5,"action","REVIEWED","proof"," "),400);
        step(path,"agent",5,"REVIEWED","",404);
        step(path,"lawyer",5,"REVIEWED","",200);
        assertEquals(List.of("ASSIGNED","FAIL","RETRY","FAIL","RETRY","REPORT","REVIEWED"),
            json.readTree(call(get(jobs),"lawyer",code,null,200)).get("history").findValuesAsText("action"));
    }

    @Test
    void profileAndTimeline() throws Exception {
        approvePacket();
        var input = Map.of("profile","telangana-writ-demo","extra",true,"source","Synthetic exercise B");
        String rule = url+"/rules/"+id(call(post(url+"/rules"),"owner",code,input,200));
        call(post(url+"/rules"),"owner",code,input,409);
        call(post(rule+"/publish"),"owner",code,null,404);
        call(post(rule+"/publish"),"lawyer",code,null,200);
        String desk = call(get(url),"lawyer",code,null,200);
        assertTrue(desk.contains("SUPERSEDED") && desk.contains("VAKALATNAMA"));
        var note = Map.of("kind","HEARING","date","2027-01-04","reference","Synthetic schedule");
        call(post(url+"/notes"),"outsider",code,note,404);
        call(post(url+"/notes"),"owner",code,note,200);
        assertTrue(call(get(url),"lawyer",code,null,200).contains("Synthetic schedule"));
        String district = id(call(post(cases),"owner",code,Map.of("clientId",client,"title","Suit",
            "profileId","district-civil-demo","filingType","NEW","parties",List.of(Map.of("name","Demo"))),201));
        url = cases+"/"+district+"/filing";
        call(post(url+"/packets"),"owner",code,Map.of("order",List.of(upload("PETITION",1),upload("ANNEXURE",1))),201);
    }

    @Test
    void expiryAndCompetingUpdates() throws Exception {
        approvePacket();
        UUID expired = UUID.randomUUID();
        tx.executeWithoutResult(status -> {
            UUID tenant = scope.bind(code);
            db.update("""
                insert into dispatch(firm_id,id,matter_id,packet_id,kind,recipient,issuer,instructions,inventory,expires)
                values (?,?,?,?,'ELECTRONIC','guest','lawyer','Synthetic','','2000-01-01')
                """,tenant,expired,UUID.fromString(url.split("/")[3]),UUID.fromString(packet));
            db.update("insert into dispatch_event(firm_id,job,revision,actor,action,proof) values (?,?,0,'lawyer','ASSIGNED','ref')",
                tenant,expired);
        });
        call(get(dispatch+expired+"/copy"),"guest",code,null,404);
        assertEquals("[]",call(get(dispatch+"inbox"),"guest",code,null,200));
        step(dispatch+expired,"guest",0,"ACK","",404);
        String path = assign("ELECTRONIC","guest");
        firm(code+"b");
        call(get(path+"/copy"),"guest",code+"b",null,404);
        var gate = new java.util.concurrent.CyclicBarrier(2);
        java.util.concurrent.Callable<Integer> revoke = () -> {
            gate.await(5,java.util.concurrent.TimeUnit.SECONDS);
            return http.perform(post(path+"/events").with(user("lawyer")).with(csrf()).header("X-Firm",code)
                .contentType("application/json").content(json.writeValueAsBytes(Map.of("revision",0,"action","REVOKE","proof","ref"))))
                .andReturn().getResponse().getStatus();
        };
        try (var workers = java.util.concurrent.Executors.newFixedThreadPool(2)) {
            var first = workers.submit(revoke);
            var second = workers.submit(revoke);
            assertEquals(Set.of(200,409),Set.of(first.get(),second.get()));
        }
    }

    @Test
    void evidenceAndZeroFee() throws Exception {
        approvePacket();
        String path=assign("ELECTRONIC","recipient");
        var bill=json.readTree(call(post("/v1/finance/matter/"+url.split("/")[3]+"/invoice/"+packet),"lawyer",code,null,200));
        assertEquals(0,bill.at("/invoice/total").asLong());
        assertEquals(0,bill.get("orders").size());
        String order="/v1/finance/matter/"+url.split("/")[3]+"/orders/"+bill.at("/invoice/id").asText();
        call(post(order),"lawyer",code,Map.of("id",UUID.randomUUID(),"kind","PAY","amount",1,"component","TOTAL"),409);
        byte[] valid=pdf(1);
        for (byte[] bytes:List.of(new byte[]{1,2,3},valid)) {
            var change=new org.springframework.mock.web.MockMultipartFile("change","","application/json",
                json.writeValueAsBytes(Map.of("action","ACK","revision",0,"proof","Receipt")));
            http.perform(multipart(path+"/evidence").file("file",bytes).file(change).with(user("recipient"))
                .with(csrf()).header("X-Firm",code)).andExpect(status().is(bytes==valid?200:400));
        }
        String proof=path+"/evidence/1";
        call(get(proof),"recipient",code,null,404);
        assertArrayEquals(valid,http.perform(get(proof).with(user("lawyer")).header("X-Firm",code))
            .andExpect(status().isOk()).andReturn().getResponse().getContentAsByteArray());
        assertTrue(call(get(jobs),"lawyer",code,null,200).contains(Vault.digest(valid)));
    }

    @Test
    void manualPartyReviewAndIsolation() throws Exception {
        approvePacket();
        var docs=json.readTree(call(get(url),"lawyer",code,null,200)).get("documents");
        String doc=docs.get(0).get("id").asText();
        String ai=url.replace("/filing","/intelligence");
        var manual=Map.of("version",1,"party",0,"page",1,"decision","MANUAL","value","Verified Person");
        call(get(ai+"/review"),"owner",code,null,404);
        call(post(ai+"/"+doc+"/review"),"owner",code,manual,404);
        call(post(ai+"/"+doc+"/analyze"),"outsider",code,null,404);
        call(post(ai+"/"+doc+"/review"),"lawyer",code,manual,200);
        call(post(ai+"/"+doc+"/review"),"lawyer",code,manual,409);
        var desk=json.readTree(call(get(ai+"/review"),"lawyer",code,null,200));
        assertEquals("Verified Person",desk.at("/parties/0/name").asText());
        assertEquals(2,desk.get("version").asInt());
        assertTrue(call(get(url),"lawyer",code,null,200).contains("SUPERSEDED"));
        assertThrows(IllegalStateException.class,()->new LocalModel(json,"/missing/python","none").run(Map.of()));
    }

    @Test
    @org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable(named="TEST_AI", matches="1")
    void localIntelligence() throws Exception {
        String doc=upload("PETITION",1);
        String ai=url.replace("/filing","/intelligence");
        var result=json.readTree(call(post(ai+"/"+doc+"/analyze"),"lawyer",code,null,200));
        assertEquals("Mira Sen",result.at("/pages/0/entities/0/value").asText());
        assertEquals(result,json.readTree(call(post(ai+"/"+doc+"/analyze"),"owner",code,null,200)));
        var query=Map.of("query","claimant","rules",false);
        String hit=call(post(ai+"/search"),"lawyer",code,query,200);
        assertTrue(hit.contains(doc+"#p1") && hit.contains("Mira Sen"));
        firm(code+"b");
        call(post(ai+"/search"),"lawyer",code+"b",query,404);
        var accept=Map.of("version",1,"party",0,"page",1,"entity",0,"decision","ACCEPT","value","Forged");
        assertTrue(call(post(ai+"/"+doc+"/review"),"lawyer",code,accept,200).contains("Mira Sen"));
        call(post(ai+"/"+doc+"/review"),"lawyer",code,accept,409);
        upload("PETITION",1);
        call(post(ai+"/"+doc+"/analyze"),"lawyer",code,null,404);
        assertFalse(call(post(ai+"/search"),"lawyer",code,query,200).contains(doc));
    }

    @Test
    void scopedPagePreview() throws Exception {
        String path=url+"/documents/"+upload("ANNEXURE",2)+"/pages/";
        call(get(path+"1"),"outsider",code,null,404);
        call(get(path+"3"),"lawyer",code,null,400);
        var result=http.perform(get(path+"2").with(user("lawyer")).header("X-Firm",code))
            .andExpect(status().isOk()).andReturn().getResponse();
        assertEquals("image/png",result.getContentType());
        var image=javax.imageio.ImageIO.read(new java.io.ByteArrayInputStream(result.getContentAsByteArray()));
        assertTrue(image.getHeight()<=1400 && image.getWidth()<=1400);
    }

    @Test
    @org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable(named="TEST_AI",matches="1")
    void lateJobAfterCorrection(@Autowired Matters cases,@Autowired Team roles,@Autowired Vault vault) throws Exception {
        String doc=upload("PETITION",1);
        var ai=url.replace("/filing","/intelligence");
        LocalModel delayed=new LocalModel(json,System.getenv().getOrDefault("DOCKET_PYTHON","python3"),
                System.getenv().getOrDefault("DOCKET_WORKER","../intelligence/worker.py")) {
            @Override com.fasterxml.jackson.databind.JsonNode run(Object job) {
                var result=super.run(job);
                try {
                    call(post(ai+"/"+doc+"/review"),"lawyer",code,
                        Map.of("version",1,"party",0,"page",1,"decision","MANUAL","value","Human revision"),200);
                } catch (Exception e) { throw new AssertionError(e); }
                return result;
            }
        };
        var controller=new Intelligence(cases,roles,scope,vault,delayed,db,json,tx);
        var conflict=assertThrows(IllegalStateException.class,()->controller.analyze(code,
            UUID.fromString(url.split("/")[3]),UUID.fromString(doc),()->"lawyer"));
        assertTrue(conflict.getMessage().contains("Stale result"));
        assertTrue(call(get(ai+"/review"),"lawyer",code,null,200).contains("Human revision"));
        tx.executeWithoutResult(s->assertEquals(0,db.queryForObject("select count(*) from analysis where firm_id=?",
            Integer.class,scope.bind(code))));
    }

    @Test
    @org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable(named="TEST_S3",matches=".+")
    void storageBoundary() throws Exception {
        var vault=new Vault(System.getenv("TEST_SCANNER"),"docket-private",System.getenv("TEST_S3"));
        assertEquals("REJECTED",vault.scan("DOCKET_SCAN_TEST_MARKER".getBytes(java.nio.charset.StandardCharsets.US_ASCII)));
        String doc=upload("PETITION",1);
        String key=tx.execute(s->db.queryForObject("select storage_key from document_version where firm_id=? and id=?",
            String.class,scope.bind(code),UUID.fromString(doc)));
        assertNotNull(key);
        var request=java.net.http.HttpRequest.newBuilder(java.net.URI.create(System.getenv("TEST_S3")+"/docket-private/"+key)).build();
        try (var client=java.net.http.HttpClient.newHttpClient()) {
            assertEquals(403,client.send(request,java.net.http.HttpResponse.BodyHandlers.discarding()).statusCode());
        }
    }
}
