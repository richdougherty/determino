package nz.rd.determino;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import examples.arrays.Copies;
import examples.arrays.CopyThenFlag;
import examples.arrays.CopyThenVolatileFlag;
import examples.arrays.OverlappingCopyMemory;
import examples.arrays.OwnStoresThroughViews;
import examples.arrays.OwnStoresToInherited;
import examples.arrays.OwnStoresToJdk;
import examples.arrays.TornSnapshot;
import examples.arrays.UnsafeThenFlag;
import examples.arrays.WideUnsafe;
import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.util.Set;
import java.util.TreeSet;
import nz.rd.determino.run.Oracle;
import nz.rd.determino.run.Outcome;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/** Arrays: every element its own location, bulk copies element by element. */
class ArraysTest {

    private static Scenario main(Class<?> c, String... args) {
        return Scenario.main(c, args);
    }

    private static Set<String> outcomes(Scenario s, int seeds) {
        Set<String> seen = new TreeSet<>();
        for (int seed = 0; seed < seeds; seed++) {
            Outcome o = s.run(Oracle.random(seed, 0.3));
            if (o.kind() == Outcome.Kind.PRUNED) {
                continue; // A discarded run (a promise load buffering made and no thread kept): not an outcome, as in LibRuns.
            }
            assertEquals(Outcome.Kind.FINISHED, o.kind(), o.label());
            seen.add(o.label().strip());
        }
        return seen;
    }

    @Test
    void anArraycopyIsNotAFence() {
        Set<String> plain = outcomes(main(CopyThenFlag.class).memoryModel(MemoryModel.JMM), 80);
        assertTrue(plain.contains("1 2") && plain.size() > 1, "expected stale elements after a plain flag: " + plain);
        assertEquals(Set.of("1 2"), outcomes(main(CopyThenVolatileFlag.class).memoryModel(MemoryModel.JMM), 80));
    }

    /** The JDK's own code reads memory: under TSO, the thread's buffered stores must reach it before the call. */
    @Test
    void theJdkSeesTheThreadsOwnStoresToAnArray() {
        for (MemoryModel model : MemoryModel.values()) {
            assertEquals(Set.of("ab ab ab hi ab substring"), outcomes(main(OwnStoresToJdk.class).memoryModel(model), 20), model.name());
        }
    }

    /**
     * The same where the call names a class of the program's, which inherits the JDK's code. Before, under X86_64 a program's
     * exception given its stack threw a NullPointerException, as logstash-logback-encoder's do.
     */
    @Test
    @Tag("reproducer")
    void theJdksInheritedCodeSeesTheThreadsOwnStoresToAnArray() {
        for (MemoryModel model : MemoryModel.values()) {
            assertEquals(Set.of("C.m(f:1) z"), outcomes(main(OwnStoresToInherited.class).memoryModel(model), 20), model.name());
        }
    }

    /**
     * The same through what the model doesn't see element by element: a view the JDK made over the array earlier (a
     * list, a heap buffer, given to a channel too, a stream), a byte-view VarHandle, an unaligned Unsafe access. Under
     * TSO, with schedules that hold the buffer back, the thread still sees its own stores, and none of them lands on
     * top of a later write through the view.
     */
    @Test
    void theJdkSeesTheThreadsOwnStoresThroughAView() {
        for (MemoryModel model : MemoryModel.values()) {
            assertEquals(Set.of(OwnStoresThroughViews.EXPECTED), outcomes(main(OwnStoresThroughViews.class).memoryModel(model), 100), model.name());
        }
    }

    /**
     * Finals of an object published through an array element, by any store and read by a volatile, acquire or
     * plain read, are seen under every model (JLS 17.5; HotSpot's barrier at the constructor's end). Found by the
     * JCTools pilot: a plain {@code Unsafe.putObject} into an array was no write
     * in the model, so under ARM the finals were seen as defaults ({@code 02}, {@code 10}).
     */
    @Test
    void finalsPublishedThroughAnArrayAreSeen() {
        java.util.List<String> wrong = new java.util.ArrayList<>();
        for (MemoryModel model : MemoryModel.values()) {
            for (String how : new String[] {"plain", "vhPlain", "unsafePlain", "unsafePlainRead", "unsafeOrdered", "unsafeVolatile", "internalRelease",
                    "unsafeCas"}) {
                Set<String> seen = Scenario.of(examples.arrays.FinalViaArray.class, "run", how).memoryModel(model)
                        .explore(2, nz.rd.determino.run.Reduction.NEEDED_DEPARTURES).outcomes().keySet();
                if (!seen.equals(Set.of("null", "12"))) {
                    wrong.add(model + " " + how + " " + seen);
                }
            }
        }
        assertEquals(java.util.List.of(), wrong);
    }

    /**
     * WRC through Unsafe array elements: {@code 1 1 0} is forbidden on x86 and ARMv8 (multi-copy atomic). Before each
     * Unsafe element access was the model's, ARM reached it (the plain store was no write in the model, so nothing
     * ordered it after b's acquire); in the JCTools pilot MpmcArrayQueue.relaxedPeek then returned an item whose
     * payload was unwritten.
     */
    @Test
    void wrcThroughUnsafeArrays() {
        for (ModelSetup model : new ModelSetup[] {ModelSetup.of(MemoryModel.X86_64), ModelSetup.of(MemoryModel.ARM64), ModelSetup.typical(MemoryModel.ARM64)}) {
            Set<String> seen = model.apply(Scenario.of(examples.arrays.WrcUnsafe.class, "run"))
                    .explore(3, nz.rd.determino.run.Reduction.NEEDED_DEPARTURES).outcomes().keySet();
            assertTrue(!seen.contains("1 1 0"), model + " " + seen);
        }
    }

    @Test
    void anArraycopyIsNotAtomic() {
        Set<String> sc = outcomes(main(TornSnapshot.class), 120);
        assertTrue(sc.contains("1 0"), "expected a torn snapshot under SC: " + sc);
        assertTrue(sc.contains("0 0") && sc.contains("1 1"), "" + sc);
    }

    @Test
    void copiesBehaveAsTheJvmsDo() throws Exception {
        ByteArrayOutputStream host = new ByteArrayOutputStream();
        PrintStream out = System.out;
        System.setOut(new PrintStream(host, true));
        try {
            Copies.main(new String[0]);
        } finally {
            System.setOut(out);
        }
        Outcome o = main(Copies.class).run(Oracle.usual());
        assertEquals(Outcome.Kind.FINISHED, o.kind(), o.label());
        assertEquals(host.toString().lines().toList(), o.output());
    }

    @Test
    void unsafeWritesIntoAByteArrayAreItsElementsWrites() {
        for (String how : new String[] {"putLong", "copyMemory"}) {
            Set<String> seen = outcomes(main(UnsafeThenFlag.class, how).memoryModel(MemoryModel.JMM), 80);
            assertTrue(seen.contains("1 1") && seen.size() > 1, how + ": expected stale bytes after a plain flag: " + seen);
            assertEquals(Set.of("1 1"), outcomes(main(UnsafeThenFlag.class, how), 30), how);
        }
    }

    /** HotSpot's copyMemory is a memmove: an overlapping copy within one array reads no element it has written. */
    @Test
    void anOverlappingCopyMemoryWithinOneArrayCopiesAsMemmove() {
        for (MemoryModel model : MemoryModel.values()) {
            assertEquals(Set.of("[1, 1, 2, 3] [2, 3, 4, 4]"), outcomes(main(OverlappingCopyMemory.class).memoryModel(model), 5), model.name());
        }
    }

    /**
     * An aligned wide Unsafe access is single-copy atomic, as HotSpot's are: racing putLongs (or putInts) into the
     * same bytes are read whole, one or the other, under every model, never torn into bytes of both.
     */
    @Test
    void anAlignedWideUnsafeAccessIsAtomic() {
        for (String how : new String[] {"long", "int"}) {
            String one = how.equals("int") ? "1010101" : "101010101010101";
            String two = one.replace('1', '2');
            for (MemoryModel model : MemoryModel.values()) {
                Set<String> seen = outcomes(main(WideUnsafe.class, how).memoryModel(model), 150);
                assertEquals(Set.of("0 9", one + " 9", two + " 9"), seen, how + " " + model);
            }
        }
    }
}
