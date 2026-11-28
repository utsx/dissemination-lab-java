package lab.algorithms;

import java.util.stream.IntStream;

/** Access to the round's initial state, peer randomness, and simulated transport. */
public interface RoundContext {
    int SOURCE = 0;

    int number();

    int nodes();

    boolean isAlive(int node);

    boolean hasUpdate(int node);

    /** Returns the next informed node at or after the given index, or -1. */
    int nextInformed(int fromInclusive);

    int randomIndex(int bound);

    default int randomPeer(int sender) {
        int index = randomIndex(nodes() - 1);
        return index < sender ? index : index + 1;
    }

    /** Attempts to deliver data from a live, informed sender. Received data applies next round. */
    boolean sendUpdate(int sender, int recipient);

    /** Attempts to deliver a request from a live sender and returns whether it arrived. */
    boolean sendRequest(int sender, int recipient);

    /** Sends one group operation with a separate delivery attempt for each recipient in stream order. */
    void sendGroupUpdate(int sender, IntStream recipients);
}
