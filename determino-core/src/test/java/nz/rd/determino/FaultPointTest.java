package nz.rd.determino;

import static org.junit.jupiter.api.Assertions.assertEquals;

import nz.rd.determino.run.Oracle;
import nz.rd.determino.run.Outcome;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * Fault points ({@code Scenario.faultPoint} with the guest's {@code Guest.onFaultPoint}), recording
 * ({@code Scenario.recording}: notes, and every thread at a moment of the program's choosing), and a bound method
 * reference through a subclass.
 */
@Tag("reproducer")
class FaultPointTest {
    @Test
    void aFaultPointCanCrashItsHostAtAnExactStep() {
        Outcome o = Scenario.main(examples.faults.FaultPoints.class)
                .faultPoint("examples.faults.FaultPoints$Worker#step").run(Oracle.random(1, 0.3));
        assertEquals(java.util.List.of("done 2",
                "FaultPoints$Worker#step:entry on w", "FaultPoints$Worker#step:exit on w",
                "FaultPoints$Worker#step:entry on w", "FaultPoints$Worker#step:exit on w",
                "FaultPoints$Worker#step:entry on w"), o.output(), o.label());
    }

    @Test
    void noteThreadsRecordsEveryThreadAtAChosenMomentWithoutChangingTheRun() {
        Scenario s = Scenario.main(examples.threads.DumpAtTime.class);
        Outcome off = s.run(Oracle.random(3, 0.3));
        java.util.List<String> notes = new java.util.ArrayList<>();
        Outcome on = s.notes(notes::add).run(Oracle.random(3, 0.3));
        assertEquals(java.util.List.of("got it"), on.output(), on.label());
        assertEquals(off.schedule(), on.schedule(), "recording changed the run");
        String all = String.join("\n", notes);
        org.junit.jupiter.api.Assertions.assertTrue(all.contains("at 50 ms"), all);
        org.junit.jupiter.api.Assertions.assertTrue(all.contains("\"waiter\" BLOCKED"), all);
        org.junit.jupiter.api.Assertions.assertTrue(all.contains("DumpAtTime.waitForIt"), all);
        org.junit.jupiter.api.Assertions.assertTrue(all.contains("DumpAtTime.hold"), all);
        // Not recording, the notes cost nothing and go nowhere.
        assertEquals(java.util.List.of("got it"), off.output());
    }

    /** Was: a snapshot could still be written just after the run had returned. */
    @Test
    void aRunLeavesNoSnapshotWriterBehind(@org.junit.jupiter.api.io.TempDir java.nio.file.Path dir) {
        Scenario.of(examples.threads.LongHold.class, "run", 1)
                .snapshots(dir.resolve("snapshot.txt"), java.time.Duration.ofSeconds(10)).run(Oracle.usual());
        assertEquals(0, Thread.getAllStackTraces().keySet().stream().filter(t -> t.getName().equals("determino-snapshots")).count());
    }

    @Test
    void snapshotsShowWhereALongRunIsWhileItRuns(@org.junit.jupiter.api.io.TempDir java.nio.file.Path dir) throws Exception {
        java.nio.file.Path file = dir.resolve("snapshot.txt");
        // Each snapshot replaces the last: keep every one written while the run goes on, and look for the hold in any.
        java.util.Set<String> seen = java.util.concurrent.ConcurrentHashMap.newKeySet();
        java.util.concurrent.atomic.AtomicBoolean done = new java.util.concurrent.atomic.AtomicBoolean();
        Thread watcher = new Thread(() -> {
            while (!done.get()) {
                try {
                    seen.add(java.nio.file.Files.readString(file));
                    Thread.sleep(2);
                } catch (java.io.IOException e) {
                    // Not written yet, or being replaced.
                } catch (InterruptedException e) {
                    return;
                }
            }
        });
        watcher.start();
        Outcome o;
        try {
            o = Scenario.of(examples.threads.LongHold.class, "run", 200_000)
                    .snapshots(file, java.time.Duration.ofMillis(10)).run(Oracle.random(1, 0.3));
        } finally {
            done.set(true);
            watcher.join();
        }
        assertEquals(java.util.List.of("got it"), o.output(), o.label());
        seen.add(java.nio.file.Files.readString(file));
        String log = java.nio.file.Files.readString(dir.resolve("snapshot.txt.log"));
        org.junit.jupiter.api.Assertions.assertTrue(seen.stream().anyMatch(snap -> snap.contains("\"waiter\" BLOCKED")
                && snap.contains("LongHold.waitForIt") && snap.contains("LongHold.holdAndWork")), String.join("\n----\n", seen));
        org.junit.jupiter.api.Assertions.assertTrue(log.lines().count() >= 1 && log.startsWith("wall "), log);
    }

    @Test
    void withoutAFaultPointNothingIsCalled() {
        Outcome o = Scenario.main(examples.faults.FaultPoints.class).run(Oracle.random(1, 0.3));
        assertEquals(java.util.List.of("done 5", ""), o.output(), o.label());
    }

    @Test
    void aBoundReferenceToAHookedMethodOnASubclassLinks() {
        Outcome o = Scenario.main(examples.threads.BoundStart.class).run(Oracle.random(1, 0.3));
        assertEquals("ran joined", o.label());
    }
}
