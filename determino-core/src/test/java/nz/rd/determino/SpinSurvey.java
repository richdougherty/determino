package nz.rd.determino;

import examples.spin.StoreSpins;
import examples.spin.WaitShapes;
import java.util.TreeMap;
import java.util.function.Function;
import nz.rd.determino.run.Oracle;
import nz.rd.determino.run.Outcome;
import nz.rd.determino.run.Reduction;
import nz.rd.determino.run.SearchResult;
import org.junit.jupiter.api.Test;

/**
 * Not a test (no assertions; run it by name): how determino handles each way of waiting without a spin hint, as a
 * table. Each shape is a program whose main thread waits for a thread it has just
 * started, and ends "x" on a JVM. Per shape: one run in the usual order (fair, under SC and TSO), and a search within
 * bound 2 (no fairness, as a search is).
 */
class SpinSurvey {
    private static final String[] SHAPES = {"counted", "countedThenPark", "growingBackoff", "spinCount", "yield", "parkNanos",
            "sleep0", "sleep1", "deadline", "supplier", "ownInterface", "exception", "idleStrategy", "carriedConstant", "writes",
            "nestedCall", "recursion"};
    private static final String[] JDK = {"future", "futureGet", "clqPoll", "tryAcquire"};

    private static String run(Outcome o) {
        String label = o.kind() == Outcome.Kind.FINISHED ? o.label() : o.kind().toString();
        return label + " (" + o.steps() + " steps, " + o.virtualNanos() / 1000 + " us)";
    }

    private static String search(Scenario s) {
        long start = System.nanoTime();
        SearchResult r = s.explore(2, Reduction.NEEDED_DEPARTURES, 300);
        TreeMap<String, Integer> kinds = new TreeMap<>();
        r.schedules().forEach((label, schedule) -> kinds.merge(label, 1, Integer::sum));
        return kinds.keySet() + " " + r.runs() + " runs" + (r.complete() ? "" : " (capped)") + ", "
                + (System.nanoTime() - start) / 1_000_000 + " ms";
    }

    private static void row(String name, Function<MemoryModel, Scenario> s) {
        System.out.println("| " + name + " | " + run(s.apply(MemoryModel.SEQUENTIAL).run(Oracle.usual())) + " | "
                + run(s.apply(MemoryModel.X86_64).run(Oracle.usual())) + " | " + search(s.apply(MemoryModel.SEQUENTIAL)) + " | "
                + search(s.apply(MemoryModel.X86_64)) + " |");
    }

    /**
     * What a counted spin costs (run by name: {@code -Dtest=SpinSurvey#countedCost}): steps and virtual time in the
     * usual order, and how many runs a search takes to finish at bounds 1 and 2.
     */
    @Test
    void countedCost() {
        System.out.println("| shape | model | usual run | bound 1 | bound 2 |");
        for (String how : new String[] {"counted", "countedThenPark"}) {
            for (MemoryModel m : new MemoryModel[] {MemoryModel.SEQUENTIAL, MemoryModel.X86_64}) {
                Scenario s = Scenario.of(WaitShapes.class, "run", how).stepLimit(100_000).memoryModel(m);
                StringBuilder row = new StringBuilder("| " + how + " | " + m + " | " + run(s.run(Oracle.usual())) + " |");
                for (int bound = 1; bound <= 2; bound++) {
                    long start = System.nanoTime();
                    SearchResult r = s.explore(bound, Reduction.NEEDED_DEPARTURES, 20_000);
                    row.append(' ').append(r.outcomes().keySet()).append(' ').append(r.runs()).append(" runs").append(r.complete() ? "" : " (capped)")
                            .append(", ").append((System.nanoTime() - start) / 1_000_000).append(" ms |");
                }
                System.out.println(row);
            }
        }
    }

    @Test
    void table() {
        System.out.println("| shape | SC usual | TSO usual | SC search | TSO search |");
        for (String how : Boolean.getBoolean("survey.waitsOnly") ? new String[0] : new String[] {"doWhile", "helper", "varHandle", "caffeine"}) {
            row("store " + how, m -> Scenario.of(StoreSpins.class, "run", how).stepLimit(100_000).memoryModel(m));
        }
        for (String how : new String[] {"volatileFlag", "plainFlag", "constant", "intArray", "lazySet", "setRelease", "unsafeOrdered"}) {
            row("write " + how, m -> Scenario.of(examples.spin.WriteSpins.class, "run", how).stepLimit(100_000).memoryModel(m));
        }
        for (String how : SHAPES) {
            row(how, m -> Scenario.of(WaitShapes.class, "run", how).stepLimit(100_000).memoryModel(m));
        }
        for (String how : JDK) {
            row(how + " (java.util.concurrent UNDER_TEST)", m -> Scenario.of(WaitShapes.class, "run", how).treat(Treatment.UNDER_TEST, JdkGroups.CONCURRENCY).stepLimit(100_000).memoryModel(m));
        }
    }
}
