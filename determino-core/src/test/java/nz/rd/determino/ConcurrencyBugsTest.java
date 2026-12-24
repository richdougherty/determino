package nz.rd.determino;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;

import examples.classic.BoundedBuffer;
import examples.classic.MichaelScottQueue;
import examples.classic.StopFlag;
import examples.classic.TreiberStack;
import examples.faults.AtLeastOnce;
import examples.faults.HalfUpdate;
import examples.faults.LockLeak;
import examples.faults.WorkerStart;
import examples.interrupts.Cancellation;
import examples.interrupts.Transfer;
import examples.juc.Barriers;
import examples.juc.ConditionBuffer;
import examples.juc.Exchanging;
import examples.juc.FutureHandoff;
import examples.juc.Latches;
import examples.juc.LockCounter;
import examples.juc.LockInterruptibly;
import examples.juc.LockOrdering;
import examples.juc.MapCounting;
import examples.juc.PoolStarvation;
import examples.juc.ReadWriteCache;
import examples.juc.SemaphoreLimit;
import examples.juc.ShutdownRace;
import examples.juc.StampedPoint;
import examples.queues.MpscArrayQueue;
import java.util.Set;
import java.util.TreeSet;
import java.util.stream.Stream;
import nz.rd.determino.run.Oracle;
import nz.rd.determino.run.Outcome;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

/**
 * A catalogue of concurrency bugs, each with correct and broken variants: a correct variant never gives anything but
 * its one result, under the strictest settings (the JMM's letter, spurious wakeups) and on x86; a broken one is made to
 * fail, and the failing schedule replays. All of java.util.concurrent runs inside as the JDK's own code.
 */
class ConcurrencyBugsTest {
    /**
     * Settings by name: "strict" is the JMM's letter with spurious wakeups;
     * "interrupts" injects interrupts from outside at blocking calls; anything else is the JMM.
     */
    static Scenario scenario(Class<?> program, String variant, String settings) {
        Scenario s = Scenario.of(program, "scenario", variant).treat(Treatment.UNDER_TEST, JdkGroups.CONCURRENCY).memoryModel(MemoryModel.JMM);
        for (String part : settings.split("\\+")) {
            s = switch (part) {
                case "strict" -> s.spuriousWakeups();
                case "interrupts" -> s.interrupts();
                // A JIT's hoisted loads.
                case "jit" -> s.hoistedReads();
                // ArrayList inside the boundary, so unsynchronised use of one can race.
                case "lists" -> s.treat(Treatment.UNDER_TEST, java.util.stream.Stream.concat(s.program.rewriting.surrogates().stream(), Stream.of("java.util.ArrayList")).toArray(String[]::new));
                // OutOfMemoryErrors at allocations off the main (harness) thread; thread starts failing.
                case "oom" -> s.faults(0.05, "!main", nz.rd.determino.Fault.OUT_OF_MEMORY);
                case "thread-start" -> s.faults(0.3, "*", nz.rd.determino.Fault.THREAD_START);
                default -> s;
            };
        }
        return s;
    }

    static Stream<Arguments> correct() {
        return Stream.of(
                Arguments.of(MpscArrayQueue.class, "NONE", "ok", "strict"),
                Arguments.of(StopFlag.class, "NONE", "stopped", "jit+strict"),
                Arguments.of(BoundedBuffer.class, "NONE", "xxxxxx", "strict"),
                Arguments.of(TreiberStack.class, "NONE", "a1 a2 b1 b2", "strict"),
                Arguments.of(MichaelScottQueue.class, "NONE", "a1 a2 b1 b2", "strict"),
                Arguments.of(Cancellation.class, "NONE", "stopped", "strict"),
                Arguments.of(Transfer.class, "NONE", "total=200", "strict+interrupts"),
                Arguments.of(LockCounter.class, "NONE", "count=10", "strict"),
                Arguments.of(ConditionBuffer.class, "NONE", "xxxxxx", "strict"),
                Arguments.of(Latches.class, "NONE", "1 2 3", "strict"),
                Arguments.of(SemaphoreLimit.class, "NONE", "ok", "strict"),
                Arguments.of(LockOrdering.class, "NONE", "ok", "strict"),
                Arguments.of(LockInterruptibly.class, "NONE", "ok", "strict+interrupts"),
                Arguments.of(PoolStarvation.class, "NONE", "ok", "strict"),
                Arguments.of(MapCounting.class, "NONE", "w=6", "strict"),
                Arguments.of(MapCounting.class, "PUT_IF_ABSENT_COUNTER", "w=6", "strict"),
                Arguments.of(ShutdownRace.class, "NONE", "ran=3 rejected=0", "strict"),
                Arguments.of(FutureHandoff.class, "NONE", "first=42 sum=14", "lists+strict"),
                Arguments.of(ReadWriteCache.class, "NONE", "KK computed=1", "strict"),
                Arguments.of(StampedPoint.class, "NONE", "ok", "strict"),
                Arguments.of(Barriers.class, "NONE", "ok", "strict"),
                Arguments.of(Barriers.class, "NONE_PHASER", "ok", "strict"),
                Arguments.of(Exchanging.class, "NONE", "from1 from0", "strict"),
                Arguments.of(HalfUpdate.class, "NONE", "total=200", "oom+strict"),
                Arguments.of(HalfUpdate.class, "ROLLBACK", "total=200", "oom+strict"),
                Arguments.of(AtLeastOnce.class, "NONE", "delivered=[0, 1, 2, 3]", "oom+strict"),
                Arguments.of(LockLeak.class, "NONE", "ok", "oom+strict"),
                Arguments.of(WorkerStart.class, "NONE", "ok", "thread-start+strict"));
    }

    static Stream<Arguments> broken() {
        return Stream.of(
                // Only once compiled: the plain flag is read once.
                Arguments.of(StopFlag.class, "PLAIN_FLAG", "stopped", "jit"),
                // JCTools' MpscArrayQueue (sun.misc.Unsafe).
                Arguments.of(MpscArrayQueue.class, "PLAIN_ELEMENT_STORE", "ok", "default"),
                Arguments.of(MpscArrayQueue.class, "NO_SPIN_ON_NULL", "ok", "default"),
                // INDEX_BEFORE_CLEAR and NON_ATOMIC_CLAIM are guided to their race below.
                Arguments.of(BoundedBuffer.class, "NOTIFY", "xxxxxx", "default"),
                Arguments.of(BoundedBuffer.class, "IF_NOT_WHILE", "xxxxxx", "default"),
                Arguments.of(TreiberStack.class, "NO_CAS", "a1 a2 b1 b2", "default"),
                Arguments.of(TreiberStack.class, "CHECK_THEN_SET_POP", "a1 a2 b1 b2", "default"),
                Arguments.of(MichaelScottQueue.class, "PLAIN_LINK", "a1 a2 b1 b2", "default"),
                Arguments.of(MichaelScottQueue.class, "NO_CAS_DEQUEUE", "a1 a2 b1 b2", "default"),
                Arguments.of(Cancellation.class, "SWALLOW", "stopped", "default"),
                Arguments.of(Cancellation.class, "CLEARS_THEN_CONTINUES", "stopped", "default"),
                Arguments.of(Transfer.class, "NO_ROLLBACK", "total=200", "interrupts"),
                Arguments.of(Transfer.class, "UNLOCKED_ROLLBACK", "total=200", "interrupts"),
                Arguments.of(LockCounter.class, "ONE_UNLOCKED", "count=10", "default"),
                Arguments.of(ConditionBuffer.class, "WRONG_CONDITION", "xxxxxx", "default"),
                Arguments.of(ConditionBuffer.class, "ONE_CONDITION_SIGNAL", "xxxxxx", "default"),
                Arguments.of(ConditionBuffer.class, "IF_NOT_WHILE", "xxxxxx", "default"),
                Arguments.of(Latches.class, "COUNT_DOWN_FIRST", "1 2 3", "default"),
                Arguments.of(SemaphoreLimit.class, "RELEASE_WITHOUT_ACQUIRE", "ok", "default"),
                Arguments.of(LockOrdering.class, "BLOCKING_LOCKS", "ok", "default"),
                Arguments.of(LockInterruptibly.class, "LOCK_INSIDE_TRY", "ok", "interrupts"),
                Arguments.of(LockInterruptibly.class, "IGNORE_AND_PROCEED", "ok", "interrupts"),
                Arguments.of(PoolStarvation.class, "SINGLE_THREAD", "ok", "default"),
                Arguments.of(MapCounting.class, "GET_THEN_PUT", "w=6", "default"),
                Arguments.of(MapCounting.class, "PLAIN_INCREMENT", "w=6", "default"),
                Arguments.of(ShutdownRace.class, "NO_JOIN", "ran=3 rejected=0", "default"),
                Arguments.of(ShutdownRace.class, "SHUTDOWN_NOW", "ran=3 rejected=0", "default"),
                Arguments.of(FutureHandoff.class, "SLEEP_INSTEAD_OF_GET", "first=42 sum=14", "default"),
                Arguments.of(FutureHandoff.class, "MISSED_FUTURE", "first=42 sum=14", "default"),
                Arguments.of(FutureHandoff.class, "SHARED_LIST", "first=42 sum=14", "lists"),
                Arguments.of(ReadWriteCache.class, "UPGRADE", "KK computed=1", "default"),
                Arguments.of(ReadWriteCache.class, "NO_RECHECK", "KK computed=1", "default"),
                Arguments.of(ReadWriteCache.class, "WRITE_UNDER_READ_LOCK", "KK computed=1", "default"),
                Arguments.of(StampedPoint.class, "NO_VALIDATE", "ok", "default"),
                Arguments.of(StampedPoint.class, "VALIDATE_FIRST", "ok", "default"),
                Arguments.of(Barriers.class, "READ_BEFORE_AWAIT", "ok", "default"),
                Arguments.of(Barriers.class, "WRONG_PARTIES", "ok", "default"),
                Arguments.of(Barriers.class, "ARRIVE_WITHOUT_WAITING", "ok", "default"),
                Arguments.of(Exchanging.class, "THIRD_PARTY", "from1 from0", "default"),
                // Injected faults: half-updated state, lost messages, leaked locks and counts.
                Arguments.of(HalfUpdate.class, "ALLOCATE_MIDWAY", "total=200", "oom"),
                Arguments.of(AtLeastOnce.class, "COMMIT_THEN_PROCESS", "delivered=[0, 1, 2, 3]", "oom"),
                Arguments.of(LockLeak.class, "NO_FINALLY", "ok", "oom"),
                Arguments.of(WorkerStart.class, "COUNT_BEFORE_START", "ok", "thread-start"));
    }

    private static Set<String> outcomes(Scenario s, int seeds) {
        Set<String> seen = new TreeSet<>();
        for (int seed = 0; seed < seeds; seed++) {
            Outcome o = s.run(Oracle.random(seed, 0.3));
            if (o.kind() != Outcome.Kind.PRUNED) { // A discarded run (a promise not kept, under 2026-12-typical's load buffering).
                seen.add(o.label());
            }
        }
        return seen;
    }

    @ParameterizedTest(name = "{0} {1} never fails ({3})")
    @MethodSource("correct")
    void correctVariantsNeverFail(Class<?> program, String variant, String correct, String settings) {
        Scenario s = scenario(program, variant, settings);
        assertEquals(correct, s.run(Oracle.usual()).label(), "the usual run");
        assertEquals(Set.of(correct), outcomes(s, 40));
    }

    /** Correct programs are correct on x86 and ARM too: any failure here is a memory-model bug. */
    @ParameterizedTest(name = "{0} {1} never fails on x86 or ARM ({3})")
    @MethodSource("correct")
    void correctVariantsNeverFailOnHardware(Class<?> program, String variant, String correct, String settings) {
        assertEquals(Set.of(correct), outcomes(scenario(program, variant, settings).memoryModel(MemoryModel.X86_64), 15), "x86");
        assertEquals(Set.of(correct), outcomes(scenario(program, variant, settings).memoryModel(MemoryModel.ARM64), 15), "ARM");
    }

    @ParameterizedTest(name = "{0} {1} is made to fail ({3})")
    @MethodSource("broken")
    void brokenVariantsAreMadeToFail(Class<?> program, String variant, String correct, String settings) {
        // Some fail by hanging (a lost stop flag, a leaked lock): a run to the default limit, 1,000,000 steps, took
        // seconds, twice with the replay. Every correct run here ends in far fewer.
        Scenario s = scenario(program, variant, settings).stepLimit(100_000);
        // The failing run recorded when a search first found it, replayed: one run, not up to 300.
        Outcome failure = RecordedSchedules.find(
                "bugs/" + program.getSimpleName() + "." + variant + "@" + settings,
                s,
                o -> !o.label().equals(correct),
                () -> {
                    for (int seed = 0; seed < 300; seed++) {
                        Outcome o = s.run(Oracle.random(seed, 0.3));
                        if (!o.label().equals(correct)) {
                            return o;
                        }
                    }
                    return null;
                });
        assertNotNull(failure, variant + " was never made to fail");
        assertEquals(failure.label(), s.run(Oracle.replay(failure.schedule(), false)).label(), "its schedule replays");
    }

    // ---- Guided: one run straight to the race, where a random search took a minute or more ----

    /** The queue the guided runs share, with a step limit: a lost element leaves the consumer waiting for ever. */
    private static Scenario mpsc(String variant) {
        return scenario(MpscArrayQueue.class, variant, "default").stepLimit(20_000);
    }

    /** The guided run of {@code variant}: its outcome, after checking every step of the script happened. */
    private static Outcome guided(String variant, java.util.function.Supplier<Script> script) {
        Script s = script.get();
        Outcome o = mpsc(variant).run(s);
        s.assertFinished();
        return o;
    }

    /**
     * MpscArrayQueue's consumer publishes the new consumer index before it clears the slot: a producer that has
     * wrapped round fills the slot, and the clear wipes its element. Producer a fills both slots; the consumer takes
     * a1 and stops before its clear; a puts a3 into the slot; the clear wipes it, and the consumer waits for ever for
     * a sixth element (the step limit, which the correct queue's usual run is well within).
     */
    @Test
    void aConsumerThatPublishesItsIndexBeforeClearingWipesAWrappedElement() {
        Script.Condition store = Script.about("Unsafe.putReferenceRelease"); // a producer's element into its slot
        Outcome o = guided("INDEX_BEFORE_CLEAR", () -> new Script()
                .runUntil("a", store, 2) // a1 stored, about to store a2
                .runUntil("consumer", Script.about("Unsafe.putReference").and(Script.in("MpscArrayQueue.poll"))) // the clear
                .runUntil("a", store, 2) // a2 stored, a3's slot claimed: about to store it
                .runToEnd("a")
                .runToEnd("consumer")
                .runToEnd("b"));
        assertEquals(Outcome.Kind.STEP_LIMIT, o.kind(), o.toString()); // the consumer spins on the wiped slot
        assertEquals("ok", mpsc("NONE").run(Oracle.usual()).label());
    }

    /**
     * Producers that claim a slot with a read and a write instead of a CAS: a and b both read the producer index,
     * both write it one on, and both store into the one slot. The same run of the correct queue (whose claim is the
     * CAS) gives {@code ok}.
     */
    @Test
    void producersThatClaimWithAReadAndAWriteClaimTheSameSlot() {
        Script.Condition claim = Script.about("Unsafe.putLongVolatile"); // NON_ATOMIC_CLAIM's write of the index
        Outcome o = guided("NON_ATOMIC_CLAIM", () -> new Script()
                .runUntil("a", claim)
                .runUntil("b", claim)
                .runToEnd("a")
                .runToEnd("b")
                .runToEnd("consumer"));
        assertNotEquals("ok", o.label(), o.toString());
        Outcome correct = guided("NONE", () -> new Script()
                .runUntil("a", Script.about("Unsafe.compareAndSetLong"))
                .runUntil("b", Script.about("Unsafe.compareAndSetLong"))
                .runToEnd("a")
                .runToEnd("b")
                .runToEnd("consumer"));
        assertEquals("ok", correct.label());
    }
}
