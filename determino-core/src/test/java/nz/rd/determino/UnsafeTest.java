package nz.rd.determino;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import examples.UnsafeModes;
import examples.arrays.UnsafeArrays;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import nz.rd.determino.run.Oracle;
import nz.rd.determino.run.Outcome;
import nz.rd.determino.run.Reduction;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/** {@code sun.misc.Unsafe} on fields, arrays and off-heap memory, under the JMM. */
class UnsafeTest {
    private static Set<String> outcomes(String method, Object... args) {
        Scenario s = Scenario.of(UnsafeModes.class, method, args).memoryModel(MemoryModel.JMM);
        Set<String> seen = new TreeSet<>();
        for (int seed = 0; seed < 40; seed++) {
            seen.add(s.run(Oracle.random(seed, 0.3)).label());
        }
        return seen;
    }

    @Test
    void casOnAPlainFieldNeverLosesUpdatesAndSharesTheFieldsLocation() {
        assertEquals(Set.of("20"), outcomes("counter"));
    }

    @Test
    void offHeapMemoryIsOrderedByAnOrderedStore() {
        assertEquals(Set.of("42"), outcomes("offHeap", "true")); // putOrderedLong / getLongVolatile
    }

    @Test
    void offHeapMemoryIsModelledByAddress() {
        assertEquals(Set.of("0", "42"), outcomes("offHeap", "false")); // plain: the data can be stale
    }

    @Test
    void orderedStoresIntoArraySlotsPublish() {
        assertEquals(Set.of("hello"), outcomes("arraySlot"));
    }

    // ---- array elements through Unsafe: each a location of the model's, in the access's mode ----

    private static Set<String> searched(String method, String how, ModelSetup model, int bound) {
        return searched(model.apply(Scenario.of(UnsafeArrays.class, method, how)), bound);
    }

    /**
     * As {@link #searched}, under 2026-12-minimal: the bare model, for rows that say what a model itself forbids. 2026-12-typical runs
     * TSO as HotSpot x86 (C2's layer) and turns unalignedTearing on.
     */
    private static Set<String> searchedBare(String method, String how, ModelSetup model, int bound) {
        return searched(model.apply(Scenario.of(UnsafeArrays.class, method, how)).edition(Edition.E2026_12_MINIMAL), bound);
    }

    private static Set<String> searched(Scenario s, int bound) {
        return s.explore(bound, Reduction.NEEDED_DEPARTURES).outcomes().keySet();
    }

    /** Whether the flag was seen and some data then wasn't. */
    private static boolean stale(Set<String> outcomes) {
        return outcomes.stream().anyMatch(o -> o.startsWith("1 ") && o.substring(2).contains("0"));
    }

    /** The ways {@code UnsafeArrays.mp} publishes its flag that order the data before it. */
    private static final List<String> PUBLISHING = List.of("ordered", "release", "volatile", "cas", "getAndSet", "getAndAdd", "vhRelease", "vhAcquire",
            "unsafeToVh", "wideOrdered", "wideRelease", "wideCas");

    /**
     * Message passing through Unsafe array elements, the data stored and loaded by Unsafe and the instructions
     * mixed: a release, volatile or atomic flag (either Unsafe, an element VarHandle at one end, a long in a byte[])
     * publishes it under every model; a plain or opaque one under none of the weak ones, where each stale read stays
     * reachable. Before each access was the model's, a plain Unsafe store or load went to memory beside the model, so
     * neither was ever stale, a VarHandle release wasn't taken by an Unsafe acquire, and a long ordered into a byte[]
     * was plain.
     */
    @Test
    void messagePassingThroughUnsafeArrays() {
        List<String> wrong = new java.util.ArrayList<>();
        for (ModelSetup model : ModelSetup.all()) {
            for (String how : PUBLISHING) {
                Set<String> seen = searched("mp", how, model, 2);
                if (stale(seen) || !seen.contains("1 1 1 1") || !seen.contains("0 0 0 0")) {
                    wrong.add(model + " " + how + " " + seen);
                }
            }
            for (String how : List.of("plain", "opaque")) {
                Set<String> seen = searchedBare("mp", how, model, 2);
                boolean forbidden = model.name().equals("SEQUENTIAL") || model.name().equals("X86_64");
                if (forbidden && stale(seen) || !forbidden && !model.name().equals(ModelSetup.typical(MemoryModel.X86_64).name())
                        && !(seen.stream().anyMatch(o -> o.startsWith("1 0")) && seen.stream().anyMatch(o -> o.matches("1 . 0 ."))
                        && seen.stream().anyMatch(o -> o.endsWith(" 0") && o.startsWith("1")))) {
                    wrong.add(model + " " + how + " " + seen);
                }
            }
        }
        assertEquals(List.of(), wrong);
    }

    /**
     * Read-read coherence on one element written and read through Unsafe, plain array accesses and an element
     * VarHandle, mixed: {@code 1 0} under no model. Before, an Unsafe read saw memory without the model knowing, so a
     * plain read after it could still go back to the old value.
     */
    @Test
    void readsOfAnElementStayCoherentWhicheverWayTheyAreMade() {
        List<String> wrong = new java.util.ArrayList<>();
        for (ModelSetup model : ModelSetup.all()) {
            for (String how : List.of("unsafe:unsafe:unsafe", "unsafe:unsafe:plain", "plain:unsafe:plain", "unsafe:plain:unsafe", "vh:unsafe:vh",
                    "unsafe:vh:unsafe", "unsafe:unsafe:opaque", "unsafe:opaque:plain")) {
                Set<String> seen = searched("corr", how, model, 2);
                if (!seen.equals(Set.of("0 0", "0 1", "1 1"))) {
                    wrong.add(model + " " + how + " " + seen);
                }
            }
        }
        assertEquals(List.of(), wrong);
    }

    /** An element of another type, part of one, across two, wide atomics in a byte[], a facade's unaligned accesses: the machine's bytes. */
    @Test
    void mixedAccessesToArraysAreTheirBytes() {
        for (ModelSetup model : ModelSetup.all()) {
            Outcome o = model.apply(Scenario.of(UnsafeArrays.class, "values")).run(Oracle.usual());
            assertEquals("ok", o.label(), model.name());
        }
    }

    /** SEQUENTIAL, X86_64 and X86_64 under the typical edition: x86's atomics. */
    private static final Set<String> X86 = Set.of("SEQUENTIAL", "X86_64", ModelSetup.typical(MemoryModel.X86_64).name());

    /**
     * Atomics on part of an element (the JDK's sub-word CAS, a CAS of the aligned word holding it) and on an element
     * as another type of its width are modelled under every model; one not aligned to its own width under SC and
     * TSO (x86's lock prefix), refused under the JMM and ARM (AArch64 faults on it). Before, all were refused.
     */
    @Test
    void atomicsOnPartOfAnElementOrAnotherTypeAreModelled() {
        List<String> wrong = new java.util.ArrayList<>();
        for (ModelSetup model : ModelSetup.all()) {
            Outcome o = model.apply(Scenario.of(UnsafeArrays.class, "atomics", "false")).run(Oracle.usual());
            if (!o.label().equals("ok")) {
                wrong.add(model + " aligned " + o.label());
            }
            o = model.apply(Scenario.of(UnsafeArrays.class, "atomics", "true")).run(Oracle.usual());
            if (X86.contains(model.name()) ? !o.label().equals("ok") : o.kind() != Outcome.Kind.UNSUPPORTED || !o.label().contains("not aligned to its width")) {
                wrong.add(model + " unaligned " + o.label());
            }
            for (String how : List.of("part", "aligned", "unaligned")) {
                if (how.equals("unaligned") && !X86.contains(model.name())) {
                    continue;
                }
                Set<String> seen = searched("counter", how, model, 2);
                if (!seen.equals(Set.of("4"))) {
                    wrong.add(model + " counter " + how + " " + seen);
                }
            }
        }
        assertEquals(List.of(), wrong);
    }

    /**
     * A wide access over several elements is single-copy atomic when aligned to its width, under every model; one
     * not aligned may be seen part made under the JMM and ARM, and under SC and TSO only with
     * {@code unalignedTearing} (x86 is atomic within a cache line, not across one).
     */
    @Test
    void wideAccessesAreAtomicOnlyWhenAligned() {
        List<String> wrong = new java.util.ArrayList<>();
        for (ModelSetup model : ModelSetup.all()) {
            for (String how : List.of("aligned", "ints", "unaligned", "odd")) {
                boolean aligned = how.equals("aligned") || how.equals("ints");
                Set<String> seen = searchedBare("wide", how, model, 2);
                if (seen.contains("torn") == (aligned || X86.contains(model.name())) || !seen.contains("-1")) {
                    wrong.add(model + " " + how + " " + seen);
                }
                if (X86.contains(model.name())) {
                    seen = model.apply(Scenario.of(UnsafeArrays.class, "wide", how)).edition(Edition.E2026_12_MINIMAL).unalignedTearing()
                            .explore(2, Reduction.NEEDED_DEPARTURES).outcomes().keySet();
                    if (seen.contains("torn") == aligned) {
                        wrong.add(model + " " + how + " unalignedTearing " + seen);
                    }
                }
            }
        }
        assertEquals(List.of(), wrong);
    }

    /**
     * Byte views ({@code byteArrayViewVarHandle}, {@code byteBufferViewVarHandle}) are the Unsafe accesses of their
     * type and mode: a release through one publishes, a plain one is published, under every model, in either byte
     * order, in a byte[], a heap or a direct buffer. Before, each was one step beside the model.
     */
    @Tag("reproducer")
    @Test
    void byteViewsAreModelAccesses() {
        List<String> wrong = new java.util.ArrayList<>();
        // From JDK 25 a byte[] view and a heap buffer's have plain access modes only, and so they do in a run.
        boolean byteArrayAtomics = hostByteArrayAtomics();
        List<String> hows = byteArrayAtomics ? List.of("le", "be", "heap", "direct", "dataLe", "dataBe")
                : List.of("direct", "dataLe", "dataBe");
        for (ModelSetup model : ModelSetup.all()) {
            Outcome o = model.apply(Scenario.of(examples.arrays.ViewPublish.class, "values", String.valueOf(byteArrayAtomics)))
                    .run(Oracle.usual());
            if (!o.label().equals("ok")) {
                wrong.add(model + " values " + o.label());
            }
            for (String how : hows) {
                Set<String> seen = model.apply(Scenario.of(examples.arrays.ViewPublish.class, "mp", how))
                        .explore(2, Reduction.NEEDED_DEPARTURES).outcomes().keySet();
                if (seen.contains("1 0") || !seen.contains("1 42")) {
                    wrong.add(model + " " + how + " " + seen);
                }
            }
        }
        assertEquals(List.of(), wrong);
    }

    private static boolean hostByteArrayAtomics() {
        try {
            java.lang.invoke.MethodHandles.byteArrayViewVarHandle(long[].class, java.nio.ByteOrder.LITTLE_ENDIAN).getAcquire(new byte[8], 0);
            return true;
        } catch (UnsupportedOperationException e) {
            return false;
        }
    }

    /** What isn't an element nor whole bytes of primitive elements, or an atomic not aligned to its width under ARM, is refused, saying what. */
    @Test
    void unmodelledArrayAccessesAreRefused() {
        List<String> wrong = new java.util.ArrayList<>();
        for (String how : List.of("outside", "referenceInPrimitive", "primitiveInReference", "unalignedCas", "unalignedPartCas")) {
            Outcome o = Scenario.of(UnsafeArrays.class, "refused", how).memoryModel(MemoryModel.ARM64).run(Oracle.usual());
            if (o.kind() != Outcome.Kind.UNSUPPORTED || !o.label().contains("Unsafe.")) {
                wrong.add(how + ": " + o.label());
            }
        }
        assertEquals(List.of(), wrong);
    }

    /** On the JVM too, a write through {@code Unsafe} reaches a static final field: Apache Ignite starts with two. */
    @Test
    @Tag("reproducer")
    void aStaticFinalFieldIsSetThroughUnsafe() throws Exception {
        String expected = "42 after 1099511627776 2.5 1.5 1048576 z -300 -3 true";
        for (MemoryModel model : MemoryModel.values()) {
            assertEquals(
                    expected,
                    Scenario.of(examples.UnsafeStaticFinals.class, "set").memoryModel(model).run(Oracle.usual()).label(),
                    model.name());
        }
        assertEquals(expected, examples.UnsafeStaticFinals.set());
    }

    /** The old value was read under X86_64: the store waited in the thread's buffer, where a final field's read didn't look. */
    @Test
    void aThreadReadsTheFinalFieldItHasJustSetThroughUnsafe() throws Exception {
        for (MemoryModel model : MemoryModel.values()) {
            assertEquals(
                    java.util.Set.of("after 2"),
                    Scenario.of(examples.UnsafeStaticFinals.class, "readAtOnce")
                            .memoryModel(model)
                            .explore(1)
                            .outcomes()
                            .keySet(),
                    model.name());
        }
        assertEquals("after 2", examples.UnsafeStaticFinals.readAtOnce());
    }

    /** A run initialised the class at its first use instead, and so set what the program had written since. */
    @Test
    @Tag("reproducer")
    void ensureClassInitializedInitialisesTheClassThere() {
        org.junit.jupiter.api.Assumptions.assumeTrue(Runtime.version().feature() < 22, "JDK 22 took it out");
        assertEquals(
                "before, initialised, after",
                Scenario.of(examples.UnsafeStaticFinals.class, "ensureInitialised").run(Oracle.usual()).label());
    }
}
