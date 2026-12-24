package nz.rd.determino;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import examples.release.ControlFlow;
import examples.release.HostEdges;
import java.util.List;
import java.util.Locale;
import java.util.TimeZone;
import nz.rd.determino.run.Oracle;
import nz.rd.determino.run.Outcome;
import org.junit.jupiter.api.Test;

/**
 * The edges of a run's own control flow and of the JVM-wide state it shows, as a JVM has them: {@code System.exit}
 * and a refusal end the run whatever the program has round them, shutdown hooks behave, the status is a byte, the
 * deprecated thread methods throw what the JDK throws, and what the program sets of the JVM stays in the run.
 */
class RunEdgesTest {
    private static Scenario typical(Class<?> c) {
        return Scenario.main(c).memoryModel(MemoryModel.X86_64).edition(Edition.E2026_12_TYPICAL);
    }

    private static Outcome run(Class<?> c) {
        return typical(c).run(Oracle.usual());
    }

    @Test
    void exitIsCaughtByNothingAndItsFinallyDoesNotRun() {
        Outcome o = run(ControlFlow.CatchAllExit.class);
        assertEquals(Outcome.Kind.EXITED, o.kind());
        assertEquals(3, o.exitStatus().orElse(-1));
        assertEquals(List.of("before"), o.output());
    }

    @Test
    void aRefusalEndsTheRunWhereTheCallIs() {
        Outcome o = run(ControlFlow.CatchAllUnsupported.class);
        assertEquals(Outcome.Kind.UNSUPPORTED, o.kind());
        assertTrue(o.detail().contains("Runtime.exec"), o.detail());
        assertEquals(List.of(), o.output());
    }

    @Test
    void aThreadTheExitLeavesBehindRunsNoHandler() {
        Outcome o = run(ControlFlow.ExitWithSleepingThread.class);
        assertEquals(Outcome.Kind.EXITED, o.kind());
        assertEquals(List.of("exiting"), o.output());
    }

    @Test
    void haltInAHookSetsTheStatusAndAHookCantExit() {
        Outcome o = run(ControlFlow.HaltInHook.class);
        assertEquals(Outcome.Kind.EXITED, o.kind());
        assertEquals(7, o.exitStatus().orElse(-1));
        // The hooks run in some order; whichever ran, nothing a JVM can't print was printed.
        assertTrue(o.output().contains("main done"), o.output().toString());
        assertFalse(o.output().contains("exit from hook returned"), o.output().toString());
    }

    @Test
    void aHookAddedOnceTheExitHasBegunIsRefused() {
        Outcome o = run(ControlFlow.AddHookLate.class);
        assertEquals(Outcome.Kind.EXITED, o.kind());
        assertEquals(List.of("late: Shutdown in progress"), o.output());
    }

    @Test
    void theStatusAProcessGivesIsTheLowEightBits() {
        // System.exit(256) is 0 to a parent, so the run ended well: the outcome keeps the whole status, and the CLI
        // masks it to decide that. Any other status is the program's own failure, 1.
        Outcome big = run(ControlFlow.Exit256.class);
        Outcome negative = run(ControlFlow.ExitNegative.class);
        assertEquals(256, big.exitStatus().orElse(-1));
        assertEquals(-1, negative.exitStatus().orElse(0));
        assertEquals(Cli.OK, Cli.status(big));
        assertEquals(Cli.EXITED, Cli.status(negative));
    }

    /**
     * Before: stop, suspend and resume ended the run UNSUPPORTED, where the JDK throws, deterministically. As a JVM
     * prints (checked on JDK 21 and 25): on 21 all three throw UnsupportedOperationException; 25 removed suspend and
     * resume, so the call fails to link there, and the program dies of NoSuchMethodError.
     */
    @Test
    void theJdkSRefusalsOfThreadMethodsAreItsOwn() {
        String before = "sleep(-1)=IllegalArgumentException sleep(0)=ok join(-1)=IllegalArgumentException wait(-1)=IllegalArgumentException"
                + " notify unlocked=IllegalMonitorStateException start twice=IllegalThreadStateException setDaemon started=ok"
                + " stop=UnsupportedOperationException";
        String label = run(HostEdges.NegativeTimeouts.class).label();
        if (Runtime.version().feature() < 25) {
            assertEquals(before + " suspend=UnsupportedOperationException resume=UnsupportedOperationException checkAccess=ok", label);
        } else {
            assertEquals("THREW(main: java.lang.NoSuchMethodError: 'void java.lang.Thread.suspend()') " + before, label);
        }
    }

    @Test
    void aThreadJoiningItselfIsADeadlockAndATimedJoinWaits() {
        Outcome o = run(HostEdges.JoinSelf.class);
        assertEquals(Outcome.Kind.DEADLOCK, o.kind());
        assertTrue(o.detail().contains("main waits to join thread main"), o.detail());
        assertEquals(List.of("timed self join took 50ms"), o.output());
    }

    @Test
    void uncaughtExceptionHandlersAreTheRuns() {
        assertEquals(
                "default=null handler: boom default handler: bam default now set=true",
                run(HostEdges.UncaughtHandlers.class).label());
        assertNull(Thread.getDefaultUncaughtExceptionHandler()); // The host's: untouched.
    }

    @Test
    void theThreadGroupIsTheRuns() {
        assertEquals(
                "group=main parent=system active=true enumerated=1 daemon=false own active=0 destroyed ok=yes",
                run(HostEdges.ThreadGroupFacts.class).label());
    }

    @Test
    void theLoaderAsTheProgramSeesIt() {
        String label = run(HostEdges.LoaderFacts.class).label();
        // Identity hashes of the loader and its module are the run's, so one pattern fits every run.
        assertTrue(label.matches("loader=nz\\.rd\\.determino\\.internal\\.sandbox\\.Program\\$Loader@[0-9a-f]+ name=null"
                + " parent=jdk\\.internal\\.loader\\.ClassLoaders\\$PlatformClassLoader parallel=false definedPackages=1"
                + " unnamedModule=true module=unnamed module @[0-9a-f]+ codeSource=\\(file:\\S+/test-classes/ <no signer certificates>\\)"
                + " resource=false desiredAssertion=false sysLoader=true ctxLoader=true viaSystem=true"
                + " sysLoaderOfIt=nz\\.rd\\.determino\\.internal\\.sandbox\\.Program\\$Loader string=java\\.lang\\.String"
                + " sameAsLiteral=true"),
                label);
    }

    @Test
    void whatTheProgramSetsOfTheJvmStaysInTheRun() {
        Locale locale = Locale.getDefault();
        TimeZone zone = TimeZone.getDefault();
        assertEquals("before=en_US UTC null", run(HostEdges.DefaultsLeak.class).label());
        Outcome after = run(HostEdges.DefaultsAfter.class);
        assertEquals("after=en_US UTC null out=true err=true outWorks=true errWorks=true printed after errated after", after.label());
        assertEquals(locale, Locale.getDefault());
        assertEquals(zone.getID(), TimeZone.getDefault().getID());
        assertNull(System.getProperty("my.key"));
    }
}
