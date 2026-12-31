package in.demo.filing.organisation;

import java.net.URI;
import java.security.Principal;
import java.util.*;

import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

@org.springframework.transaction.annotation.Transactional
@RestController
@RequestMapping("/v1/organisations")
public class FirmController {
    record Create(String code, String name) {}
    record Edit(String name, Boolean archived, Long version) {}
    private final FirmService service;

    private final Team team;

    public FirmController(FirmService service, Team team) {
        this.team = team;
        this.service = service;
    }

    @GetMapping
    public List<Firm> list(Principal actor) {
        return service.list(actor.getName());
    }

    @GetMapping("/{code}")
    public Firm get(Principal actor, @PathVariable("code") String code) {
        Firm firm = service.get(code);
        if (team.role(firm, actor.getName()) == null) throw new NoSuchElementException("Firm not found");
        return firm;
    }

    @PostMapping
    public ResponseEntity<Firm> create(Principal actor, @RequestBody Create input,
            @RequestHeader(value = "Idempotency-Key", required = false) UUID key) {
        var result = service.create(input.code(), input.name(), actor.getName(), key);
        return ResponseEntity.created(URI.create("/v1/organisations/" + result.code())).body(result);
    }

    @PutMapping("/{code}")
    public Firm edit(Principal actor, @PathVariable("code") String code, @RequestBody Edit input) {
        if (!get(actor, code).owner().equals(actor.getName())) throw new NoSuchElementException("Firm not found");
        return service.update(code, input.name(), input.archived(), input.version());
    }

    record Invite(String user, Team.Role role) {}

    @GetMapping("/{code}/members")
    List<Team.Grant> members(Principal actor, @PathVariable String code) {
        return team.list(get(actor, code), actor.getName());
    }

    @PostMapping("/{code}/members")
    Team.Grant invite(Principal actor, @PathVariable String code, @RequestBody Invite input) {
        return team.invite(get(actor, code), actor.getName(), input.user(), input.role());
    }

    @PostMapping("/{code}/members/{id}/accept")
    Team.Grant accept(Principal actor, @PathVariable String code, @PathVariable UUID id) {
        return team.accept(service.get(code), actor.getName(), id);
    }

    @DeleteMapping("/{code}/members/{id}")
    Team.Grant remove(Principal actor, @PathVariable String code, @PathVariable UUID id) {
        return team.remove(get(actor, code), actor.getName(), id);
    }
}
