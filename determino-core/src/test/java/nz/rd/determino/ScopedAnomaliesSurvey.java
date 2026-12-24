package nz.rd.determino;

import examples.scoped.app.Publication;
import java.util.List;
import nz.rd.determino.run.Reduction;
import nz.rd.determino.run.SearchResult;

/**
 * What an anomaly option costs for the whole program, for the code under test only, and with the library's fields
 * sequentially consistent as well: runs, whether the bug was found, and time, for {@link Publication} under each
 * model at bounds 2 and 3. Run by hand ({@code main}).
 */
public final class ScopedAnomaliesSurvey {
    private ScopedAnomaliesSurvey() {}

    private static final String APP = "examples.scoped.app.**", LIB = "examples.scoped.lib.**";

    private record Row(String name, Scenario scenario) {}

    public static void main(String[] args) {
        // Once, unmeasured: class loading and the rewriter.
        base(MemoryModel.JMM).explore(1, Reduction.NEEDED_DEPARTURES, 100_000);
        System.out.println("| model | bound | settings | runs | bug found | ms |");
        System.out.println("|---|---|---|---|---|---|");
        for (MemoryModel model : List.of(MemoryModel.JMM, MemoryModel.ARM64, MemoryModel.X86_64)) {
            for (int bound : new int[] {2, 3}) {
                for (Row row : rows(model)) {
                    long best = Long.MAX_VALUE;
                    SearchResult r = null;
                    for (int i = 0; i < (bound == 2 ? 3 : 1); i++) {
                        long t = System.nanoTime();
                        r = row.scenario.explore(bound, Reduction.NEEDED_DEPARTURES, 300_000);
                        best = Math.min(best, System.nanoTime() - t);
                    }
                    System.out.println("| " + model + " | " + bound + " | " + row.name + " | " + r.runs() + (r.complete() ? "" : "+") + " | "
                            + (r.outcomes().containsKey("unpublished") ? "yes" : "no") + " | " + best / 1_000_000 + " |");
                }
            }
        }
    }

    private static Scenario base(MemoryModel model) {
        return Scenario.of(Publication.class, "run").edition(Edition.E2026_12_MINIMAL).memoryModel(model);
    }

    private static List<Row> rows(MemoryModel model) {
        Scenario s = base(model);
        return List.of(new Row("none (the bare model)", s),
                new Row("`compilerReorderings().loadBuffering()`", s.compilerReorderings().loadBuffering()),
                new Row("the same, with `memoryModel(lib, SEQUENTIAL)`", s.compilerReorderings().loadBuffering().memoryModel(LIB, MemoryModel.SEQUENTIAL)),
                new Row("`compilerReorderings(app).loadBuffering(app)`", s.compilerReorderings(APP).loadBuffering(APP)),
                new Row("the same, with `memoryModel(lib, SEQUENTIAL)`", s.compilerReorderings(APP).loadBuffering(APP).memoryModel(LIB, MemoryModel.SEQUENTIAL)));
    }
}
