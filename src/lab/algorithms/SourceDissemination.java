package lab.algorithms;

import lab.NodeDisseminationAlgorithm;

import java.util.stream.IntStream;

import static lab.RoundContext.SOURCE;

abstract class SourceDissemination implements NodeDisseminationAlgorithm {
    abstract int groupSize(Parameters parameters);

    @Override
    public final NodeAction startNode(Parameters parameters) {
        int groupSize = groupSize(parameters);
        return node -> {
            long first = 1L + (node.round() - 1L) * groupSize;
            if (node.id() != SOURCE || first >= parameters.nodes()) {
                return false;
            }
            int end = (int) Math.min(first + groupSize, parameters.nodes());
            for (int target = (int) first; target < end; target++) {
                node.sendUpdate(target);
            }
            return end < parameters.nodes();
        };
    }

    @Override
    public final RoundAction start(Parameters parameters) {
        int groupSize = groupSize(parameters);
        return round -> {
            long first = 1L + (round.number() - 1L) * groupSize;
            if (first >= round.nodes() || !round.isAlive(SOURCE)) {
                return false;
            }
            int end = (int) Math.min(first + groupSize, round.nodes());
            round.sendGroupUpdate(SOURCE, IntStream.range((int) first, end));
            return true;
        };
    }
}
