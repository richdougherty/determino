package nz.rd.determino;

import examples.litmus.Litmus;
import java.util.ArrayList;
import java.util.List;
import java.util.TreeSet;
import nz.rd.determino.run.Reduction;
import nz.rd.determino.run.SearchResult;

/**
 * Needed departures against plain search on every litmus program under every memory model, at each bound: where
 * {@code ReductionCampaign}'s toys have no model that chooses (a stale read, a store's place, a promise), this is
 * the evidence for those choices. {@link ReductionOnModelsTest} is the part of it that runs in the build.
 *
 * <p>A {@code main}, not a test: minutes. {@code java -cp target/classes:target/test-classes:... nz.rd.determino.ReductionOnModelsCheck [maxBound] [maxPlainRuns]}
 */
final class ReductionOnModelsCheck {
    private ReductionOnModelsCheck() {}

    public static void main(String[] args) throws Exception {
        int maxBound = args.length > 0 ? Integer.parseInt(args[0]) : 3;
        int cap = args.length > 1 ? Integer.parseInt(args[1]) : 60_000;
        List<String> tests = new ArrayList<>();
        for (java.lang.reflect.Method m : Litmus.class.getMethods()) {
            if (m.getReturnType() == String.class && m.getParameterCount() == 0 && !m.getName().startsWith("Spin") && !m.getName().equals("toString")) {
                tests.add(m.getName());
            }
        }
        java.util.Collections.sort(tests);
        String[] models = {"TSO", "JMM", "JMM, dependencies", "JMM, incoherent", "ARM", "JMM, load buffering", "ARM, load buffering"};
        int compared = 0, differ = 0, tooBig = 0;
        for (int model = 0; model < models.length; model++) {
            long plainRuns = 0, neededRuns = 0;
            for (String test : tests) {
                for (int bound = 1; bound <= maxBound; bound++) {
                    Scenario s = Scenario.of(Litmus.class, test);
                    s = switch (model) {
                        case 0 -> s.memoryModel(MemoryModel.X86_64);
                        case 1 -> s.memoryModel(MemoryModel.JMM).dependencyOrdering(false); // The letter, not 2026-12-typical's.
                        case 2 -> s.memoryModel(MemoryModel.JMM).dependencyOrdering();
                        case 3 -> s.memoryModel(MemoryModel.JMM).dependencyOrdering(false).incoherentPlainReads();
                        case 4 -> s.memoryModel(MemoryModel.ARM64);
                        case 5 -> s.memoryModel(MemoryModel.JMM).dependencyOrdering(false).loadBuffering();
                        default -> s.memoryModel(MemoryModel.ARM64).loadBuffering();
                    };
                    SearchResult plain = s.explore(bound, Reduction.NONE, cap);
                    if (!plain.complete()) {
                        tooBig++;
                        break;
                    }
                    SearchResult needed = s.explore(bound, Reduction.NEEDED_DEPARTURES, Integer.MAX_VALUE);
                    compared++;
                    plainRuns += plain.runs();
                    neededRuns += needed.runs();
                    TreeSet<String> missing = new TreeSet<>(plain.outcomes().keySet());
                    missing.removeAll(needed.outcomes().keySet());
                    TreeSet<String> more = new TreeSet<>(needed.outcomes().keySet());
                    more.removeAll(plain.outcomes().keySet());
                    if (!missing.isEmpty() || !more.isEmpty()) {
                        differ++;
                        System.out.println("  DIFFER " + test + " under " + models[model] + " bound " + bound + ": lost " + missing + " extra " + more);
                        for (String o : missing) {
                            System.out.println("    " + o + " by " + plain.schedules().get(o));
                        }
                    }
                }
            }
            System.out.printf("%s: plain %d runs, needed departures %d (%.1fx)%n", models[model], plainRuns, neededRuns, plainRuns / (double) Math.max(1, neededRuns));
        }
        System.out.println("in all: " + compared + " program-bounds compared (" + tooBig + " programs too big at some bound), " + differ + " differ");
        System.exit(0);
    }
}
