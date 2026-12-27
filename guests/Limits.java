import java.lang.ref.SoftReference;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.locks.ReentrantLock;

/** The ends of the stack and of the heap: what is thrown, from where, and what is so afterwards. For a heap of 8 MB. */
public class Limits {
    static int depth, finallys, calls;

    static void down() {
        try {
            depth++;
            next();
        } catch (IllegalStateException e) {
            depth = 0;
        }
    }

    static synchronized void next() {
        try {
            depth++;
            down();
        } catch (IllegalStateException e) {
            depth = 0;
        }
    }

    static void withFinally() {
        try {
            withFinally();
        } finally {
            finallys++;
            call();
        }
    }

    static void call() {
        calls++;
    }

    static void locks(ReentrantLock l) {
        l.lock();
        l.unlock();
        locks(l);
    }

    static void stack() {
        for (int i = 0; i < 2; i++) {
            try {
                down();
            } catch (StackOverflowError e) {
                StackTraceElement[] t = e.getStackTrace();
                e.addSuppressed(new Error());
                System.out.println(e + ", cause " + e.getCause() + ", suppressed " + e.getSuppressed().length + ", " + t.length + " from " + t[0] + " " + t[1] + ", holds " + Thread.holdsLock(Limits.class));
            }
        }
        try {
            withFinally();
        } catch (StackOverflowError e) {
            System.out.println("calls in finally that were lost, none or one: " + (finallys - calls <= 1));
        }
    }

    static Object[] list;

    static String fill() {
        list = null;
        try {
            while (true) {
                list = new Object[] {list, new byte[100_000]};
            }
        } catch (OutOfMemoryError e) {
            list = null;
            last = e;
            StackTraceElement[] t = e.getStackTrace();
            e.addSuppressed(new Error());
            return e + ", cause " + e.getCause() + ", suppressed " + e.getSuppressed().length + ", from " + (t.length == 0 ? "nowhere" : t[0].getMethodName());
        }
    }

    static OutOfMemoryError last;

    static void heap() {
        long most = Runtime.getRuntime().maxMemory();
        System.out.println("heap of 7 to 8 MB: " + (most > 7 << 20 && most <= 8 << 20));
        SoftReference<Object> soft = new SoftReference<>(new Object());
        for (int i = 0; i < 20; i++) {
            byte[] garbage = new byte[1 << 20];
        }
        for (int i = 0; i < 6; i++) {
            OutOfMemoryError before = last;
            System.out.println(fill() + ", the same again " + (before == last));
        }
        System.out.println("the soft reference has " + soft.get());
        for (int n : new int[] {Integer.MAX_VALUE, Integer.MAX_VALUE - 1, Integer.MAX_VALUE - 2, -1}) {
            try {
                Object o = new long[n];
            } catch (Throwable e) {
                System.out.println("long[" + n + "]: " + e);
            }
        }
        byte[] held = new byte[4 << 20];
        ArrayDeque<Object> d = new ArrayDeque<>();
        long n = 0;
        try {
            while (true) {
                d.add("");
                n++;
            }
        } catch (OutOfMemoryError e) {
            System.out.println("a deque with more than 10,000 elements: " + (n > 10_000) + ", at the end it has " + d.size());
        }
    }

    public static void main(String[] a) throws Exception {
        stack();
        Thread t = new Thread(Limits::down, "deep");
        t.setUncaughtExceptionHandler((who, e) -> System.out.println(who.getName() + " ended with " + e));
        t.start();
        t.join();
        ReentrantLock l = new ReentrantLock();
        try {
            locks(l);
        } catch (StackOverflowError e) {
            System.out.println(e.getMessage() + ", locked " + l.isLocked() + ", from " + e.getStackTrace()[0].getMethodName());
        }
        heap();
        t = new Thread(() -> fill2(), "full");
        t.start();
        t.join();
        System.out.println("full is " + t.getState());
    }

    static void fill2() {
        List<Object> all = new ArrayList<>();
        Thread.currentThread().setUncaughtExceptionHandler((who, e) -> {
            throw new IllegalStateException();
        });
        while (true) {
            all.add(new byte[100_000]);
        }
    }
}
