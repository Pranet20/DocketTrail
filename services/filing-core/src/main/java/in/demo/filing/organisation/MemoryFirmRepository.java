package in.demo.filing.organisation;

import java.util.List;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import org.springframework.stereotype.Repository;

@Repository
public class MemoryFirmRepository implements FirmRepository {
    private final ConcurrentHashMap<String, Firm> rows = new ConcurrentHashMap<>();

    public Optional<Firm> find(String code) {
        return Optional.ofNullable(rows.get(code));
    }

    public List<Firm> all() {
        return List.copyOf(rows.values());
    }

    public boolean insert(Firm firm) {
        return rows.putIfAbsent(firm.code(), firm) == null;
    }

    public boolean replace(Firm before, Firm after) {
        return rows.replace(before.code(), before, after);
    }
}
