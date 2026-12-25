package nz.rd.determino.interp;

/**
 * The run met something that has no model: a native method, a bootstrap method, a platform. The run ends with its name;
 * nothing is passed to the host JVM in its place.
 */
public final class Unmodelled extends RuntimeException {
    private final String what;

    public Unmodelled(String what) {
        super("not modelled: " + what);
        this.what = what;
    }

    public String what() {
        return what;
    }
}
