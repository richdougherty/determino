package nz.rd.determino.litmus;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import javax.tools.ToolProvider;
import nz.rd.determino.Edition;
import nz.rd.determino.MemoryModel;
import nz.rd.determino.Scenario;
import nz.rd.determino.TestDepth;
import nz.rd.determino.run.Reduction;
import nz.rd.determino.run.SearchResult;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * An address dependency, however the program reads: every way to read an array's index, or a reference, by every way to
 * read the element or the object's field. The writer fills the element, fences, and writes the index. A reader that has the
 * new index has the new element, on every CPU and with either compiler; one that read the index and then an element of its
 * own choice may not. So too for an atomic, or any other object, reached by the reference.
 */
@Tag("reproducer")
class AddressTableTest {
    private static final List<MemoryModel> MODELS =
            List.of(MemoryModel.X86_64, MemoryModel.ARM64, MemoryModel.ARM32, MemoryModel.POWER);

    /** How the reader reads {@code int i}: 0, or 1 once it is written. Each has a variable of its own. */
    private static final Map<String, String> INDEXES = new LinkedHashMap<>();

    /** How it reads the element at {@code i}. */
    private static final Map<String, String> ELEMENTS = new LinkedHashMap<>();

    /** How it reads {@code Box b}: null, or the box once it is written. */
    private static final Map<String, String> REFERENCES = new LinkedHashMap<>();

    /** How it reads the box's field. */
    private static final Map<String, String> FIELDS = new LinkedHashMap<>();

    /** How the writer writes what the reader reads. */
    private static final Map<String, String> WRITES = new LinkedHashMap<>();

    static {
        way(INDEXES, "field", "s.field", "s.field = 1");
        way(INDEXES, "longField", "(int) s.wide", "s.wide = 1");
        way(INDEXES, "static", "Shared.fixed", "Shared.fixed = 1");
        way(INDEXES, "volatile", "s.vol", "s.vol = 1");
        way(INDEXES, "element", "at[0]", "at[0] = 1");
        for (String mode : List.of("get", "getOpaque", "getAcquire", "getVolatile")) {
            way(INDEXES, "handle_" + mode, "(int) FIELD." + mode + "(s)", "s.field = 1");
        }
        way(INDEXES, "handleOfVolatile", "(int) VOL.get(s)", "s.vol = 1");
        way(INDEXES, "handleOfStatic", "(int) FIXED.get()", "Shared.fixed = 1");
        way(INDEXES, "handleOfElement", "(int) INTS.get(at, 0)", "at[0] = 1");
        way(INDEXES, "handleAdds", "(int) FIELD.getAndAddRelease(s, 0)", "s.field = 1");
        way(INDEXES, "unsafe", "UNSAFE.getInt(s, FIELD_AT)", "s.field = 1");
        way(INDEXES, "unsafeVolatile", "UNSAFE.getIntVolatile(s, FIELD_AT)", "s.field = 1");
        way(INDEXES, "unsafeElement", "UNSAFE.getInt(at, (long) Unsafe.ARRAY_INT_BASE_OFFSET)", "at[0] = 1");
        for (String mode : List.of("getPlain", "getOpaque", "getAcquire", "get")) {
            way(INDEXES, "atomic_" + mode, "atomic." + mode + "()", "atomic.setPlain(1)");
        }
        way(INDEXES, "atomicLong", "(int) atomicLong.getPlain()", "atomicLong.setPlain(1)");
        way(INDEXES, "atomicArray", "atomics.getPlain(0)", "atomics.setPlain(0, 1)");
        way(INDEXES, "byteView", "(int) VIEW.get(at4, 0)", "VIEW.set(at4, 0, 1)");
        if (Runtime.version().feature() < 25) { // From 25 on, a view of a byte[] has only get and set.
            way(INDEXES, "byteViewOpaque", "(int) VIEW.getOpaque(at4, 0)", "VIEW.setOpaque(at4, 0, 1)");
        }
        way(INDEXES, "updater", "UPDATER.get(s)", "s.vol = 1");

        way(ELEMENTS, "array", "data[i]", null);
        way(ELEMENTS, "masked", "data[i & 1]", null);
        way(ELEMENTS, "handle", "(int) INTS.get(data, i)", null);
        way(ELEMENTS, "handleOpaque", "(int) INTS.getOpaque(data, i)", null);
        way(ELEMENTS, "handleVolatile", "(int) INTS.getVolatile(data, i)", null);
        way(ELEMENTS, "unsafe", "UNSAFE.getInt(data, Unsafe.ARRAY_INT_BASE_OFFSET + 4L * i)", null);
        way(ELEMENTS, "byteView", "(int) VIEW.get(bytes, 4 * i)", null);
        way(ELEMENTS, "atomicArray", "atomicData.getPlain(i)", null);
        way(ELEMENTS, "atomicArrayOpaque", "atomicData.getOpaque(i)", null);
        way(ELEMENTS, "atomicArrayVolatile", "atomicData.get(i)", null);

        way(REFERENCES, "field", "s.box", "s.box = box");
        way(REFERENCES, "static", "Shared.fixedBox", "Shared.fixedBox = box");
        way(REFERENCES, "volatile", "s.volBox", "s.volBox = box");
        way(REFERENCES, "element", "boxes[0]", "boxes[0] = box");
        way(REFERENCES, "handle", "(Box) BOX.get(s)", "s.box = box");
        way(REFERENCES, "handleOpaque", "(Box) BOX.getOpaque(s)", "s.box = box");
        way(REFERENCES, "handleOfElement", "(Box) BOXES.get(boxes, 0)", "boxes[0] = box");
        way(REFERENCES, "unsafe", "(Box) UNSAFE.getObject(s, BOX_AT)", "s.box = box");
        way(REFERENCES, "atomic", "atomicBox.getPlain()", "atomicBox.setPlain(box)");
        way(REFERENCES, "atomicOpaque", "atomicBox.getOpaque()", "atomicBox.setPlain(box)");
        way(REFERENCES, "atomicArray", "atomicBoxes.getPlain(0)", "atomicBoxes.setPlain(0, box)");
        way(REFERENCES, "updater", "BOX_UPDATER.get(s)", "s.volBox = box");

        way(FIELDS, "field", "b.in", null);
        way(FIELDS, "handle", "(int) IN.get(b)", null);
        way(FIELDS, "handleOpaque", "(int) IN.getOpaque(b)", null);
        way(FIELDS, "unsafe", "UNSAFE.getInt(b, IN_AT)", null);
    }

    private static void way(Map<String, String> to, String name, String read, String write) {
        to.put(name, read);
        if (write != null) {
            WRITES.put((to == REFERENCES ? "reference " : "index ") + name, write);
        }
    }

    private static final String PRELUDE =
            """
            import java.lang.invoke.MethodHandles;
            import java.lang.invoke.VarHandle;
            import java.util.concurrent.atomic.*;
            import sun.misc.Unsafe;

            public class Addresses {
              static final class Box { int in; }

              /** A Number with a field. */
              static final class Count extends Number {
                int n;
                public int intValue() { return n; }
                public long longValue() { return n; }
                public float floatValue() { return n; }
                public double doubleValue() { return n; }
              }

              static final class Contents {
                final AtomicInteger integer = new AtomicInteger();
                final AtomicLong along = new AtomicLong();
                final AtomicBoolean flag = new AtomicBoolean();
                final AtomicReference<String> text = new AtomicReference<>();
                final AtomicIntegerArray integers = new AtomicIntegerArray(1);
                final AtomicLongArray wides = new AtomicLongArray(1);
                final AtomicReferenceArray<String> texts = new AtomicReferenceArray<>(1);
                final LongAdder adder = new LongAdder();
                final Count count = new Count();
                AtomicInteger notFinal = new AtomicInteger();
              }

              static final class Shared {
                Contents contents;
                AtomicInteger integer; AtomicLong along; AtomicBoolean flag; AtomicReference<String> text;
                AtomicIntegerArray integers; AtomicLongArray wides; AtomicReferenceArray<String> texts;
                LongAdder adder; Count count; AtomicInteger notFinal;
                int field; long wide; volatile int vol; static int fixed;
                Box box; volatile Box volBox; static Box fixedBox;
                int seen, read;
              }

              static final VarHandle FIELD, VOL, FIXED, BOX, IN;
              static final VarHandle INTS = MethodHandles.arrayElementVarHandle(int[].class);
              static final VarHandle VIEW =
                  MethodHandles.byteArrayViewVarHandle(int[].class, java.nio.ByteOrder.LITTLE_ENDIAN);
              static final VarHandle BOXES = MethodHandles.arrayElementVarHandle(Box[].class);
              static final AtomicIntegerFieldUpdater<Shared> UPDATER = AtomicIntegerFieldUpdater.newUpdater(Shared.class, "vol");
              static final AtomicReferenceFieldUpdater<Shared, Box> BOX_UPDATER =
                  AtomicReferenceFieldUpdater.newUpdater(Shared.class, Box.class, "volBox");
              static final Unsafe UNSAFE;
              static final long FIELD_AT, BOX_AT, IN_AT;

              static {
                try {
                  MethodHandles.Lookup l = MethodHandles.lookup();
                  FIELD = l.findVarHandle(Shared.class, "field", int.class);
                  VOL = l.findVarHandle(Shared.class, "vol", int.class);
                  FIXED = l.findStaticVarHandle(Shared.class, "fixed", int.class);
                  BOX = l.findVarHandle(Shared.class, "box", Box.class);
                  IN = l.findVarHandle(Box.class, "in", int.class);
                  java.lang.reflect.Field f = Unsafe.class.getDeclaredField("theUnsafe");
                  f.setAccessible(true);
                  UNSAFE = (Unsafe) f.get(null);
                  FIELD_AT = UNSAFE.objectFieldOffset(Shared.class.getDeclaredField("field"));
                  BOX_AT = UNSAFE.objectFieldOffset(Shared.class.getDeclaredField("box"));
                  IN_AT = UNSAFE.objectFieldOffset(Box.class.getDeclaredField("in"));
                } catch (ReflectiveOperationException e) {
                  throw new ExceptionInInitializerError(e);
                }
              }
            """;

    private static String program(String name, String write, String read) {
        return """
              public static String %s() throws InterruptedException {
                Shared s = new Shared();
                Box box = new Box();
                int[] data = new int[2], at = new int[1];
                byte[] bytes = new byte[8], at4 = new byte[4];
                Box[] boxes = new Box[1];
                Contents contents = new Contents();
                AtomicInteger atomic = new AtomicInteger();
                AtomicLong atomicLong = new AtomicLong();
                AtomicReference<Box> atomicBox = new AtomicReference<>();
                AtomicIntegerArray atomics = new AtomicIntegerArray(1), atomicData = new AtomicIntegerArray(2);
                AtomicReferenceArray<Box> atomicBoxes = new AtomicReferenceArray<>(1);
                Thread writer = new Thread(() -> {
                  data[1] = 1; bytes[4] = 1; atomicData.setPlain(1, 1); box.in = 1;
                  VarHandle.fullFence();
                  %s;
                });
                Thread reader = new Thread(() -> {
                  %s
                });
                writer.start(); reader.start(); writer.join(); reader.join();
                return s.seen + " " + s.read;
              }
            """
                .formatted(name, write, read);
    }

    @TempDir
    Path dir;

    /** The programs whose search found the new index with the old element, by name and model. */
    private Set<String> old(Map<String, String> programs, List<MemoryModel> models) throws Exception {
        StringBuilder source = new StringBuilder(PRELUDE);
        programs.values().forEach(source::append);
        Path file = dir.resolve("Addresses.java");
        Files.writeString(file, source + "}\n");
        assertEquals(
                0,
                ToolProvider.getSystemJavaCompiler()
                        .run(null, null, null, "-nowarn", "-XDignore.symbol.file", "-d", dir.toString(), file.toString()),
                "compiles");
        Set<String> found = new TreeSet<>();
        List<String> odd = new ArrayList<>();
        try (URLClassLoader loader = new URLClassLoader(new URL[] {dir.toUri().toURL()}, null)) {
            Class<?> all = Class.forName("Addresses", false, loader);
            for (String name : programs.keySet()) {
                for (MemoryModel model : models) {
                    SearchResult r = Scenario.of(all, name)
                            .edition(Edition.E2026_12_TYPICAL)
                            .memoryModel(model)
                            .explore(2, Reduction.NEEDED_DEPARTURES);
                    if (!r.complete() || !r.outcomes().containsKey("1 1") || !r.outcomes().containsKey("0 0")) {
                        odd.add(name + " under " + model + ": " + r.summary());
                    }
                    if (r.outcomes().containsKey("1 0")) {
                        found.add(name + " " + model);
                    }
                }
            }
        }
        assertEquals(List.of(), odd);
        return found;
    }

    @Test
    void anElementIsReadAfterItsIndex() throws Exception {
        Map<String, String> programs = new LinkedHashMap<>();
        List<String> indexes = List.copyOf(INDEXES.keySet()), elements = List.copyOf(ELEMENTS.keySet());
        INDEXES.forEach((index, i) -> ELEMENTS.forEach((element, e) -> {
            // All 240 or so with four models are the most of this class's time. At smoke depth: each way with a plain one,
            // and each index with one more.
            if (TestDepth.smoke()
                    && !index.equals("field")
                    && !element.equals("array")
                    && indexes.indexOf(index) % elements.size() != elements.indexOf(element)) {
                return;
            }
            String name = index + "__" + element;
            programs.put(
                    name,
                    program(name, WRITES.get("index " + index), "int i = " + i + "; int r = " + e + "; s.seen = i; s.read = r;"));
        }));
        assertEquals(Set.of(), old(programs, MODELS));
    }

    /**
     * A gap, accepted: a read wider than the write that it reads from takes nothing from the writer but the bytes, so what the
     * writer did before isn't known to be there. Under X86_64, where stores are seen in order, it is.
     */
    @Test
    void anIndexReadWiderThanItWasWrittenOrdersNothing() throws Exception {
        Map<String, String> programs = Map.of(
                "narrow",
                program(
                        "narrow",
                        "at4[0] = 1",
                        "int i = (int) VIEW.get(at4, 0); int r = data[i]; s.seen = i; s.read = r;"));
        assertEquals(Set.of("narrow ARM32", "narrow ARM64", "narrow POWER"), old(programs, MODELS));
    }

    @Test
    void anObjectsFieldIsReadAfterTheReferenceToIt() throws Exception {
        Map<String, String> programs = new LinkedHashMap<>();
        REFERENCES.forEach((reference, b) -> FIELDS.forEach((field, f) -> {
            String name = reference + "__" + field;
            programs.put(
                    name,
                    program(
                            name,
                            WRITES.get("reference " + reference),
                            "Box b = " + b + "; if (b != null) { int r = " + f + "; s.seen = 1; s.read = r; }"));
        }));
        assertEquals(Set.of(), old(programs, MODELS));
    }

    /** What an object holds an atomic, or another Number, for: a field, how it is filled, how it is read. */
    private static Map<String, String[]> contents() {
        Map<String, String[]> all = new LinkedHashMap<>();
        for (String mode : List.of("get", "getPlain", "getOpaque", "getAcquire")) {
            all.put("integer_" + mode, new String[] {"integer", ".set(1)", "." + mode + "()"});
            all.put("long_" + mode, new String[] {"along", ".set(1)", "." + mode + "()"});
            all.put("flag_" + mode, new String[] {"flag", ".set(true)", "." + mode + "()"});
            all.put("text_" + mode, new String[] {"text", ".set(\"1\")", "." + mode + "()"});
            all.put("integers_" + mode, new String[] {"integers", ".set(0, 1)", "." + mode + "(0)"});
            all.put("wides_" + mode, new String[] {"wides", ".set(0, 1)", "." + mode + "(0)"});
            all.put("texts_" + mode, new String[] {"texts", ".set(0, \"1\")", "." + mode + "(0)"});
        }
        all.put("notFinal", new String[] {"notFinal", ".set(1)", ".get()"});
        all.put("integer_intValue", new String[] {"integer", ".set(1)", ".intValue()"});
        all.put("adder", new String[] {"adder", ".increment()", ".sum()"});
        all.put("count", new String[] {"count", ".n = 1", ".n"});
        all.put("countThroughNumber", new String[] {"count", ".n = 1", ".intValue()"});
        return all;
    }

    /** 1 for what the writer wrote, in any of the types. */
    private static final String AS_INT = "String.valueOf(r).matches(\"1|true\") ? 1 : 0";

    @Test
    void anAtomicIsReadAfterTheReferenceToIt() throws Exception {
        Map<String, String> programs = new LinkedHashMap<>();
        contents().forEach((name, c) -> {
            String fill = "contents." + c[0] + c[1] + "; VarHandle.fullFence(); ";
            programs.put(
                    name + "__one",
                    program(
                            name + "__one",
                            fill + "s." + c[0] + " = contents." + c[0],
                            "var a = s." + c[0] + "; if (a != null) { var r = a" + c[2] + "; s.seen = 1; s.read = " + AS_INT + "; }"));
            programs.put(
                    name + "__two",
                    program(
                            name + "__two",
                            fill + "s.contents = contents",
                            "var a = s.contents; if (a != null) { var r = a." + c[0] + c[2] + "; s.seen = 1; s.read = " + AS_INT + "; }"));
        });
        assertEquals(Set.of(), old(programs, MODELS));
    }

    /** The other side: an atomic that the thread had from the start may be read before the plain load ahead of it. */
    @Test
    void anAtomicOfTheReadersOwnMayBeOlder() throws Exception {
        Map<String, String> programs = new LinkedHashMap<>();
        Set<String> all = new TreeSet<>();
        for (String mode : List.of("get", "getPlain", "getOpaque", "getAcquire")) {
            programs.put(
                    mode,
                    program(
                            mode,
                            "atomic.set(1); VarHandle.fullFence(); s.field = 1",
                            "int i = s.field; int r = atomic." + mode + "(); s.seen = i; s.read = r;"));
            for (MemoryModel model : MODELS) {
                all.add(mode + " " + model);
            }
        }
        // Not found yet: under X86_64 only get() is moved ahead, though C2 may move the others too.
        all.removeAll(Set.of("getPlain X86_64", "getOpaque X86_64", "getAcquire X86_64"));
        all.remove("get POWER"); // A volatile read there has a full fence before it.
        assertEquals(all, old(programs, MODELS));
    }

    /** The other side: an element that the index doesn't choose may be older than the index, where the mode allows it. */
    @Test
    void anElementOfTheReadersOwnChoiceMayBeOlder() throws Exception {
        Map<String, String> programs = new LinkedHashMap<>();
        Set<String> all = new TreeSet<>();
        for (String index : List.of("field", "static", "element", "handle_get", "handleOfVolatile", "atomic_getPlain", "atomicArray", "unsafe")) {
            for (String element : List.of("array", "handle", "atomicArray", "unsafe")) {
                programs.put(
                        index + "__" + element,
                        program(
                                index + "__" + element,
                                WRITES.get("index " + index),
                                "int i = " + INDEXES.get(index) + "; int r = " + ELEMENTS.get(element).replace("i]", "1]").replace("* i)", "* 1)").replace("i)", "1)")
                                        + "; s.seen = i; s.read = r;"));
                for (MemoryModel model : MODELS) {
                    all.add(index + "__" + element + " " + model);
                }
            }
        }
        // Not found yet: under X86_64 an atomic array's call reads what memory holds, though C2 may move its load.
        all.removeIf(name -> name.endsWith("__atomicArray X86_64"));
        assertEquals(all, old(programs, MODELS));
    }
}
