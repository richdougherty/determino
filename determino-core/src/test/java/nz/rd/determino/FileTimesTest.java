package nz.rd.determino;

import static org.junit.jupiter.api.Assertions.assertEquals;

import examples.files.FileTimes;
import examples.files.PowerCut;
import java.time.Duration;
import java.util.TreeSet;
import nz.rd.determino.run.Oracle;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

@Tag("reproducer")
class FileTimesTest {
    /** Files were dated from 1970 and the clock from 2000: every file was 30 years old as it was written. */
    @Test
    void aFilesTimeIsByTheRunsClock() throws Exception {
        String jvm = FileTimes.ages();
        assertEquals("true true false true true true 0", jvm);
        assertEquals("FINISHED " + jvm, Scenario.of(FileTimes.class, "ages").run(Oracle.usual()).toString());
    }

    /** The time a program gives a file says nothing of when its data reaches the disk. */
    @Test
    void aFileDatedLongAgoIsNotOnTheDiskForThat() {
        assertEquals(
                "[] [ne] [new!] none",
                String.join(" ", new TreeSet<>(Scenario.of(PowerCut.class, "guest", "dated long ago")
                        .diskWriteback(Duration.ofSeconds(30))
                        .explore(1)
                        .outcomes()
                        .keySet())));
    }
}
