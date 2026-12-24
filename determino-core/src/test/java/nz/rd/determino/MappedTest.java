package nz.rd.determino;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Set;
import java.util.TreeSet;
import nz.rd.determino.run.Oracle;
import nz.rd.determino.run.Reduction;
import org.junit.jupiter.api.Test;

/** Memory-mapped files: one page cache for a file and its mappings; {@code force} is msync. */
class MappedTest {
    private static final Cluster N1 = Cluster.of(examples.files.MappedIndex.class).node("n1", "examples.files.MappedIndex", "run");

    private static final Cluster.Harness CRASH = h -> {
        h.start("n1");
        String first = h.receive();
        h.powerOff("n1");
        h.start("n1");
        h.emit(first + " | " + h.receive());
    };

    private static final String FIRST = "size 64, read through the file 7, seen by the mapping 9, renamed 11 13, remapped 7 11 17 limit 32,"
            + " one page cache until the file steps 21 21, read-only sees 21 slice 9";

    @Test
    void aMappingAndItsFileAreOnePageCache() {
        assertEquals(FIRST + " | after the crash: forced 7 9, the rest kept", N1.run(Oracle.usual(), CRASH).label());
    }

    @Test
    void forcedWritesSurviveAPowerCutAndTheRestMayNot() {
        assertEquals(Set.of(FIRST + " | after the crash: forced 7 9, the rest kept", FIRST + " | after the crash: forced 7 9, the rest lost"),
                N1.explore(1, Reduction.NEEDED_DEPARTURES, CRASH).outcomes().keySet());
    }

    @Test
    void forcingASliceForcesItsMapping() {
        Cluster.Harness h = c -> {
            c.start("s");
            c.receive();
            c.powerOff("s");
            c.start("s");
            c.emit(c.receive());
        };
        Cluster forced = Cluster.of(examples.files.MappedIndex.class).node("s", "examples.files.MappedIndex", "slice", "force");
        assertEquals(Set.of("read 42"), forced.explore(1, Reduction.NEEDED_DEPARTURES, h).outcomes().keySet());
        Cluster not = Cluster.of(examples.files.MappedIndex.class).node("s", "examples.files.MappedIndex", "slice", "none");
        Set<String> got = not.explore(1, Reduction.NEEDED_DEPARTURES, h).outcomes().keySet();
        assertEquals(true, got.contains("read 42") && got.size() == 2, got.toString());
    }

    /** The same in one process: a host's mapping, its file and a crash, which keeps what was forced. */
    @Test
    void memoryMappedFilesShareThePageCacheAndForceMakesThemDurable() {
        Set<String> crashes = new TreeSet<>();
        String first = String.join(" ", """
                size 64
                read through the file 7
                seen by the mapping 9
                renamed 11 13
                remapped 7 11 17 limit 32""".lines().toList());
        for (long seed = 1; seed <= 12; seed++) {
            String out = Scenario.main(examples.files.Mapped.class).run(Oracle.random(seed, 0.3)).label();
            assertTrue(out.startsWith(first + " after the crash: forced 7 9, the rest "), "seed " + seed + ": " + out);
            crashes.add(out.substring(first.length() + 1));
        }
        assertEquals(Set.of("after the crash: forced 7 9, the rest kept", "after the crash: forced 7 9, the rest lost"), crashes);
    }
}
