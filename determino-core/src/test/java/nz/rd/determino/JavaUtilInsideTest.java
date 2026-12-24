package nz.rd.determino;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import nz.rd.determino.run.Oracle;
import nz.rd.determino.run.Outcome;
import nz.rd.determino.internal.sandbox.Program;
import org.junit.jupiter.api.Test;

/**
 * With java.util inside, the default ({@code JdkScopes.JAVA_UTIL_SURROGATES}), java.util's collections and
 * helpers are the run's own copies, quietly: a program's outcomes and steps are what they are with them outside.
 */
class JavaUtilInsideTest {

    private static Scenario of(String method) {
        return Scenario.of(examples.jdk.UtilInside.class, method);
    }

    /**
     * The same label and steps as with java.util outside. That setting is gone (-Ddetermino.jdkInside=none), so the
     * test gives what it gave, recorded while the two still agreed (and since then a step for each array handed to
     * Arrays.toString and the like, and one for each shared collection made into a string).
     */
    private static void same(String outside, java.util.function.Supplier<Scenario> s) {
        Outcome inside = s.get().run(Oracle.usual());
        assertEquals(Outcome.Kind.FINISHED, inside.kind(), inside.toString());
        assertEquals(outside, inside.label() + " " + inside.steps());
    }

    /**
     * Their own code, Collections' and Arrays' sorts included (Arrays.LegacyMergeSort makes a GetBooleanAction, which a
     * copy can't name: bridged), EnumSet's universe (through the JDK's internals) and a racy HashMap.
     */
    @Test
    void everydayCollectionsGiveWhatTheyGiveOutside() {
        same("the,sat,on cat..the the [2, 3] 1 2 CME 1 true [1, 2] 11", () -> Scenario.of(examples.jdk.RacyCollections.class, "everyday"));
        same("[7, 2] true [7, 2, 9] 2 2 [3, 8, 100, 101] {c=3} a10c30 ac [3, 1, 2] [0, 3, 1] 29885 false false 6", () -> Scenario.of(examples.jdk.RacyCollections.class, "everydayMore"));
        // hashMap is racy on purpose. This test compares what the collection does under the race, inside and outside,
        // so the concurrent-use check (which would report the race) is off for it.
        // Five of its steps are the map's uses: four puts and a size.
        same("size=4 15", () -> Scenario.of(examples.jdk.RacyCollections.class, "hashMap").with(Option.CONCURRENT_USE, "**", Treatment.ConcurrentUse.EXPLORED));
        same("[MON, WED] {WED=3} 7", () -> of("enums"));
    }

    /**
     * Under X86_64 the thread's stores to an array it has just written are let through before the copy of Arrays reads
     * it, as before the JDK's own Arrays did: a copy not stepped inside reads memory directly.
     */
    @Test
    void aCopyNotSteppedInsideReadsAnArrayAfterTheThreadsBufferedStores() {
        java.util.Set<String> outcomes = of("justWritten")
                .memoryModel(MemoryModel.X86_64)
                .explore(2, nz.rd.determino.run.Reduction.NEEDED_DEPARTURES)
                .outcomes()
                .keySet();
        assertEquals(java.util.Set.of("[1, 2, 3][x, y]"), outcomes);
    }

    /** A loop whose state is in a copy not stepped inside is working, as it was with the JDK's class outside: not a spin. */
    @Test
    void aLoopOverACopyNotSteppedInsideIsNotASpin() {
        same("drained 0 10022", () -> of("drains"));
    }

    /**
     * A copy not stepped inside that takes a real monitor (a {@code Collections.synchronized*} wrapper's mutex, Hashtable's methods)
     * takes the sandbox's on it first, as the JDK's class outside does: a thread holding the list's lock keeps another
     * thread's add out.
     */
    @Test
    void aSynchronizedListsLockKeepsAnAddOut() {
        java.util.Set<String> outcomes = of("lockedIteration")
                .explore(2, nz.rd.determino.run.Reduction.NEEDED_DEPARTURES)
                .outcomes()
                .keySet();
        assertEquals(java.util.Set.of("6 4", "10 4"), outcomes);
    }

    /** The same, by default, for Hashtable, which is always copied quietly. */
    @Test
    void aHashtablesLockKeepsAPutOut() {
        java.util.Set<String> outcomes = of("lockedHashtable")
                .explore(2, nz.rd.determino.run.Reduction.NEEDED_DEPARTURES)
                .outcomes()
                .keySet();
        assertEquals(java.util.Set.of("6 4", "10 4"), outcomes);
    }

    /**
     * A call into a copy not stepped inside (a HashMap, copied by default) lets the thread's buffered stores through first under
     * X86_64, as a call into the JDK's class outside does: its code writes memory directly, after them.
     */
    @Test
    void aCopyNotSteppedInsideWritesAfterTheThreadsBufferedStores() {
        // publishedInAMap is a data race on purpose (a put and a get with nothing ordering them); the test is about
        // x86 store order on that race, so the concurrent-use check (which would report it) is off for it.
        java.util.Set<String> outcomes = of("publishedInAMap")
                .memoryModel(MemoryModel.X86_64).with(Option.CONCURRENT_USE, "**", Treatment.ConcurrentUse.EXPLORED)
                .explore(2, nz.rd.determino.run.Reduction.NEEDED_DEPARTURES)
                .outcomes()
                .keySet();
        assertEquals(java.util.Set.of("-1", "1"), outcomes);
    }

    /** Collections.shuffle's own Random is seeded by the run: the same order in every run of a seed. */
    @Test
    void shuffleWithoutARandomIsTheSameEveryRun() {
        Scenario s = of("shuffle");
        String first = s.run(Oracle.random(3, 0.3)).label();
        for (int i = 0; i < 3; i++) {
            assertEquals(first, s.run(Oracle.random(3, 0.3)).label());
        }
    }

    /**
     * The copies are reused from run to run: ImmutableCollections' static initialiser keeps nothing of a run (its
     * CDS field is made final). Before, every run defined the group again, about 140 classes.
     */
    @Test
    void theCopiesAreReusedFromRunToRun() {
        boolean reuse = Program.reusesClasses();
        boolean shared = Program.sharesPrograms();
        Program.reuseClasses(true);
        Program.sharePrograms(false); // Counts this scenario's own loaders.
        try {
            Scenario s = Scenario.of(examples.jdk.RacyCollections.class, "everydayMore");
            for (int i = 0; i < 10; i++) {
                s.run(Oracle.random(i, 0.3));
            }
            assertTrue(s.program.loadersReused() >= 5, s.program.loaderCounts());
        } finally {
            Program.reuseClasses(reuse);
            Program.sharePrograms(shared);
        }
    }

    /** Collectors.toList's list is the run's ArrayList: the streams and collectors are copied with the collections. */
    @Test
    void aCollectorsListIsTheRunsArrayList() {
        same("[a, b] 4", () -> of("collectedList"));
    }
}
