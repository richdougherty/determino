package nz.rd.determino;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import examples.jdk.Edges;
import examples.jdk.FailedInits;
import examples.jdk.IoEdges;
import examples.jdk.OwnSignatures;
import examples.jdk.JdkTour;
import examples.jdk.NullTexts;
import java.util.List;
import java.util.TimeZone;
import nz.rd.determino.run.Oracle;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * The edges of the JDK's threads, locks, queues and futures (a call with an interrupt pending, a wait of no time, a join
 * of a thread that hasn't started) are the same in a run as on the JVM that runs this
 * test, which each program is run on first.
 */
class SameAsTheJvmTest {
    @ParameterizedTest
    @Tag("reproducer")
    @ValueSource(
            strings = {"waits", "sleeps", "locks", "meetings", "queues", "futures", "threads", "monitors", "parks", "handlers"})
    void withTheJdksConcurrencyInside(String program) throws Exception {
        String jvm = (String) Edges.class.getMethod(program).invoke(null);
        Scenario s = Scenario.of(Edges.class, program).treat(Treatment.UNDER_TEST, "java.util.concurrent.**");
        assertEquals(jvm, s.run(Oracle.usual()).label());
    }

    @ParameterizedTest
    @ValueSource(strings = {"pipes", "files", "realPaths", "ownFileChannel", "nioPipes", "addresses", "sockets", "channels"})
    @Tag("reproducer")
    void ofIo(String program) throws Exception {
        OnLinux.same(
                "IoEdges." + program,
                () -> (String) IoEdges.class.getMethod(program).invoke(null),
                Scenario.of(IoEdges.class, program).run(Oracle.usual()).label());
    }

    @Test
    @Tag("reproducer")
    void aClassWhoseInitialiserFailed() throws Exception {
        String jvm = FailedInits.usedTwice();
        assertEquals(jvm, Scenario.of(FailedInits.class, "usedTwice").run(Oracle.usual()).label());
    }

    /** Its error came inside an InvocationTargetException. */
    @Test
    @Tag("reproducer")
    void aClassWhoseInitialiserFailsByReflection() throws Exception {
        String jvm = FailedInits.byReflection();
        assertEquals(jvm, Scenario.of(FailedInits.class, "byReflection").run(Oracle.usual()).label());
    }

    /** Many areas of the JDK, on one thread: digests, zip, serialization, formats, streams, reflection and more. */
    @ParameterizedTest
    @ValueSource(
            strings = {
                "digests", "mac", "aes", "gcm", "zip", "gzip", "serial", "records", "sorts", "streams", "collections", "text",
                "regex", "big", "nio", "io", "reflect", "time", "xml", "random", "misc"
            })
    void ofTheJdksAreas(String program) throws Exception {
        String jvm;
        TimeZone zone = TimeZone.getDefault();
        TimeZone.setDefault(TimeZone.getTimeZone("UTC")); // As in a run, wherever this machine is.
        try {
            jvm = (String) JdkTour.class.getMethod(program).invoke(null);
        } finally {
            TimeZone.setDefault(zone);
        }
        for (MemoryModel m : List.of(MemoryModel.SEQUENTIAL, MemoryModel.X86_64, MemoryModel.ARM64, MemoryModel.JMM)) {
            assertEquals(jvm, Scenario.of(JdkTour.class, program).memoryModel(m).run(Oracle.usual()).label(), m.name());
        }
        Scenario inside = Scenario.of(JdkTour.class, program).treat(Treatment.UNDER_TEST, "java.util.concurrent.**");
        assertEquals(jvm, inside.run(Oracle.usual()).label(), "with java.util.concurrent inside");
    }

    /** What a NullPointerException says: the hooks throw it, or the JVM does from the rewritten code. */
    @ParameterizedTest
    @EnumSource(MemoryModel.class)
    @Tag("reproducer")
    void whatANullsExceptionSays(MemoryModel model) throws Exception {
        assertEquals(
                NullTexts.all(),
                Scenario.of(NullTexts.class, "all").memoryModel(model).run(Oracle.usual()).label());
        assertEquals(
                NullTexts.ofATask(),
                Scenario.of(NullTexts.class, "ofATask")
                        .treat(Treatment.UNDER_TEST, "java.util.concurrent.**")
                        .memoryModel(model)
                        .run(Oracle.usual()).label());
        String jvm = assertThrows(NullPointerException.class, NullTexts::uncaught).getMessage();
        String run = Scenario.of(NullTexts.class, "uncaught").memoryModel(model).run(Oracle.usual()).label();
        assertTrue(run.contains("NullPointerException: " + jvm), run);
    }

    /**
     * Accepted: a stack trace has a line, not an instruction, so of two like calls on a line that would say different
     * things, a run says only what failed. (The JVM says of which: {@code because "on.text" is null}.)
     */
    @Test
    @Tag("reproducer")
    void ofTwoLikeCallsOnALineWhichWasNullIsLeftOut() throws Exception {
        String run = Scenario.of(NullTexts.class, "twoOnALine").run(Oracle.usual()).label();
        assertTrue(run.contains("Cannot invoke \"String.length()\""), run);
        assertFalse(run.contains("because"), run);
    }

    /** Methods of the JDK's interfaces that take or return what runs inside, implemented by the program: they are its own. */
    @ParameterizedTest
    @ValueSource(strings = {"implemented", "connected", "proxied", "thrown", "none"})
    @Tag("reproducer")
    void ofTheJdksInterfacesImplementedByTheProgram(String program) throws Exception {
        String jvm = (String) OwnSignatures.class.getMethod(program).invoke(null);
        for (MemoryModel model : new MemoryModel[] {MemoryModel.SEQUENTIAL, MemoryModel.JMM}) {
            Scenario s = Scenario.of(OwnSignatures.class, program)
                    .memoryModel(model)
                    .treat(Treatment.UNDER_TEST, "java.util.concurrent.**");
            assertEquals(jvm, s.run(Oracle.usual()).label());
        }
    }

    /**
     * On JDK 25 each label is asked for by its name, which for a class the run has its own copy of was the JDK's: a list
     * went to the switch's default.
     */
    @ParameterizedTest
    @ValueSource(strings = {"", "java.util.concurrent.**", "java.util.**"})
    @Tag("reproducer")
    void ofASwitchOverTheJdksTypes(String inside) {
        String jvm = examples.jdk.PatternSwitch.kinds();
        assertTrue(jvm.startsWith("[concurrent map, map, list of one, list, list, queue, set, sides 3"), jvm);
        for (MemoryModel model : new MemoryModel[] {MemoryModel.SEQUENTIAL, MemoryModel.JMM}) {
            Scenario s = Scenario.of(examples.jdk.PatternSwitch.class, "kinds").memoryModel(model);
            if (!inside.isEmpty()) {
                s = s.treat(Treatment.UNDER_TEST, inside);
            }
            assertEquals(jvm, s.run(Oracle.usual()).label());
        }
    }

    /** On JDK 25 the lambda had no method of its interface's types: they were the JDK's own classes. */
    @ParameterizedTest
    @ValueSource(strings = {"java.util.concurrent.atomic.**", "java.util.concurrent.**"})
    @Tag("reproducer")
    void ofLambdasMadeByCallingTheirFactory(String inside) throws Throwable {
        assertEquals("[b] [b] true 1 held", examples.names.MakesLambdas.made());
        assertEquals(
                "[b] [b] true 1 held",
                Scenario.of(examples.names.MakesLambdas.class, "made")
                        .treat(Treatment.UNDER_TEST, inside)
                        .run(Oracle.usual())
                        .label());
    }

    /** Under X86_64 the factory read its array of arguments before the thread's own stores to it had reached memory. */
    @ParameterizedTest
    @EnumSource(MemoryModel.class)
    @Tag("reproducer")
    void ofLambdasMadeByCallingTheirFactoryUnderEachModel(MemoryModel model) {
        assertEquals(
                "[b] [b] true 1 held",
                Scenario.of(examples.names.MakesLambdas.class, "made")
                        .memoryModel(model)
                        .run(Oracle.usual())
                        .label());
    }

    /** java.util, outside, as the default has it, and inside, all of it stepped through. */
    @ParameterizedTest
    @ValueSource(strings = {"java.util.concurrent.**", "java.util.*", "java.util.**"})
    @Tag("reproducer")
    void ofEverydayUseOfJavaUtil(String inside) {
        String jvm = examples.jdk.UtilTour.tour(null);
        assertFalse(jvm.contains("!java."), jvm);
        for (MemoryModel model : new MemoryModel[] {MemoryModel.SEQUENTIAL, MemoryModel.JMM}) {
            Scenario s = Scenario.of(examples.jdk.UtilTour.class, "tour", (Object) null).memoryModel(model).treat(Treatment.UNDER_TEST, inside);
            assertEquals(jvm, s.run(Oracle.usual()).label());
        }
    }

    /** What needs none of it inside: the hooks for it are others. */
    @ParameterizedTest
    @ValueSource(strings = {"waits", "sleeps", "threads", "monitors", "parks", "handlers"})
    @Tag("reproducer")
    void withItOutside(String program) throws Exception {
        String jvm = (String) Edges.class.getMethod(program).invoke(null);
        assertEquals(jvm, Scenario.of(Edges.class, program).run(Oracle.usual()).label());
    }
}
