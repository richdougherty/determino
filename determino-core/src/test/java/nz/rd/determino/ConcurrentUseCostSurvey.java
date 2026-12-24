package nz.rd.determino;

import java.util.List;
import java.util.function.Supplier;
import nz.rd.determino.run.Oracle;
import nz.rd.determino.internal.sandbox.Program;
import org.junit.jupiter.api.Test;

/**
 * What the concurrent-use check costs: runs per second of a few scenarios that call collections a lot, with the check
 * off and on, in turns. No assertions; not in the default suite (not named {@code *Test}): run by name,
 * {@code -Dtest=ConcurrentUseCostSurvey}; {@code -Dcost.runs=300} runs per turn, three turns each, the best kept.
 */
class ConcurrentUseCostSurvey {
    record Subject(String name, Supplier<Scenario> scenario) {}

    static final List<Subject> SUBJECTS = List.of(
            new Subject("SharedCollections.lockedBulk", () -> Scenario.of(examples.jdk.SharedCollections.class, "lockedBulk")),
            new Subject("RacyCollections.everyday", () -> Scenario.of(examples.jdk.RacyCollections.class, "everyday")),
            new Subject("RacyCollections.everydayMore", () -> Scenario.of(examples.jdk.RacyCollections.class, "everydayMore")),
            new Subject("BoundedBuffer", () -> Scenario.of(examples.classic.BoundedBuffer.class, "scenario", "NONE")),
            new Subject("RacyCounter", () -> Scenario.main(Scenario.class.getClassLoader(), "examples.RacyCounter")));

    private static double runsPerSecond(Subject subject, boolean checked, int runs) {
        Scenario s = subject.scenario().get();
        if (!checked) {
            s = s.with(Option.CONCURRENT_USE, "**", Treatment.ConcurrentUse.EXPLORED);
        }
        s.run(Oracle.usual()); // Warm: the classes rewritten, the loader made.
        long start = System.nanoTime();
        for (int i = 0; i < runs; i++) {
            s.run(Oracle.random(i, 0.3));
        }
        return runs / ((System.nanoTime() - start) / 1e9);
    }

    @Test
    void survey() {
        int runs = Integer.getInteger("cost.runs", 300);
        System.out.println("scenario\toff runs/s\ton runs/s\ton/off");
        for (Subject subject : SUBJECTS) {
            double off = 0, on = 0;
            for (int turn = 0; turn < 3; turn++) {
                off = Math.max(off, runsPerSecond(subject, false, runs));
                on = Math.max(on, runsPerSecond(subject, true, runs));
            }
            System.out.printf("%s\t%.0f\t%.0f\t%.2f%n", subject.name(), off, on, on / off);
        }
    }
}
