package nz.rd.determino;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.io.IOException;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import javax.tools.ToolProvider;
import nz.rd.determino.run.Reduction;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

/**
 * Data that crosses between code stepped inside and code that isn't, which reads and writes memory directly. What one
 * thread wrote is never stale to it, wherever the write and the read are, so each cell of the table has one right answer,
 * the JVM's: every way to reach a location, by every crossing, with every kind of code outside, under every model.
 *
 * <p>The programs are generated as source and compiled here: each access stands in the method that crosses, as a method
 * around it would itself return, and could hide what is missing at the crossing.
 */
class CrossingsTest {
    /** A way to reach a location: {@code %} is what the object is reached by, {@code #} the value written. */
    private record Access(String name, String type, String setUp, String read, String write, String array) {
        /** As the code of {@code Program} has it, in a method of its own object. */
        String readHere() {
            return read.replace("%", "");
        }

        String writeHere(int value) {
            return write.replace("%", "").replace("#", value(value)) + ";";
        }

        String readBy(String object) {
            return read.replace("%", object + ".");
        }

        String writeBy(String object, int value) {
            return write.replace("%", object + ".").replace("#", value(value)) + ";";
        }

        /** A literal, as a call to box it would be a crossing of its own. */
        String value(int value) {
            return switch (type) {
                case "String" -> "\"" + value + "\"";
                case "long" -> value + "L";
                case "byte" -> "(byte) " + value;
                default -> "" + value;
            };
        }

        boolean isArray() {
            return array != null;
        }

        /** Whether it is an array instruction that reads and writes it. */
        boolean plainElement() {
            return isArray() && !name.equals("intArrayByUnsafe") && !name.equals("intArrayByVarHandle");
        }
    }

    private static final List<Access> ACCESSES = List.of(
            new Access("staticField", "int", "", "Program.shared", "Program.shared = #", null),
            new Access("ownField", "int", "", "%own", "%own = #", null),
            new Access("inheritedField", "int", "", "%inherited", "%inherited = #", null),
            new Access("anothersField", "int", "", "%other.own", "%other.own = #", null),
            new Access("volatileField", "int", "", "%loud", "%loud = #", null),
            new Access("referenceField", "String", "", "%text", "%text = #", null),
            new Access("finalByReflection", "int", "", "%last", "Program.LAST.setInt(%self, #)", null),
            new Access("fieldByVarHandle", "int", "", "(int) Program.OWN.get(%self)", "Program.OWN.set(%self, #)", null),
            new Access(
                    "fieldByUnsafe", "int", "", "Program.UNSAFE.getInt(%self, Program.OWN_AT)", "Program.UNSAFE.putInt(%self, Program.OWN_AT, #)", null),
            new Access("intArrayOfField", "int", "", "%ints[1]", "%ints[1] = #", "%ints"),
            new Access("intArrayOfStatic", "int", "", "Program.sharedInts[1]", "Program.sharedInts[1] = #", "Program.sharedInts"),
            new Access("longArrayOfField", "long", "", "%longs[1]", "%longs[1] = #", "%longs"),
            new Access("byteArrayOfField", "byte", "", "%bytes[1]", "%bytes[1] = #", "%bytes"),
            new Access("referenceArrayOfField", "String", "", "%texts[1]", "%texts[1] = #", "%texts"),
            new Access("intArrayCaptured", "int", "int[] taken = ints;", "taken[1]", "taken[1] = #", "taken"),
            new Access("intArrayByVarHandle", "int", "", "(int) Program.INTS.get(%ints, 1)", "Program.INTS.set(%ints, 1, #)", "%ints"),
            new Access(
                    "intArrayByUnsafe", "int", "", "Program.UNSAFE.getInt(%ints, Program.INTS_AT)", "Program.UNSAFE.putInt(%ints, Program.INTS_AT, #)", "%ints"));

    /** The code outside: how it is treated, and which crossings it has for an access (null: none). */
    private enum Outside {
        /** A class of the program's, as an accurate reference: stepped inside, nothing crosses. */
        UNDER_TEST,
        THREAD_SAFE,
        NOT_THREAD_SAFE,
        /** The JDK's own code: {@code java.util.Arrays} and its streams. */
        JDK,
        /** A copy of the JDK's, not stepped inside: {@code ArrayList}. */
        COPY,
        /** The run's own in place of a JDK class: the file streams. */
        STAND_IN,
        /** The JDK's reflection, on a field. */
        REFLECTION
    }

    /** The fields that reflection reaches, by their accesses' names. */
    private static final Map<String, String> FIELDS = Map.of(
            "staticField", "Program.class.getDeclaredField(\"shared\")",
            "ownField", "Program.class.getDeclaredField(\"own\")",
            "inheritedField", "Base.class.getDeclaredField(\"inherited\")",
            "volatileField", "Program.class.getDeclaredField(\"loud\")",
            "referenceField", "Program.class.getDeclaredField(\"text\")",
            "finalByReflection", "Program.LAST",
            "fieldByVarHandle", "Program.class.getDeclaredField(\"own\")",
            "fieldByUnsafe", "Program.class.getDeclaredField(\"own\")");

    /**
     * The body of one method of {@code Program} per crossing: it returns what was read. In them {@code $r} reads the
     * location, {@code $2} and {@code $4} write that value to it, {@code $3} is the value that the code outside writes,
     * {@code $T} is its type and {@code $A} its array. All but the last crossings of files start with a read and a write
     * of the program's own ({@code $p}): what the code outside may miss, and what may land on top of its write.
     */
    private static Map<String, String> crossings(Outside outside, Access a) {
        Map<String, String> m = new LinkedHashMap<>();
        switch (outside) {
            case UNDER_TEST, THREAD_SAFE, NOT_THREAD_SAFE -> {
                m.put("calledOut_itReads", "$p return `` + Outside.read(this);");
                m.put("calledOut_itWritesOver", "$p Outside.write(this); $T x = $r; return x + ` ` + Outside.read(this);");
                m.put("returned_programReads", "$p Outside.write(this); return `` + $r;");
                m.put("entered_readsPrograms", "$p Outside.call(() -> { $TSeen = $r; }); return `` + $TSeen;");
                m.put("entered_readsOutsides", "$p Outside.writeThenCall(this, () -> { $TSeen = $r; }); return `` + $TSeen;");
                m.put(ENTERED_AGAIN, "$p Outside.callWriteCall(this, () -> { $TSum += $r; }); return `` + $TSum;");
                m.put(
                        LOOP,
                        "$p for (int i = 0; i < 3; i++) { $TSum += $r; if (i == 0) { Outside.write(this); } } return `` + $TSum;");
                m.put("callbackReturned_itReads", "$p return `` + Outside.callThenRead(this, () -> { $4 });");
                m.put("callbackReturned_itWritesOver", "$p Outside.callThenWrite(this, () -> { $4 }); return `` + $r;");
                m.put("callbackReturned_programReads", "$p Outside.call(() -> { $4 }); return `` + $r;");
                m.put("callbackThrew_itReads", "$p return `` + Outside.callThenRead(this, () -> { $4 throw THROWN; });");
                m.put("callbackThrew_programReads", "$p $try Outside.call(() -> { $4 throw THROWN; }); $caught return `` + $r;");
                m.put("constructorReturned_itReads", "$p return `` + Outside.makeThenRead(this, Made::new);");
                m.put(CONSTRUCTOR_THREW, "$p return `` + Outside.makeThenRead(this, MadeAndThrown::new);");
            }
            case JDK -> {
                if (!a.isArray() || a.type.equals("byte")) { // Arrays has no stream of bytes.
                    return m;
                }
                String read = "Arrays.copyOf($A, 3)[1]";
                m.put("calledOut_itReads", "$p return `` + " + read + ";");
                m.put("calledOut_itWritesOver", "$p Arrays.fill($A, $3); $T x = $r; return x + ` ` + " + read + ";");
                m.put("returned_programReads", "$p Arrays.fill($A, $3); return `` + $r;");
                m.put(
                        LOOP,
                        "$p for (int i = 0; i < 3; i++) { $TSum += $r; if (i == 0) { Arrays.fill($A, $3); } } return `` + $TSum;");
                m.put("entered_readsPrograms", "$p Arrays.setAll($A, i -> { if (i == 0) { $TSeen = $r; } return $3; }); return `` + $TSeen;");
                m.put("entered_readsOutsides", "$p Arrays.setAll($A, i -> { if (i == 2) { $TSeen = $r; } return $3; }); return `` + $TSeen;");
                m.put(ENTERED_AGAIN, "$p Arrays.setAll($A, i -> { $TSum += $r; return $3; }); return `` + $TSum;");
                m.put(
                        "callbackReturned_itReads",
                        "$p $stream.forEachOrdered(v -> { if (calls++ == 0) { $4 } else if (calls == 2) { $TSeen = v; } }); return `` + $TSeen;");
                m.put("callbackReturned_itWritesOver", "$p Arrays.setAll($A, i -> { $4 return $3; }); return `` + $r;");
                m.put("callbackReturned_programReads", "$p $stream.forEachOrdered(v -> { $4 }); return `` + $r;");
                m.put(
                        "callbackThrew_itReads",
                        "$p $try $stream.forEachOrdered(v -> { $4 throw THROWN; }); $caught return `` + " + read + ";");
                m.put(
                        "callbackThrew_programReads",
                        "$p $try $stream.forEachOrdered(v -> { $4 throw THROWN; }); $caught return `` + $r;");
                m.put(
                        "constructorReturned_itReads",
                        "$p now = this; List<Mapped> made = $stream.$map(Mapped::new).toList(); return `` + made.get(1).given;");
            }
            case COPY -> {
                if (!a.isArray() || !a.type.equals("String")) {
                    return m;
                }
                String three = "new ArrayList<>(List.of($3, $3, $3))";
                m.put("returned_programReads", "$p " + three + ".toArray($A); return $r;");
                m.put("callbackReturned_itReads", "$p return `` + new ArrayList<Object>(new Given(() -> { $4 return $A; })).get(1);");
                m.put("callbackReturned_itWritesOver", "$p " + three + ".toArray(i -> { $4 return $A; }); return $r;");
            }
            case STAND_IN -> {
                if (!a.type.equals("byte")) {
                    return m;
                }
                String file = "File file = java.nio.file.Files.createTempFile(`crossing`, null).toFile(); "
                        + "try (FileOutputStream out = new FileOutputStream(file)) { out.write(new byte[] {$3, $3, $3}); } ";
                m.put(
                        "calledOut_itReads",
                        file + "$p try (FileOutputStream out = new FileOutputStream(file)) { out.write($A); } "
                                + "byte[] kept = new byte[3]; try (FileInputStream in = new FileInputStream(file)) { in.read(kept); } "
                                + "file.delete(); return `` + kept[1];");
                m.put(
                        "returned_programReads",
                        file + "try (FileInputStream in = new FileInputStream(file)) { "
                                + "$p in.read($A); $T x = $r; file.delete(); return `` + x; }");
            }
            case REFLECTION -> {
                if (!FIELDS.containsKey(a.name)) {
                    return m;
                }
                String field = "Field f = " + FIELDS.get(a.name) + "; f.setAccessible(true); Object three = $3; ";
                m.put("calledOut_itReads", field + "$p return `` + f.get(this);");
                m.put("calledOut_itWritesOver", field + "$p f.set(this, three); $T x = $r; return x + ` ` + f.get(this);");
                m.put("returned_programReads", field + "$p f.set(this, three); return `` + $r;");
                m.put(
                        LOOP,
                        field + "$p for (int i = 0; i < 3; i++) { $TSum += $r; if (i == 0) { f.set(this, three); } } return `` + $TSum;");
            }
        }
        m.replaceAll((name, body) -> body.replace("$p", "$T before = $r; $2")
                .replace("$try", "try {")
                .replace("$caught", "} catch (IllegalStateException e) { }")
                .replace("$stream", "Arrays.stream($A)")
                .replace("$map", a.type.equals("String") ? "map" : "mapToObj")
                .replace("$A", a.isArray() ? a.array.replace("%", "") : "")
                .replace("$T", a.type)
                .replace("$r", a.readHere())
                .replace("$2", a.writeHere(2))
                .replace("$3", a.value(3))
                .replace("$4", a.writeHere(4))
                .replace('`', '"'));
        return m;
    }

    private static final String LOOP = "returned_loopReads";
    private static final String ENTERED_AGAIN = "enteredAgain_readsOutsides";
    private static final String CONSTRUCTOR_THREW = "constructorThrew_itReads";

    /** Why a cell is wrong today, or null. A cell that comes right has to leave here: the test fails until it does. */
    private static String known(Outside outside, Access a, String crossing, MemoryModel model) {
        boolean notSteppedInside = outside == Outside.THREAD_SAFE || outside == Outside.NOT_THREAD_SAFE;
        if (a.name.equals("finalByReflection")
                && model != MemoryModel.JMM
                && (crossing.equals(ENTERED_AGAIN) && notSteppedInside
                        || crossing.equals(LOOP) && outside == Outside.NOT_THREAD_SAFE)) {
            return "accepted: a compiler may read a final field once, whatever reflection writes to it (JLS 17.5.3)";
        }
        if (crossing.equals(CONSTRUCTOR_THREW) && model == MemoryModel.X86_64 && a.plainElement() && notSteppedInside) {
            return "a gap: what a constructor that throws has stored to an array may still wait in the thread's buffer";
        }
        return null;
    }

    private static String program(Outside outside, Access a) {
        StringBuilder methods = new StringBuilder();
        crossings(outside, a).forEach((name, body) -> methods.append("""
                    static String %s() throws Exception { return new Program().in_%s(); }
                    String in_%s() throws Exception { %s %s }
                """.formatted(name, name, name, a.setUp, body)));
        boolean captured = a.name.equals("intArrayCaptured");
        Access b = captured ? new Access(a.name, a.type, "", "%ints[1]", "%ints[1] = #", "%ints") : a;
        return """
                package crossings;
                import java.io.*;
                import java.lang.invoke.*;
                import java.lang.reflect.Field;
                import java.util.*;
                class Base { int inherited = 1; }
                interface Body { void run() throws Exception; }
                interface Maker { Object make(Program p) throws Exception; }
                interface Giver { Object[] give() throws Exception; }
                public class Program extends Base {
                    static final Field LAST; static final VarHandle OWN; static final VarHandle INTS = MethodHandles.arrayElementVarHandle(int[].class);
                    static final sun.misc.Unsafe UNSAFE; static final long OWN_AT; static final long INTS_AT = sun.misc.Unsafe.ARRAY_INT_BASE_OFFSET + sun.misc.Unsafe.ARRAY_INT_INDEX_SCALE;
                    static {
                        try {
                            LAST = Program.class.getDeclaredField("last"); LAST.setAccessible(true);
                            OWN = MethodHandles.lookup().findVarHandle(Program.class, "own", int.class);
                            Field f = sun.misc.Unsafe.class.getDeclaredField("theUnsafe"); f.setAccessible(true); UNSAFE = (sun.misc.Unsafe) f.get(null);
                            OWN_AT = UNSAFE.objectFieldOffset(Program.class.getDeclaredField("own"));
                        } catch (ReflectiveOperationException e) { throw new ExceptionInInitializerError(e); }
                    }
                    static final IllegalStateException THROWN = new IllegalStateException(); // Made before: that is a call out of its own.
                    static int shared = 1; static int[] sharedInts = {1, 1, 1}; static Program now;
                    int own = 1; volatile int loud = 1; String text = "1"; final int last;
                    int[] ints = {1, 1, 1}; byte[] bytes = {1, 1, 1}; long[] longs = {1, 1, 1}; String[] texts = {"1", "1", "1"};
                    final Program self = this; Program other;
                    int intSeen, intSum, calls, byteSum; byte byteSeen; long longSeen, longSum; String StringSeen; String StringSum = "";
                    Program() { this(new Program(null)); }
                    Program(Program other) { this.other = other; last = Math.abs(-1); }
                @METHODS@}
                class Made { Made(Program p) throws Exception { @CTOR@ } }
                class MadeAndThrown { MadeAndThrown(Program p) throws Exception { @CTOR@ if (p != null) throw Program.THROWN; } }
                class Mapped { final @TYPE@ given; Mapped(@TYPE@ v) { given = v; Program p = Program.now; if (p.calls++ == 0) { @MAPPED@ } } }
                class Given extends AbstractCollection<Object> {
                    final Giver giver; Given(Giver giver) { this.giver = giver; }
                    public int size() { return 3; }
                    public Iterator<Object> iterator() { throw new UnsupportedOperationException(); }
                    public Object[] toArray() { try { return giver.give(); } catch (Exception e) { throw new IllegalStateException(e); } }
                }
                class Outside {
                    static @TYPE@ read(Program p) throws Exception { return @READ@; }
                    static void write(Program p) throws Exception { @WRITE@ }
                    static void call(Body b) throws Exception { b.run(); }
                    static void writeThenCall(Program p, Body b) throws Exception { @WRITE@ b.run(); }
                    static void callWriteCall(Program p, Body b) throws Exception { b.run(); @WRITE@ b.run(); }
                    static @TYPE@ callThenRead(Program p, Body b) throws Exception { try { b.run(); } catch (IllegalStateException e) { } return @READ@; }
                    static void callThenWrite(Program p, Body b) throws Exception { b.run(); @WRITE@ }
                    static @TYPE@ makeThenRead(Program p, Maker m) throws Exception { try { m.make(p); } catch (IllegalStateException e) { } return @READ@; }
                }
                """
                .replace("@METHODS@", methods)
                .replace("@TYPE@", a.type)
                .replace("@CTOR@", b.writeBy("p", 4))
                .replace("@MAPPED@", b.isArray() ? b.writeBy("p", 4) : "")
                .replace("@READ@", b.readBy("p"))
                .replace("@WRITE@", b.writeBy("p", 3));
    }

    @TempDir
    static Path dir;

    /** By their source: the program is the same however {@code Outside} is treated. */
    private static final Map<String, Class<?>> COMPILED = new HashMap<>();

    private static Class<?> compiled(Outside outside, Access a) throws IOException, ClassNotFoundException {
        String program = program(outside, a);
        Class<?> before = COMPILED.get(program);
        if (before != null) {
            return before;
        }
        Path in = Files.createDirectories(dir.resolve(outside + "-" + a.name));
        Path source = Files.writeString(in.resolve("Program.java"), program);
        int exit = ToolProvider.getSystemJavaCompiler()
                .run(null, null, null, "-nowarn", "-XDignore.symbol.file", "-d", in.toString(), source.toString());
        assertEquals(0, exit, source.toString());
        URLClassLoader loader = new URLClassLoader(new URL[] {in.toUri().toURL()}, CrossingsTest.class.getClassLoader());
        Class<?> c = loader.loadClass("crossings.Program");
        COMPILED.put(program, c);
        return c;
    }

    /** Runs a cell, and gives what is wrong with it, or null. */
    private static String wrong(Class<?> program, Outside outside, String crossing, MemoryModel model) throws Exception {
        var method = program.getDeclaredMethod(crossing);
        method.setAccessible(true);
        // Its classes again, as a run has its own: statics are as they were.
        URLClassLoader fresh = new URLClassLoader(((URLClassLoader) program.getClassLoader()).getURLs(), CrossingsTest.class.getClassLoader());
        var onTheJvm = fresh.loadClass(program.getName()).getDeclaredMethod(crossing);
        onTheJvm.setAccessible(true);
        String jvm = (String) onTheJvm.invoke(null);
        Scenario s = Scenario.of(program, crossing).memoryModel(model);
        if (outside == Outside.THREAD_SAFE || outside == Outside.NOT_THREAD_SAFE) {
            s = s.treat(Treatment.valueOf(outside.name()), "crossings.Outside");
        }
        // One departure is enough: a store that waits past the crossing, or a read that gives what an earlier one did.
        Set<String> seen = s.explore(1, Reduction.NEEDED_DEPARTURES, 200).outcomes().keySet();
        return seen.equals(Set.of(jvm)) ? null : jvm + " on the JVM, " + seen + " in a run";
    }

    @ParameterizedTest
    @EnumSource(Outside.class)
    void whatAThreadWroteIsNeverStaleToIt(Outside outside) throws Exception {
        Map<String, String> wrong = new TreeMap<>();
        Set<String> right = new TreeSet<>();
        for (Access a : ACCESSES) {
            Set<String> crossings = crossings(outside, a).keySet();
            if (crossings.isEmpty()) {
                continue;
            }
            Class<?> program = compiled(outside, a);
            for (String crossing : crossings) {
                for (MemoryModel model : MemoryModel.values()) {
                    String cell = model + " " + crossing + " " + a.name;
                    String w = wrong(program, outside, crossing, model);
                    String known = known(outside, a, crossing, model);
                    if (w != null && known == null) {
                        wrong.put(cell, w);
                    } else if (w == null && known != null) {
                        right.add(cell);
                    }
                }
            }
        }
        assertEquals("", String.join("\n", wrong.entrySet().stream().map(e -> e.getKey() + ": " + e.getValue()).toList()));
        assertEquals("", String.join("\n", right), "known to be wrong, and right now: take them out of known()");
    }
}
