package nz.rd.determino;

import examples.AccessLoops;
import java.lang.management.ManagementFactory;
import nz.rd.determino.run.Oracle;

/** What a run allocates for each access, in bytes, a line for each way to make one: {@link AccessCostTest}'s other JVM. */
final class AccessAllocation {
    private AccessAllocation() {}

    public static void main(String[] args) {
        for (String kind : args) {
            Scenario s = Scenario.of(AccessLoops.class, kind);
            long least = Long.MAX_VALUE;
            for (int i = 0; i < 4; i++) { // The first makes what later runs share.
                long before = allocated();
                String label = s.run(Oracle.usual()).label();
                least = Math.min(least, allocated() - before);
                if (!label.equals(String.valueOf(AccessLoops.TIMES))) {
                    throw new AssertionError(kind + ": " + label);
                }
            }
            System.out.println(kind + "=" + least / (2 * AccessLoops.TIMES));
        }
        Runtime.getRuntime().halt(0);
    }

    private static long allocated() {
        return ((com.sun.management.ThreadMXBean) ManagementFactory.getThreadMXBean()).getTotalThreadAllocatedBytes();
    }
}
