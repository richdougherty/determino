package nz.rd.determino;

import static org.junit.jupiter.api.Assertions.assertEquals;

import examples.ReadTwice;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/** Reads of what threads share are steps, however they are reached: through views, copies, streams and text ({@link ReadTwice}). */
@Tag("reproducer")
class ReadTwiceTest {
    private static Set<String> read(String program) {
        return Scenario.of(ReadTwice.class, "run", program)
                .memoryModel(MemoryModel.SEQUENTIAL)
                .search()
                .bound(2)
                .run()
                .outcomes()
                .keySet();
    }

    /** Another thread's change can come between two reads of what threads share, however they are reached. */
    @Test
    void aChangeComesBetweenTwoReads() {
        List<String> wrong = new ArrayList<>();
        for (String program : ReadTwice.names()) {
            if (!read(program).equals(Set.of("same", "different"))) {
                wrong.add(program + " " + read(program));
            }
        }
        assertEquals(List.of(), wrong);
    }
}
