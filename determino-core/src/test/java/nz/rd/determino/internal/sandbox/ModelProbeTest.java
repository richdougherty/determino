package nz.rd.determino.internal.sandbox;

import examples.litmus.Litmus;
import nz.rd.determino.MemoryModel;
import nz.rd.determino.Scenario;
import nz.rd.determino.run.Reduction;
import nz.rd.determino.run.SearchResult;
import org.junit.jupiter.api.Test;

/**
 * A probe, not a check: {@code -Dprobe.tests=LB,MP -Dprobe.models=JMM,ARM64+lb -Dprobe.bound=3} prints each litmus
 * program's outcomes, run count and time under each model. Skipped unless {@code probe.tests} is set.
 */
class ModelProbeTest {
    @Test
    void probe() {
        String tests = System.getProperty("probe.tests");
        if (tests == null) {
            return;
        }
        String models = System.getProperty("probe.models", "SEQUENTIAL,X86_64,JMM+nodeps,JMM+deps,ARM64,X86_64+comp+lb,ARM64+comp+lb");
        String boundProp = System.getProperty("probe.bound");
        for (String test : tests.split(",")) {
            for (String spec : models.split(",")) {
                String[] parts = spec.split("\\+");
                Scenario s = Scenario.of(Litmus.class, test).memoryModel(MemoryModel.valueOf(parts[0]));
                for (int i = 1; i < parts.length; i++) {
                    s = switch (parts[i]) {
                        case "lb" -> s.loadBuffering();
                        case "inc" -> s.incoherentPlainReads();
                        case "tear" -> s.wordTearing();
                        case "comp" -> s.compilerReorderings();
                        case "deps" -> s.dependencyOrdering();
                        case "nodeps" -> s.dependencyOrdering(false);
                        default -> throw new IllegalArgumentException(parts[i]);
                    };
                }
                int bound = boundProp != null ? Integer.parseInt(boundProp)
                        : test.startsWith("IRIW") || parts[0].contains("ARM") || spec.contains("+lb") ? 2 : 3;
                long t0 = System.nanoTime();
                SearchResult r = s.explore(bound, Reduction.NEEDED_DEPARTURES, 200_000);
                long ms = (System.nanoTime() - t0) / 1_000_000;
                System.out.println("PROBE " + test + " " + spec + " b" + bound + " runs=" + r.runs() + " pruned=" + r.pruned() + " complete=" + r.complete()
                        + " ms=" + ms + " outcomes=" + new java.util.TreeSet<>(r.outcomes().keySet()));
            }
        }
    }
}
