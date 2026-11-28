package lab.network;

import java.time.Instant;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.UUID;

import lab.algorithms.RoundContext;
import lab.network.ClusterCoordinator.ClusterRequest;
import lab.network.ClusterCoordinator.ClusterResult;
import lab.network.ClusterCoordinator.NodeResult;
import lab.network.ClusterWire.Sample;

final class PacketGraphs {
    private static final int MAX_GRAPHS = 12;
    private static final int GRAFANA_EVENTS = 400;
    private static final int LIVE_EVENTS = 2_000;
    private final LinkedHashMap<UUID, Graph> graphs = new LinkedHashMap<>();
    private volatile LiveRun live;
    private volatile Snapshot lastSnapshot = new Snapshot(List.of(), List.of(), null, 0);

    void beginLive(UUID runId, ClusterRequest request, long startMillis, List<String> names,
                   boolean[] failures, Capture capture) {
        var nodes = new ArrayList<NodeResult>(names.size());
        for (int i = 0; i < names.size(); i++) {
            Long first = i == RoundContext.SOURCE ? 0L : null;
            nodes.add(new NodeResult(i, names.get(i), failures[i], true, first, 0, 0, 0, 0));
        }
        live = new LiveRun(runId, request.method(), startMillis, sourceCrashMillis(request), capture, List.copyOf(nodes));
    }

    void updateLive(List<Sample> samples) {
        LiveRun current = live;
        if (current == null) {
            return;
        }
        var nodes = new ArrayList<NodeResult>(samples.size());
        var previous = current.nodes;
        for (int i = 0; i < samples.size(); i++) {
            var sample = samples.get(i);
            var node = previous.get(i);
            if (sample == null) {
                nodes.add(new NodeResult(i, node.name(), node.failedAtStart(), false, node.firstMillis(),
                        node.sentPackets(), node.injectedDrops(), node.receivedPackets(), node.sendErrors()));
            } else {
                if (!sample.dropTrace().isEmpty()) {
                    current.capture.recordDrops(i, sample);
                }
                Long first = sample.firstMillis() < 0 ? null : sample.firstMillis();
                nodes.add(new NodeResult(i, node.name(), node.failedAtStart(), true, first,
                        sample.sent(), sample.dropped(), sample.received(), sample.sendErrors()));
            }
        }
        current.nodes = List.copyOf(nodes);
    }

    void endLive() {
        live = null;
    }

    LiveGraph live(UUID runId, int after, boolean follow) {
        LiveRun current = live;
        if (current != null && (!follow || current.id.equals(runId))) {
            return current.read(runId, after);
        }
        var saved = follow && runId != null ? find(runId) : null;
        if (saved == null) {
            return null;
        }
        var summary = saved.summary();
        return new LiveGraph(summary.runId(), summary.method(), summary.startedAt(), summary.elapsedMillis(),
                summary.sourceCrashMillis(), summary.capturedPackets(), summary.forwardedPackets(), summary.truncated(),
                true, saved.nodes(), List.of());
    }

    Snapshot grafanaSnapshot() {
        LiveRun current = live;
        if (current != null) {
            return new Snapshot(current.nodes, current.capture.forwardedTail(), current.sourceCrashMillis,
                    Math.max(0, System.currentTimeMillis() - current.startMillis));
        }
        return lastSnapshot;
    }

    synchronized void save(ClusterResult result, Captured captured) {
        var summary = new Summary(result.runId(), result.request().method(), result.startedAt(), result.elapsedMillis(),
                result.nodes().size(), result.forwardedPackets(), result.injectedDrops(), sourceCrashMillis(result.request()),
                captured.events().size(), captured.truncated());
        graphs.put(result.runId(), new Graph(summary, result.nodes(), captured.events()));
        lastSnapshot = new Snapshot(result.nodes(), captured.grafanaEdges(), summary.sourceCrashMillis(), summary.elapsedMillis());
        if (graphs.size() > MAX_GRAPHS) {
            graphs.pollFirstEntry();
        }
    }

    private static Long sourceCrashMillis(ClusterRequest request) {
        return request.sourceCrash() == 0 ? null : (request.sourceCrash() - 1L) * request.roundMillis();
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
        private final ArrayDeque<Event> recent = new ArrayDeque<>();
        private final ArrayDeque<Event> recentForwarded = new ArrayDeque<>();
        private int cursor;
        private long forwarded;
        private boolean truncated;
        private boolean finished;

        Capture(long startMillis) {
            this.startMillis = startMillis;
        }

        synchronized void record(int sender, int recipient, byte type) {
            if (finished) {
                return;
            }
            long elapsed = Math.max(0, System.currentTimeMillis() - startMillis);
            // Keep playback ordered if the host's wall clock changes during a run.
            long timestamp = recentForwarded.isEmpty() ? elapsed : Math.max(elapsed, recentForwarded.getLast().atMillis());
            var event = new Event(timestamp, sender, recipient, type == ClusterWire.REQUEST, false);
            if (recentForwarded.size() == GRAFANA_EVENTS) {
                recentForwarded.removeFirst();
            }
            recentForwarded.addLast(event);
            forwarded++;
            append(event);
        }

        synchronized void recordDrops(int sender, Sample sample) {
            if (finished) {
                return;
            }
            truncated |= sample.traceTruncated();
            for (var drop : sample.dropTrace()) {
                append(new Event(drop.atMillis(), sender, drop.to(), drop.request(), true));
            }
        }

        private void append(Event event) {
            if (events.size() < ClusterWire.MAX_TRACE_EVENTS) {
                events.add(event);
            } else {
                truncated = true;
            }
            if (recent.size() == LIVE_EVENTS) {
                recent.removeFirst();
            }
            recent.addLast(event);
            cursor++;
        }

        synchronized Captured finish() {
            finished = true;
            events.sort(Comparator.comparingLong(Event::atMillis));
            return new Captured(List.copyOf(events), truncated, forwardedTail());
        }

        synchronized Window after(int offset) {
            int first = cursor - recent.size();
            int skip = Math.max(0, Math.max(0, offset) - first);
            return new Window(cursor, forwarded, truncated, recent.stream().skip(skip).toList());
        }

        synchronized List<Event> forwardedTail() {
            return List.copyOf(recentForwarded);
        }
    }

    private static final class LiveRun {
        private final UUID id;
        private final String method;
        private final long startMillis;
        private final Long sourceCrashMillis;
        private final Capture capture;
        private volatile List<NodeResult> nodes;

        LiveRun(UUID id, String method, long startMillis, Long sourceCrashMillis, Capture capture, List<NodeResult> nodes) {
            this.id = id;
            this.method = method;
            this.startMillis = startMillis;
            this.sourceCrashMillis = sourceCrashMillis;
            this.capture = capture;
            this.nodes = nodes;
        }

        LiveGraph read(UUID requested, int after) {
            var window = capture.after(id.equals(requested) ? after : 0);
            var currentNodes = nodes;
            long elapsed = Math.max(0, System.currentTimeMillis() - startMillis);
            return new LiveGraph(id, method, Instant.ofEpochMilli(startMillis), elapsed, sourceCrashMillis,
                    window.cursor(), window.forwarded(), window.truncated(), false, currentNodes, window.events());
        }
    }

    private record Window(int cursor, long forwarded, boolean truncated, List<Event> events) {}

    record Summary(UUID runId, String method, Instant startedAt, long elapsedMillis, int nodeCount,
                   long forwardedPackets, long injectedDrops, Long sourceCrashMillis,
                   int capturedPackets, boolean truncated) {}

    record Event(long atMillis, int from, int to, boolean request, boolean dropped) {}

    record Graph(Summary summary, List<NodeResult> nodes, List<Event> events) {}

    record LiveGraph(UUID runId, String method, Instant startedAt, long elapsedMillis, Long sourceCrashMillis,
                     int cursor, long forwardedPackets, boolean truncated, boolean finished,
                     List<NodeResult> nodes, List<Event> events) {}

    record Captured(List<Event> events, boolean truncated, List<Event> grafanaEdges) {}

    record Snapshot(List<NodeResult> nodes, List<Event> events, Long sourceCrashMillis, long elapsedMillis) {}
}
