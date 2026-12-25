package nz.rd.determino.guest;

/**
 * A service of the referee's, for programs written to be run by it: the one way a program says where a network
 * connection may be reset. On a real JVM it does nothing.
 */
public final class Wire {
    private Wire() {}

    /**
     * Here one of the connections that are open may be reset, or none (the run's chooser says): what was sent and not
     * yet read is lost in both directions, and reads and writes at both ends fail from then on. Returns whether one was.
     */
    public static boolean mayReset() {
        return false;
    }
}
