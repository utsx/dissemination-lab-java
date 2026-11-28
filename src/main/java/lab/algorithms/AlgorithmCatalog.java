package lab.algorithms;

import java.util.Comparator;
import java.util.HashSet;
import java.util.List;

import org.springframework.stereotype.Component;

@Component
public final class AlgorithmCatalog {
    // Keep existing exports and legends in their original order; extensions follow by ID.
    private static final List<String> BUILT_IN_ORDER =
            List.of("unicast", "multicast", "broadcast", "push", "push-fanout", "push-pull");

    private final List<DisseminationAlgorithm> algorithms;

    AlgorithmCatalog(List<DisseminationAlgorithm> algorithms) {
        if (algorithms.isEmpty()) {
            throw new IllegalStateException("No dissemination algorithms registered");
        }
        var ids = new HashSet<String>();
        for (DisseminationAlgorithm algorithm : algorithms) {
            String id = algorithm.id();
            if (id == null || !id.matches("[a-z][a-z0-9-]*")) {
                throw new IllegalStateException("Invalid algorithm ID in " + algorithm.getClass().getName() + ": " + id);
            }
            if (!ids.add(id)) {
                throw new IllegalStateException("Duplicate algorithm ID: " + id);
            }
        }
        this.algorithms = algorithms.stream()
                .sorted(Comparator.comparingInt((DisseminationAlgorithm algorithm) -> order(algorithm.id()))
                        .thenComparing(DisseminationAlgorithm::id))
                .toList();
    }

    public List<DisseminationAlgorithm> algorithms() {
        return algorithms;
    }

    public DisseminationAlgorithm find(String id) {
        return algorithms.stream().filter(algorithm -> algorithm.id().equals(id)).findFirst()
                .orElseThrow(() -> new IllegalArgumentException("unknown method: " + id));
    }

    private static int order(String id) {
        int index = BUILT_IN_ORDER.indexOf(id);
        return index < 0 ? BUILT_IN_ORDER.size() : index;
    }
}
