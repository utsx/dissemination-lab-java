package lab.algorithms;

/** Protocol behavior in one JVM. A node knows only its own state and a list of peers. */
public interface NodeDisseminationAlgorithm extends DisseminationAlgorithm {
    NodeAction startNode(Parameters parameters);

    @FunctionalInterface
    interface NodeAction {
        /** Return false when this node has no further scheduled sends. It can still receive packets. */
        boolean tick(NodeContext node);
    }

    interface NodeContext {
        int id();

        int round();

        boolean hasUpdate();

        int randomIndex(int bound);

        void sendUpdate(int recipient);

        void requestUpdate(int recipient);

        default int randomPeer(int nodes) {
            int index = randomIndex(nodes - 1);
            return index < id() ? index : index + 1;
        }
    }
}
