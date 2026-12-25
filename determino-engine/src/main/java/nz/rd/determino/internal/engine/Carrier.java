package nz.rd.determino.internal.engine;

import java.util.concurrent.ConcurrentLinkedDeque;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.LockSupport;
import java.util.function.Supplier;

/**
 * A host thread that runs one thread of a run after another. Starting a platform thread costs more than a short
 * run's steps do, so a carrier whose thread has ended waits for the next run's, and ends itself when runs stop
 * coming: with none in progress and none begun for {@link #IDLE_NANOS}, which a search's runs never leave between
 * them, so that a non-daemon carrier doesn't keep the JVM up long after the last run (a program using the API from its
 * own {@code main} exits soon after its runs).
 *
 * <p>Daemon and non-daemon carriers are kept apart: a {@code Thread} the program makes takes its daemon status from
 * the thread that makes it, so a carrier has to be what the thread it carries is. What a thread leaves in its carrier
 * (thread-locals) is for the layer above to clear: {@link Engine#beforeCarrierIsReused}.
 */
final class Carrier extends Thread {
    /** {@code -Ddetermino.internal.reuseCarriers=false}: a new host thread for every thread of every run. */
    static final boolean REUSE = nz.rd.determino.internal.engine.SystemProperties.flag(nz.rd.determino.internal.engine.SystemProperties.INTERNAL_REUSE_CARRIERS, true);

    /**
     * The thread of a run it carries now, or null: what {@link Engine#current()} answers on it, a field read where a
     * ThreadLocal's lookup missed often (a reused host thread's map fills with the program's own thread-locals).
     */
    ProgramThread current;

    /** From now on this carries {@code t}: called on it. */
    synchronized void carries(ProgramThread t) {
        current = t;
    }

    /** Whether it has begun to carry {@code t}, and still does: asked by the host. */
    synchronized boolean isCarrying(ProgramThread t) {
        return current == t;
    }

    /** It carries nothing until it carries the next one, and an interrupt meant for {@code current} ends here: called on it. */
    synchronized void leaves() {
        current = null;
        Thread.interrupted();
    }

    /**
     * Interrupts it if it still carries {@code t}. The host interrupts a thread stuck in real code once it has ended the
     * run, which may let the thread go by itself: interrupted regardless, a carrier that had gone back to the pool took
     * the interrupt to the next thread it carried.
     */
    synchronized void interruptIfCarrying(ProgramThread t) {
        if (current == t) {
            interrupt();
        }
    }

    private static final java.util.regex.Pattern TOLD =
            java.util.regex.Pattern.compile("(-Xss|-XX:ThreadStackSize=)(\\d{1,10})([kKmMgG]?)");

    /**
     * How large a stack a run's thread has at the least, in bytes. A program's calls take several times the stack they do
     * on the JVM, as its code calls into determino and is compiled less: with the usual megabyte it overflowed at a tenth of
     * the depth. Not much more, though: endless recursion must fill it well before the step limit, or the program never sees
     * its StackOverflowError. With 16 MB, or 8, some runs did reach the limit first. A larger one that the JVM is told to use
     * ({@code -Xss}) is kept to, as is one that the program's thread asks for.
     */
    static final long STACK = Math.max(
            SystemProperties.number(SystemProperties.INTERNAL_STACK_SIZE, 2L << 20), asTheJvmIsTold(arguments()));

    @SuppressWarnings("removal")
    private static java.util.List<String> arguments() {
        try {
            return java.security.AccessController.doPrivileged((java.security.PrivilegedAction<java.util.List<String>>) () ->
                    java.lang.management.ManagementFactory.getRuntimeMXBean().getInputArguments());
        } catch (RuntimeException | LinkageError e) {
            return java.util.List.of(); // A JVM that doesn't say.
        }
    }

    /** The stack size in a JVM's arguments, in bytes, or 0: the last counts. */
    static long asTheJvmIsTold(java.util.List<String> arguments) {
        long told = 0;
        for (String a : arguments) {
            java.util.regex.Matcher m = TOLD.matcher(a);
            if (m.matches()) {
                long n = Long.parseLong(m.group(2));
                boolean kilobytes = m.group(1).startsWith("-XX");
                told = switch (m.group(3).toLowerCase(java.util.Locale.ROOT)) {
                    case "k" -> n << 10;
                    case "m" -> n << 20;
                    case "g" -> n << 30;
                    default -> n;
                } << (kilobytes ? 10 : 0);
            }
        }
        return told;
    }

    /** What an idle carrier is called: not a name of a run's thread, which starts {@code determino-}. */
    static final String IDLE_NAME = "idle determino carrier";

    /**
     * How long an idle carrier waits before it looks again at whether runs are still coming ({@link Engine#runsFlow}):
     * the last run's carriers are gone within two of these of its start.
     */
    static final long IDLE_NANOS = TimeUnit.MILLISECONDS.toNanos(100);

    /** How many carriers were ever made (each is a platform thread started): for tests. */
    static final java.util.concurrent.atomic.AtomicInteger MADE = new java.util.concurrent.atomic.AtomicInteger();
    /** Where it waits for its next thread, and which processor it keeps to. */
    private final Lane lane;
    /** The processor it was last kept to, or -1: its own to read and write. */
    private int processor = -1;

    /** Run on a carrier before each thread it carries: see {@link Engine#beforeCarrierIsReused}. */
    static volatile Runnable beforeReuse;

    private volatile Runnable work;
    private Supplier<CountDownLatch> left;
    /** As made: given back to each thread it carries, so that none finds what the one before it set. */
    private final ClassLoader loader;
    private final int priority;

    /** It has a larger stack than others, which its thread asked for: it carries that one and ends. */
    private final boolean forOne;

    private Carrier(boolean daemon, Lane lane, long stack) {
        super(null, null, IDLE_NAME, Math.max(stack, STACK), false);
        forOne = stack > STACK;
        setDaemon(daemon);
        this.lane = lane;
        loader = getContextClassLoader();
        priority = getPriority();
        MADE.incrementAndGet();
    }

    private static ConcurrentLinkedDeque<Carrier> idle(boolean daemon, Lane lane) {
        return daemon ? lane.idleDaemons : lane.idle;
    }

    /** An idle carrier, or a new one, to {@link #go}, with a stack of {@code stack} bytes at the least. */
    static Carrier take(boolean daemon, Lane lane, long stack) {
        Carrier c = stack > STACK ? null : idle(daemon, lane).pollFirst();
        return c != null ? c : made(daemon, lane, stack);
    }

    /**
     * A new one, made with no caller's rights: a thread keeps the access context it is made in, which names the classes on
     * the stack, and through them the loader of the program whose thread starts another.
     */
    @SuppressWarnings("removal") // The security manager's. Where it is gone, so is the context a thread keeps.
    static Carrier made(boolean daemon, Lane lane, long stack) {
        return java.security.AccessController.doPrivileged(
                (java.security.PrivilegedAction<Carrier>) () -> new Carrier(daemon, lane, stack));
    }

    /**
     * Runs {@code work} on this carrier under {@code name}, and then, when it is free again, {@code left}: what that
     * gives is counted down last, if it isn't null, when the carrier holds nothing of the run.
     */
    void go(String name, Runnable work, Supplier<CountDownLatch> left) {
        setName(name);
        this.left = left;
        this.work = work;
        if (getState() == State.NEW) {
            start();
        } else {
            LockSupport.unpark(this);
        }
    }

    @Override
    public void run() {
        ConcurrentLinkedDeque<Carrier> idle = idle(isDaemon(), lane);
        while (true) {
            Runnable w = work;
            if (w == null) {
                LockSupport.parkNanos(idle, IDLE_NANOS);
                if (work == null) {
                    nz.rd.determino.internal.engine.EngineStats.IDLE_WAKES.increment();
                }
                // Taken from the idle carriers by whoever gives it work; if it takes itself out first, nobody will.
                if (work == null && !Engine.runsFlow(System.nanoTime()) && idle.remove(this)) {
                    return;
                }
                continue;
            }
            int p = lane.processor;
            if (p >= 0 && p != processor) {
                processor = Affinity.pin(p) ? p : -1;
            }
            try {
                Runnable fresh = beforeReuse;
                if (fresh != null) {
                    try {
                        fresh.run();
                    } catch (Throwable t) {
                        // Said here, and the thread still runs: skipped, its run would have nothing that steps and
                        // the watchdog would give it up some seconds on.
                        System.err.println("determino: a carrier's freshening threw: " + t);
                        t.printStackTrace();
                    }
                }
                w.run();
            } catch (Throwable t) {
                // A run's thread reports its own end: what is thrown here is out of that reporting (an Error inside
                // it, a StackOverflowError while copying a stack). Say so, rather than lose it.
                System.err.println("determino: a carrier's work threw after its own handling: " + t);
                t.printStackTrace();
            }
            Thread.interrupted();
            setName(IDLE_NAME);
            // Not the run's loader kept alive while idle, nor its priority or handler on the next run's thread.
            setContextClassLoader(loader);
            setPriority(priority);
            setUncaughtExceptionHandler(null);
            work = null;
            w = null; // This frame's too, before the run is said to be over: whoever waits for that may look for what it held.
            Supplier<CountDownLatch> l = left;
            left = null;
            if (!forOne) {
                idle.addFirst(this);
            }
            CountDownLatch last = l.get();
            l = null;
            if (last != null) {
                last.countDown();
            }
            if (forOne) {
                return;
            }
        }
    }
}
