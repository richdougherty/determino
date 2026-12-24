package examples.faults;

import java.util.Collection;
import java.util.Iterator;
import java.util.Map;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedDeque;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.ConcurrentSkipListMap;
import java.util.concurrent.ConcurrentSkipListSet;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CopyOnWriteArraySet;
import java.util.concurrent.LinkedBlockingDeque;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.LinkedTransferQueue;
import java.util.concurrent.PriorityBlockingQueue;
import java.util.function.Supplier;

/**
 * Looks for collections that are left inconsistent by an {@code OutOfMemoryError}. Two threads add
 * and remove distinct elements, carrying on after any error. Then, with no faults on the main
 * thread, it checks invariants that don't depend on which operations "really" happened:
 * {@code size()} agrees with iteration, and the collection keeps working (and agreeing) under more load.
 */
public final class CollectionHunt {
    private CollectionHunt() {}

    /** Just enough of a collection or map to drive and check. */
    interface Target {
        void add(int e);

        void remove(int e);

        int size();

        /** Counts by iteration, the ground truth. */
        int counted();
    }

    static Target of(Collection<Integer> c) {
        return new Target() {
            public void add(int e) {
                c.add(e);
            }

            public void remove(int e) {
                c.remove(e);
            }

            public int size() {
                return c.size();
            }

            public int counted() {
                int n = 0;
                for (Iterator<Integer> it = c.iterator(); it.hasNext(); it.next()) {
                    n++;
                }
                return n;
            }
        };
    }

    static Target of(Map<Integer, Integer> m) {
        return new Target() {
            public void add(int e) {
                m.put(e, e);
            }

            public void remove(int e) {
                m.remove(e);
            }

            public int size() {
                return m.size();
            }

            public int counted() {
                int n = 0;
                for (Map.Entry<Integer, Integer> en : m.entrySet()) {
                    if (!en.getKey().equals(m.get(en.getKey()))) {
                        return -1; // Iterated, but not found by get: worse than a miscount.
                    }
                    n++;
                }
                return n;
            }
        };
    }

    static Supplier<Target> named(String name) {
        return switch (name) {
            case "ConcurrentHashMap" -> () -> of(new ConcurrentHashMap<>(2));
            case "ConcurrentSkipListMap" -> () -> of(new ConcurrentSkipListMap<>());
            case "ConcurrentSkipListSet" -> () -> of(new ConcurrentSkipListSet<>());
            case "ConcurrentLinkedQueue" -> () -> of(new ConcurrentLinkedQueue<>());
            case "ConcurrentLinkedDeque" -> () -> of(new ConcurrentLinkedDeque<>());
            case "LinkedBlockingQueue" -> () -> of(new LinkedBlockingQueue<>());
            case "LinkedBlockingDeque" -> () -> of(new LinkedBlockingDeque<>());
            case "ArrayBlockingQueue" -> () -> of(new ArrayBlockingQueue<>(1000));
            case "PriorityBlockingQueue" -> () -> of(new PriorityBlockingQueue<>(2));
            case "LinkedTransferQueue" -> () -> of(new LinkedTransferQueue<>());
            case "CopyOnWriteArrayList" -> () -> of(new CopyOnWriteArrayList<>());
            case "CopyOnWriteArraySet" -> () -> of(new CopyOnWriteArraySet<>());
            default -> throw new IllegalArgumentException(name);
        };
    }

    public static String scenario(String name) throws InterruptedException {
        Target t = named(name).get();
        int perThread = 12;
        Thread[] threads = new Thread[2];
        for (int w = 0; w < 2; w++) {
            int me = w;
            threads[w] = new Thread(() -> {
                for (int i = 0; i < perThread; i++) {
                    int e = me * perThread + i;
                    try {
                        t.add(e);
                    } catch (OutOfMemoryError oom) {
                        // Carry on.
                    }
                    if (i % 3 == 2) {
                        try {
                            t.remove(e - 1);
                        } catch (OutOfMemoryError oom) {
                            // Carry on.
                        }
                    }
                }
            }, "w" + w);
            threads[w].start();
        }
        for (Thread th : threads) {
            th.join();
        }
        String first = check(t, "after the faults");
        if (first != null) {
            return first;
        }
        for (int e = 1000; e < 1100; e++) {
            t.add(e);
        }
        for (int e = 1000; e < 1100; e += 2) {
            t.remove(e);
        }
        String second = check(t, "after more load");
        return second != null ? second : "consistent";
    }

    private static String check(Target t, String when) {
        int size = t.size();
        int counted = t.counted();
        return size == counted ? null : when + ": size()=" + size + " but iteration finds " + (counted < 0 ? "an entry get() can't" : counted);
    }
}
