package nz.rd.determino;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import examples.files.SharedFile;
import examples.jdk.Defaults;
import examples.jdk.DefaultsRead;
import examples.memory.ArrayViews;
import examples.memory.Handed;
import examples.memory.Holds;
import examples.memory.Inherits;
import examples.memory.Unsaid;
import examples.memory.Widths;
import examples.net.SharedSocket;
import examples.release.InterfaceInits;
import examples.threads.UnnamedThreads;
import java.util.List;
import java.util.Set;
import nz.rd.determino.run.Reduction;
import nz.rd.determino.run.SearchResult;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;

/** Accesses that did more to memory than their step said, so that a search missed outcomes, or did something else. */
class UnsaidEffectsTest {
    private static Scenario of(String method, MemoryModel model) {
        return Scenario.of(Unsaid.class, method)
                .edition(Edition.E2026_12_MINIMAL)
                .memoryModel(model);
    }

    private static Set<String> found(Scenario s, int bound, Reduction reduction) {
        SearchResult r = s.search().bound(bound).reduction(reduction).run();
        assertTrue(r.complete(), r.summary());
        return r.outcomes().keySet();
    }

    /**
     * The JVM writes a final field itself. Read through a reference that escaped the constructor, it may not have been
     * written yet, and on x86 it is written after the stores before it: the same outcomes as if it weren't final.
     */
    @Test
    @Tag("reproducer")
    void aFinalFieldIsWrittenInItsPlace() {
        for (MemoryModel m : new MemoryModel[] {MemoryModel.SEQUENTIAL, MemoryModel.X86_64}) {
            Set<String> plain = Set.of("-1 -1", "0 0", "0 1", "1 1");
            assertEquals(plain, found(of("leakedPlain", m), 2, Reduction.NEEDED_DEPARTURES));
            assertEquals(plain, found(of("leakedFinal", m), 2, Reduction.NEEDED_DEPARTURES));
            assertEquals(plain, found(of("leakedFinal", m), 2, Reduction.NONE));
        }
    }

    /** ARMv7's volatile load is {@code LDR; DMB}: two of them, of whatever fields, are in an order that others see. */
    @Test
    @Tag("reproducer")
    void aBarrierInAnAccessIsPartOfItsStep() {
        Set<String> all = Set.of("0 0 0", "0 0 1", "0 1 0", "0 1 1", "1 0 0", "1 0 1", "1 1 0", "1 1 1");
        assertEquals(all, found(of("barriersOfLoads", MemoryModel.ARM32), 3, Reduction.NEEDED_DEPARTURES));
    }

    /** The reader's two loads were made the other way round by C2: the second returns what a locked instruction replaced. */
    @ParameterizedTest
    @ValueSource(strings = {"fieldSwapped", "elementSwapped", "unsafeSwapped"})
    @Tag("reproducer")
    void aLoadScheduledAheadOfALockedInstruction(String method) {
        SearchResult r = Scenario.of(Unsaid.class, method)
                .edition(Edition.E2026_12_TYPICAL)
                .memoryModel(MemoryModel.X86_64)
                .search()
                .bound(3)
                .until(o -> o.label().equals("1 0"))
                .run();
        assertTrue(r.outcomes().containsKey("1 0"), r.outcomes().keySet() + " " + r.summary());
    }

    /** A compare-and-set of what was just read, with nobody else left: it compares references, as memory holds them. */
    @Test
    @Tag("reproducer")
    void equalBoxesAreTwoReferences() {
        for (MemoryModel m : new MemoryModel[] {MemoryModel.JMM, MemoryModel.ARM64}) {
            assertEquals(Set.of("true"), found(of("equalBoxes", m), 2, Reduction.NEEDED_DEPARTURES));
        }
    }

    /** Whether a read hoisted out of its loop is stale goes by identity, and its label calls none of the program's code. */
    @Test
    @Tag("reproducer")
    void aHoistedReadCallsNothingOfTheProgram() {
        Scenario s = Scenario.of(Unsaid.class, "hoistedReference")
                .edition(Edition.E2026_12_TYPICAL)
                .memoryModel(MemoryModel.SEQUENTIAL);
        assertEquals(Set.of("1", "2", "11", "12"), found(s, 2, Reduction.NEEDED_DEPARTURES));
    }

    /** What a search that tries every schedule finds, which a pruned one must too. */
    @Tag("reproducer")
    private static void prunedFindsAll(Class<?> program, String method, Set<String> expected, MemoryModel... models) {
        for (MemoryModel m : models) {
            Scenario s = Scenario.of(program, method)
                    .edition(Edition.E2026_12_MINIMAL)
                    .memoryModel(m);
            assertEquals(expected, found(s, 2, Reduction.NONE), method + " " + m);
            assertEquals(expected, found(s, 2, Reduction.NEEDED_DEPARTURES), method + " " + m);
        }
    }

    /** An int's bytes and those bytes singly are the same memory, though the steps name different locations. */
    @Test
    @Tag("reproducer")
    void accessesOfDifferentWidthsRace() {
        MemoryModel[] strong = {MemoryModel.SEQUENTIAL, MemoryModel.X86_64};
        prunedFindsAll(Widths.class, "wideStore", Set.of("0 0", "0 1", "1 1"), strong);
        prunedFindsAll(Widths.class, "wideSwap", Set.of("0 0", "0 1", "1 1"), strong);
        prunedFindsAll(Widths.class, "wideLoad", Set.of("0", "10000"), MemoryModel.values());
        prunedFindsAll(Widths.class, "direct", Set.of("0", "1"), MemoryModel.values());
    }

    /** The JVM runs an interface's static initialiser itself, whole: the use that starts it is a step that may do anything. */
    @ParameterizedTest
    @ValueSource(strings = {"called", "calledDirectly", "read"})
    @Tag("reproducer")
    void anInterfacesInitialiserRacesWithOtherThreads(String method) {
        prunedFindsAll(InterfaceInits.class, method, Set.of("0 1", "1 1"), MemoryModel.SEQUENTIAL, MemoryModel.X86_64);
    }

    /**
     * An interface with default methods is initialised by the JVM within the {@code new} of a class that inherits them,
     * before the run is asked. That is no step, but the search is told that it may touch anything.
     */
    @Test
    @Tag("reproducer")
    void anInitialiserRunForDefaultMethodsRacesWithOtherThreads() {
        prunedFindsAll(InterfaceInits.class, "inherited", Set.of("0 1", "1 1"), MemoryModel.SEQUENTIAL);
    }

    /** Making a thread is no step, but the search is told of the number it takes. */
    @ParameterizedTest
    @ValueSource(strings = {"names", "ids"})
    @Tag("reproducer")
    void whichThreadGotWhichNumberIsARace(String method) {
        prunedFindsAll(UnnamedThreads.class, method, Set.of("in order", "the other way"), MemoryModel.SEQUENTIAL);
    }

    /** A call that hands an array to the JDK's code is a step on its elements: a search finds the run where it comes last. */
    @ParameterizedTest
    @ValueSource(strings = {"fill", "sort", "toArray", "getChars", "fillAndHash", "fillMany", "asListSet"})
    @Tag("reproducer")
    void aCallOnAnArrayIsAStepOnItsElements(String method) {
        Scenario s = Scenario.of(Handed.class, method);
        assertEquals(Set.of("0", "1"), found(s, 1, Reduction.NEEDED_DEPARTURES));
        assertEquals(Set.of("0", "1"), found(s, 1, Reduction.NONE));
    }

    static List<String> writesOfAView() {
        return ArrayViews.writes();
    }

    /** So is one that writes the array through a view of it, or that has the program's lambda give it the array to fill. */
    @ParameterizedTest
    @MethodSource("writesOfAView")
    @Tag("reproducer")
    void aWriteThroughAViewIsAStepOnTheArraysElements(String how) {
        for (boolean readerFirst : new boolean[] {false, true}) {
            Scenario s = Scenario.of(ArrayViews.class, "written", how, readerFirst);
            assertEquals(Set.of("0", "1"), found(s, 1, Reduction.NEEDED_DEPARTURES));
            assertEquals(Set.of("0", "1"), found(s, 1, Reduction.NONE));
        }
    }

    /** {@code toArray(Integer[]::new)} fills an array that no other thread has: no step but the run's first and last. */
    @Test
    @Tag("reproducer")
    void anArrayMadeForTheCallTakesNoStep() {
        nz.rd.determino.run.Oracle usual = nz.rd.determino.run.Oracle.usual();
        assertEquals(2, Scenario.of(Handed.class, "ownArray").run(usual).steps());
        assertEquals(3, Scenario.of(Handed.class, "sharedArray").run(usual).steps());
    }

    /** {@code super.clone()} reads the object's fields; a reference is cleared by the program, or by a collection. */
    @ParameterizedTest
    @ValueSource(strings = {"superClone", "cleared", "collected"})
    @Tag("reproducer")
    void whatTheJvmReadsAndClearsIsAStep(String method) {
        Scenario s = Scenario.of(Handed.class, method).edition(Edition.E2026_12_MINIMAL).gc(0);
        assertEquals(Set.of("0", "1"), found(s, 1, Reduction.NONE));
        assertEquals(Set.of("0", "1"), found(s, 1, Reduction.NEEDED_DEPARTURES));
    }

    /**
     * A call that runs JDK code not stepped inside is a step however it gets there: by a method reference, through a class
     * that extends the JDK's, or from a JDK class that was brought inside by name ({@code CountDownLatch}, whose count is
     * its {@code AbstractQueuedSynchronizer}'s). So is one that has such code read a shared object it is given.
     */
    @ParameterizedTest
    @CsvSource({
        "reference, null, 1",
        "inherited, 0, 1",
        "superCall, false, true",
        "ownInterface, null, 1",
        "fromTheHost, 0, 1",
        "synchronizedMethods, 0, 1",
        "latch, 0, 1",
        "copied, 0, 1",
        "concatenated, [], [1]",
        "formatted, false, true",
        "joined, a, ab",
        "setFromMap, 0, 1",
        "checked, 0, 1",
        "lifo, 0, 1",
        "unmodifiable, 0, 1",
        "addedAll, 0, 1"
    })
    void aCallThatRunsTheJdksCodeIsAStep(String method, String before, String after) {
        Scenario s = Scenario.of(Inherits.class, method).edition(Edition.E2026_12_TYPICAL).memoryModel(MemoryModel.SEQUENTIAL);
        if (method.equals("latch")) {
            s = s.treat(Treatment.UNDER_TEST, "java.util.concurrent.CountDownLatch");
        }
        Set<String> all = Set.of(
                "3 true, 1 " + before,
                "3 true, 1 " + after,
                "3 true, 2 " + before,
                "3 true, 2 " + after,
                "2 true, 3 " + before,
                "2 true, 3 " + after);
        assertEquals(all, found(s, 2, Reduction.NONE));
        assertEquals(all, found(s, 2, Reduction.NEEDED_DEPARTURES));
    }

    /**
     * The text of a collection, an array, a record or an {@code Optional} is made of the texts of what it holds, by code
     * that isn't stepped inside; so is its hash, and its equality. Where one of those is an object that threads share, reading
     * it is a step, or a search misses the runs in which another thread changes it just before or just after.
     */
    @ParameterizedTest
    @CsvSource(
            delimiter = '|',
            value = {
                "list | [0] | [1]",
                "listsOwn | [0] | [1]",
                "arrayList | [0] | [1]",
                "view | [0] | [1]",
                "nested | [Optional[0]] | [Optional[1]]",
                "hashMap | {a=0} | {a=1}",
                "mapOf | {a=0} | {a=1}",
                "treeMap | {a=0} | {a=1}",
                "concurrentMap | {a=0} | {a=1}",
                "entry | a=0 | a=1",
                "optional | Optional[0] | Optional[1]",
                "optionals | Optional[0] | Optional[1]",
                "record | Pair[id=1, value=0] | Pair[id=1, value=1]",
                "recordsOwn | Pair[id=1, value=0] | Pair[id=1, value=1]",
                "formatted | [0] | [1]",
                "array | [0] | [1]",
                "deepArray | [[0]] | [[1]]",
                "linkedQueue | [0] | [1]",
                "blockingQueue | [0] | [1]",
                "reference | 0 | 1",
                "equality | false | true",
                "objectsEquals | false | true",
                "contains | false | true",
                "recordsEquality | false | true",
                "hash | false | true",
                "optionalsHash | false | true",
                "recordsHash | false | true"
            })
    @Tag("reproducer")
    void whatAHolderHoldsIsReadInAStep(String method, String before, String after) {
        Set<String> all = Set.of(
                "3, 1 " + before, "3, 1 " + after, "3, 2 " + before, "3, 2 " + after, "2, 3 " + before, "2, 3 " + after);
        Scenario s = Scenario.of(Holds.class, method).edition(Edition.E2026_12_TYPICAL).memoryModel(MemoryModel.SEQUENTIAL);
        assertEquals(all, found(s, 2, Reduction.NONE));
        assertEquals(all, found(s, 2, Reduction.NEEDED_DEPARTURES));
    }

    /** Two held are read one after the other, as the JDK's code does: another thread may change both in between. */
    @Test
    @Tag("reproducer")
    void anotherThreadMayComeBetweenTwoThatAreHeld() {
        for (Edition e : List.of(Edition.E2026_12_TYPICAL, Edition.E2026_12_MAXIMAL)) { // Not stepped inside, and stepped.
            Scenario s = Scenario.of(Holds.class, "between").edition(e).memoryModel(MemoryModel.SEQUENTIAL);
            assertEquals(Set.of("[0, 0]", "[1, 0]", "[0, 1]", "[1, 1]"), found(s, 2, Reduction.NEEDED_DEPARTURES), e.toString());
        }
    }

    /** Nothing shared is read by an atomic's own hash and equality, nor in what no holder of one makes: no step. */
    @Test
    @Tag("reproducer")
    void aHolderOfNothingSharedTakesNoStep() {
        Scenario s = Scenario.of(Holds.class, "identity").edition(Edition.E2026_12_TYPICAL).memoryModel(MemoryModel.SEQUENTIAL);
        assertEquals(Set.of("3, 1 true", "3, 2 true", "2, 3 true"), found(s, 2, Reduction.NEEDED_DEPARTURES));
        nz.rd.determino.run.Outcome plain =
                Scenario.of(Holds.class, "plain").memoryModel(MemoryModel.SEQUENTIAL).run(nz.rd.determino.run.Oracle.usual());
        assertEquals(List.of(Holds.plain()), plain.output());
        assertEquals(10, plain.steps());
    }

    /** A record's methods are linked by determino: they do as the JDK's. */
    @Test
    @Tag("reproducer")
    void aRecordsMethodsAreAsTheJdkMakesThem() {
        assertEquals(List.of(Holds.kinds()), Scenario.of(Holds.class, "kinds").run(nz.rd.determino.run.Oracle.usual()).output());
    }

    /** Two looks through a view, with nothing between, are two steps: another thread may come between them. */
    @Test
    @Tag("reproducer")
    void aViewIsLookedThroughAtEachCall() {
        for (Edition e : List.of(Edition.E2026_12_TYPICAL, Edition.E2026_12_MINIMAL)) { // The run's own view, and the host's.
            Scenario s = Scenario.of(Inherits.class, "lookedAtTwice").edition(e).memoryModel(MemoryModel.SEQUENTIAL);
            assertEquals(Set.of("0 0", "0 1", "1 1"), found(s, 2, Reduction.NEEDED_DEPARTURES), e.toString());
        }
    }

    /** The array of a call with varargs is made for it, and no other thread has it: its stores are steps, the call is none. */
    @Test
    @Tag("reproducer")
    void aVarargsArrayIsNotHandedOver() {
        assertEquals(4, Scenario.of(Handed.class, "varargs").run(nz.rd.determino.run.Oracle.usual()).steps());
    }

    /** A call on a StringBuilder left outside is no step, but two threads' use of one is reported; inside, it is searched. */
    @Test
    @Tag("reproducer")
    void aSharedBuilderIsReportedOrSearched() {
        Scenario s = Scenario.of(Handed.class, "builder");
        Set<String> reported = found(s, 1, Reduction.NEEDED_DEPARTURES);
        assertTrue(reported.stream().allMatch(o -> o.startsWith("CONCURRENT_USE")), reported.toString());
        assertEquals(Set.of("0", "1"), found(s.treat(Treatment.UNDER_TEST, JdkGroups.RACY_TEXT), 1, Reduction.NEEDED_DEPARTURES));
    }

    /**
     * Where an open file is, and whether it is open, belong to every step on it. A search compares a step with those of
     * other runs, where the same file is another object: it goes by the run's name for it.
     */
    @ParameterizedTest
    @CsvSource(
            delimiter = '|',
            textBlock =
                    """
                    read,read               | 97,98 98,97
                    seek,read               | ,97 ,100
                    where,read              | 0,97 1,97
                    seek,channel read       | ,97 ,100
                    truncate,where          | true,0
                    close,read              | ,97 ,IOException
                    close,channel read      | ,97 ,ClosedChannelException
                    close,is open           | ,true ,false
                    stream read,stream available | 97,5 97,6
                    truncate,stream available | true,1 true,6
                    """)
    void threadsThatShareAnOpenFileRace(String pair, String outcomes) {
        Scenario s = Scenario.of(SharedFile.class, "run", pair).edition(Edition.E2026_12_MINIMAL);
        Set<String> all = Set.of(outcomes.split(" "));
        assertEquals(all, found(s, 1, Reduction.NONE));
        assertEquals(all, found(s, 1, Reduction.NEEDED_DEPARTURES));
    }

    @Test
    @Tag("reproducer")
    void aStreamAndItsChannelAreOneOpenFile() {
        assertEquals("true false false Stream Closed", Scenario.of(SharedFile.class, "together").run(nz.rd.determino.run.Oracle.usual()).label());
    }

    /** So do a socket's: what is set on it, which ways are shut, and whether it is open. */
    @ParameterizedTest
    @CsvSource(
            delimiter = '|',
            textBlock =
                    """
                    read,end input          | -1, SocketException,
                    available,end input     | 1, 0, SocketException,
                    write,end output        | , SocketException,
                    end output,end output   | ,SocketException SocketException,
                    write,close             | , SocketException,
                    set timeout,close       | , SocketException,
                    set timeout,timeout     | ,0 ,5
                    configure,close channel | false, ClosedChannelException,
                    """)
    void threadsThatShareASocketRace(String pair, String outcomes) {
        Scenario s = Scenario.of(SharedSocket.class, "run", pair).edition(Edition.E2026_12_MINIMAL);
        Set<String> all = Set.of(outcomes.split(" "));
        assertEquals(all, found(s, 1, Reduction.NONE));
        assertEquals(all, found(s, 1, Reduction.NEEDED_DEPARTURES));
    }

    /** An attach is a step for the thread that selects, as a change of what a key waits for is. */
    @Test
    @Tag("reproducer")
    void aKeyMayBeSelectedBeforeItsAttachment() {
        Scenario s = Scenario.of(SharedSocket.class, "attachedLate").edition(Edition.E2026_12_MINIMAL);
        assertEquals(Set.of("null", "handler"), found(s, 2, Reduction.NEEDED_DEPARTURES));
    }

    /** A read of these is no step, so setting one is a step on anything: a search has the reader come before it and after. */
    @ParameterizedTest
    @CsvSource(delimiter = '|', textBlock = """
            locale | 1.5;1,5
            out    | 'printed ;kept'
            """)
    @Tag("reproducer")
    void settingADefaultRacesWithItsUse(String method, String outcomes) {
        Scenario s = Scenario.of(Defaults.class, method);
        Set<String> all = Set.of(outcomes.split(";"));
        assertEquals(all, found(s, 1, Reduction.NONE));
        assertEquals(all, found(s, 1, Reduction.NEEDED_DEPARTURES));
    }

    /**
     * A thread that reads what the process's threads share says so, if only to the search. It said nothing, and a search took
     * it for one that did nothing of note after a step of its own, and never had the other thread set the default first.
     */
    @ParameterizedTest
    @ValueSource(strings = {"out", "err", "in", "locale", "zone", "zoneProperty", "directory", "property", "properties", "integer", "urls", "security", "redirects", "caches", "images", "handler", "formatter"})
    @Tag("reproducer")
    void readingADefaultRacesWithItsSetting(String method) {
        Scenario s = Scenario.of(DefaultsRead.class, method);
        Set<String> both = Set.of("false", "true");
        assertEquals(both, found(s, 1, Reduction.NONE));
        assertEquals(both, found(s, 1, Reduction.NEEDED_DEPARTURES));
    }
}
