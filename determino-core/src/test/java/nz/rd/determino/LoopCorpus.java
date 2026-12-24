package nz.rd.determino;

import examples.spin.corpus.Corpus;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.function.UnaryOperator;
import nz.rd.determino.run.Oracle;
import nz.rd.determino.run.Outcome;
import nz.rd.determino.run.Reduction;
import nz.rd.determino.run.SearchResult;

/**
 * The loop corpus ({@code examples.spin.corpus.Corpus}) and the settings it is compared under: what a JVM can print for
 * each shape, and how each setting of spin detection does. {@code LoopCorpusTest} checks the settings that must never
 * print what a JVM can't; {@code LoopCorpusSurvey} prints a table of how each setting does on each shape.
 */
final class LoopCorpus {
    private LoopCorpus() {}

    /** A shape: the corpus method, what a JVM can print, and anything the shape adds to the scenario (a rule). */
    record Shape(String name, String method, Set<String> expected, String why, UnaryOperator<Scenario> extra) {
        Scenario scenario() {
            return extra.apply(Scenario.of(Corpus.class, method).stepLimit(STEP_LIMIT));
        }
    }

    /** A setting of spin detection, as options on the scenario. */
    record Setting(String name, UnaryOperator<Scenario> apply) {}

    static final long STEP_LIMIT = 30_000;
    static final int BOUND = 2;
    static final int MAX_RUNS = 200;

    static final String CORPUS = "examples.spin.corpus.Corpus";

    static final List<Setting> SETTINGS = List.of(
            new Setting("heuristic off, strict", s -> s.spinHeuristic(false).strictStalls()),
            new Setting("heuristic off, recovery", s -> s.spinHeuristic(false)),
            new Setting("strict", Scenario::strictStalls),
            new Setting("default (recovery)", s -> s),
            new Setting("aggressive, strict", s -> s.aggressiveSpins("examples.spin.corpus.*").aggressiveSpins("examples.spin.lib.*").strictStalls()),
            new Setting("aggressive (recovery)", s -> s.aggressiveSpins("examples.spin.corpus.*").aggressiveSpins("examples.spin.lib.*")));

    private static Shape shape(String method, String why, String... expected) {
        return new Shape(method, method, Set.of(expected), why, s -> s);
    }

    static final List<Shape> SHAPES = List.of(
            shape("fieldCounter", "waits; the count is never read", "x"),
            shape("staticCounter", "waits; the count is never read", "x"),
            shape("atomicStats", "waits; the count is never read", "x"),
            shape("atomicAdd", "waits; the count is never read", "x"),
            shape("arrayCounter", "waits; the count is never read", "x"),
            shape("atomicArrayCounter", "waits; the count is never read", "x"),
            shape("longAdderStats", "waits; LongAdder is outside the sandbox", "x"),
            new Shape("longAdderStats, jdkConcurrency", "longAdderStats", Set.of("x"), "LongAdder inside: its fields are locations",
                    s -> s.treat(Treatment.UNDER_TEST, JdkGroups.CONCURRENCY)),
            shape("counterReadAfter", "the producer may run before the first look, or after any number", "x none", "x spun"),
            shape("counterSeenByOther", "the reader may read before or after the first increment", "x 0", "x >0"),
            shape("counterBoundsOther", "the watcher ends the wait once the count reaches 3", "x"),
            shape("counterBoundsLoop", "gives up after 50 turns, or sees x first", "x", "gave up"),
            shape("counterInCallee", "the count is in a method with no loop of its own", "x"),
            shape("nestedLocalInner", "the inner loop's local work is the same each turn", "x"),
            new Shape("nestedInnerRuled", "nestedInnerRuled", Set.of("x"), "workingLoop on the inner loop ([2]): the outer turn is work",
                    s -> s.workingLoop(CORPUS + "#nestedInnerRuled[2]")),
            shape("nestedInnerUnseen", "the inner loop (in a callee) calls code outside the sandbox", "x"),
            shape("nestedOuterProgress", "the outer loop moves on each time the inner wait ends", "xxx"),
            shape("virtualCall", "the condition behind the program's own interface", "x"),
            shape("lambdaCondition", "the condition behind a BooleanSupplier", "x"),
            shape("spinInLambda", "the spin is a lambda's body, on another thread, with a count", "x"),
            shape("interfaceDefault", "the spin is a library interface's default method", "x"),
            shape("libraryRing", "a library's spin, with a statistics count", "x"),
            shape("everyNth", "3,000 turns take microseconds; the watchdog waits a second", "3"),
            shape("libraryTicker", "as everyNth, in a library's class", "3"),
            shape("backoffGivesUp", "a doubling back-off gives up at 256, or sees x first", "x", "gave up"),
            shape("handshake", "the same value written each turn; the answer ends it", "acked"),
            shape("toggleObserved", "the flag flips each turn; the observer ends the wait once it sees it set", "x"));

    /** What one setting made of one shape. */
    record Result(String usual, long usualSteps, long usualNanos, Set<String> found, int runs, int recovered, int recoveryRuns,
                  boolean complete, long millis) {
        /** Labels with any assumption taken off: what the program printed, or how it ended. */
        Set<String> printed() {
            Set<String> out = new TreeSet<>();
            for (String label : found) {
                int at = label.indexOf(" [assumed spin:");
                out.add(at < 0 ? label : label.substring(0, at));
            }
            return out;
        }
    }

    static Result measure(Shape shape, Setting setting) {
        Scenario s = setting.apply().apply(shape.scenario());
        long start = System.nanoTime();
        Outcome usual = s.run(Oracle.usual());
        SearchResult r = s.explore(BOUND, Reduction.NEEDED_DEPARTURES, MAX_RUNS);
        long millis = (System.nanoTime() - start) / 1_000_000;
        return new Result(usual.label(), usual.steps(), usual.virtualNanos(), new TreeSet<>(r.outcomes().keySet()), r.runs(), r.recovered(),
                r.recoveryRuns(), r.complete(), millis);
    }

    /** Every shape under every setting, in order. */
    static Map<Shape, List<Result>> all() {
        Map<Shape, List<Result>> out = new LinkedHashMap<>();
        for (Shape shape : SHAPES) {
            List<Result> row = new ArrayList<>();
            for (Setting setting : SETTINGS) {
                row.add(measure(shape, setting));
            }
            out.put(shape, row);
        }
        return out;
    }
}
