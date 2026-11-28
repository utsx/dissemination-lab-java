package lab;

import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;

final class ClusterWire {
    static final int MAGIC = 0x44534C33;
    static final int PREPARE = 1;
    static final int START = 2;
    static final int STATUS = 3;
    static final int STOP = 4;
    static final byte UPDATE = 1;
    static final byte REQUEST = 2;
    static final int PACKET_BYTES = Long.BYTES + Byte.BYTES + 2 * Short.BYTES;
    static final int MAX_NODES = 500;

    private ClusterWire() {}

    record Plan(long token, int node, String implementation, long seed, double loss, boolean failed,
                int sourceCrash, int roundMillis, int timeoutMillis, int nodes) {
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
            if (size < 2 || size > MAX_NODES || node < 0 || node >= size) {
                throw new IOException("Invalid cluster topology");
            }
            return new Plan(token, node, implementation, seed, loss, failed, crash, roundMillis, timeoutMillis, size);
        }
    }

    record Sample(long firstMillis, long sent, long dropped, long received, long sendErrors) {
        static final Sample EMPTY = new Sample(-1, 0, 0, 0, 0);

        void write(DataOutputStream out) throws IOException {
            out.writeLong(firstMillis);
            out.writeLong(sent);
            out.writeLong(dropped);
            out.writeLong(received);
            out.writeLong(sendErrors);
        }

        static Sample read(DataInputStream in) throws IOException {
            return new Sample(in.readLong(), in.readLong(), in.readLong(), in.readLong(), in.readLong());
        }
    }
}
