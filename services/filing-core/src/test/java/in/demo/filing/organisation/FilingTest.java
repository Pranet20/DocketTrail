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

    private String url;

    @org.junit.jupiter.api.BeforeEach
    void setup() throws Exception {
        firm(code);
        String grant = id(call(post(team), "owner", code, Map.of("user","lawyer","role","ADVOCATE"), 200));
        call(post(team + "/" + grant + "/accept"), "lawyer", code, null, 200);
        String client = id(call(post(clients), "owner", code, Map.of("name","Demo"), 201));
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
        call(get(registry),"registry",code,null,200);
        call(get(registry),"lawyer",code,null,403);
        assertEquals(receipt,call(post(registry),"registry",code,receive,200));
        call(post(registry),"registry",code,Map.of("action","RETURN","page",12),400);
        call(post(registry),"registry",code,Map.of("action","RETURN","page",12,"note","Clarify exhibit"),200);
        call(post(base),"owner",code,Map.of("order",build.get("order"),"resolution","No changes"),409);
        String replacement = upload("PETITION",10);
        String second = call(post(base),"owner",code,Map.of("order",List.of(replacement,affidavit,exhibit),
            "resolution","Added explanatory page"),201);
        assertTrue(second.contains("pp. 13-13"));
        String revised = base + "/" + id(second);
        String next = json.readTree(second).get("digest").toString();
        call(post(revised+"/approve").header("If-Match",tag),"lawyer",code,review,412);
        call(post(revised+"/approve").header("If-Match",next),"lawyer",code,review,200);
        call(post(revised+"/rehearse").header("If-Match",next),"lawyer",code,null,200);
        call(post(revised+"/registry"),"registry",code,receive,200);
        var register = Map.of("action","REGISTER");
        String result = call(post(revised+"/registry"),"registry",code,register,200);
        assertTrue(result.contains("SIM-REG-"));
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
}
