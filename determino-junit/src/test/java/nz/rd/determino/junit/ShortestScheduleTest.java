package nz.rd.determino.junit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import nz.rd.determino.Scenario;
import org.junit.jupiter.api.Test;

/** A check's failure shows a schedule with only the departures that the failure needs, however it was found. */
class ShortestScheduleTest {
    private static long departures(Determino.Runs runs) {
        String message = assertThrows(AssertionError.class, () -> Determino.check(Scenario.of(examples.junit.Subjects.Executors.class, "lostOnAPool").memoryModel(nz.rd.determino.MemoryModel.X86_64), runs))
                .getMessage();
        assertTrue(message.contains("but was: <1>"), message);
        assertTrue(message.contains("1 failing outcome") || message.contains("found 1 "), message);
        return message.lines().filter(l -> l.contains(" -> ")).count();
    }

    @Test
    void aSeedsFailure() {
        // However often the seed that finds it departs from the usual order, one departure is enough.
        assertEquals(1, departures(Determino.Runs.usual().seeds(400)));
    }

    @Test
    void aSearchsFailure() {
        // Of a search within two departures, stopped early, the first run found had one that the failure doesn't need.
        assertEquals(1, departures(Determino.Runs.usual().explore(2).maxRuns(3000)));
    }
}
