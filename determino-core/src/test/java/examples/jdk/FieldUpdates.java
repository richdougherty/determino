package examples.jdk;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReferenceFieldUpdater;

/** An updater of a field whose type is one of the JDK's collections. */
public final class FieldUpdates {
    private volatile List<String> list = new ArrayList<>();
    private volatile Map<String, String> map;

    @SuppressWarnings({"unchecked", "rawtypes"})
    private static final AtomicReferenceFieldUpdater<FieldUpdates, List<String>> LIST = (AtomicReferenceFieldUpdater)
            AtomicReferenceFieldUpdater.newUpdater(FieldUpdates.class, List.class, "list");

    @SuppressWarnings({"unchecked", "rawtypes"})
    private static final AtomicReferenceFieldUpdater<FieldUpdates, Map<String, String>> MAP =
            (AtomicReferenceFieldUpdater)
                    AtomicReferenceFieldUpdater.newUpdater(FieldUpdates.class, Map.class, "map");

    private static List<String> with(List<String> l, String more) {
        List<String> all = new ArrayList<>(l);
        all.add(more);
        return all;
    }

    /** Each functional update, and what the field then holds. */
    public static String each() {
        FieldUpdates f = new FieldUpdates();
        List<String> mine = List.of("d");
        String s = LIST.updateAndGet(f, l -> with(l, "a")) + " " + LIST.getAndUpdate(f, l -> with(l, "b")) + " "
                + LIST.accumulateAndGet(f, List.of("c"), (l, m) -> with(l, m.get(0))) + " "
                + LIST.getAndAccumulate(f, mine, (l, m) -> m) + " " + f.list + " " + (f.list == mine) + " "
                + LIST.updateAndGet(f, l -> null);
        return s + " " + MAP.updateAndGet(f, m -> new HashMap<>(Map.of("k", "v"))) + " " + f.map.get("k");
    }

    /** Two threads each add one: neither is lost. */
    public static int both() throws InterruptedException {
        FieldUpdates f = new FieldUpdates();
        Thread t = new Thread(() -> LIST.updateAndGet(f, l -> with(l, "a")));
        t.start();
        LIST.updateAndGet(f, l -> with(l, "b"));
        t.join();
        return f.list.size();
    }
}
