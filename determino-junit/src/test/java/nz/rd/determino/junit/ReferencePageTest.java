package nz.rd.determino.junit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.reflect.Method;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import nz.rd.determino.Edition;
import nz.rd.determino.Fault;
import nz.rd.determino.MemoryModel;
import nz.rd.determino.Option;
import nz.rd.determino.Scenario;
import org.junit.jupiter.api.Test;

/** docs/reference.md names what there is: every attribute of the annotations, and no option or method that isn't there. */
class ReferencePageTest {
    private static String section(String heading) throws Exception {
        Path docs = Files.isDirectory(Path.of("docs")) ? Path.of("docs") : Path.of("..", "docs");
        String page = Files.readString(docs.resolve("reference.md"));
        int from = page.indexOf("\n## " + heading + "\n");
        assertTrue(from >= 0, heading);
        int to = page.indexOf("\n## ", from + 1);
        return page.substring(from, to < 0 ? page.length() : to);
    }

    /** What the first cells of the section's tables have in backquotes. */
    private static List<String> named(String section) {
        List<String> names = new ArrayList<>();
        Matcher row = Pattern.compile("(?m)^\\|([^|]*)\\|").matcher(section);
        while (row.find()) {
            Matcher name = Pattern.compile("`([^`]+)`").matcher(row.group(1));
            while (name.find()) {
                names.add(name.group(1));
            }
        }
        return names;
    }

    private static Set<String> attributes(Class<?> annotation) {
        return Arrays.stream(annotation.getDeclaredMethods()).map(Method::getName).collect(Collectors.toCollection(TreeSet::new));
    }

    @Test
    void theAnnotationsAttributesAreAllListed() throws Exception {
        String section = section("Annotations");
        int either = section.indexOf("**What a run is like**");
        Set<String> onBoth = new TreeSet<>(named(section.substring(either)));
        Set<String> onTheTest = new TreeSet<>(named(section.substring(0, either)));
        assertEquals(attributes(DeterminoSettings.class), onBoth);
        onTheTest.addAll(onBoth);
        assertEquals(attributes(DeterminoTest.class), onTheTest);
        for (Fault f : Fault.values()) {
            assertTrue(section.contains("`" + f + "`"), f.name());
        }
        for (MemoryModel m : MemoryModel.values()) {
            assertTrue(section.contains("`" + m + "`"), m.name());
        }
    }

    @Test
    void theOptionsAreRulesThatAScenarioTakes() throws Exception {
        List<String> rules = named(section("Options by name"));
        assertTrue(rules.size() > 10, rules.toString());
        for (String rule : rules) {
            Option.with(Scenario.of(ReferencePageTest.class, "nothing"), rule);
        }
    }

    public static void nothing() {}

    @Test
    void theMethodsAreScenarios() throws Exception {
        List<String> methods = named(section("The world of a run"));
        assertTrue(methods.size() > 10, methods.toString());
        for (String method : methods) {
            String name = method.substring(0, method.indexOf('('));
            String inside = method.substring(name.length() + 1, method.length() - 1);
            int parameters = inside.isEmpty() ? 0 : inside.split(",").length;
            assertTrue(
                    Arrays.stream(Scenario.class.getMethods())
                            .anyMatch(m -> m.getName().equals(name) && (m.getParameterCount() == parameters || m.isVarArgs())),
                    method);
        }
    }

    /** What the table says is "in the typical edition" is, and what it doesn't say so of isn't. */
    @Test
    void theOptionsOfTheTypicalEditionAreSaidToBe() throws Exception {
        Matcher row = Pattern.compile("(?m)^\\| `([a-zA-Z]+)` \\| (.*) \\|$").matcher(section("Options by name"));
        Set<String> typical = Edition.E2026_12_TYPICAL.options(MemoryModel.X86_64).stream().map(Option::text).collect(Collectors.toSet());
        int rows = 0;
        while (row.find()) {
            rows++;
            assertEquals(row.group(2).contains("In the typical edition"), typical.contains(row.group(1)), row.group(1) + " " + typical);
        }
        assertTrue(rows > 8, rows + " rows");
    }
}
