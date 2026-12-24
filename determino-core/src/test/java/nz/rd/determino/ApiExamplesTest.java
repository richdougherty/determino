package nz.rd.determino;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import examples.promise.Scenarios;
import java.util.List;
import java.util.Set;
import nz.rd.determino.run.Oracle;
import nz.rd.determino.run.Outcome;
import nz.rd.determino.run.Reduction;
import nz.rd.determino.run.SearchResult;
import org.junit.jupiter.api.Test;

/**
 * The API as code that uses it reads, each with what comes of it asserted after it. What docs/guide.md shows is between
 * {@code // doc:begin} and {@code // doc:end} ({@link DocSnippetsTest}).
 */
class ApiExamplesTest {
    /** A scenario, an oracle, an outcome and its replay. */
    @Test
    void aRunAndItsReplay() {
        Scenario s = Scenario.main(examples.HelloWorldThreads.class);

        Outcome usual = s.run(Oracle.usual());        // no departure, nothing delayed, nothing fails
        Outcome o = s.run(Oracle.random(7, 0.3));     // departs from the usual with probability 0.3, from seed 7
        o.kind();      // FINISHED
        o.output();    // the lines it printed: [hello, world] or [world, hello], the same for seed 7 every time
        o.label();     // how it ended (if not FINISHED) and what it printed, e.g. "hello world"
        o.schedule();  // its departures from the usual order
        s.replay(o.schedule()).label();   // the same run, strictly
        assertEquals(Outcome.Kind.FINISHED, usual.kind());
        assertEquals(Outcome.Kind.FINISHED, o.kind());
        assertTrue(Set.of(List.of("hello", "world"), List.of("world", "hello")).contains(o.output()), o.output().toString());
        assertEquals(o.output(), s.run(Oracle.random(7, 0.3)).output());
        assertEquals(String.join(" ", o.output()), o.label());
        assertEquals(o.label(), s.replay(o.schedule()).label());
    }

    /** A search within a bound, and a replay of what it found. */
    @Test
    void aSearch() {
        // doc:begin search
        Scenario counter = Scenario.main(examples.LostUpdate.class);
        counter.run(Oracle.usual()).label();                 // "2"

        SearchResult r = counter.explore(2);
        r.outcomes();     // each outcome found, by label, with the run that gave it: "2", "1"
        r.complete();     // every schedule within the bound was tried
        counter.replay(r.schedules().get("1"));               // the lost update again
        // doc:end search
        assertEquals("2", counter.run(Oracle.usual()).label());
        assertEquals(Set.of("2", "1"), r.outcomes().keySet());
        assertTrue(r.complete(), r.summary());
        assertEquals("1", counter.replay(r.schedules().get("1")).label());
    }

    /** A script drives the threads to a known interleaving. */
    @Test
    void aScript() {
        Script script = new Script()
                .runUntil("worker-0", Script.at("DefaultPromise.linkRootOf").and(Script.about("AtomicReference.compareAndSet")))
                .runToEnd("completer")    // completes under the linker's feet
                .runToEnd("worker-0")     // its CAS fails
                .runToEnd("adder");
        Outcome o = Scenario.of(Scenarios.class, "drivenLinking", "NONE").run(script);
        script.assertFinished();          // every step really happened; script.log() says how
        assertEquals(Outcome.Kind.FINISHED, o.kind(), o.detail() + " " + script.log());
    }

    /** The models, editions, and options in a scope. */
    @Test
    void memoryModels() {
        Scenario s = Scenario.main(examples.MessagePassing.class);
        Scenario sc  = s.memoryModel(MemoryModel.SEQUENTIAL);  // nothing is reordered: every read sees the latest write
        Scenario x86 = s.memoryModel(MemoryModel.X86_64);      // the x86-64 CPU (total store order): stores wait in each thread's buffer (an agent of its own)
        Scenario arm = s.memoryModel(MemoryModel.ARM64);       // the AArch64 CPU as OpenJDK compiles for it: multi-copy atomic, ordered by dependencies, acquire/release, fences
        Scenario jmm = s.memoryModel(MemoryModel.JMM);         // the Java memory model's letter: a plain read may return any write nothing forces it past
        Scenario v7  = s.memoryModel(MemoryModel.ARM32);       // the 32-bit ARM (ARMv7) CPU: not multi-copy atomic
        Scenario hotspotX86 = s.edition(Edition.E2026_12_TYPICAL).memoryModel(MemoryModel.X86_64);   // a production JVM on x86_64
        Scenario hotspotArm = s.edition(Edition.E2026_12_TYPICAL).memoryModel(MemoryModel.ARM64);    // a production JVM on AArch64
        Scenario jmmDeps    = s.memoryModel(MemoryModel.JMM).dependencyOrdering();                   // the JMM, plus dependency ordering: what every JVM gives and the letter doesn't promise
        Scenario lib = s.memoryModel(MemoryModel.JMM)
         .dependencyOrdering("org.jctools.**")            // a library written for dependency ordering
         .memoryModel("com.example.metrics.*", MemoryModel.SEQUENTIAL) // fields that aren't under test
         .unsteppedArrays("com.example.codec.*");        // array code that doesn't matter here
        Scenario app = s.edition(Edition.E2026_12_TYPICAL)
         .memoryModel(MemoryModel.X86_64)
         .compilerReorderings(false)                    // off for the program ...
         .compilerReorderings("com.example.app.**")     // ... and on for the code under test
         .without(Option.LOCK_ELISION, "com.example.app.cache.*"); // inside it, no lock elision in one package
        assertTrue(hotspotX86.describe().startsWith("X86_64 2026-12-typical"), hotspotX86.describe());
        assertTrue(hotspotArm.describe().startsWith("ARM64 2026-12-typical"), hotspotArm.describe());
        for (Scenario each : List.of(sc, x86, arm, jmm, v7, jmmDeps, lib, app)) {
            assertEquals(Outcome.Kind.FINISHED, each.run(Oracle.usual()).kind(), each.describe());
        }
    }

    /** Faults, interrupts and spurious wake-ups. */
    @Test
    void worldFaults() {
        Scenario s = Scenario.main(examples.HelloWorldThreads.class);
        s = s.faults(0.05, "!main", Fault.OUT_OF_MEMORY);   // at allocations, on threads other than main (a glob on thread names)
        s = s.interrupts();          // any interruptible blocking call may be interrupted from outside
        s = s.spuriousWakeups();     // a wait or park may return with nobody having woken it
        assertEquals(Outcome.Kind.FINISHED, s.run(Oracle.usual()).kind());
    }

    /** A cluster whose node loses an unsynced write when its host loses power. */
    @Test
    void worldCluster() {
        Cluster c = Cluster.of(examples.nodes.Counter.class).node("svc", "examples.nodes.Counter", "serve", "nosync");
        SearchResult r = c.explore(1, Reduction.NEEDED_DEPARTURES, h -> {
            h.start("svc");
            h.send("svc", "inc");
            String ack = h.receive();
            h.powerOff("svc");                       // every node on the host dies; each unsynced write is kept or lost
            h.start("svc");                          // fresh statics, the disk it had
            h.send("svc", "ready?");
            h.receive();
            h.emit(ack + ", then " + h.call("svc", "examples.nodes.Counter", "status"));
        });
        r.outcomes().keySet();   // "ack 1, then applied=1 boots=1" and "ack 1, then applied=0 boots=1":
                                 // "the unsynced write of svc:count: is lost", at one departure
        assertEquals(Set.of("ack 1, then applied=1 boots=1", "ack 1, then applied=0 boots=1"), r.outcomes().keySet());
    }

    /** Running the JDK's concurrency classes inside the sandbox. */
    @Test
    void theJdk() {
        Scenario s = Scenario.main(examples.HelloWorldThreads.class);
        Scenario some = s.treat(Treatment.UNDER_TEST, "java.util.concurrent.locks.*", "java.util.concurrent.ConcurrentHashMap");
        Scenario all  = s.treat(Treatment.UNDER_TEST, "java.util.concurrent.**");   // all of java.util.concurrent: executors, futures, ForkJoinPool, queues, maps, latches, locks
        assertTrue(some.describe().contains("treat(java.util.concurrent.locks.*)=UNDER_TEST"), some.describe());
        assertTrue(all.describe().contains("treat(java.util.concurrent.**)=UNDER_TEST"), all.describe());
    }
}
