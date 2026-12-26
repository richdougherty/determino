package nz.rd.determino.world;

/** A run ended before it came to the place that was asked for. */
public final class NotReachedException extends RuntimeException {
    private static final long serialVersionUID = 1;

    NotReachedException(String what) {
        super(what);
    }
}
