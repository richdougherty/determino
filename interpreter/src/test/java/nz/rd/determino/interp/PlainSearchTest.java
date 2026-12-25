package nz.rd.determino.interp;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.function.Consumer;
import nz.rd.determino.interp.Platform.Arch;
import nz.rd.determino.interp.Platform.Tier;
import nz.rd.determino.interp.Referee.LeavesOut;
import nz.rd.determino.interp.classes.ClassSource;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Each way a search has of leaving runs out, alone and together, against the plain search, which leaves nothing out
 * ({@link Referee#plain}): the same outcomes, on small programs made from seeds ({@link SmallProgram}). Where the
 * plain search doesn't end, those of the others that do are held against all that any search found; these are counted apart. A difference is reduced to a smaller program that still shows one.
 *
 * <p>{@code -Dplain.seeds=N} for more programs, from {@code -Dplain.from=SEED}; {@code -Dplain.bound} the plain search's
 * bound on runs, {@code -Dplain.others} the others'; {@code -Dplain.most} how many accesses a program may have (more than
 * the plain search ends with: then the ways are held against each other); {@code -Dplain.seconds} stops after that time; {@code -Dplain.on=X86_64} one platform;
 * {@code -Dplain.pinned} the bound for the tests of what was lost once.
 * Nothing found is only that: nothing found in these programs.
 *
 * <p>What it has found is mended, and pinned below by a test each.
 */
class PlainSearchTest {
    private static final long FROM = Long.getLong("plain.from", 1);
    private static final int SEEDS = Integer.getInteger("plain.seeds", 60);
    private static final int BOUND = Integer.getInteger("plain.bound", 5_000);
    private static final int OTHERS_BOUND = Integer.getInteger("plain.others", BOUND);
    private static final int MOST = Integer.getInteger("plain.most", 0);
    private static final int SECONDS = Integer.getInteger("plain.seconds", 120);
    private static final String ON = System.getProperty("plain.on", "");
    /**
     * The bound on runs of the searches for one outcome that was lost once. A search that reaches it says nothing, and
     * with every access of the JDK's a step most of the ways alone do; here every run starts from the beginning.
     */
    private static final int PINNED = Integer.getInteger("plain.pinned", 1_000);

    private static final Platform SEQ = Platform.sequential();
    private static final Platform X86 = Platform.hotspot(Arch.X86_64, Tier.C2);
    private static final Platform ARM = Platform.hotspot(Arch.AARCH64, Tier.C2);

    /** The plain search with one way switched on, and the ones in use: with sleep sets (the default), and by states. */
    private static final Map<String, Consumer<Referee>> WAYS = new LinkedHashMap<>();

    static {
        WAYS.put("sleep sets", r -> r.sleepSets = true);
        WAYS.put("raced places only", r -> r.racedPlacesOnly = true);
        WAYS.put("states seen", r -> r.states = true);
        WAYS.put("together, sleep sets", r -> r.sleepSets = r.racedPlacesOnly = r.jdkEarly = true);
        WAYS.put("together, states", r -> r.states = r.racedPlacesOnly = r.jdkEarly = true);
    }

    @TempDir
    Path dir;

    private int names;

    private Referee referee(Platform p) {
        return new Referee(p, new ClassSource(dir)).plain();
    }

    private Referee.Search search(Referee r, String name, Consumer<Referee> way, int bound) {
        r.plain();
        way.accept(r);
        return r.search(name, bound);
    }

    private String write(SmallProgram p) {
        String name = "P" + names++;
        try {
            p.write(dir, name);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        return name;
    }

    /** What the way loses or adds, or null; also null if the plain search doesn't end. */
    private String difference(Platform on, SmallProgram p, String way) {
        String name = write(p);
        Referee r = referee(on);
        Referee.Search plain = search(r, name, x -> {}, BOUND);
        return plain.exhaustive() ? difference(plain, search(r, name, WAYS.get(way), OTHERS_BOUND)) : null;
    }

    private static String lost(Set<String> all, Referee.Search by) {
        Set<String> lost = new TreeSet<>(all);
        lost.removeAll(by.outcomes().keySet());
        return lost.isEmpty() ? null : "loses " + lost + " of " + all;
    }

    private static String difference(Referee.Search plain, Referee.Search other) {
        Set<String> lost = new TreeSet<>(plain.outcomes().keySet());
        lost.removeAll(other.outcomes().keySet());
        Set<String> added = new TreeSet<>(other.outcomes().keySet());
        added.removeAll(plain.outcomes().keySet());
        if (lost.isEmpty() && added.isEmpty() && other.exhaustive()) {
            return null;
        }
        return (lost.isEmpty() ? "" : "loses " + lost) + (added.isEmpty() ? "" : " adds " + added) + (other.exhaustive() ? "" : " did not end") + " of " + plain.outcomes().keySet();
    }

    private String reduced(Platform on, SmallProgram p, String way) {
        String shows = null;
        for (boolean smaller = true; smaller; ) {
            smaller = false;
            for (SmallProgram q : p.smaller()) {
                String d = difference(on, q, way);
                if (d != null) {
                    p = q;
                    shows = d;
                    smaller = true;
                    break;
                }
            }
        }
        return p + (shows == null ? "" : " " + shows);
    }

    @Tag("slow")
    @Test
    void nothingIsLostOnSmallPrograms() {
        long until = System.nanoTime() + SECONDS * 1_000_000_000L;
        List<Platform> platforms = List.of(SEQ, X86, ARM).stream().filter(p -> ON.isEmpty() || p.arch().name().equals(ON)).toList();
        Map<Arch, Tally> tallies = new EnumMap<>(Arch.class);
        Map<Arch, Referee> referees = new EnumMap<>(Arch.class);
        for (Platform p : platforms) {
            tallies.put(p.arch(), new Tally());
            referees.put(p.arch(), referee(p));
        }
        List<String> different = new ArrayList<>();
        long seed = FROM;
        for (; seed < FROM + SEEDS && System.nanoTime() < until; seed++) {
            long at = seed;
            for (Platform on : platforms) {
                // How many accesses a plain search ends with: fewer where each is several steps. (Fewer here than on
                // the speed branch, 6, 5 and 3: every run starts from the beginning. 3 is the least a program has, and
                // on AArch64 a plain search of 3 did not end within 5,000 runs: there the ways are held against each other.)
                SmallProgram program = SmallProgram.of(seed, MOST > 0 ? MOST : on == SEQ ? 4 : 3);
                String name = write(program);
                Tally tally = tallies.get(on.arch());
                Referee r = referees.get(on.arch());
                Referee.Search plain = search(r, name, x -> {}, BOUND);
                assertEquals(Set.of(), plain.leftOut());
                tally.programs++;
                if (plain.exhaustive()) {
                    tally.ended++;
                    tally.outcomes += plain.outcomes().size();
                    tally.runs.merge("plain", (long) r.allRuns, Long::sum);
                }
                // Every outcome was a run's, whichever search made it: one that a search which ended lacks was lost by it.
                Set<String> all = new TreeSet<>(plain.outcomes().keySet());
                Map<String, Referee.Search> searches = new LinkedHashMap<>();
                for (String way : WAYS.keySet()) {
                    Referee.Search s = search(r, name, WAYS.get(way), OTHERS_BOUND);
                    searches.put(way, s);
                    all.addAll(s.outcomes().keySet());
                    if (plain.exhaustive()) {
                        tally.runs.merge(way, (long) r.allRuns, Long::sum);
                    }
                }
                tally.among += plain.exhaustive() || searches.values().stream().filter(Referee.Search::exhaustive).count() < 2 ? 0 : 1;
                searches.forEach((way, s) -> {
                    String d = plain.exhaustive() ? difference(plain, s) : s.exhaustive() ? lost(all, s) : null;
                    if (d != null) {
                        tally.different.merge(way, 1, Integer::sum);
                        String line = "seed " + at + " on " + on.arch() + ", " + way + ": " + d + "\n    " + program
                                + (plain.exhaustive() ? "\n    reduced: " + reduced(on, program, way) : ", held against the other ways only: the plain search did not end");
                        System.out.println(line);
                        different.add(line);
                    }
                });
            }
        }
        System.out.println("seeds " + FROM + " to " + (seed - 1) + ", bound " + BOUND);
        tallies.forEach((arch, t) -> System.out.println(arch + ": " + t));
        tallies.forEach((arch, t) -> {
            if (arch != Arch.AARCH64) {
                assertTrue(t.ended * 5 >= t.programs, "too few plain searches ended to say anything: " + tallies);
            }
        });
        assertEquals(List.of(), different);
    }

    // ---- what searches lost once, each found by comparing: no way may lose it again ----

    private static final String NONE = "[]";

    /** The ways whose search ends without the outcome; the plain search finds it. */
    private static String losing(Platform on, String program, String outcome) {
        return losing(on, program, outcome, ALONE);
    }

    /**
     * Whether the tests of what was lost once also try each way alone, where the program marks its stretch:
     * {@code -Dplain.alone=true}. Off by default: with every access of the JDK's a step, a run before the stretch is
     * thousands of scheduled steps, and here every run starts from the beginning (a test took over ten minutes).
     */
    private static final boolean ALONE = Boolean.getBoolean("plain.alone");

    /**
     * {@code alone}: also each way alone. For a program that marks its stretch (guest.Search); in one that doesn't,
     * every access of the JDK's is a step then, no such search ends, and by states each run takes seconds.
     */
    private static String losing(Platform on, String program, String outcome, boolean alone) {
        ClassSource source = new ClassSource(Path.of("target/test-classes"));
        List<String> losing = new ArrayList<>();
        WAYS.forEach((name, way) -> {
            if (!(alone && ALONE) && !name.startsWith("together")) {
                return;
            }
            Referee r = new Referee(on, source).plain();
            way.accept(r);
            Referee.Search s = r.search(program, PINNED);
            if (!s.outcomes().containsKey(outcome) && s.exhaustive()) {
                losing.add(name);
            }
        });
        return losing.toString();
    }

    private static Referee.Search plain(Platform on, String program) {
        return new Referee(on, new ClassSource(Path.of("target/test-classes"))).plain().search(program, 20_000);
    }

    /** Which thread initializes a class: a step at a place of the class ({@code Machine.mayTouchInit}). It once went with the step before, whose footprint said nothing of it, and sleep sets lost it. */
    @Test
    void whoInitializesAClass() {
        assertEquals(Set.of("1,1", "2,2"), plain(SEQ, "probe.left.InitBy").outcomes().keySet());
        for (Platform on : List.of(SEQ, X86, ARM)) {
            assertEquals(NONE, losing(on, "probe.left.InitBy", "1,1"), on.toString());
            assertEquals(NONE, losing(on, "probe.left.InitBy", "2,2"), on.toString());
        }
    }

    /** The same for what threads take from one counter of the machine's: its clock (each reading is later) and identity hashes. */
    @Tag("slow")
    @Test
    void theOrderOfClockReadingsAndHashes() {
        for (Platform on : List.of(SEQ, X86, ARM)) {
            assertEquals(Set.of("a first", "b first"), plain(on, "probe.left.ClockOrder").outcomes().keySet());
            assertEquals(NONE, losing(on, "probe.left.ClockOrder", "b first"), on.toString());
            assertEquals(Set.of("a's is less", "b's is less"), plain(on, "probe.left.HashOrder").outcomes().keySet());
            assertEquals(NONE, losing(on, "probe.left.HashOrder", "b's is less"), on.toString());
        }
    }

    /**
     * A thread that finds an object's hash given by another: that reads a place of the object's, or the race with
     * the giving is never seen, the counter stays quiet, and the order in which the second thread comes first is lost.
     */
    @Test
    void anIdentityHashFoundGiven() {
        for (Platform on : List.of(SEQ, X86, ARM)) {
            for (String outcome : List.of("its own is less", "the shared one's is less")) {
                assertEquals(NONE, losing(on, "probe.left.HashGiven", outcome), outcome + " on " + on);
            }
        }
    }

    /** Whose string object {@code intern} gives everybody: it was in no footprint either. */
    @Test
    void whoInternsAString() {
        for (Platform on : List.of(SEQ, X86, ARM)) {
            assertEquals(NONE, losing(on, "probe.left.OutOrder#intern", "a's", false), on.toString());
            assertEquals(NONE, losing(on, "probe.left.OutOrder#intern", "b's", false), on.toString());
        }
    }

    /**
     * Two threads that use files for the first time: eight classes of the JDK's that either may initialize. With each a
     * step the search took more than 60,000 runs; initialized before the threads start (Referee.jdkEarly) it takes 137.
     */
    @Test
    void theJdksClassesAreInitializedEarly() {
        for (boolean states : new boolean[] {false, true}) {
            Referee r = new Referee(SEQ, new ClassSource(Path.of("target/test-classes")));
            r.states = states;
            Referee.Search s = r.search("probe.left.OutOrder#file", 2_000);
            assertTrue(s.exhaustive(), s.toString());
            assertEquals(Set.of("ab", "ba"), s.outcomes().keySet());
        }
    }

    /**
     * Waits that end at the same moment. The clock ended only one of them, and that thread ran as far as it could before
     * the other woke, in the plain search too: two threads that sleep equally long and then race were never found to.
     */
    @Test
    void waitsThatEndTogether() {
        for (String program : List.of("probe.left.Wake#sleeps", "probe.left.Wake#parks")) {
            for (Platform on : List.of(SEQ, X86, ARM)) {
                assertEquals(NONE, losing(on, program, "1", false), program);
            }
        }
    }

    /**
     * What a thread does first after a wait. A wait that was over left its grant behind, and the thread's next access went
     * through on that, in a step whose footprint said only the monitor: sleep sets then lost the write that comes before it.
     */
    @Test
    void whatAWokenThreadDoesFirst() {
        for (Platform on : List.of(SEQ, X86, ARM)) {
            for (String outcome : List.of("0", "1", "2")) {
                assertEquals(NONE, losing(on, "probe.left.AfterWait#waits", outcome, false), outcome + " on " + on);
            }
        }
        for (String outcome : List.of("0", "1")) {
            assertEquals(NONE, losing(SEQ, "probe.left.AfterWait#parks", outcome, false), outcome);
        }
    }

    /** A real wait may end late, so that a slightly longer one ends with it: that is left out, but with {@code Referee.wakeSlack}. */
    @Test
    void waitsThatEndNearlyTogetherOnlyWithSlack() {
        Referee r = new Referee(SEQ, new ClassSource(Path.of("target/test-classes")));
        assertEquals(Set.of("2"), r.search("probe.left.Wake#almost", 20_000).outcomes().keySet());
        r.wakeSlack = 1_000_000;
        assertEquals(Set.of("1", "2"), r.search("probe.left.Wake#almost", 20_000).outcomes().keySet());
    }

    /** A race that only one order of initializing a class shows. With that order lost, the place raced on stayed quiet (seed 477). */
    @Tag("slow")
    @Test
    void aRaceThatOnlyOneInitializerShows() {
        SmallProgram p = new SmallProgram(false, 2, 0, new int[] {0, 0}, List.of(List.of(SmallProgram.write(0, 3), SmallProgram.lazy(0)), List.of(SmallProgram.lazy(0))));
        assertEquals(List.of(), WAYS.keySet().stream().filter(way -> difference(SEQ, p, way) != null).toList());
        String name = write(p);
        Referee r = referee(ARM);
        for (String way : ALONE ? List.of("states seen", "sleep sets", "together, sleep sets", "together, states") : List.of("together, sleep sets", "together, states")) {
            assertEquals(Set.of("5,5/30", "8,8/30"), search(r, name, WAYS.get(way), 20_000).outcomes().keySet(), way);
        }
    }

    /** Two initializers that wait for each other, also where they touch nothing before they use each other: the plain search missed that one too. */
    @Tag("slow")
    @Test
    void initializersThatWaitForEachOther() {
        for (String program : List.of("probe.left.InitDeadlock", "probe.left.InitDeadlockAtOnce")) {
            String stuck = plain(SEQ, program).outcomes().keySet().stream().filter(o -> o.startsWith("stuck: ")).findFirst().orElseThrow();
            for (Platform on : List.of(SEQ, X86, ARM)) {
                assertEquals(NONE, losing(on, program, stuck), program + " on " + on);
            }
        }
    }

    /**
     * What a compiler knows of a quiet place is not always what memory holds: the place may have been handed to another
     * thread and back by plain fields, which a compiler does not see ({@code jit.Knows.use}; KnownValueTest).
     */
    @Test
    void aKnownValueAcrossAHandOver() {
        assertEquals(NONE, losing(X86, "probe.left.KnownValue", "0,1,0", false));
    }

    /**
     * A thread's end waits for its stores, in program order. A quiet end was part of the step that reaches the last store,
     * so nobody saw that store before an earlier one (seed 2000081 on AArch64).
     */
    @Tag("slow")
    @Test
    void theReorderingOfAThreadsLastStores() {
        SmallProgram p = new SmallProgram(true, 2, 0, new int[] {0, 0}, List.of(List.of(SmallProgram.get(1, "Acquire"), SmallProgram.read(0)), List.of(SmallProgram.write(0, 3), SmallProgram.write(1, 3))));
        String name = write(p);
        Referee r = referee(ARM);
        WAYS.forEach((way, on) -> {
            Referee.Search s = search(r, name, on, 20_000);
            assertTrue(!s.exhaustive() || s.outcomes().keySet().equals(Set.of("00,/33", "03,/33", "30,/33", "33,/33")), way + ": " + s.outcomes().keySet());
        });
    }

    /** The end of a class's initializer waits for the thread's stores like the end of a thread, and is a step where they go to loud places. */
    @Test
    void theReorderingOfAnInitializersLastStores() {
        for (boolean states : new boolean[] {false, true}) {
            Referee r = new Referee(ARM, new ClassSource(Path.of("target/test-classes")));
            r.states = states;
            assertTrue(r.search("probe.left.InitEnd", 20_000).outcomes().containsKey("1,0"), "by states: " + states);
        }
    }

    /** A class without an initializer is initialized where it is first used, and that waits for the thread's stores in the same way. */
    @Test
    void theReorderingOfStoresBeforeAClassWithoutAnInitializer() {
        for (boolean states : new boolean[] {false, true}) {
            Referee r = new Referee(ARM, new ClassSource(Path.of("target/test-classes")));
            r.states = states;
            assertTrue(r.search("probe.left.InitAtOnce", 20_000).outcomes().containsKey("1,0"), "by states: " + states);
        }
    }

    /** A search says which ways of leaving runs out were on. */
    @Test
    void aSearchSaysWhatItLeftOut() {
        Referee r = new Referee(X86, new ClassSource(Path.of("target/test-classes")));
        assertEquals(Set.of(LeavesOut.SLEEP_SETS, LeavesOut.RACED_PLACES_ONLY, LeavesOut.JDK_INITIALIZATION), r.search("probe.LostUpdate", 1).leftOut());
        r.states = true;
        assertEquals(Set.of(LeavesOut.STATES_SEEN, LeavesOut.RACED_PLACES_ONLY, LeavesOut.JDK_INITIALIZATION), r.search("probe.LostUpdate", 1).leftOut());
        assertEquals(Set.of(), r.plain().search("probe.LostUpdate", 1).leftOut());
    }

    private static final class Tally {
        int programs;
        int ended;
        int among;
        long outcomes;
        final Map<String, Long> runs = new LinkedHashMap<>();
        final Map<String, Integer> different = new TreeMap<>();

        @Override
        public String toString() {
            return programs + " programs, " + ended + " plain searches ended (of the others " + among + " were held against each other), " + outcomes + " outcomes, runs " + runs + ", differences " + different;
        }
    }
}
