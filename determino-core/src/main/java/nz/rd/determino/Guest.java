package nz.rd.determino;

/**
 * What a program running in the sandbox may ask of it. Only a run's threads can call these: the sandbox rewrites
 * each call to go to the run. Called outside a run, each throws {@code IllegalStateException}.
 */
public final class Guest {
    private Guest() {}

    /**
     * Puts the current thread, and the threads it starts from now on, on a host of the simulated
     * network (a node of a {@code Cluster}): an address like "10.0.0.1" or a name like "node-a". Its
     * servers listen there (unless bound to another host), "localhost" means it, and partitions
     * cut links between hosts. Threads start on "localhost".
     */
    public static void setHost(String host) {
        throw outside();
    }

    /**
     * A yes/no choice, made by the run's oracle: for test code to inject its own failures (a loader,
     * listener or factory that throws) as choices that are searched, replayed and shrunk like
     * the sandbox's own. A random oracle says yes with {@code probability}; the usual option is no.
     * {@code what} describes it (in shrunk schedules: "t1: listener throws").
     */
    public static boolean chance(String what, double probability) {
        throw outside();
    }

    /**
     * Cuts the network link between two hosts now, for {@code time} of virtual time (or until
     * an existing cut heals, if later): a partition at a moment the test chooses, rather than one
     * the oracle chooses. Nothing crosses the link until it heals, in flight or written later
     * (TCP retransmits: bytes are late, not lost), so timeouts on either side fire as they would.
     */
    public static void cut(String hostA, String hostB, java.time.Duration time) {
        throw outside();
    }

    /**
     * Sets this run's handler for fault points ({@code Scenario.faultPoint}): called on the thread that
     * reaches one, with {@code "Class#method:entry"} or {@code ":exit"} and the receiver (null for a static method or
     * a constructor's entry). It may {@link #kill} the thread's own host there (the thread stops), {@link #cut} links,
     * or sleep (a stall). Fault points it reaches itself aren't reported to it.
     */
    public static void onFaultPoint(java.util.function.BiConsumer<String, Object> handler) {
        throw outside();
    }

    /**
     * Kills everything on a host, as {@code kill -9} would: every thread on it stops at once, running no more code, not
     * even {@code finally} blocks (they end, as far as other threads can tell); its listening sockets close and its
     * connections reset. What it wrote to its files stays, synced or not. A restart is the test's: start the host's
     * program again on a thread on that host.
     *
     * <p>The caller may be on {@code host} itself (a fault hook inside the program, killing it at an exact point): then
     * it stops too, last, and the call never returns.
     *
     * @return how many threads were killed
     */
    public static int kill(String host) {
        throw outside();
    }

    /**
     * Cuts a host's power: as {@link #kill}, and then each file under {@code dataDir} is put back to what a power cut
     * leaves: its contents as of its last sync ({@code FileChannel.force}, {@code FileDescriptor.sync}), and, for what was
     * written since, a choice of the oracle (searched, replayed and shrunk like the others): all of it, none, or (for
     * appends) half, a torn write. A file that was never synced may be left with nothing in it or not be there at all,
     * unless its directory was synced or it was renamed over a file that was. Renames and deletes survive, unless
     * directories are strict ({@code directorySync}).
     *
     * @return how many threads were killed
     */
    public static int powerOff(String host, String dataDir) {
        throw outside();
    }

    /**
     * Records an event, if the run is recording ({@code Scenario.notes} or {@code recording}):
     * {@code format} with each {@code {}} replaced by the next argument, stamped with the virtual
     * time, the thread and the number of choices made so far. Free when recording is off, and
     * never a step or a choice when on, so notes don't change the run. Arguments are rendered
     * safely: strings, numbers and the like as they are; any other object by a name stable within
     * the run ({@code Channel#3}), not by its toString (pass a string for that).
     */
    public static void note(String format, Object... args) {
        throw outside();
    }

    /** {@link #note(String, Object...)} with a source label of your own (for filtering), e.g. "pool". */
    public static void noteFrom(String source, String format, Object... args) {
        throw outside();
    }

    /** {@link #note(String, Object...)} with the current thread's stack (the program's frames, innermost first). */
    public static void noteStack(String format, Object... args) {
        throw outside();
    }

    /**
     * Records a note holding the state of every thread of the run, what each is blocked on, and its stack: what
     * {@code Scenario.snapshots} writes, at a moment of the program's choosing (a virtual time, a
     * fault point) rather than every N seconds of real time. Like {@link #note}, free when recording is off and
     * never a step or a choice.
     */
    public static void noteThreads(String label) {
        throw outside();
    }

    /** Whether this run is recording: to skip building expensive note arguments. */
    public static boolean recording() {
        throw outside();
    }

    /**
     * Where this moment falls in the run's order of steps: a number larger than any that an earlier call returned, on
     * any thread, if that order is the order in which the run's memory effects happen: under {@code MemoryModel.SEQUENTIAL}
     * with no compiler layer ({@code hoistedReads}). Otherwise -1: under a weaker model a store may take effect after
     * later steps, and a hoisted read returns what memory held earlier, so step order isn't real-time order. For
     * history checkers that want real-time order between operations. Never a step or a choice,
     * so calling it doesn't change the run.
     */
    public static long stepOrder() {
        throw outside();
    }

    /** The current thread's host. */
    public static String host() {
        throw outside();
    }

    /**
     * This thread's node of a {@code Cluster}: its name, as the cluster gives it ({@code "harness"} on a thread of
     * the cluster's harness, the test code that drives the nodes). Not its {@link #host}, which several nodes may
     * share.
     */
    public static String node() {
        throw outside();
    }

    /**
     * Sends a message to a node of the {@code Cluster}, or to {@code "harness"} (which reads it with
     * {@code Cluster.Control.receive}). Strings only, so nothing but plain data leaves a node. A simpler alternative
     * to the program's own sockets, which the sandbox also models.
     */
    public static void send(String to, String message) {
        throw outside();
    }

    /** The next message to this node, waiting for ever for it. */
    public static String receive() {
        throw outside();
    }

    /** The next message to this node, or null if none arrives within {@code timeout} of virtual time. */
    public static String receive(java.time.Duration timeout) {
        throw outside();
    }

    /**
     * Writes a file of this node's disk, as a string: the same disk the program's own files are on. Lost to a power
     * cut ({@link #powerOff}) unless {@link #diskSync synced}.
     */
    public static void diskWrite(String path, String data) {
        throw outside();
    }

    /** Makes what {@link #diskWrite} wrote to {@code path} durable. */
    public static void diskSync(String path) {
        throw outside();
    }

    /** A file of this node's disk, as a string, or null if there is no such file. */
    public static String diskRead(String path) {
        throw outside();
    }

    private static IllegalStateException outside() {
        return new IllegalStateException(
                "nz.rd.determino.Guest is only callable inside the sandbox (from a run's threads)");
    }
}
