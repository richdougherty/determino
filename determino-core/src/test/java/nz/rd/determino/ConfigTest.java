package nz.rd.determino;

import java.time.Duration;
import static org.junit.jupiter.api.Assertions.assertEquals;

import nz.rd.determino.run.Oracle;
import org.junit.jupiter.api.Test;

/** System properties and the environment: each node's own, from a fixed set and what the scenario says. */
class ConfigTest {
    @Test
    void aRunSeesAFixedSetAndWhatTheScenarioSet() {
        assertEquals("default changed null 0 /home/guest /home/guest/data 1 false guest Linux",
                Scenario.of(examples.env.Config.class, "show").run(Oracle.usual()).label());
        assertEquals("fast changed eu 1 /srv /srv/data 9092 true guest Linux",
                Scenario.of(examples.env.Config.class, "show").property("app.mode", "fast").property("user.dir", "/srv").property("app.port", "9092")
                        .property("app.debug", "true").env("REGION", "eu").run(Oracle.usual()).label());
    }

    @Test
    void eachNodeHasItsOwnAndARestartStartsAfresh() {
        Cluster c = Cluster.of(examples.env.Config.class)
                .node(Cluster.Node.of("a", "examples.env.Config", "node").host("box").property("node.id", "1").env("ROLE", "leader"))
                .node(Cluster.Node.of("b", "examples.env.Config", "node").host("box").property("node.id", "2"));
        assertEquals("a id=1 env=leader leak=null, b id=2 env=null leak=null, a id=1 env=leader leak=null", c.run(Oracle.usual(), h -> {
            h.start("a");
            String a = h.receive();
            h.start("b");
            String b = h.receive();
            h.kill("a");
            h.start("a");
            h.emit(a + ", " + b + ", " + h.receive());
        }).label());
    }

    @Test
    void aClustersOwnSettingsAreEveryNodesAndANodesOwnGoOverThem() {
        Cluster c = Cluster.of(examples.env.Config.class).property("node.id", "0").env("ROLE", "follower")
                .node(Cluster.Node.of("a", "examples.env.Config", "node").host("box"))
                .node(Cluster.Node.of("b", "examples.env.Config", "node").host("box").property("node.id", "2"));
        assertEquals("a id=0 env=follower leak=null, b id=2 env=follower leak=null", c.run(Oracle.usual(), h -> {
            h.start("a");
            String a = h.receive();
            h.start("b");
            h.emit(a + ", " + h.receive());
        }).label());
    }

    @Test
    void aClusterHasScenariosOptionsToo() {
        Cluster c = Cluster.of(examples.env.Config.class).timeLimit(Duration.ofSeconds(1));
        assertEquals(nz.rd.determino.run.Outcome.Kind.TIME_LIMIT, c.run(Oracle.usual(), h -> h.sleep(Duration.ofSeconds(60))).kind());
        nz.rd.determino.run.SearchResult r = c.explore(1, nz.rd.determino.run.Reduction.NEEDED_DEPARTURES, h -> h.sleep(Duration.ofSeconds(60)));
        assertEquals(1, r.outcomes().size());
        assertEquals(nz.rd.determino.run.Outcome.Kind.TIME_LIMIT,
                c.run(Oracle.replay(r.schedules().values().iterator().next(), false), h -> h.sleep(Duration.ofSeconds(60))).kind());
        Cluster loadBuffering = Cluster.of(examples.env.Config.class).loadBuffering();
        assertEquals("loadBuffering() needs a memory model that allows it (JMM, ARM64, ARM32, POWER, or X86_64 with compilerReorderings()), not SEQUENTIAL",
                org.junit.jupiter.api.Assertions.assertThrows(IllegalArgumentException.class, () -> loadBuffering.run(Oracle.usual(), h -> {})).getMessage());
    }

    /** 64-bit HotSpot never tears a plain long or double: wordTearing() is refused under X86_64, with the compiler layer or without. */
    @Test
    void wordTearingIsRefusedOnX86AsOnTso() {
        for (ModelSetup m : new ModelSetup[] {ModelSetup.of(MemoryModel.X86_64), ModelSetup.typical(MemoryModel.X86_64)}) {
            Scenario s = m.apply(Scenario.of(examples.env.Config.class, "show")).wordTearing();
            assertEquals("wordTearing() is a 32-bit JVM's, and X86_64 models a 64-bit CPU, where no JVM tears: use ARM32 (OpenJDK's 32-bit ARM port),"
                    + " SEQUENTIAL or JMM",
                    org.junit.jupiter.api.Assertions.assertThrows(IllegalArgumentException.class, () -> s.run(Oracle.usual())).getMessage(), m.toString());
        }
    }

    /** No JVM on AArch64 tears: wordTearing() is refused under ARM64, with the compiler layer or without, and taken under ARM32. */
    @Test
    void wordTearingIsRefusedOnAArch64() {
        for (ModelSetup m : new ModelSetup[] {ModelSetup.of(MemoryModel.ARM64), ModelSetup.typical(MemoryModel.ARM64)}) {
            Scenario s = m.apply(Scenario.of(examples.env.Config.class, "show")).wordTearing();
            assertEquals("wordTearing() is a 32-bit JVM's, and ARM64 models a 64-bit CPU, where no JVM tears: use ARM32 (OpenJDK's 32-bit ARM port),"
                    + " SEQUENTIAL or JMM",
                    org.junit.jupiter.api.Assertions.assertThrows(IllegalArgumentException.class, () -> s.run(Oracle.usual())).getMessage(), m.toString());
        }
        Scenario.of(examples.env.Config.class, "show").memoryModel(MemoryModel.ARM32).wordTearing().check();
    }
}
