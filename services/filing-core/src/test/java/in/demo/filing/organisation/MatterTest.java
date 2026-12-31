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

@SpringBootTest
@AutoConfigureMockMvc
class MatterTest {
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

    String join(String actor) throws Exception {
        String grant = id(call(post(team), "owner", code, Map.of("user", actor, "role", "CLERK"), 200));
        call(post(team + "/" + grant + "/accept"), actor, code, null, 200);
        return grant;
    }

    @Test
    void boundariesAndSuccession() throws Exception {
        firm(code);
        String other = code + "x";
        firm(other);
        String grant = join("first");
        join("second");
        String client = id(call(post(clients), "first", code, Map.of("name", "Alex"), 201));
        assertNotEquals(client, id(call(post(clients), "first", code, Map.of("name", "Alex"), 201)));
        var intake = Map.of("clientId", client, "title", "Petition", "profileId", "demo",
            "filingType", "NEW", "parties", List.of(Map.of("name", "Alex")));
        call(post(cases), "owner", other, intake, 404);
        String matter = id(call(post(cases), "first", code, intake, 201));
        String path = cases + "/" + matter;
        call(get(path), "second", code, null, 404);
        call(get(path), "owner", other, null, 404);
        assertFalse(call(get(cases), "second", code, null, 200).contains(matter));
        call(post(path + "/assignments"), "first", code, Map.of("user", "second"), 200);
        call(put(clients + "/" + client), "first", code, Map.of("name", "Changed", "version", 1), 200);
        assertEquals("Alex", json.readTree(call(get(path), "second", code, null, 200)).get("client_name").asText());
        var close = Map.of("status", "CLOSED", "version", 1);
        call(put(path), "second", code, close, 404);
        call(put(path), "first", code, close, 200);
        call(put(path), "first", code, Map.of("status", "OPEN", "version", 1), 409);
        call(delete(team + "/" + grant), "owner", code, null, 200);
        call(get(path), "first", code, null, 404);
        assertTrue(call(get(cases + "/unassigned"), "owner", code, null, 200).contains(matter));
        call(post(path + "/assignments"), "owner", code, Map.of("user", "second", "lead", true), 200);
        String reopened = call(put(path), "second", code, Map.of("status", "OPEN", "version", 4), 200);
        assertEquals("first", json.readTree(reopened).get("author").asText());
        join("first");
        call(get(path), "first", code, null, 404);
    }

    @Test
    void rowPolicyAndRollback() throws Exception {
        firm(code);
        firm(code + "x");
        String client = id(call(post(clients), "owner", code, Map.of("name", "Scoped"), 201));
        String count = "select count(*) from client where id=?::uuid";
        tx.executeWithoutResult(s -> {
            assertEquals(0, db.queryForObject(count, Integer.class, client));
            scope.bind(code);
            assertEquals(1, db.queryForObject(count, Integer.class, client));
            scope.bind(code + "x");
            assertEquals(0, db.queryForObject(count, Integer.class, client));
        });
        assertThrows(org.springframework.dao.DataAccessException.class, () -> tx.executeWithoutResult(s -> {
            UUID firm = scope.bind(code);
            db.update("insert into client(firm_id,name) values (?,?)", firm, "Rollback");
            scope.bind(code + "x");
            db.update("insert into client(firm_id,name) values (?,?)", firm, "Forbidden");
        }));
        assertFalse(call(get(clients), "owner", code, null, 200).contains("Rollback"));
        assertEquals(0, db.queryForObject(count, Integer.class, client));
    }

    @Test
    void onboardingReplay() throws Exception {
        String key = UUID.randomUUID().toString();
        var body = Map.of("code", code, "name", "Example");
        for (int i = 0; i < 2; i++)
            call(post(root).header("Idempotency-Key", key), "owner", code, body, 201);
        call(post(root).header("Idempotency-Key", key), "owner", code, Map.of("code", code, "name", "Other"), 409);
        assertEquals(1, db.queryForObject("select count(*) from firm where code=?", Integer.class, code));
    }

    @Test
    void concurrentReplay() throws Exception {
        String key = UUID.randomUUID().toString();
        var body = Map.of("code", code, "name", "Example");
        var start = new java.util.concurrent.CyclicBarrier(2);
        try (var workers = java.util.concurrent.Executors.newFixedThreadPool(2)) {
            java.util.concurrent.Callable<String> create = () -> {
                start.await(10, java.util.concurrent.TimeUnit.SECONDS);
                return call(post(root).header("Idempotency-Key", key), "owner", code, body, 201);
            };
            var first = workers.submit(create);
            var second = workers.submit(create);
            assertEquals(first.get(), second.get());
        }
        assertEquals(1, db.queryForObject("select count(*) from firm where code=?", Integer.class, code));
    }
}
