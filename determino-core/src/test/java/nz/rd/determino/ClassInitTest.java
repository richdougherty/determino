package nz.rd.determino;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import examples.jdk.ClassInits;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import nz.rd.determino.run.Oracle;
import nz.rd.determino.run.Outcome;
import nz.rd.determino.run.SearchResult;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/** Class initialisation as JLS 12.4.2 has it, between the run's threads: its lock is a lock the run sees. */
class ClassInitTest {
    private static Map<String, Outcome> outcomes(String method, int seeds) {
        Scenario s = Scenario.of(ClassInits.class, method);
        Map<String, Outcome> seen = new TreeMap<>();
        for (long seed = 0; seed < seeds; seed++) {
            Outcome o = s.run(Oracle.random(seed, 0.5));
            seen.putIfAbsent(o.kind() == Outcome.Kind.FINISHED ? o.label() : o.kind().toString(), o);
        }
        return seen;
    }

    /**
     * {@code Class.forName(name, true, loader)} of a java.util.logging class initialises the run's copy, and leaves
     * the host's class alone.
     */
    @Test
    @SuppressWarnings("deprecation")
    void forNameOfALoggingClassLeavesTheHostsClassAlone() throws Exception {
        java.lang.reflect.Field f = sun.misc.Unsafe.class.getDeclaredField("theUnsafe");
        f.setAccessible(true);
        sun.misc.Unsafe u = (sun.misc.Unsafe) f.get(null);
        java.lang.reflect.Method uninitialised;
        try {
            uninitialised = sun.misc.Unsafe.class.getMethod("shouldBeInitialized", Class.class);
        } catch (NoSuchMethodException e) {
            org.junit.jupiter.api.Assumptions.abort("no Unsafe.shouldBeInitialized on this JDK");
            return;
        }
        Class<?> host = Class.forName("java.util.logging.FileHandler", false, null);
        org.junit.jupiter.api.Assumptions.assumeTrue((Boolean) uninitialised.invoke(u, host), "the host's FileHandler is initialised already");
        assertEquals("FileHandler", Scenario.of(ClassInits.class, "loggingByName").run(Oracle.usual()).label());
        assertTrue((Boolean) uninitialised.invoke(u, host), "the host's FileHandler was initialised");
    }

    /**
     * A static used through a subclass's name ({@code Sub.inherited()}, {@code Sub.count}, {@code Sub.NAME} of an
     * interface it implements) initialises the class that declares it, not {@code Sub} (JLS 12.4.1). Was: "Base Sub
     * Named | Base Sub Named", {@code Sub} initialised at its first mention.
     */
    @Test
    void aStaticUsedThroughASubclassInitialisesOnlyItsDeclaringClass() {
        assertEquals("Base Named | Base Named Sub, first 10",
                Scenario.of(examples.jdk.InheritedStatics.class, "throughTheSubclass").run(Oracle.usual()).label());
    }

    /** Probe R8: two classes whose initialisers need each other, a thread starting at each. */
    @Test
    void initialisersThatNeedEachOtherCanDeadlock() {
        Map<String, Outcome> seen = outcomes("cycle", 300);
        assertEquals(Set.of("A.X=2 B.Y=1", "A.X=1 B.Y=2", "DEADLOCK"), seen.keySet(), seen.toString());
        String detail = seen.get("DEADLOCK").detail();
        assertTrue(detail.contains("ClassInits$A") && detail.contains("ClassInits$B"), detail);
    }

    @Test
    void aThreadInitialisingAClassSeesItHalfDone() {
        assertEquals("B.Y=2 A.X=1", Scenario.of(ClassInits.class, "recursive").run(Oracle.usual()).label());
    }

    @Test
    void anInitialiserThatJoinsAThreadThatNeedsItsClassDeadlocks() {
        Outcome o = Scenario.of(ClassInits.class, "startsAndJoins").run(Oracle.usual());
        assertEquals(Outcome.Kind.DEADLOCK, o.kind(), o.kind() + " " + o.label() + " " + o.detail());
        assertTrue(o.detail().contains("ClassInits$Starter"), o.detail());
    }

    /** An initialiser runs step by step: what it publishes early can be seen half built. */
    @Test
    void whatAnInitialiserPublishesEarlyCanBeSeenHalfBuilt() {
        Set<String> seen = new TreeSet<>(outcomes("escapes", 200).keySet());
        assertTrue(seen.contains("reader=0 main=1"), seen.toString());
        assertTrue(seen.contains("reader=1 main=1") && seen.contains("reader=-1 main=1"), seen.toString());
    }

    @Test
    void aFailedInitialiserIsRememberedByEveryThread() {
        assertEquals("ExceptionInInitializerError<NumberFormatException> NoClassDefFoundError<ExceptionInInitializerError>",
                Scenario.of(ClassInits.class, "failed").run(Oracle.usual()).label());
    }

    /**
     * {@code Class.forName} of a class that needs an optional library's, which isn't there, is a {@code
     * NoClassDefFoundError} each time, as the program that catches it expects (commons-logging, and so Spring, looks
     * for its loggers so). Was an {@code IllegalStateException}.
     */
    @Test
    @Tag("reproducer")
    void aClassThatNeedsOneThatIsMissingIsTheJvmsErrorEachTime() throws Exception {
        ClassLoader without = withoutTheLibrary();
        String onTheJvm = (String) Class.forName("examples.jdk.OptionalLibrary", true, without).getMethod("scenario").invoke(null);
        assertEquals("NoClassDefFoundError: examples/jdk/OptionalLibrary$Absent, the same again, so ours", onTheJvm);
        assertEquals(onTheJvm, Scenario.of(without, "examples.jdk.OptionalLibrary", "scenario").run(Oracle.usual()).label());
        assertEquals("theirs", Scenario.of(examples.jdk.OptionalLibrary.class, "scenario").run(Oracle.usual()).label());
    }

    /** OptionalLibrary's classes, which name the library's class {@code Absent} instead: there is none. */
    private static ClassLoader withoutTheLibrary() {
        return new ClassLoader(ClassInitTest.class.getClassLoader()) {
            @Override
            protected Class<?> loadClass(String name, boolean resolve) throws ClassNotFoundException {
                if (!name.startsWith("examples.jdk.OptionalLibrary")) {
                    return super.loadClass(name, resolve);
                }
                Class<?> loaded = findLoadedClass(name);
                if (loaded != null) {
                    return loaded;
                }
                try (java.io.InputStream in = getResourceAsStream(name.replace('.', '/') + ".class")) {
                    if (in == null) {
                        throw new ClassNotFoundException(name);
                    }
                    byte[] b = in.readAllBytes();
                    return defineClass(name, b, 0, b.length);
                } catch (java.io.IOException e) {
                    throw new ClassNotFoundException(name, e);
                }
            }

            @Override
            public java.io.InputStream getResourceAsStream(String name) {
                java.io.InputStream in = super.getResourceAsStream(name);
                if (in == null || !name.startsWith("examples/jdk/OptionalLibrary")) {
                    return in;
                }
                try (in) {
                    java.nio.charset.Charset bytes = java.nio.charset.StandardCharsets.ISO_8859_1;
                    String c = new String(in.readAllBytes(), bytes).replace("$Theirs", "$Absent"); // The same length.
                    return new java.io.ByteArrayInputStream(c.getBytes(bytes));
                } catch (java.io.IOException e) {
                    throw new java.io.UncheckedIOException(e);
                }
            }
        };
    }

    /**
     * A JDK copy's initialiser runs unstepped (no step of its own, no switching inside but where it blocks); a thread
     * that needs the class while another is blocked inside its initialiser waits for it, as for any class, and doesn't
     * run the initialiser again. {@code UnsteppedInitWait$Slow} is the program's, made a copy's kind here (its initialiser unstepped), as a copy would be.
     */
    @Test
    @SuppressWarnings("unchecked")
    void aThreadWaitsForAnInitialiserNotSteppedInsideThatAnotherThreadIsBlockedIn() throws ReflectiveOperationException {
        Scenario s = Scenario.main(examples.reuse.UnsteppedInitWait.class);
        java.lang.reflect.Field unstepped = s.program.getClass().getDeclaredField("unsteppedInitialisers");
        unstepped.setAccessible(true);
        ((Set<String>) unstepped.get(s.program)).add("examples.reuse.UnsteppedInitWait$Slow");
        Set<String> seen = new TreeSet<>();
        for (long seed = 0; seed < 40; seed++) {
            Outcome o = s.run(Oracle.random(seed, 0.5));
            seen.add(o.kind() == Outcome.Kind.FINISHED ? o.label() : o.kind() + " " + o.detail());
        }
        assertEquals(Set.of("made 1 seen 1 1"), seen);
    }

    /** A class the program reads back from a stream is the run's own class, not the host's of the same name. */
    @Test
    void anObjectReadBackIsOfTheRunsOwnClass() {
        String out = Scenario.main(examples.reuse.SerialFields.class).run(Oracle.usual()).label();
        assertTrue(out.startsWith("x=1 "), out);
    }

    /**
     * Serialisation reads {@code serialPersistentFields} only if it is {@code private static final}: it stays final
     * where the run initialises its class, a program's ({@code y} isn't written) or a JDK copy's
     * ({@code ConcurrentHashMap}'s names fields it doesn't have: "no such field segments" if it were ignored).
     */
    @Test
    void serialPersistentFieldsStaysFinal() {
        assertEquals("x=1 y=0 {a=1} true", Scenario.main(examples.reuse.SerialFields.class).run(Oracle.usual()).label());
        assertEquals("x=1 y=0 {a=1} true",
                Scenario.main(examples.reuse.SerialFields.class).treat(Treatment.UNDER_TEST, JdkGroups.CONCURRENCY).run(Oracle.usual()).label());
    }

    /**
     * The run writes a class's static finals itself, outside {@code <clinit>}, so the rewriter makes them writable; to
     * the program's reflection they are final still, as on a JVM (the methods run here, on the host's class):
     * {@code getModifiers}, {@code accessFlags}, {@code toString}, {@code toGenericString}, and a {@code set} that
     * throws. Was: "public static, false, [PUBLIC, STATIC]...", and each set of a static final made.
     */
    @Test
    void reflectionSeesAStaticFinalAsFinal() throws Exception {
        assertEquals(examples.ReflectedFinals.modifiers(),
                Scenario.of(examples.ReflectedFinals.class, "modifiers").run(Oracle.usual()).label());
        assertEquals(examples.ReflectedFinals.sets(),
                Scenario.of(examples.ReflectedFinals.class, "sets").run(Oracle.usual()).label());
    }

    /**
     * An accepted gap: the JDK's own code, unseen,
     * asks the field itself, which isn't final. Here {@code String.valueOf(field)}; on a JVM "public static final".
     */
    @Test
    void theJdksOwnCodeSeesAStaticFinalAsNotFinal() {
        assertEquals("public static java.lang.Object examples.ReflectedFinals.OBJECT",
                Scenario.of(examples.ReflectedFinals.class, "byTheJdk").run(Oracle.usual()).label());
    }

    /**
     * A JDK copy's class is initialised where the JVM would (a static's use), not because an instance of it exists:
     * {@code Unsafe.allocateInstance} makes one without its constructor, before anything initialised its class.
     */
    @Test
    void anObjectMadeWithoutItsConstructorFindsItsClassInitialised() {
        assertEquals("true true",
                Scenario.main(examples.reuse.NoConstructor.class).treat(Treatment.UNDER_TEST, JdkGroups.CONCURRENCY).run(Oracle.usual()).label());
    }

    /**
     * Nothing changes a class once it is initialised, so nothing races with a thread's first use of it, and a search has
     * no more to try than if it had no initialiser. It was a step that a fence, say, seemed to race with.
     */
    @Test
    void aSearchTriesNothingAroundTheUseOfAClassInitialisedBefore() {
        for (MemoryModel m : List.of(MemoryModel.SEQUENTIAL, MemoryModel.X86_64, MemoryModel.ARM64)) {
            SearchResult with = uses("with", m), without = uses("without", m);
            assertEquals(without.outcomes().keySet(), with.outcomes().keySet(), m.toString());
            assertEquals(without.runs(), with.runs(), m.toString());
        }
    }

    private static SearchResult uses(String method, MemoryModel m) {
        return Scenario.of(examples.InitialisedBefore.class, method)
                .edition(Edition.E2026_12_MINIMAL)
                .memoryModel(m)
                .search()
                .bound(2)
                .run();
    }
}
