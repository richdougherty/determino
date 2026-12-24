package nz.rd.determino.internal.engine;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

/** {@link SystemProperties}: every {@code -Ddetermino.*} property read one way, a value it doesn't take refused. */
class SystemPropertiesTest {
    private static final String NAME = "determino.systemPropertiesTest";

    @AfterEach
    void clear() {
        System.clearProperty(NAME);
    }

    @Test
    void anUnsetFlagIsItsDefault() {
        assertTrue(SystemProperties.flag(NAME, true));
        assertFalse(SystemProperties.flag(NAME, false));
    }

    @Test
    void aFlagIsTrueOrFalseInAnyCase() {
        System.setProperty(NAME, " FALSE ");
        assertFalse(SystemProperties.flag(NAME, true));
        System.setProperty(NAME, "True");
        assertTrue(SystemProperties.flag(NAME, false));
    }

    /** {@code -Ddetermino.reuseClasses=yes} used to turn reuse off ({@code Boolean.parseBoolean}): now it is refused. */
    @Test
    void anyOtherValueOfAFlagIsRefusedNamingIt() {
        for (String value : new String[] {"yes", "on", "1", ""}) {
            System.setProperty(NAME, value);
            IllegalArgumentException e =
                    assertThrows(IllegalArgumentException.class, () -> SystemProperties.flag(NAME, true), value);
            assertEquals("-D" + NAME + "=" + value + ": takes true or false", e.getMessage());
        }
    }

    @Test
    void aChoiceIsOneOfItsWordsInAnyCaseAndNothingElse() {
        assertEquals("default", SystemProperties.choice(NAME, "default", "off", "default", "strict"));
        System.setProperty(NAME, "STRICT");
        assertEquals("strict", SystemProperties.choice(NAME, "default", "off", "default", "strict"));
        System.setProperty(NAME, "sometimes");
        assertEquals(
                "-D" + NAME + "=sometimes: takes one of off, default, strict",
                assertThrows(
                                IllegalArgumentException.class,
                                () -> SystemProperties.choice(NAME, "default", "off", "default", "strict"))
                        .getMessage());
    }

    @Test
    void aNumberIsAWholeNumberAndNothingElse() {
        assertEquals(5000, SystemProperties.number(NAME, 5000));
        System.setProperty(NAME, " 12 ");
        assertEquals(12, SystemProperties.number(NAME, 5000));
        System.setProperty(NAME, "soon");
        assertEquals(
                "-D" + NAME + "=soon: takes a whole number",
                assertThrows(IllegalArgumentException.class, () -> SystemProperties.number(NAME, 5000)).getMessage());
    }

    @Test
    void textIsTrimmedAndBlankIsUnset() {
        assertEquals(null, SystemProperties.text(NAME));
        System.setProperty(NAME, "  ");
        assertEquals(null, SystemProperties.text(NAME));
        System.setProperty(NAME, " arm64 ");
        assertEquals("arm64", SystemProperties.text(NAME));
    }

    /** Every name is public (listed), or under {@code determino.debug.} or {@code determino.internal.}; none twice. */
    @Test
    void everyNameIsInOneOfTheThreeNamespaces() throws IllegalAccessException {
        Set<String> seen = new HashSet<>();
        for (Field f : SystemProperties.class.getFields()) {
            if (!Modifier.isStatic(f.getModifiers()) || f.getType() != String.class) {
                continue;
            }
            String name = (String) f.get(null);
            assertTrue(seen.add(name), name + " twice");
            boolean listed = SystemProperties.PUBLIC.contains(name);
            boolean debug = name.startsWith("determino.debug.");
            boolean internal = name.startsWith("determino.internal.");
            assertTrue(name.startsWith("determino."), name);
            assertEquals(1, (listed ? 1 : 0) + (debug ? 1 : 0) + (internal ? 1 : 0), name + ": in one namespace");
            assertEquals(f.getName().startsWith("DEBUG_"), debug, f.getName());
            assertEquals(f.getName().startsWith("INTERNAL_"), internal, f.getName());
        }
        assertTrue(seen.containsAll(SystemProperties.PUBLIC));
    }

    /**
     * No main code but {@link SystemProperties} names a {@code determino.} property: a string literal that starts
     * {@code "determino.} is one, but for the class-name prefixes {@code determino.surrogate.} and
     * {@code determino.replace.}.
     */
    @Test
    void noOtherMainCodeNamesAProperty() throws IOException {
        Path root = Path.of("..").toAbsolutePath().normalize();
        Pattern literal = Pattern.compile("\"determino\\.(?!surrogate\\.|replace\\.)[a-zA-Z]");
        List<Path> sources = new ArrayList<>();
        for (String parent : new String[] {".", "private"}) {
            Path dir = root.resolve(parent);
            if (!Files.isDirectory(dir)) {
                continue;
            }
            try (Stream<Path> modules = Files.list(dir)) {
                for (Path m : modules.filter(p -> p.getFileName().toString().startsWith("determino-")).toList()) {
                    Path main = m.resolve("src/main/java");
                    if (Files.isDirectory(main)) {
                        try (Stream<Path> files = Files.walk(main)) {
                            files.filter(p -> p.toString().endsWith(".java")).forEach(sources::add);
                        }
                    }
                }
            }
        }
        assertTrue(sources.size() > 100, "found the sources from " + root);
        List<String> found = new ArrayList<>();
        for (Path p : sources) {
            if (p.getFileName().toString().equals("SystemProperties.java")) {
                continue;
            }
            List<String> lines = Files.readAllLines(p);
            for (int i = 0; i < lines.size(); i++) {
                Matcher m = literal.matcher(lines.get(i));
                if (m.find()) {
                    found.add(root.relativize(p) + ":" + (i + 1) + ": " + lines.get(i).trim());
                }
            }
        }
        assertEquals(List.of(), found, "name the property with a SystemProperties constant");
    }
}
