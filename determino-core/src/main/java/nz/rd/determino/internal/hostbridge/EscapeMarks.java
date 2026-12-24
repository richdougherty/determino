package nz.rd.determino.internal.hostbridge;

/**
 * The escape detector's marks ({@code Escapes}, in the host agent): which of the host's JDK classes a run's thread
 * entered while the program's code, not the sandbox's, was the innermost caller outside the JDK.
 *
 * <p>Every instrumented JDK method starts with {@code if (EscapeMarks.on) EscapeMarks.mark(classId)}; every method of
 * determino's and of the program's classes brackets its body with {@link #enter} and {@link #exit}, so that a run's
 * thread always knows which side its innermost frame outside the JDK is on. The methods here call nothing but
 * {@code Thread.currentThread} and {@code System.identityHashCode}, both native, so never instrumented code.
 *
 * <p>Loaded by the bootstrap class loader, beside {@link HostBridge}. A run's thread has a slot in a small table keyed
 * by its identity hash (open addressing; a slot freed is kept as {@code FREE} so later probes go past it), taken
 * when the engine starts it ({@link #begin}) and given back when it ends ({@link #end}). Only the thread itself
 * writes its slot's side, and only it looks itself up.
 */
public final class EscapeMarks {
    private EscapeMarks() {}

    /** Set once the JDK is instrumented: read by every instrumented JDK method. */
    public static boolean on;

    public static final int CLASSES = 1 << 16;

    /** By class id: entered on a run's thread whose innermost frame outside the JDK was the program's. */
    public static final boolean[] program = new boolean[CLASSES];

    public static final int PROGRAM = 1;
    public static final int RUNTIME = 2;

    private static final int SLOTS = 1 << 12;
    private static final Object FREE = new Object();
    private static final Object[] threads = new Object[SLOTS];
    private static final byte[] sides = new byte[SLOTS];
    /** The longest probe any thread's slot took: a lookup goes no further. Only grows. */
    private static int longest;

    private static int slot(Thread t) {
        int h = System.identityHashCode(t);
        for (int i = 0, n = longest; i <= n; i++) {
            int s = (h + i) & (SLOTS - 1);
            if (threads[s] == t) {
                return s;
            }
        }
        return -1;
    }

    /** A JDK class's method was entered. */
    public static void mark(int classId) {
        int s = slot(Thread.currentThread());
        if (s >= 0 && sides[s] == PROGRAM) {
            program[classId] = true;
        }
    }

    /** A method of {@code side} was entered: what {@link #exit} restores, or -1 off a run's thread. */
    public static int enter(int side) {
        int s = slot(Thread.currentThread());
        if (s < 0) {
            return -1;
        }
        int was = sides[s];
        sides[s] = (byte) side;
        return s << 2 | was;
    }

    /** That method returns or throws: its caller's side again. */
    public static void exit(int token) {
        if (token >= 0) {
            sides[token >>> 2] = (byte) (token & 3);
        }
    }

    /** A catch block of a method of {@code side}: an exception may have left a callee's side behind. */
    public static void resume(int side) {
        int s = slot(Thread.currentThread());
        if (s >= 0) {
            sides[s] = (byte) side;
        }
    }

    /** A run's thread starts on this host thread, in determino's code: for {@link #end}, or -1 if the table is full. */
    public static synchronized int begin() {
        Thread t = Thread.currentThread();
        int h = System.identityHashCode(t);
        int free = -1;
        int probe = -1;
        for (int i = 0; i < SLOTS; i++) {
            int s = (h + i) & (SLOTS - 1);
            Object o = threads[s];
            if (o == t) {
                free = s; // left behind by a run's thread that ended without end()
                probe = i;
                break;
            }
            if (free < 0 && (o == null || o == FREE)) {
                free = s;
                probe = i;
            }
            if (o == null) {
                break;
            }
        }
        if (free < 0) {
            return -1;
        }
        threads[free] = t;
        sides[free] = RUNTIME;
        if (probe > longest) {
            longest = probe;
        }
        return free;
    }

    /** The run's thread {@link #begin} started has ended. */
    public static synchronized void end(int slot) {
        if (slot >= 0) {
            threads[slot] = FREE;
            sides[slot] = 0;
        }
    }
}
