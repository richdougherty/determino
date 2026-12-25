package nz.rd.determino;

import static org.junit.jupiter.api.Assertions.assertEquals;

import examples.gc.Heap;
import examples.gc.HostHeld;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.Files;
import java.nio.file.Path;
import javax.tools.ToolProvider;
import nz.rd.determino.run.Oracle;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * The run's own tracing collector ({@code preciseGc()}): roots from statics, live frames and what the memory model
 * could still return; a modelled heap ({@code heapSize}), out of which a leak runs at the same allocation every seed;
 * dead locals kept to their frame's end or freed at their last use; finalization on a Finalizer thread of the run's.
 * The References scenarios of {@link GcTest}, Guava's {@code FinalizableReferenceQueue}, finalizers and cleaners, and
 * objects the host holds, which come back after a collection.
 */
class PreciseGcTest {
    private static String run(Scenario s) {
        return s.run(Oracle.usual()).label();
    }

    private static String precise(String method, Object... args) {
        return run(Scenario.of(examples.gc.References.class, method, args).preciseGc());
    }

    /** The References scenarios of {@link GcTest}, with the run's own collector deciding what has died. */
    @Test
    void theRunsOwnCollectorClearsWhatIsUnreachableAndNothingElse() {
        assertEquals("cleared", precise("dropped"));
        assertEquals("kept", precise("reachable"));
        assertEquals("kept", precise("soft")); // No memory pressure: System.gc() keeps soft references.
        assertEquals("outer cleared, inner cleared", precise("chain"));
        assertEquals("both enqueued", precise("queued"));
        assertEquals("cleaned", precise("cleaned", "OK"));
        assertEquals("never cleaned", precise("cleaned", "CAPTURES_SELF"));
    }

    @Test
    void aWeakCacheLosesAnEntryNobodyHoldsUnderTheRunsOwnCollector() {
        Scenario bug = Scenario.of(examples.gc.References.class, "cache", "BUG").preciseGc().gc(0.05);
        nz.rd.determino.run.Outcome found = null;
        for (int seed = 0; seed < 300 && found == null; seed++) {
            nz.rd.determino.run.Outcome o = bug.run(Oracle.random(seed, 0.3));
            found = o.label().equals("entry vanished") ? o : null;
        }
        org.junit.jupiter.api.Assertions.assertNotNull(found, "never found in 300 runs");
        assertEquals("entry vanished", bug.replay(found.schedule()).label(), "its schedule replays");
        Scenario fixed = Scenario.of(examples.gc.References.class, "cache", "FIXED").preciseGc().gc(0.05);
        for (int seed = 0; seed < 40; seed++) {
            assertEquals("hit", fixed.run(Oracle.random(seed, 0.3)).label(), "seed " + seed);
        }
    }

    @Test
    void anObjectTheHostHoldsCanBeShownAgainAfterACollection() {
        assertEquals("same", run(Scenario.of(HostHeld.class, "runtime")));
        assertEquals("same lambda", run(Scenario.of(HostHeld.class, "lambda")));
    }

    @Test
    void aBranchBetweenNewAndItsConstructorStillVerifies() {
        assertEquals("yes0", run(Scenario.of(HostHeld.class, "branchInConstructorArgs", true)));
        assertEquals("saw 2", run(Scenario.of(HostHeld.class, "spliterator").treat(Treatment.UNDER_TEST, JdkGroups.CONCURRENCY)));
    }

    // ---- the heap: OutOfMemoryError as a property of the run, not of the schedule or the host ----

    @Test
    void aLeakRunsOutOfHeapAtTheSameAllocationEverySeedAndClearsSoftReferencesFirst() {
        Scenario s = Scenario.of(Heap.class, "exhaust").heapSize(1 << 20);
        String first = s.run(Oracle.usual()).label();
        org.junit.jupiter.api.Assertions.assertTrue(first.startsWith("soft cleared, kept "), first);
        for (long seed = 1; seed < 8; seed++) {
            assertEquals(first, s.run(Oracle.random(seed, 0.3)).label(), "seed " + seed);
        }
    }

    /**
     * What was on the operand stack is let go when the stack is empty, not only at the next line: here each program is one
     * line, and its class has no line numbers.
     */
    @Test
    @Tag("reproducer")
    void whatWasOnTheStackIsLetGoWithinALine(@TempDir Path dir) throws Exception {
        Path source = Files.writeString(dir.resolve("OneLine.java"), """
                import java.lang.ref.WeakReference;
                public class OneLine {
                    static Object field;
                    static WeakReference<Object> last;
                    static Object collect(Object o) { last = new WeakReference<>(o); System.gc(); return null; }
                    static String was(WeakReference<Object> r) { return r.get() == null ? "cleared" : "kept"; }
                    public static String made() { WeakReference<Object> r = new WeakReference<>(new Object()); System.gc(); return was(r); }
                    public static String array() { WeakReference<Object> r = new WeakReference<>(new int[3]); System.gc(); return was(r); }
                    public static String local() { Object o = new Object(); WeakReference<Object> r = new WeakReference<>(o); o = null; System.gc(); return was(r); }
                    public static String dropped() { field = new Object(); WeakReference<Object> r = new WeakReference<>(field); field = null; System.gc(); return was(r); }
                    public static String returned() { WeakReference<Object> r = new WeakReference<>(Integer.toHexString(12345)); System.gc(); return was(r); }
                    public static String held() { Object o = new Object(); WeakReference<Object> r = new WeakReference<>(o); System.gc(); return was(r) + (o == null); }
                    public static String onTheStack() { return new Object().equals(collect(new Object())) + was(last) + new int[] {1, System.identityHashCode(collect(field))}.length; }
                }
                """);
        assertEquals(0, ToolProvider.getSystemJavaCompiler().run(null, null, null, "-g:none", "-d", dir.toString(), source.toString()));
        try (URLClassLoader program = new URLClassLoader(new URL[] {dir.toUri().toURL()}, getClass().getClassLoader())) {
            for (String method : new String[] {"made", "array", "local", "dropped", "returned"}) {
                assertEquals("cleared", run(Scenario.of(program, "OneLine", method).preciseGc()), method);
            }
            assertEquals("keptfalse", run(Scenario.of(program, "OneLine", "held").preciseGc()));
            assertEquals("falsekept2", run(Scenario.of(program, "OneLine", "onTheStack").preciseGc()));
        }
    }

    @Test
    void whatOnlyADeadFrameHeldIsReclaimed() {
        assertEquals("reclaimed", run(Scenario.of(Heap.class, "reclaimed").preciseGc()));
    }

    @Test
    void theGuestSeesTheModelledHeapThroughRuntime() {
        assertEquals("free shrank by 65552", run(Scenario.of(Heap.class, "memory").heapSize(1 << 20)));
    }

    @Test
    void aDeadLocalIsKeptToItsFramesEndOrFreedAtItsLastUseAsConfigured() {
        // Two answers the JLS permits: an interpreter's frame, and a compiled one's.
        assertEquals("kept", run(Scenario.of(Heap.class, "deadLocal").preciseGc()));
        assertEquals("cleared", run(Scenario.of(Heap.class, "deadLocal").shortLivedLocals()));
        // And everything that must stay reachable stays reachable under the stricter one.
        for (long seed = 0; seed < 10; seed++) {
            Oracle o = seed == 0 ? Oracle.usual() : Oracle.random(seed, 0.3);
            assertEquals("kept", Scenario.of(examples.gc.References.class, "reachable").shortLivedLocals().run(o).label());
            assertEquals("hit", Scenario.of(examples.gc.References.class, "cache", "FIXED").shortLivedLocals().gc(0.05).run(o).label());
        }
        // Liveness through loops, not the last read in the bytecode: no compiler knows i < 3 ends.
        assertEquals("kept", run(Scenario.of(examples.gc.Reachability.class, "loop").shortLivedLocals()));
        assertEquals("kept", run(Scenario.of(examples.gc.Reachability.class, "syncMethod").shortLivedLocals()));
        assertEquals("kept", run(Scenario.of(examples.gc.Reachability.class, "syncBlock").shortLivedLocals()));
        assertEquals("cleared", run(Scenario.of(examples.gc.Reachability.class, "monitorTemps").shortLivedLocals()));
    }

    @Test
    void anInjectedOutOfMemoryErrorClearsSoftReferencesToo() {
        Scenario s = Scenario.of(Heap.class, "injectedOom").preciseGc().faults(0, "*", Fault.OUT_OF_MEMORY);
        assertEquals("soft cleared, caught", s.run(FaultsTest.faultAt("new examples.gc.Heap$Chunk", 1)).label());
    }

    // ---- reachability the object graph alone decides ----

    private static String reach(String method) {
        return run(Scenario.of(examples.gc.Reachability.class, method).preciseGc());
    }

    @Test
    void stringsBoxesAndJdkCollectionsHoldWhatTheyHold() {
        assertEquals("kept", reach("stringField"));
        assertEquals("num kept, payload kept", reach("numberField"));
        assertEquals("kept size 1", reach("arrayList"));
    }

    @Test
    void aReferenceReachableOnlyThroughASoftReferentIsStillProcessed() {
        assertEquals("weak cleared", reach("weakInsideSoft"));
    }

    @Test
    void heldMonitorsKeepTheirObjectsAndFinishedOnesDont() {
        assertEquals("kept", reach("loop"));
        assertEquals("kept", reach("syncMethod"));
        assertEquals("kept", reach("syncBlock"));
        assertEquals("cleared", reach("monitorTemps"));
    }

    @Test
    void theRewritingForTheCollectorVerifiesAndHostHeldObjectsComeBack() {
        assertEquals("same", run(Scenario.of(HostHeld.class, "runtime").preciseGc()));
        assertEquals("same lambda", run(Scenario.of(HostHeld.class, "lambda").preciseGc()));
        assertEquals("yes0", run(Scenario.of(HostHeld.class, "branchInConstructorArgs", true).preciseGc()));
        assertEquals("saw 2", run(Scenario.of(HostHeld.class, "spliterator").treat(Treatment.UNDER_TEST, JdkGroups.CONCURRENCY).preciseGc()));
    }

    // ---- real libraries' own shapes ----

    @Test
    void guavasFinalizableReferenceQueueCleansDroppedConnectionsAndOnlyThose() {
        assertEquals("cleaned, registry empty", run(Scenario.of(examples.gc.Frq.class, "connection", "FIXED").preciseGc()));
        assertEquals("never cleaned, registry holds 1", run(Scenario.of(examples.gc.Frq.class, "connection", "BUG").preciseGc()));
        assertEquals("all 8 cleaned", run(Scenario.of(examples.gc.Frq.class, "churn").preciseGc()));
    }

    // ---- finalization (JLS 12.6), on the run's own Finalizer thread ----

    private static String fin(String method, Object... args) {
        return run(Scenario.of(examples.gc.Finalize.class, method, args).preciseGc());
    }

    @Test
    void finalizersRunOnceForDroppedResourcesAndFindNothingForClosedOnes() {
        assertEquals("finalizer closed it", fin("closed", "DROPPED"));
        assertEquals("closed once, finalizer idle", fin("closed", "CLOSED"));
        assertEquals("both finalized once", fin("once"));
    }

    @Test
    void aResurrectingFinalizerSavesItsObjectAndNeverRunsAgain() {
        for (long seed = 0; seed < 10; seed++) {
            assertEquals("resurrected, finalized 1 once", Scenario.of(examples.gc.Finalize.class, "resurrected").preciseGc()
                    .run(seed == 0 ? Oracle.usual() : Oracle.random(seed, 0.3)).label(), "seed " + seed);
        }
    }

    @Test
    void aFinalizerRunsBeforeTheObjectsCleaner() {
        assertEquals("finalizer before cleaner", fin("beforeCleaner"));
    }

    @Test
    void aWeakReferenceToAFinalizableObjectClearsWhileItsFinalizerIsPending() {
        assertEquals("weak cleared, finalized", fin("weakClearedWhileFinalizerPending"));
    }

    @Test
    void aFinalizerNeverRunsOnAReachableObject() {
        assertEquals("finalized 0 times while reachable", reach("finInList"));
        assertEquals("finalized 0 while reachable from a static",
                run(Scenario.of(examples.gc.Reachability.class, "operandStack").preciseGc().gc(1.0)));
    }

    /**
     * JDK 22 took {@code sun.misc.Unsafe.shouldBeInitialized} out, and without it the collector read the statics of a
     * class that was only loaded: asking for its fields linked it, and a class that can't link threw out of the
     * guest's {@code System.gc()} (on JDK 25, Netty's {@code Log4JLogger}: NoClassDefFoundError for Log4j's Priority).
     * Such a class was never initialised, and holds nothing. On JDK 21 the check skips it, and this passes either way.
     */
    @Test
    void aClassThatWasLoadedButCantBeLinkedDoesntStopACollection() {
        ClassLoader source = new ClassLoader(PreciseGcTest.class.getClassLoader()) {
            @Override
            public java.io.InputStream getResourceAsStream(String name) {
                return name.equals("examples/gc/Unlinked.class") ? new java.io.ByteArrayInputStream(unlinked())
                        : super.getResourceAsStream(name);
            }
        };
        assertEquals("collected", run(Scenario.of(source, examples.gc.Unlinkable.class.getName(), "loadedOnly", "examples.gc.Unlinked").preciseGc()));
    }

    /** {@code class Unlinked { static GoneB cast(GoneA a) { return a; } }}: verifying it loads GoneB, which isn't there. */
    private static byte[] unlinked() {
        org.objectweb.asm.ClassWriter w = new org.objectweb.asm.ClassWriter(0);
        w.visit(org.objectweb.asm.Opcodes.V17, org.objectweb.asm.Opcodes.ACC_PUBLIC | org.objectweb.asm.Opcodes.ACC_SUPER,
                "examples/gc/Unlinked", null, "java/lang/Object", null);
        org.objectweb.asm.MethodVisitor m = w.visitMethod(org.objectweb.asm.Opcodes.ACC_STATIC, "cast",
                "(Lexamples/gc/GoneA;)Lexamples/gc/GoneB;", null, null);
        m.visitCode();
        m.visitVarInsn(org.objectweb.asm.Opcodes.ALOAD, 0);
        m.visitInsn(org.objectweb.asm.Opcodes.ARETURN);
        m.visitMaxs(1, 1);
        m.visitEnd();
        w.visitEnd();
        return w.toByteArray();
    }

    @Test
    void withoutTheRunsOwnCollectorAFinalizerNeverRunsAndTheHostNeverRunsIt() {
        assertEquals("closed=0", run(Scenario.of(examples.gc.Finalize.class, "closed", "DROPPED").gc(0)));
    }

    @Test
    void underAWeakMemoryModelTheCollectorKeepsWhatAStaleReadCouldStillReturn() {
        // Sound whatever the model: what is reachable stays, what was dropped by a frame's return goes.
        for (java.util.function.UnaryOperator<Scenario> model : java.util.List.<java.util.function.UnaryOperator<Scenario>>of(
                s -> s.memoryModel(MemoryModel.JMM), s -> s.memoryModel(MemoryModel.X86_64), s -> s.memoryModel(MemoryModel.ARM64))) {
            assertEquals("kept", run(model.apply(Scenario.of(examples.gc.References.class, "reachable")).preciseGc()));
            assertEquals("cleared", run(model.apply(Scenario.of(examples.gc.References.class, "dropped")).preciseGc()));
            assertEquals("kept size 1", run(model.apply(Scenario.of(examples.gc.Reachability.class, "arrayList")).preciseGc()));
            for (long seed = 1; seed < 10; seed++) {
                assertEquals("hit", model.apply(Scenario.of(examples.gc.References.class, "cache", "FIXED")).preciseGc().gc(0.05)
                        .run(Oracle.random(seed, 0.3)).label(), "seed " + seed);
            }
        }
    }

    /** A reference cleared to an object the host still holds: the collection was observably wrong, and the run says so. */
    @Test
    void aClearedReferenceToAnObjectTheHostHoldsEndsTheRun() {
        nz.rd.determino.run.Outcome o = Scenario.of(HostHeld.class, "weakToHostHeld").preciseGc().run(Oracle.usual());
        assertEquals(nz.rd.determino.run.Outcome.Kind.UNSUPPORTED, o.kind(), o.label());
        org.junit.jupiter.api.Assertions.assertTrue(o.detail().contains("collector freed a java.lang.Runtime"), o.detail());
    }

    /** A reference on the operand stack is a root, as on every JVM, under shortLivedLocals and for a field's value. */
    @Test
    void aReferenceOnTheOperandStackIsARoot() {
        assertEquals("kept", run(Scenario.of(examples.gc.Reachability.class, "lastUseOnTheStack").shortLivedLocals()));
        assertEquals("kept", run(Scenario.of(examples.gc.Reachability.class, "fieldOnTheStack").preciseGc()));
    }

    /**
     * What only a thread-local, a method handle or JDK code given a callback holds is held: a reference to it used to be
     * cleared, and the run went on.
     */
    @Test
    @Tag("reproducer")
    void whatAThreadLocalAHandleOrTheJdkHoldsIsKept() {
        for (String how : new String[] {"threadLocal", "inheritable", "initial", "bound", "inserted", "wrapped"}) {
            assertEquals("kept", run(Scenario.of(examples.gc.Holders.class, "kept", how).preciseGc()), how);
        }
        assertEquals("cleared", run(Scenario.of(examples.gc.Holders.class, "kept", "removed").preciseGc()));
        assertEquals("kept, then cleared", run(Scenario.of(examples.gc.Holders.class, "anotherThreads").preciseGc()));
        assertEquals("kept, payload", run(Scenario.of(examples.gc.Holders.class, "notStarted").preciseGc()));
    }
}
