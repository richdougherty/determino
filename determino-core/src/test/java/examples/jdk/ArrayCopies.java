package examples.jdk;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.List;
import java.util.PriorityQueue;
import java.util.Vector;
import java.util.function.Consumer;

/** Collections that copy an array inside while another thread uses its elements, with no lock: races. */
public class ArrayCopies {
    private static Object tried(Collection<Integer> c, Consumer<Collection<Integer>> first, Consumer<Collection<Integer>> second)
            throws InterruptedException {
        String[] thrown = {"", ""};
        Thread a = new Thread(() -> thrown[0] = trying(c, first), "a"), b = new Thread(() -> thrown[1] = trying(c, second), "b");
        a.start();
        b.start();
        a.join();
        b.join();
        return thrown[0] + "/" + thrown[1] + " " + Arrays.toString(c.toArray());
    }

    private static String trying(Collection<Integer> c, Consumer<Collection<Integer>> use) {
        try {
            use.accept(c);
            return "";
        } catch (RuntimeException e) {
            return e.getClass().getSimpleName();
        }
    }

    private static ArrayList<Integer> full() {
        return new ArrayList<>(List.of(3, 1, 2)); // Its array has no room: an add copies it.
    }

    public static String run(String which) throws InterruptedException {
        return "" + switch (which) {
            case "sort, add" -> tried(full(), c -> ((List<Integer>) c).sort(null), c -> c.add(0));
            case "set, add" -> tried(full(), c -> ((List<Integer>) c).set(1, 9), c -> c.add(0));
            case "set, remove" -> tried(full(), c -> ((List<Integer>) c).set(1, 9), c -> ((List<Integer>) c).remove(0));
            case "set, insert" -> tried(full(), c -> ((List<Integer>) c).set(2, 9), c -> ((List<Integer>) c).add(0, 0));
            case "set, addAll" -> tried(full(), c -> ((List<Integer>) c).set(0, 9), c -> c.addAll(List.of(5, 6)));
            case "set, toArray" -> {
                Object[][] got = new Object[1][];
                yield tried(full(), c -> ((List<Integer>) c).set(1, 9), c -> got[0] = c.toArray()) + Arrays.toString(got[0]);
            }
            case "set, a part removed" -> tried(full(), c -> ((List<Integer>) c).set(2, 9), c -> ((List<Integer>) c).subList(0, 1).clear());
            case "deque" -> tried(new ArrayDeque<>(List.of(3, 1, 2)), c -> ((ArrayDeque<Integer>) c).pollFirst(), c -> {
                for (int i = 0; i < 3; i++) {
                    c.add(i);
                }
            });
            case "heap" -> tried(new PriorityQueue<>(List.of(3, 1, 2)), Collection<Integer>::clear, c -> c.add(0));
            case "vector" -> {
                Vector<Integer> v = new Vector<>(List.of(3, 1, 2));
                yield tried(v, c -> v.set(1, 9), c -> v.remove(0));
            }
            default -> throw new IllegalArgumentException(which);
        };
    }
}
