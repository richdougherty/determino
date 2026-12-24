package nz.rd.determino;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Set;
import nz.rd.determino.run.Oracle;
import nz.rd.determino.run.Outcome;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/** holdsLock, getState, thread ids the same in every run, uncaught-exception handlers kept to the run. */
class ThreadsTest {
    @Test
    void whatAProgramAsksOfItsThreads() {
        Scenario s = Scenario.of(examples.threads.ThreadSurface.class, "ask");
        String expected = "holds=true after=false new=NEW ended=TERMINATED caught=[worker:boom] ids=1,2,3";
        assertEquals(expected, s.run(Oracle.usual()).label());
        assertEquals(expected, s.run(Oracle.random(1, 0.3)).label());
        // The program set a default handler; the host's is untouched.
        assertNull(Thread.getDefaultUncaughtExceptionHandler());
    }

    /**
     * Making a thread is no step: the hook put in after its constructor ({@code ThreadsRt.threadMade}) was once taken
     * for a call into the JDK, a step and a fence for each thread made.
     */
    @Test
    void makingAThreadIsNotAStep() {
        Outcome none = Scenario.of(examples.threads.ThreadSurface.class, "madeNone").run(Oracle.usual());
        Outcome three = Scenario.of(examples.threads.ThreadSurface.class, "madeThree").run(Oracle.usual());
        assertEquals("3", three.label());
        assertEquals(none.steps(), three.steps());
    }

    @Test
    void aThreadsStateIsWhatItWaitsFor() {
        assertEquals("BLOCKED TIMED_WAITING WAITING", Scenario.of(examples.threads.ThreadSurface.class, "states").run(Oracle.usual()).label());
    }

    @Test
    void aChildInheritsFromTheThreadThatMadeItWhenItWasMade() {
        Scenario s = Scenario.of(examples.threads.ThreadIdentity.class, "inheritable");
        String expected = "child=p' grandchild=p'' made=m' none=null parent=q";
        assertEquals(expected, s.run(Oracle.usual()).label());
        assertEquals(expected, s.run(Oracle.random(3, 0.5)).label());
    }

    @Test
    void aThreadClassesOwnInterruptRuns() {
        // Was: t.interrupt() went straight to the run's interrupt, past the override ("interrupted flag=true").
        assertEquals("refused flag=false interrupt woken", Scenario.of(examples.threads.ThreadIdentity.class, "ownInterrupt").run(Oracle.usual()).label());
    }

    @Test
    void aThreadClassesOwnOverridesRun() {
        // As a JVM gives them (ThreadOverrides.main on a plain JVM). Was: each override was skipped, and a thread's death
        // took the handler the run kept, not its own getUncaughtExceptionHandler's.
        org.junit.jupiter.api.Assertions.assertAll(
                () -> assertEquals("getId id+1000=true getId own.id+1000=true getState NEW getState NEW isInterrupted flag=true"
                        + " isInterrupted flag=true getStackTrace frames=0 setHandler setHandler handler=true",
                        Scenario.of(examples.threads.ThreadOverrides.class, "overrides").run(Oracle.usual()).label()),
                () -> assertEquals("getHandler given:asked getHandler given:boom",
                        Scenario.of(examples.threads.ThreadOverrides.class, "dyingAsksItsOwnHandler").run(Oracle.usual()).label()),
                () -> assertEquals("setHandler own-handler:boom",
                        Scenario.of(examples.threads.ThreadOverrides.class, "handlerSetThroughAnOverride").run(Oracle.usual()).label()),
                () -> assertEquals("isInterrupted self=true",
                        Scenario.of(examples.threads.ThreadOverrides.class, "ownFlagAskedByItself").run(Oracle.usual()).label()));
    }

    @Test
    void aRunHasItsOwnThreadGroups() {
        // As a JVM gives them (ThreadGroups.main on a plain JVM).
        Scenario s = Scenario.of(examples.threads.ThreadGroups.class, "groups");
        String expected = "main<system<null max=10 prio=5 daemon=false handler=group:true g<main:true g.max=10 parentOf=true a.group=g:true"
                + " a.prio=3 c.group=main:true b.group=g:true b.prio=3 main.active=4 g.active=2 Thread.active=4 main.threads=a,b,c,main"
                + " g.threads=a,b main.own=c,main Thread.enumerate=a,b,c,main main.groups=1:g ended.group=null ended.handler=null g.active.after=0";
        assertEquals(expected, s.run(Oracle.usual()).label());
        assertEquals(expected, s.run(Oracle.random(2, 0.5)).label());
    }

    @Test
    void aNewThreadTakesDaemonAndPriorityFromItsMaker() {
        assertEquals("prio=7 child.daemon=true child.prio=8 plain.daemon=false",
                Scenario.of(examples.threads.ThreadGroups.class, "inherits").run(Oracle.usual()).label());
    }

    @Test
    void aThreadsHandlerIsItsGroupUntilOneIsSet() {
        // The JSR-166 TCK's ThreadTest.testGetAndSetUncaughtExceptionHandler. Was "false true false": the run's own handler.
        assertEquals("true true true", Scenario.of(examples.threads.ThreadGroups.class, "handlerIsTheGroup").run(Oracle.usual()).label());
    }

    @Test
    void anUncaughtExceptionGoesUpTheGroupsToTheDefaultHandlerOrSystemErr() {
        Outcome o = Scenario.of(examples.threads.ThreadGroups.class, "uncaught").run(Oracle.usual());
        assertEquals("default:a:one default:b:asked default:b:group err:Exception in thread \"c\" java.lang.IllegalStateException: printed",
                o.label());
    }

    @Test
    void threadsAreNumberedAndNamedAsAJvmDoes() {
        // As a JVM gives them (ThreadFacts.main on a plain JVM).
        assertEquals("order=true main=1 toString=true names=Thread-0,Thread-1,Thread-2,Thread-3 virtual=[] group=VirtualThreads daemon=true"
                + " prio=5 next=Thread-4 allStackTraces.virtual=false",
                Scenario.of(examples.threads.ThreadFacts.class, "facts").run(Oracle.usual()).label());
    }

    @Test
    void anInheritedValueMadeInTheConstructorReachesTheChild() {
        assertEquals("[0, 1, 2, 3]", Scenario.of(examples.threads.InheritedValue.class, "generations", 4).run(Oracle.usual()).label());
    }

    @Test
    void aThreadClassesOwnStartRuns() {
        assertEquals("start run start run2", Scenario.of(examples.threads.ThreadIdentity.class, "ownStart").run(Oracle.usual()).label());
    }

    @Test
    void aGroupsHandlerTakesWhatTheThreadsOwnDoesnt() {
        Outcome o = Scenario.of(examples.threads.ThreadIdentity.class, "groupHandler").run(Oracle.usual());
        assertEquals("group:w:boom thread:v:own handler=true", o.label());
        assertEquals(Outcome.Kind.FINISHED, o.kind(), o.label());
    }

    @Test
    void virtualThreadExecutorsWorkInsideTheJdksConcurrency() {
        Outcome o = Scenario.of(examples.threads.ThreadIdentity.class, "virtualExecutor").treat(Treatment.UNDER_TEST, JdkGroups.CONCURRENCY).run(Oracle.usual());
        assertEquals("task v-0", o.label(), o.kind() + " " + o.label());
    }

    private static String finished(Class<?> c, String method, Object... args) {
        Outcome o = Scenario.of(c, method, args).run(Oracle.usual());
        assertEquals(Outcome.Kind.FINISHED, o.kind(), o.label());
        return o.label();
    }

    @Test
    void interruptsFollowTheJdk() {
        assertEquals("interrupted, status false", finished(examples.interrupts.Semantics.class, "sleepInterrupted"));
        assertEquals("returned, status true", finished(examples.interrupts.Semantics.class, "parkInterrupted"));
        assertEquals("interrupted at once", finished(examples.interrupts.Semantics.class, "interruptedBeforeStart"));
        assertEquals("true true true false", finished(examples.interrupts.Semantics.class, "statusChecks"));
    }

    /** JLS 17.2.4: a wait both notified and interrupted may throw only if the notification goes to another waiter. */
    @Test
    void aNotificationIsNotLostToAnInterrupt() {
        assertEquals("took the token, interrupt pending true", finished(examples.interrupts.Semantics.class, "notifiedAndInterrupted"));
        for (int seed = 0; seed < 20; seed++) {
            String label = Scenario.of(examples.interrupts.Semantics.class, "notifiedAndInterrupted").run(Oracle.random(seed, 0.3)).label();
            assertTrue(!label.contains("LOST"), "seed " + seed + ": " + label);
        }
    }

    @Test
    void uncaughtExceptionsArePrintedWithTheThreadsNameAndHandlersCalledAsTheJvmWould() {
        assertEquals("Exception in thread \"Thread-0\" java.lang.IllegalStateException: boom main carries on",
                finished(examples.Uncaught.class, "main", (Object) new String[0]));
        String handlers = finished(examples.Uncaught.class, "handlers");
        assertTrue(handlers.endsWith("own: a boom-a; default: b boom-b; after reset, group prints: true; default handler kept: true"), handlers);
        assertTrue(handlers.contains("Exception in thread \"c\" java.lang.IllegalStateException: boom-c"), handlers);
    }

    /** What an uncaught-exception handler throws is ignored, as the JVM ignores it: the thread still ends. */
    @Test
    void anExceptionFromAnUncaughtExceptionHandlerIsIgnored() {
        Outcome o = Scenario.of(examples.Uncaught.class, "throwingHandler").run(Oracle.usual());
        assertEquals(Outcome.Kind.FINISHED, o.kind(), o.toString());
        assertEquals("joined, alive false, TERMINATED", o.label().strip(), o.toString());
        assertTrue(o.uncaught().isEmpty(), o.toString());
    }

    @Test
    void allStackTracesListsTheRunsLiveThreadsNotTheHosts() {
        String all = finished(examples.Unsupported.class, "allStackTraces");
        assertTrue(all.startsWith("count=2 ") && all.contains("main:own") && all.contains("other:"), all);
        assertEquals(3, all.split(" ").length, all); // The count and two threads: none of the host's.
        // Thread.enumerate is the same threads, and the program carries on.
        assertEquals("carried on regardless", finished(examples.Unsupported.class, "swallowed"));
    }

    @Test
    void threadNamesStatesAndDaemonsAreAsOnAJvm() {
        String[] none = new String[0];
        assertEquals("main Thread-0 custom Thread-1 alive after join: false", finished(examples.ThreadNames.class, "main", (Object) none));
        assertEquals("main done", finished(examples.DaemonSpinner.class, "main", (Object) none));
        assertEquals("NEW TIMED_WAITING WAITING WAITING BLOCKED TERMINATED", finished(examples.ThreadStates.class, "states"));
    }
    /**
     * A join on the run's first thread waits as on any other: the thread was never started by the program, and
     * {@code threadJoin} looked it up among the started ones, found nothing, and returned at once, so a child's
     * {@code main.join(1000)} was over while main ran on. On a JVM the child is still waiting when main looks.
     */
    @Test
    void joiningTheFirstThreadWaits() {
        Outcome o = Scenario.main(examples.machine.JoinMain.class).memoryModel(MemoryModel.X86_64).run(Oracle.usual());
        assertEquals(Outcome.Kind.FINISHED, o.kind(), o.label());
        assertEquals(List.of("main alive=true waited=0"), o.output());
    }

    /** The first thread's id names no starter: what asks whether it has started once took it for one that does, and threw. Nor can it be started again. */
    @Test
    @Tag("reproducer")
    void anotherThreadCanAskAfterTheFirst() {
        Scenario s = Scenario.of(examples.threads.ThreadSurface.class, "firstThread");
        assertEquals("true WAITING refused", s.run(Oracle.usual()).label());
    }

    /**
     * {@code Thread.join} waits on the thread's own monitor, and so gives it up: {@code synchronized} methods that stop a
     * thread and join it work. It was kept, and the run ended in a deadlock that no JVM has (Narayana's shutdown).
     */
    @Test
    @Tag("reproducer")
    void aJoinUnderTheThreadsMonitorGivesItUp() {
        for (MemoryModel m : MemoryModel.values()) {
            for (boolean timed : new boolean[] {false, true}) {
                assertEquals(Set.of("alive false"), joins(m, "underItsMonitor", timed), m + ", timed " + timed);
            }
        }
        assertEquals(Set.of("alive true, held true"), joins(MemoryModel.SEQUENTIAL, "underItsMonitorInVain"));
    }

    /** A thread that ends wakes those who wait on it, as {@code Thread.join}'s javadoc says; one that ended before can't. */
    @Test
    @Tag("reproducer")
    void aThreadsEndWakesThoseWhoWaitOnIt() {
        assertEquals(Set.of("ended"), joins(MemoryModel.SEQUENTIAL, "wait", true));
        assertEquals(Set.of("ended"), joins(MemoryModel.X86_64, "wait", true));
        Set<String> withoutAsking = joins(MemoryModel.SEQUENTIAL, "wait", false);
        assertTrue(withoutAsking.contains("ended"), withoutAsking::toString);
        assertTrue(withoutAsking.stream().anyMatch(o -> o.startsWith("DEADLOCK")), withoutAsking::toString);
    }

    /** An interrupt is only noticed by a join that has to wait. */
    @Test
    @Tag("reproducer")
    void aJoinOfAThreadThatHasEndedLeavesAnInterruptAlone() {
        assertEquals(Set.of("joined, interrupted true"), joins(MemoryModel.SEQUENTIAL, "interrupted", false));
        assertEquals(Set.of("joined, interrupted true"), joins(MemoryModel.SEQUENTIAL, "interrupted", true));
        assertEquals(Set.of("refused, interrupted false"), joins(MemoryModel.SEQUENTIAL, "interruptedInVain"));
    }

    private static Set<String> joins(MemoryModel m, String program, Object... args) {
        return Scenario.of(examples.threads.Joins.class, program, args)
                .memoryModel(m)
                .explore(2, nz.rd.determino.run.Reduction.NEEDED_DEPARTURES, 5_000)
                .outcomes()
                .keySet();
    }
}
