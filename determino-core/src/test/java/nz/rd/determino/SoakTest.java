package nz.rd.determino;

import static org.junit.jupiter.api.Assertions.assertEquals;

import examples.dcl.FinalFields;
import examples.dcl.LazyInit;
import examples.dcl.Memoize;
import examples.faults.CollectionHunt;
import examples.juc.ExecutorProbe;
import examples.park.Latch;
import examples.park.ParkingMutex;
import examples.promise.Scenarios;
import examples.queues.MpscLinkedQueue;
import examples.queues.SpscRing;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.function.UnaryOperator;
import java.util.stream.Stream;
import nz.rd.determino.run.Oracle;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

/**
 * A soak test: the normal tests' correct programs in far more random runs, under every weak model (the JMM's letter, TSO,
 * ARM). It says that no failure was found in those runs, not that there is none. Not part of
 * the normal build: {@code mvn -Psoak test -Dtest=SoakTest}. The litmus table is {@code LitmusTest}'s, searched
 * exhaustively at bound 2, and the long-run bug that uniform random runs rarely find is in {@link SchedulerTest}.
 */
@Tag("soak")
class SoakTest {
    /**
     * The weak models: the JMM's letter, TSO, ARM, and the two that aren't multi-copy atomic, ARMv7 and POWER. The
     * JMM's letter for the program's classes too: without the dependency ordering 2026-12-typical gives them.
     */
    static final Map<String, UnaryOperator<Scenario>> WEAK = new TreeMap<>(Map.of(
            "JMM", s -> s.memoryModel(MemoryModel.JMM).dependencyOrdering(false),
            "TSO", s -> s.memoryModel(MemoryModel.X86_64),
            "ARM", s -> s.memoryModel(MemoryModel.ARM64),
            "ARM32", s -> s.memoryModel(MemoryModel.ARM32),
            "POWER", s -> s.memoryModel(MemoryModel.POWER)));

    /**
     * Every run of {@code seeds} ends {@code correct}, but those discarded: under ARM's load buffering a run whose
     * promised value no thread then stored ends {@code PRUNED}, which is no outcome of the program ({@link Scenario}).
     * The correct outcome must still be seen.
     */
    private static void noFailureIn(int seeds, Scenario s, String correct, String what) {
        Map<String, Integer> seen = new TreeMap<>();
        int pruned = 0;
        for (int seed = 0; seed < seeds; seed++) {
            nz.rd.determino.run.Outcome o = s.run(Oracle.random(seed, 0.3));
            if (o.kind() == nz.rd.determino.run.Outcome.Kind.PRUNED) {
                pruned++;
                continue;
            }
            seen.putIfAbsent(o.label(), seed);
        }
        assertEquals(Set.of(correct), seen.keySet(), what + ": " + seen + ", " + pruned + " discarded");
    }

    // ---- correct programs, under every model ----

    @ParameterizedTest(name = "catalogue {0} {1} doesn't fail ({3})")
    @MethodSource("nz.rd.determino.ConcurrencyBugsTest#correct")
    void catalogueCorrectEverywhere(Class<?> program, String variant, String correct, String settings) {
        WEAK.forEach((name, m) -> noFailureIn(150, m.apply(ConcurrencyBugsTest.scenario(program, variant, settings)), correct, name));
    }

    static Stream<Arguments> correctPrograms() {
        List<Arguments> rows = new ArrayList<>();
        for (String v : new String[] {"VOLATILE", "VOLATILE_LOCAL", "SYNCHRONIZED", "HOLDER", "FINAL_FIELD"}) {
            rows.add(Arguments.of(LazyInit.class, "race", v, "42 42"));
        }
        rows.add(Arguments.of(FinalFields.class, "race", "RELY_FINAL", "42 42"));
        rows.add(Arguments.of(FinalFields.class, "race", "RELY_DEEP", "42 42"));
        rows.add(Arguments.of(Memoize.class, "race", "FAITHFUL", "1 1 calls=1"));
        rows.add(Arguments.of(Latch.class, "scenario", "NONE", "ok ok"));
        rows.add(Arguments.of(ParkingMutex.class, "scenario", "NONE", "counter=9"));
        rows.add(Arguments.of(SpscRing.class, "scenario", "NONE", "123456"));
        rows.add(Arguments.of(MpscLinkedQueue.class, "scenario", "NONE", "ok"));
        return rows.stream();
    }

    @ParameterizedTest(name = "{0} {2} doesn't fail")
    @MethodSource("correctPrograms")
    void correctProgramsEverywhere(Class<?> c, String method, String variant, String correct) {
        WEAK.forEach((name, m) -> {
            Scenario s = m.apply(Scenario.of(c, method, variant)).spuriousWakeups();
            noFailureIn(300, name.equals("JMM") ? s.incoherentPlainReads() : s, correct, name);
        });
    }

    static Stream<Arguments> promiseScenarios() {
        return Stream.of("callbacksRaceCompletion", "racingCompleters", "publication", "poolTasks", "flatMapLinking",
                "flatMapLoop", "sharedInnerLinking").map(Arguments::of);
    }

    @ParameterizedTest(name = "promise {0} has one outcome everywhere")
    @MethodSource("promiseScenarios")
    void promisesEverywhere(String scenario) {
        String expected = Scenario.of(Scenarios.class, scenario, "NONE").run(Oracle.usual()).label();
        WEAK.forEach((name, m) -> noFailureIn(200, m.apply(Scenario.of(Scenarios.class, scenario, "NONE")), expected, name));
    }

    // ---- the JDK's own java.util.concurrent, inside ----

    static Stream<Arguments> collections() {
        return Stream.of("ConcurrentHashMap", "ConcurrentSkipListMap", "ConcurrentSkipListSet", "ConcurrentLinkedQueue",
                "ConcurrentLinkedDeque", "LinkedBlockingQueue", "LinkedBlockingDeque", "ArrayBlockingQueue",
                "PriorityBlockingQueue", "LinkedTransferQueue", "CopyOnWriteArrayList", "CopyOnWriteArraySet").map(Arguments::of);
    }

    static Scenario jdk(UnaryOperator<Scenario> model, Class<?> c, String method, Object... args) {
        return model.apply(Scenario.of(c, method, args).treat(Treatment.UNDER_TEST, JdkGroups.CONCURRENCY));
    }

    /**
     * The JDK's collections rely on dependency ordering ({@code FaultsTest}), which the JMM has for all code or none,
     * so the JMM row here is the JMM with {@link Sandbox#dependencyOrdering()} (what was JMM_DEPENDENCIES).
     */
    static UnaryOperator<Scenario> forJdk(String name, UnaryOperator<Scenario> m) {
        return name.equals("JMM") ? s -> s.memoryModel(MemoryModel.JMM).dependencyOrdering() : m;
    }

    @ParameterizedTest(name = "JDK {0} is consistent everywhere")
    @MethodSource("collections")
    void jdkCollectionsEverywhere(String collection) {
        WEAK.forEach((name, m) -> noFailureIn(100, jdk(forJdk(name, m), CollectionHunt.class, "scenario", collection), "consistent", name));
    }

    @ParameterizedTest(name = "JDK executors and futures: {0}")
    @MethodSource("executorProbes")
    void jdkExecutorsEverywhere(String probe, String expected) {
        WEAK.forEach((name, m) -> noFailureIn(100, jdk(forJdk(name, m), ExecutorProbe.class, probe), expected, name));
    }

    static Stream<Arguments> executorProbes() {
        return Stream.of(Arguments.of("pool", "sum=30 terminated=true"), Arguments.of("map", "k0=6 k1=4"),
                Arguments.of("completable", "result=42"));
    }
}
