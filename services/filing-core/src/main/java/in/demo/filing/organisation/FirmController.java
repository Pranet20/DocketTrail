package in.demo.filing.organisation;

import java.net.URI;
import java.util.List;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/v1/organisations")
public class FirmController {
    record Create(String code, String name) {}
    record Edit(String name, Boolean archived, Long version) {}
    private final FirmService service;

    public FirmController(FirmService service) {
        this.service = service;
    }

    @GetMapping
    public List<Firm> list() {
        return service.list();
    }

    @GetMapping("/{code}")
    public Firm get(@PathVariable("code") String code) {
        return service.get(code);
    }

    @PostMapping
    public ResponseEntity<Firm> create(@RequestBody Create input) {
        var result = service.create(input.code(), input.name());
        return ResponseEntity.created(URI.create("/v1/organisations/" + result.code())).body(result);
    }

    @PutMapping("/{code}")
    public Firm edit(@PathVariable("code") String code, @RequestBody Edit input) {
        return service.update(code, input.name(), input.archived(), input.version());
    }
}
