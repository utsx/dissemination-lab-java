package lab.algorithms;

import lab.DisseminationAlgorithm;

import java.util.stream.IntStream;

import static lab.RoundContext.SOURCE;

abstract class SourceDissemination implements DisseminationAlgorithm {
    abstract int groupSize(Parameters parameters);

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
