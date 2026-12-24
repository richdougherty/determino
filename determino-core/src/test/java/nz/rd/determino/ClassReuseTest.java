package nz.rd.determino;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import nz.rd.determino.internal.sandbox.Program;
import nz.rd.determino.run.Oracle;
import nz.rd.determino.run.Outcome;
import nz.rd.determino.run.Reduction;
import nz.rd.determino.run.SearchResult;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * With class reuse (on unless {@code -Ddetermino.internal.reuseClasses=false}), a run takes the classes an earlier run defined, their statics set back
 * to their defaults, instead of defining them again: the same schedule gives the same outcome either way.
 */
class ClassReuseTest {
    private static final long SEED = 7;

    /** Whether programs reuse classes as configured ({@code -Ddetermino.internal.reuseClasses}), put back after each test. */
    private boolean configured;

    /** Whether scenarios share programs, put back after each test: these count one program's own loaders. */
    private boolean shared;

    @BeforeEach
    void save() {
        configured = Program.reusesClasses();
        shared = Program.sharesPrograms();
        Program.sharePrograms(false);
    }

    @AfterEach
    void restore() {
        Program.reuseClasses(configured);
        Program.sharePrograms(shared);
    }

    /** The usual run and a random one, as labels, steps and traces. */
    private static List<String> runs(Scenario s) {
        List<String> got = new ArrayList<>();
        for (Oracle o : new Oracle[] {Oracle.usual(), Oracle.random(SEED, 0.3)}) {
            Outcome r = s.run(o);
            got.add(r.label() + " | steps " + r.steps() + " | trace " + r.traceHash());
        }
        return got;
    }

    private static void sameWithReuse(Class<?> main) {
        sameWithReuse(main, s -> s);
    }

    private static void sameWithReuse(Class<?> main, java.util.function.UnaryOperator<Scenario> settings) {
        Program.reuseClasses(false);
        List<String> fresh = runs(settings.apply(Scenario.main(main)));
        Program.reuseClasses(true);
        Scenario s = settings.apply(Scenario.main(main));
        List<String> first = runs(s);
        assertEquals(fresh, first, main.getName() + ": the first runs, on new loaders");
        for (int i = 0; i < 5; i++) {
            assertEquals(fresh, runs(s), main.getName() + ": again, on classes reused (" + s.program.loaderCounts() + ")");
        }
        // No class defined again but for the checks of reused runs, each on new loaders (Program.verifyReuse).
        assertEquals(1 + s.program.reuseChecks(), s.program.loadersMade(), main.getName() + ": " + s.program.loaderCounts());
        assertEquals(null, s.program.reuseOff());
        assertTrue(s.program.loadersReused() >= 10, main.getName() + ": " + s.program.loaderCounts());
    }

    @Test
    void aLostUpdateIsTheSameOnReusedClasses() {
        sameWithReuse(examples.LostUpdate.class);
    }

    @Test
    void aStaticInitialiserRunsAgainOnReusedClasses() {
        sameWithReuse(examples.ClassInitPublish.class);
    }

    @Test
    void staticsEnumsAndLambdasAreNewOnReusedClasses() {
        sameWithReuse(examples.ReuseStatics.class);
    }

    /** A record's methods are linked by determino's own bootstrap, which keeps nothing of a run. */
    @Test
    @Tag("reproducer")
    void aRecordsClassIsReused() {
        sameWithReuse(examples.reuse.Records.class);
    }

    /**
     * A copy not stepped inside has its static initialiser run by the JVM, once per loader: on a new loader only. What
     * it calls of the run takes no step (the stream's task class asks the run's common pool for its parallelism), or a
     * reused run would be a step short of the same schedule on new classes, and replay off by one from there.
     */
    @Test
    void aJvmInitialiserThatCallsIntoTheRunTakesNoStepOnNewClasses() {
        sameWithReuse(examples.reuse.ParallelStream.class, s -> s.treat(Treatment.UNDER_TEST, JdkGroups.CONCURRENCY));
    }

    /**
     * An interface's static fields are final to the JVM, which initialises it once: its initialiser is the run's to
     * call all the same ({@link nz.rd.determino.internal.sandbox.InterfacesRt}). Was: no loader with one was reused, so
     * every run defined all the program's classes again (tens of milliseconds a run, with a library's).
     */
    @Test
    void anInterfacesStaticsAreEachRunsOwnAndItsLoaderIsReused() {
        Program.reuseClasses(true);
        Scenario s = Scenario.main(examples.ReuseInterfaceInit.class);
        for (int i = 0; i < 3; i++) {
            assertEquals(List.of("1"), s.run(Oracle.usual()).output(), s.program.loaderCounts());
        }
        assertEquals(2, s.program.loadersReused(), s.program.loaderCounts());
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.CsvSource(delimiter = '|', value = {
        "kinds | [n, x, y] -7 5000000000 -3 -2 65518 true 1.5 2.25 2 l3 c 3; true; true",
        "order | Base WithDefault Derived; Base WithDefault Derived Plain; Base WithDefault Derived Plain Unused",
        "withoutAnInitialiser | WithDefault",
        "unused | 1[]",
        "fails | ExceptionInInitializerError; NoClassDefFoundError",
        "twoThreads | Shared [a, b]",
        "hot | 20000 [hot]"
    })
    void anInterfacesInitialiserRunsInEachRunAsTheJvmWouldRunIt(String method, String output) {
        Program.reuseClasses(true);
        Scenario s = Scenario.of(examples.reuse.InterfaceStatics.class, method);
        for (int i = 0; i < 12; i++) {
            assertEquals(output, String.join("; ", s.run(Oracle.usual()).output()), "run " + i + ", " + s.program.loaderCounts());
        }
        assertEquals(null, s.program.reuseOff());
        assertTrue(s.program.loadersReused() >= 11, s.program.loaderCounts());
    }

    /**
     * A class that the program defines in its own loader can't be defined there again. Was: noticed only once the class
     * was initialised, so the next run on the loader failed, and reuse was turned off for the program with a warning
     * (Mockito's mocks, once its interfaces no longer kept its loaders from being reused).
     */
    @Test
    void aLoaderInWhichTheProgramDefinedAClassItNeverInitialisedIsNotReused() {
        Program.reuseClasses(true);
        Scenario s = Scenario.main(examples.reuse.DefinesInItsLoader.class);
        for (int i = 0; i < 3; i++) {
            assertEquals(List.of("examples.reuse.DefinesInItsLoader$Generated"), s.run(Oracle.usual()).output());
        }
        assertEquals(null, s.program.reuseOff());
        assertEquals(0, s.program.loadersReused(), s.program.loaderCounts());
        assertTrue(s.program.loaderCounts().contains("the program defined examples.reuse.DefinesInItsLoader$Generated in its own loader=3"), s.program.loaderCounts());
    }

    @Test
    void aStaticLeftChangedByOneRunIsItsDefaultInTheNext() {
        Program.reuseClasses(true);
        Scenario s = Scenario.main(examples.ReuseStatics.class);
        Outcome first = s.run(Oracle.usual());
        Outcome second = s.run(Oracle.usual());
        assertEquals(1, s.program.loadersReused(), s.program.loaderCounts());
        // The counter, the list and the base start again; the enum's constants, looked up by name, are the new run's.
        assertEquals(List.of("2 1 12 1 11 g true true true"), first.output());
        assertEquals(first.output(), second.output());
    }

    /** A program reuses classes as it was made to, whatever is set for programs made later. */
    @Test
    void aProgramKeepsTheReuseItWasMadeWith() {
        Program.reuseClasses(true);
        Scenario s = Scenario.main(examples.LostUpdate.class);
        Program.reuseClasses(false);
        for (int i = 0; i < 3; i++) {
            s.run(Oracle.usual());
        }
        assertEquals(2, s.program.loadersReused(), s.program.loaderCounts());
    }

    /**
     * Load buffering promises the constants of the classes the run has used, which a reused loader shows as a new one
     * does (it has loaded them already, in an earlier run); the run's collector starts from those classes, in the
     * order the run used them. Both reuse classes, with the same outcomes.
     */
    @Test
    void loadBufferingAndTheRunsCollectorReuseClasses() {
        sameWithReuse(examples.LostUpdate.class, s -> s.memoryModel(MemoryModel.JMM).loadBuffering());
        sameWithReuse(examples.LostUpdate.class, s -> s.memoryModel(MemoryModel.ARM64).loadBuffering());
        Program.reuseClasses(false);
        List<String> fresh = new ArrayList<>();
        java.util.function.Supplier<Scenario> lb = () -> Scenario.of(examples.LoadBufferingClasses.class, "main")
                .memoryModel(MemoryModel.JMM)
                .loadBuffering();
        java.util.function.Supplier<Scenario> gc = () -> Scenario.of(examples.gc.References.class, "cache", "BUG")
                .preciseGc()
                .gc(0.05);
        for (long seed = 0; seed < 20; seed++) {
            fresh.add(describe(lb.get().run(Oracle.random(seed, 0.3))) + " / " + describe(gc.get().run(Oracle.random(seed, 0.3))));
        }
        Program.reuseClasses(true);
        Scenario lbReused = lb.get(), gcReused = gc.get();
        for (long seed = 0; seed < 20; seed++) {
            assertEquals(fresh.get((int) seed), describe(lbReused.run(Oracle.random(seed, 0.3))) + " / "
                    + describe(gcReused.run(Oracle.random(seed, 0.3))), "seed " + seed);
        }
        assertTrue(lbReused.program.loadersReused() >= 19, lbReused.program.loaderCounts());
        assertTrue(gcReused.program.loadersReused() >= 19, gcReused.program.loaderCounts());
    }

    private static String describe(Outcome r) {
        return r.label() + " | steps " + r.steps() + " | trace " + r.traceHash();
    }

    /**
     * A property is part of what a run's classes may have captured, so each value has loaders of its own. A suite that
     * names its test in one (the java.util.concurrent TCK, 3,600 tests) kept them all: 1.5 MB of class metadata a test.
     */
    @Test
    void aProgramWhoseEveryRunSetsAnotherPropertyKeepsFewClasses() throws ReflectiveOperationException {
        Program.reuseClasses(true);
        Scenario base = Scenario.main(examples.LostUpdate.class);
        java.lang.reflect.Method idle = Program.class.getDeclaredMethod("idleLoaders");
        idle.setAccessible(true);
        Program program = base.property("test", "0").program;
        for (int i = 0; i < 100; i++) {
            Scenario s = base.property("test", Integer.toString(i));
            assertSame(program, s.program);
            s.run(Oracle.usual());
        }
        assertEquals(64, (int) idle.invoke(program), program.loaderCounts());
        long made = program.loadersMade(), checks = program.reuseChecks();
        base.property("test", "99").run(Oracle.usual());
        assertEquals(made + program.reuseChecks() - checks, program.loadersMade(), "the last test's are still kept");
        base.property("test", "0").run(Oracle.usual());
        assertEquals(made + 1 + program.reuseChecks() - checks, program.loadersMade(), "the first test's are not");
    }

    /**
     * A record's statics are set back by the reset the rewriter writes into it ({@code $determino$reset}), like any
     * class's: its loader is reused, which it wasn't when statics were written through {@code Unsafe}.
     */
    @Test
    void aRecordsStaticsAreSetBackAndItsLoaderReused() {
        Program.reuseClasses(true);
        Scenario s = Scenario.main(examples.reuse.RecordStatics.class);
        for (int i = 0; i < 3; i++) {
            assertEquals(List.of("2"), s.run(Oracle.usual()).output(), s.program.loaderCounts());
        }
        assertEquals(2, s.program.loadersReused(), s.program.loaderCounts());
    }

    /**
     * What a {@code Class} keeps of a run (its annotations, an annotation type's defaults) is made again for the
     * next: an annotation's enum values are the new run's constants. ("false" on reused runs, once.)
     */
    @Test
    void annotationsOnReusedClassesHoldTheRunsOwnConstants() {
        sameWithReuse(examples.reuse.Annotated.class);
        Program.reuseClasses(true);
        Scenario s = Scenario.main(examples.reuse.Annotated.class);
        for (int i = 0; i < 3; i++) {
            assertEquals(List.of("true true"), s.run(Oracle.usual()).output(), s.program.loaderCounts());
        }
    }

    /**
     * The check of a run on reused classes is the same run again, not one the caller asked for: its notes don't reach
     * the caller's {@code notes}, who has had that run's already (the 2nd run here is checked). Found by a random test
     * order: TracingTest's notes came twice whenever an earlier test left the shared program's count at a checked run.
     */
    @Tag("reproducer")
    @Test
    void aCheckOfAReusedRunSendsNoNotes() {
        Program.reuseClasses(true);
        List<String> lines = new ArrayList<>();
        Recording rec = new Recording();
        Scenario s = Scenario.main(examples.trace.LateClose.class).notes(lines::add).recording(rec);
        for (long seed = 0; seed < 3; seed++) {
            lines.clear();
            s.run(Oracle.random(seed, 0.3));
            assertEquals(rec.trace().size(), lines.size(), "seed " + seed + ": " + lines);
        }
        assertEquals(2, s.program.reuseChecks(), s.program.loaderCounts());
    }

    /**
     * So does one with a {@code LinkedTransferQueue}, or on JDK 25 a {@code SynchronousQueue}, as a cached thread pool has: each
     * of its runs loaded the classes anew, some 10 ms against under one. And one with an {@code HttpClient}: some 120 ms
     * against 20.
     */
    @Tag("reproducer")
    @Test
    void aProgramWithATransferQueueACachedPoolOrAnHttpClientReusesItsClasses() {
        Program.reuseClasses(true);
        for (String used : new String[] {"LinkedTransferQueue", "SynchronousQueue", "cached pool", "HttpClient"}) {
            Scenario s = Scenario.of(examples.reuse.UsesQueue.class, "run", used);
            for (int i = 0; i < 3; i++) {
                assertEquals("1", s.run(Oracle.usual()).label(), s.program.loaderCounts());
            }
            assertEquals(2, s.program.loadersReused(), used + ": " + s.program.loaderCounts());
        }
    }

    /**
     * A program that uses a {@code ConcurrentHashMap}, as logging does, keeps its classes. JDK 25's copy of it was taken
     * for one whose static initialiser leaves something of the run: it sets {@code NCPU} in a method of its own, and the
     * field isn't final there. The count stays as
     * set: {@code CopiedStaticsTest}.
     */
    @Tag("reproducer")
    @Test
    void aProgramWithAConcurrentHashMapReusesItsClasses() {
        Program.reuseClasses(true);
        Scenario s = Scenario.main(examples.reuse.UsesMap.class);
        for (int i = 0; i < 3; i++) {
            assertEquals(List.of("1"), s.run(Oracle.usual()).output(), s.program.loaderCounts());
        }
        assertEquals(2, s.program.loadersReused(), s.program.loaderCounts());
    }

    /**
     * A run on reused classes is run again on new ones, with the same schedule, now and then: the 1st, 2nd, 4th ...
     * reused run, then every 256th. A program whose runs agree is checked a logarithmic number of times.
     */
    @Test
    void aReusedRunIsCheckedALogarithmicNumberOfTimes() {
        Program.reuseClasses(true);
        Scenario s = Scenario.main(examples.LostUpdate.class);
        for (long seed = 0; seed < 40; seed++) {
            s.run(Oracle.random(seed, 0.3));
        }
        assertEquals(39, s.program.loadersReused(), s.program.loaderCounts());
        assertEquals(6, s.program.reuseChecks(), "the 1st, 2nd, 4th, 8th, 16th and 32nd reused runs");
        assertEquals(null, s.program.reuseOff());
    }

    /**
     * No outcome rests on reused classes alone: a reused run whose label no run on new loaders gave is checked
     * whatever the count says. Before, a search's first run of a label (the schedule it reports) was checked only if
     * it was a sampled one.
     */
    @Test
    void everyLabelIsGivenByARunOnNewLoaders() {
        Program.reuseClasses(true);
        Scenario s = Scenario.main(examples.LostUpdate.class);
        java.util.Set<String> labels = new java.util.HashSet<>();
        for (long seed = 0; seed < 40; seed++) {
            labels.add(s.run(Oracle.random(seed, 0.3)).label());
        }
        assertTrue(labels.size() > 1, labels.toString());
        assertEquals(labels, s.program.labelsChecked(), s.program.loaderCounts());
        assertEquals(null, s.program.reuseOff());
    }

    /**
     * A bundle of the program's, which the JDK's {@code ResourceBundle} outside caches by its loader, is the run's own
     * on reused classes: the cache is cleared when the loader is given back.
     */
    @Test
    void aProgramsResourceBundleIsNewOnReusedClasses() {
        Program.reuseClasses(true);
        Scenario s = Scenario.main(examples.reuse.Bundle.class);
        for (int i = 0; i < 4; i++) {
            assertEquals(List.of("v made=1 asked=1"), s.run(Oracle.usual()).output(), s.program.loaderCounts());
        }
        assertEquals(3, s.program.loadersReused(), s.program.loaderCounts());
        assertEquals(null, s.program.reuseOff());
    }

    /**
     * What no reset reaches (here the host's bundle cache, left uncleared, handing a reused loader an earlier run's
     * bundle) is caught by the check: the run on new classes is the outcome, and reuse is off for that program from
     * then on.
     */
    @Test
    void aReusedRunThatDiffersTurnsReuseOff() {
        withoutHostCaches(() -> {
            Program.reuseClasses(true);
            Scenario s = Scenario.main(examples.reuse.Bundle.class);
            for (int i = 0; i < 4; i++) {
                assertEquals(List.of("v made=1 asked=1"), s.run(Oracle.usual()).output(), s.program.loaderCounts());
            }
            assertEquals(1, s.program.loadersReused(), s.program.loaderCounts());
            assertTrue(s.program.reuseOff() != null && s.program.reuseOff().contains("on reused classes"), s.program.reuseOff());
        });
    }

    /**
     * Scenarios of one class loader, rewritten alike, share a program: the second scenario's first run takes a loader the
     * first's left, rather than rewriting every class again (about 250 ms a scenario: TracingTest, which makes four a
     * run, went from 112 s to 22 s). A program whose reused run differed is not handed out again.
     */
    @Test
    void scenariosShareAProgramUntilItsReuseIsTurnedOff() {
        Program.sharePrograms(true);
        Program.reuseClasses(true);
        Scenario first = Scenario.main(examples.LostUpdate.class);
        first.run(Oracle.usual());
        Scenario second = Scenario.main(examples.LostUpdate.class).memoryModel(MemoryModel.X86_64);
        assertSame(first.program, second.program);
        long reused = second.program.loadersReused();
        second.run(Oracle.usual());
        assertEquals(reused + 1, second.program.loadersReused(), second.program.loaderCounts());
        withoutHostCaches(() -> {
            Scenario s = Scenario.main(examples.reuse.Bundle.class);
            for (int i = 0; i < 4 && s.program.reuseOff() == null; i++) {
                s.run(Oracle.usual());
            }
            assertTrue(s.program.reuseOff() != null, s.program.loaderCounts());
            assertNotSame(s.program, Scenario.main(examples.reuse.Bundle.class).program);
        });
    }

    /**
     * A program a run has used is still shared after other scenarios are built: each builder step makes a program of
     * its own (a score of them for one of ConcurrencyBugsTest's), and before they were kept apart from used ones, three
     * scenarios built pushed out the program the last one ran, so the next scenario like it rewrote its classes again.
     */
    @Test
    void buildingScenariosDoesNotPushOutAProgramARunUsed() {
        Program.sharePrograms(true);
        Scenario ran = ConcurrencyBugsTest.scenario(examples.classic.StopFlag.class, "NONE", "jit+strict");
        ran.run(Oracle.usual());
        for (String settings : List.of("strict", "interrupts", "jit+interrupts")) {
            ConcurrencyBugsTest.scenario(examples.classic.StopFlag.class, "NONE", settings);
        }
        assertTrue(ran.program.isShared());
        assertSame(ran.program, ConcurrencyBugsTest.scenario(examples.classic.StopFlag.class, "NONE", "jit+strict").program);
    }

    /**
     * Scenarios share a program, and so its loaders, only when they run the same entry point: a loader that ran
     * another has defined its classes (RunEdgesTest.theLoaderAsTheProgramSeesIt saw 16 defined packages for 1), which
     * only a check of the run could catch, and the checks only sample runs once the program has seen 256 labels, which
     * every scenario of a test class's loader reached together. The classes are rewritten once all the same: the
     * programs share their rewriting.
     */
    @Test
    void onlyScenariosOfTheSameEntryPointShareAProgram() {
        Program.sharePrograms(true);
        Scenario lost = Scenario.main(examples.LostUpdate.class);
        assertSame(lost.program, Scenario.main(examples.LostUpdate.class).memoryModel(MemoryModel.X86_64).program);
        Program hello = Scenario.main(examples.HelloWorld.class).program;
        assertNotSame(lost.program, hello);
        assertSame(lost.program.sites, hello.sites, "the classes are rewritten once, for both");
        assertNotSame(Cluster.of(examples.LostUpdate.class).program, Cluster.of(examples.LostUpdate.class).program);
    }

    /** A search's runs on reused classes are checked as single runs are, against the same count. */
    @Test
    void aSearchsReusedRunsAreChecked() {
        Program.reuseClasses(false);
        SearchResult fresh = Scenario.main(examples.LostUpdate.class).explore(2, Reduction.NEEDED_DEPARTURES);
        Program.reuseClasses(true);
        Scenario s = Scenario.main(examples.LostUpdate.class);
        SearchResult reused = s.explore(2, Reduction.NEEDED_DEPARTURES);
        assertEquals(fresh.schedules(), reused.schedules());
        assertEquals(fresh.runs(), reused.runs());
        assertTrue(s.program.reuseChecks() >= 3, s.program.reuseChecks() + " checks; " + s.program.loaderCounts());
        assertTrue(s.program.reuseChecks() < reused.runs() / 2, s.program.reuseChecks() + " checks of " + reused.runs());
        assertEquals(null, s.program.reuseOff());
    }

    /** A search's reused run that differs turns reuse off, and the run on new classes is the one counted. */
    @Test
    void aSearchsReusedRunThatDiffersTurnsReuseOff() {
        withoutHostCaches(() -> {
            Program.reuseClasses(true);
            Scenario s = Scenario.main(examples.reuse.Bundle.class);
            SearchResult first = s.explore(1, Reduction.NEEDED_DEPARTURES);
            SearchResult second = s.explore(1, Reduction.NEEDED_DEPARTURES);
            assertEquals(first.outcomes().keySet(), second.outcomes().keySet());
            assertTrue(s.program.reuseOff() != null, s.program.loaderCounts());
        });
    }

    /** A cluster's runs on reused classes are checked too. */
    @Test
    void aClustersReusedRunThatDiffersTurnsReuseOff() {
        withoutHostCaches(() -> {
            Program.reuseClasses(true);
            Cluster c = Cluster.of(examples.reuse.Bundle.class)
                    .node("b", "examples.reuse.Bundle", "node");
            for (int i = 0; i < 3; i++) {
                assertEquals(List.of("v made=1 asked=1"), c.run(Oracle.usual(), h -> {
                    h.start("b");
                    h.emit((String) h.call("b", "examples.reuse.Bundle", "line"));
                }).output(), c.program.loaderCounts());
            }
            assertTrue(c.program.reuseOff() != null, c.program.loaderCounts());
        });
    }

    /** Runs {@code test} with the host's caches keyed by a loader left as they are at give-back. */
    private static void withoutHostCaches(Runnable test) {
        try {
            hostCaches(false);
            test.run();
        } finally {
            hostCaches(true);
        }
    }

    private static void hostCaches(boolean on) {
        try {
            java.lang.reflect.Field f =
                    Class.forName("nz.rd.determino.internal.sandbox.LoaderReset").getDeclaredField("hostCaches");
            f.setAccessible(true);
            f.set(null, on);
        } catch (ReflectiveOperationException e) {
            throw new AssertionError(e);
        }
    }

    /**
     * A difference only in output (the same steps and trace) is caught too: the shape above, made here by
     * leaving out the reset of what a Class keeps of a run.
     */
    @Test
    void aReusedRunThatDiffersOnlyInOutputTurnsReuseOff() throws ReflectiveOperationException {
        java.lang.reflect.Field keep =
                Class.forName("nz.rd.determino.internal.sandbox.LoaderReset").getDeclaredField("classCaches");
        keep.setAccessible(true);
        keep.set(null, false);
        try {
            Program.reuseClasses(true);
            Scenario s = Scenario.main(examples.reuse.Annotated.class);
            for (int i = 0; i < 3; i++) {
                assertEquals(List.of("true true"), s.run(Oracle.usual()).output(), s.program.loaderCounts());
            }
            assertTrue(s.program.reuseOff() != null && s.program.reuseOff().startsWith(
                    "a run on reused classes differed from the same schedule on new ones: label false"), s.program.reuseOff());
        } finally {
            keep.set(null, true);
        }
    }

    /**
     * {@code Collections}' own initialiser stores {@code modCount} in its empty list. The JVM runs it once per
     * loader, so a run on reused classes has no such store. Under ARM64 it once ordered every store after it, on
     * new classes alone: a tenth of random runs of such a program didn't replay, and a search of it diverged.
     */
    @Test
    @Tag("reproducer")
    void aStoreInAnInitialiserOfTheJdksOrdersNoOtherOnNewClasses() {
        Program.reuseClasses(true);
        Scenario s = Scenario.of(examples.jdk.UtilInside.class, "lockedIteration")
                .edition(Edition.E2026_12_MAXIMAL)
                .memoryModel(MemoryModel.ARM64);
        for (int seed = 0; seed < 60; seed++) {
            Outcome o = s.run(Oracle.random(seed, 0.2));
            assertTrue(o.kind() != Outcome.Kind.DIVERGED, "seed " + seed + ": " + o.label());
        }
        assertEquals(null, s.program.reuseOff());
    }
}
