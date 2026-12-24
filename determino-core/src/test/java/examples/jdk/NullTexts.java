package examples.jdk;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

/** What a NullPointerException says for each kind of instruction that throws one, and each place its null can be from. */
public class NullTexts {
    static NullTexts nowhere;
    static int[] noInts;

    NullTexts next;
    int number;
    volatile long wide;
    int[] ints;
    Object[] objects;
    int[][] grid;
    boolean[] flags;
    String text;
    AtomicInteger atomic;
    Object lock;
    java.util.concurrent.ConcurrentHashMap<String, String> map;
    java.util.concurrent.locks.ReentrantLock held;
    java.util.concurrent.LinkedBlockingQueue<Object> queue;

    interface Thrower {
        Object run() throws Exception;
    }

    private static NullTexts none() {
        return null;
    }

    private int[] none(int a, String b) {
        return null;
    }

    int length() {
        return ints.length;
    }

    static int parameter(int[] given, int at) {
        return given[at];
    }

    static void say(List<String> said, String name, Thrower t) {
        try {
            t.run();
            said.add(name + ": nothing thrown");
        } catch (Exception e) {
            said.add(name + ": " + e.getMessage());
        }
    }

    public static String all() {
        List<String> said = new ArrayList<>();
        int i = 1;
        NullTexts on = new NullTexts();
        say(said, "field of a local", () -> { NullTexts a = null; return a.number; });
        say(said, "volatile field", () -> { NullTexts a = null; return a.wide; });
        say(said, "field of a field", () -> { NullTexts a = new NullTexts(); return a.next.number; });
        say(said, "field of a field of a field", () -> { NullTexts a = new NullTexts(); a.next = new NullTexts(); return a.next.next.number; });
        say(said, "field of a static", () -> nowhere.number);
        say(said, "field of a call", () -> none().number);
        say(said, "field written", () -> { NullTexts a = null; a.number = 1; return a; });
        say(said, "long written", () -> { NullTexts a = null; a.wide = 1; return a; });
        say(said, "field of a field written", () -> { NullTexts a = new NullTexts(); a.next.text = "x"; return a; });
        say(said, "field incremented", () -> { NullTexts a = null; return a.number++; });
        say(said, "element of a local", () -> { int[] a = null; return a[0]; });
        say(said, "element of a field", () -> on.ints[i]);
        say(said, "element of a static", () -> noInts[2]);
        say(said, "element of a call", () -> on.none(1, "b")[3]);
        say(said, "element of an element", () -> { int[][] g = new int[2][]; int k = 1; return g[k][k + 1]; });
        say(said, "element of an element of a field", () -> { NullTexts a = new NullTexts(); a.grid = new int[2][]; return a.grid[1][0]; });
        say(said, "object element", () -> on.objects[0]);
        say(said, "boolean element", () -> on.flags[0]);
        say(said, "field of an element", () -> { NullTexts[] a = new NullTexts[2]; return a[1].number; });
        say(said, "element written", () -> { int[] a = null; a[0] = 1; return a; });
        say(said, "object element written", () -> { on.objects[1] = "x"; return on; });
        say(said, "boolean element written", () -> { on.flags[1] = true; return on; });
        say(said, "element incremented", () -> { int[] a = null; return a[1]++; });
        say(said, "length", () -> on.ints.length);
        say(said, "length of this one's", () -> on.length());
        say(said, "call on a local", () -> { String s = null; return s.length(); });
        say(said, "call on a field", () -> on.text.length());
        say(said, "call on a field of a field", () -> on.next.text.length());
        say(said, "call on a static", () -> nowhere.length());
        say(said, "call on a call", () -> none().length());
        say(said, "call with arguments", () -> on.text.replace("a", "b"));
        say(said, "call on an element", () -> { Object[] a = new Object[2]; return a[1].toString(); });
        say(said, "hashCode", () -> on.lock.hashCode());
        say(said, "atomic", () -> on.atomic.incrementAndGet());
        say(said, "a JDK class", () -> on.map.get("a"));
        say(said, "a JDK lock", () -> { on.held.lock(); return 1; });
        say(said, "a JDK class as an argument", () -> on.queue.drainTo(on.queue));
        say(said, "a lock", () -> { synchronized (on.lock) { return 1; } });
        say(said, "a lock from a call", () -> { synchronized (none()) { return 1; } });
        say(said, "throw", () -> { RuntimeException e = null; throw e; });
        say(said, "unboxed", () -> { Integer n = null; int x = n; return x; });
        say(said, "null itself", () -> ((NullTexts) null).number);
        say(said, "either", () -> (on.number > 0 ? on : on.next).number);
        say(said, "parameter", () -> parameter(null, 3));
        say(said, "own", () -> { throw new NullPointerException(); });
        say(said, "a cast", () -> ((NullTexts) (Object) on.next).number);
        say(said, "wait", () -> { on.lock.wait(); return 1; });
        say(said, "getClass", () -> on.lock.getClass());
        return String.join("\n", said);
    }

    /** Two calls of a method on one line, on different nulls. */
    public static int twoOnALine() {
        NullTexts on = new NullTexts();
        return on.text.length() + nowhere.text.length();
    }

    /** Nobody catches it. */
    public static int uncaught() {
        return new NullTexts().text.length();
    }

    /** A task's, which the one who waits for it gets as a cause. */
    public static String ofATask() throws Exception {
        NullTexts on = new NullTexts();
        java.util.concurrent.FutureTask<Integer> task = new java.util.concurrent.FutureTask<>(() -> on.text.length());
        new Thread(task).start();
        try {
            return "" + task.get();
        } catch (java.util.concurrent.ExecutionException e) {
            return e.getCause().getMessage();
        }
    }
}
