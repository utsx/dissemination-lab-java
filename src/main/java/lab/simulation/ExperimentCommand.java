package lab.simulation;

import static lab.simulation.Simulation.*;

import java.io.BufferedWriter;
import java.io.IOException;
import java.lang.management.ManagementFactory;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.function.ToLongFunction;
import java.util.stream.Collectors;

import org.springframework.stereotype.Component;

import lab.algorithms.AlgorithmCatalog;
import lab.algorithms.DisseminationAlgorithm;

@Component
public final class ExperimentCommand {
    private static final String SCENARIO_FIELDS = "nodes,loss,failed,source_crash";
    private static final String RUN_HEADER = SCENARIO_FIELDS + ",method,trial,seed,initially_failed,"
            + "surviving,informed,coverage,t50_ms,t95_ms,t100_ms,packets,lost_packets,"
            + "dead_recipient_packets,source_sends";
    private static final String SUMMARY_HEADER = SCENARIO_FIELDS + ",method,trials,"
            + "reach_50,median_t50_ms,p90_t50_ms,reach_95,median_t95_ms,p90_t95_ms,"
            + "reach_100,median_t100_ms,p90_t100_ms,mean_coverage,mean_packets,mean_lost_packets,"
            + "mean_dead_recipient_packets,mean_source_sends";
    private static final String CURVES_HEADER = SCENARIO_FIELDS + ",method,round,time_ms,mean_coverage";

    private final AlgorithmCatalog catalog;
    private final ExperimentMetrics metrics;

    ExperimentCommand(AlgorithmCatalog catalog, ExperimentMetrics metrics) {
        this.catalog = catalog;
        this.metrics = metrics;
    }

    record Threshold(double probability, Double medianMs, Double p90Ms) {
        String csv() {
            return probability + "," + cell(medianMs) + "," + cell(p90Ms);
        }
    }

    record Summary(List<Threshold> thresholds, double coverage, double packets, double lostPackets,
                   double deadRecipientPackets, double sourceSends, double[] curve) {
        Threshold at95() {
            return thresholds.get(1);
        }

        Threshold at100() {
            return thresholds.get(2);
        }

        String csv() {
            return thresholds.stream().map(Threshold::csv).collect(Collectors.joining(","))
                    + "," + coverage + "," + packets + "," + lostPackets + ","
                    + deadRecipientPackets + "," + sourceSends;
        }
    }

    public int execute(String[] args) throws IOException {
        if (Arrays.asList(args).contains("--help") || Arrays.asList(args).contains("-h")) {
            System.out.print("""
                    Usage: java -jar target/dissemination-lab-java-1.0.0.jar [OPTIONS]
                      --serve                 start the interactive demo and HTTP API instead of a batch
                      --nodes N ...           network sizes (default: 150 300 500)
                      --loss P ...            packet loss probabilities (default: 0 0.1 0.3 0.5)
                      --failed F ...          fractions of initially failed nodes (default: 0 0.1 0.3)
                      --source-crash ROUND    add a series with source crash; 0 disables it (default: 0)
                      --methods ID ...        %s
                      --trials COUNT          repeats per method and scenario (default: 50)
                      --seed SEED             first signed 64-bit seed (default: 20261112)
                      --rounds COUNT          observation horizon (default: 600)
                      --round-ms MS           simulated round duration (default: 20)
                      --group-size COUNT      multicast group size (default: 32)
                      --fanout COUNT          contacts per sender for push-fanout (default: 3)
                      --out DIRECTORY         destination for CSV, HTML and SVGs (default: results)
                    """.formatted(catalog.algorithms().stream().map(DisseminationAlgorithm::id)
                    .collect(Collectors.joining(" "))));
            return 0;
        }

        Options options;
        try {
            options = Options.parse(args, catalog);
        } catch (IllegalArgumentException exception) {
            System.err.println(exception.getMessage());
            System.err.println("Use --help for supported options.");
            return 2;
        }
        runExperiment(options, catalog.algorithms());
        return 0;
    }

    private void runExperiment(Options options, List<DisseminationAlgorithm> algorithms) throws IOException {
        long startedAt = System.nanoTime();
        long cpuStartedAt = processCpuNanos();
        Path output = options.output();
        Config config = options.config();
        List<Scenario> scenarios = options.scenarios();
        Files.createDirectories(output);

        Map<Scenario, Map<DisseminationAlgorithm, Summary>> summaries = new LinkedHashMap<>();
        try (var runsFile = Files.newBufferedWriter(output.resolve("runs.csv"));
             var summaryFile = Files.newBufferedWriter(output.resolve("summary.csv"));
             var curvesFile = Files.newBufferedWriter(output.resolve("curves.csv"))) {
            line(runsFile, RUN_HEADER);
            line(summaryFile, SUMMARY_HEADER);
            line(curvesFile, CURVES_HEADER);
            for (Scenario scenario : scenarios) {
                Map<DisseminationAlgorithm, Summary> methods = new LinkedHashMap<>();
                summaries.put(scenario, methods);
                for (DisseminationAlgorithm method : options.methods()) {
                    String prefix = scenario.csv() + "," + method.id();
                    var runs = new ArrayList<Run>(options.trials());
                    for (int trial = 0; trial < options.trials(); trial++) {
                        long seed = options.seed() + trial;
                        Run run = simulate(method, scenario, config, seed);
                        runs.add(run);
                        line(runsFile, prefix + "," + runCsv(run, scenario, config, trial, seed));
                    }

                    Summary summary = summarize(runs, scenario, config);
                    methods.put(method, summary);
                    line(summaryFile, prefix + "," + options.trials() + "," + summary.csv());
                    for (int round = 0; round < summary.curve().length; round++) {
                        line(curvesFile, prefix + "," + round + "," + round * config.roundMs()
                                + "," + summary.curve()[round]);
                    }
                }
            }
        }
        writeConfig(options, scenarios);
        long cases = (long) scenarios.size() * options.methods().size();
        Report.write(output, config, options.trials(), summaries, algorithms);
        double elapsedSeconds = (System.nanoTime() - startedAt) / 1_000_000_000.0;
        long cpuFinishedAt = processCpuNanos();
        double cpuSeconds = cpuStartedAt >= 0 && cpuFinishedAt >= cpuStartedAt
                ? (cpuFinishedAt - cpuStartedAt) / 1_000_000_000.0 : Double.NaN;
        long heapUsedBytes = ManagementFactory.getMemoryMXBean().getHeapMemoryUsage().getUsed();
        var resources = new ExperimentMetrics.RuntimeUsage(elapsedSeconds, cpuSeconds, heapUsedBytes);
        metrics.publish(summaries, options.trials(), resources);
        System.out.printf("%d runs, %d method–scenario combinations → %s%n",
                cases * options.trials(), cases, output);
    }

    private static long processCpuNanos() {
        return ProcessHandle.current().info().totalCpuDuration().map(Duration::toNanos).orElse(-1L);
    }

    private static void line(BufferedWriter writer, String row) throws IOException {
        writer.write(row);
        writer.newLine();
    }

    private static String runCsv(Run run, Scenario scenario, Config config, int trial, long seed) {
        var row = new StringBuilder().append(trial).append(',').append(seed).append(',')
                .append(scenario.initiallyFailed()).append(',').append(scenario.surviving()).append(',')
                .append(run.informed()).append(',').append((double) run.informed() / scenario.surviving());
        for (int hit : run.hitRounds()) {
            row.append(',');
            if (hit != UNREACHED) {
                row.append(hit * config.roundMs());
            }
        }
        var traffic = run.traffic();
        return row.append(',').append(traffic.packets()).append(',').append(traffic.lostPackets())
                .append(',').append(traffic.deadRecipientPackets()).append(',').append(traffic.sourceSends()).toString();
    }

    private static Summary summarize(List<Run> runs, Scenario scenario, Config config) {
        var thresholds = new ArrayList<Threshold>(THRESHOLDS.length);
        for (int index = 0; index < THRESHOLDS.length; index++) {
            final int threshold = index;
            int[] hits = runs.stream().mapToInt(run -> run.hitRounds()[threshold])
                    .filter(hit -> hit != UNREACHED).sorted().toArray();
            int count = hits.length;
            if (count == 0) {
                thresholds.add(new Threshold(0, null, null));
            } else {
                double median = (hits[(count - 1) / 2] + (double) hits[count / 2]) / 2;
                int p90 = hits[(int) ((9L * count + 9) / 10) - 1];
                thresholds.add(new Threshold((double) count / runs.size(), median * config.roundMs(),
                        p90 * config.roundMs()));
            }
        }

        var counts = new long[config.rounds() + 1];
        for (Run run : runs) {
            for (int round = 0; round < counts.length; round++) {
                counts[round] += run.history()[round];
            }
        }
        var curve = new double[counts.length];
        double denominator = (double) scenario.surviving() * runs.size();
        Arrays.setAll(curve, round -> counts[round] / denominator);
        return new Summary(thresholds, curve[curve.length - 1], mean(runs, run -> run.traffic().packets()),
                mean(runs, run -> run.traffic().lostPackets()), mean(runs, run -> run.traffic().deadRecipientPackets()),
                mean(runs, run -> run.traffic().sourceSends()), curve);
    }

    private static double mean(List<Run> runs, ToLongFunction<Run> metric) {
        return runs.stream().mapToDouble(run -> metric.applyAsLong(run)).average().orElseThrow();
    }

    private static String cell(Double value) {
        return value == null ? "" : value.toString();
    }

    private static void writeConfig(Options options, List<Scenario> scenarios) throws IOException {
        Config config = options.config();
        String methods = options.methods().stream().map(method -> "\"" + method.id() + "\"")
                .collect(Collectors.joining(", "));
        String scenarioList = scenarios.stream().map(scenario ->
                """
                    {"nodes": %d, "loss": %s, "failed": %s, "source_crash": %d}"""
                        .formatted(scenario.nodes(), scenario.loss(), scenario.failed(), scenario.sourceCrash()))
                .collect(Collectors.joining(",\n"));
        String json = """
                {
                  "rounds": %d,
                  "round_ms": %s,
                  "group_size": %d,
                  "fanout": %d,
                  "trials_per_case": %d,
                  "base_seed": %d,
                  "methods": [%s],
                  "scenarios": [
                %s
                  ]
                }
                """.formatted(config.rounds(), config.roundMs(), config.groupSize(), config.fanout(),
                options.trials(), options.seed(), methods, scenarioList);
        Files.writeString(options.output().resolve("config.json"), json);
    }

    private record Options(List<Integer> nodes, List<Double> loss, List<Double> failed,
                           int sourceCrash, List<DisseminationAlgorithm> methods, int trials, long seed,
                           Config config, Path output) {
        static Options parse(String[] args, AlgorithmCatalog catalog) {
            Map<String, List<String>> values = new LinkedHashMap<>();
            int cursor = 0;
            while (cursor < args.length) {
                String flag = args[cursor++];
                int start = cursor;
                while (cursor < args.length && !args[cursor].startsWith("--")) {
                    cursor++;
                }
                if (start == cursor || !flag.startsWith("--")) {
                    throw new IllegalArgumentException("expected option and value near " + flag);
                }
                values.put(flag, Arrays.asList(args).subList(start, cursor));
            }

            var options = new Options(
                    list(values, "--nodes", Integer::parseInt, List.of(150, 300, 500)),
                    list(values, "--loss", Options::probability, List.of(0.0, 0.1, 0.3, 0.5)),
                    list(values, "--failed", Options::probability, List.of(0.0, 0.1, 0.3)),
                    one(values, "--source-crash", Integer::parseInt, 0),
                    list(values, "--methods", catalog::find, catalog.algorithms()),
                    one(values, "--trials", Integer::parseInt, 50),
                    one(values, "--seed", Long::parseLong, 20261112L),
                    new Config(one(values, "--rounds", Integer::parseInt, 600),
                            one(values, "--round-ms", Double::parseDouble, 20.0),
                            one(values, "--group-size", Integer::parseInt, 32),
                            one(values, "--fanout", Integer::parseInt, 3)),
                    one(values, "--out", Path::of, Path.of("results")));
            if (!values.isEmpty()) {
                throw new IllegalArgumentException("unknown option: " + values.keySet().iterator().next());
            }
            options.validate();
            return options;
        }

        private static <T> List<T> list(Map<String, List<String>> values, String key,
                                        Function<String, T> convert, List<T> fallback) {
            List<String> raw = values.remove(key);
            return raw == null ? fallback : raw.stream().map(convert).distinct().toList();
        }

        private static double probability(String text) {
            double probability = Double.parseDouble(text);
            return probability == 0 ? 0 : probability;
        }

        private static <T> T one(Map<String, List<String>> values, String key,
                                 Function<String, T> convert, T fallback) {
            List<String> raw = values.remove(key);
            if (raw == null) {
                return fallback;
            }
            if (raw.size() != 1) {
                throw new IllegalArgumentException(key + " requires exactly one value");
            }
            return convert.apply(raw.getFirst());
        }

        private void validate() {
            if (nodes.stream().anyMatch(n -> n < 2) || trials < 1 || config.rounds() < 1
                    || config.rounds() == Integer.MAX_VALUE || config.groupSize() < 1 || config.fanout() < 1) {
                throw new IllegalArgumentException("use at least two nodes and positive trial, round, group size and fanout counts");
            }
            if (!(config.roundMs() > 0) || !Double.isFinite(config.roundMs() * config.rounds())) {
                throw new IllegalArgumentException("--round-ms and total simulation time must be finite and positive");
            }
            if (loss.stream().anyMatch(p -> !(0 <= p && p <= 1))
                    || failed.stream().anyMatch(f -> !(0 <= f && f < 1))) {
                throw new IllegalArgumentException("use loss probabilities in [0, 1] and failure fractions in [0, 1)");
            }
            if (sourceCrash < 0 || sourceCrash > config.rounds()) {
                throw new IllegalArgumentException("--source-crash must be zero or a round within the simulation");
            }
            if (seed > Long.MAX_VALUE - (trials - 1L)) {
                throw new IllegalArgumentException("--seed plus the number of trials exceeds the signed 64-bit range");
            }
            if (sourceCrash > 0) {
                for (int n : nodes) {
                    for (double f : failed) {
                        if (new Scenario(n, 0, f, sourceCrash).surviving() < 1) {
                            throw new IllegalArgumentException("at least one other node must survive when the source crashes");
                        }
                    }
                }
            }
        }

        List<Scenario> scenarios() {
            var scenarios = new ArrayList<Scenario>();
            for (int crash : sourceCrash == 0 ? List.of(0) : List.of(0, sourceCrash)) {
                for (int n : nodes) {
                    for (double p : loss) {
                        for (double f : failed) {
                            scenarios.add(new Scenario(n, p, f, crash));
                        }
                    }
                }
            }
            return scenarios;
        }
    }
}
