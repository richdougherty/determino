package nz.rd.determino;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import examples.jdk.ThreadSafeOrdering;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import nz.rd.determino.run.Reduction;
import nz.rd.determino.run.Schedule;
import nz.rd.determino.run.SearchResult;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * How much a call into a THREAD_SAFE copy orders the program's own accesses around it ({@code JdkSync.call}). A
 * lock-free read the JDK table lists ({@code ConcurrentHashMap.get}) is an acquire only, as on a real JVM: it doesn't
 * order an earlier plain store before a later plain load. Every other call stays a full fence, stronger than the
 * JDK's contract but what HotSpot's CAS or lock is on x86. Pinned as it is.
 */
class ThreadSafeOrderingTest {
    private static final MemoryModel[] WEAK = {MemoryModel.X86_64, MemoryModel.ARM64, MemoryModel.JMM};

    private static Scenario of(String method, MemoryModel model) {
        return Scenario.of(ThreadSafeOrdering.class, method).memoryModel(model).edition(Edition.E2026_12_MINIMAL);
    }

    /** The control: plain store buffering shows {@code 0 0} under each weak model, within two departures. */
    @Test
    void plainStoreBufferingReadsZeroZeroUnderEachWeakModel() {
        for (MemoryModel model : WEAK) {
            SearchResult r = of("plain", model).explore(2, Reduction.NEEDED_DEPARTURES);
            Schedule zeros = r.schedules().get("0 0");
            assertTrue(zeros != null, model + ": " + r.outcomes().keySet());
            assertEquals("0 0", of("plain", model).replay(zeros).label(), model.name());
        }
    }

    /**
     * Store buffering with a {@code ConcurrentHashMap.get} between each write and read, guided: thread a runs to its
     * end, then b, whose read of x sees a's store still unpublished (under X86_64, held in a's buffer; under ARM64 and
     * the JMM, an older write). A real JVM can read {@code 0 0} here, x86 included. Before, the get was a full fence.
     */
    @Test
    void aGetBetweenTheWriteAndTheReadIsAnAcquireOnlySoZeroZeroIsSeen() {
        List<String> wrong = new ArrayList<>();
        for (MemoryModel model : WEAK) {
            Script script = model == MemoryModel.X86_64
                    ? new Script()
                            .holdStores("a")
                            .runUntil("a", Script.about("store reaches memory"))
                            .runToEnd("b")
                            .runToEnd("a")
                    : new Script().runToEnd("a").sees("b", Script.on("Cell.x"), "0").runToEnd("b");
            String label = of("mapGetBetween", model).run(script).label();
            if (!label.equals("0 0")) {
                wrong.add(model + ": " + label + "\n" + script.log());
            }
        }
        assertEquals(List.of(), wrong);
    }

    /**
     * Today's behaviour, stronger than the JDK's contract: a put between is a full fence, so {@code 0 0} is never seen
     * under any model. Right for x86 (the put's CAS is a locked instruction); under the JMM a real JVM may read
     * {@code 0 0}. Should this start failing, update the open question.
     */
    @Test
    void aPutBetweenTheWriteAndTheReadIsAFullFenceSoZeroZeroIsNeverSeen() {
        for (MemoryModel model : WEAK) {
            SearchResult r = of("mapPutBetween", model).explore(2, Reduction.NEEDED_DEPARTURES);
            assertTrue(r.complete(), model.name());
            assertFalse(r.outcomes().containsKey("0 0"), model + ": " + r.outcomes().keySet());
            assertTrue(r.outcomes().containsKey("1 1"), model + ": " + r.outcomes().keySet());
        }
    }

    /** A get that finds the key acquires what the put released: the write before the put is always seen. */
    @Test
    void aGetThatFindsAPutKeySeesTheWritesBeforeThePut() {
        for (MemoryModel model : WEAK) {
            SearchResult r = of("putThenGetPublishes", model).explore(2, Reduction.NEEDED_DEPARTURES);
            assertTrue(r.complete(), model.name());
            assertEquals(Set.of("1", "-1"), r.outcomes().keySet(), model.name());
        }
    }

    /** A look at a map that misses an entry, and a load that misses the flag raised before that look: on no machine both. */
    @Test
    @Tag("reproducer")
    void aFlagRaisedBeforeALookAndAnEntryPutBeforeTheFlagIsReadDontMissEachOther() {
        List<String> wrong = new ArrayList<>();
        for (MemoryModel model : List.of(MemoryModel.ARM64, MemoryModel.POWER, MemoryModel.ARM32, MemoryModel.JMM)) {
            for (String method : List.of("flagThenMapGet", "flagThenListSize", "fencedFlagThenMapGet")) {
                SearchResult r = of(method, model).explore(2, Reduction.NEEDED_DEPARTURES);
                assertTrue(r.complete(), model + " " + method);
                if (!r.outcomes().keySet().equals(Set.of("false 1", "true 0", "true 1"))) {
                    wrong.add(model + " " + method + ": " + r.outcomes().keySet());
                }
            }
        }
        assertEquals(List.of(), wrong);
    }

    /**
     * HotSpot's wrapper round a native method has a full barrier on the way back, on every processor: with one between each
     * thread's write and its read, one of them sees the other's. By the JMM's letter none of these calls orders anything.
     */
    @Test
    @Tag("reproducer")
    void aNativeCallBetweenAWriteAndAReadIsAFullFence() {
        List<String> wrong = new ArrayList<>();
        for (MemoryModel model : List.of(MemoryModel.X86_64, MemoryModel.ARM64, MemoryModel.ARM32, MemoryModel.POWER)) {
            for (String call : List.of(
                    "none", "unpark", "unpark, park", "parkNanos", "yield", "sleep", "sleep(0)", "interrupt", "start",
                    "file")) {
                SearchResult r = Scenario.of(ThreadSafeOrdering.class, "nativeCallBetween", call)
                        .memoryModel(model)
                        .explore(2, Reduction.NEEDED_DEPARTURES);
                if (!r.complete() || r.outcomes().containsKey("0 0") != call.equals("none")) {
                    wrong.add(model + " " + call + ": " + r.outcomes().keySet() + (r.complete() ? "" : " incomplete"));
                }
            }
        }
        assertEquals(List.of(), wrong);
    }
}
