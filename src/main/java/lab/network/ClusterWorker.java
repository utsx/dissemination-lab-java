package lab.network;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.TimeUnit;

import lab.algorithms.DisseminationAlgorithm;
import lab.algorithms.NodeDisseminationAlgorithm.NodeContext;
import lab.algorithms.NodeDisseminationAlgorithm;
import lab.network.ClusterWire.Drop;
import lab.network.ClusterWire.Plan;
import lab.network.ClusterWire.Sample;

import static lab.algorithms.RoundContext.SOURCE;

public final class ClusterWorker {
    private final DatagramSocket udp;
    private final ScheduledExecutorService timer;
    private volatile ActiveRun run;

    private ClusterWorker(DatagramSocket udp, ScheduledExecutorService timer) {
        this.udp = udp;
        this.timer = timer;
    }

    public static void main(String[] args) throws IOException, InterruptedException {
        if (args.length != 2) {
            throw new IllegalArgumentException("Expected coordinator host and TCP port");
        }
        String host = args[0];
        int port = Integer.parseInt(args[1]);
        try (var udp = new DatagramSocket();
             var timer = Executors.newSingleThreadScheduledExecutor(Thread.ofPlatform().daemon().factory())) {
            var worker = new ClusterWorker(udp, timer);
            Thread.ofPlatform().daemon().name("cluster-udp").start(worker::receive);
            String name = System.getenv().getOrDefault("HOSTNAME", "node-" + udp.getLocalPort());
            var address = new InetSocketAddress(host, port);
            while (!Thread.currentThread().isInterrupted()) {
                try {
                    worker.control(address, name);
                } catch (IOException exception) {
                    worker.stop();
                    Thread.sleep(ThreadLocalRandom.current().nextLong(700, 1_500));
                    // Resolve the coordinator again after a container restart.
                    address = new InetSocketAddress(host, port);
                }
            }
        }
    }

    private void control(InetSocketAddress address, String name) throws IOException {
        try (var socket = new Socket()) {
            socket.connect(address, 2_000);
            socket.setTcpNoDelay(true);
            socket.setKeepAlive(true);
            var in = new DataInputStream(new BufferedInputStream(socket.getInputStream()));
            var out = new DataOutputStream(new BufferedOutputStream(socket.getOutputStream()));
            out.writeInt(ClusterWire.MAGIC);
            out.writeUTF(name);
            out.writeInt(udp.getLocalPort());
            out.flush();
            if (!in.readBoolean()) {
                throw new IOException("Registration rejected");
            }
            System.out.printf("Java %s node %s registered; UDP port %d%n",
                    Runtime.version().feature(), name, udp.getLocalPort());

            while (!Thread.currentThread().isInterrupted()) {
                switch (in.readUnsignedByte()) {
                    case ClusterWire.PREPARE -> {
                        Plan plan = Plan.read(in);
                        stop();
                        var networkAlgorithm = createAlgorithm(plan.implementation());
                        var parameters = new DisseminationAlgorithm.Parameters(plan.nodes(), 32, 3);
                        run = new ActiveRun(plan, networkAlgorithm.startNode(parameters), address);
                        out.writeBoolean(true);
                    }
                    case ClusterWire.START -> {
                        long time = in.readLong();
                        if (run == null) {
                            throw new IOException("No prepared run");
                        }
                        run.start(time);
                        out.writeBoolean(true);
                    }
                    case ClusterWire.STATUS -> (run == null ? Sample.EMPTY : run.snapshot()).write(out);
                    case ClusterWire.STOP -> stop().write(out);
                    default -> throw new IOException("Invalid coordinator command");
                }
                out.flush();
            }
        }
    }

    private static NodeDisseminationAlgorithm createAlgorithm(String name) throws IOException {
        if (!name.startsWith("lab.algorithms.")) {
            throw new IOException("Invalid network implementation: " + name);
        }
        try {
            var implementation = Class.forName(name, false, ClusterWorker.class.getClassLoader());
            if (!NodeDisseminationAlgorithm.class.isAssignableFrom(implementation)) {
                throw new IOException("Invalid network implementation: " + name);
            }
            var constructor = implementation.asSubclass(NodeDisseminationAlgorithm.class).getDeclaredConstructor();
            if (!constructor.trySetAccessible()) {
                throw new IOException("Cannot access network implementation: " + name);
            }
            return constructor.newInstance();
        } catch (ReflectiveOperationException exception) {
            throw new IOException("Cannot initialize network implementation: " + name, exception);
        }
    }

    private Sample stop() {
        ActiveRun current = run;
        if (current == null) {
            return Sample.EMPTY;
        }
        run = null;
        return current.stop();
    }

    private void receive() {
        byte[] bytes = new byte[ClusterWire.PACKET_BYTES + 1];
        var packet = new DatagramPacket(bytes, bytes.length);
        while (!udp.isClosed()) {
            try {
                packet.setLength(bytes.length);
                udp.receive(packet);
                ActiveRun current = run;
                if (current != null && packet.getLength() == ClusterWire.PACKET_BYTES) {
                    var data = ByteBuffer.wrap(bytes);
                    current.receive(data.getLong(), data.get(), Short.toUnsignedInt(data.getShort()),
                            Short.toUnsignedInt(data.getShort()), packet.getSocketAddress());
                }
            } catch (IOException exception) {
                if (!udp.isClosed()) {
                    System.err.println("UDP receive failed: " + exception.getMessage());
                }
            }
        }
    }

    private final class ActiveRun implements NodeContext {
        private final Plan plan;
        private final NodeDisseminationAlgorithm.NodeAction action;
        private final InetSocketAddress relay;
        private final Random peerRandom;
        private final Random lossRandom;
        private final List<Drop> dropTrace;
        private ScheduledFuture<?> ticks;
        private long firstMillis = -1;
        private long startMillis;
        private long deadline;
        private long sent;
        private long dropped;
        private long received;
        private long errors;
        private int round;
        private boolean stopped;
        private boolean traceTruncated;

        ActiveRun(Plan plan, NodeDisseminationAlgorithm.NodeAction action, InetSocketAddress relay) {
            this.plan = plan;
            this.action = action;
            this.relay = relay;
            dropTrace = plan.trace() ? new ArrayList<>() : null;
            peerRandom = new Random(plan.seed() ^ (0x9E3779B97F4A7C15L * (plan.node() + 1L)));
            lossRandom = new Random(peerRandom.nextLong());
        }

        synchronized void start(long time) {
            startMillis = time;
            deadline = time + plan.timeoutMillis();
            if (!plan.failed()) {
                if (id() == SOURCE) {
                    firstMillis = 0;
                }
                long wait = Math.max(0, time - System.currentTimeMillis());
                ticks = timer.scheduleWithFixedDelay(this::tick, wait, plan.roundMillis(), TimeUnit.MILLISECONDS);
            }
        }

        private synchronized void tick() {
            long now = System.currentTimeMillis();
            if (now < startMillis) {
                return;
            }
            if (!active(now) || !action.tick(nextRound())) {
                ticks.cancel(false);
            }
        }

        private ActiveRun nextRound() {
            round++;
            return this;
        }

        @Override
        public int id() {
            return plan.node();
        }

        @Override
        public int round() {
            return round;
        }

        @Override
        public boolean hasUpdate() {
            return firstMillis >= 0;
        }

        @Override
        public int randomIndex(int bound) {
            return peerRandom.nextInt(bound);
        }

        @Override
        public void sendUpdate(int recipient) {
            if (hasUpdate()) {
                send(recipient, ClusterWire.UPDATE);
            }
        }

        @Override
        public void requestUpdate(int recipient) {
            send(recipient, ClusterWire.REQUEST);
        }

        private void send(int recipient, byte type) {
            long now = System.currentTimeMillis();
            if (!active(now)) {
                return;
            }
            if (lossRandom.nextDouble() < plan.loss()) {
                dropped++;
                if (dropTrace != null) {
                    if (dropTrace.size() < ClusterWire.MAX_TRACE_EVENTS) {
                        dropTrace.add(new Drop((int) (now - startMillis), recipient, type == ClusterWire.REQUEST));
                    } else {
                        traceTruncated = true;
                    }
                }
                return;
            }
            byte[] bytes = ByteBuffer.allocate(ClusterWire.PACKET_BYTES)
                    .putLong(plan.token()).put(type).putShort((short) id()).putShort((short) recipient).array();
            try {
                udp.send(new DatagramPacket(bytes, bytes.length, relay));
                sent++;
            } catch (IOException exception) {
                errors++;
            }
        }

        synchronized void receive(long token, byte type, int sender, int recipient, java.net.SocketAddress endpoint) {
            long now = System.currentTimeMillis();
            if (token != plan.token() || sender >= plan.nodes() || recipient != id()
                    || !relay.equals(endpoint) || !active(now)) {
                return;
            }
            if (type == ClusterWire.UPDATE) {
                received++;
                if (!hasUpdate()) {
                    firstMillis = now - startMillis;
                }
            } else if (type == ClusterWire.REQUEST) {
                received++;
                sendUpdate(sender);
            }
        }

        private boolean active(long now) {
            return !stopped && !plan.failed() && startMillis != 0 && now >= startMillis && now < deadline
                    && (id() != SOURCE || plan.sourceCrash() == 0
                    || now < startMillis + (plan.sourceCrash() - 1L) * plan.roundMillis());
        }

        synchronized Sample snapshot() {
            if (dropTrace == null || dropTrace.isEmpty()) {
                return new Sample(firstMillis, sent, dropped, received, errors, List.of(), false);
            }
            var sample = new Sample(firstMillis, sent, dropped, received, errors, List.copyOf(dropTrace), traceTruncated);
            dropTrace.clear();
            traceTruncated = false;
            return sample;
        }

        synchronized Sample stop() {
            stopped = true;
            if (ticks != null) {
                ticks.cancel(false);
            }
            return snapshot();
        }
    }
}
