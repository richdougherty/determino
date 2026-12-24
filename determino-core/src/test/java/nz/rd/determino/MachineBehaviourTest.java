package nz.rd.determino;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import examples.jdk.CountDownLatchWait;
import examples.jdk.ExecutorsAndFutures;
import examples.machine.Beans;
import examples.machine.ClockTiming;
import examples.machine.CompletableFutureAsync;
import examples.machine.DirectoryStream;
import examples.machine.ExecutorPool;
import examples.machine.ExitFromThread;
import examples.machine.FileAttributes;
import examples.machine.FileListing;
import examples.machine.FixedEnvironment;
import examples.machine.HourOfSleeps;
import examples.machine.IdentityHashOrder;
import examples.machine.InfiniteDaemon;
import examples.machine.InterruptedSleep;
import examples.machine.LambdaName;
import examples.machine.LambdaNames;
import examples.machine.LockOrderInversion;
import examples.machine.LoopbackEcho;
import examples.machine.NamesThatFail;
import examples.machine.NotifiedWait;
import examples.machine.OsBean;
import examples.machine.OwnStackTrace;
import examples.machine.RunRandomness;
import examples.machine.SleepOrder;
import examples.machine.UncaughtOnThread;
import examples.machine.UnnotifiedWait;
import examples.machine.UnsafeIntegerCache;
import examples.machine.VirtualThreads;
import examples.machine.WeakReferenceCollected;
import java.lang.reflect.Field;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Set;
import nz.rd.determino.run.Oracle;
import nz.rd.determino.run.Outcome;
import nz.rd.determino.run.Reduction;
import nz.rd.determino.run.Schedule;
import nz.rd.determino.run.SearchResult;
import org.junit.jupiter.api.Disabled;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import sun.misc.Unsafe;

/**
 * What the simulated machine promises, checked on programs written for the public-release review: the clock is
 * exact and monotonic; interrupts, spurious wakeups, waits, daemons and exits behave as on a JVM; randomness, identity
 * hashes and the environment come from the run, so two runs in one JVM agree; files and sockets are the run's own.
 * Each test runs on the usual schedule (seconds), or explores one or two departures.
 */
@Tag("reproducer")
class MachineBehaviourTest {
    private static Scenario typical(Class<?> test) {
        return Scenario.main(test).memoryModel(MemoryModel.X86_64).edition(Edition.E2026_12_TYPICAL);
    }

    private static String usual(Class<?> test) {
        return typical(test).run(Oracle.usual()).label();
    }

    private static Scenario typical(Class<?> test, String... args) {
        return Scenario.main(test, args).memoryModel(MemoryModel.X86_64).edition(Edition.E2026_12_TYPICAL);
    }

    private static Set<String> outcomes(Class<?> test, Scenario s, int bound) {
        SearchResult r = s.explore(bound, Reduction.NEEDED_DEPARTURES);
        assertTrue(r.complete(), () -> test.getSimpleName() + " took more than its bound's runs");
        return r.outcomes().keySet();
    }

    @Test
    void theClockIsExactAndMonotonic() {
        // Sleeps, a timed wait and a timed join each take their virtual time exactly, by nanoTime, currentTimeMillis
        // and Instant.now alike; a join that times out leaves its thread alive.
        assertEquals("sleep=250ms wall=250 wait=100 joinTimeout=120 alive=true monotonic=true instants=470", usual(ClockTiming.class));
    }

    @Test
    void sleepsEndInDeadlineOrder() {
        // Three sleepers wake in the order of their deadlines, at the virtual time of the last.
        assertEquals("100,200,300, t=300ms", usual(SleepOrder.class));
        // With time allowed to pass while threads could run (the typical edition), a tick past a woken thread is a
        // departure, and costs a millisecond: the order is unchanged.
        for (String o : outcomes(SleepOrder.class, typical(SleepOrder.class), 2)) {
            assertTrue(o.startsWith("100,200,300,"), o);
        }
    }

    @Test
    void interrupts() {
        // A sleeper interrupted after 100 ms is interrupted then, with its status cleared by the throw; a thread
        // already interrupted does not sleep at all.
        assertEquals("interrupted after 100ms status=false | second: 0ms", usual(InterruptedSleep.class));
    }

    @Test
    void waits() {
        // A wait nobody notifies is a deadlock on the usual schedule, and a spurious wakeup one departure away
        // (the typical edition has spuriousWakeups on); without the option, the deadlock only.
        Scenario s = typical(UnnotifiedWait.class);
        Set<String> with = outcomes(UnnotifiedWait.class, s, 1);
        assertTrue(with.contains("woke 1"), with.toString());
        assertTrue(s.explore(1, Reduction.NEEDED_DEPARTURES).outcomes().values().stream().anyMatch(o -> o.kind() == Outcome.Kind.DEADLOCK));
        Set<String> without = outcomes(UnnotifiedWait.class, s.without(Option.SPURIOUS_WAKEUPS), 1);
        assertEquals(1, without.size(), without.toString());
        assertTrue(without.iterator().next().startsWith("DEADLOCK"), without.toString());
        // A notified wait in a loop never misses its flag, within two departures.
        assertEquals(Set.of("r1=1"), outcomes(NotifiedWait.class, typical(NotifiedWait.class), 2));
    }

    @Test
    void lockOrderInversionIsADeadlockOnTheUsualSchedule() {
        // Each thread takes its lock and yields, so on the usual schedule both hold one and wait for the other's;
        // one departure (a thread that goes on instead of standing aside) lets both finish. The detail names each
        // thread and the lock it waits for.
        Scenario s = typical(LockOrderInversion.class);
        Outcome usual = s.run(Oracle.usual());
        assertEquals(Outcome.Kind.DEADLOCK, usual.kind());
        assertTrue(usual.detail().contains("main waits to lock") && usual.detail().contains("t.0 waits to lock"), usual.detail());
        assertTrue(outcomes(LockOrderInversion.class, s, 1).contains("done=2"));
    }

    @Test
    void aDaemonThreadDoesNotKeepARunAlive() {
        Outcome o = typical(InfiniteDaemon.class).run(Oracle.usual());
        assertEquals(Outcome.Kind.FINISHED, o.kind());
        assertEquals("main done, daemon alive=true", o.label());
    }

    @Test
    void anUncaughtExceptionOnAThreadIsReportedNotThrown() {
        Outcome o = typical(UncaughtOnThread.class).run(Oracle.usual());
        assertEquals(Outcome.Kind.FINISHED, o.kind());
        // The run's own uncaught handler printed the exception, as a JVM's would; main went on.
        assertTrue(o.label().startsWith("Exception in thread \"Thread-0\" java.lang.IllegalStateException: boom from a thread"), o.label());
        assertTrue(o.label().endsWith("main survived"), o.label());
        assertEquals(1, o.uncaught().size());
        assertTrue(o.uncaught().get(0).toString().contains("boom from a thread"), o.uncaught().get(0).toString());
    }

    @Test
    void systemExitFromAThreadEndsTheRunWithItsStatus() {
        Outcome o = typical(ExitFromThread.class).run(Oracle.usual());
        assertEquals(Outcome.Kind.EXITED, o.kind());
        assertNotNull(o.detail());
        assertTrue(o.detail().contains("status 3"), o.detail());
    }

    @Test
    void aTimeLimitEndsAProgramThatWouldWaitForEver() {
        Outcome o = typical(HourOfSleeps.class).timeLimit(Duration.ofMillis(500)).run(Oracle.usual());
        assertEquals(Outcome.Kind.TIME_LIMIT, o.kind());
        assertTrue(o.virtualNanos() <= Duration.ofSeconds(1).toNanos(), o.virtualNanos() + " ns: the first wake past the limit");
    }

    @Test
    void weakReferencesClearOnlyUnderTheRunsCollector() {
        // preciseGc() is in the maximal edition only: under the typical edition System.gc() collects nothing.
        assertEquals("cleared=false", usual(WeakReferenceCollected.class));
        assertEquals("cleared=true", typical(WeakReferenceCollected.class).preciseGc().run(Oracle.usual()).label());
    }

    @Test
    void randomnessComesFromTheRun() {
        // Unseeded Random, Math.random, SecureRandom and UUID.randomUUID: the same in two runs made from fresh
        // scenarios, as they must be for a replay in another JVM to be the same run.
        String a = usual(RunRandomness.class), b = usual(RunRandomness.class);
        assertEquals(a, b);
        assertTrue(a.matches("-?\\d+ \\d+ [0-9.e-]+ \\d+ [0-9a-f-]{36} 1.0"), a);
    }

    @Test
    void identityHashesComeFromTheRun() {
        String a = usual(IdentityHashOrder.class);
        assertEquals(a, usual(IdentityHashOrder.class));
        assertNotEquals(a, typical(IdentityHashOrder.class).hashSalt(1).run(Oracle.usual()).label());
    }

    @Test
    void theEnvironmentIsTheRunsNotTheHosts() {
        String env = usual(FixedEnvironment.class);
        for (String fixed : new String[] {
            "user.home=/home/guest", "user.name=guest", "os.name=Linux", "os.arch=amd64", "user.timezone=UTC",
            "file.encoding=UTF-8", "locale=en_US", "env(HOME)=null", "env(PATH)=null", "hostName=localhost",
            "cwd=/home/guest", "now=2000-01-01", "procs=3"
        }) {
            assertTrue(env.contains(fixed), env);
        }
        assertFalse(env.contains(System.getProperty("user.home")), env);
        assertFalse(env.contains(System.getProperty("user.name")), env);
    }

    @Test
    void virtualThreadsRunOnCarriers() {
        assertEquals("virtual done=20 isVirtual=true", usual(VirtualThreads.class));
    }

    @Test
    void filesAreTheRunsOwn() {
        // A directory listing is in sorted order; the real host's /etc/passwd is not there.
        assertEquals("a.txt,b.txt,c.txt, read=a.txt tmp=true exists=false insideHome=true", usual(FileListing.class));
    }

    @Test
    void aLoopbackSocketEchoes() {
        assertEquals("echo:hi echo:again port=true local=true", usual(LoopbackEcho.class));
    }

    @Test
    void anExecutorPoolRunsWithNothingSaid() {
        assertEquals("sum=52450 squares=385", usual(ExecutorPool.class));
        // And with all of java.util.concurrent stepped inside.
        assertEquals("sum=52450 squares=385", typical(ExecutorPool.class).treat(Treatment.UNDER_TEST, "java.util.concurrent.**").run(Oracle.usual()).label());
    }

    @Test
    void aLambdasClassNameIsStableWithinASearch() {
        // A search's runs share one Program, so each run names the lambda the same: one outcome for the two runs at
        // bound 1.
        Scenario s = typical(LambdaName.class);
        SearchResult r = s.explore(1, Reduction.NEEDED_DEPARTURES);
        assertEquals(2, r.runs(), "the thread's begin goes before main's join or after: two runs");
        assertEquals(1, r.outcomes().size(), r.outcomes().keySet().toString());
    }

    /**
     * A lambda's class name depends on the program alone: a run of a search on classes an earlier run used names its
     * lambdas as a run of its schedule on new classes does. They were numbered in the order the loader first linked
     * them, so a lambda one run made after another run had made a different one was numbered after it: the check of
     * reused runs ({@code Program.verifyReuse}) saw the difference and turned reuse off.
     */
    @Test
    void aLambdasClassNameInASearchIsTheReplays() {
        Scenario s = typical(examples.machine.LambdaOnOneBranch.class);
        SearchResult r = s.explore(1, Reduction.NEEDED_DEPARTURES);
        assertEquals(
                Set.of("ran=false examples.machine.LambdaOnOneBranch$$Lambda$3",
                        "ran=true examples.machine.LambdaOnOneBranch$$Lambda$2"),
                r.outcomes().keySet());
        assertEquals(null, s.program.reuseOff());
        assertTrue(s.program.loadersReused() > 0, s.program.loaderCounts());
        for (Map.Entry<String, Schedule> e : r.schedules().entrySet()) {
            Outcome replayed = typical(examples.machine.LambdaOnOneBranch.class).replay(e.getValue());
            assertEquals(e.getKey(), replayed.label(), "replayed in a fresh scenario");
        }
    }

    /**
     * A lambda's class name as the JDK makes it carries an address ({@code $$Lambda/0x...}), which differs from one
     * class loader to the next: two scenarios of one program printed it differently, and so did one program on two
     * machines, so a run's output was not a function of its schedule. The
     * run names each of its classes' lambdas ({@code Owner$$Lambda$n}, {@code n} the call site's number in its class): the same in two
     * scenarios, in two JVMs. The JDK names a lambda's frames after the enclosing method on its own.
     */
    @Test
    void aLambdasClassNameIsTheSameInTwoScenarios() {
        List<String> expected = List.of(
                "count=1 lambda=examples.machine.LambdaNames$$Lambda$2 simple=LambdaNames$$Lambda$2",
                "another=examples.machine.LambdaNames$$Lambda$3 thread's=java.lang.Thread",
                "java.lang.Exception: in a lambda",
                "\tat examples.machine.LambdaNames.lambda$main$3(LambdaNames.java:16)",
                "applied=2 examples.machine.LambdaNames$$Lambda$5");
        // The JDK's own frame under it names a line of Thread.java that differs from JDK to JDK: not the run's to pin.
        List<String> first = typical(LambdaNames.class).run(Oracle.usual()).output();
        List<String> ours = first.stream().filter(l -> !l.startsWith("\tat java.base/")).toList();
        assertEquals(expected, ours, String.join("\n", first));
        assertEquals(first, typical(LambdaNames.class).run(Oracle.usual()).output(), "the second scenario");
        assertTrue(!String.join("\n", first).contains("0x"), "an address in a name");
    }

    /**
     * A run's write through {@code Unsafe} to a field of a class the run didn't load ends as {@code UNSUPPORTED}, and
     * the host's object is as it was: the {@code Integer} cache's 7 is the JVM's, shared with every run after. Before,
     * the write went to the real Unsafe ({@code UnsafeAccess.sunAccess}: "a field of the JDK's own object: not the
     * program's shared state") and the host's {@code Integer 7} read 99. A
     * read of the same field runs. The cache is put back in a {@code finally}, so a regression can't unsettle the
     * rest of the suite.
     */
    @Test
    void anUnsafeWriteToAJdkObjectDoesNotReachTheHost() throws Exception {
        Field f = Unsafe.class.getDeclaredField("theUnsafe");
        f.setAccessible(true);
        Unsafe host = (Unsafe) f.get(null);
        long value = host.objectFieldOffset(Integer.class.getDeclaredField("value"));
        try {
            assertEquals("read 7", typical(UnsafeIntegerCache.class, "read", "7").run(Oracle.usual()).label());
            // Each kind of write: a put, a compare-and-swap (even one that would fail), a get-and-set; on an uncached
            // value as on a cached one.
            for (String[] call : new String[][] {{"write", "1000"}, {"write", "7"}, {"cas", "1000"}, {"cas", "7"}, {"getAndSet", "7"}}) {
                Outcome o = typical(UnsafeIntegerCache.class, call).run(Oracle.usual());
                assertEquals(Outcome.Kind.UNSUPPORTED, o.kind(), call[0] + " " + call[1] + ": " + o.label());
                assertTrue(
                        o.detail()
                                .matches(
                                        "sun\\.misc\\.Unsafe\\.(putInt|compareAndSwapInt|getAndSetInt) on java\\.lang\\.Integer\\.value,"
                                                + " a field of a class the run didn't load.*"),
                        o.detail());
            }
            assertEquals(1000, (int) Integer.valueOf(1000));
            assertEquals(7, (int) Integer.valueOf(7), "the host's Integer cache after the run");
        } finally {
            host.putInt(Integer.valueOf(7), value, 7);
        }
    }

    /**
     * The program's own stack traces look as they do on a JVM: no run-loader prefix ({@code determino-guest//} on
     * every frame, as the run's loader was named), no reflection frame of the entry point's invocation under
     * {@code main}, no frame of the engine or the carrier below it. What a thread threw always went by
     * {@code Threads.programFrames}; what the program itself printed or got ({@code printStackTrace},
     * {@code getStackTrace}) was the raw stack. A {@code NumberFormatException} made in the JDK's {@code parseInt}
     * keeps the JDK's frames above the program's, as on a JVM. {@code StackWalker} is not trimmed: it reads the
     * JVM's frames directly.
     */
    @Test
    void aProgramsOwnStackTraceShowsNoDeterminoFrames() {
        List<String> out = typical(OwnStackTrace.class).run(Oracle.usual()).output();
        String all = String.join("\n", out);
        assertFalse(all.contains("determino"), all);
        assertFalse(all.contains("Method.invoke") || all.contains("DirectMethodHandleAccessor"), all);
        assertEquals(
                "--- print\njava.lang.Exception: from the program\n\tat examples.machine.OwnStackTrace.main(OwnStackTrace.java:15)\n"
                        + "--- get [ examples.machine.OwnStackTrace.main(OwnStackTrace.java:16) ]",
                String.join("\n", out.subList(0, 4)),
                all);
        int jdk = out.indexOf("--- jdk");
        assertTrue(out.get(jdk + 1).startsWith("java.lang.NumberFormatException: "), all);
        // The JDK's own frames above the program's, as they are; then the program's frame where it called, and
        // nothing under it.
        int main = jdk + 2;
        while (!out.get(main).startsWith("\tat examples.machine.OwnStackTrace.main(OwnStackTrace.java:18)")) {
            assertTrue(out.get(main).startsWith("\tat java.base/java.lang."), all);
            main++;
        }
        assertEquals("--- cause", out.get(main + 1), all);
        int cause = out.indexOf("--- cause");
        // No "N more": the JDK counts the frames the two traces share at their ends, and each ends at its own
        // frame of main (on a JVM they would share the launcher's).
        assertEquals(
                List.of(
                        "java.lang.IllegalArgumentException: outer",
                        "\tat examples.machine.OwnStackTrace.main(OwnStackTrace.java:27)",
                        "Caused by: java.lang.IllegalStateException: inner", // The run's output lines lose their indent.
                        "\tat examples.machine.OwnStackTrace.main(OwnStackTrace.java:25)"),
                out.subList(cause + 1, cause + 5),
                all);
        assertTrue(out.get(out.size() - 1).startsWith("--- current [ java.lang.Thread.getStackTrace(Thread.java) examples.machine.OwnStackTrace.main(OwnStackTrace.java:33) ]"), all);
    }

    /**
     * The program's own reflective call shows in a stack trace it prints, as on a JVM ({@code Method.invoke} and the
     * accessor under it); only the sandbox's invocation of the entry point is left out. They were hidden everywhere.
     */
    @Test
    void aProgramsOwnReflectiveCallShowsInItsStackTrace() {
        List<String> out = typical(examples.machine.ReflectiveStack.class).run(Oracle.usual()).output();
        String all = String.join("\n", out);
        int at = out.indexOf("java.lang.Exception: reflected");
        assertEquals("\tat examples.machine.ReflectiveStack.target(ReflectiveStack.java:36)", out.get(at + 1), all);
        // The JDK's reflection frames, whose lines differ from JDK to JDK; then main, and nothing under it.
        List<String> between = out.subList(at + 2, out.indexOf("\tat examples.machine.ReflectiveStack.main(ReflectiveStack.java:40)"));
        assertTrue(between.stream().allMatch(l -> l.startsWith("\tat java.base/")), all);
        assertTrue(between.stream().anyMatch(l -> l.startsWith("\tat java.base/java.lang.reflect.Method.invoke(")), all);
        assertEquals("--- picky", out.get(out.indexOf("\tat examples.machine.ReflectiveStack.main(ReflectiveStack.java:40)") + 1), all);
        assertFalse(all.substring(0, all.indexOf("--- own cause")).contains("determino"), all);
    }

    /**
     * A static initialiser's stack is what a JVM shows: {@code <clinit>}, with the code that needed the class under it.
     * The run calls initialisers itself, under another name: that frame was left out, and all that is under it, so a
     * library that looks for {@code <clinit>} in its stack (to tell whether it is called from one) didn't find it.
     */
    @Test
    void aStaticInitialisersStackIsAsOnAJvm() {
        java.io.PrintStream out = System.out;
        var jvm = new java.io.ByteArrayOutputStream();
        System.setOut(new java.io.PrintStream(jvm, true));
        try {
            examples.machine.InitialiserStack.main(new String[0]);
        } finally {
            System.setOut(out);
        }
        List<String> expected = jvm.toString().lines()
                .map(l -> l.replace(", MachineBehaviourTest.aStaticInitialisersStackIsAsOnAJvm", ""))
                .toList();
        assertEquals("thread: [Inner.<clinit>, Outer.<clinit>, InitialiserStack.needsThem, InitialiserStack.main]", expected.get(0));
        assertEquals(expected, typical(examples.machine.InitialiserStack.class).run(Oracle.usual()).output());
        Script script = new Script().runUntil("main", Script.under("InitialiserStack$Inner.<clinit>"));
        typical(examples.machine.InitialiserStack.class).run(script);
        script.assertFinished();
    }

    /**
     * A throwable of the program's that overrides {@code setStackTrace} is printed, and asked for its stack, without
     * its override being called: the program's view of the stack is put in place without calling the throwable's
     * methods, as a JVM's printing calls none of them. It was set through {@code setStackTrace}, from the hook.
     */
    @Test
    void aThrowablesOwnSetStackTraceIsNotCalledToShowItsStack() {
        List<String> out = typical(examples.machine.ReflectiveStack.class).run(Oracle.usual()).output();
        String all = String.join("\n", out);
        assertFalse(all.contains("setStackTrace was called"), all);
        int picky = out.indexOf("--- picky");
        assertEquals(
                List.of(
                        "examples.machine.ReflectiveStack$Picky: picky",
                        "\tat examples.machine.ReflectiveStack.main(ReflectiveStack.java:42)",
                        "Caused by: examples.machine.ReflectiveStack$Picky: cause",
                        "\t... 1 more",
                        "--- got 1"),
                out.subList(picky + 1, picky + 6),
                all);
    }

    /**
     * Pinned gap: a cause that only a throwable's own
     * {@code getCause} override gives is printed with the raw stack, the sandbox's frames under the program's. The
     * program's view is made from {@code Throwable}'s own {@code cause} field, so that no method of the program's runs
     * from the hook; the JDK's printing calls the override, and finds a stack the view never reached.
     */
    @Test
    void aCauseOnlyAGetCauseOverrideGivesIsPrintedWithTheSandboxsFrames() {
        List<String> out = typical(examples.machine.ReflectiveStack.class).run(Oracle.usual()).output();
        String all = String.join("\n", out);
        List<String> cause = out.subList(out.indexOf("Caused by: java.lang.Exception: other"), out.size());
        assertEquals("\tat examples.machine.ReflectiveStack.main(ReflectiveStack.java:44)", cause.get(1), all);
        assertTrue(cause.stream().anyMatch(l -> l.startsWith("\tat nz.rd.determino.")), all);
    }

    /**
     * A negative bound or run limit is refused. Taken as it was, {@code bound(-1)} pruned the usual run itself ("at
     * most -1 departures") and found nothing, and {@code maxRuns(-5)} stopped a search at once ("the limit of -5
     * runs"). {@code Determino.Runs} validated; the engine's search didn't.
     */
    @Test
    void aNegativeBoundIsRefused() {
        Scenario s = typical(InfiniteDaemon.class);
        assertEquals("bound -1: a bound can't be negative", assertThrows(IllegalArgumentException.class, () -> s.search().bound(-1)).getMessage());
        assertEquals("maxRuns -5: a limit on runs can't be negative", assertThrows(IllegalArgumentException.class, () -> s.search().maxRuns(-5)).getMessage());
        assertThrows(IllegalArgumentException.class, () -> s.explore(2, Reduction.NONE, -5));
        assertThrows(IllegalArgumentException.class, () -> s.explore(-1, Reduction.NONE));
    }

    /**
     * The advice the UNSUPPORTED outcome gives for a pool must be the package: {@code Executors} brought inside alone
     * calls a {@code ThreadPoolExecutor} left outside, which starts real host threads that run the rewritten task
     * code on a thread the run doesn't control ({@code IllegalStateException: Guest code is running on thread
     * "pool-1-thread-1"}). For a synchroniser the class itself is enough, so the advice stays narrow there.
     */
    @Test
    void theUnsupportedAdviceNamesTheScopeThatWorks() {
        Outcome o = JdkGroups.outside(typical(ExecutorPool.class)).run(Oracle.usual());
        assertEquals(Outcome.Kind.UNSUPPORTED, o.kind());
        assertTrue(o.detail().contains("Executors.newFixedThreadPool runs as the JDK's own code"), o.detail());
        assertTrue(o.detail().contains("treat(Treatment.UNDER_TEST, \"java.util.concurrent.**\")"), o.detail());
        assertTrue(JdkGroups.outside(typical(ExecutorsAndFutures.class)).run(Oracle.usual()).detail().contains("Executors.newFixedThreadPool runs as the JDK's own code"), "names the call");
        assertTrue(JdkGroups.outside(typical(CompletableFutureAsync.class)).run(Oracle.usual()).detail().contains("CompletableFuture.supplyAsync runs as the JDK's own code"), "names the call");
        Outcome latch = JdkGroups.outside(typical(CountDownLatchWait.class)).run(Oracle.usual());
        assertTrue(latch.detail().contains("treat(Treatment.UNDER_TEST, \"java.util.concurrent.CountDownLatch\")"), latch.detail());
    }

    /**
     * An everyday use of each class that blocks runs with nothing said, and, left outside, once its advice is taken; and gives what it gives with all of
     * java.util.concurrent inside. The advice for a {@code ThreadPoolExecutor} named it alone, and its {@code submit}
     * gave a {@code FutureTask} that blocked outside; a {@code ForkJoinPool}'s led to a {@code VerifyError}.
     */
    @Test
    void theAdviceForEachBlockingClassIsEnough() {
        List<String> not = new java.util.ArrayList<>();
        for (String name : examples.jdk.BlockingClasses.names()) {
            Scenario usual = typical(examples.jdk.BlockingClasses.class, name), s = JdkGroups.outside(usual);
            Outcome all = usual.treat(Treatment.UNDER_TEST, "java.util.concurrent.**").run(Oracle.usual());
            Outcome o = s.run(Oracle.usual());
            java.util.regex.Matcher m =
                    java.util.regex.Pattern.compile("UNDER_TEST, \"([^\"]*)\"").matcher(String.valueOf(o.detail()));
            String advice = o.kind() == Outcome.Kind.UNSUPPORTED && m.find() ? m.group(1) : null;
            if (advice != null) {
                o = JdkGroups.outsideBut(usual, advice).treat(Treatment.UNDER_TEST, advice).run(Oracle.usual());
            }
            Outcome nothingSaid = usual.run(Oracle.usual());
            if (nothingSaid.kind() != all.kind() || !nothingSaid.output().equals(all.output())) {
                not.add(name + ", nothing said: " + nothingSaid);
            }
            if (all.kind() != Outcome.Kind.FINISHED || o.kind() != all.kind() || !o.output().equals(all.output())) {
                not.add(name + ", advice " + advice + ": " + o + "\n    all inside: " + all.kind() + " " + all.detail()
                        + " " + all.output());
            }
        }
        assertEquals(List.of(), not, () -> String.join("\n", not));
    }

    /**
     * A carrier whose thread has ended is non-daemon if the thread was, so a program using the Scenario API from its
     * own {@code main} waited for the idle carriers to exit before it could. That was 10 s ({@code Carrier.IDLE_NANOS}
     * was ten seconds, whatever came after): a run measured at 10.7 s. They now end when runs stop coming. Waits up
     * to 5 s and fails if any is left; takes a few hundred milliseconds.
     */
    @Test
    void idleCarriersDoNotOutliveTheRun() throws Exception {
        typical(InfiniteDaemon.class).run(Oracle.usual());
        long t0 = System.nanoTime();
        while (idleCarriers() > 0 && System.nanoTime() - t0 < 5_000_000_000L) {
            Thread.sleep(20);
        }
        long gone = System.nanoTime() - t0;
        assertEquals(0, idleCarriers(), "idle carriers alive " + gone / 1_000_000 + " ms after the run");
        assertTrue(gone < 2_000_000_000L, "carriers ended " + gone / 1_000_000 + " ms after the run");
    }

    /**
     * A name that doesn't resolve, and a connect no host answers, say what a JVM on Linux (JDK 21 and 25) says, as
     * {@code examples.machine.NameLookups} printed on one: the resolver's reason the first time, then the bare name
     * while the JDK's negative cache holds the failure (10 s), whichever lookup made it; and the operating system's
     * {@code Connection timed out}. {@code getAllByName} gave the bare name every time, and the connect a message of
     * determino's own.
     */
    @Test
    void aNameThatDoesntResolveSaysWhatAJvmOnLinuxSays() {
        assertEquals(
                List.of(
                        "getAllByName -> java.net.UnknownHostException: first.invalid: Name or service not known",
                        "getByName, cached -> java.net.UnknownHostException: first.invalid",
                        "getByName, expired -> java.net.UnknownHostException: first.invalid: Name or service not known",
                        "constructor -> java.net.UnknownHostException: second.invalid",
                        "getByName after it -> java.net.UnknownHostException: second.invalid",
                        "socket address -> third.invalid/<unresolved>:80",
                        "getAllByName after it -> java.net.UnknownHostException: third.invalid",
                        "unroutable -> java.net.ConnectException: Connection timed out"),
                typical(examples.machine.NameLookups.class).run(Oracle.usual()).output());
    }

    /**
     * Names that don't resolve and hosts that don't answer, as on a JVM. Before, the run's resolver made an address
     * for every name, so {@code UnknownHostException} could not be met, and every connect to a closed port was
     * refused at once, so a connect timeout could not be either: a program's handling of neither could be tested. A
     * name under {@code invalid} (RFC 6761: it never resolves) fails now, with the words Linux's resolver gives; an
     * address in 240.0.0.0/4 (reserved: no host has it) drops SYNs, and a connect waits for its own timeout or,
     * with none, for Linux's (127 s, in virtual time: the run takes no longer).
     */
    @Test
    void namesThatDontResolveAndHostsThatDontAnswer() {
        assertEquals(
                List.of(
                        "getByName -> java.net.UnknownHostException: no.such.host.invalid: Name or service not known",
                        "getAllByName -> java.net.UnknownHostException: no.such.host.invalid",
                        "resolves -> db.example/10.125.207.250",
                        "socket address -> no.such.host.invalid/<unresolved>:80",
                        "connect -> java.net.UnknownHostException: no.such.host.invalid",
                        "constructor -> java.net.UnknownHostException: no.such.host.invalid",
                        "with a timeout -> java.net.SocketTimeoutException: Connect timed out",
                        "no timeout -> java.net.ConnectException: Connection timed out",
                        "waited 127000 ms"),
                typical(NamesThatFail.class).run(Oracle.usual()).output());
    }

    /** What a health monitor reads (Hazelcast's): the host's load, memory, kernel and open files were in the run. */
    @Test
    @Tag("reproducer")
    void theOperatingSystemsBeanSaysNothingOfTheHost() {
        Scenario all = Scenario.of(OsBean.class, "all").realIo(RealIo.STRICT);
        assertEquals(
                """
                getArch=amd64
                getAvailableProcessors=3
                getCommittedVirtualMemorySize=1073741824
                getCpuLoad=0.0
                getFreeMemorySize=8589934592
                getFreePhysicalMemorySize=8589934592
                getFreeSwapSpaceSize=0
                getMaxFileDescriptorCount=1048576
                getName=Linux
                getOpenFileDescriptorCount=3
                getProcessCpuLoad=0.0
                getProcessCpuTime=-1
                getSystemCpuLoad=0.0
                getSystemLoadAverage=0.0
                getTotalMemorySize=17179869184
                getTotalPhysicalMemorySize=17179869184
                getTotalSwapSpaceSize=0
                getVersion=6.0
                """,
                all.run(Oracle.usual()).label());
        Scenario byType = Scenario.of(OsBean.class, "byType").realIo(RealIo.STRICT);
        assertEquals("true 0.0 6.0 1 Determino", byType.run(Oracle.usual()).label());
    }

    /** What a metrics library reads: the host's pools, buffers and class count were in the run, and its collections told. */
    @Test
    @Tag("reproducer")
    void theMemoryBeansSayNothingOfTheHost() {
        assertEquals(
                """
                java.lang:type=MemoryPool,name=Determino Heap memory init = -1(-1K) used = 0(0K) committed = 0(0K) max = -1(-1K) false
                java.lang:type=GarbageCollector,name=Determino of Determino
                Determino 0 null
                direct 0 -1
                mapped 0 -1
                true""",
                Scenario.of(examples.machine.MemoryBeans.class, "all")
                        .realIo(RealIo.STRICT)
                        .run(Oracle.usual())
                        .label());
    }

    /** {@code java.io.File}'s modes and the disk's room, as Linux has them for a file's owner. */
    @Test
    @Tag("reproducer")
    void aFilesModesAndTheDisksRoomAreTheRuns() {
        assertEquals(
                """
                rw-r--r--
                true rwxr--r-- runs
                true rwxr-xr-x runs
                true r-xr-xr-x runs
                true rwxr-xr-x runs
                true rw-r--r--
                true rw-r--r--
                another rw-r--r--
                falsefalse0""",
                Scenario.of(examples.files.FileModes.class, "modes").run(Oracle.usual()).label());
        assertEquals(
                "[/ 68719476736 34359738368 34359738368]",
                Scenario.of(examples.files.FileModes.class, "room").run(Oracle.usual()).label());
        String unreadable = Scenario.of(examples.files.FileModes.class, "unreadable").run(Oracle.usual()).label();
        assertTrue(unreadable.startsWith("UNSUPPORTED(java.io.File.setReadable(false)"), unreadable);
    }

    /**
     * The platform's management beans tell the program its run's machine, the same in every run. They were the host
     * JVM's: its process id and host name, its up time on its own clock, its thread count (the JVM's internal threads
     * included), reported under the default real-I/O policy and allowed, so a program that logged any of it differed
     * from run to run and from machine to machine. What each answers now is in {@code ManagementBeans}.
     */
    @Test
    void theManagementBeansTellTheRunsMachine() {
        java.io.PrintStream err = System.err;
        java.io.ByteArrayOutputStream said = new java.io.ByteArrayOutputStream();
        System.setErr(new java.io.PrintStream(said, true));
        List<String> first;
        List<String> second;
        try {
            first = typical(Beans.class).run(Oracle.usual()).output();
            second = typical(Beans.class).run(Oracle.usual()).output();
        } finally {
            System.setErr(err);
        }
        assertEquals(
                List.of(
                        "runtime: 1024@localhost pid 1024 started 946684800000 up 0 args [] props Linux spec true cp  lib  boot false",
                        "threads: 1 started 1 peak 1 cpu false -1 -1 deadlocked null",
                        "with a child: 2 daemons 1 started 2",
                        "after: 1 peak 2 up 50",
                        "heap: used 0 max -1 pending 0",
                        "os: 3 load 0.0",
                        "classes: true unloaded 0",
                        "compilation: 0 false",
                        "collectors: Determino:0/0",
                        "again: 1024@localhost false"),
                first);
        assertEquals(first, second, "two runs of one program");
        assertTrue(!said.toString().contains("reached real I/O"), said.toString());
    }

    /**
     * The thread bean dumps the program's own threads. It dumped the host JVM's (the run's carriers, the JIT's) and
     * none of the program's, and how many there were differed from run to run: a TCK test, whose harness dumps all threads
     * after a virtual minute, came out DIVERGED once. The lines are a plain JVM's ({@code java ThreadDump}).
     */
    @Test
    void theThreadBeanDumpsTheProgramsThreads() {
        java.io.PrintStream err = System.err;
        java.io.ByteArrayOutputStream said = new java.io.ByteArrayOutputStream();
        System.setErr(new java.io.PrintStream(said, true));
        Outcome o;
        try {
            o = typical(examples.machine.ThreadDump.class).run(Oracle.usual());
        } finally {
            System.setErr(err);
        }
        assertEquals(
                List.of(
                        "all main RUNNABLE daemon false priority 5 in [main]",
                        "all sleeper TIMED_WAITING daemon true priority 7 in [sleeps]",
                        "all blocked BLOCKED daemon false priority 5 in [lambda]",
                        "ids sleeper TIMED_WAITING daemon true priority 7 frames 0",
                        "ids blocked BLOCKED daemon false priority 5 frames 0",
                        "one sleeper TIMED_WAITING daemon true priority 7 frames 1",
                        "in",
                        "ids true false",
                        "ended null virtual null",
                        "Invalid thread ID parameter: 0",
                        "cpu 0"),
                o.output(),
                o.toString());
        assertTrue(!said.toString().contains("reached real I/O"), said.toString());
    }

    /**
     * A bean got on another thread (one that has ended, one waiting) answers for the thread that reads it: its clock
     * reads are that thread's. It had kept the first caller's thread, and read the clock as that thread: a stale time.
     */
    @Test
    void aBeanGotOnAnotherThreadReadsTheCallersClock() {
        Outcome o = typical(examples.machine.BeanOtherThread.class).run(Oracle.usual());
        assertEquals(Outcome.Kind.FINISHED, o.kind(), o.toString());
        assertEquals(List.of("uptime=100 again=true", "uptime=150"), o.output());
    }

    /**
     * {@code Files.newInputStream} on a directory opens, as on a JVM ({@code open(2)} lets an {@code O_RDONLY} open
     * of one through), and reading it fails. It was refused at the open, with a message of a file that isn't there.
     */
    @Test
    void aDirectoryOpensAsAStreamAndFailsToRead() {
        assertEquals(
                List.of("java.io.IOException: Is a directory", "java.nio.file.NoSuchFileException: /work/dir/file"),
                typical(DirectoryStream.class).run(Oracle.usual()).output());
    }

    /**
     * The run's disk as a program reads its attributes: every file is {@code guest}'s, in group {@code guest}; a file
     * is {@code rw-r--r--} and a directory {@code rwxr-xr-x}; the store is 64 GB, half free. Before,
     * {@code getOwner}, {@code getPosixFilePermissions}, {@code getFileStore} and the attribute views were refused
     * ("not modelled"), and {@code readAttributes(path, PosixFileAttributes.class)} threw
     * {@code UnsupportedOperationException}, so a library that looks at a file's modes ended the run. The setters are
     * refused still: the disk keeps no modes or owners.
     */
    @Test
    void theDisksAttributesAreTheRuns() {
        assertEquals(
                List.of(
                        "owner -> guest",
                        "dir modes -> GROUP_EXECUTE,GROUP_READ,OTHERS_EXECUTE,OTHERS_READ,OWNER_EXECUTE,OWNER_READ,OWNER_WRITE",
                        "file modes -> GROUP_READ,OTHERS_READ,OWNER_READ,OWNER_WRITE",
                        "attributes -> guest guest true 5",
                        "basic -> 5",
                        "view -> posix guest guest",
                        "posix view -> 4",
                        "basic view -> 5",
                        "acl view -> null",
                        "missing -> java.nio.file.NoSuchFileException: /work/attrs/none",
                        "store -> determino ext4 68719476736 34359738368 false true false"),
                typical(FileAttributes.class).run(Oracle.usual()).output());
        Outcome set = typical(FileAttributes.class, "set").run(Oracle.usual());
        assertEquals(Outcome.Kind.UNSUPPORTED, set.kind(), set.label());
        assertTrue(set.detail().startsWith("PosixFileAttributeView.setOwner (the run's disk is one user's)"), set.detail());
    }

    private static int idleCarriers() {
        int n = 0;
        for (Thread t : Thread.getAllStackTraces().keySet()) {
            // Before the fix an idle carrier was alive for 10 s; other threads of the suite's JVM are not looked at.
            n += t.isAlive() && t.getName().equals("idle determino carrier") ? 1 : 0;
        }
        return n;
    }

    /** A process sees its own id, not the host JVM's, and the JDK's lists in one order. */
    @Test
    void theProcessAndTheJdksListsAreTheRuns() {
        Class<?> c = examples.env.OwnProcess.class;
        assertEquals(
                "1024 true true false 0 true false",
                Scenario.of(c, "process").run(Oracle.usual()).label());
        assertEquals("true true true true", Scenario.of(c, "lists").run(Oracle.usual()).label());
    }
}
