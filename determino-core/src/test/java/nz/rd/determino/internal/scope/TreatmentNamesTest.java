package nz.rd.determino.internal.scope;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;

/**
 * The names of the treatments are provisional, so they are spelled in one place: messages print the constant
 * ({@code Treatment.STATELESS}), never a literal. A rename is then one refactor.
 */
class TreatmentNamesTest {
    /** The names, the old one ({@code CONFINED}) included. */
    private static final Pattern NAME =
            Pattern.compile("\\b(UNDER_TEST|THREAD_SAFE|NOT_THREAD_SAFE|STATELESS|HOST_THREAD_SAFE|CONFINED)\\b");

    /** A string literal on one line. */
    private static final Pattern LITERAL = Pattern.compile("\"(?:[^\"\\\\]|\\\\.)*\"");

    /** The files allowed to spell the names: where they are defined. */
    private static final List<String> DEFINED_IN = List.of("Treatment.java");

    @Test
    void noMainCodeSpellsATreatmentsNameInAString() throws IOException {
        Path root = Path.of("..").toAbsolutePath().normalize();
        List<Path> sources = new ArrayList<>();
        try (Stream<Path> modules = Files.list(root)) {
            for (Path m : modules.filter(p -> p.getFileName().toString().startsWith("determino-")).toList()) {
                Path main = m.resolve("src/main/java");
                if (Files.isDirectory(main)) {
                    try (Stream<Path> files = Files.walk(main)) {
                        files.filter(p -> p.toString().endsWith(".java")).forEach(sources::add);
                    }
                }
            }
        }
        assertTrue(sources.size() > 100, "found the sources from " + root);
        List<String> found = new ArrayList<>();
        for (Path p : sources) {
            if (DEFINED_IN.contains(p.getFileName().toString())) {
                continue;
            }
            List<String> lines = Files.readAllLines(p);
            for (int i = 0; i < lines.size(); i++) {
                Matcher literal = LITERAL.matcher(lines.get(i));
                while (literal.find()) {
                    if (NAME.matcher(literal.group()).find()) {
                        found.add(root.relativize(p) + ":" + (i + 1) + ": " + lines.get(i).trim());
                    }
                }
            }
        }
        assertEquals(List.of(), found, "print the Treatment constant, not its name");
    }
}
