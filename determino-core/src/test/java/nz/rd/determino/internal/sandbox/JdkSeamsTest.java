package nz.rd.determino.internal.sandbox;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.io.IOException;
import java.io.InputStream;
import java.lang.module.ModuleDescriptor;
import java.lang.reflect.Field;
import java.lang.reflect.Member;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.OptionalDouble;
import java.util.OptionalInt;
import java.util.OptionalLong;
import java.util.Set;
import java.util.TreeSet;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.objectweb.asm.Type;

/**
 * The seams of java.util inside (the default): every public member of java.base's classes
 * outside the group whose type names one of the group's, and every such class that implements one of the group's
 * interfaces. jdk-seams.txt lists them with what {@link Seams} does there, for each JDK it was written on; this
 * test fails when the running JDK has one it doesn't list (a new JDK, or a change to the group). Write it again with {@code -Ddetermino.seams.record=true} and review
 * the diff.
 *
 * <p>Kinds: {@code crosses}, each value of the group's in it is converted ({@link SeamsRt}: an interface, an enum, an
 * Optional); {@code class}, it names a class of the group's that isn't one of those, which doesn't cross (an
 * IllegalArgumentException where a value is passed); {@code array}, it names an array of one, which isn't converted
 * (a NoSuchMethodError or NoSuchFieldError where the program uses it); {@code implements}, the class outside is one of
 * the group's interfaces to the JDK, and crosses as the run's where the program uses it as one ({@code Seams}). A program's override of an {@code overridable} member is bridged ({@code Seams}), its values crossing the
 * other way.
 */
class JdkSeamsTest {
    private static final String RESOURCE = "jdk-seams.txt";
    private static final Set<Class<?>> VALUES =
            Set.of(Optional.class, OptionalInt.class, OptionalLong.class, OptionalDouble.class);

    @Test
    void everySeamOfThisJdkIsListed() throws IOException {
        List<String> listed;
        try (InputStream in = JdkSeamsTest.class.getResourceAsStream(RESOURCE)) {
            listed = new String(in.readAllBytes(), StandardCharsets.UTF_8)
                    .lines()
                    .filter(l -> !l.isBlank() && !l.startsWith("#"))
                    .toList();
        }
        Set<String> scanned = new TreeSet<>(scan());
        if (Boolean.getBoolean("determino.seams.record")) {
            List<String> lines = new ArrayList<>(List.of(
                    "# The seams of java.util inside, on java.base; see JdkSeamsTest. Written with",
                    "# -Ddetermino.seams.record=true, on each JDK it is for (the union): review the diff.",
                    ""));
            listed.forEach(scanned::add); // The union over the JDKs it is written on.
            lines.addAll(scanned);
            Files.write(
                    Path.of(System.getProperty("determino.root", ".."), "determino-core/src/test/resources")
                            .resolve(JdkSeamsTest.class.getPackageName().replace('.', '/'))
                            .resolve(RESOURCE),
                    lines);
            return;
        }
        Set<String> missing = new TreeSet<>(scanned);
        listed.forEach(missing::remove);
        assertEquals("", missing.isEmpty() ? "" : "not in " + RESOURCE + ":\n  " + String.join("\n  ", missing));
    }

    /** Each seam, as a line: its kind, then the member or the class and interface. */
    static List<String> scan() throws IOException {
        Program program = new Program(JdkSeamsTest.class.getClassLoader());
        Set<String> out = new TreeSet<>();
        ModuleDescriptor base = Object.class.getModule().getDescriptor();
        for (ModuleDescriptor.Exports e : base.exports()) {
            if (e.isQualified()) {
                continue;
            }
            for (String name : classesOf(e.source())) {
                String internal = name.replace('.', '/');
                if (program.hasSurrogate(internal)) {
                    continue; // In the group, or copied anyway.
                }
                Class<?> c;
                try {
                    c = Class.forName(name, false, ClassLoader.getPlatformClassLoader());
                } catch (ClassNotFoundException | LinkageError x) {
                    continue;
                }
                if (!Modifier.isPublic(c.getModifiers())) {
                    continue;
                }
                for (Class<?> i : c.getInterfaces()) {
                    if (inGroup(program, i)) {
                        out.add("implements " + name + " " + i.getName());
                    }
                }
                boolean subclassable = !Modifier.isFinal(c.getModifiers()) && !c.isInterface() && !c.isEnum();
                List<Member> members = new ArrayList<>(List.of(c.getDeclaredMethods()));
                members.addAll(List.of(c.getDeclaredConstructors()));
                members.addAll(List.of(c.getDeclaredFields()));
                for (Member m : members) {
                    int mods = m.getModifiers();
                    if (!Modifier.isPublic(mods) && !(Modifier.isProtected(mods) && subclassable)
                            || m instanceof Method x && (x.isSynthetic() || x.isBridge())) {
                        continue;
                    }
                    String desc = m instanceof Field f
                            ? Type.getDescriptor(f.getType())
                            : m instanceof Method x
                                    ? Type.getMethodDescriptor(x)
                                    : Type.getConstructorDescriptor((java.lang.reflect.Constructor<?>) m);
                    String kind = kind(program, desc);
                    if (kind == null) {
                        continue;
                    }
                    boolean overridable = m instanceof Method x
                            && (subclassable || c.isInterface())
                            && !Modifier.isStatic(mods)
                            && !Modifier.isFinal(mods);
                    String member = m instanceof java.lang.reflect.Constructor<?> ? "<init>" : m.getName();
                    out.add(kind + (overridable ? " overridable " : " ") + internal + "." + member + desc);
                }
            }
        }
        return new ArrayList<>(out);
    }

    /** The worst a descriptor's types of the group's are: array, class, crosses; null if it names none. */
    private static String kind(Program program, String desc) {
        String worst = null;
        for (Type t : desc.startsWith("(")
                ? Stream.concat(Stream.of(Type.getArgumentTypes(desc)), Stream.of(Type.getReturnType(desc)))
                        .toList()
                : List.of(Type.getType(desc))) {
            boolean array = t.getSort() == Type.ARRAY;
            Type e = array ? t.getElementType() : t;
            if (e.getSort() != Type.OBJECT || program.view(Program.SURROGATE + e.getInternalName()).steppedInside()) {
                continue;
            }
            Class<?> c;
            try {
                c = Class.forName(e.getClassName(), false, ClassLoader.getPlatformClassLoader());
            } catch (ClassNotFoundException x) {
                throw new IllegalStateException(x);
            }
            String k = array ? "array" : c.isInterface() || c.isEnum() || VALUES.contains(c) ? "crosses" : "class";
            if (worst == null || rank(k) > rank(worst)) {
                worst = k;
            }
        }
        return worst;
    }

    private static int rank(String kind) {
        return List.of("crosses", "class", "array").indexOf(kind);
    }

    private static boolean inGroup(Program program, Class<?> c) {
        return !program.view(Program.SURROGATE + c.getName().replace('.', '/')).steppedInside();
    }

    /** The classes of a package of java.base, by binary name. */
    private static List<String> classesOf(String pkg) throws IOException {
        Path dir = java.nio.file.FileSystems.getFileSystem(java.net.URI.create("jrt:/"))
                .getPath("/modules/java.base/" + pkg.replace('.', '/'));
        try (Stream<Path> files = Files.list(dir)) {
            return files.map(p -> p.getFileName().toString())
                    .filter(n -> n.endsWith(".class") && !n.equals("package-info.class"))
                    .map(n -> pkg + "." + n.substring(0, n.length() - ".class".length()))
                    .sorted()
                    .toList();
        }
    }
}
