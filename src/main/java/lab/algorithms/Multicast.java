package lab.algorithms;

final class Multicast extends SourceDissemination {
    @Override
    public String id() {
        return "multicast";
    }

    @Override
    public String label(int fanout) {
        return "Multicast";
    }

    @Override
    int groupSize(Parameters parameters) {
        return parameters.groupSize();
    }
}
