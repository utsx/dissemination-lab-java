package lab.algorithms;

final class SingleCast extends SourceDissemination {
    @Override
    public String id() {
        return "unicast";
    }

    @Override
    public String label(int fanout) {
        return "Single cast";
    }

    @Override
    int groupSize(Parameters parameters) {
        return 1;
    }
}
