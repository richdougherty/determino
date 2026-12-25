package nz.rd.determino.interp.cpu;

/**
 * A processor went on with a value that its load, when it finished, did not read. A real processor throws that work
 * away and does it again; here the run is thrown away: it is no run of the program. See {@link Core}.
 */
public final class Squashed extends RuntimeException {
    public Squashed(String what) {
        super(what, null, false, false);
    }
}
