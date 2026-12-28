package nz.rd.determino.world;

/** The program does something that the machine doesn't have. The message names it. */
public final class NotModelledException extends DeterminoException {
    private static final long serialVersionUID = 1;

    NotModelledException(String what) {
        super(what);
    }
}
