package nz.rd.determino.litmus;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import java.util.Set;
import java.util.TreeSet;
import javax.tools.ToolProvider;
import nz.rd.determino.Edition;
import nz.rd.determino.MemoryModel;
import nz.rd.determino.Option;
import nz.rd.determino.Scenario;
import nz.rd.determino.internal.engine.SystemProperties;
import nz.rd.determino.litmus.LitmusProgram.Fence;
import nz.rd.determino.litmus.LitmusProgram.FenceOp;
import nz.rd.determino.litmus.LitmusProgram.Lock;
import nz.rd.determino.litmus.LitmusProgram.Mode;
import nz.rd.determino.litmus.LitmusProgram.Op;
import nz.rd.determino.litmus.LitmusProgram.Read;
import nz.rd.determino.litmus.LitmusProgram.Swap;
import nz.rd.determino.litmus.LitmusProgram.Write;
import nz.rd.determino.run.Oracle;
import nz.rd.determino.run.Outcome;
import nz.rd.determino.run.Reduction;
import nz.rd.determino.run.SearchResult;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Random small programs, each run by determino under every memory model and compared with what the model's axioms allow
 * ({@link Axioms}). An outcome a model reaches and its axioms forbid is a bug in one of them; one it misses is a gap, or
 * deeper than the search's bound.
 *
 * <p>A few programs from a fixed seed here. To search further: {@code -Dtest=GeneratedLitmusTest#everyOutcomeIsAllowed
 * -Dlitmus.count=500 -Dlitmus.seed=7 -Dlitmus.bound=4 -Dlitmus.models=JMM,ARM64}. A failure prints the program as Java. {@code -Dlitmus.missing=true} makes up to 100,000
 * random runs where the search didn't reach an allowed outcome, and prints what they don't reach either: a gap, if anything is.
 *
 * <p>It finds only what the axioms forbid and the programs can show. The axioms had a volatile write happen before the reads
 * that return it, and no others, which would have let pass a volatile read of a later write that brought nothing along
 * ({@code X V=1 | V=2 | V==2, X}): the JLS (17.4.4) has it before every later volatile read. And the programs drawn at random
 * hardly ever had such a shape, so one in four is drawn from shapes ({@code LitmusProgram.SHAPES}).
 */
class GeneratedLitmusTest {
    @TempDir
    Path dir;

    /** Whether the JMM lets a thread's plain read go back behind another read of its. */
    private boolean incoherent;

    /** The models alone. */
    @Test
    void everyOutcomeIsAllowed() throws Exception {
        check(false, 25, 3, "SEQUENTIAL,X86_64,ARM64,JMM,ARM32,POWER");
    }

    /**
     * One thread writes x, then swaps 0 into y, which holds 0; the other swaps y, then reads x: in every pair of modes. Too rare
     * a coincidence for the random programs, which didn't show that such a swap released nothing.
     */
    @Test
    void aSwapToTheSameValueIsAWrite() throws Exception {
        List<LitmusProgram> programs = new ArrayList<>();
        List<Mode> modes = List.of(Mode.ACQUIRE, Mode.RELEASE, Mode.VOLATILE);
        for (Mode first : modes) {
            for (Mode second : modes) {
                programs.add(new LitmusProgram(2, false, List.of(
                        List.of(new Write(0, Mode.PLAIN, 1, -1, -1, 0), new Swap(1, first, -1, 0)),
                        List.of(new Swap(1, second, 0, 1), new Read(0, Mode.PLAIN)))));
            }
        }
        check("same value", false, programs, 3, "SEQUENTIAL,X86_64,ARM64,JMM,ARM32,POWER");
    }

    /**
     * One thread writes y, then reads x in the lock; the other writes x, then writes, swaps or reads y after a barrier. On ARMv7
     * the lock's enter ends with a full barrier (HotSpot's {@code cas_for_lock_acquire}), which ARM32 left out.
     */
    @Test
    void enteringALockIsAsStrongABarrierAsTheCpusCode() throws Exception {
        List<LitmusProgram> programs = new ArrayList<>();
        for (List<LitmusProgram.Op> second : List.<List<LitmusProgram.Op>>of(
                List.of(new Write(0, Mode.PLAIN, 1, -1, -1, 0), new Swap(1, Mode.VOLATILE, 0, 2)),
                List.of(new Write(0, Mode.PLAIN, 1, -1, -1, 0), new Write(1, Mode.VOLATILE, 2, -1, -1, 0)),
                List.of(new Write(0, Mode.VOLATILE, 1, -1, -1, 0), new Read(1, Mode.PLAIN)))) {
            programs.add(new LitmusProgram(2, false, List.of(
                    List.of(new Write(1, Mode.PLAIN, 1, -1, -1, 0), new Lock(true), new Read(0, Mode.PLAIN), new Lock(false)), second)));
        }
        check("lock", false, programs, 3, "SEQUENTIAL,X86_64,ARM64,JMM,ARM32,POWER");
    }

    /**
     * A read takes a write before it is made (load buffering). In the first program its thread's barrier and store pass it on
     * to a third thread, whose write to the same place then can't go before it; in the second the write brings what is
     * before its own barrier, and the reader's next write can't go before that. ARM32 and POWER forgot both. The JMM forgot
     * that the reader's full fence has it that the write came before what other threads write after a fence of theirs.
     */
    @Test
    @Tag("reproducer")
    void whatAPromiseBringsReachesTheWritesAfterIt() throws Exception {
        List<LitmusProgram> programs = List.of(
                new LitmusProgram(2, false, List.of(
                        List.of(new Write(1, Mode.PLAIN, 1, -1, -1, 0)),
                        List.of(new Read(0, Mode.PLAIN), new FenceOp(Fence.FULL), new Write(1, Mode.PLAIN, 2, -1, 0, 1)),
                        List.of(new Read(1, Mode.PLAIN), new FenceOp(Fence.FULL), new Write(0, Mode.VOLATILE, 0, 0, -1, 0)))),
                new LitmusProgram(2, false, List.of(
                        List.of(new Read(0, Mode.PLAIN), new Read(1, Mode.OPAQUE), new Write(0, Mode.PLAIN, 0, 1, -1, 0)),
                        List.of(new Write(0, Mode.PLAIN, 2, -1, -1, 0), new FenceOp(Fence.RELEASE), new Write(1, Mode.PLAIN, 1, -1, -1, 0),
                                new Read(0, Mode.PLAIN)))));
        check("promises", false, programs, 3, "ARM64,JMM,ARM32,POWER");
    }

    /**
     * A thread's volatile store and two stores after it: another sees the last of them and not the volatile one, as an M4 does.
     * The read takes 2 before it is written, and the 1 the same thread writes first goes before it. The JMM put that after
     * the write still to come, which then couldn't be made.
     */
    @Test
    @Tag("reproducer")
    void aReadMayTakeAThreadsLastStoreBeforeItsEarlierOnesAreMade() throws Exception {
        LitmusProgram p = new LitmusProgram(2, false, List.of(
                List.of(new Read(1, Mode.PLAIN), new Read(0, Mode.VOLATILE)),
                List.of(new Write(0, Mode.VOLATILE, 1, -1, -1, 0), new Write(1, Mode.PLAIN, 1, -1, -1, 0), new Write(1, Mode.PLAIN, 2, -1, -1, 0))));
        String early = "2 0 1 2";
        try (URLClassLoader loader = compile("Generated", List.of(p))) {
            for (MemoryModel m : List.of(MemoryModel.JMM, MemoryModel.ARM64)) {
                assertTrue(search(loader, 0, m, false, 3).outcomes().containsKey(early), m + "\n" + p.java("p0"));
            }
        }
        check("two stores early", false, List.of(p), 3, "SEQUENTIAL,X86_64,ARM64,JMM,ARM32,POWER");
    }

    /**
     * A plain store that a machine makes late: its thread reads y before the other's swap, whose compare-and-set of x then
     * finds 0, and at the end x holds the store. An M4 does it. The JMM made the store where the program has it, and a
     * read-modify-write always read the latest store made.
     */
    @Test
    @Tag("reproducer")
    void aReadModifyWriteMayComeBeforeAPlainStoreItRacesWith() throws Exception {
        LitmusProgram p = new LitmusProgram(2, false, List.of(
                List.of(new Write(0, Mode.PLAIN, 1, -1, -1, 0), new Read(1, Mode.VOLATILE), new FenceOp(Fence.LOAD_LOAD),
                        new Write(1, Mode.VOLATILE, 1, -1, -1, 0)),
                List.of(new Swap(1, Mode.VOLATILE, -1, 2), new Swap(0, Mode.ACQUIRE, 0, 2))));
        String early = "0 0 0 1 1";
        try (URLClassLoader loader = compile("Generated", List.of(p))) {
            for (MemoryModel m : List.of(MemoryModel.JMM, MemoryModel.ARM64)) {
                assertTrue(search(loader, 0, m, false, 3).outcomes().containsKey(early), m + "\n" + p.java("p0"));
            }
        }
        check("late store", false, List.of(p), 3, "SEQUENTIAL,X86_64,ARM64,JMM,ARM32,POWER");
    }

    /**
     * What a swap that comes before a store already made must keep: the release it read and passes on, the lock its thread or
     * the store's holds, and the order of volatile accesses. In each, a store races with the swap.
     */
    @Test
    void aReadModifyWriteBeforeALaterStoreKeepsWhatOrdersIt() throws Exception {
        Write data = new Write(0, Mode.PLAIN, 1, -1, -1, 0), racing = new Write(1, Mode.PLAIN, 3, -1, -1, 0);
        Lock enter = new Lock(true), exit = new Lock(false);
        List<LitmusProgram> programs = new ArrayList<>();
        for (Mode swap : List.of(Mode.ACQUIRE, Mode.RELEASE, Mode.VOLATILE)) {
            Swap passed = new Swap(1, swap, 1, 2);
            // A release, passed on by the swap that read it, to who acquires the swap's.
            programs.add(new LitmusProgram(2, false, List.of(
                    List.of(data, new Write(1, Mode.RELEASE, 1, -1, -1, 0)), List.of(racing), List.of(passed),
                    List.of(new Read(1, Mode.ACQUIRE), new Read(0, Mode.PLAIN)))));
            // The store in the lock that the swap's thread takes after it, or before.
            programs.add(new LitmusProgram(2, false, List.of(
                    List.of(enter, data, racing, exit), List.of(enter, new Read(0, Mode.PLAIN), exit, new Swap(1, swap, -1, 2)))));
            // The store before a volatile one that the swap's thread has read, or a full fence.
            programs.add(new LitmusProgram(2, false, List.of(
                    List.of(racing, new Write(0, Mode.VOLATILE, 1, -1, -1, 0)),
                    List.of(new Read(0, Mode.VOLATILE), new Swap(1, swap, -1, 2), new Read(1, Mode.PLAIN)))));
            programs.add(new LitmusProgram(2, false, List.of(
                    List.of(racing, new FenceOp(Fence.FULL), new Read(0, Mode.PLAIN)),
                    List.of(data, new FenceOp(Fence.FULL), new Swap(1, swap, 0, 2)))));
            programs.add(new LitmusProgram(2, false, List.of(
                    List.of(new Write(1, Mode.VOLATILE, 3, -1, -1, 0), new Read(0, Mode.VOLATILE)),
                    List.of(new Write(0, Mode.VOLATILE, 1, -1, -1, 0), new Swap(1, swap, -1, 2)))));
        }
        check("swaps before later stores", false, programs, 3, "SEQUENTIAL,X86_64,ARM64,JMM,ARM32,POWER");
    }

    /**
     * A read takes 1 before it is written; the compareAndExchange that then writes it, having read 0, leaves no room between the
     * two for the third thread's write, which comes after. The JMM let that go in between, so that 1 was left at the end. (The
     * second program only stores the constant: a read is promised those that the class's plain stores have.)
     */
    @Test
    @Tag("reproducer")
    void nothingComesBetweenASwapsReadAndTheWriteAReadWasPromised() throws Exception {
        List<LitmusProgram> programs = List.of(
                new LitmusProgram(2, false, List.of(
                        List.of(new Read(0, Mode.PLAIN)),
                        List.of(new Swap(0, Mode.ACQUIRE, 0, 1)),
                        List.of(new Write(0, Mode.OPAQUE, 2, -1, -1, 0)))),
                new LitmusProgram(2, false, List.of(List.of(new Write(0, Mode.PLAIN, 1, -1, -1, 0)))));
        check("swap of a promise", false, programs, 3, "ARM64,JMM,ARM32,POWER");
    }

    /**
     * One thread writes x, then y, a light barrier between; y's last value is another's, whom a third thread has read, or
     * followed in a lock, before it writes x: that write can't go before the first's. POWER let it, as only the thread
     * whose write came later in coherence order was told what the earlier one had to follow.
     */
    @Test
    @Tag("reproducer")
    void whoSeesALaterWriteFollowsWhatTheEarlierHadTo() throws Exception {
        Write y1 = new Write(1, Mode.PLAIN, 1, -1, -1, 0), x1 = new Write(0, Mode.PLAIN, 1, -1, -1, 0);
        Lock enter = new Lock(true), exit = new Lock(false);
        List<LitmusProgram.Op> first = List.of(new Write(0, Mode.PLAIN, 2, -1, -1, 0), new Write(1, Mode.RELEASE, 2, -1, -1, 0));
        List<LitmusProgram> programs = List.of(
                new LitmusProgram(2, false, List.of(first, List.of(y1), List.of(new Read(1, Mode.PLAIN), new FenceOp(Fence.FULL), x1))),
                new LitmusProgram(2, false, List.of(first, List.of(y1), List.of(new Read(1, Mode.PLAIN), new FenceOp(Fence.RELEASE), x1))),
                new LitmusProgram(2, false, List.of(first, List.of(y1), List.of(new Read(1, Mode.ACQUIRE), x1))),
                new LitmusProgram(2, false, List.of(first, List.of(enter, y1, exit), List.of(enter, new Read(1, Mode.PLAIN), x1, exit))));
        check("coherence", false, programs, 2, "ARM32,POWER");
    }

    /**
     * In a lock, a thread reads the 2 that another is only going to write; the next thread in the lock swaps the variable. An
     * update reads what has been made, but this one comes after the read of the 2, so it can't find what was there before it:
     * ARM64 kept such a run (seed 440004, program 244). It asked what the updating thread had read itself, not what the lock
     * told it.
     */
    @Test
    @Tag("reproducer")
    void anUpdateAfterAPromiseWasReadInTheLockIsBehindIt() throws Exception {
        Lock enter = new Lock(true), exit = new Lock(false);
        LitmusProgram p = new LitmusProgram(1, false, List.of(
                List.of(enter, new Swap(0, Mode.VOLATILE, 1, 0), new Write(0, Mode.OPAQUE, 1, -1, -1, 0), exit),
                List.of(enter, new Read(0, Mode.OPAQUE), exit),
                List.of(new Write(0, Mode.PLAIN, 2, -1, -1, 0), new Read(0, Mode.OPAQUE))));
        check("update after a promise read in the lock", false, List.of(p), 3, "SEQUENTIAL,X86_64,ARM64,JMM,ARM32,POWER");
    }

    /**
     * A thread reads y, then writes x in a lock; another that read that x wrote the y. On POWER the isync after a lock is
     * taken waits for the lock's own load, not for a plain one before it, so the write may go first, as the model has it.
     * The axioms here had every load wait, and called the model wrong (seed 15013, program 148).
     */
    @Test
    @Tag("reproducer")
    void onPowerALockHoldsNoEarlierLoadBack() throws Exception {
        Lock enter = new Lock(true), exit = new Lock(false);
        LitmusProgram p = new LitmusProgram(2, false, List.of(
                List.of(new Read(1, Mode.PLAIN), enter, new Write(0, Mode.PLAIN, 1, -1, -1, 0), exit),
                List.of(new Read(0, Mode.PLAIN), new Write(1, Mode.VOLATILE, 1, -1, 0, 1), enter, new Write(0, Mode.PLAIN, 2, -1, 0, 1), exit)));
        String early = "1 1 2 1";
        assertTrue(Axioms.outcomes(p, MemoryModel.POWER).contains(early));
        assertTrue(!Axioms.outcomes(p, MemoryModel.ARM32).contains(early), "a DMB there, which holds all back");
        try (URLClassLoader loader = compile("Generated", List.of(p))) {
            assertTrue(search(loader, 0, MemoryModel.POWER, false, 3).outcomes().containsKey(early), p.java("p0"));
        }
        check("lock and an earlier load", false, List.of(p), 3, "SEQUENTIAL,X86_64,ARM64,JMM,ARM32,POWER");
    }

    /**
     * A gap, accepted for now: ARMv7 allows the second thread to see the first's swap and not its x, and ARM32 doesn't reach it,
     * however deep, though POWER does. The likely reason is that a swap's barrier is part of its step, so no other thread
     * comes between the two. It hides an outcome and invents none.
     */
    @Test
    void arm32NeverReadsStaleAfterAnAcquiringSwapSeesAnother() throws Exception {
        LitmusProgram p = new LitmusProgram(2, false, List.of(
                List.of(new Write(0, Mode.PLAIN, 1, -1, -1, 0), new Swap(1, Mode.ACQUIRE, -1, 2)),
                List.of(new Swap(1, Mode.ACQUIRE, 2, 3), new Read(0, Mode.PLAIN))));
        String stale = "0 2 0 1 3";
        assertTrue(Axioms.outcomes(p, MemoryModel.ARM32).contains(stale) && Axioms.outcomes(p, MemoryModel.POWER).contains(stale));
        try (URLClassLoader loader = compile("Generated", List.of(p))) {
            assertTrue(search(loader, 0, MemoryModel.POWER, false, 3).outcomes().containsKey(stale));
            SearchResult arm32 = search(loader, 0, MemoryModel.ARM32, false, 6);
            assertTrue(arm32.complete() && !arm32.outcomes().containsKey(stale), "Reached now: close the gap in the notes, and drop this test");
        }
    }

    /**
     * ARM64 with atomic instructions, a mapping of its own: a volatile swap's store comes before what follows it. Two random
     * programs in a thousand can tell it from the usual mapping, so these are made to: each thread swaps one variable, or
     * writes it before a full fence, then reads the other. Both reading 0 is what the exclusive pairs allow and these don't.
     */
    @Test
    void everyOutcomeWithAtomicInstructionsIsAllowed() throws Exception {
        List<LitmusProgram> programs = new ArrayList<>();
        for (Mode read : new Mode[] {Mode.PLAIN, Mode.OPAQUE}) {
            List<LitmusProgram.Op> swap = List.of(new Swap(1, Mode.VOLATILE, -1, 1), new Read(0, read));
            programs.add(new LitmusProgram(2, false, List.of(List.of(new Swap(0, Mode.VOLATILE, -1, 1), new Read(1, read)), swap)));
            programs.add(new LitmusProgram(2, false, List.of(List.of(new Swap(0, Mode.VOLATILE, 0, 1), new Read(1, read)), swap)));
            programs.add(new LitmusProgram(
                    2, false, List.of(List.of(new Write(0, Mode.PLAIN, 1, -1, -1, 0), new FenceOp(Fence.FULL), new Read(1, read)), swap)));
        }
        List<Set<String>> pairs = new ArrayList<>();
        try (URLClassLoader loader = compile("Generated", programs)) {
            for (int i = 0; i < programs.size(); i++) {
                pairs.add(search(loader, i, MemoryModel.ARM64, false, 3).outcomes().keySet());
            }
            String before = System.setProperty(SystemProperties.INTERNAL_ARM64_LSE, "true");
            try {
                for (int i = 0; i < programs.size(); i++) {
                    Set<String> atomic = search(loader, i, MemoryModel.ARM64, false, 3).outcomes().keySet();
                    assertTrue(pairs.get(i).containsAll(atomic) && pairs.get(i).size() > atomic.size(), atomic + " of " + pairs.get(i) + "\n" + programs.get(i).java("p" + i));
                }
                check("atomic instructions", false, programs, 3, "ARM64");
                check(false, 40, 3, "ARM64");
            } finally {
                if (before == null) {
                    System.clearProperty(SystemProperties.INTERNAL_ARM64_LSE);
                }
            }
        }
    }

    /** The JMM where a plain read may go back behind another: opaque and stronger ones still don't. */
    @Test
    void everyOutcomeWithIncoherentPlainReadsIsAllowed() throws Exception {
        incoherent = true;
        check(false, 40, 3, "JMM");
    }

    /** The typical edition: with the compiler's reorderings, whatever the CPU, the JMM allows every outcome. */
    @Test
    void everyOutcomeOfTheTypicalEditionIsAllowedByTheJmm() throws Exception {
        check(true, 40, 2, "X86_64,ARM64,JMM");
    }

    /**
     * The search's reduction (runs left out because another gives the same) loses no outcome and adds none, against a
     * search of every run within the bound.
     */
    @Test
    void theReducedSearchReachesTheSameOutcomes() throws Exception {
        long seed = Long.getLong("litmus.seed", 1);
        int count = Integer.getInteger("litmus.count", 12), bound = Integer.getInteger("litmus.bound", 2);
        List<LitmusProgram> programs = programs(seed, count);
        List<String> wrong = new ArrayList<>();
        long all = 0, reduced = 0;
        int incomplete = 0;
        try (URLClassLoader loader = compile("Generated", programs)) {
            for (int i = 0; i < count; i++) {
                for (MemoryModel m : models("SEQUENTIAL,X86_64,ARM64,JMM,ARM32,POWER")) {
                    for (boolean typical : new boolean[] {false, true}) {
                        if (typical && (m == MemoryModel.SEQUENTIAL || m == MemoryModel.POWER)) {
                            continue;
                        }
                        SearchResult some = search(loader, i, m, typical, bound, Reduction.NEEDED_DEPARTURES);
                        SearchResult every = search(loader, i, m, typical, bound, Reduction.NONE);
                        all += every.runs();
                        reduced += some.runs();
                        if (!some.complete() || !every.complete()) {
                            incomplete++;
                        } else if (!some.outcomes().keySet().equals(every.outcomes().keySet())) {
                            wrong.add("p" + i + " under " + m + (typical ? " (typical)" : "") + ": " + new TreeSet<>(some.outcomes().keySet())
                                    + " reduced, " + new TreeSet<>(every.outcomes().keySet()) + " in full\n" + programs.get(i).java("p" + i));
                        }
                    }
                }
            }
        }
        System.out.println("LITMUS reduction, seed " + seed + ": " + count + " programs, bound " + bound + ": " + reduced + " runs for " + all + ", " + wrong.size()
                + " cases wrong, " + incomplete + " incomplete");
        assertEquals(List.of(), wrong, String.join("\n", wrong));
    }

    /**
     * {@code y = 1; x = 1; releaseFence()} against {@code r0 = x (acquire); r1 = y}: on ARM32 the fence is a full DMB, after which
     * the other thread's DMB sees y too. So its reads have to be tried before the fence: 1 0. The reduced search took a release
     * fence for its own thread's affair, and never did.
     */
    @Test
    @Tag("reproducer")
    void aReleaseFenceThatIsAFullBarrierIsAPlaceToSwitch() throws Exception {
        List<LitmusProgram> all = new ArrayList<>();
        for (Fence fence : Fence.values()) {
            all.add(new LitmusProgram(2, false, List.of(
                    List.of(new Write(1, Mode.PLAIN, 1, -1, -1, 0), new Write(0, Mode.OPAQUE, 1, -1, -1, 0), new FenceOp(fence)),
                    List.of(new Read(0, Mode.ACQUIRE), new Read(1, Mode.PLAIN)))));
        }
        List<String> wrong = new ArrayList<>();
        try (URLClassLoader loader = compile("Generated", all)) {
            for (int i = 0; i < all.size(); i++) {
                for (MemoryModel m : models("X86_64,ARM64,JMM,ARM32,POWER")) {
                    Set<?> some = search(loader, i, m, false, 3, Reduction.NEEDED_DEPARTURES).outcomes().keySet();
                    Set<?> every = search(loader, i, m, false, 3, Reduction.NONE).outcomes().keySet();
                    if (!some.equals(every)) {
                        wrong.add(Fence.values()[i] + " under " + m + ": " + some + ", not " + every);
                    }
                }
            }
        }
        assertEquals(List.of(), wrong);
    }

    /**
     * A thread reads its own plain store back from the store buffer, by an acquiring load, and its next load then goes
     * before the store is seen by others: an M4 does it, on macOS, Windows and Linux. The ARM64 model had the first load
     * order the second after the store. With a swap in the store's place, or a release store, ARM64 doesn't.
     */
    @Test
    @Tag("reproducer")
    void aThreadThatReadsItsOwnStoreGoesOnBeforeOthersSeeIt() throws Exception {
        List<LitmusProgram.Op> stores = List.of(new Write(1, Mode.PLAIN, 2, -1, -1, 0), new Write(1, Mode.RELEASE, 2, -1, -1, 0), new Swap(1, Mode.PLAIN, -1, 2));
        List<LitmusProgram> all = new ArrayList<>();
        for (LitmusProgram.Op store : stores) {
            all.add(new LitmusProgram(2, false, List.of(
                    List.of(new Write(0, Mode.PLAIN, 1, -1, -1, 0), new FenceOp(Fence.FULL), new Write(1, Mode.PLAIN, 1, -1, -1, 0)),
                    List.of(store, new Read(1, Mode.ACQUIRE), new Read(0, Mode.VOLATILE)))));
        }
        try (URLClassLoader loader = compile("Generated", all)) {
            var outcomes = search(loader, 0, MemoryModel.ARM64, false, 3).outcomes();
            assertTrue(outcomes.containsKey("2 0 1 2"), outcomes.keySet() + "\n" + all.get(0).java("p0"));
        }
        check("own store read back", false, all, 3, "SEQUENTIAL,X86_64,ARM64,JMM,ARM32,POWER");
    }

    /**
     * An atomic operation reads behind another thread's plain store that is still in its core's buffer, though a store made
     * after that one is seen already: an M4 does it, in one run of 300. The ARM64 model had each read the latest store made.
     */
    @Test
    @Tag("reproducer")
    void anAtomicOperationGoesBeforeAPlainStoreItRacesWith() throws Exception {
        Write x = new Write(0, Mode.PLAIN, 1, -1, -1, 0), y = new Write(1, Mode.PLAIN, 1, -1, -1, 0);
        List<LitmusProgram> all = new ArrayList<>();
        for (Mode mode : new Mode[] {Mode.PLAIN, Mode.ACQUIRE, Mode.RELEASE, Mode.VOLATILE}) {
            all.add(new LitmusProgram(2, false, List.of(List.of(y, x), List.of(new Swap(0, mode, -1, 2), new Swap(1, mode, -1, 2)))));
            all.add(new LitmusProgram(
                    2, false, List.of(List.of(x, y), List.of(new Read(1, Mode.ACQUIRE), new Swap(0, mode, 0, 2), new Swap(0, mode, 0, 3)))));
        }
        try (URLClassLoader loader = compile("Generated", all)) {
            for (MemoryModel m : List.of(MemoryModel.ARM64, MemoryModel.JMM)) {
                assertTrue(search(loader, 2, m, false, 3).outcomes().containsKey("1 0 2 1"), m + "\n" + all.get(2).java("p2"));
                assertTrue(search(loader, 3, m, false, 3).outcomes().keySet().containsAll(List.of("1 0 2 1 1", "1 0 1 1 1")), m + "\n" + all.get(3).java("p3"));
            }
        }
        check("updates racing with a store", false, all, 3, "SEQUENTIAL,X86_64,ARM64,JMM,ARM32,POWER");
    }

    /**
     * HotSpot's C2 makes no {@code STLR} of a {@code setRelease}, nor an {@code LDAXR} of an acquiring compare-and-set: they are
     * plain, with a barrier before the one and after the other. So a later {@code LDAR} may pass the first, and the second an
     * earlier {@code STLR}. An M4 on JDK 25 gave the first. A volatile store and load keep their order, and so does a releasing swap.
     */
    @Test
    @Tag("reproducer")
    void onArmAReleaseStoreAndAnAcquiringCompareAndSetAreNoStlrAndLdar() throws Exception {
        Write x = new Write(0, Mode.VOLATILE, 1, -1, -1, 0), y = new Write(1, Mode.VOLATILE, 1, -1, -1, 0);
        List<LitmusProgram> all = List.of(
                new LitmusProgram(2, false, List.of(
                        List.of(new Write(1, Mode.RELEASE, 1, -1, -1, 0), new Read(0, Mode.VOLATILE)), List.of(x, new Read(1, Mode.ACQUIRE)))),
                new LitmusProgram(2, false, List.of(List.of(y, new Swap(0, Mode.ACQUIRE, 0, 2)), List.of(x, new Read(1, Mode.VOLATILE)))),
                new LitmusProgram(2, false, List.of(List.of(y, new Read(0, Mode.ACQUIRE)), List.of(x, new Read(1, Mode.VOLATILE)))),
                new LitmusProgram(2, false, List.of(
                        List.of(new Swap(1, Mode.RELEASE, -1, 1), new Read(0, Mode.VOLATILE)), List.of(x, new Read(1, Mode.VOLATILE)))),
                new LitmusProgram(2, false, List.of(List.of(y, new Swap(0, Mode.ACQUIRE, 5, 2)), List.of(x, new Read(1, Mode.VOLATILE)))));
        try (URLClassLoader loader = compile("Generated", all)) {
            assertTrue(search(loader, 0, MemoryModel.ARM64, false, 3).outcomes().containsKey("0 0 1 1"), all.get(0).java("p0"));
            assertTrue(search(loader, 1, MemoryModel.ARM64, false, 3).outcomes().containsKey("0 0 1 1"), all.get(1).java("p1"));
            assertTrue(search(loader, 4, MemoryModel.ARM64, false, 3).outcomes().containsKey("0 0 1 1"), "one that fails: " + all.get(4).java("p4"));
            assertFalse(search(loader, 2, MemoryModel.ARM64, false, 3).outcomes().containsKey("0 0 1 1"), all.get(2).java("p2"));
            assertFalse(search(loader, 3, MemoryModel.ARM64, false, 3).outcomes().containsKey("0 0 0 1 1"), all.get(3).java("p3"));
        }
        check("release stores", false, all, 3, "SEQUENTIAL,X86_64,ARM64,JMM,ARM32,POWER");
    }

    /**
     * An accepted excess: HotSpot makes of an acquiring get-and-set a loop that begins with an {@code LDAR}, so no JVM of its lets
     * this one's read come before the volatile store. {@code ARM64} has it as an acquiring compare-and-set, whose read may.
     */
    @Test
    void onArmAnAcquiringGetAndSetIsAsWeakAsACompareAndSet() throws Exception {
        Write x = new Write(0, Mode.VOLATILE, 1, -1, -1, 0), y = new Write(1, Mode.VOLATILE, 1, -1, -1, 0);
        List<LitmusProgram> all =
                List.of(new LitmusProgram(2, false, List.of(List.of(y, new Swap(0, Mode.ACQUIRE, -1, 2)), List.of(x, new Read(1, Mode.VOLATILE)))));
        try (URLClassLoader loader = compile("Generated", all)) {
            for (MemoryModel m : List.of(MemoryModel.ARM64, MemoryModel.JMM)) {
                assertTrue(search(loader, 0, m, false, 3).outcomes().containsKey("0 0 1 1"), m + "\n" + all.get(0).java("p0"));
            }
        }
    }

    /**
     * An accepted gap: C2 on x86 leaves out the locked instruction after a volatile store when a full fence or another volatile
     * store follows, with only plain and opaque loads between, so such a load may come before the store (seen on a Zen 2, and in
     * JDK 21's compiled code). {@code X86_64} drains its buffer at every volatile store. To show it, the store would have to
     * know what follows it in its method. The last program keeps its barrier: a volatile load must not pass.
     */
    @Test
    void onX86ALoadBetweenAVolatileStoreAndAFullBarrierIsNotShownEarly() throws Exception {
        Write x = new Write(0, Mode.VOLATILE, 1, -1, -1, 0), y = new Write(1, Mode.VOLATILE, 1, -1, -1, 0);
        List<Op> other = List.of(y, new Read(0, Mode.VOLATILE));
        List<LitmusProgram> all = List.of(
                new LitmusProgram(2, false, List.of(List.of(x, new Read(1, Mode.PLAIN), new FenceOp(Fence.FULL)), other)),
                new LitmusProgram(3, false, List.of(List.of(x, new Read(1, Mode.PLAIN), new Write(2, Mode.VOLATILE, 1, -1, -1, 0)), other)),
                new LitmusProgram(2, false, List.of(List.of(x, new Read(1, Mode.VOLATILE), new FenceOp(Fence.FULL)), other)));
        try (URLClassLoader loader = compile("Generated", all)) {
            // The first two: HotSpot gives them. Turn these round when the model does.
            assertFalse(search(loader, 0, MemoryModel.X86_64, false, 3).outcomes().containsKey("0 0 1 1"), all.get(0).java("p0"));
            assertFalse(search(loader, 1, MemoryModel.X86_64, false, 3).outcomes().containsKey("0 0 1 1 1"), all.get(1).java("p1"));
            assertFalse(search(loader, 2, MemoryModel.X86_64, false, 3).outcomes().containsKey("0 0 1 1"), all.get(2).java("p2"));
            assertTrue(search(loader, 0, MemoryModel.JMM, false, 3).outcomes().containsKey("0 0 1 1"), all.get(0).java("p0"));
            assertTrue(search(loader, 1, MemoryModel.JMM, false, 3).outcomes().containsKey("0 0 1 1 1"), all.get(1).java("p1"));
        }
    }

    private static List<LitmusProgram> programs(long seed, int count) {
        Random random = new Random(seed);
        List<LitmusProgram> programs = new ArrayList<>();
        for (int i = 0; i < count; i++) {
            programs.add(LitmusProgram.random(random));
        }
        return programs;
    }

    private static List<MemoryModel> models(String usual) {
        List<MemoryModel> models = new ArrayList<>();
        for (String m : System.getProperty("litmus.models", usual).split(",")) {
            models.add(MemoryModel.valueOf(m));
        }
        return models;
    }

    private void check(boolean typical, int programCount, int usualBound, String usualModels) throws Exception {
        long seed = Long.getLong("litmus.seed", 1);
        check("seed " + seed, typical, programs(seed, Integer.getInteger("litmus.count", programCount)), usualBound, usualModels);
    }

    private void check(String which, boolean typical, List<LitmusProgram> programs, int usualBound, String usualModels) throws Exception {
        int count = programs.size(), bound = Integer.getInteger("litmus.bound", usualBound);
        List<MemoryModel> models = models(usualModels);
        List<String> wrong = new ArrayList<>();
        int missed = 0, reached = 0, incomplete = 0;
        try (URLClassLoader loader = compile("Generated", programs)) {
            for (int i = 0; i < count; i++) {
                LitmusProgram p = programs.get(i);
                for (MemoryModel m : models) {
                    SearchResult r = search(loader, i, m, typical, bound);
                    Set<String> seen = new TreeSet<>(r.outcomes().keySet()), allowed = Axioms.outcomes(p, typical ? MemoryModel.JMM : m, SystemProperties.flag(SystemProperties.INTERNAL_ARM64_LSE, false), incoherent && m == MemoryModel.JMM);
                    Set<String> extra = new TreeSet<>(seen), missing = new TreeSet<>(typical ? Set.of() : must(p, m, allowed));
                    extra.removeAll(allowed);
                    missing.removeAll(seen);
                    reached += seen.size();
                    missed += missing.size();
                    incomplete += r.complete() ? 0 : 1;
                    if (!extra.isEmpty()) {
                        wrong.add("p" + i + " under " + m + " reached " + extra + ", not allowed\n" + p.java("p" + i));
                    }
                    if (!missing.isEmpty() && Boolean.getBoolean("litmus.missing")) {
                        // Deeper than the bound, or a gap? A second look by random runs, which aren't kept near the usual one.
                        Scenario scenario = scenario(loader, i, m, typical);
                        for (int run = 0; run < 100_000 && !missing.isEmpty(); run++) {
                            Outcome o = scenario.run(Oracle.random(run, 0.4));
                            if (o.kind() != Outcome.Kind.PRUNED) {
                                missing.remove(o.label());
                                extra.add(o.label());
                            }
                        }
                        extra.removeAll(allowed);
                        if (!extra.isEmpty()) {
                            wrong.add("p" + i + " under " + m + " reached " + extra + ", not allowed\n" + p.java("p" + i));
                        }
                    }
                    if (!missing.isEmpty() && Boolean.getBoolean("litmus.missing")) {
                        System.out.println("MISSING p" + i + " under " + m + (r.complete() ? "" : " (incomplete)") + (p.copies() ? " (copies)" : "") + ": " + missing + "\n" + p.java("p" + i));
                    }
                }
            }
        }
        System.out.println("LITMUS " + (typical ? "typical " : "") + which + ": " + count + " programs, bound " + bound + ": " + reached + " outcomes reached, "
                + wrong.size() + " cases wrong, " + missed + " outcomes missed, " + incomplete + " searches incomplete");
        assertEquals(List.of(), wrong, String.join("\n", wrong));
    }

    /** What a model should reach: all its axioms allow; for the JMM, an upper bound, what the hardware does. */
    private static Set<String> must(LitmusProgram p, MemoryModel m, Set<String> allowed) {
        return m == MemoryModel.JMM ? Axioms.outcomes(p, MemoryModel.ARM64) : allowed;
    }

    private SearchResult search(ClassLoader loader, int i, MemoryModel m, boolean typical, int bound) {
        return search(loader, i, m, typical, bound, Reduction.NEEDED_DEPARTURES);
    }

    private SearchResult search(
            ClassLoader loader, int i, MemoryModel m, boolean typical, int bound, Reduction reduction) {
        return scenario(loader, i, m, typical).search().bound(bound).reduction(reduction)
                .maxRuns(Integer.getInteger("litmus.maxRuns", 30_000)).threads(Runtime.getRuntime().availableProcessors()).run();
    }

    private Scenario scenario(ClassLoader loader, int i, MemoryModel m, boolean typical) {
        Scenario s = Scenario.of(loader, "Generated", "p" + i).edition(typical ? Edition.E2026_12_TYPICAL : Edition.E2026_12_MINIMAL).memoryModel(m);
        if (!typical && m != MemoryModel.SEQUENTIAL && m != MemoryModel.X86_64) {
            s = s.loadBuffering();
        }
        if (incoherent && m == MemoryModel.JMM) {
            s = s.with(Option.INCOHERENT_PLAIN_READS, true);
        }
        return s;
    }

    private URLClassLoader compile(String name, List<LitmusProgram> programs) throws Exception {
        Path source = dir.resolve(name + ".java");
        Files.writeString(source, LitmusProgram.source(name, programs));
        assertEquals(0, ToolProvider.getSystemJavaCompiler().run(null, null, null, "-d", dir.toString(), source.toString()), "compiles");
        return new URLClassLoader(new URL[] {dir.toUri().toURL()}, null);
    }
}
