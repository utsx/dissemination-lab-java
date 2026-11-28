package lab.algorithms;

import lab.DisseminationAlgorithm;
import lab.RoundContext;

import java.util.Arrays;

abstract class PushDissemination implements DisseminationAlgorithm {
    abstract int contacts(Parameters parameters);

    @Override
    public final boolean isGossip() {
        return true;
    }

    @Override
    public final RoundAction start(Parameters parameters) {
        int[] peers = new int[parameters.nodes() - 1];
        Arrays.setAll(peers, index -> index);
        int[] choices = new int[Math.min(contacts(parameters), peers.length)];
        return round -> {
            for (int sender = round.nextInformed(0); sender >= 0; sender = round.nextInformed(sender + 1)) {
                if (round.isAlive(sender)) {
                    sendToDistinctPeers(round, sender, peers, choices);
                }
            }
            return true;
        };
    }

    private static void sendToDistinctPeers(RoundContext round, int sender, int[] peers, int[] choices) {
        // A partial Fisher–Yates shuffle samples distinct peers without replacement.
        for (int index = 0; index < choices.length; index++) {
            int pick = index + round.randomIndex(peers.length - index);
            choices[index] = pick;
            swap(peers, index, pick);
            int peer = peers[index];
            round.sendUpdate(sender, peer < sender ? peer : peer + 1);
        }
        for (int index = choices.length - 1; index >= 0; index--) {
            swap(peers, index, choices[index]);
        }
    }

    private static void swap(int[] peers, int first, int second) {
        int peer = peers[first];
        peers[first] = peers[second];
        peers[second] = peer;
    }
}
