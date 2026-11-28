package lab.algorithms;

final class GossipPushFanout extends PushDissemination {
    @Override
    public String id() {
        return "push-fanout";
    }

    @Override
    public String label(int fanout) {
        return "Gossip push ×" + fanout;
    }

    @Override
    int contacts(Parameters parameters) {
        return parameters.fanout();
    }
}
