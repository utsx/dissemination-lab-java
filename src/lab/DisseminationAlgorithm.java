package lab;

/**
 * A protocol discovered from a top-level implementation in lab.algorithms or a subpackage.
 * Implementations must have a no-argument constructor. Keep mutable state in the action
 * returned by start so concurrent runs can use the same algorithm.
 */
public interface DisseminationAlgorithm {
    /** A unique CLI identifier made of lowercase letters, digits, and hyphens. */
    String id();

    default String label(int fanout) {
        return id();
    }

    default boolean isGossip() {
        return false;
    }

    RoundAction start(Parameters parameters);

    record Parameters(int nodes, int groupSize, int fanout) {}

    @FunctionalInterface
    interface RoundAction {
        /** Executes one round. Return false if the protocol has finished sending. */
        boolean execute(RoundContext round);
    }
}
