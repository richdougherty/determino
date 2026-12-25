package nz.rd.determino;

import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;

/** The Java in the README, here or in the directory above, is the example project's own, line by line: that project's tests run it. */
class ReadmeTest {
    @Test
    void itsCodeIsTheExamples() throws IOException {
        String examples;
        try (Stream<Path> files = Files.walk(Path.of("../example/src"))) {
            examples = files.filter(f -> f.toString().endsWith(".java")).sorted().map(ReadmeTest::read).collect(Collectors.joining("\n"));
        }
        Matcher code = Pattern.compile("```java\n(.*?)```", Pattern.DOTALL).matcher(read(Files.exists(Path.of("README.md")) ? Path.of("README.md") : Path.of("../README.md")));
        int blocks = 0;
        while (code.find()) {
            assertTrue(examples.contains(code.group(1).stripTrailing()), "not in the example project:\n" + code.group(1));
            blocks++;
        }
        assertTrue(blocks > 5, blocks + " blocks");
    }

    private static String read(Path file) {
        try {
            return Files.readString(file).replace("\r\n", "\n");
        } catch (IOException e) {
            throw new java.io.UncheckedIOException(e);
        }
    }
}
