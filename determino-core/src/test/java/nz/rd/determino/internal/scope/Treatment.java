package nz.rd.determino.internal.scope;

/**
 * How a class is treated, as four switches. A class's
 * treatment is resolved once, from the scoped settings that give each switch ({@link JdkScopes#OWN_COPY},
 * {@link JdkScopes#STEPPED_INSIDE}, and the JDK table's call kinds), and every decision the rewriter and the runtime make
 * about a class reads one switch of it. Internal: the switches aren't public; the names of the standard values are.
 *
 * @param ownCopy each run has its own copy of the class (its own statics, its own initialisation, the sandbox's
 *     hashes); otherwise the run uses the host JVM's class, shared by every run
 * @param steppedInside threads can switch inside the class's code: its shared fields and array elements are locations
 *     under the memory model, its locks, parks and waits are steps, its loops have loop hooks
 * @param callSynchronises a call into the class, whose code isn't stepped, is a place to switch threads and a fence
 *     ({@code JdkCallsRt.jdkCall}); false for a class stepped inside, whose own steps say what a call does
 * @param useChecked two threads calling into one object of the class with no happens-before between them, at least
 *     one call changing it, ends the run ({@code ConcurrentUse}). On by default; off under
 *     {@code concurrentUse(**)=EXPLORED} and for an immutable class ({@link #unchecked})
 */
public record Treatment(boolean ownCopy, boolean steppedInside, boolean callSynchronises, boolean useChecked) {
    /** The program, a library being tested, the JDK classes a scenario brings inside: every access a location. */
    public static final Treatment UNDER_TEST = new Treatment(true, true, false, false);

    /**
     * A copy whose code isn't stepped, each call one step and a fence: ConcurrentHashMap, the j.u.c queues and locks,
     * Hashtable, the synchronized wrappers. Where its code waits (a lock another thread holds while it runs the
     * program's lambda, a take on an empty queue) is the run's, a step ({@code CopyBlocking}).
     */
    public static final Treatment THREAD_SAFE = new Treatment(true, false, true, false);

    /** A copy whose code isn't stepped, called as it is, its concurrent use checked: HashMap, ArrayList. */
    public static final Treatment NOT_THREAD_SAFE = new Treatment(true, false, false, true);

    /** Internal only: NOT_THREAD_SAFE without its check, under {@code concurrentUse(**)=EXPLORED} or for an immutable class. */
    public static final Treatment NOT_THREAD_SAFE_UNCHECKED = new Treatment(true, false, false, false);

    /**
     * The host's class, called as it is: String, Math, the boxes. A run may not use one whose static state may change
     * ({@code Program.refusedStateless}).
     */
    public static final Treatment STATELESS = new Treatment(false, false, false, false);

    /**
     * Internal only: the host's class, each call one step and a fence. A JDK class that may synchronise and isn't
     * copied (the j.u.c locks and atomics, java.io), or that no one has reviewed: it shares its state across runs.
     */
    public static final Treatment HOST_THREAD_SAFE = new Treatment(false, false, true, false);

    /** A class whose code isn't stepped: the copy's or the host's, as a call into it {@code synchronises} or not. */
    public static Treatment unstepped(boolean ownCopy, boolean synchronises) {
        return ownCopy ? (synchronises ? THREAD_SAFE : NOT_THREAD_SAFE) : (synchronises ? HOST_THREAD_SAFE : STATELESS);
    }

    /** This treatment without the concurrent-use check. */
    public Treatment unchecked() {
        return new Treatment(ownCopy, steppedInside, callSynchronises, false);
    }

    /** The standard value's name, where it is one. */
    @Override
    public String toString() {
        if (equals(UNDER_TEST)) {
            return "UNDER_TEST";
        } else if (equals(THREAD_SAFE)) {
            return "THREAD_SAFE";
        } else if (equals(NOT_THREAD_SAFE)) {
            return "NOT_THREAD_SAFE";
        } else if (equals(NOT_THREAD_SAFE_UNCHECKED)) {
            return "NOT_THREAD_SAFE_UNCHECKED";
        } else if (equals(STATELESS)) {
            return "STATELESS";
        } else if (equals(HOST_THREAD_SAFE)) {
            return "HOST_THREAD_SAFE";
        }
        return "Treatment[ownCopy=" + ownCopy + ", steppedInside=" + steppedInside + ", callSynchronises="
                + callSynchronises + ", useChecked=" + useChecked + "]";
    }
}
