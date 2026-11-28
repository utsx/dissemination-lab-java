package lab.simulation;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

import lab.algorithms.AlgorithmCatalog;
import lab.algorithms.DisseminationAlgorithm;
import lab.simulation.Simulation.Config;
import lab.simulation.Simulation.Scenario;

@RestController
@ConditionalOnWebApplication(type = ConditionalOnWebApplication.Type.SERVLET)
final class DemoController {
    private static final Config CONFIG = new Config(600, 20, 32, 3);
    private final AlgorithmCatalog catalog;

    DemoController(AlgorithmCatalog catalog) {
        this.catalog = catalog;
    }

    @GetMapping("/api/demo")
    ResponseEntity<DemoResult> demo(@RequestParam(defaultValue = "150") int nodes,
                                    @RequestParam(defaultValue = "0.3") double loss,
                                    @RequestParam(defaultValue = "0.1") double failed,
                                    @RequestParam(defaultValue = "0") int sourceCrash,
                                    @RequestParam(defaultValue = "20261112") long seed,
                                    @RequestParam(required = false) String method) {
        if (nodes < 2 || nodes > 500 || !(loss >= 0 && loss <= 1) || !(failed >= 0 && failed < 1)
                || sourceCrash < 0 || sourceCrash > CONFIG.rounds()) {
            throw badRequest("Допустимы 2–500 узлов, вероятность потери в [0, 1], доля отказов в [0, 1) "
                    + "и раунд отказа источника от 0 до " + CONFIG.rounds() + ".");
        }
        var scenario = new Scenario(nodes, loss, failed, sourceCrash);
        if (scenario.surviving() < 1) {
            throw badRequest("В этом сценарии должен выжить хотя бы один узел.");
        }

        List<DisseminationAlgorithm> algorithms;
        try {
            algorithms = method == null ? catalog.algorithms() : List.of(catalog.find(method));
        } catch (IllegalArgumentException exception) {
            throw badRequest(exception.getMessage());
        }

        var startedAt = Instant.now();
        long started = System.nanoTime();
        var results = algorithms.stream().map(algorithm -> run(algorithm, scenario, seed)).toList();
        double elapsedMillis = (System.nanoTime() - started) / 1_000_000.0;
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .body(new DemoResult(UUID.randomUUID(), startedAt, elapsedMillis, seed, scenario,
                        scenario.surviving(), CONFIG.roundMs(), results));
    }

    private static AlgorithmResult run(DisseminationAlgorithm algorithm, Scenario scenario, long seed) {
        var run = Simulation.simulate(algorithm, scenario, CONFIG, seed);
        var traffic = run.traffic();
        return new AlgorithmResult(algorithm.id(), algorithm.label(CONFIG.fanout()), run.informed(),
                (double) run.informed() / scenario.surviving(), time(run.hitRounds()[1]), time(run.hitRounds()[2]),
                traffic.packets(), traffic.lostPackets(), traffic.deadRecipientPackets(), run.history());
    }

    private static Double time(int round) {
        return round == Simulation.UNREACHED ? null : round * CONFIG.roundMs();
    }

    private static ResponseStatusException badRequest(String message) {
        return new ResponseStatusException(HttpStatus.BAD_REQUEST, message);
    }

    record DemoResult(UUID runId, Instant startedAt, double elapsedMillis, long seed, Scenario scenario,
                      int surviving, double roundMillis, List<AlgorithmResult> results) {}

    record AlgorithmResult(String method, String label, int informed, double coverage, Double t95Millis,
                           Double t100Millis, long packets, long lostPackets, long deadRecipientPackets,
                           int[] informedByRound) {}
}
