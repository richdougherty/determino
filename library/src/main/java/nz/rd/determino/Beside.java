package nz.rd.determino;

/** Two runs that are the same up to a step and part there. */
public record Beside(Run run, Run other, int step) {
    /** The step that each takes where they part, and the rest of the other. */
    @Override
    public String toString() {
        Step here = run.path().get(step);
        Step there = other.path().get(step);
        return "The nearest run that goes right is the same up to step " + step + ". There\n" + here + called(here) + "\nhere, and in that one\n" + there + called(there) + "\nand then\n\n" + other.told(step + 1, true);
    }

    private String called(Step s) {
        Object by = run.calledFrom(s.stack(), s.where());
        return by == null ? "" : "\n      called at " + by;
    }
}
