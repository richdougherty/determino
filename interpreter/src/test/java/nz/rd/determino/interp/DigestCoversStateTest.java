package nz.rd.determino.interp;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.io.InputStream;
import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;

/**
 * A search by states seen (vm.SeenStates) loses outcomes, and says nothing, if a field that can change during a run and
 * can matter later is not told to the digest. So every field of the machine and its layers is on a list with what is
 * true of it, {@code src/test/resources/digest-fields.txt}, and a field that is not there fails this test until
 * somebody has thought about it. A line is {@code Class.field  verdict  reason}, the class by its name below
 * {@code nz.rd.determino.interp}; the verdict is
 * <ul>
 * <li>{@code told}: the digest is given it, or something else from which it follows; the reason says where;
 * <li>{@code fixed}: it does not change while a program runs;
 * <li>{@code harmless}: it may change, and neither the program nor a later step can come out differently for it.
 * </ul>
 * The test holds the list against the fields there are. Whether a verdict is right it cannot tell.
 */
class DigestCoversStateTest {
    private static final Path CLASSES = Path.of("target/classes");
    private static final String BASE = "nz.rd.determino.interp.";
    private static final List<String> PACKAGES = List.of("vm", "cpu", "jit", "gc", "os", "sched");

    @Test
    void everyFieldIsOnTheList() throws Exception {
        Set<String> listed = new TreeSet<>();
        List<String> wrong = new ArrayList<>();
        for (String line : lines()) {
            String[] words = line.split("\\s+", 3);
            if (words.length < 3 || !Set.of("told", "fixed", "harmless").contains(words[1])) {
                wrong.add("not \"Class.field told|fixed|harmless reason\": " + line);
            } else if (!listed.add(words[0])) {
                wrong.add("listed twice: " + words[0]);
            }
        }
        Set<String> there = fields();
        for (String f : there) {
            if (!listed.contains(f)) {
                wrong.add("not on the list: " + f + " (can it change during a run, and matter later? then tell it to the digest)");
            }
        }
        for (String f : listed) {
            if (!there.contains(f)) {
                wrong.add("on the list, and no such field: " + f);
            }
        }
        assertEquals("", String.join("\n", wrong));
    }

    private static List<String> lines() throws Exception {
        try (InputStream in = DigestCoversStateTest.class.getResourceAsStream("/digest-fields.txt")) {
            return new String(in.readAllBytes(), StandardCharsets.UTF_8).lines().filter(l -> !l.isBlank() && !l.startsWith("#")).toList();
        }
    }

    /** Every field of the layers' classes that could hold something of a run's. */
    private static Set<String> fields() throws Exception {
        Set<String> out = new TreeSet<>();
        for (Class<?> c : classes()) {
            for (Field f : c.getDeclaredFields()) {
                if (!f.isSynthetic() && !f.isEnumConstant() && (!Modifier.isStatic(f.getModifiers()) || couldChange(f))) {
                    out.add(c.getName().substring(c.getName().startsWith(BASE) ? BASE.length() : 0) + "." + f.getName());
                }
            }
        }
        return out;
    }

    /** A static field that can be set, or whose value is a thing that can be changed. */
    private static boolean couldChange(Field f) {
        Class<?> t = f.getType();
        return !Modifier.isFinal(f.getModifiers()) || t.isArray() || Collection.class.isAssignableFrom(t) || Map.class.isAssignableFrom(t);
    }

    private static List<Class<?>> classes() throws Exception {
        List<Class<?>> out = new ArrayList<>(List.of(World.class));
        try (Stream<Path> files = Files.walk(CLASSES)) {
            for (Path p : files.filter(f -> f.toString().endsWith(".class")).sorted().toList()) {
                String name = CLASSES.relativize(p).toString().replace(p.getFileSystem().getSeparator(), ".").replaceAll("\\.class$", "");
                boolean guest = name.startsWith("nz.rd.determino.guest.");
                if (guest || PACKAGES.stream().anyMatch(k -> name.startsWith(BASE + k + "."))) {
                    out.add(Class.forName(name, false, DigestCoversStateTest.class.getClassLoader()));
                }
            }
        }
        return out;
    }
}
