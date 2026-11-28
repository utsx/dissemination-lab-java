package lab.network;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.Collection;

import io.prometheus.metrics.config.EscapingScheme;
import io.prometheus.metrics.core.metrics.Gauge;
import io.prometheus.metrics.expositionformats.PrometheusTextFormatWriter;
import io.prometheus.metrics.model.registry.PrometheusRegistry;

import lab.network.ClusterCoordinator.ClusterResult;

final class ClusterMetrics {
    private ClusterMetrics() {}

    static byte[] expose(int registered, boolean running, Collection<ClusterResult> latest) throws IOException {
        var registry = new PrometheusRegistry();
        gauge("registered_nodes", "Connected Java worker applications").register(registry).set(registered);
        gauge("run_active", "Whether a network experiment is currently running").register(registry).set(running ? 1 : 0);
        var nodes = perMethod(registry, "run_nodes", "Java worker applications in the latest run");
        var coverage = perMethod(registry, "coverage_ratio", "Share of surviving nodes that received the update");
        var t95 = perMethod(registry, "t95_seconds", "Measured time to 95 percent coverage");
        var t100 = perMethod(registry, "t100_seconds", "Measured time to full coverage");
        var sent = perMethod(registry, "sent_packets", "UDP packets sent during the latest run");
        var forwarded = perMethod(registry, "forwarded_packets", "UDP packets forwarded by the relay");
        var received = perMethod(registry, "received_packets", "UDP packets accepted by the workers");
        var drops = perMethod(registry, "injected_drops", "Packets intentionally discarded before UDP send");
        for (ClusterResult run : latest) {
            String method = run.request().method();
            nodes.labelValues(method).set(run.request().nodes());
            coverage.labelValues(method).set(run.coverage());
            if (run.t95Millis() != null) {
                t95.labelValues(method).set(run.t95Millis() / 1_000.0);
            }
            if (run.t100Millis() != null) {
                t100.labelValues(method).set(run.t100Millis() / 1_000.0);
            }
            sent.labelValues(method).set(run.sentPackets());
            forwarded.labelValues(method).set(run.forwardedPackets());
            received.labelValues(method).set(run.receivedPackets());
            drops.labelValues(method).set(run.injectedDrops());
        }
        var output = new ByteArrayOutputStream();
        PrometheusTextFormatWriter.create().write(output, registry.scrape(), EscapingScheme.DEFAULT);
        return output.toByteArray();
    }

    private static Gauge perMethod(PrometheusRegistry registry, String name, String help) {
        return gauge(name, help).labelNames("method").register(registry);
    }

    private static Gauge.Builder gauge(String name, String help) {
        return Gauge.builder().name("dissemination_network_" + name).help(help);
    }
}
