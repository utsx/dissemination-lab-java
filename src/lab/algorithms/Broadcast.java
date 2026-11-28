package lab.algorithms;

final class Broadcast extends SourceDissemination {
    @Override
    public String id() {
        return "broadcast";
    }

    @Override
    public String label(int fanout) {
        return "Broadcast";
    }

    @Override
    int groupSize(Parameters parameters) {
        return parameters.nodes() - 1;
    }
}
