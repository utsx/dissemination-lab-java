package lab.network;

import java.io.IOException;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetSocketAddress;
import java.nio.ByteBuffer;
import java.util.List;
import java.util.concurrent.atomic.AtomicLong;

/** Forwards opaque protocol datagrams over the Docker bridge without executing the algorithms. */
final class ClusterRelay implements AutoCloseable {
    private final DatagramSocket socket;
    private volatile Session session;

    ClusterRelay(int port) throws IOException {
        socket = new DatagramSocket(port);
        socket.setReceiveBufferSize(1 << 20);
        Thread.ofPlatform().daemon().name("cluster-udp-relay").start(this::receive);
    }

    Session prepare(long token, List<InetSocketAddress> peers, PacketGraphs.Capture capture) {
        var prepared = new Session(token, peers, new AtomicLong(), capture);
        session = prepared;
        return prepared;
    }

    void clear() {
        session = null;
    }

    private void receive() {
        var bytes = new byte[ClusterWire.PACKET_BYTES + 1];
        var packet = new DatagramPacket(bytes, bytes.length);
        var data = ByteBuffer.wrap(bytes);
        while (!socket.isClosed()) {
            try {
                packet.setLength(bytes.length);
                socket.receive(packet);
                Session current = session;
                if (current == null || packet.getLength() != ClusterWire.PACKET_BYTES) {
                    continue;
                }
                data.rewind();
                long token = data.getLong();
                byte type = data.get();
                int sender = Short.toUnsignedInt(data.getShort());
                int recipient = Short.toUnsignedInt(data.getShort());
                if (token == current.token() && sender < current.peers().size() && recipient < current.peers().size()
                        && (type == ClusterWire.UPDATE || type == ClusterWire.REQUEST)
                        && current.peers().get(sender).equals(packet.getSocketAddress())) {
                    packet.setSocketAddress(current.peers().get(recipient));
                    socket.send(packet);
                    current.forwarded().incrementAndGet();
                    if (current.capture() != null) {
                        current.capture().record(sender, recipient, type);
                    }
                }
            } catch (IOException exception) {
                if (!socket.isClosed()) {
                    System.err.println("UDP relay error: " + exception.getMessage());
                }
            }
        }
    }

    @Override
    public void close() {
        socket.close();
    }

    record Session(long token, List<InetSocketAddress> peers, AtomicLong forwarded, PacketGraphs.Capture capture) {}
}
