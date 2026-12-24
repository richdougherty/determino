package nz.rd.determino.internal.sandbox;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.concurrent.ConcurrentHashMap;
import nz.rd.determino.RulesForTests;
import nz.rd.determino.internal.scope.JdkScopes;
import nz.rd.determino.internal.scope.Treatment;
import org.junit.jupiter.api.Test;

/**
 * How each kind of class is treated ({@link Program#treatment}), as the switches resolve for well-known classes: the
 * decisions once spread over several lists and kinds, now one value per class.
 */
class TreatmentTest {
    private static final String SURROGATE = Program.SURROGATE;

    /** A program bringing {@code underTest} inside, its NOT_THREAD_SAFE classes' use checked or not. */
    private static Program program(List<String> underTest, boolean usesChecked) {
        Rewriting r = Rewriting.NONE.withSurrogates(underTest);
        return new Program(
                TreatmentTest.class.getClassLoader(), usesChecked ? r : r.withTreatments(List.of(UNCHECKED)));
    }

    /** The concurrent-use check off: {@code concurrentUse(**)=EXPLORED}. */
    private static final Rewriting.TreatmentRule UNCHECKED = new Rewriting.TreatmentRule(
                nz.rd.determino.Option.CONCURRENT_USE,
                nz.rd.determino.internal.scope.Scope.parse("**"),
                nz.rd.determino.Treatment.ConcurrentUse.EXPLORED);

    /** With the concurrent-use check off ({@code concurrentUse(**)=EXPLORED}): the unchecked treatments. */
    private static Program program(List<String> underTest) {
        return program(underTest, false);
    }

    @Test
    void theProgramsOwnClassesAreUnderTest() {
        assertEquals(Treatment.UNDER_TEST, OldTreatments.of(program(List.of()).view("com/acme/Foo")));
        assertEquals(Treatment.UNDER_TEST, OldTreatments.of(program(List.of()).view("com/acme/Foo$Bar")));
    }

    @Test
    void theHashCollectionsAreCopiesNotSteppedInside() {
        Program p = program(List.of());
        assertEquals(Treatment.NOT_THREAD_SAFE_UNCHECKED, OldTreatments.of(p.view(SURROGATE + "java/util/HashMap")));
        assertEquals(
                Treatment.NOT_THREAD_SAFE_UNCHECKED, OldTreatments.of(p.view(SURROGATE + "java/util/HashMap$Node")), "with its outer class");
        assertEquals(Treatment.THREAD_SAFE, OldTreatments.of(p.view(SURROGATE + "java/util/concurrent/ConcurrentHashMap")));
        assertEquals(Treatment.THREAD_SAFE, OldTreatments.of(p.view(SURROGATE + "java/util/Hashtable")), "java.util.Hashtable* sync");
        assertEquals(Treatment.NOT_THREAD_SAFE_UNCHECKED, OldTreatments.of(p.view(SURROGATE + "java/util/WeakHashMap")));
    }

    @Test
    void theHostsClassesAreStatelessOrSynchroniseAsTheJdkTableSays() {
        Program p = program(List.of());
        assertEquals(Treatment.STATELESS, OldTreatments.of(p.view("java/lang/String")));
        assertEquals(Treatment.STATELESS, OldTreatments.of(p.view("java/lang/Object")));
        assertEquals(Treatment.STATELESS, OldTreatments.of(p.view("[Ljava/lang/Object;")), "an array has no code of its own");
        assertEquals(Treatment.HOST_THREAD_SAFE, OldTreatments.of(p.view("java/util/concurrent/locks/ReentrantLock")));
        assertEquals(Treatment.HOST_THREAD_SAFE, OldTreatments.of(p.view("java/util/Currency")), "not reviewed");
    }

    /** What the JDK's code outside takes and returns stays as it is: a copy stepped inside can't cross to it. */
    @Test
    @org.junit.jupiter.api.Tag("reproducer")
    void javaUtilAsAWholeIsItsClassesWithSharedState() {
        for (String whole : List.of("java.util.*", "java.util.**")) {
            Program p = new Program(
                    TreatmentTest.class.getClassLoader(),
                    RulesForTests.none().treat(nz.rd.determino.Treatment.UNDER_TEST, whole).rewriteKey());
            assertEquals(Treatment.UNDER_TEST, OldTreatments.of(p.view(SURROGATE + "java/util/HashMap$Node")), whole);
            assertEquals(Treatment.UNDER_TEST, OldTreatments.of(p.view(SURROGATE + "java/util/Collections$SynchronizedMap")), whole);
            for (String c : List.of("java/util/Comparator", "java/util/Iterator", "java/util/stream/ReferencePipeline")) {
                assertNotEquals(Treatment.UNDER_TEST, OldTreatments.of(p.view(SURROGATE + c)), whole + " " + c);
            }
            assertEquals(
                    whole.endsWith("**"),
                    Treatment.UNDER_TEST.equals(
                            OldTreatments.of(p.view(SURROGATE + "java/util/concurrent/ConcurrentHashMap"))),
                    whole);
            // One it names itself wins, whichever is given first.
            Program named = new Program(
                    TreatmentTest.class.getClassLoader(),
                    RulesForTests.none()
                            .treat(nz.rd.determino.Treatment.THREAD_SAFE, "java.util.HashMap")
                            .treat(nz.rd.determino.Treatment.UNDER_TEST, whole)
                            .rewriteKey());
            assertEquals(Treatment.THREAD_SAFE, OldTreatments.of(named.view(SURROGATE + "java/util/HashMap")), whole);
        }
    }

    @Test
    void theJdkClassesAScenarioBringsInsideAreUnderTest() {
        Program racy = program(nz.rd.determino.internal.edition.E2026_12.RACY_COLLECTIONS);
        assertEquals(Treatment.UNDER_TEST, OldTreatments.of(racy.view(SURROGATE + "java/util/HashMap")));
        assertEquals(Treatment.UNDER_TEST, OldTreatments.of(racy.view(SURROGATE + "java/util/ArrayList")));
        Program concurrency = program(nz.rd.determino.internal.edition.E2026_12.CONCURRENCY);
        assertEquals(Treatment.UNDER_TEST, OldTreatments.of(concurrency.view(SURROGATE + "java/util/concurrent/ConcurrentHashMap")));
        assertEquals(Treatment.UNDER_TEST, OldTreatments.of(concurrency.view(SURROGATE + "java/util/concurrent/locks/ReentrantLock")));
        // With the run's own common pool, the streams' implementation comes in, not stepped inside.
        assertEquals(
                Treatment.NOT_THREAD_SAFE_UNCHECKED, OldTreatments.of(concurrency.view(SURROGATE + "java/util/stream/ReferencePipeline")));
    }

    @Test
    void javaUtilIsCopiedNotSteppedInsideButForTheTimer() {
        Program p = program(List.of());
        assertEquals(Treatment.NOT_THREAD_SAFE_UNCHECKED, OldTreatments.of(p.view(SURROGATE + "java/util/ArrayList")));
        assertEquals(Treatment.THREAD_SAFE, OldTreatments.of(p.view(SURROGATE + "java/util/concurrent/ConcurrentLinkedQueue")));
        assertEquals(Treatment.UNDER_TEST, OldTreatments.of(p.view(SURROGATE + "java/util/Timer")), "the timer's thread is the run's");
    }

    @Test
    void aStandInIsSteppedInside() {
        assertEquals(Treatment.UNDER_TEST, OldTreatments.of(program(List.of()).view(SURROGATE + "java/net/Socket")));
    }

    @Test
    void onlyNotThreadSafeHasItsUseChecked() {
        for (Treatment t : List.of(
                Treatment.UNDER_TEST,
                Treatment.THREAD_SAFE,
                Treatment.NOT_THREAD_SAFE_UNCHECKED,
                Treatment.STATELESS,
                Treatment.HOST_THREAD_SAFE)) {
            assertFalse(t.useChecked(), t.toString());
        }
        assertTrue(Treatment.NOT_THREAD_SAFE.useChecked());
        assertEquals(Treatment.NOT_THREAD_SAFE_UNCHECKED, Treatment.NOT_THREAD_SAFE.unchecked());
        assertEquals(Treatment.THREAD_SAFE, Treatment.THREAD_SAFE.unchecked());
    }

    @Test
    void withTheCheckOnTheNotThreadSafeCopiesAreCheckedAndNothingElseChanges() {
        Program p = program(List.of(), true);
        assertEquals(Treatment.NOT_THREAD_SAFE, OldTreatments.of(p.view(SURROGATE + "java/util/HashMap")));
        assertEquals(Treatment.NOT_THREAD_SAFE, OldTreatments.of(p.view(SURROGATE + "java/util/HashMap$KeySet")));
        assertEquals(Treatment.THREAD_SAFE, OldTreatments.of(p.view(SURROGATE + "java/util/concurrent/ConcurrentHashMap")));
        assertEquals(
                Treatment.THREAD_SAFE, OldTreatments.of(p.view(SURROGATE + "java/util/concurrent/ConcurrentHashMap$KeySetView")));
        assertEquals(Treatment.THREAD_SAFE, OldTreatments.of(p.view(SURROGATE + "java/util/Collections$SynchronizedMap")));
        assertEquals(Treatment.STATELESS, OldTreatments.of(p.view("java/lang/String")));
        assertEquals(Treatment.UNDER_TEST, OldTreatments.of(p.view("com/acme/Foo")));
        Program racy = program(nz.rd.determino.internal.edition.E2026_12.RACY_COLLECTIONS, true);
        assertEquals(Treatment.UNDER_TEST, OldTreatments.of(racy.view(SURROGATE + "java/util/HashMap")));
    }

    @Test
    void aClassNotTheRunsHasNoTreatmentOfItsRuns() {
        assertNull(Program.view(ConcurrentHashMap.class));
        assertNull(Program.view(TreatmentTest.class));
    }
}
