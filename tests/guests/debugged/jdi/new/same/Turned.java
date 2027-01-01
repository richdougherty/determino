import java.util.concurrent.CountDownLatch;

/** The program that {@link Turn} debugs: what a debugger can turn to another way. */
public class Turned {
    static class Part {
        int n = 1;
        String says(String what) { n += 10; return "now " + what + n; }
        static String kind() { return "new"; }
        String longer() { rests("in the old one"); return "new end"; }
    }

    static final Object LOCK = new Object();
    static final Object THROWN = new IllegalStateException();
    static int tries;

    static int asks(int n, String why) {
        n += 1;
        String s = why + n;
        return s.length();
    }

    static synchronized long locked(long a, int b) {
        tries++;
        return a * b;
    }

    static String inBlocks(Object o) {
        synchronized (o) {
            synchronized (LOCK) {
                tries++;
            }
            return "block";
        }
    }

    static void nothing() { tries++; }

    static int outer(int a) { return inner(a + 1) + 1; }

    static int inner(int a) { return a * 10; }

    static void rests(String why) { tries++; }

    static String free() throws InterruptedException {
        boolean[] is = new boolean[1];
        Thread t = new Thread(() -> { synchronized (LOCK) { synchronized (Turned.class) { is[0] = true; } } }, "asks");
        t.start();
        t.join(2000);
        return "free: " + is[0];
    }

    static void contends() throws Exception {
        CountDownLatch ready = new CountDownLatch(1);
        Thread t = new Thread(() -> { ready.countDown(); synchronized (LOCK) { tries++; } }, "worker");
        synchronized (LOCK) {
            t.start();
            ready.await();
            while (t.getState() != Thread.State.BLOCKED) Thread.sleep(1);
            rests("it waits for the lock");
        }
        t.join();
    }

    static void waits() throws Exception {
        rests("waits begin");
        synchronized (LOCK) { LOCK.wait(5); }
        Thread t = new Thread(() -> { synchronized (LOCK) { try { LOCK.wait(); } catch (InterruptedException e) { System.out.println("interrupted"); } } }, "waiter");
        t.start();
        while (t.getState() != Thread.State.WAITING) Thread.sleep(1);
        rests("one waits");
        synchronized (LOCK) { LOCK.notifyAll(); }
        t.join();
        Thread s = new Thread(() -> { try { Thread.sleep(1000000); } catch (InterruptedException e) { System.out.println("woken, " + Thread.currentThread().isInterrupted()); } }, "sleeper");
        s.start();
        while (s.getState() != Thread.State.TIMED_WAITING) Thread.sleep(1);
        rests("one sleeps");
        s.join();
    }

    public static void main(String[] args) throws Exception {
        Part part = new Part();
        System.out.println(part.says("part ") + Part.kind());
        nothing();
        asks(1, "one");
        System.out.println("asks " + asks(1, "one"));
        System.out.println("locked " + locked(5, 7));
        System.out.println(inBlocks(part) + " " + free());
        System.out.println("outer " + outer(1));
        System.out.println("asks " + asks(1, "two"));
        System.out.println("locked " + locked(5, 7));
        System.out.println(inBlocks(part) + " " + free());
        nothing();
        try {
            nothing();
        } catch (IllegalStateException e) {
            System.out.println("caught " + e.getMessage() + " at " + e.getStackTrace().length + " " + Thread.interrupted());
        }
        contends();
        waits();
        System.out.println(part.longer() + " " + part.says("part ") + Part.kind());
        rests("changed");
        System.out.println(part.longer() + " " + part.says("part ") + Part.kind() + " " + tries);
    }
}
