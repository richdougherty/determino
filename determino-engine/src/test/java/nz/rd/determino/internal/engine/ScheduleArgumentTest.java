package nz.rd.determino.internal.engine;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** A schedule given on a command line or in a system property: its text, on one line or several, or a file's. */
@Tag("reproducer")
class ScheduleArgumentTest {
    private static final String TEXT = "determino schedule 1\nt.0#2 -> t.1\t# a \\ b \"c\" \\n d\n";

    @Test
    void oneLineReadsBackAsTheText() throws Exception {
        String line = ScheduleArgument.oneLine(TEXT);
        assertEquals(1, line.lines().count());
        assertEquals(TEXT, ScheduleArgument.text(line));
        assertEquals("a\tb \"c\"\n", ScheduleArgument.ofOneLine("a\\tb \\\"c\\\"\\n")); // As in a Java string.
    }

    @Test
    void theTextItselfOrAFile(@TempDir Path dir) throws Exception {
        assertEquals(TEXT, ScheduleArgument.text(TEXT));
        Path file = Files.writeString(dir.resolve("found.schedule"), TEXT);
        assertEquals(TEXT, ScheduleArgument.text(file.toString()));
        assertEquals("no such file", ScheduleArgument.text("no such file")); // The parser says what is wrong with it.
    }
}
