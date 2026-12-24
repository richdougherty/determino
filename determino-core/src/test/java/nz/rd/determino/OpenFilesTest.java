package nz.rd.determino;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.nio.file.Path;
import java.util.Set;
import java.util.TreeSet;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import nz.rd.determino.run.Oracle;
import nz.rd.determino.run.Reduction;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * A stream or channel is at the file it opened, not at whatever is at its path now; and calls that find a file by its
 * path race with those through an open one, in a search as in a random run.
 */
@Tag("reproducer")
class OpenFilesTest {
    /** Each followed the path: into the file put there since, or to an {@code IOException}. */
    @ParameterizedTest
    @ValueSource(
            strings = {
                "write to a deleted file",
                "read a deleted file",
                "write to a renamed log",
                "read a file another replaces",
                "read a file a copy replaces",
                "read a file being written over",
                "write to a deleted file with another in its place",
                "a deleted RandomAccessFile",
                "a channel to a deleted file",
                "a file in a renamed directory",
                "delete on close",
                "locks on a file and on the next at its path",
                "locks on one file under two names"
            })
    @org.junit.jupiter.api.condition.EnabledOnOs(org.junit.jupiter.api.condition.OS.LINUX)
    void anOpenFileIsTheOneThatWasOpened(String program, @TempDir Path dir) throws Exception {
        assertEquals(
                "FINISHED " + examples.files.OpenFiles.alone(program, dir.toString()),
                Scenario.of(examples.files.OpenFiles.class, "alone", program, "/tmp")
                        .run(Oracle.usual())
                        .toString());
    }

    /**
     * A search took a step at a path and one through an open file for independent: it found one of these outcomes and
     * said it had searched every schedule. {@code Files.writeString} and a copy were one step, so nobody found the file
     * empty, or gone.
     */
    @ParameterizedTest
    @CsvSource(
            delimiter = ';',
            textBlock =
                    """
                    write, readString               ; old | old1 | old12
                    renamed, write, readString      ; old | old1 | old12
                    write, size                     ; 3 | 4 | 5
                    writeString, read               ; 111108 | 111-1 | 111101 | -1-1 | 110101 | -1110
                    truncating open, read           ; 111108 | 111-1 | -1-1
                    writeString, readString         ; old | '' | new
                    replacing copy, readString      ; old | '' | new | NoSuchFileException
                    rename over it, readString      ; old | new
                    """)
    void aSearchFindsEveryOrderOfAPathAndAnOpenFile(String pair, String outcomes) {
        Set<String> all = Stream.of(outcomes.split(" \\| ")).map(o -> o.equals("''") ? "" : o).collect(Collectors.toCollection(TreeSet::new));
        Scenario s = Scenario.of(examples.files.OpenFiles.class, "pair", pair);
        for (Reduction r : new Reduction[] {Reduction.NONE, Reduction.NEEDED_DEPARTURES}) {
            assertEquals(all, new TreeSet<>(s.explore(3, r, 20_000).outcomes().keySet()), r.toString());
        }
    }
}
