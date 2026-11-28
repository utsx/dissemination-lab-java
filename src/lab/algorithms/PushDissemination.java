package lab.algorithms;

import lab.NodeDisseminationAlgorithm;

import java.util.Arrays;
import java.util.function.IntConsumer;
import java.util.function.IntUnaryOperator;

abstract class PushDissemination implements NodeDisseminationAlgorithm {
    abstract int contacts(Parameters parameters);

    @Override
    public final boolean isGossip() {
        return true;
    }

    @Override
    public final RoundAction start(Parameters parameters) {
        var sampler = new PeerSampler(parameters.nodes(), contacts(parameters));
        return round -> {
            for (int sender = round.nextInformed(0); sender >= 0; sender = round.nextInformed(sender + 1)) {
                if (round.isAlive(sender)) {
                    int source = sender;
                    sampler.sample(sender, round::randomIndex, target -> round.sendUpdate(source, target));
                }
            }
            return true;
        };
    }

    @Override
    public final NodeAction startNode(Parameters parameters) {
        var sampler = new PeerSampler(parameters.nodes(), contacts(parameters));
        return node -> {
            if (node.hasUpdate()) {
                sampler.sample(node.id(), node::randomIndex, node::sendUpdate);
            }
            return true;
        };
    }

    private static final class PeerSampler {
        private final int[] peers;
        private final int[] choices;

        PeerSampler(int nodes, int contacts) {
            peers = new int[nodes - 1];
            Arrays.setAll(peers, index -> index);
            choices = new int[Math.min(contacts, peers.length)];
        }

        void sample(int sender, IntUnaryOperator randomIndex, IntConsumer contact) {
            // A partial Fisher–Yates shuffle samples distinct peers without replacement.
            for (int index = 0; index < choices.length; index++) {
                int pick = index + randomIndex.applyAsInt(peers.length - index);
                choices[index] = pick;
                swap(index, pick);
                int peer = peers[index];
                contact.accept(peer < sender ? peer : peer + 1);
            }
            for (int index = choices.length - 1; index >= 0; index--) {
                swap(index, choices[index]);
            }
        }

        private void swap(int first, int second) {
            int peer = peers[first];
            peers[first] = peers[second];
            peers[second] = peer;
        }
    }
}
