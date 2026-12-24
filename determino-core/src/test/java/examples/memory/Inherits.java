package examples.memory;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.List;
import java.util.Queue;
import java.util.Set;
import java.util.Vector;
import java.util.concurrent.Callable;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedDeque;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.locks.AbstractQueuedSynchronizer;
import java.util.concurrent.locks.ReentrantLock;

/**
 * Two threads, met once already, that then meet only in a JDK class whose code isn't stepped inside, reached in some
 * other way than by an ordinary call on that class: by one that runs its code all the same, or that reads its object.
 */
public class Inherits {
    private static final Object LOCK = new Object();
    private static int turns;

    private static int turn() {
        synchronized (LOCK) {
            return ++turns;
        }
    }

    /** What each thread's call gave, and the turn it had before it. */
    private static String two(Callable<?> first, Callable<?> second) throws InterruptedException {
        Object[] seen = new Object[2];
        Thread a = new Thread(() -> {
            turn();
            seen[0] = turn() + " " + result(first);
        });
        Thread b = new Thread(() -> seen[1] = turn() + " " + result(second));
        a.start();
        b.start();
        a.join();
        b.join();
        return seen[0] + ", " + seen[1];
    }

    private static Object result(Callable<?> c) {
        try {
            return c.call();
        } catch (Exception e) {
            return e;
        }
    }

    /** A method reference. */
    public static String reference() throws InterruptedException {
        LinkedBlockingQueue<Integer> q = new LinkedBlockingQueue<>();
        return two(() -> q.offer(1), q::poll);
    }

    /** A set over a concurrent map, whose calls pass theirs on. */
    public static String setFromMap() throws InterruptedException {
        Set<Integer> set = Collections.newSetFromMap(new ConcurrentHashMap<>());
        return two(() -> set.add(1), set::size);
    }

    public static String checked() throws InterruptedException {
        Collection<Integer> c = Collections.checkedCollection(new ConcurrentLinkedQueue<>(), Integer.class);
        return two(() -> c.add(1), c::size);
    }

    public static String lifo() throws InterruptedException {
        Queue<Integer> q = Collections.asLifoQueue(new ConcurrentLinkedDeque<>());
        return two(() -> q.add(1), q::size);
    }

    /** A view made before the threads start, of a view of a map's keys. */
    public static String unmodifiable() throws InterruptedException {
        ConcurrentHashMap<Integer, Integer> map = new ConcurrentHashMap<>();
        Set<Integer> keys = Collections.unmodifiableMap(map).keySet();
        return two(() -> map.put(1, 1) == null, keys::size);
    }

    /** A static method that changes what it is given. */
    public static String addedAll() throws InterruptedException {
        ConcurrentLinkedQueue<Integer> q = new ConcurrentLinkedQueue<>();
        return two(() -> Collections.addAll(q, 1), q::size);
    }

    /** The same, by a reader that looks twice with nothing between: a step each. */
    public static String lookedAtTwice() throws InterruptedException {
        List<Integer> list = new CopyOnWriteArrayList<>();
        List<Integer> view = Collections.unmodifiableList(list);
        String[] seen = new String[1];
        Thread t = new Thread(() -> seen[0] = view.size() + " " + view.size());
        t.start();
        list.add(1);
        t.join();
        return seen[0];
    }

    private static class Sync extends AbstractQueuedSynchronizer {
        int state() {
            return getState();
        }

        boolean set() {
            return compareAndSetState(0, 1);
        }
    }

    /** Inherited by a class of the program's. */
    public static String inherited() throws InterruptedException {
        Sync s = new Sync();
        return two(s::set, s::state);
    }

    private static class Lock extends ReentrantLock {
        @Override
        public boolean tryLock() {
            return super.tryLock();
        }
    }

    /** Overridden, and called with {@code super}. */
    public static String superCall() throws InterruptedException {
        Lock l = new Lock();
        return two(l::tryLock, l::isLocked);
    }

    private interface Line extends Queue<Integer> {}

    private static class LineOf extends ConcurrentLinkedQueue<Integer> implements Line {}

    /** Through an interface of the program's that inherits the method from the JDK's. */
    public static String ownInterface() throws InterruptedException {
        Line q = new LineOf();
        return two(() -> q.offer(1), () -> q.poll());
    }

    private static class Bytes extends java.io.ByteArrayOutputStream {}

    /** Inherited from a class that the run has no copy of. */
    public static String fromTheHost() throws InterruptedException {
        Bytes out = new Bytes();
        return two(
                () -> {
                    out.write(1);
                    return true;
                },
                () -> out.size());
    }

    private static class Numbers extends Vector<Integer> {}

    public static String synchronizedMethods() throws InterruptedException {
        Numbers v = new Numbers();
        return two(() -> v.add(1), () -> v.size());
    }

    /** Read by a collection's constructor. */
    public static String copied() throws InterruptedException {
        LinkedBlockingQueue<Integer> q = new LinkedBlockingQueue<>();
        return two(() -> q.add(1), () -> new ArrayList<>(q).size());
    }

    /** Read by the code that javac's string concatenation calls. */
    public static String concatenated() throws InterruptedException {
        CopyOnWriteArrayList<Integer> l = new CopyOnWriteArrayList<>();
        return two(() -> l.add(1), () -> "" + l);
    }

    public static String formatted() throws InterruptedException {
        AtomicBoolean b = new AtomicBoolean();
        return two(() -> b.compareAndSet(false, true), () -> String.format("%s", b));
    }

    /** Read by a class that the run has no copy of. */
    public static String joined() throws InterruptedException {
        CopyOnWriteArrayList<String> l = new CopyOnWriteArrayList<>(List.of("a"));
        return two(() -> l.add("b"), () -> String.join("", l));
    }

    /** A JDK class brought inside, whose synchronizer isn't. */
    public static String latch() throws InterruptedException {
        CountDownLatch l = new CountDownLatch(1);
        return two(
                () -> {
                    l.countDown();
                    return true;
                },
                () -> 1 - l.getCount());
    }
}
