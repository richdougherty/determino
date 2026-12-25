package nz.rd.determino.interp.vm;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

import nz.rd.determino.interp.cpu.Loc;
import nz.rd.determino.interp.sched.Places;
import nz.rd.determino.interp.sched.Sleep.Footprint;

/**
 * What a step really did to memory, kept beside what it offered to do.
 *
 * <p>The search orders two steps only when one touches a place the other writes, and it knows what a step touches by
 * the footprint the step's code declared before it ran. Nothing ties that declaration to the code after it. The
 * ledger does: while a step runs, every read and write of an object's field or an array's element is noted where it
 * is made (Obj and Arr), and one of a place that other threads are known to touch (a loud place) that is outside the
 * footprint the step was offered with is a step the search took for independent of steps it is not independent of.
 *
 * <p>It is a check and changes nothing in a run. Off unless {@link #on} is set (LedgerTest does, for its searches) or
 * the property {@code interp.ledger} or the environment variable {@code INTERP_LEDGER} names a file to report to.
 * Memory is noted, and monitors (taking, letting go, waiting, notifying: as the object's place for its monitor) and
 * a thread's permit to go on from a park: not threads' states, the clock, files. A String's fields are left out: they are
 * written once, as it is made, and the machine reads them for its own purposes (interning, names).
 *
 */
public final class Ledger {
    /** Set while one machine's step runs on this host thread; null otherwise, and then nothing is noted. */
    private static final ThreadLocal<Ledger> RUNNING = new ThreadLocal<>();
    /** Whether any ledger is in use at all: the one check an access pays when none is. */
    private static volatile boolean inUse;

    /**
     * Accesses outside what was offered, by where in the machine's code they were made, with how often and one
     * example. With the property {@code interp.ledger} naming a file, every machine keeps a ledger and they share
     * this one table, written to the file when the JVM ends.
     */
    public final Map<String, String> outside;
    private static final Map<String, String> SHARED = java.util.Collections.synchronizedMap(new TreeMap<>());
    private static final java.util.concurrent.atomic.AtomicLong STEPS = new java.util.concurrent.atomic.AtomicLong();
    static final String FILE = System.getProperty("interp.ledger", System.getenv("INTERP_LEDGER"));
    /** Whether machines made from now on keep a ledger. */
    public static volatile boolean on = FILE != null;

    /** What the ledgers have found so far: "how often | an example | where in the machine's code". */
    public static List<String> report() {
        List<String> lines = new ArrayList<>();
        synchronized (SHARED) {
            SHARED.forEach((where, what) -> lines.add(what + " | " + where));
        }
        return lines;
    }

    /** How many steps the ledgers have watched. */
    public static long watched() {
        return STEPS.get();
    }

    /** Forgets what was found, for a test that begins. */
    public static void clear() {
        SHARED.clear();
    }

    static {
        if (FILE != null) {
            Runtime.getRuntime().addShutdownHook(new Thread(() -> {
                try {
                    List<String> lines = new ArrayList<>();
                    lines.add("steps " + STEPS.get());
                    SHARED.forEach((where, what) -> lines.add(what + " | " + where));
                    java.nio.file.Files.write(java.nio.file.Path.of(FILE + "." + ProcessHandle.current().pid()), lines);
                } catch (java.io.IOException e) {
                    throw new java.io.UncheckedIOException(e);
                }
            }));
        }
    }
    public long steps;
    public long accesses;

    private final Machine vm;
    private Footprint offered;
    private String doer;

    public Ledger(Machine vm) {
        this.vm = vm;
        this.outside = SHARED;
        inUse = true;
    }

    void begin(long actor, Footprint f) {
        offered = f;
        doer = actor >>> 32 == 0 ? "T" + actor : "actor " + Long.toHexString(actor);
        thread = actor >>> 58 == 0 ? (int) actor : 63; // a thread, or its processor finishing something of its; else the world
        steps++;
        STEPS.incrementAndGet();
        accounted.clear();
        RUNNING.set(this);
    }

    void end() {
        RUNNING.remove();
    }

    /** The machine has told the search of this access another way (a quiet place's access, noted for the next round). */
    static void accounted(Loc.Holder holder, int index, boolean write) {
        if (inUse) {
            Ledger l = RUNNING.get();
            if (l != null) {
                l.accounted.add(new Key(Places.holderId(holder), index));
            }
        }
    }

    private final java.util.Set<Key> accounted = new java.util.HashSet<>();

    static void touched(Loc.Holder holder, int index, boolean write) {
        if (inUse) {
            Ledger l = RUNNING.get();
            if (l != null) {
                l.note(holder, index, write);
            }
        }
    }

    private static final Map<String, String> SITES = new java.util.concurrent.ConcurrentHashMap<>();

    private record Key(long holder, int index) { }

    /** An access outside what its step offered, kept until another thread's access to the same place shows whether it mattered. */
    private record Outside(int thread, boolean write, String where, String example) { }

    /** For each place: which threads have read it and which have written it (bit sets by thread number). */
    private final Map<Key, long[]> touchedBy = new java.util.HashMap<>();
    private final Map<Key, List<Outside>> unoffered = new java.util.HashMap<>();
    private int thread;

    /**
     * An access outside the offered footprint matters to the search when another thread touches the same place and
     * one of the two writes: those two steps were taken for independent and are not. An object only one thread
     * ever touches may be touched freely, and so may anything while only one thread can run.
     */
    private void note(Loc.Holder holder, int index, boolean write) {
        accesses++;
        if (holder instanceof Obj o && o.klass.name.equals("java/lang/String")) {
            return;
        }
        Key key = new Key(Places.holderId(holder), index);
        long bit = 1L << (thread & 63);
        long[] by = touchedBy.computeIfAbsent(key, k -> new long[2]);
        long othersRead = by[0] & ~bit;
        long othersWrote = by[1] & ~bit;
        by[write ? 1 : 0] |= bit;
        // Earlier accesses outside their footprints that this one, by another thread, shows to matter.
        List<Outside> earlier = unoffered.get(key);
        if (earlier != null) {
            earlier.removeIf(o -> {
                if (o.thread != thread && (o.write || write)) {
                    report(o);
                    return true;
                }
                return false;
            });
        }
        boolean offeredIt = offered.all() || accounted.contains(key);
        for (long[] p : offered.places()) {
            offeredIt |= p[0] == key.holder && p[1] == index && (!write || p[2] == 1);
        }
        // A quiet place (no race on it seen so far) is the search's own business: its accesses are told to the search
        // when they are reached, and a race on it makes it loud for the next round.
        if (offeredIt || !vm.concurrent && !vm.events.on() || !vm.places.loud(holder, index)) {
            return;
        }
        // Where in the machine's code: found once for each place in the program (a method and an instruction of it).
        String in = "the processor or the world";
        if (thread < vm.threads.size() && !vm.threads.get(thread).frames.isEmpty() && doer.startsWith("T")) {
            Frame top = vm.threads.get(thread).top();
            in = top.m.owner.name + "." + top.m.node.name + " @" + top.pc;
        }
        String program = in;
        String host = SITES.computeIfAbsent(in + write, k -> {
            List<String> at = new ArrayList<>();
            for (StackTraceElement e : new Throwable().getStackTrace()) {
                String c = e.getClassName();
                if (c.endsWith(".Ledger") || c.endsWith(".Obj") || c.endsWith(".Arr") || c.endsWith(".Loc") || e.getMethodName().startsWith("lambda$note")) {
                    continue;
                }
                at.add(c.substring(c.lastIndexOf('.') + 1) + "." + e.getMethodName() + ":" + e.getLineNumber());
                if (at.size() == 10) {
                    break;
                }
            }
            return String.join(" < ", at);
        });
        Outside o = new Outside(thread, write, (write ? "write " : "read ") + host,
                "in " + program + ", " + doer + " offered " + offeredText() + ", touched " + holder + "." + index + " (" + Long.toHexString(key.holder) + ")");
        if (othersWrote != 0 || write && othersRead != 0) {
            report(o);
        } else {
            unoffered.computeIfAbsent(key, k -> new ArrayList<>()).add(o);
        }
    }

    private String offeredText() {
        StringBuilder b = new StringBuilder(offered == Footprint.REACHES ? "REACHES" : offered.places().isEmpty() ? "nothing" : "");
        for (long[] p : offered.places()) {
            b.append(p[2] == 1 ? "w" : "r").append(Long.toHexString(p[0])).append('.').append(p[1]).append(' ');
        }
        return b.toString().trim();
    }

    private void report(Outside o) {
        outside.merge(o.where, "1 | " + o.example, (old, x) -> (Integer.parseInt(old.substring(0, old.indexOf(' '))) + 1) + old.substring(old.indexOf(' ')));
    }
}
