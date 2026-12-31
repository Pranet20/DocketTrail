package in.demo.filing.organisation;

import java.util.List;
import java.util.Optional;

public interface FirmRepository {
    Optional<Firm> find(String code);
    List<Firm> all(String user);
    boolean insert(Firm firm, java.util.UUID key);
    Optional<Firm> replay(Firm firm, java.util.UUID key);
    boolean replace(Firm before, Firm after);
}
