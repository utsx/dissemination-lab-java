package lab.network;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.LinkedHashMap;

import io.prometheus.metrics.config.EscapingScheme;
import io.prometheus.metrics.core.metrics.Gauge;
import io.prometheus.metrics.expositionformats.PrometheusTextFormatWriter;
import io.prometheus.metrics.model.registry.PrometheusRegistry;

import lab.algorithms.RoundContext;

/** Adapts the packet trace to the node and edge fields accepted by Grafana's Node Graph. */
final class PacketGraphMetrics {
    private PacketGraphMetrics() {}

    static byte[] expose(PacketGraphs.Snapshot snapshot) throws IOException {
        var registry = new PrometheusRegistry();
        var nodes = Gauge.builder().name("dissemination_network_graph_node")
                .help("UDP packets received by a node in the current or latest recorded run")
                .labelNames("id", "title", "color", "detail__status", "fixedX", "fixedY", "nodeRadius")
                .register(registry);
        for (var node : snapshot.nodes()) {
            boolean sourceUnavailable = node.node() == RoundContext.SOURCE && snapshot.sourceCrashMillis() != null
                    && snapshot.elapsedMillis() >= snapshot.sourceCrashMillis();
            boolean unavailable = node.failedAtStart() || !node.connected() || sourceUnavailable;
            String status = unavailable ? "Недоступен" : node.firstMillis() == null ? "Ожидает" : "Получил обновление";
            String color = unavailable ? "#be5c48" : node.firstMillis() == null ? "#a1b2b7" : "#248d76";
            boolean outer = node.node() % 2 == 0;
            int ringSize = (snapshot.nodes().size() + (outer ? 1 : 0)) / 2;
            double angle = (node.node() / 2 + (outer ? 0 : 0.5)) * 2 * Math.PI / ringSize - Math.PI / 2;
            double radius = outer ? 205 : 132;
            String x = Long.toString(Math.round(radius * Math.cos(angle)));
            String y = Long.toString(Math.round(radius * Math.sin(angle)));
            nodes.labelValues(node.name(), Integer.toString(node.node() + 1), color, status, x, y, "7")
                    .set(node.receivedPackets());
        }

        var edges = Gauge.builder().name("dissemination_network_graph_edge_packets")
                .help("Forwarded UDP packets on a directed link among the most recent recorded transmissions")
                .labelNames("id", "source", "target").register(registry);
        var counts = new LinkedHashMap<Link, Integer>();
        for (var event : snapshot.events()) {
            counts.merge(new Link(event.from(), event.to()), 1, Integer::sum);
        }
        counts.forEach((link, count) -> {
            String source = snapshot.nodes().get(link.from()).name();
            String target = snapshot.nodes().get(link.to()).name();
            edges.labelValues(source + "-" + target, source, target).set(count);
        });
        var output = new ByteArrayOutputStream();
        PrometheusTextFormatWriter.create().write(output, registry.scrape(), EscapingScheme.DEFAULT);
        return output.toByteArray();
    }

    private record Link(int from, int to) {}
}
