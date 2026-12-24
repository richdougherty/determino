package nz.rd.determino;

import static org.junit.jupiter.api.Assertions.assertEquals;

import examples.SmallProgram;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.SplittableRandom;
import java.util.StringJoiner;
import java.util.TreeMap;
import java.util.TreeSet;
import nz.rd.determino.internal.engine.SystemProperties;
import nz.rd.determino.run.Reduction;
import nz.rd.determino.run.SearchResult;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * Random small programs of what Java threads do to each other ({@link SmallProgram}): the usual search must find every
 * outcome that one leaving nothing out finds. What one step of the sandbox reads or changes without saying so shows here
 * as an outcome lost; the first long search found shutdown hooks and threads not yet started.
 *
 * <p>The suite runs a few of each group. To search further: {@code -Dprograms.seed=N -Dprograms.count=N} (of each group), and
 * {@code -Dprograms.bound}, {@code -Dprograms.threads}, {@code -Dprograms.length} (operations a thread, at most), {@code
 * -Dprograms.model}, {@code -Dprograms.group}. {@code -Dprograms.text="wx sl|!jn rx"} runs one (as one of that group). A program whose full search
 * takes more than {@code -Dprograms.runs} runs is passed over.
 */
class GeneratedProgramsTest {
    /** Calls into JDK classes left outside; the other groups' programs have java.util.concurrent inside. */
    private static final String CALLS = "calls";

    private static final Map<String, String> GROUPS = new TreeMap<>(Map.of(
            "monitors",
                    "wx wy rx ry wvx rvx sx srx nest wait waitT ntf ntfA int isI sl jn jnT al gs hc pr thr",
            "locks", "lk tlk tlkT cw cs sa sr st ld la lc qp qt qo qf rl wl so sw int pr inc get",
            "data", "mp mg mc mm fc fg fd ft inc cas get ini rini tl sbA sbR wvx rvx rvy pr rnd",
            "ends", "stt ltj lta ltg exit hook thr pr err jn al gs sp spv ueh tn tg wvx sl int prs prg ld la tl",
            "parks", "pk pkT up int isI wvx rvx sl jn jnT gs yl spin nt ses waitT tlkT pr",
            CALLS, "qro qrp qal qit qcp sta str sts cwa vws lfa lfp sya sys syc owa owp vca vcs mx mxt mxl ats inc wvx rvx pr"));

    private static final int BOUND = Integer.getInteger("programs.bound", 2);
    private static final int THREADS = Integer.getInteger("programs.threads", 2);
    private static final int LENGTH = Integer.getInteger("programs.length", 3);
    private static final int RUNS = Integer.getInteger("programs.runs", 1500);
    private static final MemoryModel MODEL =
            MemoryModel.valueOf(System.getProperty("programs.model", MemoryModel.SEQUENTIAL.name()));

    @Test
    @Tag("reproducer")
    void theUsualSearchLosesNoOutcomeOfARandomProgram() {
        List<String> lost = new ArrayList<>();
        String one = System.getProperty("programs.text");
        if (one != null) {
            compare(one, lost, !CALLS.equals(System.getProperty("programs.group")));
        } else {
            long first = Long.getLong("programs.seed", 1);
            int count = Integer.getInteger("programs.count", 6);
            String group = System.getProperty("programs.group");
            int[] tooBig = new int[1];
            for (long seed = first; seed < first + count; seed++) {
                for (Map.Entry<String, String> g : GROUPS.entrySet()) {
                    if (group == null || group.equals(g.getKey())) {
                        String text = program(seed, g.getValue().split(" "));
                        tooBig[0] += compare(text, lost, !g.getKey().equals(CALLS)) ? 0 : 1;
                    }
                }
            }
            if (tooBig[0] > 0) {
                System.out.println("PROGRAMS " + tooBig[0] + " passed over: more than " + RUNS + " runs");
            }
        }
        assertEquals(List.of(), lost);
    }

    /**
     * An operation on what threads share is a step: with one more step before each, no outcome is new. One that takes no step
     * joins the one before it, and then no search finds what comes between them, not even one that leaves nothing out.
     */
    @Test
    void aStepBeforeEachOperationShowsNothingNew() {
        List<String> news = new ArrayList<>();
        for (String text : List.of("sta sts|sts str", "cwa cwa|vws vws", "qro qro|qrp qrp", "mx|mxl mxl")) {
            newWithMoreSteps(text, 2, news);
        }
        long first = Long.getLong("programs.seed", 1);
        for (long seed = first; seed < first + Integer.getInteger("programs.count", 6); seed++) {
            newWithMoreSteps(program(seed, GROUPS.get(CALLS).split(" ")), BOUND - 1, news);
        }
        assertEquals(List.of(), news);
    }

    private static void newWithMoreSteps(String text, int bound, List<String> news) {
        SearchResult alone = everyRun(text, bound);
        if (alone.complete()) {
            String more = ("z " + text.replace(" ", " z ").replace("|", "|z ")).replace("z !", "!z ");
            TreeSet<String> found = unnamed(everyRun(more, bound));
            found.removeAll(unnamed(alone));
            if (!found.isEmpty()) {
                news.add(text + " " + found);
            }
        }
    }

    private static SearchResult everyRun(String text, int bound) {
        return Scenario.of(SmallProgram.class, "run", text)
                .memoryModel(MODEL)
                .search()
                .bound(bound)
                .reduction(Reduction.NONE)
                .maxRuns(RUNS)
                .run();
    }

    /** Programs that lost outcomes once, or nearly the same. */
    @Test
    @Tag("reproducer")
    void whatWasLostOnceIsFound() {
        List<String> lost = new ArrayList<>();
        for (String text : List.of("!err|!sp hook", "jn sl|spv pr la", "al|wvx", "gs|pr", "up|pkT", "gs sl|wy jn", "pk nt gs|waitT", "ueh|thr", "thr|ueh", "stt|stt", "ltj rx|stt")) {
            compare(text, lost, true);
        }
        assertEquals(List.of(), lost);
    }

    /**
     * The last thread to look for shutdown hooks runs them, so two that look differ by the order: a search took the runs
     * for the same, and left out ones that weren't. In checked mode those are made after all, and fail the search.
     */
    @Test
    @Tag("reproducer")
    void whichThreadLooksForHooksLastMatters() {
        everyRunLeftOutIsOneToLeaveOut(List.of("prg|hook", "gs|hook", "hook|hook"));
    }

    /**
     * An {@code ArrayBlockingQueue} stepped inside, on a lock that isn't: {@code Condition.await} lets go of the lock (a
     * call by an interface), and a thread woken in it takes the lock again. Both say so, or a search doesn't know that they
     * race with another thread's asking for the lock.
     */
    @Test
    @Tag("reproducer")
    void aWaitOnAConditionLetsGoOfItsLockAndTakesItAgain() {
        everyRunLeftOutIsOneToLeaveOut(List.of("qo|qt", "!qo|qt qp", "qp qt tlk|qo"));
    }

    @Tag("reproducer")
    private static void everyRunLeftOutIsOneToLeaveOut(List<String> programs) {
        String before = System.getProperty(SystemProperties.INTERNAL_SEARCH_FORESIGHT);
        System.setProperty(SystemProperties.INTERNAL_SEARCH_FORESIGHT, "checked");
        try {
            List<String> lost = new ArrayList<>();
            for (String text : programs) {
                compare(text, lost, true);
            }
            assertEquals(List.of(), lost);
        } finally {
            if (before == null) {
                System.clearProperty(SystemProperties.INTERNAL_SEARCH_FORESIGHT);
            } else {
                System.setProperty(SystemProperties.INTERNAL_SEARCH_FORESIGHT, before);
            }
        }
    }

    private static String program(long seed, String[] operations) {
        SplittableRandom r = new SplittableRandom(seed);
        StringJoiner threads = new StringJoiner("|");
        for (int t = 0; t < THREADS; t++) {
            StringJoiner thread = new StringJoiner(" ");
            for (int i = r.nextInt(LENGTH); i >= 0; i--) {
                thread.add(operations[r.nextInt(operations.length)]);
            }
            threads.add((r.nextInt(4) == 0 ? "!" : "") + thread);
        }
        return threads.toString();
    }

    /** Adds to {@code lost} if the usual search misses an outcome; false if the program is too big to tell. */
    private static boolean compare(String text, List<String> lost, boolean inside) {
        Scenario s = Scenario.of(SmallProgram.class, "run", text).memoryModel(MODEL);
        if (inside) {
            s = s.treat(Treatment.UNDER_TEST, "java.util.concurrent.*");
        }
        SearchResult all =
                s.search().bound(BOUND).reduction(Reduction.NONE).maxRuns(RUNS).run();
        if (!all.complete()) {
            return false;
        }
        TreeSet<String> missed = unnamed(all);
        missed.removeAll(unnamed(s.search().bound(BOUND).run()));
        if (!missed.isEmpty()) {
            lost.add("\"" + text + "\" loses " + missed.size() + " of " + all.outcomes().size() + ": " + missed.first());
        }
        return true;
    }

    /** The outcomes without which thread named a lock first: a deadlock's message says it, and it makes no other outcome. */
    private static TreeSet<String> unnamed(SearchResult r) {
        TreeSet<String> all = new TreeSet<>();
        for (String outcome : r.outcomes().keySet()) {
            all.add(outcome.replaceAll("@t[.0-9]*#[0-9]+", ""));
        }
        return all;
    }

    /**
     * Most runs of it never ask whether the last thread has started, so nothing in them races with its start. A search
     * that departs at a start only in the runs that ask loses the outcome in which it hasn't.
     */
    @Test
    @Tag("reproducer")
    void aStartThatFewRunsAskAfterIsStillPassedOver() {
        SearchResult r = Scenario.of(examples.threads.LateLook.class, "run")
                .memoryModel(MemoryModel.SEQUENTIAL)
                .search()
                .bound(3)
                .run();
        assertEquals(java.util.Set.of("", "false 0", "false 1", "true 0", "true 1"), r.outcomes().keySet(), r.summary());
    }
}
