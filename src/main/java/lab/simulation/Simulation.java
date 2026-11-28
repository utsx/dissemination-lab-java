package lab.simulation;

import java.util.Arrays;
import java.util.BitSet;
import java.util.Random;
import java.util.stream.IntStream;

import lab.algorithms.DisseminationAlgorithm;
import lab.algorithms.RoundContext;

import static lab.algorithms.RoundContext.SOURCE;

final class Simulation {
    static final int[] THRESHOLDS = {50, 95, 100};
    static final int UNREACHED = -1;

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

    record Run(int informed, int[] hitRounds, int[] history, PacketNetwork.Traffic traffic) {}

    static Run simulate(DisseminationAlgorithm algorithm, Scenario scenario, Config config, long seed) {
        int nodes = scenario.nodes();
        var network = new PacketNetwork(nodes, scenario.loss(), new Random(seed ^ 0xBB67AE85L));
        failInitialNodes(network, scenario.initiallyFailed(), new Random(seed));

        var state = new RoundState(network, new Random(seed ^ 0x6A09E667L));
        var parameters = new DisseminationAlgorithm.Parameters(nodes, config.groupSize(), config.fanout());
        var action = algorithm.start(parameters);
        int surviving = scenario.surviving();
        int informed = scenario.sourceCrash() == 0 ? 1 : 0;
        int[] history = new int[config.rounds() + 1];
        history[0] = informed;
        int[] hits = new int[THRESHOLDS.length];
        Arrays.fill(hits, UNREACHED);
        updateHits(hits, 0, informed, surviving);

        int round = 1;
        for (; round <= config.rounds() && informed < surviving; round++) {
            if (round == scenario.sourceCrash()) {
                network.fail(SOURCE);
            }
            state.begin(round);
            boolean continues = action.execute(state);
            informed += state.commitDeliveries();
            history[round] = informed;
            updateHits(hits, round, informed, surviving);
            if (!continues) {
                round++;
                break;
            }
        }

        Arrays.fill(history, round, history.length, informed);
        return new Run(informed, hits, history, network.traffic());
    }

    private static void failInitialNodes(PacketNetwork network, int count, Random random) {
        if (count == 0) {
            return;
        }
        int[] peers = new int[network.nodes() - 1];
        Arrays.setAll(peers, index -> index + 1);
        for (int index = 0; index < count; index++) {
            int pick = index + random.nextInt(peers.length - index);
            int failed = peers[pick];
            peers[pick] = peers[index];
            peers[index] = failed;
            network.fail(failed);
        }
    }

    private static void updateHits(int[] hits, int round, int informed, int surviving) {
        for (int index = 0; index < hits.length; index++) {
            if (hits[index] == UNREACHED && informed * 100L >= THRESHOLDS[index] * (long) surviving) {
                hits[index] = round;
            }
        }
    }

    private static final class RoundState implements RoundContext {
        private final PacketNetwork network;
        private final Random peerRandom;
        private final BitSet known;
        private final BitSet received;
        private int round;

        private RoundState(PacketNetwork network, Random peerRandom) {
            this.network = network;
            this.peerRandom = peerRandom;
            known = new BitSet(network.nodes());
            known.set(SOURCE);
            received = new BitSet(network.nodes());
        }

        void begin(int round) {
            this.round = round;
            received.clear();
        }

        int commitDeliveries() {
            received.andNot(known);
            int newlyInformed = received.cardinality();
            known.or(received);
            return newlyInformed;
        }

        @Override
        public int number() {
            return round;
        }

        @Override
        public int nodes() {
            return network.nodes();
        }

        @Override
        public boolean isAlive(int node) {
            return network.isAlive(node);
        }

        @Override
        public boolean hasUpdate(int node) {
            return known.get(node);
        }

        @Override
        public int nextInformed(int fromInclusive) {
            return known.nextSetBit(fromInclusive);
        }

        @Override
        public int randomIndex(int bound) {
            return peerRandom.nextInt(bound);
        }

        @Override
        public boolean sendUpdate(int sender, int recipient) {
            if (!hasUpdate(sender) || !sendPacket(sender, recipient)) {
                return false;
            }
            received.set(recipient);
            return true;
        }

        @Override
        public boolean sendRequest(int sender, int recipient) {
            return sendPacket(sender, recipient);
        }

        private boolean sendPacket(int sender, int recipient) {
            if (!isAlive(sender)) {
                return false;
            }
            network.recordSend(sender);
            return network.deliver(recipient);
        }

        @Override
        public void sendGroupUpdate(int sender, IntStream recipients) {
            if (!isAlive(sender) || !hasUpdate(sender)) {
                return;
            }
            network.recordSend(sender);
            recipients.sequential().forEachOrdered(recipient -> {
                if (network.deliver(recipient)) {
                    received.set(recipient);
                }
            });
        }
    }
}
