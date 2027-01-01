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

@SpringBootTest(properties={"docket.demo-base=50000","docket.demo-page=125","docket.zero-fee-rehearsal=true","docket.reviewer=registry"})
@AutoConfigureMockMvc
@Import(FilingTest.Fixtures.class)
class FinanceTest {
    @Autowired AutowireCapableBeanFactory factory;
    final FilingTest f=new FilingTest();
    final String root="/v1/finance/";
    String orders;
    String bill;
    String tag;

    @BeforeEach
    void setup() throws Exception {
        factory.autowireBean(f);
        f.setup();
        f.approvePacket();
        String path=root+"matter/"+f.url.split("/")[3]+"/";
        bill=path+"invoice/"+f.packet;
        String data=f.call(post(bill),"lawyer",f.code,null,200);
        assertEquals(50500,f.json.readTree(data).at("/invoice/total").asInt());
        orders=path+"orders/"+f.json.readTree(data).at("/invoice/id").asText();
        tag=f.json.readTree(f.call(get(f.url),"lawyer",f.code,null,200)).at("/packets/0/digest").toString();
    }

    String request(String kind,String component,int amount,int status) throws Exception {
        String id=UUID.randomUUID().toString();
        var input=Map.of("id",id,"kind",kind,"component",component,"amount",amount);
        f.call(post(orders),"lawyer",f.code,input,status);
        if (status==200) f.call(post(orders),"lawyer",f.code,input,200);
        return root+"orders/"+id;
    }

    Map<String,Object> report(int amount,String ref,String outcome) {
        return Map.of("id",UUID.randomUUID(),"amount",amount,"currency","INR","reference",ref,"outcome",outcome);
    }

    void queue(int status) throws Exception {
        f.call(post(f.url+"/packets/"+f.packet+"/rehearse").header("If-Match",tag),"lawyer",f.code,null,status);
    }

    @Test
    void mismatchLookupReplayAndIsolation() throws Exception {
        f.firm(f.code+"b");
        f.call(post(bill),"lawyer",f.code+"b",null,404);
        f.call(get(root+"desk"),"lawyer",f.code,null,404);
        f.call(post(orders),"lawyer",f.code,Map.of("id",UUID.randomUUID(),"kind","PAY","component","TOTAL","amount",50500.2),400);
        request("PAY","TOTAL",40000,409);
        String pay=request("PAY","TOTAL",50500,200);
        var mismatch=report(50499,"ref1","SETTLED");
        f.call(post(pay+"/report"),"lawyer",f.code,mismatch,404);
        f.call(post(pay+"/report"),"owner",f.code+"b",mismatch,404);
        assertTrue(f.call(post(pay+"/report"),"owner",f.code,mismatch,200).contains("UNKNOWN"));
        queue(409);
        f.call(post(f.jobs),"lawyer",f.code,Map.of("id",UUID.randomUUID(),"packet",f.packet,"kind","ELECTRONIC",
            "recipient","guest","instructions","Review"),409);
        request("PAY","TOTAL",50500,409);
        var settled=report(50500,"ref1","SETTLED");
        f.call(post(pay+"/report"),"owner",f.code,settled,409);
        f.call(post(pay+"/lookup"),"owner",f.code,report(50500,"wrong","SETTLED"),409);
        for(int i=0;i<2;i++) f.call(post(pay+"/lookup"),"owner",f.code,settled,200);
        queue(200);
        var desk=f.json.readTree(f.call(get(root+"desk"),"owner",f.code,null,200));
        assertEquals(1,desk.get("journal").size());
        assertEquals(50500,desk.at("/journal/0/paise").asInt());
        assertFalse(desk.toString().contains("AFFIDAVIT"));
    }

    @Test
    void waiverAndTickets() throws Exception {
        String first=request("WAIVER","TOTAL",50500,200);
        f.call(post(first+"/approve"),"lawyer",f.code,null,404);
        f.call(post(first+"/decline"),"owner",f.code,null,200);
        queue(409);
        String next=request("WAIVER","TOTAL",50500,200);
        f.call(post(next+"/approve"),"owner",f.code,null,200);
        queue(200);
        request("REFUND","BASE",1,409);
        String job=f.assign("ELECTRONIC","guest");
        String ticket=root+"tickets/"+job.substring(job.lastIndexOf('/')+1);
        var issue=Map.of("revision",0,"category","ACCESS");
        f.call(post(ticket+"/open"),"outsider",f.code,issue,409);
        f.call(post(ticket+"/open"),"guest",f.code,issue,200);
        f.call(post(ticket+"/open"),"guest",f.code,issue,409);
        f.call(post(ticket+"/resolve"),"owner",f.code,issue,200);
        var desk=f.json.readTree(f.call(get(root+"desk"),"owner",f.code,null,200));
        assertTrue(desk.at("/tickets/0/resolved").asBoolean());
        assertEquals(0,desk.get("journal").size());
    }

    @Test
    void competingRefunds() throws Exception {
        String pay=request("PAY","TOTAL",50500,200);
        f.call(post(pay+"/report"),"owner",f.code,report(50500,"P1","SETTLED"),200);
        var gate=new CyclicBarrier(2);
        Callable<Integer> reserve=()->{
            gate.await(5,TimeUnit.SECONDS);
            return f.http.perform(post(orders).with(user("lawyer")).with(csrf()).header("X-Firm",f.code)
                .contentType("application/json").content(f.json.writeValueAsBytes(Map.of("id",UUID.randomUUID(),
                    "kind","REFUND","component","BASE","amount",40000)))).andReturn().getResponse().getStatus();
        };
        try(var pool=Executors.newFixedThreadPool(2)) {
            var a=pool.submit(reserve);
            var b=pool.submit(reserve);
            assertEquals(Set.of(200,409),Set.of(a.get(),b.get()));
        }
        var desk=f.json.readTree(f.call(get(root+"desk"),"owner",f.code,null,200));
        String refund=root+"orders/"+desk.at("/orders/0/id").asText();
        var settled=report(40000,"R1","SETTLED");
        f.call(post(refund+"/report"),"owner",f.code,settled,409);
        f.call(post(refund+"/approve"),"owner",f.code,null,200);
        f.call(post(refund+"/report"),"owner",f.code,report(40000,"P1","SETTLED"),409);
        f.call(post(refund+"/report"),"owner",f.code,report(40000,"R1","UNKNOWN"),200);
        request("REFUND","BASE",10001,409);
        for(int i=0;i<2;i++) f.call(post(refund+"/lookup"),"owner",f.code,settled,200);
        request("REFUND","BASE",10000,200);
        request("REFUND","PAGES",501,409);
        request("REFUND","PAGES",500,200);
        queue(409);
        desk=f.json.readTree(f.call(get(root+"desk"),"owner",f.code,null,200));
        assertEquals(2,desk.get("journal").size());
        assertEquals("CLIENT_FUNDS",desk.at("/journal/0/debit").asText());
        assertEquals(40000,desk.at("/invoices/0/refunded").asInt());
        assertEquals(10500,desk.at("/invoices/0/reserved").asInt());
    }

    @Test
    void failedPaymentAndStatement() throws Exception {
        String first=request("PAY","TOTAL",50500,200);
        var wrong=new HashMap<>(report(50500,"A","SETTLED"));
        wrong.put("currency","USD");
        assertTrue(f.call(post(first+"/report"),"owner",f.code,wrong,200).contains("UNKNOWN"));
        f.call(post(first+"/lookup"),"owner",f.code,report(50500,"A","FAILED"),200);
        String next=request("PAY","TOTAL",50500,200);
        f.call(post(next+"/report"),"owner",f.code,report(50500,"B","SETTLED"),200);
        String refund=request("REFUND","BASE",100,200);
        f.call(post(refund+"/approve"),"owner",f.code,null,200);
        f.call(post(refund+"/report"),"owner",f.code,report(100,"C","SETTLED"),200);
        var b=new Finance.Line("B","INR",50500L);
        var c=new Finance.Line("C","INR",-100L);
        var path=root+"compare";
        f.call(post(path),"lawyer",f.code,List.of(b),404);
        f.call(post(path),"owner",f.code,List.of(b,b),400);
        var match=f.json.readTree(f.call(post(path),"owner",f.code,List.of(b,c),200));
        assertEquals("MATCH",match.get("B").asText());
        assertEquals("MATCH",match.get("C").asText());
        var diff=f.json.readTree(f.call(post(path),"owner",f.code,List.of(
            new Finance.Line("B","INR",50499L),new Finance.Line("D","INR",500L)),200));
        assertEquals("LEDGER_ONLY",diff.get("C").asText());
        assertEquals("EXTERNAL_ONLY",diff.get("D").asText());
        assertEquals("MISMATCH",diff.get("B").asText());
    }

    @Test
    void limitedRolesAndTopUp() throws Exception {
        for (String role:List.of("ACCOUNTANT","SUPPORT")) {
            String grant=f.id(f.call(post(f.team),"owner",f.code,Map.of("user",role,"role",role),200));
            f.call(post(f.team+"/"+grant+"/accept"),role,f.code,null,200);
            f.call(get(f.url),role,f.code,null,404);
        }
        f.call(get(root+"desk"),"SUPPORT",f.code,null,404);
        f.call(get(root+"tickets"),"ACCOUNTANT",f.code,null,404);
        f.call(get(root+"tickets"),"SUPPORT",f.code,null,200);
        f.call(get(root+"desk"),"ACCOUNTANT",f.code,null,200);
        String pay=request("PAY","TOTAL",50500,200);
        f.call(post(pay+"/report"),"ACCOUNTANT",f.code,report(50500,"PAY","SETTLED"),200);
        String refund=request("REFUND","BASE",10000,200);
        f.call(post(refund+"/approve"),"ACCOUNTANT",f.code,null,200);
        request("TOPUP","BASE",10000,409);
        f.call(post(refund+"/report"),"ACCOUNTANT",f.code,report(10000,"REF","SETTLED"),200);
        queue(409);
        request("TOPUP","BASE",10001,409);
        String topup=request("TOPUP","BASE",10000,200);
        request("TOPUP","BASE",10000,409);
        f.call(post(topup+"/report"),"ACCOUNTANT",f.code,report(10000,"TOP","SETTLED"),200);
        request("TOPUP","BASE",10000,409);
        queue(200);
        request("REFUND","BASE",50000,200);
    }
}
