package lab;

import java.io.IOException;

import lab.ClusterCoordinator.ClusterInfo;
import lab.ClusterCoordinator.ClusterRequest;
import lab.ClusterCoordinator.ClusterResult;

import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@ConditionalOnWebApplication(type = ConditionalOnWebApplication.Type.SERVLET)
final class ClusterController {
    private final ClusterCoordinator cluster;

    ClusterController(ClusterCoordinator cluster) {
        this.cluster = cluster;
    }

    @GetMapping("/api/cluster")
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

    @PostMapping("/api/cluster/runs")
    ClusterResult run(@RequestParam(defaultValue = "push-fanout") String method,
                      @RequestParam(defaultValue = "120") int nodes,
                      @RequestParam(defaultValue = "0.3") double loss,
                      @RequestParam(defaultValue = "0.1") double failed,
                      @RequestParam(defaultValue = "0") int sourceCrash,
                      @RequestParam(defaultValue = "20") int roundMillis,
                      @RequestParam(defaultValue = "4000") int timeoutMillis,
                      @RequestParam(defaultValue = "20261112") long seed) throws InterruptedException {
        return cluster.run(new ClusterRequest(method, nodes, loss, failed, sourceCrash, roundMillis, timeoutMillis, seed));
    }
}
