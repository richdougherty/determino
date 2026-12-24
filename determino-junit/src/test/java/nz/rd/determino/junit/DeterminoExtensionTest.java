package nz.rd.determino.junit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.platform.engine.discovery.DiscoverySelectors.selectMethod;

import examples.junit.Subjects.Counters;
import examples.junit.Subjects.OnX86;
import examples.junit.Subjects.OnX86Too;
import examples.junit.Subjects.Unsupported;
import java.util.List;
import java.util.Optional;
import java.util.function.Supplier;
import nz.rd.determino.run.Thrown;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.platform.engine.TestExecutionResult;
import org.junit.platform.testkit.engine.EngineTestKit;
import org.junit.platform.testkit.engine.Event;
import org.junit.platform.testkit.engine.Events;

/** {@link DeterminoTest}: a JUnit test whose body runs inside the sandbox, run here through JUnit itself. */
class DeterminoExtensionTest {

    private static Events run(Class<?> c, String method) {
        return EngineTestKit.engine("junit-jupiter").selectors(selectMethod(c, method)).execute().testEvents();
    }

    private static Events run(org.junit.platform.engine.DiscoverySelector selector) {
        return EngineTestKit.engine("junit-jupiter").selectors(selector).execute().testEvents();
    }

    private static Optional<Throwable> failure(org.junit.platform.engine.DiscoverySelector selector) {
        Events e = run(selector);
        assertEquals(1, e.finished().count(), selector + " ran");
        return e.finished().stream().map(Event::getPayload).flatMap(Optional::stream)
                .map(p -> (TestExecutionResult) p).findFirst().flatMap(TestExecutionResult::getThrowable);
    }

    private static Optional<Throwable> failure(Class<?> c, String method) {
        Events e = run(c, method);
        assertEquals(1, e.finished().count(), method + " ran");
        return e.finished().stream().map(Event::getPayload).flatMap(Optional::stream)
                .map(p -> (TestExecutionResult) p).findFirst().flatMap(TestExecutionResult::getThrowable);
    }

    /** JUnit's Assumptions inside the sandbox: the test is skipped, as it would be outside, not failed. */
    @Test
    void anAssumptionThatFailsInTheSandboxSkipsTheTest() {
        Events e = run(Counters.class, "anAssumptionThatFails");
        assertEquals(1, e.aborted().count(), e.toString());
        assertEquals(0, e.failed().count(), e.toString());
    }

    @Test
    void aStalledRunSaysWhichLoopAndHowToNameIt() {
        String m = message(examples.junit.Subjects.Spins.class, "stalls");
        assertTrue(first(m).startsWith("STEP_LIMIT"), m);
        assertTrue(m.contains("loop at Subjects$Spins.countingWait:") && m.contains("working: its last turn changed something"), m);
        assertTrue(m.contains("spinLoop(\"examples.junit.Subjects$Spins#countingWait[1]\")"), m);
        assertTrue(m.contains("at examples.junit.Subjects$Spins.countingWait(Subjects.java:"), m);
    }

    @Test
    void aStallIsRecoveredUnlessStrict() {
        assertEquals(Optional.empty(), failure(examples.junit.Subjects.Spins.class, "recovers"));
        String m = message(examples.junit.Subjects.StrictSpins.class, "recovers");
        assertTrue(first(m).startsWith("STEP_LIMIT"), m);
    }

    @Test
    void aSpinRuleOnTheTestOrItsClassLetsTheWaitStandAside() {
        assertEquals(Optional.empty(), failure(examples.junit.Subjects.Spins.class, "aRuleSaysItSpins"));
        assertEquals(Optional.empty(), failure(examples.junit.Subjects.SpinsByTheClass.class, "stalls"));
    }

    /**
     * A test that takes a parameter, or whose class has no no-argument constructor, fails with determino's reason
     * ("a @DeterminoTest takes no parameters; make what it needs in its body", "needs a no-argument constructor").
     * Jupiter resolves parameters and instantiates the class before an invocation interceptor runs, so JUnit's own
     * ParameterResolutionException ("No ParameterResolver registered") came first and pointed the wrong way: the
     * shape is checked by an ExecutionCondition now.
     */
    @Test
    void aWrongShapeFailsWithDeterminosReason() {
        String p = failure(selectMethod("examples.junit.Shapes$WithParameter#takesOne(int)")).orElseThrow().getMessage();
        assertTrue(p.contains("takes no parameters; make what it needs in its body"), p);
        assertTrue(!p.contains("ParameterResolver"), p);
        // A class Jupiter can't make an instance of: it resolves the constructor's parameters before any
        // condition of the method's, so the extension checks the class before it does.
        String c = failure(examples.junit.Shapes.NoConstructor.class, "t").orElseThrow().getMessage();
        assertTrue(c.contains("Shapes$NoConstructor: a @DeterminoTest's class needs a no-argument constructor, which the sandbox makes"), c);
        assertTrue(!c.contains("No ParameterResolver registered"), c);
        // A constructor that takes JUnit's TestInfo: JUnit resolves that one itself, and determino says what's wrong.
        String i = failure(examples.junit.Shapes.TestInfoConstructor.class, "t").orElseThrow().getMessage();
        assertTrue(i.contains("Shapes$TestInfoConstructor: a @DeterminoTest's class needs a no-argument constructor, which the sandbox makes"), i);
        assertTrue(!i.contains("ParameterResolver"), i);
    }

    /** {@code System.exit(0)} in a body: the run ended well by exit, but the method did not return, so it's a failure, said so. */
    @Test
    void anExitInTheBodySaysTheMethodDidNotReturn() {
        String m = message(examples.junit.Shapes.ExitsZero.class, "exits");
        assertTrue(m.contains("EXITED: the test's body called System.exit (status 0), so it did not return"), m);
    }

    /**
     * {@code replay} with {@code explore}: one run is made, and a warning on standard error says the search wasn't
     * (before, {@code replay} won in silence). The same for the {@code determino.replay} property, in place of a
     * check's own runs. Each warning is printed once, by the check. The
     * check is called directly: the test kit takes standard error for itself.
     */
    @Test
    void aReplayWithExploreWarnsThatTheSearchIsNotRun() throws Exception {
        java.io.PrintStream err = System.err;
        java.io.ByteArrayOutputStream captured = new java.io.ByteArrayOutputStream();
        System.setErr(new java.io.PrintStream(captured, true));
        try {
            check(examples.junit.Shapes.ReplayAndExplore.class);
            check(examples.junit.Shapes.ReplayAndSeeds.class);
            check(examples.junit.Shapes.ReplayOnly.class);
            String property = System.getProperty(Determino.REPLAY);
            System.setProperty(Determino.REPLAY, "determino schedule 1\\n");
            try {
                check(examples.junit.Subjects.Counters.class, "racyCounterLosesAnUpdate");
            } finally {
                if (property == null) {
                    System.clearProperty(Determino.REPLAY);
                } else {
                    System.setProperty(Determino.REPLAY, property);
                }
            }
        } finally {
            System.setErr(err);
        }
        List<String> warnings = captured.toString().lines()
                .filter(l -> l.startsWith("determino: warning: replay is given"))
                .toList();
        assertEquals(
                List.of(
                        "determino: warning: replay is given, so explore = 2 is not run: only the schedule's run is",
                        "determino: warning: replay is given, so seeds = 3 is not run: only the schedule's run is",
                        "determino: warning: replay is given in place of the check's runs, so explore = 2 is not run: only the schedule's run is"),
                warnings,
                captured.toString());
    }

    private static void check(Class<?> c) throws Exception {
        check(c, "t");
    }

    private static void check(Class<?> c, String method) throws Exception {
        java.lang.reflect.Method m = c.getDeclaredMethod(method);
        Determino.check(DeterminoExtension.scenario(m, c), DeterminoExtension.runs(m.getAnnotation(DeterminoTest.class)));
    }

    /**
     * {@code -Ddetermino.seeds} raises every check's seeds. A value that isn't a number is refused, naming the
     * property: before, {@code Integer.getInteger} read {@code abc} as 0 and the build ran with no extra seeds,
     * in silence.
     */
    @Test
    void aMalformedSeedsPropertyIsRefused() {
        String seeds = System.getProperty(Determino.SEEDS);
        String seed = System.getProperty(Determino.SEED);
        System.setProperty(Determino.SEEDS, "abc");
        try {
            String m = failure(Counters.class, "synchronizedCounterHolds").orElseThrow().getMessage();
            assertTrue(m.contains("-D" + Determino.SEEDS + "=abc: the number of seeds"), m);
            System.setProperty(Determino.SEEDS, "2");
            System.setProperty(Determino.SEED, "x");
            String s = failure(Counters.class, "synchronizedCounterHolds").orElseThrow().getMessage();
            assertTrue(s.contains("-D" + Determino.SEED + "=x: the first seed, a whole number"), s);
        } finally {
            if (seeds == null) {
                System.clearProperty(Determino.SEEDS);
            } else {
                System.setProperty(Determino.SEEDS, seeds);
            }
            if (seed == null) {
                System.clearProperty(Determino.SEED);
            } else {
                System.setProperty(Determino.SEED, seed);
            }
        }
    }

    @Test
    void aCorrectTestPassesUnderEverySchedule() {
        assertEquals(Optional.empty(), failure(examples.junit.Subjects.Counters.class, "synchronizedCounterHolds"));
        assertEquals(Optional.empty(), failure(examples.junit.Subjects.Counters.class, "randomSchedulesToo"));
    }

    @Test
    void theUsualScheduleAloneMissesTheRace() {
        assertEquals(Optional.empty(), failure(examples.junit.Subjects.Counters.class, "racyCounterUnderTheUsualScheduleOnly"));
    }

    @Test
    void aPlainTestTriesAFewRandomSchedulesToo() {
        String m = message(examples.junit.Subjects.Counters.class, "racyCounterInAPlainTest");
        assertTrue(m.startsWith("Ran the usual schedule, then random seed 0, and found 1 failing outcome."), m);
    }

    /** As many as make 100,000 steps: a long test, or one with nothing to choose, doesn't take many times as long. */
    @Test
    void aFewIsCountedInSteps() {
        nz.rd.determino.Scenario counter = nz.rd.determino.Scenario.of(examples.junit.Subjects.Counters.class, "safeCounter");
        long each = counter.run(nz.rd.determino.run.Oracle.usual()).steps();
        String how = Determino.checked(counter, Determino.Runs.few());
        assertTrue(how.startsWith("Ran the usual schedule, then random seeds 0 to "), how);
        int n = Integer.parseInt(how.substring(how.lastIndexOf(' ') + 1));
        assertTrue(n > Determino.FEW_STEPS / each / 2 && n < Determino.FEW_STEPS / each * 2, n + " runs, the usual of " + each + " steps");
        assertEquals("Ran the usual schedule", Determino.checked(
                nz.rd.determino.Scenario.of(examples.junit.Subjects.Counters.class, "oneThread"), Determino.Runs.few()));
    }

    @Test
    void aSearchFindsTheLostUpdateAndSaysHowToReplayIt() {
        Throwable t = failure(examples.junit.Subjects.Counters.class, "racyCounterLosesAnUpdate").orElseThrow();
        String m = t.getMessage();
        assertTrue(m.startsWith("Searched ") && m.contains("\nTHREW") && m.contains("expected: <4> but was: <"), m);
        assertTrue(m.contains("Replay it with:\n\n    @DeterminoTest(replay = \"\"\"\n        determino schedule"), m);
        // The schedule it gives replays the failure.
        String schedule = schedule(m);
        java.lang.reflect.Method racy;
        try {
            racy = examples.junit.Subjects.Counters.class.getDeclaredMethod("racyCounterLosesAnUpdate");
        } catch (NoSuchMethodException e) {
            throw new AssertionError(e);
        }
        nz.rd.determino.run.Outcome again = DeterminoExtension.scenario(racy, racy.getDeclaringClass())
                .replay(nz.rd.determino.run.Schedule.parse(schedule));
        // The first failure's own: the count it lost to.
        String lost = m.substring(m.indexOf("but was: <"), m.indexOf(">", m.indexOf("but was: <")) + 1);
        assertTrue(again.label().contains("expected: <4> " + lost), again.label() + " / " + lost);
    }

    /**
     * A replay runs under the edition its schedule records: no warning when the schedule was recorded under the
     * options the replay runs under, and the failure says those options.
     */
    @Test
    void aReplayUnderTheSchedulesEditionSaysItsOptions() throws Exception {
        java.lang.reflect.Method racy = examples.junit.Subjects.Counters.class.getDeclaredMethod("racyCounterLosesAnUpdate");
        nz.rd.determino.Scenario s = DeterminoExtension.scenario(racy, racy.getDeclaringClass()).edition(nz.rd.determino.Edition.E2026_12_TYPICAL);
        nz.rd.determino.Scenario minimal = s.edition(nz.rd.determino.Edition.E2026_12_MINIMAL);
        nz.rd.determino.run.Schedule failing = minimal.explore(2, nz.rd.determino.run.Reduction.NEEDED_DEPARTURES).outcomes().values().stream()
                .filter(o -> !o.clean()).findFirst().orElseThrow().schedule();
        java.io.ByteArrayOutputStream err = new java.io.ByteArrayOutputStream();
        java.io.PrintStream before = System.err;
        System.setErr(new java.io.PrintStream(err, true, java.nio.charset.StandardCharsets.UTF_8));
        AssertionError e;
        try {
            e = assertThrows(AssertionError.class, () -> Determino.check(s, Determino.Runs.replay(failing.text())));
        } finally {
            System.setErr(before);
        }
        assertTrue(e.getMessage().startsWith("Replayed the schedule given in replay, and found"), e.getMessage());
        assertTrue(e.getMessage().contains("\nOptions: " + minimal.describe() + "\n"), e.getMessage());
        assertEquals("", err.toString(java.nio.charset.StandardCharsets.UTF_8));
    }

    /** A test may name loops for aggressive spin detection, as a class may. */
    @Test
    void aTestsAggressiveSpinsApply() throws Exception {
        java.lang.reflect.Method m = examples.junit.Subjects.Spins.class.getDeclaredMethod("aggressiveByTheTest");
        String described = DeterminoExtension.scenario(m, examples.junit.Subjects.Spins.class).describe();
        assertTrue(described.contains("aggressiveSpins=examples.junit.Subjects$Spins#*"), described);
    }

    /** A class's timeLimit = "none" turns off its package's limit. */
    @Test
    void aClassMayTurnOffItsPackagesTimeLimit() throws Exception {
        java.lang.reflect.Method m = examples.junit.limited.NoLimit.class.getDeclaredMethod("runs");
        String described = DeterminoExtension.scenario(m, examples.junit.limited.NoLimit.class).describe();
        assertTrue(!described.contains("timeLimit("), described);
    }

    /** Settings on a package may be an annotation of the user's own that stands for them, as on a class. */
    @Test
    void aPackagesComposedSettingsApply() {
        assertEquals(1, DeterminoExtension.settings(examples.junit.composed.InComposed.class).size());
    }

    /** A failure's first failing outcome: what follows the summary, without its "Failing outcome 1 of N" header. */
    private static String first(String m) {
        return m.substring(m.indexOf("\n\n") + 2).replaceFirst("^Failing outcome 1 of \\d+:\n", "");
    }

    /** The first schedule a failure gives, as the compiler reads its text block. */
    private static String schedule(String m) {
        int start = m.indexOf("replay = \"\"\"\n") + "replay = \"\"\"\n".length();
        return m.substring(start, m.indexOf("\"\"\")", start)).stripIndent().translateEscapes();
    }

    private static String message(Class<?> c, String method) {
        return failure(c, method).orElseThrow(() -> new AssertionError(method + " passed")).getMessage();
    }

    @Test
    void aReplayThatNoLongerFitsSaysTheScheduleGiven() {
        // The diverged run holds only the departures it took before it stopped: shown as "replay it with", that
        // half-run was no schedule of the failure. The message names the schedule given, and that it no longer fits.
        String m = message(examples.junit.Shapes.ReplayThatDiverges.class, "t");
        assertTrue(m.contains("DIVERGED"), m);
        assertTrue(m.contains("t.7#1 -> t.0"), m);
        assertTrue(m.contains("no longer fits the program"), m);
    }

    private static <T> T withProperty(String key, String value, Supplier<T> body) {
        String before = System.getProperty(key); // The build sets some (determino.edition): put it back.
        System.setProperty(key, value);
        try {
            return body.get();
        } finally {
            if (before == null) {
                System.clearProperty(key);
            } else {
                System.setProperty(key, before);
            }
        }
    }

    @Test
    void theFailureSaysHowManyRunsAndHow() {
        String m = message(Counters.class, "racyCounterLosesAnUpdate");
        assertTrue(m.matches("(?s)Searched every schedule with at most 2 departures from the usual order: \\d+ runs( \\(\\d+ pruned\\))?, and found \\d+ failing outcomes?\\.\\n.*"), m);
        // And the options the runs were made under, which each schedule carries too.
        assertTrue(m.matches("(?s)[^\\n]*\\nOptions: SEQUENTIAL 2026-12-typical\\n.*"), m);
        assertTrue(m.contains("replay = \"\"\"\n        determino schedule 1\n        # edition: 2026-12-typical\n        # engine: "
                + nz.rd.determino.run.Schedule.ENGINE + "\n        # options: SEQUENTIAL 2026-12-typical\n"), m);
    }

    /**
     * The failure counts runs as {@link nz.rd.determino.run.SearchResult} does: every run the search made,
     * the pruned ones too, and how many were pruned. It once said "Tried 135 schedules" (runs less the pruned) for a
     * search whose {@code runs()} was 156.
     */
    @Test
    void theFailureCountsRunsAsTheSearchApiDoes() throws Exception {
        String m = message(Counters.class, "racyCounterLosesAnUpdate");
        java.lang.reflect.Method racy = Counters.class.getDeclaredMethod("racyCounterLosesAnUpdate");
        nz.rd.determino.run.SearchResult r = DeterminoExtension.scenario(racy, Counters.class)
                .explore(2, nz.rd.determino.run.Reduction.NEEDED_DEPARTURES);
        assertTrue(r.pruned() > 0, r.summary()); // Else the two counts can't differ.
        String counts = r.runs() + " runs (" + r.pruned() + " pruned)";
        assertTrue(r.summary().contains(": " + counts + ", "), r.summary());
        assertTrue(m.startsWith("Searched every schedule with at most 2 departures from the usual order: " + counts
                + ", and found "), m);
    }

    @Test
    void pctSeedsFindTheLostUpdate() {
        String m = message(Counters.class, "racyCounterUnderPct");
        assertTrue(first(m).startsWith("THREW") && m.contains("expected: <4> but was: <"), m);
        assertTrue(m.startsWith("Ran the usual schedule, then PCT (depth 2) seeds 0 to 3, and found 1"
                + " failing outcome.\n"), m);
    }

    @Test
    void maxRunsCutsASearchShort() {
        assertEquals(Optional.empty(), failure(Counters.class, "racyCounterSearchCutShort"));
    }

    @Test
    void injectedFaultsAreSearched() {
        String m = message(Counters.class, "threadStartMayFail");
        assertTrue(first(m).startsWith("THREW") && m.contains("unable to create native thread"), m);
    }

    @Test
    void theClassSettingsApplyToEveryMethodAndAMethodOverridesThem() {
        // The class says TSO: a search finds both reads stale.
        String m = message(OnX86.class, "storesWaitInTheirBuffers");
        assertTrue(m.contains("both reads saw 0"), m);
        // The method says SC.
        assertEquals(Optional.empty(), failure(OnX86.class, "notUnderSequentialConsistency"));
        // The class's time limit, and a method's own.
        assertTrue(first(message(OnX86.class, "sleepsPastTheClassTimeLimit")).startsWith("TIME_LIMIT"));
        assertEquals(Optional.empty(), failure(OnX86.class, "sleepsWithinItsOwnTimeLimit"));
        // A method's 0 turns the class's limit off.
        assertEquals(Optional.empty(), failure(OnX86.class, "sleepsWithNoTimeLimit"));
    }

    @Test
    void anInheritedTestRunsOnTheSubclassWithItsSettings() {
        String m = message(examples.junit.Subjects.StoreBufferingOnX86.class, "neitherReadIsStale");
        assertTrue(first(m).startsWith("THREW") && m.contains("both reads saw 0"), m);
        assertEquals(Optional.empty(), failure(examples.junit.Subjects.StoreBufferingUnderSc.class, "neitherReadIsStale"));
    }

    @Test
    void aFaultProbabilityWithoutFaultsIsAnError() {
        String m = message(Unsupported.class, "faultProbabilityWithoutFaults");
        assertTrue(m.contains("apply only with faults"), m);
    }

    @Test
    void unsupportedClassesFailSayingWhatToDo() throws Exception {
        String m = message(Unsupported.Inner.class, "inAnInnerClass");
        assertTrue(m.contains("inner (@Nested) class") && m.contains("make the class static"), m);
        // JUnit doesn't run an abstract class's tests itself; the check is for a class that gets this far anyway.
        IllegalStateException e = assertThrows(IllegalStateException.class, () -> DeterminoExtension.supported(
                examples.junit.Subjects.Abstract.class.getDeclaredMethod("inAnAbstractClass"), examples.junit.Subjects.Abstract.class));
        assertTrue(e.getMessage().contains("can't be abstract"), e.getMessage());
        m = message(examples.junit.Subjects.WithBeforeEach.class, "usesTheSetUp");
        assertTrue(m.contains("@BeforeEach WithBeforeEach.setUp") && m.contains("Do the setup and teardown in the test's body"), m);
        m = message(examples.junit.Subjects.InheritsBeforeAll.class, "test");
        assertTrue(m.contains("@BeforeAll WithBeforeAll.setUpOnce"), m);
    }

    @Test
    void aFailureShowsTheFirstLinesOfOutput() {
        String m = message(Unsupported.class, "printsALot");
        assertTrue(m.contains("  line 20\n  \u2026 5 more\n") && !m.contains("line 21"), m);
    }

    @Test
    void aCustomizerChangesTheScenarioAfterTheAnnotationsTheTestsAfterTheClasss() {
        assertTrue(message(examples.junit.Subjects.StoreBufferingCustomized.class, "neitherReadIsStale").contains("both reads saw 0"));
        assertEquals(Optional.empty(), failure(examples.junit.Subjects.StoreBufferingCustomized.class, "underScByTheTestsOwn"));
    }

    @Test
    void checkingAScenarioInCodeFailsAsTheAnnotationDoes() throws Exception {
        java.lang.reflect.Method racy = Counters.class.getDeclaredMethod("racyCounterLosesAnUpdate");
        AssertionError e = assertThrows(AssertionError.class,
                () -> Determino.check(DeterminoExtension.scenario(racy, Counters.class), Determino.Runs.usual().explore(2)));
        assertEquals(message(Counters.class, "racyCounterLosesAnUpdate"), e.getMessage());
        Determino.check(nz.rd.determino.Scenario.of(Counters.class.getClassLoader(), Counters.class.getName(), "synchronizedCounterHolds"),
                Determino.Runs.usual().explore(1).seeds(5));
    }

    @Test
    void anAssertionThatFailsOnAWorkerThreadFailsTheTest() {
        Throwable t = failure(examples.junit.Subjects.Workers.class, "anAssertionThatFailsOnAWorker").orElseThrow();
        String m = t.getMessage();
        assertTrue(m.contains("\n\nFINISHED, but thread \"checker\" died of an uncaught org.opentest4j.AssertionFailedError: on the worker"), m);
        assertTrue(m.contains("Replay it with:\n\n    @DeterminoTest(replay = \"\"\""), m);
        // The worker's assertion is the cause, with the line it failed on.
        Thrown cause = (Thrown) t.getCause();
        assertEquals("org.opentest4j.AssertionFailedError", cause.className());
        assertEquals("checker", cause.thread());
        assertTrue(lineIn(cause, examples.junit.Subjects.Workers.class.getName(), "lambda$anAssertionThatFailsOnAWorker"), stack(cause));
    }

    @Test
    void anExceptionTheProgramHandlesIsNotAFailure() {
        assertEquals(Optional.empty(), failure(examples.junit.Subjects.Workers.class, "anExceptionTheProgramsHandlerTakes"));
    }

    @Test
    void whatTheTestThrewIsTheCauseWithItsLine() {
        Throwable t = failure(Counters.class, "racyCounterLosesAnUpdate").orElseThrow();
        Thrown cause = (Thrown) t.getCause();
        assertEquals("org.opentest4j.AssertionFailedError", cause.className());
        assertEquals("main", cause.thread());
        assertTrue(cause.toString().startsWith("org.opentest4j.AssertionFailedError: expected: <4> but was: <"), cause.toString());
        assertTrue(lineIn(cause, Counters.class.getName(), "racyCounterLosesAnUpdate"), stack(cause));
        for (StackTraceElement f : cause.getStackTrace()) {
            assertTrue(!f.getClassName().startsWith("nz.rd.determino."), stack(cause));
        }
        // Each failing outcome's, the first as the cause and the rest suppressed.
        int failing = Integer.parseInt(t.getMessage().replaceAll("(?s)[^\\n]*, and found (\\d+) failing outcomes?\\..*", "$1"));
        assertEquals(failing - 1, t.getSuppressed().length, t.getMessage());
    }

    private static boolean lineIn(Throwable t, String className, String method) {
        for (StackTraceElement f : t.getStackTrace()) {
            if (f.getClassName().equals(className) && f.getMethodName().startsWith(method) && f.getLineNumber() > 0) {
                return true;
            }
        }
        return false;
    }

    private static String stack(Throwable t) {
        java.io.StringWriter w = new java.io.StringWriter();
        t.printStackTrace(new java.io.PrintWriter(w));
        return w.toString();
    }

    @Test
    void theReplayTextBlockReadsBackAsTheSchedule() {
        String text = "determino schedule 1\nt.0#2 -> t.1\t# a \\ b \"\"\" c";
        String block = Determino.textBlock(text, "");
        assertTrue(block.startsWith("    @DeterminoTest(replay = \"\"\"\n        determino schedule 1\n        t.0#2 -> t.1    # a"), block);
        assertEquals(nz.rd.determino.run.Schedule.parse(text), nz.rd.determino.run.Schedule.parse(schedule(block)));
    }

    /** Pasted over the test's annotation, it must keep what the schedule needs: without them the run diverges. */
    @Test
    @org.junit.jupiter.api.Tag("reproducer")
    void theAnnotationToPasteKeepsTheTestsOwnSettings() {
        String m = message(examples.junit.Subjects.Executors.class, "lostUpdate");
        assertTrue(m.contains("    @DeterminoTest(memoryModel = MemoryModel.SEQUENTIAL, treat = \"java.util.concurrent.**=UNDER_TEST\","
                + " without = \"strictJdk\", replay = \"\"\"\n"), m);
    }

    @Test
    @org.junit.jupiter.api.Tag("reproducer")
    void aRefusalSaysWhatToWriteInTheAnnotation() {
        String m = message(examples.junit.Subjects.Executors.class, "latchLeftOutside");
        assertTrue(m.contains("In a JUnit test: @DeterminoTest(treat = \"java.util.concurrent."), m);
    }

    /** Before, it matched nothing and the test passed. */
    @Test
    @org.junit.jupiter.api.Tag("reproducer")
    void aScopeThatNamesNothingInTheJdkIsRefused() {
        Class<?> c = examples.junit.Subjects.Executors.class;
        IllegalStateException e = assertThrows(IllegalStateException.class, () -> DeterminoExtension.scenario(c.getDeclaredMethod("misspelt"), c));
        assertTrue(e.getMessage().contains("this JDK has no package java.util.concurent"), e.getMessage());
    }

    @Test
    void aSubclassInheritsTheSettings() {
        assertTrue(message(OnX86Too.class, "inheritedSettings").contains("both reads saw 0"));
    }

    @Test
    void aSystemPropertyRaisesTheSeedsAndSetsTheFirst() {
        String m = withProperty(Determino.SEED, "1000", () -> withProperty(Determino.SEEDS, "50",
                () -> message(Counters.class, "racyCounterUnderTheUsualScheduleOnly")));
        assertTrue(m.contains("expected: <4> but was: <"), m);
        assertTrue(m.startsWith("Ran the usual schedule, then random seeds 1000 to 1002, and found 1"
                + " failing outcome.\n"), m);
    }

    @Test
    void aSystemPropertyReplaysOneSchedule() {
        String m = message(Counters.class, "racyCounterLosesAnUpdate");
        String schedule = schedule(m);
        String again = withProperty(Determino.REPLAY, schedule, () -> message(Counters.class, "racyCounterLosesAnUpdate"));
        String lost = m.substring(m.indexOf("but was: <"), m.indexOf(">", m.indexOf("but was: <")) + 1);
        assertTrue(again.contains("expected: <4> " + lost) && again.startsWith("Replayed the schedule given in replay, and found 1 failing outcome.\n"), again);
        // Recorded under other options: it still replays, and says so.
        String other = schedule.replace("# options: SEQUENTIAL 2026-12-typical\n", "# options: X86_64 2026-12-typical\n");
        String warned = withProperty(Determino.REPLAY, other, () -> message(Counters.class, "racyCounterLosesAnUpdate"));
        assertTrue(warned.contains("expected: <4> " + lost) && warned.startsWith("Replayed the schedule given in replay (warning: the schedule"
                + " was recorded under other options: X86_64 2026-12-typical; replayed under: SEQUENTIAL 2026-12-typical), and found 1 failing outcome.\n"),
                warned);
        // The usual schedule alone, in place of the search: nothing lost.
        assertEquals(Optional.empty(), withProperty(Determino.REPLAY, "determino schedule 1",
                () -> failure(Counters.class, "racyCounterLosesAnUpdate")));
    }

    /** Options and treatment rules by name: the class's, then the test's over them; a misspelt one says so. */
    @Test
    void optionsByName() throws Exception {
        Class<?> c = examples.junit.Subjects.ByName.class;
        assertEquals("X86_64 2026-12-typical treat(java.util.concurrent.*)=UNDER_TEST loadBuffering=false strictJdk processors=4",
                DeterminoExtension.scenario(c.getDeclaredMethod("byTheClass"), c).describe());
        assertEquals("X86_64 2026-12-typical treat(java.util.concurrent.*)=UNDER_TEST treat(java.util.HashMap)=UNDER_TEST processors=4 strictStalls",
                DeterminoExtension.scenario(c.getDeclaredMethod("byTheTest"), c).describe());
        IllegalStateException treat = assertThrows(IllegalStateException.class, () -> DeterminoExtension.scenario(c.getDeclaredMethod("misspeltTreatment"), c));
        assertEquals("examples.junit.Subjects$ByName.misspeltTreatment: treat = \"java.util.HashMap=SAFE\": treat(java.util.HashMap)=SAFE: no treatment SAFE:"
                + " one of UNDER_TEST, THREAD_SAFE, NOT_THREAD_SAFE, STATELESS", treat.getMessage());
        IllegalStateException e = assertThrows(IllegalStateException.class, () -> DeterminoExtension.scenario(c.getDeclaredMethod("misspelt"), c));
        assertTrue(e.getMessage().startsWith("examples.junit.Subjects$ByName.misspelt: with = \"loadBufering\": no option loadBufering: one of"
                + " state, steps, ordering, concurrentUse, memoryModel, loadBuffering, "), e.getMessage());
        IllegalStateException valued = assertThrows(IllegalStateException.class, () -> DeterminoExtension.scenario(c.getDeclaredMethod("valued"), c));
        assertTrue(valued.getMessage().endsWith("without = \"processors\": processors takes a value (processors=VALUE), so can't be left out"),
                valued.getMessage());
    }

    /** Edition: the test's over the class's, either over the build's ({@code -Ddetermino.edition}); options over them. */
    @Test
    void editionByTheAnnotationsOrTheBuild() throws Exception {
        Class<?> c = examples.junit.Subjects.ByProfile.class;
        assertEquals("ARM64 2026-12-typical loadBuffering=false", DeterminoExtension.scenario(c.getDeclaredMethod("byTheClass"), c).describe());
        // loadBuffering is off under ARM64 with 2026-12-minimal anyway.
        assertEquals("ARM64 2026-12-minimal", DeterminoExtension.scenario(c.getDeclaredMethod("byTheTest"), c).describe());
        // A name that names no edition says so. (A test can no longer name two: the attribute is one name.)
        IllegalStateException e = assertThrows(IllegalStateException.class, () -> DeterminoExtension.scenario(c.getDeclaredMethod("unknownEdition"), c));
        assertEquals("unknownEdition: edition = \"2026-12-most\": no edition 2026-12-most: latest, 2026-12-minimal, 2026-12-typical, 2026-12-maximal",
                e.getMessage());
        Class<?> none = examples.junit.Subjects.NoProfile.class;
        assertEquals("X86_64 2026-12-typical", DeterminoExtension.scenario(none.getDeclaredMethod("byTheBuild"), none).describe());
        assertEquals("X86_64 2026-12-maximal", withProperty("determino.edition", "2026-12-maximal",
                () -> describe(none, "byTheBuild")));
        assertEquals("X86_64 2026-12-minimal", withProperty("determino.edition", "2026-12-maximal", () -> describe(none, "byTheTest"))); // The annotation wins.
        assertEquals("ARM64 2026-12-typical loadBuffering=false", withProperty("determino.edition", "2026-12-maximal", () -> describe(c, "byTheClass")));
    }

    private static String describe(Class<?> c, String method) {
        try {
            Class<?> in = c;
            while (in.getSuperclass() != Object.class && java.util.Arrays.stream(in.getDeclaredMethods()).noneMatch(m -> m.getName().equals(method))) {
                in = in.getSuperclass(); // An inherited test, run on c.
            }
            return DeterminoExtension.scenario(in.getDeclaredMethod(method), c).describe();
        } catch (NoSuchMethodException e) {
            throw new AssertionError(e);
        }
    }

    /**
     * A search's run can go another way than one made with fairness. The check judged a replay of it, made so, and passed
     * with the failure the search had found. The schedule says how its run was made now, and what the failure prints
     * replays it.
     */
    @Test
    @Tag("reproducer")
    void aFailureOfALongRunFailsTheTestAndItsScheduleReplaysIt() throws Exception {
        String m = message(examples.junit.Subjects.Late.class, "timeStoodStill");
        assertTrue(m.contains("THREW: main: java.lang.IllegalStateException: too fast"), m);
        assertTrue(m.contains("# fairness: none") && m.contains("Replay it with:"), m);
        java.lang.reflect.Method late = examples.junit.Subjects.Late.class.getDeclaredMethod("timeStoodStill");
        nz.rd.determino.Scenario s = DeterminoExtension.scenario(late, examples.junit.Subjects.Late.class);
        AssertionError replayed = assertThrows(AssertionError.class, () -> Determino.check(s, Determino.Runs.replay(schedule(m))));
        assertTrue(replayed.getMessage().contains("too fast"), replayed.getMessage());
    }

    /** A replay of a run that is discarded (a load-buffering promise no thread keeps) has seen nothing to pass on. */
    @Test
    @Tag("reproducer")
    void aCheckThatSawNoOutcomeFails() {
        nz.rd.determino.Scenario s = nz.rd.determino.Scenario.of(examples.junit.Subjects.LoadBuffering.class, "run")
                .edition(nz.rd.determino.Edition.E2026_12_TYPICAL).memoryModel(nz.rd.determino.MemoryModel.JMM);
        nz.rd.determino.run.Outcome discarded = null;
        for (long seed = 0; seed < 500 && discarded == null; seed++) {
            nz.rd.determino.run.Outcome o = s.run(nz.rd.determino.run.Oracle.random(seed, 0.3));
            discarded = o.kind() == nz.rd.determino.run.Outcome.Kind.PRUNED ? o : null;
        }
        String schedule = discarded.schedule().text();
        AssertionError e = assertThrows(AssertionError.class, () -> Determino.check(s, Determino.Runs.replay(schedule)));
        assertTrue(e.getMessage().startsWith("Replayed the schedule given in replay, and saw no outcome of the program's"), e.getMessage());
    }

    @Test
    @Tag("reproducer")
    void settingsThatGoForNothingAreRefusedOrSaid() {
        assertTrue(message(examples.junit.Subjects.Mistaken.class, "maxRunsOfNoSearch").startsWith("maxRuns = 5 limits explore's search"));
        assertTrue(message(examples.junit.Subjects.Mistaken.class, "negativeBound").startsWith("explore = -4: a bound can't be negative"));
        java.io.PrintStream err = System.err;
        java.io.ByteArrayOutputStream said = new java.io.ByteArrayOutputStream();
        System.setErr(new java.io.PrintStream(said, true));
        try {
            run(examples.junit.Subjects.Mistaken.class, "pctOfNoSeeds").assertStatistics(s -> s.succeeded(1));
        } finally {
            System.setErr(err);
        }
        assertTrue(said.toString().contains("warning: pct = 3 says how seeds' runs are made, and seeds is 0"), said.toString());
    }

    /** JUnit's other kinds of test call the body themselves: it ran on the host, and passed on that. */
    @Test
    @Tag("reproducer")
    void aRepeatedTestIsRefused() {
        Events e = run(examples.junit.Subjects.Mistaken.class, "repeated");
        e.assertStatistics(s -> s.failed(2)); // Both repetitions; JUnit runs it once as a plain test too.
        assertTrue(e.failed().list().toString().contains("can't be a @RepeatedTest"), e.failed().list().toString());
    }

    /** The cause is the failure's, not that of a run an assumption ended, which came first. */
    @Test
    @Tag("reproducer")
    void anAssumptionInAnotherRunIsNotTheCause() {
        Throwable e = failure(examples.junit.Subjects.AssumesAndFails.class, "either").orElseThrow();
        assertTrue(e.getCause().getMessage().contains("the failure"), String.valueOf(e.getCause()));
        assertEquals(0, e.getSuppressed().length);
    }

    @Test
    @Tag("reproducer")
    void aBlankReplayPropertyIsNone() {
        withProperty(Determino.REPLAY, " ", () -> run(Counters.class, "racyCounterLosesAnUpdate").assertStatistics(s -> s.failed(1)));
    }

    /** A subclass's settings go over its superclass's, as a class's go over its package's: they once replaced them whole. */
    @Test
    @Tag("reproducer")
    void aSubclasssSettingsAddToItsSuperclasss() {
        assertEquals("ARM64 2026-12-minimal hoistedReads timeLimit=PT7S spinHeuristic=false strictStalls",
                describe(examples.junit.Subjects.SettingsBelow.class, "inherited"));
    }

    /** For a scenario another harness makes for the class: all that its settings say, not the edition and model alone. */
    @Test
    @Tag("reproducer")
    void aClasssSettingsApplyToAnyScenario() {
        nz.rd.determino.Scenario s = nz.rd.determino.Scenario.of(Counters.class, "racyCounterLosesAnUpdate");
        assertEquals(describe(examples.junit.Subjects.SettingsBelow.class, "inherited"),
                Determino.applySettings(s, examples.junit.Subjects.SettingsBelow.class).describe());
        assertEquals(s.describe(), Determino.applySettings(s, Counters.class).describe());
    }

    /** The build's property takes what the CLI's --replay does: a schedule on one line, or a file that holds one. */
    @Test
    @Tag("reproducer")
    void theReplayPropertyMayNameAFile(@org.junit.jupiter.api.io.TempDir java.nio.file.Path dir) throws Exception {
        String schedule = schedule(message(Counters.class, "racyCounterLosesAnUpdate"));
        java.nio.file.Path file = java.nio.file.Files.writeString(dir.resolve("lost.schedule"), schedule);
        for (String given : List.of(file.toString(), schedule, schedule.replace("\n", "\\n"))) {
            String m = withProperty(Determino.REPLAY, given, () -> message(Counters.class, "racyCounterLosesAnUpdate"));
            assertTrue(m.startsWith("Replayed the schedule given in replay, and found 1 failing outcome."), m);
        }
    }
}
