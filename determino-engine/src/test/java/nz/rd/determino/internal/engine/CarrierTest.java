package nz.rd.determino.internal.engine;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import nz.rd.determino.run.Oracle;
import nz.rd.determino.run.Outcome;
import nz.rd.determino.run.Reduction;
import nz.rd.determino.run.SearchResult;
import org.junit.jupiter.api.Test;

/**
 * Idle carriers: a search's runs take the same ones, as starting a platform thread costs more than a short run's
 * steps do, and they end soon after the last run. Before, each waited ten seconds whatever came, and a non-daemon
 * one kept the JVM alive that long.
 */
class CarrierTest {
    private static List<Thread> idle() {
        return Thread.getAllStackTraces().keySet().stream()
                .filter(t -> t.isAlive() && t.getName().equals(Carrier.IDLE_NAME))
                .toList();
    }

    @Test
    void aSearchTakesTheSameCarriersAndTheyEndSoonAfterTheLastRun() throws Exception {
        // Let any carrier an earlier test left go, so that the count below is this search's.
        long t0 = System.nanoTime();
        while (!idle().isEmpty() && System.nanoTime() - t0 < 5_000_000_000L) {
            Thread.sleep(20);
        }
        assertTrue(idle().isEmpty(), idle().toString());

        int made = Carrier.MADE.get();
        SearchResult r = Explorer.of(Programs.racyCounter(2)).bound(2).reduction(Reduction.NONE).run();
        int during = Carrier.MADE.get() - made;
        // Each run has three threads (main and two); they are the same three carriers run after run. A few more where runs
        // came more than an idle carrier's wait apart (a cold JVM on a busy machine: 6 for 43 runs), never one a thread.
        assertTrue(r.runs() >= 10, r.runs() + " runs");
        assertTrue(during <= r.runs() / 3, during + " carriers made for " + r.runs() + " runs");
        assertTrue(during >= 1, "the search ran on no carrier");

        long t1 = System.nanoTime();
        while (!idle().isEmpty() && System.nanoTime() - t1 < 5_000_000_000L) {
            Thread.sleep(20);
        }
        long gone = System.nanoTime() - t1;
        assertTrue(idle().isEmpty(), idle().toString());
        // Well under the ten seconds before; within two of the carriers' wait after the last run's start.
        assertTrue(gone < 1_000_000_000L, "carriers ended " + gone / 1_000_000 + " ms after the last run");
    }

    /** A run whose threads end one after another before the last. */
    private static Body threeInTurn() {
        return main -> {
            for (String name : List.of("a", "b", "c")) {
                nz.rd.determino.internal.engine.toy.Toy.join(main, main.spawn(name, t -> {}));
            }
        };
    }

    /** To wake a thread of the host is most of what a short run costs: a run's end once woke every carrier it had used. */
    @Test
    void theEndOfARunWakesNoCarrierThatHasLeftIt() {
        Config usual = new Config(Oracle.usual());
        Engine.run(threeInTurn(), usual);
        long before = nz.rd.determino.internal.engine.EngineStats.IDLE_WAKES.sum();
        long t0 = System.nanoTime();
        for (int i = 0; i < 300; i++) {
            Engine.run(threeInTurn(), usual);
        }
        long woken = nz.rd.determino.internal.engine.EngineStats.IDLE_WAKES.sum() - before;
        // Those whose wait was over, a few carriers' each time it passes, and those that were leaving as the run ended:
        // 7 to 35 in all, and 122 once on a busy machine. Before, about two a run (517 to 684).
        long waits = (System.nanoTime() - t0) / Carrier.IDLE_NANOS + 1;
        assertTrue(woken <= 300 + 10 * waits, woken + " in 300 runs, " + waits + " waits long");
    }

    /**
     * A carrier is given back as it was made: the context class loader, priority and uncaught-exception handler a
     * thread set on it don't reach the next thread it carries, and an idle carrier doesn't keep a run's loader alive.
     */
    @Test
    void aCarrierGivesTheNextThreadNothingTheLastOneSet() throws Exception {
        Object[] first = new Object[4];
        run(() -> {
            Thread t = Thread.currentThread();
            first[0] = t;
            first[1] = t.getContextClassLoader();
            first[2] = t.getPriority();
            first[3] = t.getUncaughtExceptionHandler();
            t.setContextClassLoader(new ClassLoader(null) {});
            t.setPriority(Thread.MIN_PRIORITY);
            t.setUncaughtExceptionHandler((th, e) -> {});
        });
        Object[] next = new Object[4];
        run(() -> {
            Thread t = Thread.currentThread();
            next[0] = t;
            next[1] = t.getContextClassLoader();
            next[2] = t.getPriority();
            next[3] = t.getUncaughtExceptionHandler();
        });
        org.junit.jupiter.api.Assertions.assertSame(first[0], next[0], "the same carrier");
        org.junit.jupiter.api.Assertions.assertSame(first[1], next[1], "context class loader");
        org.junit.jupiter.api.Assertions.assertEquals(first[2], next[2], "priority");
        org.junit.jupiter.api.Assertions.assertSame(first[3], next[3], "uncaught-exception handler");
    }

    /** Calls {@code r}: loaded anew by a loader of its own, it stands for a program's code that starts a thread. */
    public static final class Caller implements java.util.function.Consumer<Runnable> {
        @Override
        public void accept(Runnable r) {
            r.run();
        }
    }

    private static java.lang.ref.WeakReference<ClassLoader> takenByAProgram(Carrier[] taken) throws Exception {
        String name = Caller.class.getName();
        byte[] bytes;
        try (var in = Caller.class.getResourceAsStream("CarrierTest$Caller.class")) {
            bytes = in.readAllBytes();
        }
        ClassLoader program = new ClassLoader(CarrierTest.class.getClassLoader()) {
            @Override
            protected Class<?> loadClass(String n, boolean resolve) throws ClassNotFoundException {
                return n.equals(name) ? defineClass(n, bytes, 0, bytes.length) : super.loadClass(n, resolve);
            }
        };
        @SuppressWarnings("unchecked")
        var caller = (java.util.function.Consumer<Runnable>)
                program.loadClass(name).getDeclaredConstructor().newInstance();
        Lane lane = Lane.enter();
        caller.accept(() -> taken[0] = Carrier.made(true, lane, 0));
        lane.leave();
        return new java.lang.ref.WeakReference<>(program);
    }

    /** A thread keeps the access context it was made in, with the classes on the stack then: 1.5 MB of a finished run each. */
    @Test
    void aCarrierDoesNotKeepTheProgramWhoseThreadMadeIt() throws Exception {
        Carrier[] taken = new Carrier[1];
        java.lang.ref.WeakReference<ClassLoader> program = takenByAProgram(taken);
        for (int i = 0; i < 50 && program.get() != null; i++) {
            System.gc();
            Thread.sleep(10);
        }
        org.junit.jupiter.api.Assertions.assertNull(program.get());
        java.lang.ref.Reference.reachabilityFence(taken);
    }

    /**
     * Was: a carrier counted itself out of the run while its frames still held the run, so if it was stopped there and
     * the last one left, the run was said to be over and was still held (once in 150 runs, on a busy Windows machine).
     */
    @Test
    void aCarrierHoldsNothingOfTheRunAsItLeaves() throws Exception {
        java.util.concurrent.CountDownLatch leaving = new java.util.concurrent.CountDownLatch(1);
        java.util.concurrent.CountDownLatch looked = new java.util.concurrent.CountDownLatch(1);
        Lane lane = Lane.enter();
        try {
            java.lang.ref.WeakReference<Object> run = leavesSlowly(lane, leaving, looked);
            leaving.await(); // It stands in its last step, as if the machine had taken its processor away.
            for (int i = 0; i < 50 && run.get() != null; i++) {
                System.gc();
                Thread.sleep(10);
            }
            org.junit.jupiter.api.Assertions.assertNull(run.get());
        } finally {
            looked.countDown();
            lane.leave();
        }
    }

    private static java.lang.ref.WeakReference<Object> leavesSlowly(
            Lane lane, java.util.concurrent.CountDownLatch leaving, java.util.concurrent.CountDownLatch looked) {
        Object run = new Object();
        Runnable leave = () -> {
            leaving.countDown();
            try {
                looked.await();
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        };
        Carrier.take(false, lane, 0).go("carrier test", run::hashCode, () -> {
            run.hashCode();
            return leave;
        });
        return new java.lang.ref.WeakReference<>(run);
    }

    /** And what an engine gives a carrier to leave with doesn't lead back to the engine. */
    @Test
    void whatACarrierLeavesWithDoesNotHoldTheEngine() {
        Engine[] engine = new Engine[1];
        Engine.run(t -> engine[0] = ((ProgramThread) t).engine, new Config(Oracle.usual()));
        Runnable leave = engine[0].carrierLeaves();
        java.lang.ref.WeakReference<Engine> held = new java.lang.ref.WeakReference<>(engine[0]);
        engine[0] = null;
        for (int i = 0; i < 50 && held.get() != null; i++) {
            System.gc();
        }
        org.junit.jupiter.api.Assertions.assertNull(held.get());
        java.lang.ref.Reference.reachabilityFence(leave);
    }

    private static void run(Runnable work) throws InterruptedException {
        java.util.concurrent.CountDownLatch ended = new java.util.concurrent.CountDownLatch(1);
        Lane lane = Lane.enter();
        try {
            Carrier.take(false, lane, 0).go("carrier test", work, () -> ended::countDown);
            ended.await();
        } finally {
            lane.leave();
        }
    }

    /**
     * The host ends a run that lost control and then interrupts the thread that was stuck. If that had come loose by the
     * end alone and its carrier was idle again, the interrupt was the next run's: a real sleep there threw at once.
     */
    @Test
    void anInterruptForAThreadThatHasLeftItsCarrierDoesNotReachTheNextOne() {
        ProgramThread[] ran = new ProgramThread[1];
        boolean[] whileCarried = new boolean[1];
        Outcome o = Engine.run(
                t -> {
                    ran[0] = (ProgramThread) t;
                    Carrier on = (Carrier) Thread.currentThread();
                    on.interruptIfCarrying(ran[0]);
                    whileCarried[0] = Thread.interrupted();
                },
                new Config(Oracle.usual()));
        assertEquals(Outcome.Kind.FINISHED, o.kind(), o.toString());
        assertTrue(whileCarried[0]);
        Carrier carrier = (Carrier) ran[0].carrier;
        carrier.interruptIfCarrying(ran[0]);
        assertFalse(carrier.isInterrupted());
    }
}
