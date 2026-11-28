package lab.network;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Pattern;

import io.prometheus.metrics.config.EscapingScheme;
import io.prometheus.metrics.core.metrics.Counter;
import io.prometheus.metrics.core.metrics.Gauge;
import io.prometheus.metrics.expositionformats.PrometheusTextFormatWriter;
import io.prometheus.metrics.model.registry.PrometheusRegistry;

import lab.network.ClusterCoordinator.ClusterResult;

/** Samples the cgroup v2 of each registered Docker worker from a read-only mount. */
final class ContainerMetrics {
    private static final Pattern CONTAINER_DIRECTORY = Pattern.compile("(?:docker-)?([a-f0-9]{64})(?:\\.scope)?");
    private static final Pattern SHORT_ID = Pattern.compile("[a-f0-9]{12}");

    private final Path root;
    private final Map<String, Long> droppedPackets = new ConcurrentHashMap<>();
    private volatile Map<String, Path> directories = Map.of();
    private volatile CompletedRun latest;

    ContainerMetrics(String cgroupRoot) {
        root = cgroupRoot.isBlank() ? null : Path.of(cgroupRoot);
    }

    boolean enabled() {
        return root != null;
    }

    RunTracker track(List<String> containers) {
        return new RunTracker(containers);
    }

    byte[] expose(Collection<String> containers, List<String> methods, String activeAlgorithm) throws IOException {
        var registry = new PrometheusRegistry();
        var active = Gauge.builder().name("dissemination_network_algorithm_active")
                .help("Algorithm active during the current network run").labelNames("method").register(registry);
        methods.forEach(method -> active.labelValues(method).set(method.equals(activeAlgorithm) ? 1 : 0));
        var cpu = Counter.builder().name("dissemination_container_cpu_usage_seconds_total")
                .help("Cumulative CPU time charged to this Docker container")
                .labelNames("container").register(registry);
        var drops = Counter.builder().name("dissemination_container_dropped_packets_total")
                .help("Cumulative packets intentionally dropped by each sender since the coordinator started")
                .labelNames("container").register(registry);
        containers.forEach(id -> drops.labelValues(id).inc(droppedPackets.getOrDefault(id, 0L)));
        var memory = gauge(registry, "memory_working_set_bytes", "Container memory excluding inactive file cache", "container");
        var runCpu = gauge(registry, "last_run_cpu_ratio", "Mean CPU use between the first and final samples of the last run",
                "container", "method");
        var runPeak = gauge(registry, "last_run_peak_memory_bytes", "Highest working set observed during the last run",
                "container", "method");
        var runSamples = gauge(registry, "last_run_samples", "Number of resource snapshots during the last run",
                "container", "method");

        snapshot(containers).forEach((id, sample) -> {
            cpu.labelValues(id).inc(sample.cpuMicros() / 1_000_000.0);
            memory.labelValues(id).set(sample.memoryBytes());
        });
        var completed = latest;
        if (completed != null) {
            String method = completed.result().request().method();
            completed.resources().forEach((id, sample) -> {
                if (containers.contains(id)) {
                    runCpu.labelValues(id, method).set(sample.cpuRatio());
                    runPeak.labelValues(id, method).set(sample.peakMemoryBytes());
                    runSamples.labelValues(id, method).set(sample.samples());
                }
            });
            recordLossMetrics(registry, completed.result());
        }
        var out = new ByteArrayOutputStream();
        PrometheusTextFormatWriter.create().write(out, registry.scrape(), EscapingScheme.DEFAULT);
        return out.toByteArray();
    }

    private static void recordLossMetrics(PrometheusRegistry registry, ClusterResult run) {
        String method = run.request().method();
        gauge(registry, "last_run_configured_loss_ratio", "Configured probability of dropping a send in the last run")
                .set(run.request().loss());
        gauge(registry, "last_run_drop_count", "Packets intentionally dropped by the senders in the last run")
                .set(run.injectedDrops());
        long attempts = run.sentPackets() + run.injectedDrops() + run.sendErrors();
        if (attempts > 0) {
            gauge(registry, "last_run_observed_loss_ratio", "Fraction of send attempts intentionally dropped in the last run")
                    .set((double) run.injectedDrops() / attempts);
        }
        var drops = gauge(registry, "last_run_dropped_packets", "Packets intentionally dropped by this sender",
                "container", "method");
        var loss = gauge(registry, "last_run_loss_ratio", "Fraction of send attempts intentionally dropped by this sender",
                "container", "method");
        for (var node : run.nodes()) {
            if (node.connected()) {
                drops.labelValues(node.name(), method).set(node.injectedDrops());
                long nodeAttempts = node.sentPackets() + node.injectedDrops() + node.sendErrors();
                if (nodeAttempts > 0) {
                    loss.labelValues(node.name(), method).set((double) node.injectedDrops() / nodeAttempts);
                }
            }
        }
    }

    private static Gauge gauge(PrometheusRegistry registry, String name, String help, String... labels) {
        return Gauge.builder().name("dissemination_container_" + name).help(help).labelNames(labels).register(registry);
    }

    private Map<String, Sample> snapshot(Collection<String> containers) {
        if (!enabled()) {
            return Map.of();
        }
        var paths = directories;
        var samples = new HashMap<String, Sample>();
        for (String id : containers) {
            if (SHORT_ID.matcher(id).matches() && !paths.containsKey(id)) {
                paths = findDirectories();
                directories = paths;
                break;
            }
        }
        for (String id : containers) {
            Path path = paths.get(id);
            if (path == null) {
                continue;
            }
            try {
                long cpu = stat(path.resolve("cpu.stat"), "usage_usec");
                long memory = Long.parseLong(Files.readString(path.resolve("memory.current")).strip());
                long inactive = stat(path.resolve("memory.stat"), "inactive_file");
                samples.put(id, new Sample(System.nanoTime(), cpu, Math.max(0, memory - inactive)));
            } catch (IOException | NumberFormatException ignored) {
                // The cgroup may disappear when Docker stops a worker.
            }
        }
        return samples;
    }

    private Map<String, Path> findDirectories() {
        var found = new HashMap<String, Path>();
        scan(root.resolve("docker"), found);
        scan(root.resolve("system.slice"), found);
        return Map.copyOf(found);
    }

    private static void scan(Path parent, Map<String, Path> found) {
        try (var children = Files.newDirectoryStream(parent)) {
            for (Path child : children) {
                var match = CONTAINER_DIRECTORY.matcher(child.getFileName().toString());
                if (match.matches()) {
                    found.put(match.group(1).substring(0, 12), child);
                }
            }
        } catch (IOException ignored) {
            // Docker uses one of these layouts, depending on its cgroup driver.
        }
    }

    private static long stat(Path path, String key) throws IOException {
        String prefix = key + " ";
        for (String line : Files.readAllLines(path)) {
            if (line.startsWith(prefix)) {
                return Long.parseLong(line.substring(prefix.length()).strip());
            }
        }
        throw new IOException("Missing " + key + " in " + path);
    }

    final class RunTracker {
        private final List<String> containers;
        private final long[] countedDrops;
        private final Map<String, Range> ranges = new HashMap<>();

        RunTracker(List<String> containers) {
            this.containers = containers;
            this.countedDrops = new long[containers.size()];
        }

        void observeNetwork(List<ClusterWire.Sample> samples) {
            for (int i = 0; i < samples.size(); i++) {
                var sample = samples.get(i);
                // Workers report a cumulative count per run. Record only the newly observed drops.
                if (sample != null && sample.dropped() > countedDrops[i]) {
                    droppedPackets.merge(containers.get(i), sample.dropped() - countedDrops[i], Long::sum);
                    countedDrops[i] = sample.dropped();
                }
            }
        }

        void observe() {
            snapshot(containers).forEach((id, sample) -> ranges.compute(id, (key, range) ->
                    range == null ? new Range(sample, sample, sample.memoryBytes(), 1) : range.append(sample)));
        }

        void finish(ClusterResult run) {
            observe();
            var result = new HashMap<String, RunUsage>();
            ranges.forEach((id, range) -> {
                long cpu = range.last().cpuMicros() - range.first().cpuMicros();
                long duration = range.last().timeNanos() - range.first().timeNanos();
                if (cpu >= 0 && duration > 0) {
                    result.put(id, new RunUsage(cpu * 1_000.0 / duration, range.peakMemoryBytes(), range.samples()));
                }
            });
            latest = new CompletedRun(run, Map.copyOf(result));
        }
    }

    private record Sample(long timeNanos, long cpuMicros, long memoryBytes) {}

    private record Range(Sample first, Sample last, long peakMemoryBytes, int samples) {
        Range append(Sample sample) {
            return new Range(first, sample, Math.max(peakMemoryBytes, sample.memoryBytes()), samples + 1);
        }
    }

    private record RunUsage(double cpuRatio, long peakMemoryBytes, int samples) {}

    private record CompletedRun(ClusterResult result, Map<String, RunUsage> resources) {}
}
