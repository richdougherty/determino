package examples.jdk;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.EnumMap;
import java.util.EnumSet;
import java.util.List;

/** java.util's collections and helpers where their being copies, not the host's, could show. */
public final class UtilInside {
    private UtilInside() {}

    enum Day {
        MON,
        TUE,
        WED
    }

    /** EnumSet and EnumMap find an enum's constants through the JDK's internals. */
    public static String enums() {
        EnumSet<Day> days = EnumSet.complementOf(EnumSet.of(Day.TUE));
        EnumMap<Day, Integer> m = new EnumMap<>(Day.class);
        m.put(Day.WED, 3);
        return days + " " + m;
    }

    /** Collections.shuffle without a Random of the program's: its own, made at first use. */
    public static String shuffle() {
        List<Integer> l = new ArrayList<>(List.of(1, 2, 3, 4, 5, 6, 7, 8));
        Collections.shuffle(l);
        return l.toString();
    }

    static int[] ints;
    static String[] strings;

    /**
     * Arrays the thread has just written and published, read by the JDK's code: under X86_64 its stores may still be
     * buffered.
     */
    public static String justWritten() {
        ints = new int[3];
        strings = new String[2];
        for (int i = 0; i < 3; i++) {
            ints[i] = i + 1;
        }
        strings[0] = "x";
        strings[1] = "y";
        return Arrays.toString(Arrays.copyOf(ints, 3)) + Arrays.asList(strings);
    }

    static boolean stop;

    /** A loop whose only state is in a collection: it works through the collection, it doesn't wait. */
    public static String drains() {
        ArrayDeque<Integer> d = new ArrayDeque<>();
        for (int i = 0; i < 10_000; i++) {
            d.add(i);
        }
        while (!stop && d.pollFirst() != null) {}
        return "drained " + d.size();
    }

    /**
     * A synchronized list iterated under its lock, as its javadoc says to, while another thread adds to it: the add
     * waits for the lock, so the iteration never sees it.
     */
    public static String lockedIteration() throws InterruptedException {
        List<Integer> l = Collections.synchronizedList(new ArrayList<>(List.of(1, 2, 3)));
        int[] sum = {0};
        Thread a = new Thread(() -> {
            synchronized (l) {
                for (int x : l) {
                    sum[0] += x;
                }
            }
        });
        Thread b = new Thread(() -> l.add(4));
        a.start();
        b.start();
        a.join();
        b.join();
        return sum[0] + " " + l.size();
    }

    /** {@link #lockedIteration} with a Hashtable, copied quietly by default: its methods lock the table. */
    public static String lockedHashtable() throws InterruptedException {
        java.util.Hashtable<Integer, Integer> t = new java.util.Hashtable<>(java.util.Map.of(1, 1, 2, 2, 3, 3));
        int[] sum = {0};
        Thread a = new Thread(() -> {
            synchronized (t) {
                for (int x : t.keySet()) {
                    sum[0] += x;
                }
            }
        });
        Thread b = new Thread(() -> t.put(4, 4));
        a.start();
        b.start();
        a.join();
        b.join();
        return sum[0] + " " + t.size();
    }

    static final class Box {
        int f;
    }

    /**
     * A box filled, then put in a HashMap (copied quietly by default) that another thread reads: on x86 the box's
     * store reaches memory before the map's, so a reader that finds the box finds it filled.
     */
    public static String publishedInAMap() throws InterruptedException {
        java.util.HashMap<String, Box> m = new java.util.HashMap<>();
        int[] seen = {-1};
        Thread a = new Thread(() -> {
            Box b = new Box();
            b.f = 1;
            m.put("k", b);
        });
        Thread r = new Thread(() -> {
            Box b = m.get("k");
            seen[0] = b == null ? -1 : b.f;
        });
        a.start();
        r.start();
        a.join();
        r.join();
        return String.valueOf(seen[0]);
    }

    /** The list Collectors.toList makes, cast to ArrayList. */
    public static String collectedList() {
        @SuppressWarnings("unchecked")
        ArrayList<String> l = (ArrayList<String>) java.util.stream.Stream.of("a", "b").collect(java.util.stream.Collectors.toList());
        return l.toString();
    }
}
