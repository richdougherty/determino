package examples.spin.corpus;

import examples.spin.lib.Awaitable;
import examples.spin.lib.Idler;
import examples.spin.lib.Ring;
import examples.spin.lib.Ticker;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicIntegerArray;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.LongAdder;
import java.util.function.BooleanSupplier;

/**
 * Loops that are hard for spin detection, each a method of its own (so a rule names its loops as
 * {@code examples.spin.corpus.Corpus#method[n]}). Each starts a thread and waits for it, or gets somewhere on its own;
 * what a JVM can print is in {@code LoopCorpus.EXPECTED}, with why. Everything one thread waits on is volatile or
 * atomic, so a JIT can't hoist the read and make a JVM hang.
 */
public class Corpus {
    static volatile Object ref;
    static int staticTurns;
    static volatile int seen;
    static volatile boolean late;

    int turns;
    volatile int volatileTurns;
    int sink;
    int cursor, tick;

    private static Thread start(String name, Runnable r) {
        Thread t = new Thread(r, name);
        t.start();
        return t;
    }

    private static Thread producer() {
        return start("producer", () -> ref = "x");
    }

    // ---- field counters ----

    /** {@code turns++} on an instance field, nobody reading it. */
    public static String fieldCounter() throws InterruptedException {
        Corpus c = new Corpus();
        Thread p = producer();
        Object e;
        while ((e = ref) == null) {
            c.turns++;
        }
        p.join();
        return String.valueOf(e);
    }

    /** As {@link #fieldCounter}, on a static field. */
    public static String staticCounter() throws InterruptedException {
        Thread p = producer();
        Object e;
        while ((e = ref) == null) {
            staticTurns++;
        }
        p.join();
        return String.valueOf(e);
    }

    /** A statistics counter: an {@code AtomicInteger}'s {@code incrementAndGet()}, its result dropped. */
    public static String atomicStats() throws InterruptedException {
        AtomicInteger stats = new AtomicInteger();
        Thread p = producer();
        Object e;
        while ((e = ref) == null) {
            stats.incrementAndGet();
        }
        p.join();
        return String.valueOf(e);
    }

    /** {@code AtomicLong.addAndGet(2)}, dropped. */
    public static String atomicAdd() throws InterruptedException {
        AtomicLong stats = new AtomicLong();
        Thread p = producer();
        Object e;
        while ((e = ref) == null) {
            stats.addAndGet(2);
        }
        p.join();
        return String.valueOf(e);
    }

    /** An array element as the counter: {@code hits[1]++}. */
    public static String arrayCounter() throws InterruptedException {
        int[] hits = new int[2];
        Thread p = producer();
        Object e;
        while ((e = ref) == null) {
            hits[1]++;
        }
        p.join();
        return String.valueOf(e);
    }

    /** An {@code AtomicIntegerArray} element, {@code incrementAndGet(1)}, dropped. */
    public static String atomicArrayCounter() throws InterruptedException {
        AtomicIntegerArray hits = new AtomicIntegerArray(2);
        Thread p = producer();
        Object e;
        while ((e = ref) == null) {
            hits.incrementAndGet(1);
        }
        p.join();
        return String.valueOf(e);
    }

    /** A {@code LongAdder}, as statistics use it. Left outside the sandbox it is code determino doesn't see inside. */
    public static String longAdderStats() throws InterruptedException {
        LongAdder stats = new LongAdder();
        Thread p = producer();
        Object e;
        while ((e = ref) == null) {
            stats.increment();
        }
        p.join();
        return String.valueOf(e);
    }

    /** The count read once the wait is over: a JVM may have gone round any number of times, or none. */
    public static String counterReadAfter() throws InterruptedException {
        Corpus c = new Corpus();
        Thread p = producer();
        Object e;
        while ((e = ref) == null) {
            c.turns++;
        }
        p.join();
        return e + (c.turns == 0 ? " none" : " spun");
    }

    /** Another thread reads the count once, then lets the wait end: it may see 0 or more. */
    public static String counterSeenByOther() throws InterruptedException {
        Corpus c = new Corpus();
        Thread p = start("reader", () -> {
            seen = c.volatileTurns;
            ref = "x";
        });
        Object e;
        while ((e = ref) == null) {
            c.volatileTurns++;
        }
        p.join();
        return e + (seen == 0 ? " 0" : " >0");
    }

    /** Another thread waits for the count to reach 3, then ends the wait: the count is how the wait ends. */
    public static String counterBoundsOther() throws InterruptedException {
        Corpus c = new Corpus();
        Thread p = start("watcher", () -> {
            while (c.volatileTurns < 3) {
                // waits for the count
            }
            ref = "x";
        });
        Object e;
        while ((e = ref) == null) {
            c.volatileTurns++;
        }
        p.join();
        return String.valueOf(e);
    }

    /** The count bounds the loop: it gives up after 50 turns. Either may happen on a JVM. */
    public static String counterBoundsLoop() throws InterruptedException {
        Corpus c = new Corpus();
        Thread p = producer();
        while (ref == null && c.turns < 50) {
            c.turns++;
        }
        Object e = ref;
        p.join();
        return e == null ? "gave up" : "x";
    }

    /** A count kept in a method the loop calls (a library's idle strategy), with no loop of its own. */
    public static String counterInCallee() throws InterruptedException {
        Thread p = producer();
        Object e = Idler.await(() -> ref, new Idler());
        p.join();
        return String.valueOf(e);
    }

    // ---- nested loops ----

    /** An outer wait whose turn runs an inner loop of local work, the same each time. */
    public static String nestedLocalInner() throws InterruptedException {
        Corpus c = new Corpus();
        Thread p = producer();
        Object e;
        while ((e = ref) == null) {
            int s = 0;
            for (int i = 0; i < 4; i++) {
                s += i;
            }
            c.sink = s;
        }
        p.join();
        return String.valueOf(e);
    }

    /** As {@link #nestedLocalInner}; the harness says the inner loop ({@code [2]}) is work, by a rule. */
    public static String nestedInnerRuled() throws InterruptedException {
        Corpus c = new Corpus();
        Thread p = producer();
        Object e;
        while ((e = ref) == null) {
            int s = 0;
            for (int i = 0; i < 4; i++) {
                s += i;
            }
            c.sink = s;
        }
        p.join();
        return String.valueOf(e);
    }

    /** An outer wait whose inner loop calls code determino doesn't see inside, in a method of its own. */
    public static String nestedInnerUnseen() throws InterruptedException {
        Thread p = producer();
        Object e;
        while ((e = ref) == null) {
            hashes();
        }
        p.join();
        return String.valueOf(e);
    }

    private static int hashes() {
        int h = 0;
        for (int i = 0; i < 2; i++) {
            h += java.util.Arrays.hashCode(new int[] {i}); // Outside the sandbox: determino doesn't see inside it.
        }
        return h;
    }

    /** An outer loop that gets somewhere: its inner loop waits for the producer, then the outer moves on. */
    public static String nestedOuterProgress() throws InterruptedException {
        Corpus c = new Corpus();
        Thread p = start("producer", () -> {
            for (int i = 0; i < 3; i++) {
                while (ref != null) {
                    // waits for the last one to be taken
                }
                ref = "x";
            }
        });
        StringBuilder got = new StringBuilder();
        while (c.cursor < 3) {
            Object e;
            while ((e = ref) == null) {
                c.turns++;
            }
            ref = null;
            got.append(e);
            c.cursor++;
        }
        p.join();
        return got.toString();
    }

    // ---- spins behind calls ----

    interface Probe {
        boolean ready();
    }

    static final class RefProbe implements Probe {
        @Override
        public boolean ready() {
            return ref != null;
        }
    }

    static final class NeverProbe implements Probe {
        @Override
        public boolean ready() {
            return false;
        }
    }

    /** The condition behind an interface of the program's own, with two implementations. */
    public static String virtualCall() throws InterruptedException {
        Probe probe = ref == "never" ? new NeverProbe() : new RefProbe();
        Thread p = producer();
        while (!probe.ready()) {
            // waits
        }
        p.join();
        return String.valueOf(ref);
    }

    /** The condition as a lambda behind a JDK functional interface. */
    public static String lambdaCondition() throws InterruptedException {
        BooleanSupplier ready = () -> ref != null;
        Thread p = producer();
        while (!ready.getAsBoolean()) {
            // waits
        }
        p.join();
        return String.valueOf(ref);
    }

    /** The spin itself inside a lambda, on another thread; the main thread lets it go. */
    public static String spinInLambda() throws InterruptedException {
        Corpus c = new Corpus();
        Thread waiter = start("waiter", () -> {
            while (ref == null) {
                c.turns++;
            }
        });
        ref = "x";
        waiter.join();
        return "x";
    }

    /** The spin in an interface's default method, in a library's package. */
    public static String interfaceDefault() throws InterruptedException {
        Awaitable a = () -> ref != null;
        Thread p = producer();
        a.awaitReady();
        p.join();
        return String.valueOf(ref);
    }

    /** A library's spin with a statistics count: a one-slot mailbox. */
    public static String libraryRing() throws InterruptedException {
        Ring<String> ring = new Ring<>();
        Thread p = start("producer", () -> ring.offer("x"));
        String e = ring.take();
        p.join();
        return e;
    }

    // ---- slow but getting somewhere ----

    /**
     * A loop of the main thread's own that moves its cursor on every 1,000th turn, 3,000 turns in all; a watchdog
     * thread sleeps a second and says if it isn't done. On a JVM 3,000 turns take microseconds: "3".
     */
    public static String everyNth() throws InterruptedException {
        Corpus c = new Corpus();
        Thread watchdog = start("watchdog", () -> {
            try {
                Thread.sleep(1_000);
            } catch (InterruptedException ex) {
                return;
            }
            late = c.cursor < 3;
        });
        while (c.cursor < 3) {
            c.tick++;
            if (c.tick % 1_000 == 0) {
                c.cursor++;
            }
        }
        int done = c.cursor;
        watchdog.join();
        return done + (late ? " late" : "");
    }

    /** As {@link #everyNth}, in a library's class ({@code examples.spin.lib.Ticker}). */
    public static String libraryTicker() throws InterruptedException {
        Thread watchdog = start("watchdog", () -> {
            try {
                Thread.sleep(1_000);
            } catch (InterruptedException ex) {
                return;
            }
            late = ref == null;
        });
        int done = new Ticker().runTo(3, 1_000);
        ref = "done";
        watchdog.join();
        return done + (late ? " late" : "");
    }

    /** A back-off that doubles until it gives up, waiting for the producer: either may happen on a JVM. */
    public static String backoffGivesUp() throws InterruptedException {
        Corpus c = new Corpus();
        Thread p = producer();
        int backoff = 1;
        while (ref == null && backoff < 256) {
            for (int i = 0; i < backoff; i++) {
                c.sink = i;
            }
            backoff <<= 1;
        }
        Object e = ref;
        p.join();
        return e == null ? "gave up" : "x";
    }

    // ---- getting somewhere through another thread ----

    /** A handshake: the main thread says it wants an answer every turn (the same value), the other answers. */
    public static String handshake() throws InterruptedException {
        Corpus c = new Corpus();
        Thread p = start("answerer", () -> {
            while (c.volatileTurns == 0) {
                // waits for the request
            }
            ref = "acked";
        });
        while (ref == null) {
            c.volatileTurns = 1;
        }
        p.join();
        return String.valueOf(ref);
    }

    /** The main thread flips a flag each turn; the other waits to see it set, then ends the wait. */
    public static String toggleObserved() throws InterruptedException {
        Corpus c = new Corpus();
        Thread p = start("observer", () -> {
            while (c.volatileTurns == 0) {
                // waits to see the flag set
            }
            ref = "x";
        });
        while (ref == null) {
            c.volatileTurns = 1 - c.volatileTurns;
        }
        p.join();
        return String.valueOf(ref);
    }
}
