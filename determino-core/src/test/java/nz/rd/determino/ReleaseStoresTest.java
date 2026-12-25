package nz.rd.determino;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import examples.arrays.ReleaseStores;
import examples.arrays.WeakCas;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import nz.rd.determino.run.Reduction;
import nz.rd.determino.run.SearchResult;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * Release, ordered and opaque stores under TSO (x86): plain {@code mov}s, which wait in the store buffer, whichever
 * way Java makes them; volatile stores are followed by a locked instruction. And weak compare-and-sets, whichever
 * way made, may fail spuriously when asked, strong ones never.
 */
class ReleaseStoresTest {
    /**
     * The outcomes of random runs (departures at 0.3), until one is {@code wanted} or {@link #SEEDS} have run: the
     * weak outcomes here are three departures away, too many runs for a search of each of these ways.
     */
    private static Set<String> sampled(Scenario s, String wanted) {
        return sampled(s, wanted, SEEDS);
    }

    private static Set<String> sampled(Scenario s, String wanted, int seeds) {
        Set<String> seen = new java.util.TreeSet<>();
        for (int seed = 0; seed < seeds && !seen.contains(wanted); seed++) {
            seen.add(s.run(nz.rd.determino.run.Oracle.random(seed, 0.3)).label());
        }
        return seen;
    }

    private static final int SEEDS = 600;

    /**
     * Store buffering's {@code 0 0}, guided: t.0 stores x and loads y, and is stopped where it would drain its buffer
     * at its end, its store still buffered (held there); t.1 then stores y and loads x from memory. The outcome, and
     * the script's log if it isn't 0 0.
     */
    private static String bothBuffered(Scenario s) {
        Script script = new Script()
                .holdStores("t.0")
                .runUntil("t.0", Script.about("store reaches memory"))
                .runToEnd("t.1")
                .runToEnd("t.0");
        String label = s.run(script).label();
        script.assertFinished();
        return label.equals("0 0") ? label : label + " " + script.log();
    }

    /**
     * The outcomes within two departures: all of them, or at smoke depth ({@link TestDepth}) those of the first runs.
     * A search the run limit stops is a failure at full depth: what it didn't try, it can't say is absent.
     */
    private static Set<String> searched2(Scenario s) {
        SearchResult r = s.explore(2, Reduction.NEEDED_DEPARTURES, TestDepth.maxRuns(10_000));
        assertTrue(r.complete() || TestDepth.smoke(), s.describe() + ": " + r.summary());
        return r.outcomes().keySet();
    }

    private static Scenario sb(String how, MemoryModel model) {
        return Scenario.of(ReleaseStores.class, "sb", how).memoryModel(model);
    }

    private static Scenario sb(String how, ModelSetup model) {
        return model.apply(Scenario.of(ReleaseStores.class, "sb", how));
    }

    /** x86_64, and HotSpot on x86 (x86_64 with the compiler layer and load buffering, what was HOTSPOT_X86). */
    private static final ModelSetup X86_64 = ModelSetup.of(MemoryModel.X86_64);
    private static final ModelSetup HOTSPOT_X86 = ModelSetup.typical(MemoryModel.X86_64);

    /** The weak ones: each may fail spuriously when asked. */
    static final String[] WEAK = {"vh:weakCompareAndSet", "vh:weakCompareAndSetPlain", "vh:weakCompareAndSetAcquire", "vh:weakCompareAndSetRelease",
        "vhArray:weakCompareAndSetPlain", "internal:weakCompareAndSetInt", "internal:weakCompareAndSetIntPlain", "internal:weakCompareAndSetIntAcquire",
        "internal:weakCompareAndSetIntRelease", "internalStatic:weakCompareAndSetInt", "internalArray:weakCompareAndSetInt",
        "internalArray:weakCompareAndSetIntRelease", "internalWide:weakCompareAndSetLong", "internalPart:weakCompareAndSetByte",
        "atomic:weakCompareAndSet", "atomic:weakCompareAndSetPlain", "atomic:weakCompareAndSetVolatile", "atomic:weakCompareAndSetAcquire",
        "atomic:weakCompareAndSetRelease", "atomicLong:weakCompareAndSetVolatile", "atomicRef:weakCompareAndSetVolatile",
        "atomicArray:weakCompareAndSetVolatile", "atomicArray:weakCompareAndSetPlain", "updater:weakCompareAndSet"};
    /** The strong ones: never a spurious failure. */
    static final String[] STRONG = {"vh:compareAndSet", "vh:compareAndExchangeRelease", "internal:compareAndSetInt",
        "internal:compareAndExchangeIntAcquire", "internalArray:compareAndSetInt", "internalPart:compareAndSetByte", "atomic:compareAndSet",
        "atomic:compareAndExchangeRelease", "atomicArray:compareAndSet", "updater:compareAndSet"};

    /** Under HotSpot on x86 (TSO with the compiler layer): one way of each kind. */
    private static final Set<String> HOTSPOT_WAYS = Set.of("vhField", "vhArray", "sunField", "internalStatic", "sunArray", "wideRelease", "lazySet",
            "atomicArray", "updater", "vhVolatile", "sunArrayVolatile", "atomicSet");

    private static boolean skipped(ModelSetup model, String how) {
        return model == HOTSPOT_X86 && !HOTSPOT_WAYS.contains(how);
    }

    private static final List<String> ATOMIC_WAYS = List.of("lazySet", "atomicRelease", "atomicOpaque", "atomicPlain", "atomicRef", "atomicArray",
            "atomicArrayRelease", "updater", "atomicSet", "atomicArraySet", "updaterSet");

    /**
     * Store buffering with release, ordered or opaque stores and acquire (or weaker) loads: {@code 0 0} under TSO and
     * HotSpot on x86, and a thread reads its own buffered store back. Before, all but the field VarHandles' drained
     * the buffer as a locked instruction would.
     */
    @Test
    void releaseStoresWaitInTheStoreBufferUnderTso() {
        List<String> wrong = new ArrayList<>();
        for (ModelSetup model : List.of(X86_64, HOTSPOT_X86)) {
            for (String how : ReleaseStores.BUFFERED) {
                if (skipped(model, how)) {
                    continue;
                }
                String seen = bothBuffered(sb(how, model));
                if (!seen.equals("0 0")) {
                    wrong.add(model + " " + how + " " + seen);
                }
                if (ATOMIC_WAYS.contains(how) && model == X86_64) {
                    seen = bothBuffered(sb(how, model).treat(Treatment.UNDER_TEST, "java.util.concurrent.atomic.*"));
                    if (!seen.equals("0 0")) {
                        wrong.add(model + " " + how + " inside " + seen);
                    }
                }
                Set<String> forwarded = sampled(model.apply(Scenario.of(ReleaseStores.class, "forward", how)), "0 0", 100);
                if (forwarded.stream().anyMatch(o -> o.startsWith("0"))) {
                    wrong.add(model + " " + how + " forwarding " + forwarded);
                }
            }
        }
        assertEquals(List.of(), wrong);
    }

    /** With volatile stores, store buffering never ends {@code 0 0} under TSO, nor with anything under SC. */
    @Test
    @Tag("slow") // Up to 600 random runs for each way: left out of -Pquick.
    void volatileStoresDrainTheBuffer() {
        List<String> wrong = new ArrayList<>();
        for (ModelSetup model : List.of(X86_64, HOTSPOT_X86)) {
            for (String how : ReleaseStores.DRAINED) {
                if (skipped(model, how)) {
                    continue;
                }
                Set<String> seen = sampled(sb(how, model), "0 0");
                if (seen.contains("0 0") || !seen.contains("1 1")) {
                    wrong.add(model + " " + how + " " + seen);
                }
                if (ATOMIC_WAYS.contains(how) && model == X86_64) {
                    seen = sampled(sb(how, model).treat(Treatment.UNDER_TEST, "java.util.concurrent.atomic.*"), "0 0");
                    if (seen.contains("0 0")) {
                        wrong.add(model + " " + how + " inside " + seen);
                    }
                }
            }
        }
        for (String how : ReleaseStores.BUFFERED) {
            Set<String> seen = sampled(sb(how, MemoryModel.SEQUENTIAL), "0 0", 150);
            if (seen.contains("0 0")) {
                wrong.add("SC " + how + " " + seen);
            }
        }
        assertEquals(List.of(), wrong);
    }

    private static final Set<String> NOT_ORDERED_BY_THE_COMPILER = Set.of("vhFieldOpaque", "vhArrayOpaque", "internalFieldOpaque",
            "internalArrayOpaque", "atomicOpaque", "atomicPlain");

    /** Message passing: TSO keeps stores in order, buffered or not, so the flag is never seen without the data. */
    @Test
    @Tag("exhaustive") // A minute at full depth; -Pquick runs it at smoke depth.
    void bufferedStoresStayInOrder() {
        List<String> wrong = new ArrayList<>();
        for (ModelSetup model : List.of(X86_64, HOTSPOT_X86)) {
            for (String how : ReleaseStores.BUFFERED) {
                if (skipped(model, how) || model == HOTSPOT_X86 && NOT_ORDERED_BY_THE_COMPILER.contains(how)) {
                    continue;
                }
                // TSO's claim is the hardware's: under 2026-12-typical its compiler layer may reorder opaque and plain stores too.
                Scenario mp = model.apply(Scenario.of(ReleaseStores.class, "mp", how));
                Set<String> seen = searched2(model == X86_64 ? mp.edition(Edition.E2026_12_MINIMAL) : mp);
                if (seen.contains("1 0") || !seen.contains("1 1")) {
                    wrong.add(model + " " + how + " " + seen);
                }
            }
        }
        assertEquals(List.of(), wrong);
    }

    /**
     * {@code spuriousCasFailures}: every weak compare-and-set may fail though the value allows it, whichever way it
     * is made (VarHandles, either Unsafe on fields, statics, elements and bytes, the atomics, their arrays and
     * updaters); a strong one never does; and without the option none does.
     */
    @Test
    void onlyWeakCompareAndSetsFailSpuriously() {
        List<String> wrong = new ArrayList<>();
        for (MemoryModel model : List.of(MemoryModel.X86_64, MemoryModel.ARM64)) {
            for (String how : WEAK) {
                Scenario s = Scenario.of(WeakCas.class, "cas", how).memoryModel(model);
                Set<String> seen = searched2(s.spuriousCasFailures());
                if (!seen.equals(Set.of("true 1", "false 0"))) {
                    wrong.add(model + " " + how + " " + seen);
                }
                seen = searched2(s.spuriousCasFailures(false)); // 2026-12-typical, the default, turns it on under ARM
                if (!seen.equals(Set.of("true 1"))) {
                    wrong.add(model + " " + how + " without the option " + seen);
                }
            }
            for (String how : STRONG) {
                Set<String> seen = searched2(Scenario.of(WeakCas.class, "cas", how).memoryModel(model).spuriousCasFailures());
                if (!seen.equals(Set.of("true 1"))) {
                    wrong.add(model + " " + how + " " + seen);
                }
            }
        }
        assertEquals(List.of(), wrong);
    }
}
