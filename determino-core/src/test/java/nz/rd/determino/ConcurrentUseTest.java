package nz.rd.determino;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import examples.jdk.HandedOut;
import examples.jdk.HandedOver;
import examples.jdk.SharedCollections;
import examples.jdk.SharedConstants;
import java.util.Map;
import java.util.Set;
import nz.rd.determino.internal.engine.SystemProperties;
import nz.rd.determino.internal.sandbox.Program;
import nz.rd.determino.run.Oracle;
import nz.rd.determino.run.Outcome;
import nz.rd.determino.run.Reduction;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * The concurrent-use check of NOT_THREAD_SAFE classes ({@code ConcurrentUse}, {@code concurrentUse}, on by default): two
 * threads' calls into one HashMap or ArrayList with no happens-before between them, one changing it, end the run
 * {@code CONCURRENT_USE}; calls ordered by any of the program's ways of ordering them never do.
 */
class ConcurrentUseTest {
    private static Scenario of(String method) {
        return Scenario.of(SharedCollections.class, method);
    }

    /** Every outcome within two departures of the usual run, by label. */
    private static Set<String> outcomes(Scenario s) {
        return s.explore(2, Reduction.NEEDED_DEPARTURES).outcomes().keySet();
    }

    private static void neverReported(Scenario s) {
        for (String o : outcomes(s)) {
            assertTrue(!o.startsWith(Outcome.Kind.CONCURRENT_USE.name()), o);
        }
    }

    @Test
    void twoThreadsPuttingIntoOneHashMapWithNoLockIsReported() {
        Outcome o = of("unlockedPuts").run(Oracle.usual());
        assertEquals(Outcome.Kind.CONCURRENT_USE, o.kind(), o.toString());
        assertEquals(
                "HashMap@t.1#1, a java.util.HashMap, which isn't thread-safe: HashMap.put on thread \"a\" at"
                        + " SharedCollections.lambda$unlockedPuts$0:32, and HashMap.put on thread \"b\" at"
                        + " SharedCollections.lambda$unlockedPuts$1:32, with no happens-before between them. If the program means it,"
                        + " concurrentUse(java.util.HashMap)=EXPLORED turns this check off for the class",
                o.detail());
    }

    @Test
    void anIteratorRacingAnAddIsReportedAgainstTheList() {
        Outcome o = of("iteratingWhileAdding").run(Oracle.usual());
        assertEquals(Outcome.Kind.CONCURRENT_USE, o.kind(), o.toString());
        assertTrue(o.detail().startsWith("ArrayList@"), o.detail());
        assertTrue(o.detail().contains("ArrayList.add on thread \"b\""), o.detail());
    }

    @Test
    void aProgramQueueExtendingAbstractQueueWithItsOwnLockIsNotReported() {
        neverReported(of("programQueueWithItsOwnLock"));
    }

    @Test
    void aProgramSubclassOfArrayListWithSynchronizedAddIsNotReported() {
        neverReported(of("programListWithSynchronizedAdd"));
    }

    /** Its size, inherited and read with no lock, races with the add its own lock guards: before, only "size=1" was found. */
    @Test
    @Tag("reproducer")
    void anInheritedCallWithNoLockIsReported() {
        Outcome o = of("programListWithSynchronizedAddAndPlainSize").run(Oracle.usual());
        assertEquals(Outcome.Kind.CONCURRENT_USE, o.kind(), o.toString());
        assertTrue(o.detail().contains("LockedList@"), o.detail());
        assertTrue(o.detail().contains(", a java.util.ArrayList, which isn't thread-safe"), o.detail());
        assertEquals(Set.of("size=0", "size=1"), outcomes(of("programListWithEverythingSynchronized")));
    }

    @ParameterizedTest
    @ValueSource(strings = {"its class", "a List", "its own method", "super", "an iterator"})
    @Tag("reproducer")
    void aProgramSubclassOfArrayListWithNoLockIsReportedAsAnArrayListIs(String how) {
        Outcome o = Scenario.of(SharedCollections.class, "programListWithNoLock", how).run(Oracle.usual());
        assertEquals(Outcome.Kind.CONCURRENT_USE, o.kind(), o.toString());
    }

    /** Names of calls that change the object, once left out. */
    @ParameterizedTest
    @ValueSource(strings = {"repeat", "nextInt", "nextLong", "nextDouble"})
    @Tag("reproducer")
    void aCallThatChangesTheObjectIsReported(String call) {
        Outcome o = Scenario.of(SharedCollections.class, "sameCall", call).run(Oracle.usual());
        assertEquals(Outcome.Kind.CONCURRENT_USE, o.kind(), o.toString());
    }

    @Test
    void aPlainArrayListSharedThroughAListVariableIsStillReported() {
        Outcome o = of("unlockedAddsThroughAListVariable").run(Oracle.usual());
        assertEquals(Outcome.Kind.CONCURRENT_USE, o.kind(), o.toString());
    }

    @Test
    void putsUnderALockAreNotReported() {
        neverReported(of("lockedPuts"));
    }

    @Test
    void aThreadsOwnHashCodeIsNotRunByTheCheck() {
        assertEquals("joined", of("interruptsAThreadWithItsOwnHashCode").run(Oracle.usual()).label());
    }

    @Test
    void aMapPublishedThroughAVolatileIsNotReported() {
        neverReported(of("volatilePublication"));
    }

    @Test
    void aMapUsedAfterJoiningItsWriterIsNotReported() {
        neverReported(of("afterJoin"));
    }

    @Test
    void aMapHandedOffThroughAConcurrentLinkedQueueIsNotReported() {
        neverReported(of("queueHandOff"));
    }

    @Test
    void aListHandedOffThroughAFutureIsNotReported() {
        neverReported(of("futureHandOff").treat(Treatment.UNDER_TEST, JdkGroups.CONCURRENCY));
    }

    @Test
    void concurrentReadsAreNotReported() {
        neverReported(of("concurrentReads"));
    }

    @Test
    void aMapPublishedThroughAFinalFieldIsNotReported() {
        neverReported(of("finalFieldPublication"));
    }

    /** An access-ordered LinkedHashMap's get moves the entry it finds, though its name says it reads: an LRU cache under a read lock. */
    @Test
    @Tag("reproducer")
    void getsFromAMapInAccessOrderAreReported() {
        Outcome o = of("accessOrderedGets").run(Oracle.usual());
        assertEquals(Outcome.Kind.CONCURRENT_USE, o.kind(), o.toString());
        assertTrue(o.detail().contains("LinkedHashMap.get on thread \"a\""), o.detail());
        assertEquals(Set.of("[1, 2]", "[2, 1]"), outcomes(of("accessOrderedGets").with(Option.CONCURRENT_USE, "**", Treatment.ConcurrentUse.EXPLORED)));
        neverReported(of("insertionOrderedGets"));
        neverReported(of("accessOrderedGetsUnderALock"));
    }

    /** A WeakHashMap isn't thread-safe, and its reads take out what has been collected: it was taken for a thread-safe class. */
    @Test
    @Tag("reproducer")
    void aWeakHashMapsReadsAreChanges() {
        for (String[] two : new String[][] {{"put", "put"}, {"put", "get"}, {"get", "get"}, {"size", "keys"}}) {
            Outcome o = weakMap(two[0], two[1], "none").run(Oracle.usual());
            assertEquals(Outcome.Kind.CONCURRENT_USE, o.kind(), o.toString());
            assertTrue(o.detail().contains("a java.util.WeakHashMap, which isn't thread-safe"), o.detail());
            neverReported(weakMap(two[0], two[1], "synchronizedMap"));
            neverReported(weakMap(two[0], two[1], "lock"));
        }
    }

    private static Scenario weakMap(String first, String second, String guard) {
        return Scenario.of(SharedCollections.class, "weakMap", first, second, guard);
    }

    /** What the JDK's code goes through or changes for the program, it uses: a static method's argument, or another's. */
    @Test
    void aCollectionGivenToTheJdkIsUsedByIt() {
        Outcome sort = of("sortingWhileAdding").run(Oracle.usual());
        assertEquals(Outcome.Kind.CONCURRENT_USE, sort.kind(), sort.toString());
        assertTrue(sort.detail().startsWith("ArrayList@"), sort.detail());
        assertTrue(sort.detail().contains("Collections.sort on thread \"a\" at SharedCollections."), sort.detail());
        Outcome copy = of("copyingWhileAdding").run(Oracle.usual());
        assertEquals(Outcome.Kind.CONCURRENT_USE, copy.kind(), copy.toString());
        assertTrue(copy.detail().contains("ArrayList.new on thread \"a\""), copy.detail());
        neverReported(of("copiesAndKeepsAtOnce"));
    }

    @Test
    void aSetFromAConcurrentMapSharedByTwoThreadsIsNotReported() {
        neverReported(of("setFromAConcurrentMap"));
    }

    /** A stack over a deque is as thread-safe as the deque. */
    @Test
    @Tag("reproducer")
    void aStackOverADequeIsReportedAgainstTheDequeAlone() {
        neverReported(of("lifoOverAConcurrentDeque"));
        Outcome o = of("lifoOverAPlainDeque").run(Oracle.usual());
        assertEquals(Outcome.Kind.CONCURRENT_USE, o.kind(), o.toString());
        assertTrue(o.detail().startsWith("ArrayDeque@"), o.detail());
    }

    /** A wrapper's use is a use of what it wraps: a set over a HashMap, shared with no lock, races on the map. */
    @Test
    void aSetFromAPlainMapSharedWithNoLockIsReportedAgainstTheMap() {
        Outcome o = of("setFromAPlainMap").run(Oracle.usual());
        assertEquals(Outcome.Kind.CONCURRENT_USE, o.kind(), o.toString());
        assertTrue(o.detail().startsWith("HashMap@"), o.detail());
        assertTrue(o.detail().contains("SetFromMap.add on thread \"b\""), o.detail());
    }

    @Test
    void anUnmodifiableViewReadWhileItsHashMapChangesIsReported() {
        Outcome o = of("unmodifiableViewOfAChangingMap").run(Oracle.usual());
        assertEquals(Outcome.Kind.CONCURRENT_USE, o.kind(), o.toString());
        assertTrue(o.detail().startsWith("HashMap@"), o.detail());
        assertTrue(o.detail().contains("UnmodifiableMap.get"), o.detail());
    }

    /** An immutable collection's use is never a race, a "change" it refuses or ignores included (Kafka's consumer). */
    @Test
    void anUnmodifiableViewOfTheEmptyListReadWhileItIsRemovedFromIsNotReported() {
        neverReported(of("unmodifiableViewOfTheEmptyList"));
    }

    @Test
    void anUnmodifiableViewOfAConcurrentMapIsNotReported() {
        neverReported(of("unmodifiableViewOfAConcurrentMap"));
    }

    /** A program class treated NOT_THREAD_SAFE: any of its methods may change its object, unless nothing can. */
    @Test
    @Tag("reproducer")
    void anObjectOfFinalPlainValuesIsNeverChanged() {
        Scenario s = Scenario.of(SharedConstants.class, "values").treat(Treatment.NOT_THREAD_SAFE, "examples.jdk.SharedConstants$Key");
        assertEquals(Set.of("read"), outcomes(s));
    }

    /** Accepted for now: two reads of a constant that holds an array are reported, as its methods may change that. */
    @Test
    @Tag("reproducer")
    void readsOfAConstantThatHoldsAnArrayAreReported() {
        Scenario s = Scenario.of(SharedConstants.class, "array").treat(Treatment.NOT_THREAD_SAFE, "examples.jdk.SharedConstants$Table");
        Outcome o = s.run(Oracle.usual());
        assertEquals(Outcome.Kind.CONCURRENT_USE, o.kind(), o.toString());
        assertTrue(o.detail().contains("a claim this use breaks, not a proven bug"), o.detail());
    }

    @Test
    void turnedOffNothingIsReported() {
        Map<String, ?> o = of("unlockedPuts").with(Option.CONCURRENT_USE, "**", Treatment.ConcurrentUse.EXPLORED).explore(2, Reduction.NEEDED_DEPARTURES).outcomes();
        assertEquals(Set.of("size=2"), o.keySet());
    }

    /** With the check off a use of a shared collection was no step: a search was over after one run, and said it was complete. */
    @Test
    @Tag("reproducer")
    void turnedOffASearchTriesTheUsesInEitherOrder() {
        for (String shared : new String[] {"list", "listByItsClass", "iterated", "inherited"}) {
            Scenario s = Scenario.of(examples.jdk.UnorderedUses.class, shared);
            assertTrue(outcomes(s).stream().anyMatch(o -> o.startsWith("CONCURRENT_USE")), shared);
            assertEquals(Set.of("none", "1"), outcomes(s.with(Option.CONCURRENT_USE, "**", Treatment.ConcurrentUse.EXPLORED)), shared);
        }
    }

    /** The same for a class of the program's that is called, not stepped inside. */
    @Test
    @Tag("reproducer")
    void turnedOffASearchTriesCallsOfAProgramsClassInEitherOrder() {
        String c = "examples.jdk.UnorderedUses$Cell";
        Scenario s = Scenario.of(examples.jdk.UnorderedUses.class, "cell").treat(Treatment.NOT_THREAD_SAFE, c);
        assertEquals(Set.of("none", "1"), outcomes(s.with(Option.CONCURRENT_USE, c, Treatment.ConcurrentUse.EXPLORED)));
    }

    /** Text, a hash and equality read a list that the JDK's code is given, or finds in another. */
    @Test
    @Tag("reproducer")
    void aListAskedForItsTextHashOrEqualityIsUsed() {
        for (String how : new String[] {"concatenated", "valueOf", "append", "format", "held", "hash", "heldHash", "equals", "objectsEquals", "heldEquals"}) {
            Scenario s = Scenario.of(examples.jdk.UnorderedUses.class, "asked", how);
            Set<String> found = outcomes(s);
            assertTrue(found.stream().anyMatch(o -> o.startsWith("CONCURRENT_USE") && o.contains("ArrayList")), how + " " + found);
            // Both places are the program's, also where the JDK's code did the reading.
            assertTrue(found.stream().allMatch(o -> !o.startsWith("CONCURRENT_USE") || o.split("UnorderedUses\\.lambda\\$asked").length == 3), how + " " + found);
            Scenario means = Option.with(s, "concurrentUse(java.util.ArrayList)=EXPLORED"); // As the report says.
            assertTrue(outcomes(means).stream().noneMatch(o -> o.startsWith("CONCURRENT_USE")), how);
            found = outcomes(s.with(Option.CONCURRENT_USE, "**", Treatment.ConcurrentUse.EXPLORED));
            assertEquals(2, found.size(), how + " " + found);
        }
    }

    /** A list compared with null, itself, a string or a set isn't read, and a deque compares and hashes by identity. */
    @Test
    @Tag("reproducer")
    void aComparisonThatReadsNoCollectionIsNoUse() {
        Set<String> found = outcomes(Scenario.of(examples.jdk.UnorderedUses.class, "notAsked"));
        assertTrue(found.stream().noneMatch(o -> o.startsWith("CONCURRENT_USE")), found.toString());
    }

    /** An iterator that two threads share is raced on itself, though each only reads the list; under a lock, or handed over, it isn't. */
    @Test
    @Tag("reproducer")
    void anIteratorTwoThreadsMoveOnIsReported() {
        Set<String> found = outcomes(Scenario.of(examples.jdk.UnorderedUses.class, "iteratorShared", ""));
        assertTrue(found.stream().anyMatch(o -> o.startsWith("CONCURRENT_USE(Itr@") && o.contains("java.util.ArrayList$Itr")), found.toString());
        assertEquals(Set.of("1 2", "2 1"), outcomes(Scenario.of(examples.jdk.UnorderedUses.class, "iteratorShared", "locked")));
        assertEquals(Set.of("1 2"), outcomes(Scenario.of(examples.jdk.UnorderedUses.class, "iteratorShared", "joined")));
    }

    /** A run that others foretell would be pruned is made all the same if it may end at another race: one race doesn't hide the other. */
    @Test
    @Tag("reproducer")
    void aSearchNamesBothOfTwoRaces() {
        Set<String> found = Scenario.of(examples.jdk.UnorderedUses.class, "twoRaces").search().bound(1).run().outcomes().keySet();
        assertTrue(found.stream().anyMatch(o -> o.contains("a java.util.ArrayList,")), found.toString());
        assertTrue(found.stream().anyMatch(o -> o.contains("a java.util.LinkedList,")), found.toString());
    }

    /** One race in each of its wordings: the add against the iterator's next, and against its hasNext. */
    @Test
    @Tag("reproducer")
    void aSearchNamesEachUseThatRaces() {
        Set<String> found = of("iteratingWhileAdding").search().bound(1).run().outcomes().keySet();
        assertTrue(found.stream().anyMatch(o -> o.contains("ArrayList$Itr.next on thread")), found.toString());
        assertTrue(found.stream().anyMatch(o -> o.contains("ArrayList$Itr.hasNext on thread")), found.toString());
    }

    /** An iterator of a set's is its map's, a view's owner is what it is a view of: before, neither met the other thread's add. */
    @ParameterizedTest
    @ValueSource(strings = {"HashSet", "LinkedHashSet", "TreeSet"})
    @Tag("reproducer")
    void aSetsIteratorIsAUseOfTheSet(String kind) {
        reportedAndItsHarmFound(Scenario.of(HandedOut.class, "iterator", kind), "a java.util." + kind + ",", "CME");
    }

    @Test
    @Tag("reproducer")
    void whatACollectionHandedOutIsAUseOfIt() {
        reportedAndItsHarmFound(Scenario.of(HandedOut.class, "headSet"), "a java.util.TreeSet,", "3");
        reportedAndItsHarmFound(Scenario.of(HandedOut.class, "descendingSet"), "a java.util.TreeSet,", "3");
        reportedAndItsHarmFound(Scenario.of(HandedOut.class, "enumeration"), "a java.util.ArrayList,", "CME");
    }

    /** Going through {@code Collections.synchronizedList}'s list without its lock: before, only the sums were found. */
    @Test
    @Tag("reproducer")
    void iteratingASynchronizedWrapperWithoutItsLockIsReported() {
        reportedAndItsHarmFound(Scenario.of(HandedOut.class, "synchronizedList"), "a java.util.ArrayList,", "CME");
        reportedAndItsHarmFound(Scenario.of(HandedOut.class, "synchronizedMapsKeys"), "a java.util.HashMap,", "CME");
    }

    @ParameterizedTest
    @ValueSource(strings = {"synchronizedListLocked", "synchronizedMapsKeysLocked", "synchronizedForEach", "synchronizedTwice"})
    void aSynchronizedWrapperUsedAsItSaysIsNotReported(String method) {
        neverReported(Scenario.of(HandedOut.class, method));
    }

    /** forEach goes on with its list after each call of the program's code: a change that waited for one of those meets it still. */
    @Test
    @Tag("reproducer")
    void forEachUsesItsListUntilItReturns() {
        reportedAndItsHarmFound(Scenario.of(HandedOut.class, "forEachBegun"), "a java.util.ArrayList,", "CME");
    }

    /** A search reports a race on {@code what}; and with the check off for all, finds what the race does. */
    private static void reportedAndItsHarmFound(Scenario s, String what, String does) {
        Set<String> found = outcomes(s);
        assertTrue(found.stream().anyMatch(o -> o.startsWith("CONCURRENT_USE") && o.contains(what)), found.toString());
        Set<String> explored = outcomes(s.with(Option.CONCURRENT_USE, "**", Treatment.ConcurrentUse.EXPLORED));
        assertTrue(explored.contains(does), explored.toString());
    }

    /** An opaque flag, or an exchange that only acquires, hands over nothing but itself: before, each counted as volatile. */
    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
        "setOpaque | getOpaque | none",
        "setOpaque | getVolatile | none",
        "setVolatile | getOpaque | none",
        "getAndSetAcquire | getAcquire | none",
        "setRelease | weakCompareAndSetRelease | none",
        "setOpaque | getAcquire | acquireFence",
        "atomic setOpaque | atomic get | none",
        "atomic lazySet | atomic getOpaque | none",
        "element setOpaque | element getAcquire | none",
        "element setRelease | element getOpaque | none",
    })
    @Tag("reproducer")
    void aFlagThatOrdersNothingHandsNothingOver(String raise, String look, String fence) {
        Outcome o = Scenario.of(HandedOver.class, "handOver", raise, look, fence).run(Oracle.usual());
        assertEquals(Outcome.Kind.CONCURRENT_USE, o.kind(), o.toString());
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
        "setVolatile | getVolatile | none",
        "setRelease | getAcquire | none",
        "getAndSetRelease | getAcquire | none",
        "compareAndSet | compareAndSet | none",
        "compareAndSet | failed compareAndSet | none",
        "releaseFence, setOpaque | getAcquire | none",
        "releaseFence, setOpaque | getOpaque | acquireFence",
        "setRelease | getOpaque | acquireFence",
        "setRelease | weakCompareAndSetRelease | acquireFence",
        "atomic lazySet | atomic get | none",
        "atomic incrementAndGet | atomic get | none",
        "atomic lazySet | atomic getOpaque | acquireFence",
        "element setRelease | element getAcquire | none",
        "element setRelease | element getOpaque | acquireFence",
    })
    void aFlagThatOrdersHandsAMapOver(String raise, String look, String fence) {
        neverReported(Scenario.of(HandedOver.class, "handOver", raise, look, fence));
    }

    /** A use through a method reference is reported at the line of the reference, in the method that has it. */
    @Test
    @Tag("reproducer")
    void aUseThroughAMethodReferenceIsReportedWhereTheReferenceIs() {
        Outcome o = Scenario.of(examples.jdk.UnorderedUses.class, "byReference").run(Oracle.usual());
        assertEquals(Outcome.Kind.CONCURRENT_USE, o.kind(), o.toString());
        assertTrue(o.detail().matches(".*ArrayList\\.clear on thread \"t\\.0\" at UnorderedUses\\.byReference:[1-9].*"), o.detail());
    }

    /**
     * Accepted, and said at {@link Reduction#NEEDED_DEPARTURES}: a use is no step, so a race is reported in one order of the
     * two, and not in the other too, after the output that comes before it there. The search checks itself by the class.
     */
    @Test
    @Tag("reproducer")
    void aReducedSearchReportsARaceInOneOrder() {
        Scenario s = Scenario.of(SharedCollections.class, "racesAndDies");
        assertEquals(2, races(s, Reduction.NONE, "off"));
        assertEquals(1, races(s, Reduction.NEEDED_DEPARTURES, "off"));
        assertEquals(1, races(s, Reduction.NEEDED_DEPARTURES, "checked"));
    }

    /** How many reports a search at bound 1 has, all of them of a race. */
    private static int races(Scenario s, Reduction reduction, String foresight) {
        String was = System.getProperty(SystemProperties.INTERNAL_SEARCH_FORESIGHT);
        System.setProperty(SystemProperties.INTERNAL_SEARCH_FORESIGHT, foresight);
        try {
            Set<String> found = s.search().bound(1).reduction(reduction).run().outcomes().keySet();
            assertTrue(found.stream().allMatch(o -> o.startsWith("CONCURRENT_USE")), found.toString());
            return found.size();
        } finally {
            if (was == null) {
                System.clearProperty(SystemProperties.INTERNAL_SEARCH_FORESIGHT);
            } else {
                System.setProperty(SystemProperties.INTERNAL_SEARCH_FORESIGHT, was);
            }
        }
    }
}
