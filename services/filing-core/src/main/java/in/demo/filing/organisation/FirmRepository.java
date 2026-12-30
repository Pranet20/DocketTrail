package in.demo.filing.organisation;

import java.util.List;
import java.util.Optional;

public interface FirmRepository {
    Optional<Firm> find(String code);
    List<Firm> all();
    boolean insert(Firm firm);
    boolean replace(Firm before, Firm after);
}
