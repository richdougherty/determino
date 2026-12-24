package examples.jdk;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedList;
import java.util.Map;
import java.util.PriorityQueue;
import java.util.TreeMap;
import java.util.function.IntConsumer;

/**
 * The JDK's collections that aren't thread-safe, shared by two threads without a lock: each adds two entries of its
 * own. Outside the sandbox each call is one step, so nothing is ever lost; inside, an add can be.
 */
public final class RacyCollections {
    private RacyCollections() {}

    private static void both(IntConsumer add) throws InterruptedException {
        Thread a = new Thread(() -> {
            add.accept(0);
            add.accept(1);
        });
        Thread b = new Thread(() -> {
            add.accept(2);
            add.accept(3);
        });
        a.start();
        b.start();
        a.join();
        b.join();
    }

    public static String hashMap() throws InterruptedException {
        Map<Integer, Integer> m = new HashMap<>();
        both(i -> m.put(i, i));
        return "size=" + m.size();
    }

    public static String hashSet() throws InterruptedException {
        Collection<Integer> c = new HashSet<>();
        both(c::add);
        return "size=" + c.size();
    }

    public static String treeMap() throws InterruptedException {
        Map<Integer, Integer> m = new TreeMap<>();
        both(i -> m.put(i, i));
        return "size=" + m.size();
    }

    public static String arrayList() throws InterruptedException {
        Collection<Integer> c = new ArrayList<>();
        both(c::add);
        return "size=" + c.size();
    }

    public static String linkedList() throws InterruptedException {
        Collection<Integer> c = new LinkedList<>();
        both(c::add);
        return "size=" + c.size();
    }

    public static String arrayDeque() throws InterruptedException {
        Collection<Integer> c = new ArrayDeque<>();
        both(c::add);
        return "size=" + c.size();
    }

    public static String priorityQueue() throws InterruptedException {
        Collection<Integer> c = new PriorityQueue<>();
        both(c::add);
        return "size=" + c.size();
    }

    public static String stringBuilder() throws InterruptedException {
        StringBuilder sb = new StringBuilder();
        both(i -> sb.append((char) ('a' + i)));
        return "length=" + sb.length();
    }

    public static String dateFormat() throws InterruptedException {
        java.text.SimpleDateFormat f = new java.text.SimpleDateFormat("yyyy-MM-dd");
        String[] got = new String[4];
        both(i -> got[i] = f.format(new java.util.Date((i * 400L) * 86_400_000L)));
        return String.join(" ", got);
    }

    /** Ordinary single-threaded use of the same collections, through the JDK's own APIs: the same answer inside or out. */
    public static String everyday() {
        Map<String, Integer> m = new HashMap<>();
        for (String w : "the cat sat on the mat the end".split(" ")) {
            m.merge(w, 1, Integer::sum);
        }
        m.computeIfAbsent("dog", k -> 0);
        java.util.List<String> keys = new ArrayList<>(m.keySet());
        java.util.Collections.sort(keys);
        keys.sort(java.util.Comparator.reverseOrder());
        String sub = String.join(",", keys.subList(0, 3));
        TreeMap<String, Integer> sorted = new TreeMap<>(m);
        java.util.LinkedHashMap<Integer, Integer> lru = new java.util.LinkedHashMap<>(4, 0.75f, true) {
            @Override
            protected boolean removeEldestEntry(Map.Entry<Integer, Integer> e) {
                return size() > 2;
            }
        };
        for (int i = 0; i < 4; i++) {
            lru.put(i, i);
        }
        ArrayDeque<Integer> d = new ArrayDeque<>(java.util.List.of(3, 1, 2));
        PriorityQueue<Integer> q = new PriorityQueue<>(d);
        String cme;
        try {
            for (String k : keys) {
                keys.add(k);
            }
            cme = "none";
        } catch (java.util.ConcurrentModificationException e) {
            cme = "CME";
        }
        String streamed = sorted.entrySet().stream().filter(e -> e.getValue() > 1).map(Map.Entry::getKey)
                .collect(java.util.stream.Collectors.joining(","));
        return sub + " " + sorted.firstKey() + ".." + sorted.lastKey() + " " + streamed + " " + lru.keySet()
                + " " + q.peek() + " " + d.peekLast() + " " + cme + " " + java.util.List.copyOf(new HashSet<>(java.util.Set.of(1))).size()
                + " " + m.equals(java.util.Map.copyOf(m)) + " " + java.util.Arrays.toString(new ArrayList<>(java.util.List.of(1, 2)).toArray());
    }

    /** More of their API, and the JDK's code around them. */
    public static String everydayMore() {
        ArrayList<Integer> l = new ArrayList<>(java.util.List.of(5, 3, 8, 1));
        l.removeIf(x -> x == 8);
        l.replaceAll(x -> x * 2);
        java.util.Iterator<Integer> it = l.iterator();
        it.next();
        it.remove();
        java.util.ListIterator<Integer> li = l.listIterator();
        li.next();
        li.set(7);
        @SuppressWarnings("unchecked")
        ArrayList<Integer> copy = (ArrayList<Integer>) l.clone();
        java.util.List<Integer> sync = java.util.Collections.synchronizedList(new ArrayList<>(copy));
        sync.add(9);
        java.util.List<Integer> ro = java.util.Collections.unmodifiableList(l);
        Integer[] arr = l.toArray(new Integer[0]);
        ArrayList<Integer> collected = l.stream().map(x -> x + 1).collect(java.util.stream.Collectors.toCollection(ArrayList::new));
        java.util.Collections.addAll(collected, 100, 101);
        java.util.Collections.reverse(collected);
        java.util.Collections.shuffle(collected, new java.util.Random(1));
        java.util.Collections.sort(collected);
        TreeMap<String, Integer> t = new TreeMap<>(java.util.Comparator.reverseOrder());
        t.put("a", 1);
        t.put("b", 2);
        t.put("c", 3);
        HashMap<String, Integer> h = new HashMap<>(t);
        h.entrySet().removeIf(e -> e.getValue() == 2);
        h.replaceAll((k, v) -> v * 10);
        StringBuilder each = new StringBuilder();
        new TreeMap<>(h).forEach((k, v) -> each.append(k).append(v));
        java.util.TreeSet<String> ts = new java.util.TreeSet<>(t.descendingMap().keySet());
        java.util.LinkedHashSet<Integer> lhs = new java.util.LinkedHashSet<>(java.util.List.of(3, 1, 2));
        java.util.LinkedList<Integer> ll = new java.util.LinkedList<>(lhs);
        ll.addFirst(0);
        ll.removeLast();
        return l + " " + copy.equals(l) + " " + sync + " " + ro.size() + " " + arr.length + " " + collected + " "
                + t.headMap("b") + " " + each + " " + ts.first() + ts.last() + " " + lhs + " " + ll + " " + ll.hashCode()
                + " " + l.equals(java.util.List.of(7, 10)) + " " + java.util.List.of(7, 10).equals(l);
    }
}
