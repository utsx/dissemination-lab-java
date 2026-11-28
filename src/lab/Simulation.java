package lab;

import java.util.Arrays;
import java.util.BitSet;
import java.util.Random;

final class Simulation {
    static final int[] THRESHOLDS = {50, 95, 100};
    static final int UNREACHED = -1;

    enum Method {
        UNICAST("unicast", "Single cast"),
        MULTICAST("multicast", "Multicast"),
        BROADCAST("broadcast", "Broadcast"),
        PUSH("push", "Gossip push ×1"),
        PUSH_FANOUT("push-fanout", "Gossip push ×k"),
        PUSH_PULL("push-pull", "Gossip push–pull");

        final String id;
        private final String label;

        Method(String id, String label) {
            this.id = id;
            this.label = label;
        }

        String label(int fanout) {
            return label.replace("×k", "×" + fanout);
        }

        static Method parse(String id) {
            for (Method method : values()) {
                if (method.id.equals(id)) {
                    return method;
                }
            }
            throw new IllegalArgumentException("unknown method: " + id);
        }
    }

    record Scenario(int nodes, double loss, double failed, int sourceCrash) {
        int initiallyFailed() {
            return (int) Math.floor(nodes * failed);
        }

        int surviving() {
            return nodes - initiallyFailed() - (sourceCrash == 0 ? 0 : 1);
        }

        String csv() {
            return nodes + "," + loss + "," + failed + "," + sourceCrash;
        }
    }

    record Config(int rounds, double roundMs, int groupSize, int fanout) {}

    record Run(int informed, int[] hitRounds, int[] history, long packets,
               long lostPackets, long deadRecipientPackets, long sourceSends) {}

    static Run simulate(Method method, Scenario scenario, Config config, long seed) {
        int nodes = scenario.nodes();
        var failedRandom = new Random(seed);
        var peerRandom = new Random(seed ^ 0x6A09E667L);
        var packetRandom = new Random(seed ^ 0xBB67AE85L);
        int[] peers = new int[nodes - 1];
        Arrays.setAll(peers, index -> index);

        var network = new Network(nodes, scenario.loss(), packetRandom);
        int failedCount = scenario.initiallyFailed();
        for (int index = 0; index < failedCount; index++) {
            int pick = index + failedRandom.nextInt(peers.length - index);
            swap(peers, index, pick);
            network.alive[peers[index] + 1] = false;
        }
        Arrays.setAll(peers, index -> index);

        var known = new BitSet(nodes);
        known.set(0);
        var received = new BitSet(nodes);
        int surviving = scenario.surviving();
        int informed = scenario.sourceCrash() == 0 ? 1 : 0;
        int[] history = new int[config.rounds() + 1];
        history[0] = informed;
        int[] hits = new int[THRESHOLDS.length];
        Arrays.fill(hits, UNREACHED);
        updateHits(hits, 0, informed, surviving);

        int groupSize = switch (method) {
            case UNICAST -> 1;
            case MULTICAST -> config.groupSize();
            case BROADCAST -> nodes - 1;
            default -> 0;
        };
        int fanout = method == Method.PUSH_FANOUT ? Math.min(config.fanout(), nodes - 1) : 1;
        int[] choices = new int[fanout];
        int[] replyFrom = method == Method.PUSH_PULL ? new int[nodes] : null;
        int[] replyTo = method == Method.PUSH_PULL ? new int[nodes] : null;

        int round = 1;
        for (; round <= config.rounds() && informed < surviving; round++) {
            if (round == scenario.sourceCrash()) {
                network.alive[0] = false;
            }
            received.clear();
            if (groupSize > 0) {
                long start = 1L + (round - 1L) * groupSize;
                if (start >= nodes || !network.alive[0]) {
                    break;
                }
                network.sourceSends++;
                int end = (int) Math.min(start + groupSize, nodes);
                for (int target = (int) start; target < end; target++) {
                    if (network.deliver(target)) {
                        received.set(target);
                    }
                }
            } else if (method == Method.PUSH_PULL) {
                pushPull(network, known, received, peerRandom, replyFrom, replyTo);
            } else {
                push(network, known, received, peerRandom, peers, choices);
            }

            received.andNot(known);
            informed += received.cardinality();
            known.or(received);
            history[round] = informed;
            updateHits(hits, round, informed, surviving);
        }

        Arrays.fill(history, round, history.length, informed);
        return new Run(informed, hits, history, network.packets, network.lost,
                network.dead, network.sourceSends);
    }

    private static void push(Network net, BitSet known, BitSet received, Random random,
                             int[] peers, int[] choices) {
        for (int sender = known.nextSetBit(0); sender >= 0; sender = known.nextSetBit(sender + 1)) {
            if (!net.alive[sender]) {
                continue;
            }
            // A partial Fisher–Yates shuffle samples distinct peers without replacement.
            for (int index = 0; index < choices.length; index++) {
                int pick = index + random.nextInt(peers.length - index);
                choices[index] = pick;
                swap(peers, index, pick);
                int target = excludeSender(peers[index], sender);
                if (net.send(sender, target)) {
                    received.set(target);
                }
            }
            for (int index = choices.length - 1; index >= 0; index--) {
                swap(peers, index, choices[index]);
            }
        }
    }

    private static void pushPull(Network net, BitSet known, BitSet received, Random random,
                                 int[] replyFrom, int[] replyTo) {
        int replyCount = 0;
        for (int caller = 0; caller < net.alive.length; caller++) {
            if (!net.alive[caller]) {
                continue;
            }
            int target = excludeSender(random.nextInt(net.alive.length - 1), caller);
            if (net.send(caller, target)) {
                if (known.get(caller)) {
                    received.set(target);
                } else if (known.get(target)) {
                    replyFrom[replyCount] = target;
                    replyTo[replyCount++] = caller;
                }
            }
        }
        for (int index = 0; index < replyCount; index++) {
            if (net.send(replyFrom[index], replyTo[index])) {
                received.set(replyTo[index]);
            }
        }
    }

    private static int excludeSender(int index, int sender) {
        return index < sender ? index : index + 1;
    }

    private static void swap(int[] items, int first, int second) {
        int item = items[first];
        items[first] = items[second];
        items[second] = item;
    }

    private static void updateHits(int[] hits, int round, int informed, int surviving) {
        for (int index = 0; index < hits.length; index++) {
            if (hits[index] == UNREACHED && informed * 100L >= THRESHOLDS[index] * (long) surviving) {
                hits[index] = round;
            }
        }
    }

    private static final class Network {
        final boolean[] alive;
        final double loss;
        final Random random;
        long packets;
        long lost;
        long dead;
        long sourceSends;

        Network(int nodes, double loss, Random random) {
            this.alive = new boolean[nodes];
            Arrays.fill(alive, true);
            this.loss = loss;
            this.random = random;
        }

        boolean send(int sender, int target) {
            if (sender == 0) {
                sourceSends++;
            }
            return deliver(target);
        }

        boolean deliver(int target) {
            packets++;
            if (random.nextDouble() < loss) {
                lost++;
                return false;
            }
            if (!alive[target]) {
                dead++;
                return false;
            }
            return true;
        }
    }
}
