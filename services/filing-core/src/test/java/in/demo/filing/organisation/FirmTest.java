package in.demo.filing.organisation;

import java.util.Map;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.client.TestRestTemplate;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class FirmUnitTest {
    @Test
    void invalidNameNeverWrites() {
        var repo = mock(FirmRepository.class);
        var service = new FirmService(repo);
        assertThrows(IllegalArgumentException.class, () -> service.create("hyd", "  "));
        verifyNoInteractions(repo);
    }

    @Test
    void singleWinner() {
        var repo = new MemoryFirmRepository();
        var firm = new Firm("hyd", "Demo", "demo-owner", false, 1);
        long winners = IntStream.range(0, 32).parallel().filter(i -> repo.insert(firm)).count();
        assertEquals(1, winners);
    }
}

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class FirmTest {
    @Test
    void lifecycle(@Autowired TestRestTemplate http) {
        String url = "/v1/organisations";
        var input = Map.of("code", "hyd", "name", " Demo ");
        var result = http.postForEntity(url, input, Firm.class);
        assertEquals(201, result.getStatusCode().value());
        assertEquals("Demo", result.getBody().name());
        assertEquals(409, http.postForEntity(url, input, String.class).getStatusCode().value());
        assertEquals(400, http.postForEntity(url, Map.of(), String.class).getStatusCode().value());
        assertEquals(404, http.getForEntity(url + "/absent", String.class).getStatusCode().value());
        String item = url + "/hyd";
        var edit = Map.of("name", "City Demo", "archived", true, "version", 1);
        http.put(item, edit);
        var saved = http.getForObject(item, Firm.class);
        assertEquals(new Firm("hyd", "City Demo", "demo-owner", true, 2), saved);
        var stale = http.exchange(item, org.springframework.http.HttpMethod.PUT, new org.springframework.http.HttpEntity<>(edit), String.class);
        assertEquals(409, stale.getStatusCode().value());
        http.put(item, Map.of("name", "City Demo", "archived", false, "version", 2));
        assertFalse(http.getForObject(url, Firm[].class)[0].archived());
    }
}
