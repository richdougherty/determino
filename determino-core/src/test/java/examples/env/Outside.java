package examples.env;

import java.util.concurrent.CountDownLatch;
import java.util.stream.IntStream;

/** Programs that reach the JDK's concurrency where it runs outside the sandbox, each in its own way. */
public final class Outside {
    private Outside() {}

    /** A latch left outside: awaiting it would block the run's only running thread for real. */
    public static String latch() throws InterruptedException {
        CountDownLatch done = new CountDownLatch(1);
        Thread t = new Thread(done::countDown);
        t.start();
        done.await();
        return "done";
    }

    static int sum;

    /** A parallel stream: refused, as its work would go to the JDK's own pool threads. */
    public static String parallel() {
        IntStream.range(0, 64).parallel().forEach(i -> sum += i);
        return "sum=" + sum;
    }

    /** Host code that runs the program's lambda on a thread of its own, and waits for it for real. */
    public static String hostThread() throws InterruptedException {
        nz.rd.determino.HostThreads.runOnHostThread(() -> sum += 1);
        return "sum=" + sum;
    }

    /** The same on one of the threads of the host's common pool, whichever takes it. */
    public static String hostPool() throws InterruptedException {
        nz.rd.determino.HostThreads.runOnTheHostsPool(() -> sum += 1);
        return "sum=" + sum;
    }

    /** A real lock, taken through a monitor the JDK holds: here, a synchronized collection guarding guest code. */
    public static String wrapped() throws InterruptedException {
        java.util.List<Integer> list = java.util.Collections.synchronizedList(new java.util.ArrayList<>());
        Thread t = new Thread(() -> list.add(1));
        t.start();
        t.join();
        return "size=" + list.size();
    }

    static final class Box {
        int x;
    }

    /** A plain field handed over through the JDK's own ConcurrentHashMap, left outside: its put and get synchronise. */
    public static String handoff() throws InterruptedException {
        java.util.Map<String, Box> map = new java.util.concurrent.ConcurrentHashMap<>();
        int[] seen = new int[1];
        Thread reader = new Thread(() -> {
            Box b;
            while ((b = map.get("k")) == null) {
                Thread.onSpinWait();
            }
            seen[0] = b.x;
        });
        reader.start();
        Box b = new Box();
        b.x = 42;
        map.put("k", b);
        reader.join();
        return "x=" + seen[0];
    }
}
