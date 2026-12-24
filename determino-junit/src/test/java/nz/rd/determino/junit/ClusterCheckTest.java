package nz.rd.determino.junit;

import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Duration;
import nz.rd.determino.Cluster;
import org.junit.jupiter.api.Test;

/** {@link Determino#check(Cluster, Determino.Runs, Cluster.Harness)}: a cluster's failure is told and replayed as a scenario's is. */
class ClusterCheckTest {
    private static final Cluster CLUSTER = Cluster.of(examples.nodes.Racers.class)
            .node("one", "examples.nodes.Racers", "greet", "one")
            .node("two", "examples.nodes.Racers", "greet", "two");

    /** The first message is {@code one}'s in the usual run, and {@code two}'s in one with a departure. */
    private static void inOrder(Cluster.Control h) {
        h.start("one");
        h.start("two");
        String first = h.receive();
        if (!first.equals("one")) {
            throw new AssertionError("first was " + first);
        }
    }

    @Test
    void aClustersFailureIsToldWithAScheduleThatReplaysIt() {
        Determino.check(CLUSTER, Determino.Runs.usual(), ClusterCheckTest::inOrder);
        AssertionError found = assertThrows(
                AssertionError.class,
                () -> Determino.check(CLUSTER, Determino.Runs.usual().explore(1), ClusterCheckTest::inOrder));
        assertTrue(found.getMessage().contains("first was two"), found.getMessage());
        String schedule = CLUSTER.explore(1, ClusterCheckTest::inOrder).outcomes().values().stream()
                .filter(o -> !o.clean())
                .findFirst()
                .orElseThrow()
                .schedule()
                .text();
        AssertionError replayed = assertThrows(
                AssertionError.class,
                () -> Determino.check(CLUSTER, Determino.Runs.replay(schedule), ClusterCheckTest::inOrder));
        assertTrue(replayed.getMessage().contains("first was two"), replayed.getMessage());
    }

    /** A limit too short for one run fails the check, which saw nothing; one with no search is refused. */
    @Test
    void aSearchStopsAtItsTime() {
        AssertionError nothing = assertThrows(
                AssertionError.class,
                () -> Determino.check(
                        CLUSTER, Determino.Runs.usual().explore(1).maxTime(Duration.ofNanos(1)), ClusterCheckTest::inOrder));
        assertTrue(nothing.getMessage().startsWith("Stopped at the time limit of"), nothing.getMessage());
        IllegalArgumentException none = assertThrows(
                IllegalArgumentException.class,
                () -> Determino.check(CLUSTER, Determino.Runs.usual().maxTime(Duration.ofSeconds(1)), ClusterCheckTest::inOrder));
        assertTrue(none.getMessage().contains("maxTime = PT1S limits explore's search"), none.getMessage());
    }
}
