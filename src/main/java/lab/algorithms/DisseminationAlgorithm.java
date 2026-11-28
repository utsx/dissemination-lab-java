package lab.algorithms;

/**
 * Spring discovers concrete implementations in lab.algorithms and its subpackages as beans.
 * Keep mutable state in the action returned by start so concurrent runs can use the same bean.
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
