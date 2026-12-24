package examples.jdk;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.List;
import java.util.TreeSet;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedDeque;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.ConcurrentSkipListSet;
import java.util.concurrent.LinkedBlockingDeque;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.LinkedTransferQueue;
import java.util.concurrent.PriorityBlockingQueue;
import java.util.function.Consumer;
import java.util.stream.Stream;

/** One thread goes through a concurrent collection as another adds to it. */
public final class Traversals {
    private Traversals() {}

    /** A number, and a list of it: what another thread must not find half made. */
    static final class Entry implements Comparable<Entry> {
        final int n;
        List<Integer> all = new ArrayList<>(); // Not final: that alone would let another thread see it whole.

        Entry(int n) {
            this.n = n;
            all.add(n);
        }

        @Override
        public int compareTo(Entry o) {
            return Integer.compare(n, o.n);
        }

        @Override
        public int hashCode() {
            return n;
        }

        @Override
        public boolean equals(Object o) {
            return o instanceof Entry e && e.n == n;
        }
    }

    private static Collection<Entry> collection(String kind) {
        return switch (kind) {
            case "linked queue" -> new ConcurrentLinkedQueue<>();
            case "linked deque" -> new ConcurrentLinkedDeque<>();
            case "blocking queue" -> new LinkedBlockingQueue<>();
            case "blocking deque" -> new LinkedBlockingDeque<>();
            case "transfer queue" -> new LinkedTransferQueue<>();
            case "array queue" -> new ArrayBlockingQueue<>(9);
            case "priority queue" -> new PriorityBlockingQueue<>();
            case "skip list" -> new ConcurrentSkipListSet<>();
            case "hash set" -> ConcurrentHashMap.newKeySet();
            default -> throw new IllegalArgumentException(kind);
        };
    }

    private static void go(Collection<Entry> c, String how, Consumer<Entry> each) {
        switch (how) {
            case "loop" -> {
                for (Entry e : c) {
                    each.accept(e);
                }
            }
            case "forEach" -> c.forEach(each);
            case "forEachRemaining" -> c.iterator().forEachRemaining(each);
            case "removeIf" -> c.removeIf(e -> {
                each.accept(e);
                return false;
            });
            case "stream" -> c.stream().forEach(each);
            case "map" -> c.stream()
                    .map(e -> {
                        each.accept(e);
                        return e;
                    })
                    .toList();
            case "unmodifiable" -> Collections.unmodifiableCollection(c).forEach(each);
            default -> throw new IllegalArgumentException(how);
        }
    }

    /** The numbers found, where each is looked at after a pause: 3 is added meanwhile. */
    public static String found(String kind, String how) throws InterruptedException {
        Collection<Entry> c = collection(kind);
        c.add(new Entry(1));
        c.add(new Entry(2));
        List<Integer> found = new ArrayList<>();
        Thread t = new Thread(() -> c.add(new Entry(3)));
        t.start();
        go(c, how, e -> {
            Thread.onSpinWait();
            found.addAll(e.all);
        });
        t.join();
        return found.toString();
    }

    /** What is found where 0 is added and then 2: any of them, also the second alone, with an action that takes no step. */
    public static String second(String how) throws InterruptedException {
        Collection<Entry> c = collection("hash set");
        c.add(new Entry(1));
        List<Entry> found = new ArrayList<>();
        Thread t = new Thread(() -> {
            c.add(new Entry(0));
            c.add(new Entry(2));
        });
        t.start();
        go(c, how, found::add);
        t.join();
        TreeSet<Integer> numbers = new TreeSet<>();
        found.forEach(e -> numbers.add(e.n));
        return numbers.toString();
    }

    /** A stream made before another thread adds, and run after: whether it finds that. */
    public static String late(String kind, String end) throws InterruptedException {
        Collection<Entry> c = collection(kind);
        Stream<Entry> s = c.stream();
        Thread t = new Thread(() -> c.add(new Entry(3)));
        t.start();
        String found =
                switch (end) {
                    case "count" -> "" + s.count();
                    case "toList" -> "" + s.toList().size();
                    case "findFirst" -> "" + s.findFirst().map(e -> e.all.size()).orElse(0);
                    case "iterator" -> {
                        var all = s.iterator();
                        yield "" + (all.hasNext() ? all.next().all.size() : 0);
                    }
                    default -> throw new IllegalArgumentException(end);
                };
        t.join();
        return found;
    }

    private static final ClassValue<List<String>> VALUES = new ClassValue<>() {
        @Override
        protected List<String> computeValue(Class<?> c) {
            List<String> l = new ArrayList<>();
            l.add(c.getName());
            return l;
        }
    };

    /** Two threads ask a {@code ClassValue} for the same: one's list, whole. */
    public static String classValue() throws InterruptedException {
        Thread t = new Thread(() -> VALUES.get(String.class).size());
        t.start();
        List<String> l = VALUES.get(String.class);
        int size = l.size();
        t.join();
        return size + " " + (l == VALUES.get(String.class));
    }
}
