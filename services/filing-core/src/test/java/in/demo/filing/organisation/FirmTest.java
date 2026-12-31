package in.demo.filing.organisation;

import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;
import java.time.*;
import java.util.NoSuchElementException;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.security.test.context.support.WithMockUser;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;
import static in.demo.filing.organisation.Team.Role.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class FirmUnitTest {
    @Test
    void invalidNameNeverWrites() {
        var repo = mock(FirmRepository.class);
        var service = new FirmService(repo);
        assertThrows(IllegalArgumentException.class, () -> service.create("hyd", "  ", "owner", null));
        verifyNoInteractions(repo);
    }

    @Test
    void singleWinner() {
        var repo = new MemoryFirmRepository();
        var firm = new Firm("hyd", "Demo", "demo-owner", false, 1);
        long winners = IntStream.range(0, 32).parallel().filter(i -> repo.insert(firm, null)).count();
        assertEquals(1, winners);
    }
}

@SpringBootTest
@AutoConfigureMockMvc
@org.springframework.transaction.annotation.Transactional
class FirmTest {
    @Autowired MockMvc http;
    final String url = "/v1/organisations";
    final String code = "t" + java.util.UUID.randomUUID().toString().substring(0, 10);
    final String body = "{\"code\":\"" + code + "\",\"name\":\" Demo \"}";

    @Test
    void anonymous() throws Exception {
        http.perform(get(url)).andExpect(status().isUnauthorized());
    }

    @Test
    @WithMockUser("owner")
    void lifecycle() throws Exception {
        http.perform(post(url)).andExpect(status().isForbidden());
        http.perform(post(url).with(csrf()).contentType("application/json").content("{}"))
            .andExpect(status().isBadRequest());
        http.perform(post(url).with(csrf()).contentType("application/json").content(body))
            .andExpect(status().isCreated()).andExpect(content().string(org.hamcrest.Matchers.containsString("\"Demo\"")));
        http.perform(post(url).with(csrf()).contentType("application/json").content(body))
            .andExpect(status().isConflict());
        String item = url + "/" + code;
        http.perform(get(url).with(user("other" + code))).andExpect(content().string("[]"));
        http.perform(get(item).with(user("other" + code))).andExpect(status().isNotFound());
        http.perform(get(url + "/absent")).andExpect(status().isNotFound());
        String edit = "{\"name\":\"City Demo\",\"archived\":true,\"version\":1}";
        http.perform(put(item).with(csrf()).contentType("application/json").content(edit))
            .andExpect(status().isOk()).andExpect(content().string(org.hamcrest.Matchers.containsString("\"version\":2")));
        http.perform(put(item).with(csrf()).contentType("application/json").content(edit))
            .andExpect(status().isConflict());
        http.perform(put(item).with(csrf()).contentType("application/json")
            .content(edit.replace("true", "false").replace("1", "2")))
            .andExpect(status().isOk()).andExpect(content().string(org.hamcrest.Matchers.containsString("\"archived\":false")));
    }
}

@SpringBootTest
@org.springframework.transaction.annotation.Transactional
class TeamTest {
    @Autowired org.springframework.jdbc.core.JdbcTemplate db;
    Team team;
    @org.junit.jupiter.api.BeforeEach void setup() {
        team = new Team(db, new Scope(db), clock);
        db.update("insert into firm(code,name,owner,original_name) values ('unit','Demo','owner','Demo')");
    }
    InstantSource clock = mock(InstantSource.class);
    Firm firm = new Firm("unit", "Demo", "owner", false, 1);

    @Test
    void scopedLifecycle() {
        when(clock.instant()).thenReturn(Instant.EPOCH);
        var invite = team.invite(firm, "owner", "admin", ADMIN);
        assertNull(team.role(firm, "admin"));
        assertThrows(NoSuchElementException.class, () -> team.accept(firm, "wrong", invite.id()));
        team.accept(firm, "admin", invite.id());
        assertEquals(ADMIN, team.role(firm, "admin"));
        assertThrows(IllegalStateException.class, () -> team.accept(firm, "admin", invite.id()));
        assertThrows(NoSuchElementException.class, () -> team.invite(firm, "admin", "peer", ADMIN));
        var pending = team.invite(firm, "admin", "clerk", CLERK);
        team.remove(firm, "owner", invite.id());
        assertNull(team.role(firm, "admin"));
        assertThrows(NoSuchElementException.class, () -> team.accept(firm, "clerk", pending.id()));
    }

    @Test
    void expiryBoundary() {
        when(clock.instant()).thenReturn(Instant.EPOCH, Instant.EPOCH.plusSeconds(86400));
        var invite = team.invite(firm, "owner", "lawyer", ADVOCATE);
        assertThrows(IllegalStateException.class, () -> team.accept(firm, "lawyer", invite.id()));
    }
}
