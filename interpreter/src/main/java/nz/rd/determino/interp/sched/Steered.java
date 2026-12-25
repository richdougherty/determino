package nz.rd.determino.interp.sched;

import java.util.List;

/**
 * Two who choose, one above the other: the first takes what it has a word on, the other is offered the rest. Where the first has spoken
 * there is one option left, so to a search below it nothing was open there.
 */
public final class Steered implements Chooser {
    /** Says what must come now. */
    public interface Driver {
        /** Which of these, or -1: any. */
        int pick(List<Offer> offers);

        /** What must be taken where something else than the next step is chosen, or -1: any. */
        default int choose(String kind, int n) {
            return -1;
        }

        /** Whether it has nothing more to say in this run. Only from there on may a search leave out what it has tried: before, the driver may have cut that short. */
        boolean over();
    }

    private final Driver driver;
    private final Chooser rest;

    public Steered(Driver driver, Chooser rest) {
        this.driver = driver;
        this.rest = rest;
    }

    @Override
    public int pick(List<Offer> offers) {
        int i = driver.pick(offers);
        if (i < 0) {
            return rest.pick(offers);
        }
        rest.pick(List.of(offers.get(i)));
        return i;
    }

    @Override
    public int choose(String kind, int n) {
        int i = driver.choose(kind, n);
        if (i < 0) {
            return rest.choose(kind, n);
        }
        rest.told(kind, n, i);
        return i;
    }

    @Override
    public void open(boolean open) {
        rest.open(open);
    }

    @Override
    public boolean isOpen() {
        return rest.isOpen();
    }

    @Override
    public boolean fresh() {
        return driver.over() && rest.fresh();
    }

    @Override
    public boolean triesAll() {
        return driver.over() && rest.triesAll();
    }
}
