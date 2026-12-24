package bench;

import java.lang.management.ManagementFactory;
import java.util.Arrays;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.LockSupport;

import nz.rd.determino.Scenario;
import nz.rd.determino.run.Oracle;
import nz.rd.determino.run.Outcome;

/**
 * What a step costs in a long run, by how many threads wait beside the one that steps ({@code scripts/step-bench.sh}):
 * litmus searches are of short runs of few threads, and don't show a cost that grows with either. For each program,
 * CPU time and allocation per step, the median of several runs after warm-up. Not among {@code examples}, whose
 * rewritten bytes are pinned.
 */
public final class StepBench {
    static int plain, shared;
    static volatile boolean over;

    /** One thread reads and writes; {@code waiting} others are parked, half of them until a time. */
    public static void parked(int waiting, int rounds) throws InterruptedException {
        Thread[] threads = new Thread[waiting];
        for (int i = 0; i < waiting; i++) {
            boolean timed = i % 2 == 0;
            threads[i] = new Thread(() -> {
                while (!over) {
                    if (timed) {
                        LockSupport.parkNanos(TimeUnit.HOURS.toNanos(1));
                    } else {
                        LockSupport.park();
                    }
                }
            });
            threads[i].start();
        }
        for (int i = 0; i < rounds; i++) {
            plain = plain + shared;
            shared = i;
        }
        over = true;
        for (Thread t : threads) {
            LockSupport.unpark(t);
            t.join();
        }
    }

    /** As {@link #parked}, but the other threads have ended. */
    public static void ended(int threads, int rounds) throws InterruptedException {
        for (int i = 0; i < threads; i++) {
            Thread t = new Thread(() -> shared++);
            t.start();
            t.join();
        }
        parked(0, rounds);
    }

    /** {@code threads} threads, all able to step, each at its own work. */
    public static void busy(int threads, int rounds) throws InterruptedException {
        Thread[] all = new Thread[threads];
        for (int i = 0; i < threads; i++) {
            int[] mine = new int[1];
            all[i] = new Thread(() -> {
                for (int j = 0; j < rounds / threads; j++) {
                    mine[0] += shared;
                }
            });
            all[i].start();
        }
        for (Thread t : all) {
            t.join();
        }
    }

    private static long cpuNanos() {
        return ((com.sun.management.OperatingSystemMXBean) ManagementFactory.getOperatingSystemMXBean())
                .getProcessCpuTime();
    }

    private static long allocated() {
        var b = (com.sun.management.ThreadMXBean) ManagementFactory.getThreadMXBean();
        return Arrays.stream(b.getThreadAllocatedBytes(b.getAllThreadIds())).filter(n -> n > 0).sum();
    }

    /** {@code [rounds [repeats]]} */
    public static void main(String[] args) {
        int rounds = args.length > 0 ? Integer.parseInt(args[0]) : 20_000;
        int repeats = args.length > 1 ? Integer.parseInt(args[1]) : 25;
        Object[][] programs = {{"parked", 0}, {"parked", 30}, {"ended", 200}, {"busy", 30}};
        for (Object[] p : programs) {
            Scenario s = Scenario.of(StepBench.class, (String) p[0], p[1], rounds);
            long[] ns = new long[repeats], bytes = new long[repeats];
            long steps = 0;
            for (int i = -5; i < repeats; i++) {
                long cpu = cpuNanos(), alloc = allocated();
                Outcome o = s.run(Oracle.random(1, 0.001));
                if (o.kind() != Outcome.Kind.FINISHED) {
                    throw new IllegalStateException(p[0] + ": " + o);
                }
                steps = o.steps();
                if (i >= 0) {
                    ns[i] = (cpuNanos() - cpu) / steps;
                    bytes[i] = (allocated() - alloc) / steps;
                }
            }
            Arrays.sort(ns);
            Arrays.sort(bytes);
            System.out.printf("STEP %s %s steps=%d cpu-ns/step: least %d, median %d; bytes/step=%d%n",
                    p[0], p[1], steps, ns[0], ns[repeats / 2], bytes[repeats / 2]);
        }
    }
}
