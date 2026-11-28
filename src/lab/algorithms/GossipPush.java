package lab.algorithms;

final class GossipPush extends PushDissemination {
    @Override
    public String id() {
        return "push";
    }

    @Override
    public String label(int fanout) {
        return "Gossip push ×1";
    }

    @Override
    int contacts(Parameters parameters) {
        return 1;
    }
}
