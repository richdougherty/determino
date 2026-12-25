package bugs;

import org.junit.jupiter.api.Tag;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Locale;
import java.util.Set;
import java.util.TreeSet;
import java.util.stream.Stream;
import nz.rd.determino.Determino;
import nz.rd.determino.Program;
import nz.rd.determino.Search;
import nz.rd.determino.Setup;
import nz.rd.determino.interp.Ending;
import nz.rd.determino.interp.Platform;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;

/**
 * Each fault of {@link Pairs} is found by a search with the bound that it has by itself, and of the mended program no other outcome is found
 * than what the sources allow. Section numbers without a name are of the Java Language Specification, 21.
 */
@Tag("slow")
class PairsTest {
    /**
     * @param fault how a wrong run ends, as the start of its outcome; "cut" where it goes on for ever, and was stopped after very many steps
     * @param may all that may come out of the mended program
     */
    record Pair(String name, Setup on, Program wrong, String fault, Program mended, Set<String> may, String source) {
        @Override
        public String toString() {
            return name;
        }
    }

    private static final Setup TURNS = Determino.on(Platform.sequential());
    private static final Setup X86 = Determino.on(Platform.hotspot(Platform.Arch.X86_64, Platform.Tier.C2));
    private static final Setup ARM = Determino.on(Platform.hotspot(Platform.Arch.AARCH64, Platform.Tier.C2));

    private static Pair pair(String name, Program wrong, String fault, Program mended, String may, String source) {
        return new Pair(name, TURNS, wrong, fault, mended, Set.of(may), source);
    }

    static Stream<Pair> pairs() {
        return Stream.of(
                pair("count++ in two threads", () -> Pairs.counter(false), "3", () -> Pairs.counter(true), "4",
                        "15.14.2: ++ reads, adds and stores; 17.1: one thread at a time has a monitor"),
                pair("count++ on a volatile", () -> Pairs.volatileCounter(false), "1", () -> Pairs.volatileCounter(true), "2",
                        "15.14.2 as above, and 8.3.1.4 orders the accesses but joins none; AtomicInteger.incrementAndGet: \"Atomically increments\""),
                pair("wait() without a loop", () -> Pairs.waitWithoutLoop(false), "took nothing", () -> Pairs.waitWithoutLoop(true), "sum 3",
                        "17.2.1: between the wake-up and the lock taken again others may have it; Object.wait asks for a loop"),
                pair("notify() where two kinds wait", () -> Pairs.notifyOne(false), "stuck", () -> Pairs.notifyOne(true), "sum 3",
                        "17.2.2: there is no guarantee which thread in the wait set is selected"),
                pair("locks in two orders", () -> Pairs.lockOrder(false), "stuck", () -> Pairs.lockOrder(true), "110, 90",
                        "17.1: a thread that locks a monitor held by another waits; nothing takes a monitor away"),
                pair("get, then put", () -> Pairs.getThenPut(false), "1", () -> Pairs.getThenPut(true), "2",
                        "ConcurrentHashMap.merge: \"The entire method invocation is performed atomically\"; two calls are two"),
                pair("made on first use", () -> Pairs.lazyInit(false), "two", () -> Pairs.lazyInit(true), "one",
                        "17.4.3: nothing orders the two threads' looks and writes; 17.1 for the mended one"),
                pair("a signal before the wait", () -> Pairs.missedSignal(false), "stuck", () -> Pairs.missedSignal(true), "went on",
                        "17.2.2: notifyAll removes those that are in the wait set then"),
                pair("signal() where two kinds wait", () -> Pairs.signalOnOneCondition(false), "stuck", () -> Pairs.signalOnOneCondition(true), "both went on",
                        "Condition.signal: \"one is selected for waking up\""),
                pair("a read lock upgraded", () -> Pairs.readLockUpgraded(false), "stuck", () -> Pairs.readLockUpgraded(true), "K",
                        "ReentrantReadWriteLock: \"upgrading from a read lock to the write lock is not possible\""),
                pair("not looked again under the lock", () -> Pairs.notLookedAgainUnderTheWriteLock(false), "computed 2", () -> Pairs.notLookedAgainUnderTheWriteLock(true), "computed 1",
                        "ReentrantReadWriteLock's example: \"Recheck state because another thread might have acquired write lock\""),
                pair("released without acquiring", () -> Pairs.releasedWithoutAcquiring(false), "at most 2", () -> Pairs.releasedWithoutAcquiring(true), "at most 1 inside",
                        "Semaphore.release: \"no requirement that a thread that releases a permit must have acquired that permit\""),
                pair("counted down too early", () -> Pairs.countedDownTooEarly(false), "0", () -> Pairs.countedDownTooEarly(true), "42",
                        "CountDownLatch: what comes before countDown() happens-before the return from await()"),
                pair("a task that waits for its own pool", () -> Pairs.taskWaitsForTaskOfItsOwnPool(false), "stuck", () -> Pairs.taskWaitsForTaskOfItsOwnPool(true), "inner",
                        "Executors.newFixedThreadPool: when all threads are active, tasks \"wait in the queue until a thread is available\""),
                pair("shut down too early", () -> Pairs.shutDownTooEarly(false), "refused", () -> Pairs.shutDownTooEarly(true), "ran 1",
                        "ExecutorService.shutdown: \"no new tasks will be accepted\""),
                pair("shutdownNow()", () -> Pairs.shutDownNow(false), "ran 1", () -> Pairs.shutDownNow(true), "ran 2",
                        "ExecutorService.shutdownNow: \"halts the processing of waiting tasks\"; shutdown: \"previously submitted tasks are executed\""),
                pair("checked, then set", () -> Pairs.checkedThenSet(false), "both took", () -> Pairs.checkedThenSet(true), "one each",
                        "AtomicReference.compareAndSet: \"Atomically sets\"; get() and set() are two steps"),
                pair("an optimistic read not validated", () -> Pairs.optimisticReadNotValidated(false), "torn", () -> Pairs.optimisticReadNotValidated(true), "a point",
                        "StampedLock: fields read optimistically \"may be wildly inconsistent\" until validated"),
                pair("an interrupt swallowed", () -> Pairs.interruptSwallowed(false), "cut", () -> Pairs.interruptSwallowed(true), "stopped",
                        "Thread.sleep: \"The interrupted status of the current thread is cleared when this exception is thrown\""),
                pair("locked after an exception", () -> Pairs.keptLockedAfterAnException(false), "stuck", () -> Pairs.keptLockedAfterAnException(true), "went on",
                        "14.20.2: a finally block runs however the try block ends; Lock asks for unlock() in one"),
                pair("asked, then taken", () -> Pairs.askedThenTaken(false), "sold twice", () -> Pairs.askedThenTaken(true), "fine",
                        "Collections.synchronizedList: each call locks the list, and the user who needs more than one locks it too"),
                pair("one read from a socket", () -> Pairs.oneRead(false), "h", () -> Pairs.oneRead(true), "hello",
                        "InputStream.read: \"An attempt is made to read as many as len bytes, but a smaller number may be read\""),
                new Pair("a stop flag that isn't volatile", X86, () -> Pairs.stopFlag(false), "cut", () -> Pairs.stopFlag(true), Set.of("stopped"),
                        "17.3: \"the compiler is free to read the field this.done just once\""),
                new Pair("a flag set after the data", ARM, () -> Pairs.flagBeforeData(false), "ready, 0", () -> Pairs.flagBeforeData(true), Set.of("ready, 42", "not ready"),
                        "17.4.5: only a volatile write happens-before the read that sees it"),
                new Pair("a file renamed before it is on the disk", TURNS.with("crash"), Pairs::savedWithoutSync, "crashed: an empty file", Pairs::savedWithSync,
                        Set.of("saved", "crashed: saved", "crashed: not saved yet"), "FileDescriptor.sync: \"Force all system buffers to synchronize with the underlying device\"; POSIX rename says nothing of the content"));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("pairs")
    void foundAndMended(Pair p) {
        long began = System.nanoTime();
        Search wrong = p.on.search(p.wrong), mended = p.on.search(p.mended);
        double seconds = (System.nanoTime() - began) / 1e9;
        Set<String> found = new TreeSet<>(wrong.outcomes());
        found.removeIf(o -> !o.startsWith(p.fault) || p.may.contains(o));
        assertFalse(found.isEmpty(), "not found: " + p.fault + "\n" + wrong);
        int first = found.stream().mapToInt(wrong::firstIn).min().orElseThrow();
        System.out.println(String.format(Locale.ROOT, "| %s | %d | %s | %s | %.1f |", p.name, first, said(wrong), said(mended), seconds));
        assertTrue(first <= 200, "found in run " + first + "\n" + wrong);
        assertEquals(p.may, mended.outcomes(), mended.toString());
        assertTrue(mended.outcomes(Ending.CUT).isEmpty(), mended.toString());
        String fault = found.iterator().next();
        assertEquals(fault, wrong.run(fault).again().outcome());
    }

    private static String said(Search s) {
        return s.runs() + (s.finished() ? ", nothing left" : "");
    }
}
