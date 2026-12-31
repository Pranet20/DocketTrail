package in.demo.filing.organisation;

import java.util.Comparator;
import java.util.List;
import java.util.NoSuchElementException;
import org.springframework.stereotype.Service;

@Service
public class FirmService {
    private final FirmRepository repository;

    public FirmService(FirmRepository repository) {
        this.repository = repository;
    }

    public List<Firm> list() {
        return repository.all().stream().sorted(Comparator.comparing(Firm::code)).toList();
    }

    public Firm get(String code) {
        return repository.find(code).orElseThrow(() -> new NoSuchElementException("Firm not found"));
    }

    public Firm create(String code, String name, String owner) {
        if (code == null || !code.matches("[a-z][a-z0-9-]{2,31}")) {
            throw new IllegalArgumentException("Use 3–32 lowercase letters, digits or hyphens, starting with a letter.");
        }
        var firm = new Firm(code, clean(name), owner, false, 1);
        if (!repository.insert(firm)) {
            throw new IllegalStateException("Code already exists. Refresh the directory.");
        }
        return firm;
    }

    public Firm update(String code, String name, Boolean archived, Long version) {
        if (archived == null || version == null) {
            throw new IllegalArgumentException("Include archived and version.");
        }
        var old = get(code);
        var next = new Firm(code, clean(name), old.owner(), archived, old.version() + 1);
        if (version != old.version() || !repository.replace(old, next)) {
            throw new IllegalStateException("Firm changed. Refresh before editing.");
        }
        return next;
    }

    private String clean(String name) {
        String value = name == null ? "" : name.strip();
        if (value.length() < 2 || value.length() > 100 || value.isBlank()) {
            throw new IllegalArgumentException("Enter a firm name of 2–100 characters.");
        }
        return value;
    }
}
