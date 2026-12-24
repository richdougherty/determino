package examples.jdk;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Queue;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

/**
 * Collections that aren't thread-safe, shared by threads: without anything ordering the calls (a race the
 * concurrent-use check reports), and ordered by each of the ways a program can order them (none reported).
 */
public final class SharedCollections {
    private SharedCollections() {}

    private static void both(Runnable a, Runnable b) throws InterruptedException {
        Thread ta = new Thread(a, "a");
        Thread tb = new Thread(b, "b");
        ta.start();
        tb.start();
        ta.join();
        tb.join();
    }

    /** Two threads put into one HashMap with no lock. */
    public static String unlockedPuts() throws InterruptedException {
        Map<Integer, Integer> m = new HashMap<>();
        both(() -> m.put(1, 1), () -> m.put(2, 2));
        return "size=" + m.size();
    }

    /** The same, each put under one lock. */
    public static String lockedPuts() throws InterruptedException {
        Map<Integer, Integer> m = new HashMap<>();
        Object lock = new Object();
        both(
                () -> {
                    synchronized (lock) {
                        m.put(1, 1);
                    }
                },
                () -> {
                    synchronized (lock) {
                        m.put(2, 2);
                    }
                });
        return "size=" + m.size();
    }

    /** A thread whose own hashCode throws: the check mustn't run it. */
    private static final class NoHash extends Thread {
        NoHash(Runnable r) {
            super(r, "nohash");
        }

        @Override
        public int hashCode() {
            throw new IllegalStateException("the program's hashCode ran");
        }
    }

    /** Main interrupts a thread of a class with its own hashCode, which interrupt publishes through. */
    public static String interruptsAThreadWithItsOwnHashCode() throws InterruptedException {
        Thread t = new NoHash(() -> {
            try {
                Thread.sleep(1_000);
            } catch (InterruptedException e) {
                // Woken.
            }
        });
        t.start();
        t.interrupt();
        t.join();
        return "joined";
    }

    private static volatile Map<Integer, Integer> published;

    /** One thread fills a map and publishes it through a volatile field; another reads it once it is there. */
    public static String volatilePublication() throws InterruptedException {
        published = null;
        int[] got = new int[1];
        both(
                () -> {
                    Map<Integer, Integer> m = new HashMap<>();
                    m.put(1, 7);
                    published = m;
                },
                () -> {
                    Map<Integer, Integer> m;
                    while ((m = published) == null) {
                        Thread.yield();
                    }
                    got[0] = m.get(1);
                    m.put(2, 8);
                });
        return "got=" + got[0];
    }

    /** A thread fills a map; main uses it after joining the thread. */
    public static String afterJoin() throws InterruptedException {
        Map<Integer, Integer> m = new HashMap<>();
        Thread t = new Thread(() -> m.put(1, 1));
        t.start();
        t.join();
        m.put(2, 2);
        return "size=" + m.size();
    }

    /** One thread makes and fills a map and hands it to another through a ConcurrentLinkedQueue. */
    public static String queueHandOff() throws InterruptedException {
        ConcurrentLinkedQueue<Map<Integer, Integer>> q = new ConcurrentLinkedQueue<>();
        int[] got = new int[1];
        both(
                () -> {
                    Map<Integer, Integer> m = new HashMap<>();
                    m.put(1, 7);
                    q.offer(m);
                },
                () -> {
                    Map<Integer, Integer> m;
                    while ((m = q.poll()) == null) {
                        Thread.yield();
                    }
                    m.put(2, 8);
                    got[0] = m.get(1);
                });
        return "got=" + got[0];
    }

    /** A task fills a list on an executor's thread; main reads it after the future's get. */
    public static String futureHandOff() throws Exception {
        List<Integer> l = new ArrayList<>();
        ExecutorService pool = Executors.newSingleThreadExecutor();
        try {
            Future<?> f = pool.submit(() -> l.add(1));
            f.get();
            l.add(2);
        } finally {
            pool.shutdown();
        }
        return "size=" + l.size();
    }

    /** A filled map, read by two threads at once: get, containsKey, size and iteration only. */
    public static String concurrentReads() throws InterruptedException {
        Map<Integer, Integer> m = new HashMap<>();
        for (int i = 0; i < 4; i++) {
            m.put(i, i);
        }
        int[] sums = new int[2];
        Runnable read = () -> {
            int s = m.get(1) + (m.containsKey(2) ? 1 : 0) + m.size();
            for (Map.Entry<Integer, Integer> e : m.entrySet()) {
                s += e.getValue();
            }
            sums[Thread.currentThread().getName().equals("a") ? 0 : 1] = s;
        };
        both(read, read);
        return sums[0] + " " + sums[1];
    }

    /** A holder whose map is a final field, filled in its constructor. */
    private static final class Holder {
        final Map<Integer, Integer> m = new HashMap<>();

        Holder() {
            m.put(1, 7);
        }
    }

    private static Holder holder;

    /** A Holder published through a plain field: its final field makes its map's contents visible, as filled. */
    public static String finalFieldPublication() throws InterruptedException {
        holder = null;
        int[] got = new int[1];
        both(
                () -> holder = new Holder(),
                () -> {
                    Holder h = holder;
                    got[0] = h == null ? -1 : h.m.get(1);
                });
        return "got=" + got[0];
    }

    /** Two threads each make 200 calls into one HashMap and one ArrayList under a lock: for what the check costs. */
    public static String lockedBulk() throws InterruptedException {
        Map<Integer, Integer> m = new HashMap<>();
        List<Integer> l = new ArrayList<>();
        Object lock = new Object();
        Runnable work = () -> {
            for (int i = 0; i < 50; i++) {
                synchronized (lock) {
                    m.put(i, i);
                    m.get(i / 2);
                    l.add(i);
                    l.get(l.size() - 1);
                }
            }
        };
        both(work, work);
        return m.size() + " " + l.size();
    }

    /** Two threads get from one access-ordered LinkedHashMap, each get moving the entry it finds: a race. */
    public static String accessOrderedGets() throws InterruptedException {
        Map<Integer, Integer> m = new java.util.LinkedHashMap<>(4, 0.75f, true);
        m.put(1, 1);
        m.put(2, 2);
        both(() -> m.get(1), () -> m.get(2));
        return m.keySet().toString();
    }

    /** The same of a map in the order its keys were put: its gets only read. */
    public static String insertionOrderedGets() throws InterruptedException {
        Map<Integer, Integer> m = new java.util.LinkedHashMap<>();
        m.put(1, 1);
        m.put(2, 2);
        both(() -> m.get(1), () -> m.get(2));
        return m.keySet().toString();
    }

    /** In access order, behind the lock of Collections.synchronizedMap. */
    public static String accessOrderedGetsUnderALock() throws InterruptedException {
        Map<Integer, Integer> m = java.util.Collections.synchronizedMap(new java.util.LinkedHashMap<>(4, 0.75f, true));
        m.put(1, 1);
        m.put(2, 2);
        both(() -> m.get(1), () -> m.get(2));
        return m.keySet().toString();
    }

    /** One thread sorts a list with Collections.sort while another adds to it: a race. */
    public static String sortingWhileAdding() throws InterruptedException {
        List<Integer> l = new ArrayList<>(List.of(3, 1, 2));
        both(() -> java.util.Collections.sort(l), () -> l.add(0));
        return l.toString();
    }

    /** One thread copies a list while another adds to it: a race. */
    public static String copyingWhileAdding() throws InterruptedException {
        List<Integer> l = new ArrayList<>(List.of(3, 1, 2));
        both(() -> new ArrayList<>(l), () -> l.add(0));
        return l.toString();
    }

    /** Two threads copy one list, and keep one that a third thread is still filling without looking into it: no race. */
    public static String copiesAndKeepsAtOnce() throws InterruptedException {
        List<Integer> l = new ArrayList<>(List.of(3, 1, 2));
        List<Integer> filled = new ArrayList<>();
        List<Object> of = new ArrayList<>(List.of(0, 0));
        both(
                () -> {
                    java.util.Collections.fill(of, filled);
                    new java.util.concurrent.atomic.AtomicReference<>(filled);
                    java.util.Collections.addAll(of, l, filled);
                    java.util.Collections.max(l);
                },
                () -> {
                    filled.add(1);
                    new ArrayList<Object>().addAll(l);
                });
        return l.toString();
    }

    /** One thread iterates over a list while another adds to it. */
    public static String iteratingWhileAdding() throws InterruptedException {
        List<Integer> l = new ArrayList<>(List.of(1, 2, 3));
        int[] sum = new int[1];
        both(
                () -> {
                    for (int x : l) {
                        sum[0] += x;
                    }
                },
                () -> l.add(4));
        return "sum=" + sum[0];
    }

    /** A program queue that extends AbstractQueue and locks its own methods. */
    static final class LockedQueue extends java.util.AbstractQueue<Integer> {
        private final java.util.ArrayDeque<Integer> items = new java.util.ArrayDeque<>();

        @Override
        public synchronized boolean offer(Integer x) {
            return items.offer(x);
        }

        @Override
        public synchronized Integer poll() {
            return items.poll();
        }

        @Override
        public synchronized Integer peek() {
            return items.peek();
        }

        @Override
        public synchronized int size() {
            return items.size();
        }

        @Override
        public java.util.Iterator<Integer> iterator() {
            return items.iterator();
        }
    }

    /** Two threads use a program queue (extending AbstractQueue) that locks its own methods: through Queue and add. */
    public static String programQueueWithItsOwnLock() throws InterruptedException {
        Queue<Integer> q = new LockedQueue();
        both(() -> q.offer(1), () -> q.add(2));
        return "size=" + q.size();
    }

    /** A program subclass of ArrayList whose add is synchronized. */
    static class LockedList extends ArrayList<Integer> {
        @Override
        public synchronized boolean add(Integer x) {
            return super.add(x);
        }
    }

    /** Two threads add to a program subclass of ArrayList, through a List variable. */
    public static String programListWithSynchronizedAdd() throws InterruptedException {
        List<Integer> l = new LockedList();
        both(() -> l.add(1), () -> l.add(2));
        return "size=" + l.size();
    }

    /** Two threads add to it through its own class, whose add is synchronized, and one reads a size that isn't. */
    public static String programListWithSynchronizedAddAndPlainSize() throws InterruptedException {
        LockedList l = new LockedList();
        int[] size = new int[1];
        both(() -> l.add(1), () -> size[0] = l.size());
        return "size=" + size[0];
    }

    /** As that, but its own class calls it, and it has another subclass, whose size is synchronized. */
    public static String programListWithEverythingSynchronized() throws InterruptedException {
        LockedList l = new LockedList() {
            @Override
            public synchronized int size() {
                return super.size();
            }

            @Override
            public synchronized boolean addAll(java.util.Collection<? extends Integer> more) {
                return super.addAll(more);
            }
        };
        int[] size = new int[1];
        both(() -> l.addAll(List.of(1)), () -> size[0] = l.size());
        return "size=" + size[0];
    }

    /** A program subclass of ArrayList that overrides nothing. */
    static final class Names extends ArrayList<Integer> {
        void addOne() {
            add(1);
        }

        void addThroughSuper() {
            super.add(1);
        }
    }

    /** Two threads use one with no lock: through its class, a List variable, its own method, super and an iterator. */
    public static String programListWithNoLock(String how) throws InterruptedException {
        Names l = new Names();
        List<Integer> asList = l;
        int[] size = new int[1];
        both(
                () -> {
                    switch (how) {
                        case "its class" -> l.add(1);
                        case "a List" -> asList.add(1);
                        case "its own method" -> l.addOne();
                        case "super" -> l.addThroughSuper();
                        case "an iterator" -> l.iterator().hasNext();
                        default -> throw new IllegalArgumentException(how);
                    }
                },
                () -> l.add(2));
        return "size=" + l.size();
    }

    /** Two threads add to a plain ArrayList, through a List variable, with no lock. */
    public static String unlockedAddsThroughAListVariable() throws InterruptedException {
        List<Integer> l = new ArrayList<>();
        both(() -> l.add(1), () -> l.add(2));
        return "size=" + l.size();
    }

    /**
     * Two threads add to and remove from a set made from a ConcurrentHashMap, as Netty's ChannelInitializer keeps the
     * contexts it is initialising: thread-safe.
     */
    public static String setFromAConcurrentMap() throws InterruptedException {
        java.util.Set<Integer> set = java.util.Collections.newSetFromMap(new java.util.concurrent.ConcurrentHashMap<>());
        both(
                () -> {
                    if (set.add(1)) {
                        set.remove(1);
                    }
                },
                () -> set.add(2));
        return "size=" + set.size();
    }

    /** The same over a HashMap, with no lock: a race, seen as one on the map. */
    public static String setFromAPlainMap() throws InterruptedException {
        java.util.Set<Integer> set = java.util.Collections.newSetFromMap(new HashMap<>());
        both(() -> set.add(1), () -> set.add(2));
        return "size=" + set.size();
    }

    /** Two threads add to a stack over a deque: over a concurrent one, thread-safe; over an ArrayDeque, a race on it. */
    public static String lifoOverAConcurrentDeque() throws InterruptedException {
        return lifo(new java.util.concurrent.ConcurrentLinkedDeque<>());
    }

    public static String lifoOverAPlainDeque() throws InterruptedException {
        return lifo(new java.util.ArrayDeque<>());
    }

    private static String lifo(java.util.Deque<Integer> deque) throws InterruptedException {
        java.util.Queue<Integer> q = java.util.Collections.asLifoQueue(deque);
        both(() -> q.add(1), () -> q.add(2));
        return "size=" + q.size();
    }

    /** One thread reads a HashMap through an unmodifiable view while another puts into the map, with no lock. */
    public static String unmodifiableViewOfAChangingMap() throws InterruptedException {
        Map<Integer, Integer> m = new HashMap<>();
        Map<Integer, Integer> view = java.util.Collections.unmodifiableMap(m);
        Integer[] got = new Integer[1];
        both(() -> got[0] = view.get(1), () -> m.put(1, 1));
        return "got=" + got[0];
    }

    /** The same over a ConcurrentHashMap: thread-safe. */
    public static String unmodifiableViewOfAConcurrentMap() throws InterruptedException {
        Map<Integer, Integer> m = new java.util.concurrent.ConcurrentHashMap<>();
        Map<Integer, Integer> view = java.util.Collections.unmodifiableMap(m);
        Integer[] got = new Integer[1];
        both(() -> got[0] = view.get(1), () -> m.put(1, 1));
        return "got=" + got[0];
    }

    /**
     * One thread reads an unmodifiable view of the empty list while another removes from the empty list itself, as
     * Kafka's consumer does with the shared {@code Collections.emptyList()}: nothing changes it, so no race.
     */
    public static String unmodifiableViewOfTheEmptyList() throws InterruptedException {
        List<Integer> empty = java.util.Collections.emptyList();
        List<Integer> view = java.util.Collections.unmodifiableList(empty);
        boolean[] got = new boolean[2];
        both(() -> got[0] = view.isEmpty(), () -> got[1] = empty.remove((Object) 1));
        return got[0] + " " + got[1];
    }

    /** Two threads add to a list with no lock; the second then dies, or the first adds before it does. */
    public static String racesAndDies() throws InterruptedException {
        java.util.List<Integer> list = new java.util.ArrayList<>();
        Thread a = new Thread(() -> list.add(1), "a");
        Thread b = new Thread(() -> {
            list.add(2);
            throw new IllegalStateException("after the add");
        }, "b");
        a.start();
        b.start();
        a.join();
        b.join();
        return "ok";
    }

    /**
     * Two threads use one WeakHashMap, each by a call named: also a read takes out the entries whose keys were collected, so
     * two reads are a race too. {@code guard}: "none", "synchronizedMap" for the lock of Collections.synchronizedMap, or "lock"
     * for one the program takes round each call.
     */
    public static String weakMap(String first, String second, String guard) throws InterruptedException {
        Map<Integer, Integer> weak = new java.util.WeakHashMap<>();
        Map<Integer, Integer> m = guard.equals("synchronizedMap") ? java.util.Collections.synchronizedMap(weak) : weak;
        m.put(1, 1);
        java.util.concurrent.locks.ReentrantLock lock = guard.equals("lock") ? new java.util.concurrent.locks.ReentrantLock() : null;
        both(() -> weakCall(m, first, lock), () -> weakCall(m, second, lock));
        return "" + m.get(1);
    }

    private static void weakCall(Map<Integer, Integer> m, String call, java.util.concurrent.locks.ReentrantLock lock) {
        if (lock == null) {
            weakCall(m, call);
            return;
        }
        lock.lock();
        try {
            weakCall(m, call);
        } finally {
            lock.unlock();
        }
    }

    private static void weakCall(Map<Integer, Integer> m, String call) {
        switch (call) {
            case "put" -> m.put(Integer.valueOf(2), 2);
            case "get" -> m.get(1);
            case "size" -> m.size();
            case "keys" -> m.keySet().contains(1);
            default -> throw new IllegalArgumentException(call);
        }
    }

    /** Two threads make one call on one object, with no order between them. */
    public static String sameCall(String call) throws InterruptedException {
        StringBuilder text = new StringBuilder();
        java.util.PrimitiveIterator.OfInt ints = java.util.stream.IntStream.range(0, 9).iterator();
        java.util.PrimitiveIterator.OfLong longs = java.util.stream.LongStream.range(0, 9).iterator();
        java.util.PrimitiveIterator.OfDouble doubles = java.util.stream.DoubleStream.of(1, 2, 3).iterator();
        Runnable r = switch (call) {
            case "repeat" -> () -> text.repeat("a", 2);
            case "nextInt" -> ints::nextInt;
            case "nextLong" -> longs::nextLong;
            case "nextDouble" -> doubles::nextDouble;
            default -> throw new IllegalArgumentException(call);
        };
        both(r, r);
        return "done";
    }
}
