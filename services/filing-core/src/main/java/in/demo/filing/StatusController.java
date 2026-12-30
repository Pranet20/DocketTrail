package in.demo.filing;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
public class StatusController {
    record Status(String status, String mode, String service) {}

    @GetMapping("/v1/system/status")
    public Status status() {
        return new Status("UP", "SIMULATION", "filing-core");
    }
}
