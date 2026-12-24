package nz.rd.determino;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Set;
import nz.rd.determino.internal.engine.Config;
import nz.rd.determino.internal.sandbox.Bridge;
import nz.rd.determino.run.Oracle;
import nz.rd.determino.run.Outcome;
import nz.rd.determino.run.Reduction;
import nz.rd.determino.run.Schedule;
import nz.rd.determino.run.SearchResult;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/** Nodes: their own classes, a host's disk, dying and restarting, links as agents, plain data across, looking without touching. */
class NodesTest {
    private static final String COUNTER = "examples.nodes.Counter";

    private static Cluster cluster(String mode) {
        return Cluster.of(examples.nodes.Counter.class).node("svc", COUNTER, "serve", mode);
    }

    @Test
    void aRestartedNodeHasFreshStaticsAndTheDiskItHad() {
        Outcome o = cluster("sync").run(Oracle.usual(), h -> {
            h.start("svc");
            h.send("svc", "inc");
            h.send("svc", "inc");
            h.emit(h.receive() + ", " + h.receive());
            h.emit("before: applied=" + h.peek("svc", COUNTER, "applied") + " boots=" + h.peek("svc", COUNTER, "boots"));
            Cluster.Handle recent = (Cluster.Handle) h.peek("svc", COUNTER, "recent");
            h.emit("recent[2]=" + recent.element(2));
            h.powerOff("svc");
            assertThrows(IllegalStateException.class, () -> recent.element(2)); // The object went with the node.
            h.start("svc");
            h.send("svc", "ready?");
            h.receive();
            // boots=1: these are not the statics that counted the first start. applied=2: read back from the disk.
            h.emit("after: " + h.call("svc", COUNTER, "status"));
        });
        assertEquals("ack 1, ack 2 before: applied=2 boots=1 recent[2]=2 after: applied=2 boots=1", o.label());
    }

    private static final Cluster.Harness INC_CRASH_RESTART = h -> {
        h.start("svc");
        h.send("svc", "inc");
        String ack = h.receive();
        h.powerOff("svc");
        h.start("svc");
        h.send("svc", "ready?"); // Until it has recovered, its status is of a node still starting.
        h.receive();
        h.emit(ack + ", then " + h.call("svc", COUNTER, "status"));
    };

    @Test
    void anAcknowledgementBeforeTheSyncCanBeOfAWriteACrashLoses() {
        SearchResult unsynced = cluster("nosync").explore(1, Reduction.NEEDED_DEPARTURES, INC_CRASH_RESTART);
        assertEquals(Set.of("ack 1, then applied=1 boots=1", "ack 1, then applied=0 boots=1"), unsynced.outcomes().keySet());
        Schedule lost = unsynced.schedules().get("ack 1, then applied=0 boots=1");
        assertEquals(1, lost.departures().size());
        assertTrue(lost.toString().contains("the unsynced write of svc:count: is lost"), lost.toString());
        // Synced before it is acknowledged, an acknowledged increment survives any crash within the bound.
        assertEquals(Set.of("ack 1, then applied=1 boots=1"),
                cluster("sync").explore(2, Reduction.NEEDED_DEPARTURES, INC_CRASH_RESTART).outcomes().keySet());
    }

    /** As {@link #INC_CRASH_RESTART}, but the harness waits by looking, not by asking: the node answers no "ready?". */
    private static final Cluster.Harness INC_CRASH_WAIT = h -> {
        h.start("svc");
        h.send("svc", "inc");
        String ack = h.receive();
        h.powerOff("svc");
        h.start("svc");
        h.waitUntil("svc has recovered", () -> Boolean.TRUE.equals(h.peek("svc", COUNTER, "recovered")));
        h.emit(ack + ", then applied=" + h.peek("svc", COUNTER, "applied") + " boots=" + h.peek("svc", COUNTER, "boots"));
    };

    @Test
    void aHarnessWaitsForAConditionInsideANodeByLooking() {
        assertEquals("ack 1, then applied=1 boots=1", cluster("sync").run(Oracle.usual(), INC_CRASH_WAIT).label());
        // The same outcomes as asking the node, with the search reduced and not.
        for (String mode : List.of("sync", "nosync")) {
            SearchResult asked = cluster(mode).explore(1, Reduction.NEEDED_DEPARTURES, INC_CRASH_RESTART);
            SearchResult reduced = cluster(mode).explore(1, Reduction.NEEDED_DEPARTURES, INC_CRASH_WAIT);
            SearchResult plain = cluster(mode).explore(1, Reduction.NONE, INC_CRASH_WAIT);
            assertEquals(asked.outcomes().keySet(), reduced.outcomes().keySet());
            assertEquals(plain.outcomes().keySet(), reduced.outcomes().keySet());
            assertTrue(reduced.runs() <= plain.runs(), reduced.runs() + " of " + plain.runs());
        }
        // The wait is a step that uses what the condition read and nothing else.
        List<String> waits = new java.util.ArrayList<>();
        cluster("sync").run(new Config(Oracle.usual()).listening(v -> {
            if (v.what().startsWith("wait until")) {
                waits.add(v.step());
            }
        }), INC_CRASH_WAIT);
        assertEquals(List.of("wait until svc has recovered Counter.recovered"), waits);
    }

    @Test
    void aConditionThatNeverHoldsIsADeadlockThatSaysSoAndATimedOneGivesUp() {
        Outcome never = cluster("sync").run(Oracle.usual(), h -> {
            h.start("svc");
            h.waitUntil("two increments", () -> Integer.valueOf(2).equals(h.peek("svc", COUNTER, "applied")));
        });
        assertEquals(Outcome.Kind.DEADLOCK, never.kind(), never.toString());
        assertTrue(never.detail().contains("wait until two increments"), never.detail());
        Outcome timed = cluster("sync").run(Oracle.usual(), h -> {
            h.start("svc");
            h.send("svc", "inc");
            boolean one = h.waitUntil("one increment", () -> Integer.valueOf(1).equals(h.peek("svc", COUNTER, "applied")), Duration.ofMillis(100));
            boolean two = h.waitUntil("two increments", () -> Integer.valueOf(2).equals(h.peek("svc", COUNTER, "applied")), Duration.ofMillis(100));
            // An element of an array the node has written to: named, so a location like any other.
            boolean recent = h.waitUntil("the first is recorded", () -> Integer.valueOf(1).equals(((Cluster.Handle) h.peek("svc", COUNTER, "recent")).element(1)), Duration.ofMillis(100));
            h.emit(one + " " + two + " " + recent);
        });
        assertEquals("true false true", timed.label());
    }

    @Test
    void twoProcessesOnOneHostShareItsDiskAndAKilledOnesWritesSurvive() {
        // "writer" and "reader" are processes on one machine: separate statics, one file system.
        Cluster c = Cluster.of(examples.nodes.Counter.class)
                .node(Cluster.Node.of("writer", COUNTER, "serve", "nosync").host("box"))
                .node(Cluster.Node.of("reader", COUNTER, "serve", "nosync").host("box"));
        Cluster.Harness killed = h -> {
            h.start("writer");
            h.send("writer", "inc");
            h.receive();
            h.kill("writer"); // kill -9: its memory is gone; the operating system still has the write it never synced.
            h.start("reader");
            h.send("reader", "ready?");
            h.receive();
            h.emit("reader: " + h.call("reader", COUNTER, "status"));
        };
        // The reader recovered the writer's count from the shared disk, in statics of its own (boots=1), on every
        // run within the bound: a process dying loses no write.
        assertEquals(Set.of("reader: applied=1 boots=1"), c.explore(2, Reduction.NEEDED_DEPARTURES, killed).outcomes().keySet());
        // The machine losing power is another matter: the same unsynced write may be gone for whoever starts next.
        Cluster.Harness powerCut = h -> {
            h.start("writer");
            h.send("writer", "inc");
            h.receive();
            h.powerOff("box");
            h.start("reader");
            h.send("reader", "ready?");
            h.receive();
            h.emit("reader: " + h.call("reader", COUNTER, "status"));
        };
        assertEquals(Set.of("reader: applied=1 boots=1", "reader: applied=0 boots=1"),
                c.explore(1, Reduction.NEEDED_DEPARTURES, powerCut).outcomes().keySet());
    }

    @Test
    void aPartitionCanBeginBetweenAnyTwoSteps() {
        // The cut is a step of a thread of its own: the search decides where it falls, not where some write happens to be.
        SearchResult r = cluster("sync").explore(2, Reduction.NEEDED_DEPARTURES, h -> {
            h.start("svc");
            h.also("chaos", k -> {
                k.cut("harness", "svc");
                k.sleep(Duration.ofMillis(200));
                k.heal("harness", "svc");
            });
            h.send("svc", "inc");
            String reply = h.receive(Duration.ofMillis(50));
            h.emit(reply == null ? "timed out" : reply);
        });
        assertEquals(Set.of("ack 1", "timed out"), r.outcomes().keySet());
    }

    @Test
    void lookingAtANodeDoesNotChangeTheRun() {
        for (int seed = 0; seed < 10; seed++) {
            Outcome[] runs = new Outcome[2];
            for (int looking = 0; looking < 2; looking++) {
                boolean look = looking == 1;
                runs[looking] = cluster("sync").run(Oracle.random(seed, 0.3), h -> {
                    h.start("svc");
                    for (int i = 0; i < 3; i++) {
                        h.send("svc", "inc");
                        if (look && i > 0) {
                            h.peek("svc", COUNTER, "applied");
                            ((Cluster.Handle) h.peek("svc", COUNTER, "recent")).element(1);
                        }
                        h.emit(h.receive());
                    }
                });
            }
            assertEquals(runs[0].label(), runs[1].label());
            assertEquals(runs[0].schedule().toString(), runs[1].schedule().toString(), "seed " + seed);
            assertEquals(runs[0].choices(), runs[1].choices());
            assertEquals(runs[0].steps(), runs[1].steps());
        }
    }

    @Test
    void onlyPlainDataCrosses() {
        assertEquals(List.of("a", 1), Bridge.copy(java.util.Arrays.asList("a", 1)));
        Map<?, ?> copied = (Map<?, ?>) Bridge.copy(new java.util.LinkedHashMap<>(Map.of("k", List.of(1, 2))));
        assertThrows(UnsupportedOperationException.class, () -> ((Map<Object, Object>) copied).put("x", 1));
        assertThrows(IllegalArgumentException.class, () -> Bridge.copy(new Object()));
        assertThrows(IllegalArgumentException.class, () -> cluster("sync").node("bad", COUNTER, "serve", new StringBuilder("mutable")));
    }

    /**
     * A node's method is the only one of its name with that many parameters: with two, the one called was the last
     * {@code getDeclaredMethods} listed, whose order differs between hosts.
     */
    @Test
    void aNodesMethodWithAnOverloadOfAsManyParametersIsRefused() {
        assertTrue(assertThrows(IllegalArgumentException.class, () -> cluster("sync").node("other", "examples.nodes.Overloads", "serve", "x"))
                .getMessage().startsWith("examples.nodes.Overloads.serve has 2 overloads with 1 parameter(s)"));
        Outcome o = cluster("sync").run(Oracle.usual(), h -> {
            h.start("svc");
            h.call("svc", "examples.nodes.Overloads", "serve", "x");
        });
        assertTrue(o.toString().contains("has more than one method serve with 1 parameter(s)"), o.toString());
    }

    @Test
    void aNodeThatExitsDiesByItsOwnHandAndRestarts() {
        Outcome o = cluster("sync").run(Oracle.usual(), h -> {
            h.start("svc");
            h.send("svc", "inc");
            h.receive();
            h.send("svc", "exit"); // System.exit on the node's own thread: the node dies, the test JVM doesn't.
            h.sleep(Duration.ofMillis(10));
            h.start("svc");
            h.send("svc", "ready?");
            h.receive();
            h.emit(String.valueOf(h.call("svc", COUNTER, "status")));
        });
        assertEquals("applied=1 boots=1", o.label());
    }

    @Test
    void aProgramThatExitsEndsItsRun() {
        Outcome o = Scenario.of(examples.Exits.class, "worker").run(Oracle.usual());
        assertEquals(Outcome.Kind.EXITED, o.kind(), o.toString());
        assertEquals("status 2", o.detail());
        assertEquals(List.of("giving up"), o.output());
    }

    /**
     * Each node's runtime bean is its own: its pid, though the bean was first asked for on a thread of another node.
     * The beans were the machine's, made for the first node that asked: every node saw that node's pid.
     */
    @Test
    void eachNodesRuntimeBeanIsItsOwn() {
        String bean = "examples.nodes.BeanNode";
        Outcome o = Cluster.of(examples.nodes.BeanNode.class)
                .node("a", bean, "serve")
                .node("b", bean, "serve")
                .run(Oracle.usual(), h -> {
                    h.start("a");
                    h.start("b");
                    h.emit("a: " + h.call("a", bean, "name"));
                    h.emit("b: " + h.call("b", bean, "name"));
                    h.emit("a: " + h.call("a", bean, "name"));
                });
        assertEquals(Outcome.Kind.FINISHED, o.kind(), o.toString());
        assertEquals(
                List.of("a: 1025@a pid 1025 same true", "b: 1026@b pid 1026 same true", "a: 1025@a pid 1025 same true"),
                o.output());
    }

    /**
     * A node is up from when it started: here after the harness slept 100 ms, with nothing having read the clock.
     * Its start was the run's last read of the clock, so it had been up 100 ms already.
     */
    @Test
    void aNodeStartedAfterASleepIsUpFromWhenItStarted() {
        String bean = "examples.nodes.BeanNode";
        Outcome o = Cluster.of(examples.nodes.BeanNode.class)
                .node("a", bean, "serve")
                .node("b", bean, "serve")
                .run(Oracle.usual(), h -> {
                    h.start("a");
                    h.sleep(Duration.ofMillis(100));
                    h.start("b");
                    h.emit("b: " + h.call("b", bean, "uptime"));
                    h.sleep(Duration.ofMillis(50));
                    h.emit("a: " + h.call("a", bean, "uptime"));
                    h.emit("b: " + h.call("b", bean, "uptime"));
                });
        assertEquals(Outcome.Kind.FINISHED, o.kind(), o.toString());
        assertEquals(List.of("b: up 0 ms", "a: up 150 ms", "b: up 50 ms"), o.output());
    }

    /** Started again while it ran, a node was two processes of one name, and kill reached only the second. */
    @Test
    @Tag("reproducer")
    void aRunningNodeIsNotStartedAgain() {
        Outcome o = cluster("sync").run(Oracle.usual(), h -> {
            h.start("svc");
            h.send("svc", "ready?");
            h.receive();
            h.emit(assertThrows(IllegalStateException.class, () -> h.start("svc")).getMessage());
            h.kill("svc");
            h.start("svc");
        });
        assertEquals("svc is running: kill it, or power its host off, to start it again", o.label());
    }

    /** As a scenario's entry point is, where the node is given: not a run that throws, or ends before it can. */
    @Test
    @Tag("reproducer")
    void aNodeWithNoSuchClassOrMethodIsRefusedAtOnce() {
        Cluster c = cluster("sync");
        assertThrows(IllegalArgumentException.class, () -> c.node("other", "examples.nodes.Countre", "serve", "sync"));
        assertThrows(IllegalArgumentException.class, () -> c.node("other", COUNTER, "server", "sync"));
        assertThrows(IllegalArgumentException.class, () -> c.node("other", COUNTER, "serve"));
    }

    /** Servers run for ever, on threads that aren't daemons: the run ends with the harness, not at the step limit. */
    @Test
    @Tag("reproducer")
    void theRunEndsWhenTheHarnessReturns() {
        Outcome o = Cluster.of(examples.nodes.Ticks.class)
                .node("server", "examples.nodes.Ticks", "serve")
                .stepLimit(10_000)
                .run(Oracle.usual(), h -> {
                    h.start("server");
                    h.emit(h.receive());
                });
        assertEquals("up", o.label(), o.toString());
        assertTrue(o.steps() < 100, o.toString());
    }

    /** A JVM whose main method returned is up while a thread that isn't a daemon runs; and gone, daemons and all, after. */
    @Test
    @Tag("reproducer")
    void aNodeWhoseMainReturnedIsUpWhileAnotherThreadRuns() {
        for (boolean daemon : new boolean[] {false, true}) {
            Outcome o = Cluster.of(examples.nodes.MainReturns.class)
                    .node("n", "examples.nodes.MainReturns", "serve", daemon)
                    .run(Oracle.usual(), h -> {
                        h.start("n");
                        h.sleep(Duration.ofSeconds(1));
                        try {
                            h.start("n");
                            h.emit("started again");
                        } catch (IllegalStateException e) {
                            h.emit(e.getMessage());
                        }
                        h.sleep(Duration.ofMillis(9_500));
                    });
            // The worker of the first life doesn't live on beside the second's.
            assertEquals(daemon ? "started again, worker of life 2" : "n is running: kill it, or power its host off, to start it again, worker of life 1",
                    String.join(", ", o.output()), o.toString());
        }
    }

    /** A node's exit runs its hooks and ends that node alone: another goes on, and the harness starts it again. */
    @Test
    @Tag("reproducer")
    void aNodeThatExitsRunsItsHooksAndEndsAlone() {
        for (String thread : List.of("main", "daemon", "worker")) {
            for (boolean hook : new boolean[] {true, false}) {
                Outcome o = Cluster.of(examples.nodes.Exits.class)
                        .node("n", "examples.nodes.Exits", "serve", thread, hook)
                        .node("other", "examples.nodes.Exits", "ticks")
                        .run(Oracle.usual(), h -> {
                            h.start("other");
                            for (int life = 1; life <= 2; life++) {
                                h.start("n");
                                h.sleep(Duration.ofSeconds(1));
                                h.emit("tick " + h.peek("other", "examples.nodes.Exits", "ticks"));
                            }
                        });
                String expected = hook ? "hook of life 1, tick 1, hook of life 2, tick 2" : "tick 1, tick 2";
                assertEquals(expected, String.join(", ", o.output()), thread + " " + o);
                assertEquals(Outcome.Kind.FINISHED, o.kind(), thread + " " + o);
            }
        }
    }

    /** Whether a node is up is a race with its threads' ends: a search that leaves out equivalent runs misses none of it. */
    @Test
    @Tag("reproducer")
    void aSearchSeesEveryWayANodeEndsAsItIsStartedAgain() {
        for (boolean worker : new boolean[] {false, true}) {
            Cluster c = Cluster.of(examples.nodes.EndsAsItIsAskedFor.class)
                    .edition(Edition.E2026_12_MINIMAL)
                    .node("n", "examples.nodes.EndsAsItIsAskedFor", "serve", worker);
            Cluster.Harness h = harness -> {
                harness.start("n");
                try {
                    harness.start("n");
                    harness.emit("again");
                } catch (IllegalStateException e) {
                    harness.emit("up");
                }
            };
            int bound = worker ? 2 : 3;
            java.util.Set<String> all = c.explore(bound, Reduction.NONE, h).outcomes().keySet();
            assertTrue(all.size() > 2, all.toString());
            SearchResult reduced = c.explore(bound, Reduction.NEEDED_DEPARTURES, h);
            assertEquals(all, reduced.outcomes().keySet(), reduced.summary());
            if (!worker) { // Sleep sets go with no bound, so they may find more; with the worker, more than a test has time for.
                SearchResult whole = c.search(h).bound(Integer.MAX_VALUE).reduction(Reduction.SLEEP_SETS).run();
                assertTrue(whole.outcomes().keySet().containsAll(all), whole.summary());
            }
        }
    }

    /** A default uncaught-exception handler and the count of unnamed threads are a JVM's: each node its own. */
    @Test
    @Tag("reproducer")
    void aNodesDefaultHandlerAndThreadNamesAreItsOwn() {
        String handlers = "examples.nodes.Handlers";
        Outcome o = Cluster.of(examples.nodes.Handlers.class)
                .node("a", handlers, "serve", "sets")
                .node("b", handlers, "serve", "doesn't")
                .run(Oracle.usual(), h -> {
                    h.start("a");
                    h.emit(h.receive() + "; " + h.receive());
                    h.start("b");
                    h.emit(h.receive());
                });
        assertEquals("handled of sets; sets: Thread-0, handler true", o.output().get(0));
        assertTrue(o.output().contains("doesn't: Thread-0, handler false"), o.toString());
        assertTrue(o.toString().contains("of doesn't"), o.toString());
    }

    /** A collection is one JVM's: it clears that process's references and runs its finalizers, and no other's. */
    @Test
    @Tag("reproducer")
    void aNodesCollectionIsItsOwn() {
        Cluster c = Cluster.of(examples.nodes.Collecting.class)
                .node("a", "examples.nodes.Collecting", "serve", "waits")
                .node("b", "examples.nodes.Collecting", "serve", "collects");
        assertEquals(List.of("b: cleared, 1 collections", "a: held, 0 collections"), collecting(c.gc(0)));
        assertEquals(
                List.of("b: finalized", "b: cleared, 1 collections", "a: held, 0 collections"),
                collecting(c.preciseGc()));
    }

    /** The carriers of virtual threads are one JVM's: a thread pinned in one process holds up none of another's. */
    @Test
    @Tag("reproducer")
    void aNodesVirtualThreadsHaveCarriersOfTheirOwn() {
        Cluster c = Cluster.of(examples.nodes.Carriers.class)
                .virtualThreads(1, 21)
                .node("a", "examples.nodes.Carriers", "serve", "pins")
                .node("b", "examples.nodes.Carriers", "serve", "runs");
        List<String> output = c.run(Oracle.usual(), h -> {
                    h.start("a");
                    h.emit(h.receive());
                    h.start("b");
                    h.emit(h.receive());
                })
                .output();
        assertEquals(List.of("pinned", "ran after 0 ms"), output);
    }

    private static List<String> collecting(Cluster c) {
        return c.run(Oracle.usual(), h -> {
                    h.start("a");
                    h.receive();
                    h.start("b");
                    for (String said = ""; !said.startsWith("a: held"); h.emit(said)) {
                        said = h.receive();
                    }
                })
                .output();
    }

    /** A cluster's schedule replays strictly, as a scenario's: under what it was recorded with, saying what didn't fit. */
    @Test
    @Tag("reproducer")
    void aClustersScheduleReplays() {
        Cluster unsynced = cluster("nosync").edition(Edition.E2026_12_TYPICAL);
        Cluster.Harness crash = h -> {
            h.start("svc");
            h.send("svc", "inc");
            String ack = h.receive();
            h.powerOff("svc");
            h.start("svc");
            h.send("svc", "ready?");
            h.receive();
            h.emit(ack + ", then " + h.call("svc", COUNTER, "status"));
        };
        SearchResult r = unsynced.search(crash).bound(1).maxRuns(200).run();
        assertTrue(r.outcomes().size() > 1, r.summary());
        for (Outcome found : r.outcomes().values()) {
            assertEquals(found.label(), unsynced.replay(found.schedule(), crash).label());
        }
        nz.rd.determino.run.Schedule never = nz.rd.determino.run.Schedule.parse("determino schedule 1\nt.0#9999 -> t.1\n");
        Outcome o = unsynced.replay(never, crash);
        assertEquals(Outcome.Kind.DIVERGED, o.kind());
        assertTrue(o.detail().contains("without reaching t.0#9999"), o.detail());
    }
}
