package lab;

import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.UUID;

import lab.ClusterCoordinator.ClusterResult;
import lab.ClusterCoordinator.NodeResult;

final class PacketGraphs {
    private static final int MAX_GRAPHS = 12;
    private static final int MAX_EVENTS = 12_000;
    private final LinkedHashMap<UUID, Graph> graphs = new LinkedHashMap<>();

    synchronized void save(ClusterResult result, Captured captured) {
        int crashRound = result.request().sourceCrash();
        Long crashMillis = crashRound == 0 ? null : (crashRound - 1L) * result.request().roundMillis();
        var summary = new Summary(result.runId(), result.request().method(), result.startedAt(), result.elapsedMillis(),
                result.nodes().size(), result.forwardedPackets(), result.injectedDrops(), crashMillis,
                captured.events().size(), captured.truncated());
        graphs.put(result.runId(), new Graph(summary, result.nodes(), captured.events()));
        if (graphs.size() > MAX_GRAPHS) {
            graphs.pollFirstEntry();
        }
    }

    synchronized Graph find(UUID runId) {
        return graphs.get(runId);
    }

    synchronized List<Summary> catalog() {
        return graphs.reversed().values().stream().map(Graph::summary).toList();
    }

    static final class Capture {
        private final long startMillis;
        private final List<Event> events = new ArrayList<>();
        private boolean truncated;
        private boolean finished;

        Capture(long startMillis) {
            this.startMillis = startMillis;
        }

        synchronized void record(int sender, int recipient, byte type) {
            if (finished) {
                return;
            }
            if (events.size() == MAX_EVENTS) {
                truncated = true;
                return;
            }
            long elapsed = Math.max(0, System.currentTimeMillis() - startMillis);
            // Keep playback ordered if the host's wall clock changes during a run.
            long timestamp = events.isEmpty() ? elapsed : Math.max(elapsed, events.getLast().atMillis());
            events.add(new Event(timestamp, sender, recipient, type == ClusterWire.REQUEST));
        }

        synchronized Captured finish() {
            finished = true;
            return new Captured(List.copyOf(events), truncated);
        }
    }

    record Summary(UUID runId, String method, Instant startedAt, long elapsedMillis, int nodeCount,
                   long forwardedPackets, long injectedDrops, Long sourceCrashMillis,
                   int capturedPackets, boolean truncated) {}

    record Event(long atMillis, int from, int to, boolean request) {}

    record Graph(Summary summary, List<NodeResult> nodes, List<Event> events) {}

    record Captured(List<Event> events, boolean truncated) {}
}
