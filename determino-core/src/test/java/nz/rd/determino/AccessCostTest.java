package nz.rd.determino;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * What a run allocates for each step on an atomic, or through a VarHandle or Unsafe: what the operation is (its mode,
 * its field, its method handles) is worked out once per place in the code, not from its names at every step.
 */
class AccessCostTest {
    /**
     * Bytes a step, halfway between what each allocated with its names worked out at every step (829, 1054, 970, 1193
     * and 1432) and without (649, 866, 730, 777 and 1036). The first two take 154 and 99 more since an atomic's writes are
     * kept for reads that C2 moves up, so they may.
     */
    private static final Map<String, Integer> MOST =
            new TreeMap<>(Map.of("atomic", 893, "updater", 1059, "fieldHandle", 850, "elementHandle", 985, "unsafe", 1234));

    /**
     * In a JVM of its own, without C2: what C2 can leave out differs with what ran in a JVM before, by a hundred bytes a
     * step, however long it is given. C1 leaves nothing out, so the count is the code's own, the same every time.
     */
    @Test
    @Tag("reproducer")
    void aStepAllocatesLittle() throws Exception {
        List<String> command = new ArrayList<>(List.of(
                Path.of(System.getProperty("java.home"), "bin", "java").toString(),
                "-XX:TieredStopAtLevel=1",
                "-XX:+EnableDynamicAgentLoading",
                "-cp",
                System.getProperty("java.class.path"),
                AccessAllocation.class.getName()));
        command.addAll(MOST.keySet());
        Process p = new ProcessBuilder(command).redirectErrorStream(true).start();
        String out = new String(p.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        assertTrue(p.waitFor(1, TimeUnit.MINUTES), out);
        assertEquals(0, p.exitValue(), out);
        Map<String, Integer> each = new TreeMap<>();
        for (String kind : MOST.keySet()) {
            for (String line : out.lines().toList()) {
                if (line.startsWith(kind + "=")) {
                    each.put(kind, Integer.parseInt(line.substring(kind.length() + 1)));
                }
            }
        }
        assertEquals(MOST.keySet(), each.keySet(), out);
        MOST.forEach((kind, most) -> assertTrue(each.get(kind) <= most, "bytes a step: " + each + ", at most " + MOST));
    }
}
