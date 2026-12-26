import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentSkipListMap;
import java.util.concurrent.FutureTask;
import java.util.concurrent.Semaphore;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.locks.ReentrantLock;
import java.util.concurrent.locks.ReentrantReadWriteLock;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.Supplier;

/**
 * Acts of the JDK, each between two looks at the clock, by which whoever drives finds it and lets one of its calls or
 * objects fail. Then a line says what was thrown and what was left behind.
 */
public class Deep {
    static class Counted {
        int nested;
        synchronized void method() { nested(); }
        void nested() { nested++; }
    }

    static class Fresh {
        static final List<String> LIST = new ArrayList<>();
        static { LIST.add("one"); three(); }
        static void three() { four(); }
        static void four() { LIST.add("two"); }
        static String use() { return LIST.toString(); }
    }

    static <T> void act(String name, Supplier<T> made, Consumer<T> act, Function<T, String> state) {
        T warm = made.get();
        act.accept(warm);
        state.apply(warm);
        T t = made.get();
        once(name, t, act, state);
    }

    static <T> void once(String name, T t, Consumer<T> act, Function<T, String> state) {
        Throwable e = null;
        System.nanoTime();
        try {
            act.accept(t);
        } catch (Throwable thrown) {
            e = thrown;
        }
        System.nanoTime();
        String said = e == null || e.getMessage() == null ? "" : " (" + e.getMessage().split(" ")[0] + ")";
        System.out.println(name + ": " + (e == null ? "done" : e.getClass().getSimpleName()) + said + ", " + state.apply(t));
    }

    static <M extends Map<String, Integer>> M filled(M m) {
        for (int i = 0; i < 12; i++) {
            m.put("k" + i, i);
        }
        return m;
    }

    static String map(Map<String, Integer> m) {
        int n = 0;
        for (String ignored : m.keySet()) {
            n++;
        }
        return "new key " + (m.get("new") == null ? "absent" : "present") + ", size " + m.size() + ", entries " + n;
    }

    static ArrayDeque<String> two() {
        ArrayDeque<String> d = new ArrayDeque<>(2);
        d.add("a");
        d.add("b");
        return d;
    }

    static CompletableFuture<?>[] futures() {
        CompletableFuture<String> f = new CompletableFuture<>();
        return new CompletableFuture<?>[] {f, f.thenApply(s -> s + "!")};
    }

    @SuppressWarnings("unchecked")
    public static void main(String[] a) throws Exception {
        // It looks at the clock, once.
        ThreadLocalRandom.current();
        System.out.println("begins");
        act("synchronized", Counted::new, Counted::method, c -> c.nested + (Thread.holdsLock(c) ? " held" : " free"));
        act("lock", ReentrantLock::new, ReentrantLock::lock, l -> l.isLocked() ? "locked" : "free");
        act("read lock", ReentrantReadWriteLock::new, l -> l.readLock().lock(), l -> l.getReadLockCount() + " readers");
        act("semaphore", () -> new Semaphore(1), Semaphore::acquireUninterruptibly, s -> s.availablePermits() + " permits");
        act("deque", Deep::two, d -> d.add("c"), d -> d.size() + " elements");
        act("hash map", () -> filled(new HashMap<>()), m -> m.put("new", 1), Deep::map);
        act("concurrent map", () -> filled(new ConcurrentHashMap<>()), m -> m.put("new", 1), Deep::map);
        act("skip list", () -> filled(new ConcurrentSkipListMap<>()), m -> m.put("new", 1), Deep::map);
        act("task", () -> new FutureTask<>(() -> "x"), FutureTask::run, t -> (t.isDone() ? "isn't new, " : "new, ")
                + (t.toString().contains("[Completed normally") ? "completed" : "not completed"));
        act("future", Deep::futures, f -> ((CompletableFuture<String>) f[0]).complete("x"),
                f -> f[0].isDone() + " and then " + f[1].isDone());
        Class.forName("Deep$Fresh", false, Deep.class.getClassLoader());
        once("initializer", "", s -> Fresh.use(), s -> {
            try {
                return Fresh.use();
            } catch (Throwable e) {
                return e.toString() + ", cause " + e.getCause();
            }
        });
    }
}
