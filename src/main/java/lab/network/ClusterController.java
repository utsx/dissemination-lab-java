package lab.network;

import java.io.IOException;
import java.util.List;
import java.util.UUID;

import lab.network.ClusterCoordinator.ClusterInfo;
import lab.network.ClusterCoordinator.ClusterRequest;
import lab.network.ClusterCoordinator.ClusterResult;
import lab.network.ClusterSeries.SeriesStatus;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.tags.Tag;

import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

@RestController
@ConditionalOnWebApplication(type = ConditionalOnWebApplication.Type.SERVLET)
@Tag(name = "Сетевой стенд", description = "Эксперименты отдельных Java-приложений")
final class ClusterController {
    private final ClusterCoordinator cluster;
    private final ClusterSeries series;

    ClusterController(ClusterCoordinator cluster, ClusterSeries series) {
        this.cluster = cluster;
        this.series = series;
    }

    @GetMapping("/api/cluster")
    @Operation(summary = "Показать подключённые контейнеры")
    ResponseEntity<ClusterInfo> status() {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(cluster.info());
    }

    @GetMapping(value = "/cluster-metrics", produces = "text/plain;version=0.0.4;charset=utf-8")
    byte[] metrics() throws IOException {
        return cluster.metrics();
    }

    @GetMapping(value = "/container-metrics", produces = "text/plain;version=0.0.4;charset=utf-8")
    byte[] containerMetrics() throws IOException {
        return cluster.containerMetrics();
    }

    @GetMapping(value = "/packet-graph-metrics", produces = "text/plain;version=0.0.4;charset=utf-8")
    byte[] packetGraphMetrics() throws IOException {
        return PacketGraphMetrics.expose(cluster.packetGraphs().grafanaSnapshot());
    }

    @PostMapping("/api/cluster/runs")
    @Operation(summary = "Выполнить один сетевой прогон")
    ClusterResult run(@RequestParam(defaultValue = "push-fanout") String method,
                      @RequestParam(defaultValue = "50") int nodes,
                      @RequestParam(defaultValue = "0.3") double loss,
                      @RequestParam(defaultValue = "0.1") double failed,
                      @RequestParam(defaultValue = "0") int sourceCrash,
                      @RequestParam(defaultValue = "20") int roundMillis,
                      @RequestParam(defaultValue = "4000") int timeoutMillis,
                      @RequestParam(defaultValue = "20261112") long seed,
                      @Parameter(description = "Записать передачи для графа")
                      @RequestParam(defaultValue = "false") boolean trace,
                      @Parameter(hidden = true) @RequestParam(required = false) UUID runId) throws InterruptedException {
        var request = new ClusterRequest(method, nodes, loss, failed, sourceCrash, roundMillis, timeoutMillis, seed, trace);
        return cluster.run(request, runId == null ? UUID.randomUUID() : runId);
    }

    @PostMapping("/api/cluster/series")
    @ResponseStatus(HttpStatus.ACCEPTED)
    @Operation(summary = "Запустить алгоритмы последовательно",
            description = "Серия выполняется в фоне. Порядок и прогресс доступны через GET /api/cluster/series.")
    SeriesStatus startSeries(@RequestParam(defaultValue = "50") int nodes,
                             @Parameter(description = "Вероятность потери от 0 до 1")
                             @RequestParam(defaultValue = "0.3") double loss,
                             @Parameter(description = "Доля исходно недоступных узлов")
                             @RequestParam(defaultValue = "0.1") double failed,
                             @Parameter(description = "Ноль сохраняет источник доступным весь прогон")
                             @RequestParam(defaultValue = "0") int sourceCrash,
                             @Parameter(description = "Интервал между раундами, мс")
                             @RequestParam(defaultValue = "80") int roundMillis,
                             @Parameter(description = "Предел наблюдения для одного алгоритма, мс")
                             @RequestParam(defaultValue = "12000") int timeoutMillis,
                             @RequestParam(defaultValue = "20261112") long seed,
                             @Parameter(description = "Записать передачи для графов всех шагов серии")
                             @RequestParam(defaultValue = "true") boolean trace) {
        return series.start(nodes, loss, failed, sourceCrash, roundMillis, timeoutMillis, seed, trace);
    }

    @GetMapping("/api/cluster/series")
    @Operation(summary = "Показать ход и результаты последней серии")
    ResponseEntity<SeriesStatus> latestSeries() {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(series.latest());
    }

    @GetMapping("/api/cluster/runs/traces")
    @Operation(summary = "Показать прогоны с записанным графом пакетов")
    ResponseEntity<List<PacketGraphs.Summary>> traces() {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(cluster.packetGraphs().catalog());
    }

    @GetMapping("/api/cluster/runs/live")
    @Operation(summary = "Получить новые передачи текущего прогона")
    ResponseEntity<PacketGraphs.LiveGraph> live(@RequestParam(required = false) UUID runId,
                                               @RequestParam(defaultValue = "0") int after,
                                               @Parameter(hidden = true) @RequestParam(defaultValue = "false") boolean follow) {
        var graph = cluster.packetGraphs().live(runId, after, follow);
        return graph == null ? ResponseEntity.noContent().cacheControl(CacheControl.noStore()).build()
                : ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(graph);
    }

    @GetMapping("/api/cluster/runs/{runId}/graph")
    @Operation(summary = "Получить граф передач для прогона")
    PacketGraphs.Graph graph(@PathVariable UUID runId) {
        var graph = cluster.packetGraphs().find(runId);
        if (graph == null) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Граф недоступен. Запустите прогон с trace=true.");
        }
        return graph;
    }
}
