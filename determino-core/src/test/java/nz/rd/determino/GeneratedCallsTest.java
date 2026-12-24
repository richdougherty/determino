package nz.rd.determino;

import static org.junit.jupiter.api.Assertions.assertEquals;

import examples.files.FileCalls;
import examples.net.NetworkCalls;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Random;
import java.util.TreeMap;
import java.util.TreeSet;
import nz.rd.determino.internal.engine.Swaps;
import nz.rd.determino.run.Reduction;
import org.junit.jupiter.api.Test;

/**
 * Random small programs of calls on what threads share outside the heap: files ({@link FileCalls}) and the network ({@link
 * NetworkCalls}). In random runs of them, neighbouring steps that say they have nothing to do with each other are swapped, and
 * nothing may come of it ({@link Swaps}). If something does, a search leaves out orders that matter. Under the sequential
 * model, as the order of memory hides it in others.
 *
 * <p>A few programs from a fixed seed here. To search further: {@code -Dtest=GeneratedCallsTest -Dcalls.count=3000 -Dcalls.searches=300
 * -Dcalls.seed=7 -Dcalls.bound=2}.
 */
class GeneratedCallsTest {
    @Test
    void fileCallsSayWhatTheyShare() {
        check(FileCalls.class, ".0", ".0", ".1");
    }

    @Test
    void networkCallsSayWhatTheyShare() {
        check(NetworkCalls.class, "");
    }

    /** A search that leaves out runs finds what one that leaves out none does. */
    @Test
    void aSearchOfFileCallsFindsEveryOutcome() {
        search(FileCalls.class, FileCalls.CALLS, ".0", ".0", ".1");
    }

    @Test
    void aSearchOfNetworkCallsFindsEveryOutcome() {
        search(NetworkCalls.class, NetworkCalls.CALLS, "");
    }

    /** Closes against each of the others: the calls that look at whether something is closed in no step of their own. */
    @Test
    void aSearchOfClosesFindsEveryOutcome() {
        String[] closes = Arrays.stream(NetworkCalls.CALLS)
                .filter(c -> c.toLowerCase(Locale.ROOT).contains("close") || c.contains("shutdown") || c.equals("cancel"))
                .toArray(String[]::new);
        Random random = new Random(Long.getLong("calls.seed", 1));
        List<String> programs = new ArrayList<>();
        for (int i = 0; i < Integer.getInteger("calls.searches", 20); i++) {
            programs.add(closes[random.nextInt(closes.length)] + "|" + thread(NetworkCalls.CALLS, new String[] {""}, random));
        }
        search(NetworkCalls.class, programs);
    }

    private static void search(Class<?> of, String[] calls, String... on) {
        Random random = new Random(Long.getLong("calls.seed", 1));
        List<String> programs = new ArrayList<>();
        for (int i = 0; i < Integer.getInteger("calls.searches", 20); i++) {
            programs.add(thread(calls, on, random) + "|" + thread(calls, on, random));
        }
        search(of, programs);
    }

    private static void search(Class<?> of, List<String> programs) {
        int bound = Integer.getInteger("calls.bound", 2);
        List<String> wrong = new ArrayList<>();
        for (String program : programs) {
            Scenario s = Scenario.of(of, "run", program)
                    .memoryModel(MemoryModel.SEQUENTIAL)
                    .edition(Edition.E2026_12_MINIMAL);
            TreeSet<String> all = new TreeSet<>(s.explore(bound, Reduction.NONE, 100_000).outcomes().keySet());
            TreeSet<String> found = new TreeSet<>(s.explore(bound, Reduction.NEEDED_DEPARTURES, 100_000).outcomes().keySet());
            if (!all.equals(found)) {
                wrong.add(program + "\n  every run: " + all + "\n  a search:  " + found);
            }
        }
        assertEquals("", String.join("\n", wrong), wrong.size() + " of " + programs.size());
    }

    private static void check(Class<?> calls, String... on) {
        int count = Integer.getInteger("calls.count", 60);
        Random random = new Random(Long.getLong("calls.seed", 1));
        TreeMap<String, String> wrong = new TreeMap<>();
        for (int i = 0; i < count; i++) {
            List<String> threads = new ArrayList<>();
            for (int t = 2 + random.nextInt(2); t > 0; t--) {
                threads.add(thread(calls == FileCalls.class ? FileCalls.CALLS : NetworkCalls.CALLS, on, random));
            }
            String program = String.join("|", threads);
            Scenario s = Scenario.of(calls, "run", program)
                    .memoryModel(MemoryModel.SEQUENTIAL)
                    .edition(Edition.E2026_12_MINIMAL);
            for (Swaps.Found f : Swaps.of(s.body(), s::configure, i, 12).found()) {
                if (calls == FileCalls.class || !closes(f)) {
                    wrong.putIfAbsent(f.first() + " | " + f.second(), program + ": " + f.difference());
                }
            }
        }
        assertEquals("{}", wrong.toString().replace(", ", "\n"));
    }

    /**
     * Whether one of the steps closes a socket or channel. A call looks at whether its socket is closed in no step of its own,
     * and takes one only if it is: so after a swap with the close it takes a step more or less. No outcome is missed by it:
     * {@link #aSearchOfClosesFindsEveryOutcome}.
     */
    private static boolean closes(Swaps.Found f) {
        return (f.first() + f.second()).contains("(close ");
    }

    private static String thread(String[] calls, String[] on, Random random) {
        List<String> mine = new ArrayList<>();
        for (int n = 1 + random.nextInt(3); n > 0; n--) {
            mine.add(calls[random.nextInt(calls.length)] + on[random.nextInt(on.length)]);
        }
        return String.join(" ", mine);
    }
}
