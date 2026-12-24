package nz.rd.determino;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import examples.litmus.Litmus;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import nz.rd.determino.run.Reduction;
import nz.rd.determino.run.SearchResult;
import org.junit.jupiter.api.Test;

/** docs/memory.md's table of what each model allows, cell by cell: a "yes" is found by a search, a "no" by none of its runs. */
class MemoryPageTest {
    private static final List<MemoryModel> MODELS =
            List.of(MemoryModel.SEQUENTIAL, MemoryModel.X86_64, MemoryModel.ARM64, MemoryModel.JMM);

    /** The table's rows in order: a method of {@link Litmus} and its outcome. */
    private static final List<List<String>> ROWS = List.of(
            List.of("SB", "0 0"),
            List.of("SB_volatile", "0 0"),
            List.of("MP", "1 0"),
            List.of("MP_volatile", "1 0"),
            List.of("LB", "1 1"),
            List.of("IRIW", "1 0 1 0"),
            List.of("IRIW_volatile", "1 0 1 0"));

    @Test
    void theTableSaysWhatASearchFinds() throws Exception {
        Path root = Files.isDirectory(Path.of("docs")) ? Path.of("") : Path.of("..");
        String page = Files.readString(root.resolve(Path.of("docs", "memory.md")));
        Matcher cells = Pattern.compile("(?m)\\| (yes|no) \\| (yes|no) \\| (yes|no) \\| (yes|no) \\|$").matcher(page);
        for (List<String> row : ROWS) {
            assertTrue(cells.find(), "no row for " + row);
            for (int i = 0; i < MODELS.size(); i++) {
                boolean says = cells.group(i + 1).equals("yes"), found = allows(row, MODELS.get(i), Edition.E2026_12_TYPICAL);
                // At smoke depth a search makes its first runs only: it may miss a "yes", and still never finds a "no".
                assertEquals(says, found || says && TestDepth.smoke(), row + " " + MODELS.get(i));
            }
            // "For the CPU alone ... x86-64 allows only the first program."
            boolean says = row.get(0).equals("SB"), found = allows(row, MemoryModel.X86_64, Edition.E2026_12_MINIMAL);
            assertEquals(says, found || says && TestDepth.smoke(), row + " on the CPU");
        }
        assertTrue(!cells.find(), "a row that this test doesn't know");
    }

    private static boolean allows(List<String> row, MemoryModel model, Edition edition) {
        SearchResult r = Scenario.of(Litmus.class, row.get(0))
                .edition(edition)
                .memoryModel(model)
                .search()
                .bound(2)
                .reduction(Reduction.NEEDED_DEPARTURES)
                .maxRuns(TestDepth.maxRuns(200_000))
                .threads(Runtime.getRuntime().availableProcessors())
                .until(o -> o.label().equals(row.get(1)))
                .run();
        boolean found = r.sought().isPresent();
        assertTrue(found || r.complete() || TestDepth.smoke(), row + " " + model + ": " + r.summary());
        return found;
    }
}
