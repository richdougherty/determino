package nz.rd.determino.junit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;
import static org.junit.platform.engine.discovery.DiscoverySelectors.selectClass;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.PrintStream;
import java.lang.reflect.Method;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import javax.tools.JavaCompiler;
import javax.tools.ToolProvider;
import nz.rd.determino.Edition;
import nz.rd.determino.MemoryModel;
import nz.rd.determino.Scenario;
import nz.rd.determino.run.*;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.platform.engine.TestExecutionResult;
import org.junit.platform.testkit.engine.EngineTestKit;
import org.junit.platform.testkit.engine.Event;
import org.junit.platform.testkit.engine.Events;

/**
 * The README's code blocks, read from the README itself and run as a reader would run them: the Java blocks
 * compiled as written, the JUnit example run through JUnit, the statements run with their output captured, and the
 * command line run with its arguments. The output each {@code text} block shows must be what its code prints (a line
 * {@code ...} stands for any lines), and each block must finish within a generous bound on today's cost. A change to
 * the API or to what an example prints fails here: change the README with it.
 *
 * <p>Fences: {@code java} is a compilation unit if it declares a class, else statements, run in a method of a class
 * in the package of the README's other classes, with {@code nz.rd.determino.*}, {@code nz.rd.determino.internal.engine.*} and
 * {@code java.util.*} imported. {@code text} is the output of the nearest runnable block above it. {@code sh} that
 * starts {@code java -jar} runs {@code nz.rd.determino.Cli} with the arguments after the jar ({@code -cp}'s value
 * replaced by the compiled classes); other {@code sh} blocks are build steps, not run. {@code xml} must name this
 * build's group and version.
 */
class PublicReadmeTest {
    /** Generous bounds, several times today's cost: a slowdown fails here, a slow machine doesn't. */
    private static final Duration FIRST_SEARCH = Duration.ofSeconds(5); // 0.6-0.7 s today (warm), the README says under a second

    private static final Duration PER_BLOCK = Duration.ofSeconds(60); // 5 s at most today (the JUnit example, with its checks)

    private static String edition;
    private static String model;

    /** As a reader has it: none of this build's own defaults (its edition and its sequential model). */
    @BeforeAll
    static void plain() {
        edition = System.getProperty(Edition.PROPERTY);
        model = System.getProperty(MemoryModel.PROPERTY);
        System.clearProperty(Edition.PROPERTY);
        System.clearProperty(MemoryModel.PROPERTY);
    }

    @AfterAll
    static void restore() {
        restore(Edition.PROPERTY, edition);
        restore(MemoryModel.PROPERTY, model);
    }

    private static void restore(String key, String value) {
        if (value == null) {
            System.clearProperty(key);
        } else {
            System.setProperty(key, value);
        }
    }

    record Block(String fence, String text, int line) {
        String where() {
            return "README.md:" + line;
        }

        boolean javaUnit() {
            return fence.equals("java") && UNIT.matcher(text).find();
        }
    }

    private static final Pattern UNIT = Pattern.compile("(?m)^(public |final |abstract )*(class|record|interface|enum) \\w+");
    private static final Pattern PACKAGE = Pattern.compile("(?m)^package ([\\w.]+);");
    private static final Pattern TYPE = Pattern.compile("(?m)^(?:public |final |abstract )*(?:class|record|interface|enum) (\\w+)");

    /** The README at the repository's root. */
    static Path readme() {
        List<Path> roots = new ArrayList<>();
        String root = System.getProperty("determino.root");
        if (root != null) {
            roots.add(Path.of(root));
        }
        for (Path p = Path.of("").toAbsolutePath(); p != null; p = p.getParent()) {
            roots.add(p);
        }
        return readme(roots);
    }

    /** The README of the first of {@code roots} that is a checkout. */
    static Path readme(List<Path> roots) {
        for (Path r : roots) {
            if (Files.isRegularFile(r.resolve("README.md")) && Files.isDirectory(r.resolve("determino-junit"))) {
                return r.resolve("README.md");
            }
        }
        throw new AssertionError("no README.md in " + roots);
    }

    static List<Block> blocks(String markdown) {
        List<Block> out = new ArrayList<>();
        String[] lines = markdown.split("\n", -1);
        for (int i = 0; i < lines.length; i++) {
            if (lines[i].startsWith("```")) {
                String fence = lines[i].substring(3).trim();
                int start = i + 1;
                StringBuilder b = new StringBuilder();
                for (i++; i < lines.length && !lines[i].startsWith("```"); i++) {
                    b.append(lines[i]).append('\n');
                }
                out.add(new Block(fence, b.toString(), start));
            }
        }
        return out;
    }

    @Test
    void everyCodeBlockRunsAndPrintsWhatTheReadmeShows(@TempDir Path dir) throws Exception {
        Path readme = readme();
        List<Block> blocks = blocks(Files.readString(readme));
        for (Block b : blocks) {
            assertTrue(
                    List.of("java", "text", "sh", "xml").contains(b.fence),
                    b.where() + ": a fence the test doesn't know: '" + b.fence + "' (java, text, sh or xml)");
        }
        Compiled compiled = compile(blocks, dir);
        Block pending = null; // the runnable block whose output the next text block shows
        String output = null;
        List<String> ran = new ArrayList<>();
        for (Block b : blocks) {
            long t = System.nanoTime();
            switch (b.fence) {
                case "java" -> {
                    if (b.javaUnit()) {
                        String type = compiled.types.get(b);
                        if (b.text.contains("@DeterminoTest")) {
                            output = junitExample(compiled, type, b);
                            pending = b;
                        } else {
                            pending = null; // a program the blocks after it run
                        }
                    } else {
                        output = statements(compiled, compiled.types.get(b), b);
                        pending = b;
                    }
                }
                case "sh" -> {
                    if (b.text.startsWith("java -jar ")) {
                        output = cli(compiled, b);
                        pending = b;
                    } else {
                        assertTrue(b.text.startsWith("mvn "), b.where() + ": a shell block that is neither java -jar nor mvn");
                        pending = null;
                    }
                }
                case "xml" -> {
                    checkCoordinates(b);
                    pending = null;
                }
                case "text" -> {
                    if (pending == null) {
                        fail(b.where() + ": a text block with no runnable block above it to give its output");
                    }
                    assertMatches(b, output);
                    ran.add(pending.where());
                    pending = null;
                }
                default -> throw new AssertionError(b.fence);
            }
            Duration took = Duration.ofNanos(System.nanoTime() - t);
            assertTrue(took.compareTo(PER_BLOCK) < 0, b.where() + " took " + took + ", over " + PER_BLOCK);
        }
        // The README shows one example with its output; the guide has the rest. At least that one is checked: if none
        // is, the extraction has stopped seeing them.
        assertTrue(ran.size() >= 1, "no block with its output checked: " + ran);
    }

    // ---- compiling ----

    record Compiled(Map<Block, String> types, ClassLoader loader, String pkg) {}

    private static Compiled compile(List<Block> blocks, Path dir) throws IOException {
        String pkg = null;
        for (Block b : blocks) {
            Matcher m = PACKAGE.matcher(b.text);
            if (b.javaUnit() && m.find()) {
                assertTrue(pkg == null || pkg.equals(m.group(1)), b.where() + ": the README's classes are in one package");
                pkg = m.group(1);
            }
        }
        Path src = dir.resolve("src");
        Map<Block, String> types = new LinkedHashMap<>();
        List<String> files = new ArrayList<>();
        int n = 0;
        for (Block b : blocks) {
            if (!b.fence.equals("java")) {
                continue;
            }
            String text;
            String type;
            if (b.javaUnit()) {
                Matcher m = TYPE.matcher(b.text);
                assertTrue(m.find(), b.where());
                type = m.group(1);
                text = b.text; // as written: line numbers in what it prints are the README's own
            } else {
                type = "ReadmeStatements" + ++n;
                text = (pkg == null ? "" : "package " + pkg + ";\n")
                        + "import nz.rd.determino.*;\nimport nz.rd.determino.internal.engine.*;\nimport java.util.*;\n"
                        + "public class " + type + " {\n    public static void run() throws Exception {\n"
                        + b.text.indent(8) + "    }\n}\n";
            }
            Path file = src.resolve(type + ".java");
            Files.createDirectories(file.getParent());
            assertTrue(!Files.exists(file), b.where() + ": a second class named " + type);
            Files.writeString(file, text);
            files.add(file.toString());
            types.put(b, (pkg == null ? "" : pkg + ".") + type);
        }
        Path classes = dir.resolve("classes");
        Files.createDirectories(classes);
        JavaCompiler javac = ToolProvider.getSystemJavaCompiler();
        assertTrue(javac != null, "no compiler: the README asks for a full JDK, and so does this test");
        List<String> args = new ArrayList<>(List.of(
                "-d", classes.toString(), "-cp", System.getProperty("java.class.path"), "-g", "-proc:none"));
        args.addAll(files);
        ByteArrayOutputStream err = new ByteArrayOutputStream();
        int status = javac.run(null, err, err, args.toArray(new String[0]));
        assertEquals(0, status, "the README's Java doesn't compile:\n" + err.toString(StandardCharsets.UTF_8));
        ClassLoader loader = new URLClassLoader(
                new URL[] {classes.toUri().toURL()}, PublicReadmeTest.class.getClassLoader());
        return new Compiled(types, loader, pkg);
    }

    // ---- running ----

    /** The JUnit example, through JUnit: its failure message. Also the claims the README makes of it. */
    private static String junitExample(Compiled compiled, String type, Block b) throws Exception {
        Class<?> c = Class.forName(type, true, compiled.loader);
        String message = junitFailure(c, b);

        Method m = Arrays.stream(c.getDeclaredMethods())
                .filter(x -> x.isAnnotationPresent(DeterminoTest.class))
                .findFirst()
                .orElseThrow();
        Scenario s = DeterminoExtension.scenario(m, c);
        // The first search is quick: the README says about half a second.
        SearchResult r = s.explore(2, Reduction.NEEDED_DEPARTURES);
        assertTrue(r.complete(), r.summary());
        assertTrue(r.elapsed().compareTo(FIRST_SEARCH) < 0, b.where() + ": the first search took " + r.elapsed());
        // The schedule printed replays the failure, every time.
        String schedule = message.substring(message.indexOf("determino schedule"), message.indexOf("\"\"\")")).replaceAll("(?m)^ {8}", "");
        for (int i = 0; i < 2; i++) {
            AssertionError again = org.junit.jupiter.api.Assertions.assertThrows(
                    AssertionError.class, () -> Determino.check(s, Determino.Runs.replay(schedule)));
            assertTrue(again.getMessage().contains("expected: <2> but was: <1>"), again.getMessage());
        }
        return message;
    }

    /** The failure of a class's one test, run through JUnit. */
    private static String junitFailure(Class<?> c, Block b) {
        Events events = EngineTestKit.engine("junit-jupiter").selectors(selectClass(c)).execute().testEvents();
        assertEquals(1, events.finished().count(), b.where() + ": one test ran");
        Optional<Throwable> failure = events.finished().stream()
                .map(Event::getPayload)
                .flatMap(Optional::stream)
                .map(p -> (TestExecutionResult) p)
                .findFirst()
                .flatMap(TestExecutionResult::getThrowable);
        assertTrue(failure.isPresent(), b.where() + ": the example is meant to fail");
        return failure.get().getMessage();
    }

    /** The fix that docs/start.md gives: the test passes, and with the search the page puts on it. */
    @Test
    void theStartPagesTestPassesWithItsFix(@TempDir Path dir) throws Exception {
        List<Block> start = startPage();
        Block example = start.stream().filter(Block::javaUnit).findFirst().orElseThrow();
        String book = only(start, "        boolean book(").text;
        String search = only(start, "    @DeterminoTest(explore = 2)").text;
        assertTrue(book.contains("putIfAbsent"), book);
        int from = example.text.indexOf("        boolean book(");
        int to = example.text.indexOf("        }\n    }\n", from) + "        }\n".length();
        assertTrue(from > 0 && to > from, example.text);
        String text = example.text.substring(0, from) + book + example.text.substring(to);
        for (String annotation : List.of("    @DeterminoTest\n", search)) {
            passes(text.replace("    @DeterminoTest\n", annotation), example.line, dir.resolve("" + annotation.length()));
        }
    }

    /** docs/start.md's test prints what the page shows; so does its replay, by the annotation that the first printed. */
    @Test
    void theStartPagesTestAndItsReplayFailAsItShows(@TempDir Path dir) throws Exception {
        List<Block> start = startPage();
        Block example = start.stream().filter(Block::javaUnit).findFirst().orElseThrow();
        Block output = only(start, "Ran the usual schedule");
        String printed = output.text;
        Compiled found = compile(List.of(example), dir.resolve("found"));
        assertMatches(output, junitFailure(Class.forName(found.types.get(example), true, found.loader), example));
        String replay = only(start, "    @DeterminoTest(replay").text;
        assertTrue(printed.endsWith(replay), printed + "\nis not what the page replays:\n" + replay);
        String page = Files.readString(readme().resolveSibling("docs").resolve("start.md"));
        page.lines().filter(l -> l.contains("t.0#")).forEach(l -> assertTrue(printed.contains(l.strip()), l));

        Block again = new Block("java", example.text.replace("    @DeterminoTest\n", replay), example.line);
        Compiled compiled = compile(List.of(again), dir.resolve("again"));
        String shown = only(start, "Replayed the schedule").text;
        String message = junitFailure(Class.forName(compiled.types.get(again), true, compiled.loader), again);
        assertTrue(message.startsWith(shown), message + "\ndoes not start as the page shows:\n" + shown);
    }

    /** docs/guide.md: the account that forgets to sync loses the deposit that it said it stored. */
    @Test
    void theGuidesAccountFailsWithoutItsSync(@TempDir Path dir) throws Exception {
        Block account = blocks(Files.readString(readme().resolveSibling("docs").resolve("guide.md"))).stream()
                .filter(b -> b.text.contains("class AccountTest"))
                .findFirst()
                .orElseThrow();
        String sync = "                    log.force(true);\n";
        assertTrue(account.text.contains(sync), account.text);
        Block unsynced = new Block("java", "package com.example;\n" + account.text.replace(sync, ""), account.line);
        Compiled compiled = compile(List.of(unsynced), dir);
        String message = junitFailure(Class.forName(compiled.types.get(unsynced), true, compiled.loader), unsynced);
        assertTrue(message.contains("expected: <100> but was: <>"), message);
    }

    /** docs/guide.md's table of how a search grows: the runs that such a test makes. */
    @Test
    void theGuidesTableOfRunsIsWhatASearchMakes(@TempDir Path dir) throws Exception {
        String guide = Files.readString(readme().resolveSibling("docs").resolve("guide.md"));
        Matcher row = Pattern.compile("(?m)^\\| (\\d+) \\| ([\\d,]+) \\|$").matcher(guide);
        int rows = 0;
        while (row.find()) {
            String n = row.group(1);
            Block test = new Block("java", """
                    package com.example;
                    class Add%1$sTest {
                        int count;
                        @nz.rd.determino.junit.DeterminoTest(explore = 2)
                        void add() throws InterruptedException {
                            Runnable work = () -> {
                                for (int i = 0; i < %1$s; i++) {
                                    count++;
                                }
                            };
                            Thread a = new Thread(work);
                            Thread b = new Thread(work);
                            a.start();
                            b.start();
                            a.join();
                            b.join();
                            org.junit.jupiter.api.Assertions.assertEquals(2 * %1$s, count);
                        }
                    }
                    """.formatted(n), 1);
            Compiled compiled = compile(List.of(test), dir.resolve(n));
            String message = junitFailure(Class.forName(compiled.types.get(test), true, compiled.loader), test);
            String runs = row.group(2).replace(",", "") + " runs";
            assertTrue(message.lines().findFirst().orElse("").contains(": " + runs), n + ": " + runs + " but " + message);
            rows++;
        }
        assertEquals(4, rows, guide);
    }

    /** docs/memory.md's table of where the volatile goes: each cell is a run of the page's test, changed so. */
    @Test
    void theMemoryPagesTableOfTheVolatileIsWhatItsTestDoes(@TempDir Path dir) throws Exception {
        String page = Files.readString(readme().resolveSibling("docs").resolve("memory.md"));
        String test = blocks(page).stream().filter(Block::javaUnit).findFirst().orElseThrow().text;
        String plain = test.replace("volatile int data", "int data");
        assertTrue(!plain.equals(test) && test.contains("    boolean ready;"), test);
        Map<String, String> rows = Map.of(
                "neither", plain,
                "`data`", test,
                "`ready`", plain.replace("    boolean ready;", "    volatile boolean ready;"));
        List<String> models = List.of("SEQUENTIAL", "X86_64", "ARM64", "JMM");
        for (String row : rows.keySet()) {
            Matcher cells = Pattern.compile("(?m)^\\| " + row + " \\| (\\w+) \\| (\\w+) \\| (\\w+) \\| (\\w+) \\|$").matcher(page);
            assertTrue(cells.find(), row);
            for (int i = 0; i < models.size(); i++) {
                String text = rows.get(row).replace("MemoryModel.SEQUENTIAL", "MemoryModel." + models.get(i));
                if (cells.group(i + 1).equals("passes")) {
                    passes(text, 1, dir.resolve(row + i));
                    continue;
                }
                assertEquals("fails", cells.group(i + 1));
                Block b = new Block("java", text, 1);
                Compiled compiled = compile(List.of(b), dir.resolve(row + i));
                String message = junitFailure(Class.forName(compiled.types.get(b), true, compiled.loader), b);
                assertTrue(message.contains("expected: <42> but was: <0>"), message);
                if (row.equals("`data`") && models.get(i).equals("X86_64")) {
                    Block shown = blocks(page).stream().filter(x -> x.fence.equals("text")).findFirst().orElseThrow();
                    assertTrue(message.contains(shown.text.strip()), message);
                }
            }
        }
    }

    private static List<Block> startPage() throws IOException {
        return blocks(Files.readString(readme().resolveSibling("docs").resolve("start.md")));
    }

    private static Block only(List<Block> blocks, String text) {
        List<Block> found = blocks.stream().filter(b -> !b.javaUnit() && b.text.startsWith(text)).toList();
        assertEquals(1, found.size(), text);
        return found.get(0);
    }

    private static void passes(String java, int line, Path dir) throws Exception {
        Block fixed = new Block("java", java, line);
        Compiled compiled = compile(List.of(fixed), dir);
        Class<?> c = Class.forName(compiled.types.get(fixed), true, compiled.loader);
        Events events = EngineTestKit.engine("junit-jupiter").selectors(selectClass(c)).execute().testEvents();
        assertEquals(1, events.succeeded().count(), events.failed().stream().map(Object::toString).toList().toString());
    }

    /** Statements: their standard output. */
    private static String statements(Compiled compiled, String type, Block b) throws Exception {
        Class<?> c = Class.forName(type, true, compiled.loader);
        PrintStream before = System.out;
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        System.setOut(new PrintStream(out, true, StandardCharsets.UTF_8));
        try {
            c.getMethod("run").invoke(null);
        } finally {
            System.setOut(before);
        }
        return out.toString(StandardCharsets.UTF_8);
    }

    /** {@code java -jar ...-cli.jar ARGS}: {@code Cli} with those arguments, the classes compiled here on its -cp. */
    private static String cli(Compiled compiled, Block b) throws Exception {
        List<String> words = new ArrayList<>(Arrays.asList(b.text.replace("\\\n", " ").trim().split("\\s+")));
        assertEquals(List.of("java", "-jar"), words.subList(0, 2), b.where());
        assertTrue(words.get(2).matches("determino-core-[\\w.-]+-cli\\.jar"), b.where() + ": " + words.get(2));
        assertTrue(words.get(2).contains(projectVersion()), b.where() + ": not this version's jar: " + words.get(2));
        List<String> args = new ArrayList<>(words.subList(3, words.size()));
        int cp = args.indexOf("-cp");
        assertTrue(cp >= 0, b.where() + ": the README's classes come in by -cp");
        URL classes = ((URLClassLoader) compiled.loader).getURLs()[0];
        args.set(cp + 1, Path.of(classes.toURI()).toString());
        Class<?> cli = Class.forName("nz.rd.determino.Cli");
        Method run = cli.getDeclaredMethod("run", String[].class, PrintStream.class, PrintStream.class);
        run.setAccessible(true);
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        PrintStream ps = new PrintStream(out, true, StandardCharsets.UTF_8);
        run.invoke(null, args.toArray(new String[0]), ps, ps);
        return out.toString(StandardCharsets.UTF_8);
    }

    private static void checkCoordinates(Block b) {
        Matcher m = Pattern.compile("<groupId>([^<]+)</groupId>\\s*<artifactId>([^<]+)</artifactId>\\s*<version>([^<]+)</version>")
                .matcher(b.text);
        while (m.find()) {
            if (m.group(1).equals("nz.rd.determino")) {
                assertEquals(projectVersion(), m.group(3), b.where() + ": the version");
                assertTrue(
                        Files.isDirectory(readme().getParent().resolve(m.group(2)))
                                || Files.isDirectory(Path.of(System.getProperty("determino.root", ".")).resolve(m.group(2))),
                        b.where() + ": no module " + m.group(2));
            }
        }
    }

    /** This build's version, from the root pom. */
    static String projectVersion() {
        try {
            Path root = Path.of(System.getProperty("determino.root", Path.of("").toAbsolutePath().getParent().toString()));
            String pom = Files.readString(root.resolve("pom.xml"));
            Matcher m = Pattern.compile("<artifactId>determino-parent</artifactId>\\s*<version>([^<]+)</version>").matcher(pom);
            assertTrue(m.find(), "no version in " + root.resolve("pom.xml"));
            return m.group(1);
        } catch (IOException e) {
            throw new AssertionError(e);
        }
    }

    // ---- comparing ----

    /** {@code actual} is what the block shows, where a line {@code ...} stands for any lines (none included). */
    static void assertMatches(Block expected, String actual) {
        List<String> want = lines(expected.text);
        List<String> got = lines(actual);
        if (!matches(want, 0, got, 0)) {
            fail(expected.where() + ": the README shows\n" + expected.text + "\nbut the code prints\n" + actual);
        }
    }

    private static List<String> lines(String s) {
        List<String> out = new ArrayList<>();
        for (String l : s.split("\n", -1)) {
            out.add(l.stripTrailing());
        }
        while (!out.isEmpty() && out.get(out.size() - 1).isEmpty()) {
            out.remove(out.size() - 1);
        }
        return out;
    }

    private static boolean matches(List<String> want, int i, List<String> got, int j) {
        if (i == want.size()) {
            return j == got.size();
        }
        if (want.get(i).trim().equals("...")) {
            for (int k = j; k <= got.size(); k++) {
                if (matches(want, i + 1, got, k)) {
                    return true;
                }
            }
            return false;
        }
        return j < got.size() && want.get(i).equals(got.get(j)) && matches(want, i + 1, got, j + 1);
    }

    /** The comparison itself: a {@code ...} line stands for any lines, and nothing else is loose. */
    @Test
    void anEllipsisLineStandsForAnyLinesAndNothingElseIsLoose() {
        Block shown = new Block("text", "a\n...\nd\n", 1);
        assertMatches(shown, "a\nd\n");
        assertMatches(shown, "a\nb\nc\nd\n");
        org.junit.jupiter.api.Assertions.assertThrows(AssertionError.class, () -> assertMatches(shown, "a\nb\n"));
        org.junit.jupiter.api.Assertions.assertThrows(
                AssertionError.class, () -> assertMatches(new Block("text", "a\n", 1), "a\nb\n"));
        org.junit.jupiter.api.Assertions.assertThrows(
                AssertionError.class, () -> assertMatches(new Block("text", "a b\n", 1), "a  b\n"));
    }

    /** From a module's directory, whose own README isn't the one. */
    @Test
    void theReadmeIsFoundFromAModule(@TempDir Path dir) throws IOException {
        Path checkout = dir.resolve("checkout");
        Files.createDirectories(checkout.resolve("determino-junit"));
        Files.writeString(checkout.resolve("README.md"), "the README");
        Files.writeString(checkout.resolve("determino-junit/README.md"), "the module's");
        assertEquals(checkout.resolve("README.md"), readme(List.of(checkout.resolve("determino-junit"), checkout)));
        assertTrue(Files.readString(readme()).startsWith("# determino\n"), readme().toString());
    }

}
