package nz.rd.determino.interp;

/**
 * Something whose state decides what the machine can still do. A layer feeds all of it and nothing else: no caches
 * (what the rest of the state gives again), no counts kept for reports. What is left out wrongly makes a search by
 * states seen leave runs out; what is put in needlessly only makes it longer.
 */
public interface State {
    void state(Digest d);
}
