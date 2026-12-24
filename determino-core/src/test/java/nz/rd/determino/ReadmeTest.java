package nz.rd.determino;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Set;
import nz.rd.determino.run.Oracle;
import nz.rd.determino.run.Outcome;
import nz.rd.determino.run.Reduction;
import nz.rd.determino.run.SearchResult;
import org.junit.jupiter.api.Test;

/**
 * The README's examples, as written there, give what its comments say. A change to the API or to a result that the
 * README shows fails here first: change the README with it.
 */
class ReadmeTest {
    /**
     * Runs {@code body} as a reader of the README has it: none of this build's own defaults (its edition and its
     * sequential model, which most tests want), so the examples get what the README says they get.
     */
    private static void plain(Runnable body) {
        String edition = System.getProperty(Edition.PROPERTY);
        String model = System.getProperty(MemoryModel.PROPERTY);
        System.clearProperty(Edition.PROPERTY);
        System.clearProperty(MemoryModel.PROPERTY);
        java.io.PrintStream was = Sandbox.warningTo;
        Sandbox.warningTo = new java.io.PrintStream(java.io.OutputStream.nullOutputStream());
        try {
            body.run();
        } finally {
            Sandbox.warningTo = was;
            restore(Edition.PROPERTY, edition);
            restore(MemoryModel.PROPERTY, model);
        }
    }

    private static void restore(String key, String value) {
        if (value == null) {
            System.clearProperty(key);
        } else {
            System.setProperty(key, value);
        }
    }

    @Test
    void theFirstSearchFindsMessagePassingFailingOnX86Quickly() {
        plain(() -> {
            Scenario mp = Scenario.main(examples.MessagePassing.class);
            SearchResult r = mp.explore(2, Reduction.NEEDED_DEPARTURES);
            assertEquals(Set.of("42", "0"), r.outcomes().keySet());
            assertTrue(r.complete());
            assertEquals("0", mp.replay(r.schedules().get("0")).label());
            // The first example must stay quick: several times its cost, well under a minute.
            assertTrue(r.elapsed().toSeconds() < 15, r.elapsed().toString());
            assertTrue(r.runs() < 1000, r.summary());
            // Why the default matters: the CPU alone never shows it.
            assertEquals(
                    Set.of("42"),
                    mp.edition(Edition.E2026_12_MINIMAL).memoryModel(MemoryModel.X86_64)
                            .explore(2, Reduction.NEEDED_DEPARTURES).outcomes().keySet());
            // The README's pinning example.
            Scenario pinned = Scenario.main(examples.MessagePassing.class).edition(Edition.E2026_12_TYPICAL);
            assertEquals(Set.of("42", "0"), pinned.explore(2, Reduction.NEEDED_DEPARTURES).outcomes().keySet());
        });
    }

    @Test
    void aRunItsOutcomeAndItsReplay() {
        plain(this::aRunItsOutcomeAndItsReplayPlain);
    }

    private void aRunItsOutcomeAndItsReplayPlain() {
        Scenario s = Scenario.main(examples.HelloWorldThreads.class);

        Outcome usual = s.run(Oracle.usual());
        Outcome o = s.run(Oracle.random(7, 0.3));
        assertEquals(Outcome.Kind.FINISHED, usual.kind());
        assertEquals(Outcome.Kind.FINISHED, o.kind());
        assertTrue(Set.of(List.of("hello", "world"), List.of("world", "hello")).contains(o.output()), o.toString());
        assertEquals(o.output(), s.run(Oracle.random(7, 0.3)).output());
        assertEquals(String.join(" ", o.output()), o.label());
        assertEquals(o.label(), s.replay(o.schedule()).label());
    }

    @Test
    void aSearchFindsTheLostUpdate() {
        plain(() -> {
            Scenario counter = Scenario.main(examples.LostUpdate.class);
            assertEquals("2", counter.run(Oracle.usual()).label());

            SearchResult r = counter.explore(2, Reduction.NEEDED_DEPARTURES);
            assertEquals(Set.of("2", "1"), r.outcomes().keySet());
            assertEquals(39, r.runs());
            assertTrue(r.complete());
            assertEquals("1", counter.replay(r.schedules().get("1")).label());
        });
    }

    @Test
    void aPowerCutKeepsOrLosesAnUnsyncedWrite() {
        Cluster c = Cluster.of(examples.nodes.Counter.class).node("svc", "examples.nodes.Counter", "serve", "nosync");
        SearchResult r = c.explore(1, Reduction.NEEDED_DEPARTURES, h -> {
            h.start("svc");
            h.send("svc", "inc");
            String ack = h.receive();
            h.powerOff("svc");
            h.start("svc");
            h.send("svc", "ready?");
            h.receive();
            h.emit(ack + ", then " + h.call("svc", "examples.nodes.Counter", "status"));
        });
        assertEquals(
                Set.of("ack 1, then applied=1 boots=1", "ack 1, then applied=0 boots=1"),
                r.outcomes().keySet());
    }

    @Test
    void theMemoryModelsAndSettingsNamedThereExist() {
        Scenario s = Scenario.main(examples.LostUpdate.class);
        for (MemoryModel m : List.of(
                MemoryModel.SEQUENTIAL, MemoryModel.X86_64, MemoryModel.ARM64, MemoryModel.JMM, MemoryModel.ARM32)) {
            assertEquals("2", s.memoryModel(m).run(Oracle.usual()).label(), m.toString());
        }
        s.treat(Treatment.UNDER_TEST, "java.util.concurrent.locks.*", "java.util.concurrent.ConcurrentHashMap");
        s.treat(Treatment.UNDER_TEST, "java.util.concurrent.**");
        s.faults(0.05, "!main", Fault.OUT_OF_MEMORY);
        s.interrupts();
        s.spuriousWakeups();
    }
}
