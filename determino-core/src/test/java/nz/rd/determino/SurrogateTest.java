package nz.rd.determino;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import examples.juc.SurrogateReach;
import java.util.Set;
import java.util.TreeSet;
import nz.rd.determino.internal.sandbox.Program;
import nz.rd.determino.run.Oracle;
import nz.rd.determino.run.Outcome;
import nz.rd.determino.run.Reduction;
import nz.rd.determino.run.SearchResult;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * The JDK's own java.util.concurrent, inside the sandbox: ReentrantLock, AbstractQueuedSynchronizer, Condition,
 * CountDownLatch and Semaphore as instrumented copies of the JDK's class files. As in {@code ConcurrencyBugsTest}, the
 * correct variant always gives its one result, a broken one something else.
 */
class SurrogateTest {
    private static final String[] JUC = {"java.util.concurrent.locks.*", "java.util.concurrent.CountDownLatch", "java.util.concurrent.Semaphore"};

    private static Scenario scenario(Class<?> c, String bug) {
        return Scenario.of(c, "scenario", bug).treat(Treatment.UNDER_TEST, JUC);
    }

    private static Set<String> random(Scenario s, int seeds) {
        Set<String> seen = new TreeSet<>();
        for (int seed = 0; seed < seeds; seed++) {
            seen.add(s.run(Oracle.random(seed, 0.3)).label());
        }
        return seen;
    }

    @Test
    void aReentrantLockExcludes() {
        Scenario locked = scenario(examples.juc.LockCounter.class, "NONE");
        assertEquals("count=10", locked.run(Oracle.usual()).label());
        assertEquals(Set.of("count=10"), random(locked, 40));
        // Every schedule within one departure, and there are many: the lock's own code is steps now.
        SearchResult all = locked.explore(1, Reduction.NEEDED_DEPARTURES);
        assertEquals(Set.of("count=10"), all.outcomes().keySet());
        assertTrue(all.runs() > 20, all.runs() + " runs");
        // One thread forgets to lock: a lost update.
        Set<String> unlocked = random(scenario(examples.juc.LockCounter.class, "ONE_UNLOCKED"), 60);
        assertTrue(unlocked.stream().anyMatch(o -> !o.equals("count=10")), unlocked.toString());
    }

    @Test
    void latchesConditionsAndSemaphoresWork() {
        assertEquals(Set.of("1 2 3"), random(scenario(examples.juc.Latches.class, "NONE"), 30));
        assertEquals(Set.of("xxxxxx"), random(scenario(examples.juc.ConditionBuffer.class, "NONE"), 30));
        assertEquals(Set.of("ok"), random(scenario(examples.juc.SemaphoreLimit.class, "NONE"), 30));
        assertEquals(Set.of("ok"), random(scenario(examples.juc.LockOrdering.class, "NONE"), 30));
    }

    @Test
    void theirMisusesFail() {
        for (Class<?> c : new Class<?>[] {examples.juc.Latches.class, examples.juc.ConditionBuffer.class,
                examples.juc.SemaphoreLimit.class, examples.juc.LockOrdering.class}) {
            String correct = random(scenario(c, "NONE"), 1).iterator().next();
            for (Object bug : c.getClasses()[0].getEnumConstants()) {
                if (bug.toString().equals("NONE")) {
                    continue;
                }
                Set<String> seen = random(scenario(c, bug.toString()), 150);
                assertTrue(seen.stream().anyMatch(o -> !o.equals(correct)), c.getSimpleName() + " " + bug + " never failed: " + seen);
            }
        }
    }

    @Test
    void theJdksConcurrentHashMapRunsInside() {
        // Its table is reached through Unsafe "offsets" into an array, its counters through field offsets, its
        // probe through ThreadLocalRandom (a surrogate with it), and one helper in a package java.base doesn't export.
        String[] map = {"java.util.concurrent.locks.*", "java.util.concurrent.ConcurrentHashMap", "java.util.concurrent.ThreadLocalRandom"};
        Scenario merge = Scenario.of(examples.juc.MapCounting.class, "scenario", "NONE").treat(Treatment.UNDER_TEST, map);
        assertEquals("w=6", merge.run(Oracle.usual()).label());
        assertEquals(Set.of("w=6"), random(merge, 40));
        assertEquals(Set.of("w=6"), random(Scenario.of(examples.juc.MapCounting.class, "scenario", "PUT_IF_ABSENT_COUNTER").treat(Treatment.UNDER_TEST, map), 40));
        // Each operation is atomic; get then put isn't.
        Set<String> getThenPut = random(Scenario.of(examples.juc.MapCounting.class, "scenario", "GET_THEN_PUT").treat(Treatment.UNDER_TEST, map), 60);
        assertTrue(getThenPut.stream().anyMatch(o -> o.matches("w=[1-5]")), getThenPut.toString());
        // The map's own code is steps: a schedule can stop a thread inside merge, about to take the bin's lock or to CAS the table.
        Outcome o = merge.run(Oracle.random(3, 0.3));
        assertTrue(o.schedule().toString().contains("ConcurrentHashMap"), o.schedule().toString());
    }

    @Test
    void aDeadlockThroughTheJdksLocksNamesThemAndTheirOwners() {
        Outcome dead = null;
        Scenario s = scenario(examples.juc.LockOrdering.class, examples.juc.LockOrdering.Bug.values()[1].toString());
        for (int seed = 0; seed < 200 && dead == null; seed++) {
            Outcome o = s.run(Oracle.random(seed, 0.3));
            dead = o.kind() == Outcome.Kind.DEADLOCK ? o : null;
        }
        assertTrue(dead != null, "none in 200");
        assertEquals(
                "main waits to join thread t1; t1 waits to lock ReentrantLock#1, held by t2; t2 waits to lock ReentrantLock#2, held by t1",
                dead.detail());
    }

    @Test
    void racyJdkCollectionsLoseWhatASharedOneIsGiven() {
        // The examples share a collection without a lock on purpose, and the test is about what the collection does
        // under the race (a lost add), so the concurrent-use check (which would report the race) is off for it.
        racyJdkCollectionsLoseWhatASharedOneIsGivenUnchecked();
    }

    private static Scenario racy(String method) {
        return Scenario.of(examples.jdk.RacyCollections.class, method).with(Option.CONCURRENT_USE, "**", Treatment.ConcurrentUse.EXPLORED);
    }

    private void racyJdkCollectionsLoseWhatASharedOneIsGivenUnchecked() {
        // Two threads add two entries each to a collection they share without a lock. Outside (the default) each call
        // is one step and nothing is ever lost; with racyJdkCollections() a search finds a lost add (or a broken one).
        for (String method : new String[] {"hashMap", "arrayList"}) {
            Scenario s = racy(method);
            assertEquals(Set.of("size=4"), s.explore(2, Reduction.NEEDED_DEPARTURES, 2_000).outcomes().keySet(), method);
            SearchResult inside = s.treat(Treatment.UNDER_TEST, JdkGroups.RACY_COLLECTIONS).explore(2, Reduction.NEEDED_DEPARTURES, 2_000);
            assertTrue(inside.outcomes().containsKey("size=3"), method + " " + inside.outcomes().keySet());
            assertEquals("size=4", s.treat(Treatment.UNDER_TEST, JdkGroups.RACY_COLLECTIONS).run(Oracle.usual()).label(), method);
        }
        for (String method : new String[] {"hashSet", "linkedList", "arrayDeque", "priorityQueue", "treeMap"}) {
            Set<String> inside = racy(method).treat(Treatment.UNDER_TEST, JdkGroups.RACY_COLLECTIONS)
                    .explore(2, Reduction.NEEDED_DEPARTURES, 2_000).outcomes().keySet();
            assertTrue(inside.stream().anyMatch(o -> !o.equals("size=4")), method + " " + inside);
        }
        // Ordinary use, through the JDK's own code around them, gives what it gives outside.
        for (String method : new String[] {"everyday", "everydayMore"}) {
            Scenario s = racy(method);
            Outcome outside = s.run(Oracle.usual());
            assertEquals(Outcome.Kind.FINISHED, outside.kind(), outside.label());
            assertEquals(outside.label(), s.treat(Treatment.UNDER_TEST, JdkGroups.RACY_COLLECTIONS).run(Oracle.usual()).label(), method);
            assertEquals(outside.label(), s.treat(Treatment.UNDER_TEST, JdkGroups.RACY_COLLECTIONS).treat(Treatment.UNDER_TEST, JdkGroups.CONCURRENCY).run(Oracle.usual()).label(), method);
        }
    }

    @Test
    void aCopyReachesWhatOnlyTheJdkMay() {
        // Was: IllegalAccessError, a copy's readObject reaching jdk.internal.access.JavaObjectInputStreamAccess, and
        // the Hashtable copy (not stepped inside) calling Collections.synchronizedSet(Set, Object) (package-private); then
        // UnsupportedOperationException (setVolatile), CopyOnWriteArraySet's readObject setting its final field with Unsafe.
        String expected = "cowal=[1, 2] pbq=3 cowas=[5] keys=[a] entries=[a=1] values=[1]";
        assertEquals(expected, Scenario.of(SurrogateReach.class, "reach").treat(Treatment.UNDER_TEST, JdkGroups.CONCURRENCY).run(Oracle.usual()).label());
        assertEquals("keys=[a] entries=[a=1] values=[1]", Scenario.of(SurrogateReach.class, "hashtable").run(Oracle.usual()).label());
    }

    /**
     * A copy of SimpleDateFormat formats through the JDK's final methods as the JDK's own does. On JDK 25 those take a
     * fast path for a format of java.text's own, calling package-private methods a copy can't override, and threw
     * "Subclasses should override this method" (HostAgent's PACKAGE_CHECKERS).
     */
    @Test
    void aCopiedSimpleDateFormatFormatsThroughTheJdksFinalMethods() {
        Scenario s = Scenario.of(examples.jdk.RacyText.class, "formats");
        Outcome outside = s.run(Oracle.usual());
        assertEquals("1970 1970 1970", outside.label(), outside.toString());
        Outcome inside = s.treat(Treatment.UNDER_TEST, JdkGroups.RACY_TEXT).run(Oracle.usual());
        assertEquals("1970 1970 1970", inside.label(), inside.toString());
    }

    @Test
    void racyJdkTextLosesWhatASharedBuilderOrFormatIsGiven() {
        // Two threads append to one StringBuilder: outside, that is reported, or each append is one step and nothing is lost; inside
        // (racyJdkText), an append is lost or overruns the array the other grew.
        Scenario sb = Scenario.of(examples.jdk.RacyText.class, "stringBuilder");
        assertEquals(Outcome.Kind.CONCURRENT_USE, sb.run(Oracle.usual()).kind());
        Set<String> outside = sb.with(Option.CONCURRENT_USE, "java.lang.StringBuilder", Treatment.ConcurrentUse.EXPLORED)
                .explore(2, Reduction.NEEDED_DEPARTURES, 2_000)
                .outcomes()
                .keySet();
        assertEquals(Set.of("4 abcd", "4 cdab"), outside);
        SearchResult inside = sb.treat(Treatment.UNDER_TEST, JdkGroups.RACY_TEXT).explore(2, Reduction.NEEDED_DEPARTURES, 2_000);
        assertTrue(inside.outcomes().keySet().stream().anyMatch(o -> o.equals("2 ab") || o.equals("2 cd")), inside.outcomes().keySet().toString());
        // An append fills the builder's array through a method of String's outside, a step on the array: without it, a loss was missed.
        assertEquals(sb.treat(Treatment.UNDER_TEST, JdkGroups.RACY_TEXT).explore(2, Reduction.NONE, 2_000).outcomes().keySet(), inside.outcomes().keySet());
        // Before JDK 25 an append read the builder's fields as it went, and could write past the array the other
        // thread grew. From 25 it works on local copies of value, coder and count, and writes them back at the end:
        // an append is still lost, but never overruns (the copy is the host JDK's own code).
        boolean overruns = inside.outcomes().keySet().stream().anyMatch(o -> o.contains("ArrayIndexOutOfBoundsException"));
        assertEquals(Runtime.version().feature() < 25, overruns, inside.outcomes().keySet().toString());
        // Two threads format with one SimpleDateFormat: outside, that is reported, or each call is one step; inside, one can get the
        // other's year. (Its calendar is outside, each call one step: random schedules find it.)
        Scenario f = Scenario.of(examples.jdk.RacyText.class, "simpleDateFormat");
        assertEquals(Outcome.Kind.CONCURRENT_USE, f.run(Oracle.usual()).kind());
        Scenario unchecked = f.with(Option.CONCURRENT_USE, "java.text.SimpleDateFormat", Treatment.ConcurrentUse.EXPLORED);
        assertEquals(Set.of("1970 2010"), random(unchecked, 100));
        Set<String> formatted = random(f.treat(Treatment.UNDER_TEST, JdkGroups.RACY_TEXT), 100);
        assertTrue(formatted.contains("1970 1970") || formatted.contains("2010 2010"), formatted.toString());
        // Ordinary use, through the JDK's own code around them, gives what it gives outside.
        Scenario everyday = Scenario.of(examples.jdk.RacyText.class, "everyday");
        Outcome plain = everyday.run(Oracle.usual());
        assertEquals(Outcome.Kind.FINISHED, plain.kind(), plain.label());
        assertEquals(plain.label(), everyday.treat(Treatment.UNDER_TEST, JdkGroups.RACY_TEXT).run(Oracle.usual()).label());
        assertEquals(plain.label(), everyday.treat(Treatment.UNDER_TEST, JdkGroups.RACY_TEXT).treat(Treatment.UNDER_TEST, JdkGroups.RACY_COLLECTIONS).treat(Treatment.UNDER_TEST, JdkGroups.CONCURRENCY).run(Oracle.usual()).label());
    }

    /**
     * A copy's {@code writeObject} that has just filled a collection for the stream to write: the stream, outside the run,
     * read its size from memory while the last store to it was still in the thread's buffer, and wrote one element fewer.
     */
    @Test
    @Tag("reproducer")
    void aCopyThatSerializesWritesWhatItsThreadStored() {
        assertEquals(
                Set.of("3"),
                Scenario.of(SurrogateReach.class, "queueWrittenAndRead")
                        .edition(Edition.E2026_12_MAXIMAL)
                        .memoryModel(MemoryModel.X86_64)
                        .spuriousCasFailures(false)
                        .explore(1)
                        .outcomes()
                        .keySet());
    }
}
