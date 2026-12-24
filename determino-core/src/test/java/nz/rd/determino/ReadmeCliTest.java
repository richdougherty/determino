package nz.rd.determino;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import javax.tools.JavaCompiler;
import javax.tools.ToolProvider;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Every command-line flag and value the README shows (and its command-line page, where the README sends readers for
 * the rest), and every invocation the README gives, is one the CLI ({@link Cli}) takes. The README once showed
 * {@code --memory-model tso}, which no model is named: a usage error for whoever copied it.
 */
class ReadmeCliTest {
    /** A document and its lines. */
    private record Doc(Path path, List<String> lines) {}

    /** The README, and the reference, when the checkout has it. */
    private static List<Doc> docs() throws IOException {
        Path readme = readmePath();
        List<Doc> docs = new ArrayList<>();
        docs.add(new Doc(readme, Files.readAllLines(readme)));
        Path page = root().resolve(Path.of("docs", "reference.md"));
        if (Files.isRegularFile(page)) {
            docs.add(new Doc(page, Files.readAllLines(page)));
        }
        return docs;
    }

    private static Path readmePath() throws IOException {
        for (Path p : new Path[] {Path.of("README.md"), Path.of("..", "README.md")}) {
            if (Files.isRegularFile(p)) {
                return p;
            }
        }
        throw new IllegalStateException("no README.md here or above " + Path.of("").toAbsolutePath());
    }

    /** The checkout's root: where the documents' paths ({@code determino-core/target/...}) start. */
    private static Path root() {
        return Files.isRegularFile(Path.of("docs", "start.md")) ? Path.of("") : Path.of("..");
    }

    private record Result(int status, String out, String err) {}

    private static Result cli(List<String> argv) throws Exception {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        ByteArrayOutputStream err = new ByteArrayOutputStream();
        int status = Cli.run(
                argv.toArray(String[]::new),
                new PrintStream(out, true, StandardCharsets.UTF_8),
                new PrintStream(err, true, StandardCharsets.UTF_8));
        return new Result(status, out.toString(StandardCharsets.UTF_8), err.toString(StandardCharsets.UTF_8));
    }

    /**
     * A flag that takes a value, then the value as written: {@code --memory-model jmm}, a quoted rule
     * {@code --with 'hoistedReads(com.acme.**)=false'}, or a list {@code a|b|c}.
     */
    private static final Pattern FLAG = Pattern.compile(
            "(--memory-model|--edition|--with|--without|--treat)[ =]'?([A-Za-z0-9][A-Za-z0-9_.=*()|-]*)");

    /** A dated set of anomalies by its text name: {@code 2026-12-typical}. */
    private static final Pattern DATED = Pattern.compile("\\b20\\d\\d-\\d\\d-[a-z]+\\b");

    /** A placeholder, not a value: {@code NAME}, {@code OPTION}. */
    private static boolean placeholder(String value) {
        return value.equals(value.toUpperCase(java.util.Locale.ROOT)) && value.chars().anyMatch(Character::isLetter);
    }

    /** Each flag with one value a document gives it, as {@code {flag, value}}. */
    private static Set<List<String>> flagValues(List<Doc> docs) {
        Set<List<String>> found = new LinkedHashSet<>();
        for (Doc doc : docs) {
            for (String line : doc.lines()) {
                Matcher m = FLAG.matcher(line);
                while (m.find()) {
                    for (String v : m.group(2).split("\\|")) {
                        if (!v.isEmpty() && !placeholder(v)) {
                            found.add(List.of(m.group(1), v));
                        }
                    }
                }
                // Dated edition names, wherever they are written (prose, the -D property, the CLI's own line): each is
                // one --edition takes.
                Matcher d = DATED.matcher(line);
                while (d.find()) {
                    found.add(List.of("--edition", d.group()));
                }
            }
        }
        return found;
    }

    @Test
    void everyFlagValueTheReadmeShowsIsOneTheCliTakes() throws Exception {
        Set<List<String>> values = flagValues(docs());
        // The README shows at least these; if the extraction found none of a kind, it has stopped seeing them.
        for (String flag : new String[] {"--memory-model", "--edition", "--with", "--without"}) {
            assertTrue(values.stream().anyMatch(v -> v.get(0).equals(flag)), flag + " in " + values);
        }
        assertTrue(values.contains(List.of("--memory-model", "jmm")), values.toString());
        assertTrue(values.contains(List.of("--with", "processors=4")), values.toString());
        List<String> refused = new ArrayList<>();
        for (List<String> v : values) {
            Result r = cli(List.of(v.get(0), v.get(1), "examples.HelloWorld"));
            if (r.status() != 0) {
                refused.add(v + " -> " + r.status() + ": " + r.err().lines().findFirst().orElse(""));
            }
        }
        assertEquals(List.of(), refused);
    }

    /** The extraction is not vacuous: the value the README once had is refused. */
    @Test
    void aMemoryModelTheCliDoesNotKnowIsAUsageError() throws Exception {
        Set<List<String>> stale = flagValues(List.of(new Doc(Path.of("inline"), List.of("`--memory-model tso`"))));
        assertEquals(Set.of(List.of("--memory-model", "tso")), stale);
        Result r = cli(List.of("--memory-model", "tso", "examples.HelloWorld"));
        assertEquals(Cli.USAGE_ERROR, r.status(), r.toString());
    }

    /**
     * Each {@code java -jar ...cli.jar} invocation in a code block of the README or the command-line page, with real
     * arguments (not the synopsis, whose brackets mark optional parts), parses and runs: not a usage error. A class a
     * document declares in a {@code java} block is compiled as written and put on the invocation's {@code -cp}, as a
     * reader would have it; any other {@code -cp} is a path in the checkout, as written.
     */
    @Test
    void everyInvocationTheReadmeGivesParses(@TempDir Path dir) throws Exception {
        List<List<String>> invocations = new ArrayList<>();
        List<String> allLines = new ArrayList<>();
        for (Doc doc : docs()) {
            List<String> lines = doc.lines();
            allLines.addAll(lines);
            for (int i = 0; i < lines.size(); i++) {
                if (!lines.get(i).startsWith("java -jar ") || !lines.get(i).contains("-cli.jar")) {
                    continue;
                }
                StringBuilder cmd = new StringBuilder();
                for (; i < lines.size(); i++) {
                    String l = lines.get(i).strip();
                    boolean more = l.endsWith("\\");
                    cmd.append(more ? l.substring(0, l.length() - 1) : l).append(' ');
                    if (!more) {
                        break;
                    }
                }
                if (cmd.indexOf("[") >= 0) {
                    continue; // The synopsis: its values are checked one by one above.
                }
                List<String> words = new ArrayList<>(Arrays.asList(cmd.toString().trim().split("\\s+")));
                invocations.add(words.subList(3, words.size())); // After "java -jar X.jar".
            }
        }
        assertTrue(!invocations.isEmpty(), "no invocations found");
        Set<String> declared = new LinkedHashSet<>();
        Path classes = compile(allLines, invocations, dir, declared);
        for (List<String> argv : invocations) {
            int cp = argv.indexOf("-cp");
            assertTrue(cp >= 0 && cp + 1 < argv.size(), argv + ": the program's classes come in by -cp");
            boolean ours = argv.stream().anyMatch(w -> declared.stream().anyMatch(n -> w.endsWith("." + n)));
            argv.set(cp + 1, ours ? classes.toString() : root().resolve(argv.get(cp + 1)).toString());
            Result r = cli(argv);
            assertNotEquals(Cli.USAGE_ERROR, r.status(), argv + ": " + r);
        }
    }

    /** A block of the README: its fence, its text and the line its text starts on. */
    private record Block(String fence, String text, int line) {}

    private static List<Block> blocks(List<String> lines) {
        List<Block> out = new ArrayList<>();
        for (int i = 0; i < lines.size(); i++) {
            if (!lines.get(i).startsWith("```")) {
                continue;
            }
            String fence = lines.get(i).substring(3).trim();
            StringBuilder b = new StringBuilder();
            int start = i + 1;
            for (i++; i < lines.size() && !lines.get(i).startsWith("```"); i++) {
                b.append(lines.get(i)).append('\n');
            }
            out.add(new Block(fence, b.toString(), start));
        }
        return out;
    }

    private static final Pattern UNIT = Pattern.compile("(?m)^(public |final |abstract )*(class|record|interface|enum) \\w+");
    private static final Pattern PACKAGE = Pattern.compile("(?m)^package ([\\w.]+);");
    private static final Pattern TYPE = Pattern.compile("(?m)^(?:public |final |abstract )*(?:class|record|interface|enum) (\\w+)");

    /**
     * The README's {@code java} blocks that declare one of the invocations' main classes ({@code com.example.Counter}
     * here), compiled as written. Its JUnit example is compiled and run by {@code PublicReadmeTest}, in the module
     * that has JUnit.
     */
    private static Path compile(List<String> lines, List<List<String>> invocations, Path dir, Set<String> declared)
            throws Exception {
        Path src = dir.resolve("src");
        Path classes = dir.resolve("classes");
        Files.createDirectories(classes);
        List<String> files = new ArrayList<>();
        for (Block b : blocks(lines)) {
            if (!b.fence().equals("java") || !UNIT.matcher(b.text()).find()) {
                continue;
            }
            Matcher type = TYPE.matcher(b.text());
            assertTrue(type.find(), "README.md:" + b.line());
            String name = type.group(1);
            if (invocations.stream().noneMatch(argv -> argv.stream().anyMatch(w -> w.endsWith("." + name)))) {
                continue;
            }
            Matcher pkg = PACKAGE.matcher(b.text());
            Path file = src.resolve(
                    Path.of((pkg.find() ? pkg.group(1).replace('.', '/') + "/" : "") + name + ".java"));
            Files.createDirectories(file.getParent());
            Files.writeString(file, b.text());
            files.add(file.toString());
            declared.add(name);
        }
        if (files.isEmpty()) {
            return classes;
        }
        JavaCompiler javac = ToolProvider.getSystemJavaCompiler();
        assertTrue(javac != null, "no compiler: the README asks for a full JDK, and so does this test");
        List<String> args = new ArrayList<>(List.of(
                "-d", classes.toString(), "-cp", System.getProperty("java.class.path"), "-proc:none"));
        args.addAll(files);
        ByteArrayOutputStream err = new ByteArrayOutputStream();
        assertEquals(0, javac.run(null, err, err, args.toArray(String[]::new)), "the README's Java doesn't compile:\n" + err);
        return classes;
    }
}
