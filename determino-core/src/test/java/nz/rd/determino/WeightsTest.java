package nz.rd.determino;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import nz.rd.determino.run.Choice;
import nz.rd.determino.run.Oracle;
import nz.rd.determino.run.Outcome;
import nz.rd.determino.run.Reduction;
import nz.rd.determino.run.SearchResult;
import org.junit.jupiter.api.Test;

/** Weights on outcome choices: what a random oracle samples from; a search still tries every option. */
class WeightsTest {
    private static final Cluster NONE = Cluster.of(WeightsTest.class);

    private static final Cluster.Harness WEATHER = h ->
            h.emit(List.of("sun", "rain", "snow").get(h.choose("the weather", List.of("sun", "rain", "snow"), List.of(6.0, 3.0, 1.0))));

    @Test
    void aRandomOracleTakesEachOptionAsOftenAsItsWeight() {
        Map<String, Integer> counts = new TreeMap<>();
        for (int seed = 0; seed < 2_000; seed++) {
            counts.merge(NONE.run(Oracle.random(seed, 0.3), WEATHER).label(), 1, Integer::sum);
        }
        assertTrue(Math.abs(counts.get("sun") - 1200) < 100, counts.toString());
        assertTrue(Math.abs(counts.get("rain") - 600) < 80, counts.toString());
        assertTrue(Math.abs(counts.get("snow") - 200) < 50, counts.toString());
    }

    @Test
    void theUsualIsOptionZeroAndASearchTriesEveryOption() {
        assertEquals("sun", NONE.run(Oracle.usual(), WEATHER).label());
        SearchResult all = NONE.explore(1, Reduction.NEEDED_DEPARTURES, WEATHER);
        assertEquals(java.util.Set.of("sun", "rain", "snow"), all.outcomes().keySet());
        for (var e : all.schedules().entrySet()) {
            assertEquals(e.getKey(), NONE.run(Oracle.replay(e.getValue(), false), WEATHER).label(), "replays");
        }
    }

    @Test
    void aZeroWeightIsNeverSampledButStillSearched() {
        Cluster.Harness never = h -> h.emit(h.choose("a coin", List.of("heads", "edge"), List.of(1.0, 0.0)) == 0 ? "heads" : "edge");
        for (int seed = 0; seed < 200; seed++) {
            assertEquals("heads", NONE.run(Oracle.random(seed, 0.3), never).label());
        }
        assertEquals(java.util.Set.of("heads", "edge"), NONE.explore(1, Reduction.NEEDED_DEPARTURES, never).outcomes().keySet());
    }

    @Test
    void weightsAreChecked() {
        Choice.Key k = new Choice.Key("t", 0, 0);
        assertEquals(0.4, Choice.Resolve.departure(List.of(3.0, 1.0, 1.0)), 1e-9);
        org.junit.jupiter.api.Assertions.assertThrows(IllegalArgumentException.class, () -> Choice.Resolve.departure(List.of(0.0, 0.0)));
        org.junit.jupiter.api.Assertions.assertThrows(IllegalArgumentException.class, () -> Choice.Resolve.departure(List.of(1.0, -1.0)));
        org.junit.jupiter.api.Assertions.assertThrows(IllegalArgumentException.class,
                () -> new Choice.Resolve(k, "t", "x", List.of("a", "b"), 0.5, List.of(1.0)));
        assertEquals(Outcome.Kind.FINISHED, NONE.run(Oracle.usual(), WEATHER).kind());
    }
}
