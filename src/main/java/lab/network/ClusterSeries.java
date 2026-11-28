package lab.network;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import lab.network.ClusterCoordinator.ClusterRequest;
import lab.network.ClusterCoordinator.ClusterResult;

import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ResponseStatusException;

@Component
@ConditionalOnWebApplication(type = ConditionalOnWebApplication.Type.SERVLET)
final class ClusterSeries {
    private final ClusterCoordinator cluster;
    private volatile SeriesStatus latest;

    ClusterSeries(ClusterCoordinator cluster) {
        this.cluster = cluster;
    }

    synchronized SeriesStatus start(int nodes, double loss, double failed, int sourceCrash,
                                    int roundMillis, int timeoutMillis, long seed, boolean trace) {
        SeriesStatus previous = latest;
        if (previous != null && (previous.status() == Phase.QUEUED || previous.status() == Phase.RUNNING)) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Серия уже выполняется.");
        }
        var info = cluster.info();
        var methods = info.methods();
        var requests = methods.stream().map(method ->
                new ClusterRequest(method, nodes, loss, failed, sourceCrash, roundMillis, timeoutMillis, seed, trace)).toList();
        requests.forEach(cluster::validate);
        if (methods.isEmpty() || info.registered() < nodes) {
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE,
                    "Подключено " + info.registered() + " приложений Java, запрошено " + nodes + ".");
        }
        if (info.running()) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Другой сетевой эксперимент уже выполняется.");
        }

        var id = UUID.randomUUID();
        var submittedAt = Instant.now();
        var queued = new SeriesStatus(id, Phase.QUEUED, submittedAt, null, null, methods, List.of(), null);
        latest = queued;
        Thread.ofVirtual().name("cluster-series-" + id).start(() -> execute(queued, requests));
        return queued;
    }

    SeriesStatus latest() {
        SeriesStatus status = latest;
        if (status == null) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Серия ещё не запускалась.");
        }
        return status;
    }

    private void execute(SeriesStatus queued, List<ClusterRequest> requests) {
        var steps = new ArrayList<Step>();
        try {
            cluster.runSeries(requests,
                    method -> latest = queued.update(Phase.RUNNING, method, steps, null),
                    result -> {
                        steps.add(Step.from(result));
                        latest = queued.update(Phase.RUNNING, null, steps, null);
                    });
            latest = queued.update(Phase.COMPLETED, null, steps, null);
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            latest = queued.update(Phase.FAILED, null, steps, "Серия прервана.");
        } catch (ResponseStatusException exception) {
            latest = queued.update(Phase.FAILED, null, steps, exception.getReason());
        } catch (RuntimeException exception) {
            LoggerFactory.getLogger(ClusterSeries.class).error("Cluster series {} failed", queued.id(), exception);
            latest = queued.update(Phase.FAILED, null, steps, "Ошибка выполнения серии. Подробности в журнале координатора.");
        }
    }

    enum Phase {
        QUEUED, RUNNING, COMPLETED, FAILED
    }

    record SeriesStatus(UUID id, Phase status, Instant submittedAt, Instant finishedAt, String currentMethod,
                        List<String> order, List<Step> results, String error) {
        private SeriesStatus update(Phase phase, String method, List<Step> steps, String problem) {
            Instant finished = phase == Phase.COMPLETED || phase == Phase.FAILED ? Instant.now() : null;
            return new SeriesStatus(id, phase, submittedAt, finished, method, order, List.copyOf(steps), problem);
        }
    }

    record Step(UUID runId, String method, Instant startedAt, long elapsedMillis, int surviving, int informed,
                double coverage, Long t95Millis, Long t100Millis, long sentPackets, long injectedDrops,
                long receivedPackets, int disconnected, String graphUrl) {
        private static Step from(ClusterResult result) {
            return new Step(result.runId(), result.request().method(), result.startedAt(), result.elapsedMillis(),
                    result.surviving(), result.informed(), result.coverage(), result.t95Millis(), result.t100Millis(),
                    result.sentPackets(), result.injectedDrops(), result.receivedPackets(), result.disconnected(), result.graphUrl());
        }
    }
}
