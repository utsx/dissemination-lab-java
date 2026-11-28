package lab.algorithms;

import lab.NodeDisseminationAlgorithm;

final class GossipPushPull implements NodeDisseminationAlgorithm {
    @Override
    public String id() {
        return "push-pull";
    }

    @Override
    public String label(int fanout) {
        return "Gossip push–pull";
    }

    @Override
    public boolean isGossip() {
        return true;
    }

    @Override
    public NodeAction startNode(Parameters parameters) {
        return node -> {
            int peer = node.randomPeer(parameters.nodes());
            if (node.hasUpdate()) {
                node.sendUpdate(peer);
            } else {
                node.requestUpdate(peer);
            }
            return true;
        };
    }

    @Override
    public RoundAction start(Parameters parameters) {
        int[] replyFrom = new int[parameters.nodes()];
        int[] replyTo = new int[parameters.nodes()];
        return round -> {
            int replyCount = 0;
            for (int caller = 0; caller < round.nodes(); caller++) {
                if (!round.isAlive(caller)) {
                    continue;
                }
                int target = round.randomPeer(caller);
                if (round.hasUpdate(caller)) {
                    round.sendUpdate(caller, target);
                } else if (round.sendRequest(caller, target) && round.hasUpdate(target)) {
                    replyFrom[replyCount] = target;
                    replyTo[replyCount++] = caller;
                }
            }
            for (int index = 0; index < replyCount; index++) {
                round.sendUpdate(replyFrom[index], replyTo[index]);
            }
            return true;
        };
    }
}
