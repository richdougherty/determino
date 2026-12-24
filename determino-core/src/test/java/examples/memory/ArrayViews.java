package examples.memory;

import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.ListIterator;
import java.util.Map;
import java.util.TreeMap;
import java.util.function.Consumer;
import java.util.stream.Stream;

/** One thread has the JDK write an array through a view of it, or as a call's own result; another reads the array. */
public final class ArrayViews {
    private ArrayViews() {}

    private static final Map<String, Consumer<Integer[]>> WRITES = new TreeMap<>();

    private static void write(String name, Consumer<List<Integer>> by) {
        WRITES.put(name, a -> by.accept(Arrays.asList(a)));
    }

    static { // Each turns the 0 of {0, 1} into a 1.
        write("set", l -> l.set(0, 1));
        write("sort", l -> l.sort(Collections.reverseOrder()));
        write("replaceAll", l -> l.replaceAll(i -> 1));
        write("Collections.sort", l -> Collections.sort(l, Collections.reverseOrder()));
        write("Collections.swap", l -> Collections.swap(l, 0, 1));
        write("Collections.reverse", Collections::reverse);
        write("Collections.rotate", l -> Collections.rotate(l, 1));
        write("Collections.fill", l -> Collections.fill(l, 1));
        write("Collections.replaceAll", l -> Collections.replaceAll(l, 0, 1));
        write("Collections.copy", l -> Collections.copy(l, List.of(1, 1)));
        write("subList.set", l -> l.subList(0, 1).set(0, 1));
        write("Collections.sort subList", l -> Collections.sort(l.subList(0, 2), Collections.reverseOrder()));
        write("listIterator.set", l -> {
            ListIterator<Integer> i = l.listIterator();
            i.next();
            i.set(1);
        });
        write("reversed.set", l -> l.reversed().set(1, 1));
        write("synchronizedList.set", l -> Collections.synchronizedList(l).set(0, 1));
        write("checkedList.set", l -> Collections.checkedList(l, Integer.class).set(0, 1));
        WRITES.put("Stream.toArray", a -> Stream.of(1, 1).toArray(n -> a));
        WRITES.put("List.toArray", a -> List.of(1, 1).toArray(n -> a));
    }

    public static List<String> writes() {
        return List.copyOf(WRITES.keySet());
    }

    /** What the reader saw: 0 if it came first, else 1. */
    public static String written(String how, boolean readerFirst) throws InterruptedException {
        Integer[] a = {0, 1};
        Object[] seen = new Object[1];
        Consumer<Integer[]> write = WRITES.get(how);
        Thread w = new Thread(() -> write.accept(a)), r = new Thread(() -> seen[0] = a[0]);
        (readerFirst ? r : w).start();
        (readerFirst ? w : r).start();
        w.join();
        r.join();
        return "" + seen[0];
    }
}
