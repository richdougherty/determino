package nz.rd.determino;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.lang.reflect.Type;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.TreeSet;
import java.util.stream.Stream;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/** What {@code nz.rd.determino} shows its user: no type of determino's own, which may change in any release. */
class PublicTypesTest {
    /** Before, Script was a Listener and a Steering of the engine's, with their methods among its own. */
    @Test
    @Tag("reproducer")
    void noPublicSignatureNamesAnInternalType() throws Exception {
        TreeSet<String> found = new TreeSet<>();
        int seen = 0;
        Path classes = Path.of(Scenario.class.getProtectionDomain().getCodeSource().getLocation().toURI())
                .resolve("nz/rd/determino");
        try (Stream<Path> files = Files.list(classes)) {
            for (Path f : (Iterable<Path>) files::iterator) {
                String name = f.getFileName().toString();
                if (!name.endsWith(".class") || name.equals("package-info.class")) {
                    continue;
                }
                Class<?> c = Class.forName("nz.rd.determino." + name.substring(0, name.length() - 6), false, getClass().getClassLoader());
                if (isPublic(c)) {
                    seen++;
                    named(c, found);
                }
            }
        }
        assertTrue(seen > 20, seen + " public types");
        assertEquals(List.of(), List.copyOf(found));
    }

    private static boolean isPublic(Class<?> c) {
        return Modifier.isPublic(c.getModifiers()) && (c.getEnclosingClass() == null || isPublic(c.getEnclosingClass()));
    }

    private static void named(Class<?> c, TreeSet<String> found) {
        note(c.getName(), c.getGenericSuperclass(), found);
        for (Type i : c.getGenericInterfaces()) {
            note(c.getName(), i, found);
        }
        for (Field f : c.getFields()) {
            note(c.getName() + "." + f.getName(), f.getGenericType(), found);
        }
        for (Method m : c.getMethods()) {
            if (!m.isSynthetic()) {
                note(c.getName() + "." + m.getName(), m.getGenericReturnType(), found);
                for (Type p : m.getGenericParameterTypes()) {
                    note(c.getName() + "." + m.getName(), p, found);
                }
            }
        }
        for (Constructor<?> k : c.getConstructors()) {
            for (Type p : k.getGenericParameterTypes()) {
                note(c.getName(), p, found);
            }
        }
    }

    private static void note(String where, Type type, TreeSet<String> found) {
        if (type != null && type.getTypeName().contains("nz.rd.determino.internal.")) {
            found.add(where + ": " + type.getTypeName());
        }
    }
}
