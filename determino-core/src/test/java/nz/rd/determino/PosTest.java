package nz.rd.determino;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import examples.classic.Window;
import examples.dcl.LazyInit;
import examples.dcl.Memoize;
import examples.park.Latch;
import examples.park.ParkingMutex;
import examples.queues.MpscLinkedQueue;
import java.util.ArrayList;
import java.util.List;
import java.util.function.LongFunction;
import java.util.function.Predicate;
import java.util.function.Supplier;
import nz.rd.determino.run.Oracle;
import nz.rd.determino.run.Outcome;
import org.junit.jupiter.api.Test;

/**
 * {@link Oracle#pos} on programs, and it and {@link Oracle#surw} against {@link Oracle#random} and {@link Oracle#pct} on known bugs: how many of
 * {@code N} seeds find each. The table: {@code -Ddetermino.posTable=true}, or {@link #main}.
 */
class PosTest {
    record Bug(String name, Supplier<Scenario> scenario, long steps, Predicate<Outcome> found) {}

    private static Predicate<Outcome> label(Predicate<String> p) {
        return o -> p.test(o.label());
    }

    private static Predicate<Outcome> kind(Outcome.Kind k) {
        return o -> o.kind() == k;
    }

    static final List<Bug> BUGS = List.of(
            new Bug("Window", () -> Scenario.of(Window.class, "scenario", "x"), 10, label(l -> l.equals("seen=1"))),
            new Bug("RacyCounter", () -> Scenario.main(examples.RacyCounter.class), 1_000,
                    label(l -> Integer.parseInt(l) < 200)),
            new Bug("StoreBuffering TSO", () -> Scenario.main(examples.StoreBuffering.class).memoryModel(MemoryModel.X86_64), 50,
                    label(l -> l.equals("0 0"))),
            new Bug("LazyInit BROKEN", () -> Scenario.of(LazyInit.class, "race", "BROKEN").memoryModel(MemoryModel.JMM), 50, label(l -> !l.equals("42 42"))),
            new Bug("Memoize RACY", () -> Scenario.of(Memoize.class, "race", "RACY").memoryModel(MemoryModel.JMM), 50, label(l -> !l.equals("1 1 calls=1"))),
            new Bug("Latch LOST_WAKEUP", () -> Scenario.of(Latch.class, "scenario", "LOST_WAKEUP").memoryModel(MemoryModel.JMM), 50,
                    kind(Outcome.Kind.DEADLOCK)),
            new Bug("ParkingMutex UNPARK_BEFORE_RELEASE", () -> Scenario.of(ParkingMutex.class, "scenario", "UNPARK_BEFORE_RELEASE").memoryModel(MemoryModel.JMM), 200,
                    kind(Outcome.Kind.DEADLOCK)),
            new Bug("MpscLinkedQueue NON_ATOMIC_TAIL", () -> Scenario.of(MpscLinkedQueue.class, "scenario", "NON_ATOMIC_TAIL").memoryModel(MemoryModel.JMM), 200,
                    label(l -> !l.equals("ok"))));

    private static int found(Bug bug, int seeds, LongFunction<Oracle> oracle) {
        Scenario s = bug.scenario().get();
        int n = 0;
        for (long seed = 0; seed < seeds; seed++) {
            if (bug.found().test(s.run(oracle.apply(seed)))) {
                n++;
            }
        }
        return n;
    }

    static String table(int seeds) {
        List<String> names = List.of("random 0.3", "pct d2", "pct d3", "pctClassic d2", "pos", "surw");
        StringBuilder sb = new StringBuilder("| bug (of " + seeds + " seeds) | " + String.join(" | ", names) + " |\n|---|");
        sb.append("---:|".repeat(names.size())).append('\n');
        for (Bug b : BUGS) {
            Oracle.Profile profile = Oracle.Profile.of(b.scenario().get()::run);
            List<LongFunction<Oracle>> oracles = new ArrayList<>(List.of(
                    s -> Oracle.random(s, 0.3),
                    s -> Oracle.pct(s, 2, b.steps()),
                    s -> Oracle.pct(s, 3, b.steps()),
                    s -> Oracle.pctClassic(s, 2, b.steps()),
                    Oracle::pos,
                    s -> Oracle.surw(s, profile)));
            sb.append("| ").append(b.name()).append(" (k=").append(b.steps()).append(")");
            for (LongFunction<Oracle> o : oracles) {
                sb.append(" | ").append(found(b, seeds, o));
            }
            sb.append(" |\n");
        }
        return sb.toString();
    }

    /** Prints the table, over 200 seeds or the number given: run it from an IDE, or with exec:java on the test class path. */
    public static void main(String[] args) {
        System.out.print(table(args.length > 0 ? Integer.parseInt(args[0]) : 200));
    }

    @Test
    void surwFindsAndReplays() {
        for (Bug b : List.of(BUGS.get(1), BUGS.get(2))) {
            Scenario s = b.scenario().get();
            Oracle.Profile profile = Oracle.Profile.of(s::run);
            boolean found = false;
            for (long seed = 0; seed < 60; seed++) {
                Outcome o = s.run(Oracle.surw(seed, profile));
                found |= b.found().test(o);
                assertEquals(o.label(), s.replay(o.schedule()).label(), o.schedule().text());
                assertEquals(o.schedule(), s.run(Oracle.surw(seed, profile)).schedule(), "seed " + seed + " is one schedule");
            }
            assertTrue(found, b.name());
        }
    }

    @Test
    void findsAndReplays() {
        for (Bug b : List.of(BUGS.get(1), BUGS.get(2))) {
            Scenario s = b.scenario().get();
            boolean found = false;
            for (long seed = 0; seed < 60; seed++) {
                Outcome o = s.run(Oracle.pos(seed));
                found |= b.found().test(o);
                assertEquals(o.label(), s.replay(o.schedule()).label(), o.schedule().text());
                assertEquals(o.schedule(), s.run(Oracle.pos(seed)).schedule(), "seed " + seed + " is one schedule");
            }
            assertTrue(found, b.name());
        }
    }
}
