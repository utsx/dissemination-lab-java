package lab.network;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.SocketException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.Random;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.Consumer;

import jakarta.annotation.PostConstruct;
import jakarta.annotation.PreDestroy;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ResponseStatusException;

import lab.algorithms.AlgorithmCatalog;
import lab.algorithms.DisseminationAlgorithm;
import lab.algorithms.NodeDisseminationAlgorithm;
import lab.algorithms.RoundContext;
import lab.network.ClusterWire.Plan;
import lab.network.ClusterWire.Sample;

@Component
@ConditionalOnWebApplication(type = ConditionalOnWebApplication.Type.SERVLET)
final class ClusterCoordinator {
    private static final int CONTROL_TIMEOUT_MS = 3_000;
    private static final int START_LEAD_MS = 350;
    private static final int POLL_MS = 100;
    private static final int RESOURCE_SAMPLE_LEAD_MS = 60;
    private static final int SERIES_PAUSE_MS = 2_000;
    private final AlgorithmCatalog algorithms;
    private final int port;
    private final ContainerMetrics containerMetrics;
    private final PacketGraphs packetGraphs = new PacketGraphs();
    private final ConcurrentHashMap<String, Peer> registered = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<String, ClusterResult> latest = new ConcurrentHashMap<>();
    private final ExecutorService tasks = Executors.newVirtualThreadPerTaskExecutor();
    private final ReentrantLock control = new ReentrantLock();
    private final AtomicBoolean running = new AtomicBoolean();
    private volatile boolean seriesRunning;
    private volatile String activeAlgorithm;
    private ServerSocket server;
    private ClusterRelay relay;

    ClusterCoordinator(AlgorithmCatalog algorithms, @Value("${dissemination.cluster.port:0}") int port,
                       @Value("${dissemination.cluster.cgroups:}") String cgroups) {
        this.algorithms = algorithms;
        this.port = port;
        this.containerMetrics = new ContainerMetrics(cgroups);
    }

    @PostConstruct
    void start() throws IOException {
        if (port != 0) {
            server = new ServerSocket(port, ClusterWire.MAX_NODES);
            relay = new ClusterRelay(port);
            tasks.execute(this::accept);
            tasks.execute(this::monitorPeers);
        }
    }

    private void monitorPeers() {
        try {
            while (!server.isClosed()) {
                Thread.sleep(5_000);
                if (control.tryLock()) {
                    try {
                        exchange(peers(), (peer, index) -> peer.sample(ClusterWire.STATUS));
                    } finally {
                        control.unlock();
                    }
                }
            }
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
        }
    }

    private void accept() {
        try {
            while (!server.isClosed()) {
                Socket connection = server.accept();
                tasks.execute(() -> register(connection));
            }
        } catch (SocketException exception) {
            if (!server.isClosed()) {
                throw new IllegalStateException("Cluster listener stopped", exception);
            }
        } catch (IOException exception) {
            throw new IllegalStateException("Cluster listener stopped", exception);
        }
    }

    private void register(Socket socket) {
        Peer peer = null;
        try {
            socket.setSoTimeout(CONTROL_TIMEOUT_MS);
            socket.setTcpNoDelay(true);
            socket.setKeepAlive(true);
            var in = new DataInputStream(new BufferedInputStream(socket.getInputStream()));
            var out = new DataOutputStream(new BufferedOutputStream(socket.getOutputStream()));
            if (in.readInt() != ClusterWire.MAGIC) {
                close(socket);
                return;
            }
            String name = in.readUTF();
            int udpPort = in.readInt();
            if (name.isBlank() || name.length() > 128 || udpPort < 1 || udpPort > 65_535) {
                out.writeBoolean(false);
                out.flush();
                close(socket);
                return;
            }
            peer = new Peer(name, new InetSocketAddress(socket.getInetAddress(), udpPort), socket, in, out);
            out.writeBoolean(true);
            out.flush();
            Peer previous = registered.put(name, peer);
            if (previous != null) {
                close(previous.socket());
            }
        } catch (IOException exception) {
            if (peer != null) {
                registered.remove(peer.name(), peer);
            }
            close(socket);
        }
    }

    ClusterInfo info() {
        var peers = peers().stream().map(peer -> new PeerInfo(peer.name(), peer.address().getAddress().getHostAddress(),
                peer.address().getPort())).toList();
        return new ClusterInfo(peers.size(), running.get() || seriesRunning, peers, networkMethods());
    }

    List<String> networkMethods() {
        return algorithms.algorithms().stream().filter(NodeDisseminationAlgorithm.class::isInstance)
                .map(DisseminationAlgorithm::id).toList();
    }

    void runSeries(List<ClusterRequest> requests, Consumer<String> onStart, Consumer<ClusterResult> onFinish)
            throws InterruptedException {
        if (!control.tryLock(250, TimeUnit.MILLISECONDS)) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Другой сетевой эксперимент уже выполняется.");
        }
        seriesRunning = true;
        try {
            for (int index = 0; index < requests.size(); index++) {
                if (index > 0) {
                    Thread.sleep(SERIES_PAUSE_MS);
                }
                ClusterRequest request = requests.get(index);
                onStart.accept(request.method());
                onFinish.accept(run(request, UUID.randomUUID()));
            }
        } finally {
            seriesRunning = false;
            control.unlock();
        }
    }

    ClusterResult run(ClusterRequest request, UUID runId) throws InterruptedException {
        validate(request);
        if (!control.tryLock(250, TimeUnit.MILLISECONDS)) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Другой сетевой эксперимент уже выполняется.");
        }
        running.set(true);
        activeAlgorithm = request.method();

        List<Peer> peers = List.of();
        ContainerMetrics.RunTracker resources = null;
        boolean stopped = false;
        try {
            if (request.trace() && packetGraphs.find(runId) != null) {
                throw new ResponseStatusException(HttpStatus.CONFLICT, "Этот ID прогона уже использован.");
            }
            peers = peers();
            if (peers.size() < request.nodes()) {
                throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE,
                        "Подключено " + peers.size() + " приложений Java, запрошено " + request.nodes() + ".");
            }
            peers = peers.subList(0, request.nodes());
            long token = UUID.randomUUID().getLeastSignificantBits();
            var targets = peers.stream().map(Peer::address).toList();
            boolean[] failures = sampleFailures(request);
            String implementation = algorithms.find(request.method()).getClass().getName();
            var acknowledgements = exchange(peers, (peer, index) -> peer.prepare(new Plan(token, index, implementation,
                    request.seed(), request.loss(), failures[index], request.sourceCrash(), request.roundMillis(),
                    request.timeoutMillis(), request.nodes(), request.trace())));
            requireReady(acknowledgements);
            var names = peers.stream().map(Peer::name).toList();
            resources = containerMetrics.track(names);
            long start = System.currentTimeMillis() + START_LEAD_MS;
            var capture = request.trace() ? new PacketGraphs.Capture(start) : null;
            var transport = relay.prepare(token, targets, capture);
            requireReady(exchange(peers, (peer, index) -> peer.start(start)));
            if (capture != null) {
                packetGraphs.beginLive(runId, request, start, names, failures, capture);
            }

            if (containerMetrics.enabled()) {
                Thread.sleep(Math.max(0, start - RESOURCE_SAMPLE_LEAD_MS - System.currentTimeMillis()));
                resources.observe();
            }
            long deadline = start + request.timeoutMillis();
            Thread.sleep(Math.max(0, start - System.currentTimeMillis()));
            int surviving = surviving(request);
            while (System.currentTimeMillis() < deadline) {
                Thread.sleep(Math.min(POLL_MS, Math.max(0, deadline - System.currentTimeMillis())));
                var samples = exchange(peers, (peer, index) -> peer.sample(ClusterWire.STATUS));
                if (capture != null) {
                    packetGraphs.updateLive(samples);
                }
                resources.observeNetwork(samples);
                resources.observe();
                if (informedCount(samples, failures, request.sourceCrash()) == surviving) {
                    break;
                }
            }

            long elapsed = Math.min(request.timeoutMillis(), Math.max(0, System.currentTimeMillis() - start));
            var samples = exchange(peers, (peer, index) -> peer.sample(ClusterWire.STOP));
            stopped = true;
            resources.observeNetwork(samples);
            relay.clear();
            if (capture != null) {
                packetGraphs.updateLive(samples);
            }
            var captured = capture == null ? null : capture.finish();
            var result = result(runId, request, peers, failures, samples, start, elapsed, surviving, transport.forwarded().get());
            resources.finish(result);
            if (captured != null) {
                packetGraphs.save(result, captured);
            }
            latest.put(request.method(), result);
            return result;
        } finally {
            try {
                if (!stopped && peers.size() == request.nodes()) {
                    var samples = exchange(peers, (peer, index) -> peer.sample(ClusterWire.STOP));
                    if (resources != null) {
                        resources.observeNetwork(samples);
                    }
                }
            } finally {
                if (relay != null) {
                    relay.clear();
                }
                packetGraphs.endLive();
                activeAlgorithm = null;
                running.set(false);
                control.unlock();
            }
        }
    }

    byte[] metrics() throws IOException {
        return ClusterMetrics.expose(registered.size(), running.get(), latest.values());
    }

    byte[] containerMetrics() throws IOException {
        return containerMetrics.expose(List.copyOf(registered.keySet()), networkMethods(), activeAlgorithm);
    }

    PacketGraphs packetGraphs() {
        return packetGraphs;
    }

    void validate(ClusterRequest request) {
        if (request.nodes() < 2 || request.nodes() > ClusterWire.MAX_NODES
                || !(request.loss() >= 0 && request.loss() <= 1)
                || !(request.failed() >= 0 && request.failed() < 1)
                || request.roundMillis() < 5 || request.roundMillis() > 1_000
                || request.timeoutMillis() < 300 || request.timeoutMillis() > 30_000
                || request.sourceCrash() < 0
                || (request.sourceCrash() - 1L) * request.roundMillis() >= request.timeoutMillis()
                || surviving(request) < 1) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Параметры вне диапазона сетевого эксперимента.");
        }
        if (algorithms.algorithms().stream().noneMatch(
                algorithm -> algorithm instanceof NodeDisseminationAlgorithm && algorithm.id().equals(request.method()))) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Неизвестный сетевой алгоритм: " + request.method());
        }
    }

    private List<Peer> peers() {
        return registered.values().stream().sorted(Comparator.comparing(Peer::name)).toList();
    }

    private static int surviving(ClusterRequest request) {
        return request.nodes() - failedCount(request) - (request.sourceCrash() == 0 ? 0 : 1);
    }

    private static int failedCount(ClusterRequest request) {
        return (int) Math.floor(request.nodes() * request.failed());
    }

    private static boolean[] sampleFailures(ClusterRequest request) {
        boolean[] failed = new boolean[request.nodes()];
        int[] indices = new int[request.nodes() - 1];
        Arrays.setAll(indices, index -> index + 1);
        var random = new Random(request.seed());
        for (int i = 0; i < failedCount(request); i++) {
            int pick = i + random.nextInt(indices.length - i);
            failed[indices[pick]] = true;
            indices[pick] = indices[i];
        }
        return failed;
    }

    private static void requireReady(List<Boolean> ready) {
        if (ready.stream().anyMatch(value -> !Boolean.TRUE.equals(value))) {
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE,
                    "Узел отключился при подготовке прогона. Повторите запуск после регистрации узлов.");
        }
    }

    private static int informedCount(List<Sample> samples, boolean[] failures, int sourceCrash) {
        int informed = 0;
        for (int i = 0; i < samples.size(); i++) {
            Sample sample = samples.get(i);
            if (sample != null && sample.firstMillis() >= 0 && !excluded(i, failures, sourceCrash)) {
                informed++;
            }
        }
        return informed;
    }

    private static boolean excluded(int index, boolean[] failures, int sourceCrash) {
        return failures[index] || (index == RoundContext.SOURCE && sourceCrash > 0);
    }

    private static ClusterResult result(UUID id, ClusterRequest request, List<Peer> peers, boolean[] failures,
                                        List<Sample> samples, long start, long elapsed, int surviving, long forwarded) {
        var arrivals = new ArrayList<Long>();
        var nodes = new ArrayList<NodeResult>();
        long sent = 0;
        long dropped = 0;
        long received = 0;
        long sendErrors = 0;
        int disconnected = 0;
        for (int i = 0; i < peers.size(); i++) {
            Sample sample = samples.get(i);
            if (sample == null) {
                disconnected++;
                nodes.add(new NodeResult(i, peers.get(i).name(), failures[i], false, null, 0, 0, 0, 0));
                continue;
            }
            Long first = sample.firstMillis() < 0 ? null : sample.firstMillis();
            if (first != null && !excluded(i, failures, request.sourceCrash())) {
                arrivals.add(first);
            }
            sent += sample.sent();
            dropped += sample.dropped();
            received += sample.received();
            sendErrors += sample.sendErrors();
            nodes.add(new NodeResult(i, peers.get(i).name(), failures[i], true, first,
                    sample.sent(), sample.dropped(), sample.received(), sample.sendErrors()));
        }
        arrivals.sort(Long::compare);
        int informed = arrivals.size();
        return new ClusterResult(id, Instant.ofEpochMilli(start), request, surviving, informed,
                (double) informed / surviving, reach(arrivals, surviving, 50), reach(arrivals, surviving, 95),
                reach(arrivals, surviving, 100), elapsed, sent, forwarded, dropped, received, sendErrors, disconnected, nodes,
                request.trace() ? "/graph.html?runId=" + id : null);
    }

    private static Long reach(List<Long> arrivals, int surviving, int percent) {
        int target = (surviving * percent + 99) / 100;
        return arrivals.size() >= target ? arrivals.get(target - 1) : null;
    }

    private <T> List<T> exchange(List<Peer> peers, Operation<T> operation) throws InterruptedException {
        var commands = new ArrayList<Callable<T>>(peers.size());
        for (int index = 0; index < peers.size(); index++) {
            int node = index;
            Peer peer = peers.get(index);
            commands.add(() -> {
                try {
                    return operation.send(peer, node);
                } catch (IOException exception) {
                    registered.remove(peer.name(), peer);
                    close(peer.socket());
                    return null;
                }
            });
        }
        var replies = new ArrayList<T>(peers.size());
        for (var future : tasks.invokeAll(commands)) {
            try {
                replies.add(future.get());
            } catch (ExecutionException exception) {
                throw new IllegalStateException("Cluster control operation failed", exception.getCause());
            }
        }
        return replies;
    }

    @PreDestroy
    void stop() throws IOException {
        if (server != null) {
            server.close();
        }
        if (relay != null) {
            relay.close();
        }
        registered.values().forEach(peer -> close(peer.socket()));
        tasks.shutdownNow();
    }

    private static void close(Socket socket) {
        try {
            socket.close();
        } catch (IOException ignored) {
            // The socket is already being discarded.
        }
    }

    @FunctionalInterface
    private interface Operation<T> {
        T send(Peer peer, int index) throws IOException;
    }

    private record Peer(String name, InetSocketAddress address, Socket socket, DataInputStream in, DataOutputStream out) {
        boolean prepare(Plan plan) throws IOException {
            out.writeByte(ClusterWire.PREPARE);
            plan.write(out);
            out.flush();
            return in.readBoolean();
        }

        boolean start(long time) throws IOException {
            out.writeByte(ClusterWire.START);
            out.writeLong(time);
            out.flush();
            return in.readBoolean();
        }

        Sample sample(int command) throws IOException {
            out.writeByte(command);
            out.flush();
            return Sample.read(in);
        }
    }

    record ClusterRequest(String method, int nodes, double loss, double failed, int sourceCrash,
                          int roundMillis, int timeoutMillis, long seed, boolean trace) {}

    record ClusterInfo(int registered, boolean running, List<PeerInfo> peers, List<String> methods) {}

    record PeerInfo(String name, String address, int udpPort) {}

    record ClusterResult(UUID runId, Instant startedAt, ClusterRequest request, int surviving, int informed,
                         double coverage, Long t50Millis, Long t95Millis, Long t100Millis, long elapsedMillis,
                         long sentPackets, long forwardedPackets, long injectedDrops, long receivedPackets, long sendErrors,
                         int disconnected, List<NodeResult> nodes, String graphUrl) {}

    record NodeResult(int node, String name, boolean failedAtStart, boolean connected, Long firstMillis,
                      long sentPackets, long injectedDrops, long receivedPackets, long sendErrors) {}
}
