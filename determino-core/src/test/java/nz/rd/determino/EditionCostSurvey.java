package nz.rd.determino;

import examples.litmus.Litmus;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.function.Supplier;
import java.util.function.UnaryOperator;
import nz.rd.determino.run.Oracle;
import nz.rd.determino.run.Outcome;
import nz.rd.determino.run.Reduction;
import nz.rd.determino.run.SearchResult;
import org.junit.jupiter.api.Test;

/**
 * What each {@link Edition} constant costs: a fixed set of scenarios (litmus tests, the loop corpus, a few examples)
 * under each constant and a few memory models, each searched within a bound. No assertions; not in the default suite
 * (not named {@code *Test}): run by name, {@code -Dtest=EditionCostSurvey}. Narrow it with
 * {@code -Dcost.scenarios=litmus.MP,corpus.staticCounter}, {@code -Dcost.models=SEQUENTIAL,X86_64+2026-12-typical},
 * {@code -Dcost.profiles=2026-12-minimal,2026-12-typical}; {@code -Dcost.bound=2} and {@code -Dcost.maxRuns=20000} (the
 * defaults) set the search. One tab-separated row per scenario, model and constant goes to standard output and to
 * {@code target/modelling-cost.tsv} as it is made: the outcomes the search found, its runs (and whether it finished),
 * the usual run's steps, and the wall time of the usual run and the search together.
 */
class EditionCostSurvey {
    /** A scenario by name. */
    record Subject(String name, Supplier<Scenario> scenario) {}

    /**
     * A memory model by name, as a scenario is set up for it: {@code X86_64+2026-12-typical} is the CPU under the
     * typical edition.
     */
    record Model(String name, UnaryOperator<Scenario> setup) {
        static Model of(MemoryModel m) {
            return new Model(m.name(), s -> s.memoryModel(m));
        }

        static Model typical(MemoryModel m) {
            return new Model(m.name() + "+2026-12-typical", s -> s.memoryModel(m).edition(Edition.E2026_12_TYPICAL));
        }
    }

    static final List<String> LITMUS = List.of("SB", "MP", "LB", "IRIW", "MP_volatile", "LB_data");
    static final List<String> EXAMPLES = List.of("RacyCounter", "DoubleCheckedLocking", "MessagePassing");
    static final List<Model> MODELS = List.of(Model.of(MemoryModel.SEQUENTIAL), Model.of(MemoryModel.X86_64), Model.of(MemoryModel.JMM),
            Model.typical(MemoryModel.X86_64), Model.typical(MemoryModel.ARM64), Model.of(MemoryModel.ARM32));

    static List<Subject> subjects() {
        List<Subject> all = new ArrayList<>();
        for (String t : LITMUS) {
            all.add(new Subject("litmus." + t, () -> Scenario.of(Litmus.class, t)));
        }
        for (LoopCorpus.Shape shape : LoopCorpus.SHAPES) {
            all.add(new Subject("corpus." + shape.name(), shape::scenario));
        }
        for (String e : EXAMPLES) {
            all.add(new Subject("example." + e, () -> Scenario.main(Scenario.class.getClassLoader(), "examples." + e)));
        }
        return all;
    }

    private static Set<String> wanted(String property) {
        String v = System.getProperty(property, "");
        return v.isBlank() ? null : Set.of(v.split(","));
    }

    @Test
    void survey() throws Exception {
        Set<String> scenarios = wanted("cost.scenarios"), models = wanted("cost.models"), profiles = wanted("cost.profiles");
        int bound = Integer.getInteger("cost.bound", 2);
        int maxRuns = Integer.getInteger("cost.maxRuns", 20_000);
        Path file = Path.of("target", "modelling-cost.tsv");
        String head = "scenario\tmodel\tprofile\toutcomes\truns\tcomplete\tusual steps\tms\toptions\n";
        System.out.print(head);
        Files.writeString(file, head, StandardOpenOption.CREATE, StandardOpenOption.APPEND);
        for (Subject subject : subjects()) {
            if (scenarios != null && !scenarios.contains(subject.name())) {
                continue;
            }
            for (Model model : MODELS) {
                if (models != null && !models.contains(model.name())) {
                    continue;
                }
                for (Edition profile : Edition.values()) {
                    if (profiles != null && !profiles.contains(profile.text())) {
                        continue;
                    }
                    String row = measure(subject, model, profile, bound, maxRuns);
                    System.out.print(row);
                    System.out.flush();
                    Files.writeString(file, row, StandardOpenOption.CREATE, StandardOpenOption.APPEND);
                }
            }
        }
    }

    static String measure(Subject subject, Model model, Edition profile, int bound, int maxRuns) {
        Scenario s = model.setup().apply(subject.scenario().get()).edition(profile);
        long start = System.nanoTime();
        try {
            Outcome usual = s.run(Oracle.usual());
            SearchResult r = s.explore(bound, Reduction.NEEDED_DEPARTURES, maxRuns);
            long ms = (System.nanoTime() - start) / 1_000_000;
            return String.join("\t", subject.name(), model.name(), profile.text(), String.valueOf(r.outcomes().size()), String.valueOf(r.runs()),
                    String.valueOf(r.complete()), String.valueOf(usual.steps()), String.valueOf(ms), s.describe()) + "\n";
        } catch (RuntimeException e) { // Refused or failed: say so in the row, and go on.
            long ms = (System.nanoTime() - start) / 1_000_000;
            return String.join("\t", subject.name(), model.name(), profile.text(), "-", "-", "-", "-", String.valueOf(ms),
                    e.getClass().getSimpleName() + ": " + String.valueOf(e.getMessage()).replaceAll("\\s+", " ")) + "\n";
        }
    }
}
