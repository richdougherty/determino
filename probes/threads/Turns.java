// flags: ; seconds: 120; arguments: start | unpark | before | yield | sleep | slices | buffer | late
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicIntegerArray;
import java.util.concurrent.locks.LockSupport;

/**
 * Which runnable thread does the system let run? The parts:
 * <ul>
 * <li>start: 8 threads started in turn; the order of their first statements
 * <li>unpark: 4 parked threads unparked in turn; the order in which they go on
 * <li>before: a thread unparks another, then writes; does the woken one go on before that write?
 * <li>yield: two threads that only yield; how often does the same one go on?
 * <li>sleep: sleep(5) and sleep(6) begun together, alone and beside 8 spinning threads; which ends first?
 * <li>slices: spinning threads (2, 6 and 12, or as many as the second argument says); how long each runs and waits
 * <li>buffer: x = 1; r1 = y against y = 1; r2 = x; how often are both 0?
 * <li>late: a timed park of 2 ms, alone and beside 8 spinning threads; how late does the thread run?
 * </ul>
 */
public class Turns {
    private static final int SPINNERS = 8;
    private static volatile boolean end;
    private static volatile int go;

    public static void main(String[] args) throws Exception {
        switch (args[0]) {
            case "start" -> start(3000);
            case "unpark" -> unpark(5000);
            case "before" -> before(5000);
            case "yield" -> yields(1000);
            case "sleep" -> {
                sleep(300, 0);
                sleep(300, SPINNERS);
            }
            case "slices" -> {
                for (int n : args.length > 1 ? new int[] {Integer.parseInt(args[1])} : new int[] {2, 6, 12}) {
                    slices(n, 2000);
                }
            }
            case "buffer" -> buffer(500);
            case "late" -> {
                late(500, 0);
                late(500, SPINNERS);
            }
            default -> throw new IllegalArgumentException(args[0]);
        }
    }

    private static void start(int rounds) throws Exception {
        Map<String, Integer> orders = new HashMap<>();
        for (int k = 0; k < rounds; k++) {
            int[] order = new int[8];
            AtomicInteger next = new AtomicInteger();
            Thread[] threads = new Thread[order.length];
            for (int i = 0; i < threads.length; i++) {
                int me = i;
                threads[i] = new Thread(() -> order[next.getAndIncrement()] = me);
            }
            for (Thread t : threads) {
                t.start();
            }
            for (Thread t : threads) {
                t.join();
            }
            orders.merge(Arrays.toString(order), 1, Integer::sum);
        }
        print("start", orders, rounds);
    }

    private static void unpark(int rounds) throws Exception {
        int n = 4;
        Map<String, Integer> orders = new HashMap<>();
        int[] order = new int[n];
        AtomicInteger next = new AtomicInteger();
        AtomicIntegerArray round = new AtomicIntegerArray(n);
        Thread[] threads = new Thread[n];
        for (int i = 0; i < n; i++) {
            int me = i;
            threads[i] = daemon(() -> {
                for (int k = 1; k <= rounds; k++) {
                    while (round.get(me) < k) {
                        LockSupport.park();
                    }
                    order[next.getAndIncrement()] = me;
                }
            });
        }
        for (int k = 1; k <= rounds; k++) {
            Thread.sleep(0, 200_000); // by then all are parked, nearly always
            next.set(0);
            for (int i = 0; i < n; i++) {
                round.set(i, k);
                LockSupport.unpark(threads[i]);
            }
            while (next.get() < n) {
                Thread.sleep(0, 50_000);
            }
            orders.merge(Arrays.toString(order), 1, Integer::sum);
        }
        print("unpark", orders, rounds);
    }

    private static volatile int round;
    private static volatile int written;
    private static volatile int saw;

    private static void before(int rounds) throws Exception {
        Thread woken = daemon(() -> {
            for (int k = 1; ; k++) {
                while (round < k) {
                    LockSupport.park();
                }
                saw = written == k ? 2 : 1;
            }
        });
        int first = 0;
        for (int k = 1; k <= rounds; k++) {
            Thread.sleep(0, 200_000);
            saw = 0;
            round = k;
            LockSupport.unpark(woken);
            written = k;
            while (saw == 0) {
                Thread.sleep(0, 50_000);
            }
            if (saw == 1) {
                first++;
            }
        }
        System.out.println("before: the woken thread was ahead of the waker's next statement in " + first + " of " + rounds);
    }

    private static volatile int last;

    private static void yields(int millis) throws Exception {
        long[] same = new long[2];
        long[] all = new long[2];
        Thread[] threads = new Thread[2];
        for (int i = 0; i < 2; i++) {
            int me = i;
            threads[i] = daemon(() -> {
                while (go == 0) {
                    Thread.onSpinWait();
                }
                while (!end) {
                    last = me;
                    Thread.yield();
                    all[me]++;
                    if (last == me) {
                        same[me]++;
                    }
                }
            });
        }
        go = 1;
        Thread.sleep(millis);
        end = true;
        for (Thread t : threads) {
            t.join();
        }
        System.out.println("yield: went on with nobody between in " + (same[0] + same[1]) + " of " + (all[0] + all[1]));
    }

    private static void sleep(int rounds, int spinners) throws Exception {
        spin(spinners);
        int turned = 0;
        long longest = 0;
        for (int k = 0; k < rounds; k++) {
            long[] woke = new long[2];
            CyclicBarrier both = new CyclicBarrier(2);
            Thread[] threads = new Thread[2];
            long began = System.nanoTime();
            for (int i = 0; i < 2; i++) {
                int me = i;
                threads[i] = daemon(() -> {
                    try {
                        both.await();
                        Thread.sleep(5 + me);
                    } catch (Exception e) {
                        throw new AssertionError(e);
                    }
                    woke[me] = System.nanoTime();
                });
            }
            for (Thread t : threads) {
                t.join();
            }
            if (woke[1] < woke[0]) {
                turned++;
            }
            longest = Math.max(longest, woke[0] - began);
        }
        end = true;
        System.out.println("sleep, " + spinners + " spinning: sleep(6) ended before sleep(5) in " + turned + " of " + rounds
                + "; the longest sleep(5) took " + longest / 1000 + " us");
    }

    /** Each thread reads the clock without end; between two reads more than 0.2 ms apart it hadn't run. */
    private static void slices(int n, int millis) throws Exception {
        List<Long> ran = Collections.synchronizedList(new ArrayList<>());
        List<Long> waited = Collections.synchronizedList(new ArrayList<>());
        CyclicBarrier all = new CyclicBarrier(n);
        Thread[] threads = new Thread[n];
        for (int i = 0; i < n; i++) {
            threads[i] = daemon(() -> {
                long[] runs = new long[100_000];
                long[] gaps = new long[runs.length];
                int count = 0;
                try {
                    all.await();
                } catch (Exception e) {
                    throw new AssertionError(e);
                }
                long began = System.nanoTime();
                long from = began;
                long previous = began;
                while (previous - began < millis * 1_000_000L) {
                    long now = System.nanoTime();
                    if (now - previous > 200_000 && count < runs.length) {
                        runs[count] = previous - from;
                        gaps[count++] = now - previous;
                        from = now;
                    }
                    previous = now;
                }
                for (int k = 0; k < count; k++) {
                    ran.add(runs[k] / 1000);
                    waited.add(gaps[k] / 1000);
                }
            });
        }
        for (Thread t : threads) {
            t.join();
        }
        System.out.println("slices, " + n + " threads: stopped " + ran.size() + " times; ran " + spread(ran) + "; waited " + spread(waited));
    }

    private static final class Cell {
        int x;
        long apart0, apart1, apart2, apart3, apart4, apart5, apart6, apart7;
        int y;
        int r1;
        int r2;
    }

    private static volatile Cell[] cells;
    private static volatile int done;

    private static void left(Cell c) {
        c.x = 1;
        c.r1 = c.y;
    }

    private static void right(Cell c) {
        c.y = 1;
        c.r2 = c.x;
    }

    private static void buffer(int rounds) throws Exception {
        int n = 20_000;
        daemon(() -> {
            for (int k = 1; k <= rounds; k++) {
                while (go < k) {
                    Thread.yield();
                }
                for (Cell c : cells) {
                    left(c);
                }
                done = k;
            }
        });
        long zeros = 0;
        long ones = 0;
        for (int k = 1; k <= rounds; k++) {
            Cell[] fresh = new Cell[n];
            for (int i = 0; i < n; i++) {
                fresh[i] = new Cell();
            }
            cells = fresh;
            go = k;
            if (k % 2 == 0) {
                Thread.yield();
            }
            for (Cell c : fresh) {
                right(c);
            }
            while (done < k) {
                Thread.yield();
            }
            for (Cell c : fresh) {
                zeros += c.r1 + c.r2 == 0 ? 1 : 0;
                ones += c.r1 + c.r2 == 2 ? 1 : 0;
            }
        }
        System.out.println("buffer: both 0 in " + zeros + ", both 1 in " + ones + " of " + (long) rounds * n);
    }

    private static void late(int rounds, int spinners) throws Exception {
        spin(spinners);
        List<Long> late = new ArrayList<>();
        for (int k = 0; k < rounds; k++) {
            long due = System.nanoTime() + 2_000_000;
            for (long left = 2_000_000; left > 0; left = due - System.nanoTime()) {
                LockSupport.parkNanos(left);
            }
            late.add((System.nanoTime() - due) / 1000);
        }
        end = true;
        System.out.println("late, " + spinners + " spinning: after 2 ms the thread ran late by " + spread(late));
    }

    private static void spin(int threads) {
        end = false;
        for (int i = 0; i < threads; i++) {
            daemon(() -> {
                while (!end) {
                    Thread.onSpinWait();
                }
            });
        }
    }

    private static Thread daemon(Runnable body) {
        Thread t = new Thread(body);
        t.setDaemon(true);
        t.start();
        return t;
    }

    private static String spread(List<Long> micros) {
        if (micros.isEmpty()) {
            return "-";
        }
        List<Long> s = micros.stream().sorted().toList();
        int n = s.size();
        return s.get(0) + " / " + s.get(n / 10) + " / " + s.get(n / 2) + " / " + s.get(n * 9 / 10) + " / " + s.get(n - 1)
                + " us (shortest, a tenth, half, nine tenths, longest)";
    }

    private static void print(String part, Map<String, Integer> orders, int rounds) {
        var most = orders.entrySet().stream().sorted((a, b) -> b.getValue() - a.getValue()).limit(6).toList();
        System.out.println(part + ": " + orders.size() + " orders in " + rounds + " rounds, most often " + most);
    }
}
