package examples.jdk;

import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import java.util.function.*;
import java.util.stream.*;

/**
 * Everyday ways to use a JDK object that is made for sharing: in each method one thread changes it twice while another looks
 * once, so what the other sees is 0, 1 or 2 changes. The two threads meet first, so neither's start is what lets them race.
 */
public class EverydaySharing {
    private static final Object LOCK = new Object();
    private static int turns;

    interface Change {
        void run() throws Exception;
    }

    interface Look {
        Object get() throws Exception;
    }

    private static void turn() {
        synchronized (LOCK) {
            turns++;
        }
    }

    private static String seen(Change first, Change second, Look look) throws Exception {
        Object[] seen = new Object[1];
        Thread changes = new Thread(() -> {
            turn();
            try {
                first.run();
                second.run();
            } catch (Exception e) {
                throw new IllegalStateException(e);
            }
        });
        Thread looks = new Thread(() -> {
            turn();
            try {
                seen[0] = look.get();
            } catch (Exception e) {
                seen[0] = e;
            }
        });
        changes.start();
        looks.start();
        changes.join();
        looks.join();
        return "" + seen[0];
    }

    public static String props() throws Exception {
        var p = new Properties();
        return seen(() -> p.setProperty("a", "1"), () -> p.setProperty("b", "1"), p::size);
    }

    public static String table() throws Exception {
        var p = new Hashtable<String, String>();
        return seen(() -> p.put("a", "1"), () -> p.put("b", "1"), p::size);
    }

    public static String vecIter() throws Exception {
        var p = new Vector<String>();
        return seen(() -> p.add("a"), () -> p.add("b"), () -> {
            int n = 0;
            for (String s : new ArrayList<>(p)) n++;
            return n;
        });
    }

    public static String forLoop() throws Exception {
        var q = new ConcurrentLinkedQueue<Integer>();
        return seen(() -> q.add(1), () -> q.add(2), () -> {
            int n = 0;
            for (int i : q) n++;
            return n;
        });
    }

    public static String stream() throws Exception {
        var q = new ConcurrentLinkedQueue<Integer>();
        return seen(() -> q.add(1), () -> q.add(2), () -> q.stream().count());
    }

    public static String streamSet() throws Exception {
        var q = ConcurrentHashMap.newKeySet();
        return seen(
                () -> q.add(1),
                () -> q.add(2),
                () -> q.stream().map(x -> x).toList().size());
    }

    public static String forEachMethod() throws Exception {
        var q = new ConcurrentLinkedQueue<Integer>();
        return seen(() -> q.add(1), () -> q.add(2), () -> {
            int[] n = {0};
            q.forEach(x -> n[0]++);
            return n[0];
        });
    }

    public static String mapForEach() throws Exception {
        var q = new ConcurrentHashMap<Integer, Integer>();
        return seen(() -> q.put(1, 1), () -> q.put(2, 2), () -> {
            int[] n = {0};
            q.forEach((k, v) -> n[0]++);
            return n[0];
        });
    }

    public static String entries() throws Exception {
        var q = new ConcurrentHashMap<Integer, Integer>();
        return seen(() -> q.put(1, 1), () -> q.put(2, 2), () -> {
            int n = 0;
            for (var e : q.entrySet()) n++;
            return n;
        });
    }

    public static String values() throws Exception {
        var q = new ConcurrentHashMap<Integer, Integer>();
        return seen(() -> q.put(1, 1), () -> q.put(2, 2), () -> new ArrayList<>(q.values()).size());
    }

    public static String viewRemove() throws Exception {
        var q = new ConcurrentHashMap<Integer, Integer>(Map.of(1, 1, 2, 2));
        return seen(() -> q.keySet().remove(1), () -> q.values().removeIf(v -> v == 2), () -> 2 - q.size());
    }

    public static String iterRemove() throws Exception {
        var q = new ConcurrentLinkedQueue<Integer>(List.of(1, 2));
        return seen(
                () -> {
                    var i = q.iterator();
                    i.next();
                    i.remove();
                },
                () -> {
                    var i = q.iterator();
                    i.next();
                    i.remove();
                },
                () -> 2 - q.size());
    }

    public static String entrySet() throws Exception {
        var q = new ConcurrentHashMap<Integer, Integer>(Map.of(1, 0));
        var e = q.entrySet().iterator().next();
        return seen(() -> e.setValue(1), () -> e.setValue(2), () -> q.get(1));
    }

    public static String addAll() throws Exception {
        var q = new ConcurrentLinkedQueue<Integer>();
        return seen(() -> List.of(1).forEach(q::add), () -> Collections.addAll(q, 2), () -> q.size());
    }

    public static String copyOf() throws Exception {
        var q = ConcurrentHashMap.<Integer>newKeySet();
        return seen(() -> q.add(1), () -> q.add(2), () -> Set.copyOf(q).size());
    }

    public static String listCopy() throws Exception {
        var q = new CopyOnWriteArrayList<Integer>();
        return seen(() -> q.add(1), () -> q.add(2), () -> List.copyOf(q).size());
    }

    public static String putAll() throws Exception {
        var q = new ConcurrentHashMap<Integer, Integer>();
        return seen(() -> q.put(1, 1), () -> q.put(2, 2), () -> {
            var h = new HashMap<Integer, Integer>();
            h.putAll(q);
            return h.size();
        });
    }

    public static String addAllFrom() throws Exception {
        var q = new ConcurrentLinkedQueue<Integer>();
        return seen(() -> q.add(1), () -> q.add(2), () -> {
            var h = new ArrayList<Integer>();
            h.addAll(q);
            return h.size();
        });
    }

    public static String toArray() throws Exception {
        var q = new LinkedBlockingDeque<Integer>();
        return seen(() -> q.push(1), () -> q.push(2), () -> q.toArray(new Integer[0]).length);
    }

    public static String drain() throws Exception {
        var q = new LinkedBlockingQueue<Integer>();
        return seen(() -> q.add(1), () -> q.add(2), () -> {
            var l = new ArrayList<Integer>();
            q.drainTo(l);
            return l.size();
        });
    }

    public static String chars() throws Exception {
        var q = new StringBuffer();
        return seen(() -> q.append('a'), () -> q.append('b'), () -> q.toString().length());
    }

    public static String charSeq() throws Exception {
        var q = new StringBuffer();
        return seen(() -> q.append('a'), () -> q.append('b'), () -> new StringBuilder(q).length());
    }

    public static String writer() throws Exception {
        var q = new java.io.StringWriter();
        return seen(() -> q.write("a"), () -> q.write("b"), () -> q.toString().length());
    }

    public static String bytesOut() throws Exception {
        var q = new java.io.ByteArrayOutputStream();
        return seen(() -> q.write(1), () -> q.write(2), q::size);
    }

    public static String adder() throws Exception {
        var q = new LongAdder();
        return seen(q::increment, q::increment, q::sum);
    }

    public static String accum() throws Exception {
        var q = new LongAccumulator(Long::sum, 0);
        return seen(() -> q.accumulate(1), () -> q.accumulate(1), q::intValue);
    }

    public static String sem() throws Exception {
        var q = new Semaphore(0);
        return seen(q::release, q::release, q::availablePermits);
    }

    public static String phaser() throws Exception {
        var q = new Phaser(1);
        return seen(q::arrive, q::arrive, q::getPhase);
    }

    public static String latch() throws Exception {
        var q = new CountDownLatch(2);
        return seen(q::countDown, q::countDown, () -> 2 - q.getCount());
    }

    public static String future() throws Exception {
        var q = new CompletableFuture<Integer>();
        var p = new CompletableFuture<Integer>();
        return seen(() -> q.complete(1), () -> p.complete(1), () -> (q.isDone() ? 1 : 0) + p.getNow(0));
    }

    public static String futureChain() throws Exception {
        var n = new AtomicInteger();
        var q = new CompletableFuture<Integer>();
        q.thenAccept(x -> n.incrementAndGet());
        return seen(() -> q.complete(1), n::incrementAndGet, () -> "" + n);
    }

    public static String task() throws Exception {
        var n = new AtomicInteger();
        var q = new FutureTask<>(() -> n.incrementAndGet());
        return seen(q::run, n::incrementAndGet, () -> (q.isDone() ? 1 : 0) + (n.get() == 2 ? 1 : 0));
    }

    public static String refList() throws Exception {
        var q = new AtomicReference<List<Integer>>(List.of());
        return seen(() -> q.set(List.of(1)), () -> q.updateAndGet(l -> List.of(1, 2)), () -> q.get()
                .size());
    }

    public static String stamped() throws Exception {
        var q = new AtomicStampedReference<>(1, 0);
        return seen(() -> q.attemptStamp(1, 1), () -> q.set(1, 2), q::getStamp);
    }

    public static String markable() throws Exception {
        var q = new AtomicMarkableReference<>(0, false);
        return seen(() -> q.set(1, true), () -> q.compareAndSet(1, 2, true, true), q::getReference);
    }

    public static String bits() throws Exception {
        var q = new AtomicIntegerArray(2);
        return seen(() -> q.set(0, 1), () -> q.set(1, 1), () -> q.get(0) + q.get(1));
    }

    public static String synchronizedMap() throws Exception {
        var q = Collections.synchronizedMap(new HashMap<Integer, Integer>());
        return seen(() -> q.put(1, 1), () -> q.put(2, 2), () -> {
            synchronized (q) {
                return q.keySet().size();
            }
        });
    }

    public static String synchronizedSet() throws Exception {
        var q = Collections.synchronizedSet(new LinkedHashSet<Integer>());
        return seen(() -> q.add(1), () -> q.add(2), () -> {
            synchronized (q) {
                int n = 0;
                for (int i : q) n++;
                return n;
            }
        });
    }

    public static String unmodifiableMap() throws Exception {
        var q = new ConcurrentSkipListMap<Integer, Integer>();
        var u = Collections.unmodifiableMap(q);
        return seen(() -> q.put(1, 1), () -> q.put(2, 2), u::size);
    }

    public static String unmodifiableList() throws Exception {
        var q = new CopyOnWriteArrayList<Integer>();
        var u = Collections.unmodifiableList(q);
        return seen(() -> q.add(1), () -> q.add(2), u::size);
    }

    public static String newSetFromMap() throws Exception {
        var q = Collections.newSetFromMap(new ConcurrentHashMap<Integer, Boolean>());
        return seen(() -> q.add(1), () -> q.add(2), q::size);
    }

    public static String tail() throws Exception {
        var q = new ConcurrentSkipListMap<Integer, Integer>();
        return seen(() -> q.tailMap(0).put(1, 1), () -> q.descendingMap().put(2, 2), () -> q.headMap(9)
                .size());
    }

    public static String asLifoQueue() throws Exception {
        var q = Collections.asLifoQueue(new ConcurrentLinkedDeque<Integer>());
        return seen(() -> q.add(1), () -> q.add(2), q::size);
    }

    public static String equal() throws Exception {
        var q = new CopyOnWriteArrayList<Integer>();
        return seen(
                () -> q.add(1),
                () -> q.add(2),
                () -> q.equals(List.of()) ? 0 : List.of(1).equals(q) ? 1 : 2);
    }

    public static String hash() throws Exception {
        var q = new CopyOnWriteArrayList<Integer>();
        return seen(() -> q.add(0), () -> q.add(0), () -> Objects.hashCode(q) == 1 ? 0 : Objects.hash(q) == 62 ? 1 : 2);
    }

    public static String join() throws Exception {
        var q = new CopyOnWriteArrayList<String>();
        return seen(() -> q.add("a"), () -> q.add("b"), () -> (String.join("", q)).length());
    }

    public static String collect() throws Exception {
        var q = new ConcurrentHashMap<Integer, Integer>();
        return seen(() -> q.merge(1, 1, Integer::sum), () -> q.merge(1, 1, Integer::sum), () -> q.values().stream()
                .mapToInt(i -> i)
                .sum());
    }

    public static String compute() throws Exception {
        var q = new ConcurrentHashMap<Integer, List<Integer>>();
        return seen(
                () -> q.computeIfAbsent(1, k -> new CopyOnWriteArrayList<>()).add(1),
                () -> q.computeIfAbsent(1, k -> new CopyOnWriteArrayList<>()).add(1),
                () -> q.getOrDefault(1, List.of()).size());
    }

    public static String supplier() throws Exception {
        var q = new AtomicInteger();
        IntSupplier s = q::get;
        return seen(() -> q.getAndIncrement(), () -> q.getAndIncrement(), s::getAsInt);
    }

    public static String iterate() throws Exception {
        var q = new AtomicInteger();
        return seen(q::incrementAndGet, q::incrementAndGet, () -> IntStream.generate(q::get)
                .limit(1)
                .sum());
    }

    public static String optional() throws Exception {
        var q = new ConcurrentLinkedQueue<Integer>();
        return seen(() -> Optional.of(1).ifPresent(q::add), () -> Stream.of(2).forEach(q::add), q::size);
    }

    public static String addAllOfAnother() throws Exception {
        var q = new ConcurrentLinkedQueue<Integer>();
        return seen(() -> q.addAll(List.of(1)), () -> q.addAll(new ArrayDeque<>(List.of(2))), () -> new TreeSet<>(q)
                .size());
    }
}
