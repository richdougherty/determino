package nz.rd.determino.internal.sandbox;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;

import java.time.Duration;
import org.junit.jupiter.api.Test;

/** The keys Jmm's reads use in place of strings built per read. */
class JmmKeysTest {
    /** A thread's own write drops hoisted reads of every field of its simple name, and of no other. */
    @Test
    void aWriteDropsTheHoistedReadsOfFieldsOfItsSimpleName() {
        for (String same : new String[] {"p.C.f", "f", "p.D.f"}) {
            assertNull(readThenWrite(same, "p.C.f"), same);
            assertNull(readThenWrite(same, "f"), same);
        }
        for (String other : new String[] {"p.C.xf", "p.C.ff", "p.f.g"}) {
            assertEquals("seen", readThenWrite(other, "p.C.f").value, other);
        }
    }

    private static Jmm.Copy readThenWrite(String read, String written) {
        Jmm.Copies copies = new Jmm.Copies();
        copies.read(read, 3, "seen", 0);
        copies.wrote(written);
        return copies.at(read, 3);
    }

    /**
     * A write to an element of an array doesn't go through what the thread has read of the others: a loop that reads and
     * writes a long array took time that grew with the square of its length (100,000 elements took minutes).
     */
    @Test
    void aWriteToAnArrayElementDoesNotGoThroughTheOthersRead() {
        Jmm.Copies copies = new Jmm.Copies();
        int n = 100_000;
        for (int i = 0; i < n; i++) {
            copies.read("[" + i + "]", 3, i, 0);
        }
        assertTimeoutPreemptively(Duration.ofSeconds(20), () -> {
            for (int i = 0; i < n; i++) {
                copies.wrote("[" + i + "]");
                copies.read("[" + i + "]", 3, -i, 0);
            }
        });
        assertEquals(-1, copies.at("[1]", 3).value);
    }

    /** Reference paths compare by content, as their strings did; no path is its own. */
    @Test
    void pathsCompareByContent() {
        assertEquals(Jmm.Path.of(new int[] {1, 2}), Jmm.Path.of(new int[] {1, 2}));
        assertEquals(Jmm.Path.of(new int[] {1, 2}).hashCode(), Jmm.Path.of(new int[] {1, 2}).hashCode());
        assertNotEquals(Jmm.Path.of(new int[] {1, 2}), Jmm.Path.of(new int[] {2, 1}));
        assertNotEquals(Jmm.Path.of(new int[0]), Jmm.Path.of(null));
        assertEquals(Jmm.Path.of(null), Jmm.Path.of(null));
    }
}
