package lab.simulation;

import java.util.Arrays;
import java.util.Random;

import lab.algorithms.RoundContext;

final class PacketNetwork {
    private final boolean[] alive;
    private final double loss;
    private final Random random;
    private long packets;
    private long lostPackets;
    private long deadRecipientPackets;
    private long sourceSends;

    PacketNetwork(int nodes, double loss, Random random) {
        this.alive = new boolean[nodes];
        Arrays.fill(alive, true);
        this.loss = loss;
        this.random = random;
    }

    int nodes() {
        return alive.length;
    }

    boolean isAlive(int node) {
        return alive[node];
    }

    void fail(int node) {
        alive[node] = false;
    }

    void recordSend(int sender) {
        if (sender == RoundContext.SOURCE) {
            sourceSends++;
        }
    }

    boolean deliver(int recipient) {
        packets++;
        if (random.nextDouble() < loss) {
            lostPackets++;
            return false;
        }
        if (!isAlive(recipient)) {
            deadRecipientPackets++;
            return false;
        }
        return true;
    }

    Traffic traffic() {
        return new Traffic(packets, lostPackets, deadRecipientPackets, sourceSends);
    }

    record Traffic(long packets, long lostPackets, long deadRecipientPackets, long sourceSends) {}
}
