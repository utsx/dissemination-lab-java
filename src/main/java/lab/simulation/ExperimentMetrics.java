package lab.simulation;

import java.io.IOException;
import java.util.List;
import java.util.Map;
import java.util.function.ToDoubleFunction;

import io.prometheus.metrics.core.metrics.Gauge;
import io.prometheus.metrics.exporter.pushgateway.PushGateway;
import io.prometheus.metrics.model.registry.PrometheusRegistry;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import lab.algorithms.DisseminationAlgorithm;
import lab.simulation.ExperimentCommand.Summary;
import lab.simulation.Simulation.Scenario;

@Component
final class ExperimentMetrics {
    private static final Logger LOGGER = LoggerFactory.getLogger(ExperimentMetrics.class);
    private static final String JOB = "dissemination";
    private static final String[] LABELS = {"method", "nodes", "loss", "failed", "source_crash"};
    private static final List<ScenarioMetric> METRICS = List.of(
            new ScenarioMetric("coverage_ratio", "Mean final fraction of surviving nodes with the update", Summary::coverage),
            new ScenarioMetric("reach_95_ratio", "Fraction of trials that reached 95 percent coverage",
                    summary -> summary.at95().probability()),
            new ScenarioMetric("reach_100_ratio", "Fraction of trials that reached full coverage",
                    summary -> summary.at100().probability()),
            new ScenarioMetric("t95_median_seconds", "Median simulated time to 95 percent coverage among successful trials",
                    summary -> seconds(summary.at95().medianMs())),
            new ScenarioMetric("t100_median_seconds", "Median simulated time to full coverage among successful trials",
                    summary -> seconds(summary.at100().medianMs())),
            new ScenarioMetric("t100_p90_seconds", "90th percentile of simulated time to full coverage among successful trials",
                    summary -> seconds(summary.at100().p90Ms())),
            new ScenarioMetric("packets_mean", "Mean packet delivery attempts per trial", Summary::packets),
            new ScenarioMetric("lost_packets_mean", "Mean packets lost on the channel per trial", Summary::lostPackets),
            new ScenarioMetric("dead_recipient_packets_mean", "Mean packets reaching an offline recipient per trial",
                    Summary::deadRecipientPackets),
            new ScenarioMetric("source_sends_mean", "Mean source send operations per trial", Summary::sourceSends));

    private final String gatewayAddress;

    ExperimentMetrics(@Value("${dissemination.metrics.pushgateway.address:}") String gatewayAddress) {
        this.gatewayAddress = gatewayAddress;
    }

    void publish(Map<Scenario, Map<DisseminationAlgorithm, Summary>> summaries, int trials, RuntimeUsage resources) {
        if (gatewayAddress.isBlank()) {
            return;
        }
        var registry = new PrometheusRegistry();
        long combinations = summaries.values().stream().mapToLong(Map::size).sum();
        gauge("experiment_runs", "Trials in the latest completed experiment").register(registry).set(combinations * trials);
        gauge("experiment_combinations", "Method and scenario combinations in the latest completed experiment")
                .register(registry).set(combinations);
        gauge("experiment_wall_seconds", "Elapsed wall time for simulation and report generation")
                .register(registry).set(resources.elapsedSeconds());
        if (Double.isFinite(resources.cpuSeconds())) {
            gauge("experiment_process_cpu_seconds", "CPU time used by the Java process during simulation and reporting")
                    .register(registry).set(resources.cpuSeconds());
        }
        gauge("experiment_heap_used_bytes", "Java heap used when simulation and reporting finished")
                .register(registry).set(resources.heapUsedBytes());

        for (var metric : METRICS) {
            var gauge = gauge(metric.name(), metric.help()).labelNames(LABELS).register(registry);
            summaries.forEach((scenario, methods) -> methods.forEach((method, summary) -> {
                double value = metric.value().applyAsDouble(summary);
                // Missing times mean the coverage threshold was never reached.
                if (Double.isFinite(value)) {
                    gauge.labelValues(method.id(), Integer.toString(scenario.nodes()), Double.toString(scenario.loss()),
                            Double.toString(scenario.failed()), Integer.toString(scenario.sourceCrash())).set(value);
                }
            }));
        }
        try {
            PushGateway.builder().address(gatewayAddress).job(JOB).registry(registry).build().push();
            LOGGER.info("Published experiment metrics for {} combinations", combinations);
        } catch (IOException exception) {
            LOGGER.warn("Experiment completed, but metrics could not be published to {}: {}",
                    gatewayAddress, exception.getMessage());
        }
    }

    private static Gauge.Builder gauge(String name, String help) {
        return Gauge.builder().name("dissemination_" + name).help(help);
    }

    private static double seconds(Double milliseconds) {
        return milliseconds == null ? Double.NaN : milliseconds / 1_000.0;
    }

    private record ScenarioMetric(String name, String help, ToDoubleFunction<Summary> value) {}

    record RuntimeUsage(double elapsedSeconds, double cpuSeconds, long heapUsedBytes) {}
}
