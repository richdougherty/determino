package nz.rd.determino.guest;

/**
 * Somebody outside the machine, for programs written to be run by the referee: a client that was told something (an
 * acknowledgement, say) keeps knowing it when the machine's power fails. A program's {@code recover()} can ask what
 * was told, to check that nothing acknowledged was lost. On a real JVM nothing is kept.
 */
public final class Outside {
    private Outside() {}

    /** Tells the outside one thing. */
    public static void tell(String what) {}

    /** How many things the outside has been told, by this start of the machine and those before it. */
    public static int told() {
        return 0;
    }
}
