package nz.rd.determino.internal.sandbox;

import java.lang.management.ManagementFactory;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.List;

/**
 * Rewriting's cost, for tuning the rewriter: {@link RewrittenBytesTest}'s classes (the examples, plain and with the
 * JDK's concurrency classes as surrogates, {@link RewrittenBytesTest#INSIDE}) rewritten each in a fresh
 * {@link Program}, round after round in one JVM. Prints each round's time and bytes allocated, the median of the
 * rounds after the warm-up, and a digest of everything written (bytes and site tables): a change that must not change
 * the output keeps the digest. Not a test; run with {@code scripts/rewrite-bench.sh}.
 *
 * <p>Arguments: rounds (default 8), warm-up rounds (default 3), mode: {@code alone} (each class in a fresh program, as
 * {@link RewrittenBytesTest} does: per-program caches miss), {@code together} (one program per rewriting, as a test's
 * program rewrites its classes), or {@code both} (default; reported separately).
 */
public final class RewriteBench {
    public static void main(String[] args) throws Exception {
        int rounds = args.length > 0 ? Integer.parseInt(args[0]) : 8;
        int warm = args.length > 1 ? Integer.parseInt(args[1]) : 3;
        String mode = args.length > 2 ? args[2] : "both";
        for (String m : mode.equals("both") ? List.of("alone", "together") : List.of(mode)) {
            bench(rounds, warm, m.equals("alone"));
        }
    }

    private static void bench(int rounds, int warm, boolean alone) throws Exception {
        List<String> plain = RewrittenBytesTest.examples();
        List<String> withJdk = new ArrayList<>(plain);
        RewrittenBytesTest.JDK.forEach(n -> withJdk.add(Program.SURROGATE.replace('/', '.') + n));
        var threads = (com.sun.management.ThreadMXBean) ManagementFactory.getThreadMXBean();
        long tid = Thread.currentThread().getId();
        long[] ms = new long[rounds];
        long[] kb = new long[rounds];
        long[] cpu = new long[rounds];
        String digest = null;
        for (int r = 0; r < warm + rounds; r++) {
            MessageDigest d = MessageDigest.getInstance("SHA-256");
            long a0 = threads.getThreadAllocatedBytes(tid);
            long t0 = System.nanoTime();
            long c0 = threads.getCurrentThreadCpuTime();
            once(d, Rewriting.NONE, plain, alone);
            once(d, RewrittenBytesTest.INSIDE, withJdk, alone);
            long t = (System.nanoTime() - t0) / 1_000_000;
            long c = (threads.getCurrentThreadCpuTime() - c0) / 1_000_000;
            long a = (threads.getThreadAllocatedBytes(tid) - a0) / 1024;
            String dg = HexFormat.of().formatHex(d.digest());
            if (digest != null && !digest.equals(dg)) {
                throw new AssertionError("rounds differ: " + digest + " " + dg);
            }
            digest = dg;
            System.out.printf("%s %s %d: %d ms, %d ms CPU, %d MB%n", alone ? "alone" : "together", r < warm ? "warm-up" : "round", r, t, c, a / 1024);
            if (r >= warm) {
                ms[r - warm] = t;
                kb[r - warm] = a;
                cpu[r - warm] = c;
            }
        }
        Arrays.sort(ms);
        Arrays.sort(kb);
        Arrays.sort(cpu);
        System.out.printf("%s: median %d ms (min %d), CPU %d ms (min %d), %d MB; %d + %d classes; digest %s%n",
                alone ? "alone" : "together",
                ms[rounds / 2],
                ms[0],
                cpu[rounds / 2], cpu[0], kb[rounds / 2] / 1024, plain.size(), withJdk.size(), digest);
    }

    private static void once(MessageDigest d, Rewriting rewriting, List<String> classes, boolean alone) {
        Program p = null;
        for (String name : classes) {
            if (alone || p == null) {
                p = new Program(RewriteBench.class.getClassLoader(), rewriting);
            }
            RewrittenBytesTest.add(d, d, p, name);
            if (alone) {
                RewrittenBytesTest.add(d, d, p.sites);
            }
        }
        if (!alone) {
            RewrittenBytesTest.add(d, d, p.sites);
        }
    }
}
