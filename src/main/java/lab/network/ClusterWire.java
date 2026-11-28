package lab.network;

import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

final class ClusterWire {
    static final int MAGIC = 0x44534C34;
    static final int PREPARE = 1;
    static final int START = 2;
    static final int STATUS = 3;
    static final int STOP = 4;
    static final byte UPDATE = 1;
    static final byte REQUEST = 2;
    static final int PACKET_BYTES = Long.BYTES + Byte.BYTES + 2 * Short.BYTES;
    static final int MAX_NODES = 500;
    static final int MAX_TRACE_EVENTS = 12_000;

    private ClusterWire() {}

    record Plan(long token, int node, String implementation, long seed, double loss, boolean failed,
                int sourceCrash, int roundMillis, int timeoutMillis, int nodes, boolean trace) {
        void write(DataOutputStream out) throws IOException {
            out.writeLong(token);
            out.writeInt(node);
            out.writeUTF(implementation);
            out.writeLong(seed);
            out.writeDouble(loss);
            out.writeBoolean(failed);
            out.writeInt(sourceCrash);
            out.writeInt(roundMillis);
            out.writeInt(timeoutMillis);
            out.writeInt(nodes);
            out.writeBoolean(trace);
        }

        static Plan read(DataInputStream in) throws IOException {
            long token = in.readLong();
            int node = in.readInt();
            String implementation = in.readUTF();
            long seed = in.readLong();
            double loss = in.readDouble();
            boolean failed = in.readBoolean();
            int crash = in.readInt();
            int roundMillis = in.readInt();
            int timeoutMillis = in.readInt();
            int size = in.readInt();
            boolean trace = in.readBoolean();
            if (size < 2 || size > MAX_NODES || node < 0 || node >= size) {
                throw new IOException("Invalid cluster topology");
            }
            return new Plan(token, node, implementation, seed, loss, failed, crash, roundMillis, timeoutMillis, size, trace);
        }
    }

    record Drop(int atMillis, int to, boolean request) {}

    record Sample(long firstMillis, long sent, long dropped, long received, long sendErrors,
                  List<Drop> dropTrace, boolean traceTruncated) {
        static final Sample EMPTY = new Sample(-1, 0, 0, 0, 0, List.of(), false);

        void write(DataOutputStream out) throws IOException {
            out.writeLong(firstMillis);
            out.writeLong(sent);
            out.writeLong(dropped);
            out.writeLong(received);
            out.writeLong(sendErrors);
            out.writeBoolean(traceTruncated);
            out.writeInt(dropTrace.size());
            for (var drop : dropTrace) {
                out.writeInt(drop.atMillis());
                out.writeShort(drop.to());
                out.writeBoolean(drop.request());
            }
        }

        static Sample read(DataInputStream in) throws IOException {
            long firstMillis = in.readLong();
            long sent = in.readLong();
            long dropped = in.readLong();
            long received = in.readLong();
            long sendErrors = in.readLong();
            boolean traceTruncated = in.readBoolean();
            int count = in.readInt();
            if (count < 0 || count > MAX_TRACE_EVENTS) {
                throw new IOException("Invalid drop trace size");
            }
            List<Drop> trace = count == 0 ? List.of() : new ArrayList<>(count);
            for (int i = 0; i < count; i++) {
                trace.add(new Drop(in.readInt(), in.readUnsignedShort(), in.readBoolean()));
            }
            return new Sample(firstMillis, sent, dropped, received, sendErrors, List.copyOf(trace), traceTruncated);
        }
    }
}
