package nz.rd.determino.world;

/** A run ended before reaching the requested place. */
public final class NotReachedException extends DeterminoException {
    private static final long serialVersionUID = 1;

    NotReachedException(String what) {
        super(what);
    }
}
