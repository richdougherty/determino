package nz.rd.determino;

import java.util.List;
import java.util.TreeSet;
import java.util.function.Supplier;
import nz.rd.determino.run.Oracle;
import nz.rd.determino.run.Reduction;
import nz.rd.determino.run.SearchResult;
import org.junit.jupiter.api.Test;

/**
 * What THREAD_SAFE (java.util.concurrent's collections and locks as copies, one step per call, the default) costs and
 * finds against the same classes stepped inside ({@code treat(UNDER_TEST, JdkGroups.CONCURRENCY)}): for each scenario, the steps of the usual
 * run, the runs and outcomes of a search to two departures, and runs per second at random. No assertions; not in the
 * default suite (not named {@code *Test}): run by name, {@code -Dtest=ThreadSafeCostSurvey}; {@code -Dcost.runs=200}
 * random runs per turn, three turns, the best kept.
 */
class ThreadSafeCostSurvey {
    record Subject(String name, Supplier<Scenario> scenario) {}

    static Subject juc(Class<?> c, String variant) {
        return new Subject(c.getSimpleName() + "." + variant, () -> Scenario.of(c, "scenario", variant));
    }

    static Subject safe(String method) {
        return new Subject("ThreadSafeCollections." + method, () -> Scenario.of(examples.jdk.ThreadSafeCollections.class, method));
    }

    static final List<Subject> SUBJECTS = List.of(
            safe("computeTwoKeys"),
            safe("checkThenAct"),
            safe("producerConsumer"),
            juc(examples.juc.MapCounting.class, "NONE"),
            juc(examples.juc.MapCounting.class, "GET_THEN_PUT"),
            juc(examples.juc.MapCounting.class, "PLAIN_INCREMENT"),
            juc(examples.juc.LockCounter.class, "NONE"),
            juc(examples.juc.LockCounter.class, "ONE_UNLOCKED"));
    // Not ConditionBuffer: 30,812 runs to two departures as THREAD_SAFE alone, many times that stepped inside.

    private static double runsPerSecond(Scenario s, int runs) {
        long start = System.nanoTime();
        for (int i = 0; i < runs; i++) {
            s.run(Oracle.random(i, 0.3));
        }
        return runs / ((System.nanoTime() - start) / 1e9);
    }

    @Test
    void survey() {
        int runs = Integer.getInteger("cost.runs", 200);
        System.out.println("scenario\tmode\tusual steps\tsearch runs\toutcomes\truns/s");
        for (Subject subject : SUBJECTS) {
            for (boolean inside : new boolean[] {false, true}) {
                Scenario s = inside ? subject.scenario().get().treat(Treatment.UNDER_TEST, JdkGroups.CONCURRENCY) : subject.scenario().get();
                long steps = s.run(Oracle.usual()).steps();
                SearchResult r = s.explore(2, Reduction.NEEDED_DEPARTURES);
                double best = 0;
                for (int turn = 0; turn < 3; turn++) {
                    best = Math.max(best, runsPerSecond(s, runs));
                }
                System.out.printf("SURVEY %s\t%s\t%d\t%d\t%s\t%.0f%n", subject.name(), inside ? "UNDER_TEST" : "THREAD_SAFE",
                        steps, r.runs(), new TreeSet<>(r.outcomes().keySet()), best);
            }
        }
    }
}
