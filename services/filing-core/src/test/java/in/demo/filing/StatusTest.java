package in.demo.filing;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.client.TestRestTemplate;
import static org.junit.jupiter.api.Assertions.assertEquals;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class StatusTest {
    @Test
    void reportsOnlySimulationStatus(@Autowired TestRestTemplate http) {
        var response = http.getForEntity("/v1/system/status", java.util.Map.class);
        assertEquals(200, response.getStatusCode().value());
        assertEquals(java.util.Map.of(
            "status", "UP",
            "mode", "SIMULATION",
            "service", "filing-core"
        ), response.getBody());
    }
}
