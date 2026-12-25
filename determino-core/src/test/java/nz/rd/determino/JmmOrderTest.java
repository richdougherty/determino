package nz.rd.determino;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import examples.jmm.ReviewShapes;
import java.util.Set;
import nz.rd.determino.run.Choice;
import nz.rd.determino.run.Oracle;
import nz.rd.determino.run.Outcome;
import nz.rd.determino.run.SearchResult;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/** Orders of the Java memory model that take a third observation to see, which small litmus programs don't make. */
class JmmOrderTest {
    private static Set<String> outcomes(String method, boolean incoherentPlainReads) {
        SearchResult r = Scenario.of(ReviewShapes.class, method)
                .edition(Edition.E2026_12_MINIMAL)
                .memoryModel(MemoryModel.JMM)
                .with(Option.INCOHERENT_PLAIN_READS, incoherentPlainReads)
                .search()
                .bound(3)
                .run();
        assertTrue(r.complete(), r.toString());
        return r.outcomes().keySet();
    }

    /**
     * A volatile write synchronises with every volatile read after it (17.4.4), also one that returns a later write by
     * another thread. The last read of v shows which of the two came first. Before, the read joined only the write it returned.
     */
    @Test
    @Tag("reproducer")
    void aVolatileWriteOverwrittenByAnotherThreadStillPublishes() {
        Set<String> seen = outcomes("overwrittenVolatile", false);
        assertFalse(seen.contains("2 0 2"), seen.toString());
        assertTrue(seen.contains("2 0 1"), seen.toString()); // Allowed: v = 2 came first.
        assertTrue(seen.contains("0 0 2"), seen.toString());
    }

    /** A volatile write doesn't acquire, an atomic's no more than a field's: a write before the other thread's may stay unseen. */
    @Test
    void aBlindSetOfAnAtomicSeesNothingOfTheOneBefore() {
        Set<String> seen = Scenario.of(examples.jdk.HandedOver.class, "blindSets")
                .memoryModel(MemoryModel.JMM)
                .explore(2, nz.rd.determino.run.Reduction.NEEDED_DEPARTURES)
                .outcomes()
                .keySet();
        assertEquals(Set.of("0 1", "0 2", "1 1", "1 2"), seen);
    }

    /** A thread's opaque reads don't go backwards, whatever its plain reads between them returned. */
    @Test
    @Tag("reproducer")
    void opaqueReadsDontGoBackwardsAfterAStalePlainRead() {
        Set<String> seen = outcomes("opaqueAfterPlain", true);
        assertEquals(
                Set.of(),
                Set.copyOf(seen.stream()
                        .filter(o -> o.charAt(4) < Math.max(o.charAt(0), o.charAt(2)))
                        .toList()));
        assertTrue(seen.contains("3 1 3"), seen.toString()); // The plain read may.
    }

    /** With incoherent plain reads a later one may return an older write, but not past a fence that keeps reads in order. It did. */
    @Test
    void incoherentPlainReadsDontGoBackwardsPastAnAcquire() {
        assertTrue(outcomes("readTwice", true).contains("2 1"));
        for (String m : new String[] {"readTwiceWithAcquireFence", "readTwiceWithLoadLoadFence", "readTwiceWithFullFence", "readTwiceAcquiringFirst"}) {
            Set<String> seen = outcomes(m, true);
            assertEquals(Set.of("0 0", "0 1", "0 2", "1 1", "1 2", "2 2"), seen, m);
        }
    }

    /**
     * Today's behaviour, and no processor's: one thread read x = 2 and then published, another saw that and wrote x = 1, and
     * x = 2 is still the last. The model's letter allows it, as the two writes are unordered; ARM64 and X86_64 don't.
     */
    @Test
    void aWriteMayGoBeforeOneThatAThreadReadBeforeIt() {
        Set<String> seen = outcomes("readBeforeWriteCoherence", false);
        assertTrue(seen.contains("2 1 2"), seen.toString());
    }

    /**
     * A compare-and-set may come before a plain store it races with, though the store's place in the program is earlier; by
     * whatever class it is made. A bug: it read the latest store made, always. One of several bytes of an array still does,
     * accepted: it would need an older value of each of them.
     */
    @Test
    @Tag("reproducer")
    void aCompareAndSetMayComeBeforeAPlainStoreItRacesWith() {
        for (String kind : java.util.List.of("atomic", "reference", "atomic array", "updater", "array", "unsafe", "off heap", "bytes")) {
            SearchResult r = Scenario.of(examples.jmm.LateStore.class, "run", kind)
                    .edition(Edition.E2026_12_MINIMAL).memoryModel(MemoryModel.JMM).search().bound(2).run();
            assertTrue(r.complete(), kind + ": " + r);
            Set<String> seen = r.outcomes().keySet();
            assertEquals(!kind.equals("bytes"), seen.contains("0 0 true 1"), kind + ": " + seen);
            assertTrue(seen.contains("0 1 false 1"), kind + ": " + seen);
            // Nothing is torn from the two steps the operation takes: the end is one of the stores', the swap's if it was last.
            assertEquals(Set.of(), Set.copyOf(seen.stream().filter(o -> !o.matches("[02] [01] (true [12]|false 1)")).toList()), kind);
        }
    }

    /**
     * Stores and updates of one variable, in whatever mode, are in one order that every thread's own agrees with, and an
     * update reads what is right before it: so random programs of them end under the JMM as they do with nothing reordered, no
     * addition lost and no value swapped twice. More with {@code -Dupdates.count=300 -Dupdates.seed=7}.
     */
    @Test
    void updatesOfOneVariableAreAtomicWhateverTheyRaceWith() {
        long seed = Long.getLong("updates.seed", 1);
        int count = Integer.getInteger("updates.count", 8), bound = Integer.getInteger("updates.bound", 3), older = 0;
        java.util.Random random = new java.util.Random(seed);
        String[] ways = {"handle", "array", "atomic", "unsafe"};
        for (int i = 0; i < count; i++) {
            StringBuilder program = new StringBuilder();
            int threads = 2 + random.nextInt(2);
            for (int t = 0; t < threads; t++) {
                for (int n = 0; n < (threads == 2 ? 2 + random.nextInt(2) : 1 + random.nextInt(2)); n++) {
                    char op = "ppqrvaaefccwo".charAt(random.nextInt(13));
                    program.append(n > 0 ? " " : t > 0 ? "|" : "").append(op);
                    if (op != 'o') {
                        program.append(1 + random.nextInt(3));
                    }
                    if (op == 'c' || op == 'w') {
                        program.setCharAt(program.length() - 1, (char) ('0' + random.nextInt(3)));
                        program.append(1 + random.nextInt(3));
                    }
                }
            }
            String way = ways[i % ways.length];
            Scenario s = Scenario.of(examples.jmm.OneVariable.class, "run", way, program.toString()).edition(Edition.E2026_12_MINIMAL);
            SearchResult usual = s.memoryModel(MemoryModel.SEQUENTIAL).search().bound(9).maxRuns(200_000).run();
            SearchResult jmm = s.memoryModel(MemoryModel.JMM).loadBuffering().search().bound(bound).maxRuns(200_000).run();
            assertTrue(usual.complete() && jmm.complete(), way + " " + program + ": " + usual.runs() + " and " + jmm.runs() + " runs");
            Set<String> extra = new java.util.TreeSet<>(jmm.outcomes().keySet());
            extra.removeAll(usual.outcomes().keySet());
            assertEquals(Set.of(), extra, way + " " + program + " (seed " + seed + ", " + i + ")");
            older += jmm.outcomes().size();
        }
        System.out.println("UPDATES seed " + seed + ": " + count + " programs, " + older + " outcomes under the JMM");
    }

    /**
     * A compare-and-set that throws, having been given an older write to read, leaves memory as it was: the store that it
     * raced with is still there. A bug: memory kept the older one.
     */
    @Test
    @Tag("reproducer")
    void anUpdateThatThrowsLeavesTheLaterStoreThere() {
        for (String kind : java.util.List.of("field", "element", "updater")) {
            SearchResult r = Scenario.of(examples.jmm.UpdateEdges.class, "throwing", kind)
                    .edition(Edition.E2026_12_MINIMAL).memoryModel(MemoryModel.JMM).search().bound(3).run();
            assertTrue(r.complete(), kind + ": " + r);
            assertEquals(Set.of("threw new"), r.outcomes().keySet(), kind);
        }
    }

    /**
     * A thread that spins on a compare-and-set until a plain or ordered store frees the lock gets in: its updates may read
     * the write before the store, but not for ever (as with reads, 16 in a row), even if every choice there is goes that way.
     */
    @Test
    void aSpinLockFreedByAPlainStoreIsTaken() {
        for (int i = 0; i < 4; i++) {
            boolean ordered = i % 2 == 1;
            MemoryModel m = i < 2 ? MemoryModel.JMM : MemoryModel.ARM64;
            Scenario s = Scenario.of(examples.jmm.UpdateEdges.class, "spinning", ordered).memoryModel(m).stepLimit(5_000);
            String done = ordered ? "done 2" : "done";
            assertEquals(done, s.run(Oracle.usual()).label());
            for (int seed = 0; seed < 40; seed++) {
                Outcome o = s.run(Oracle.random(seed, seed < 20 ? 0.3 : 0.9));
                if (o.kind() != Outcome.Kind.PRUNED) {
                    assertEquals(done, o.label(), m + ", ordered " + ordered + ", seed " + seed);
                }
            }
            Oracle random = Oracle.random(1, 0.3);
            int[] older = new int[1];
            Outcome o = s.run(new Oracle() {
                @Override
                public int next(Choice.Next c) {
                    return random.next(c);
                }

                @Override
                public int resolve(Choice.Resolve c) {
                    if (!c.what().contains("coherence order of the update")) {
                        return 0;
                    }
                    older[0]++;
                    return 1;
                }
            });
            assertEquals(done, o.label(), m.toString());
            assertTrue(older[0] > 0, "no update had an older write to read");
        }
    }

    /**
     * Accepted: under the JMM a plain read is made in its place before a volatile one, and a plain write in its place after
     * one, though Java allows the other order. ARM64 processors have shown both, and the model of ARM64 has them. An
     * outcome missed under the JMM alone; should this fail because it is there, all the better.
     */
    @Test
    void aPlainAccessGoesPastAVolatileOneOnArm64ButNotYetUnderTheJmm() {
        for (String[] missed : new String[][] {{"readAfterAVolatileRead", "1 0"}, {"writeBeforeAVolatileWrite", "2 2 1"}}) {
            for (MemoryModel m : new MemoryModel[] {MemoryModel.ARM64, MemoryModel.JMM}) {
                SearchResult r = Scenario.of(examples.jmm.PastAVolatile.class, missed[0])
                        .memoryModel(m)
                        .explore(5, nz.rd.determino.run.Reduction.NEEDED_DEPARTURES);
                assertTrue(r.complete(), r.toString());
                assertEquals(m == MemoryModel.ARM64, r.outcomes().containsKey(missed[1]), missed[0] + " " + m + ": " + r.outcomes().keySet());
            }
        }
    }
}
