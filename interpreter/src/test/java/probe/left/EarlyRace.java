package probe.left;

/**
 * One thread sets a property while another first uses a class of the JDK's whose initializer reads it: a race, and
 * a JVM gives either. (With the property set first: 2. Else the machine's processors less one: 3.)
 */
public class EarlyRace {
    static volatile int got;

    public static Object run() throws Exception {
        Thread sets = new Thread(() -> System.setProperty("java.util.concurrent.ForkJoinPool.common.parallelism", "2"));
        Thread uses = new Thread(() -> got = java.util.concurrent.ForkJoinPool.getCommonPoolParallelism());
        sets.start();
        uses.start();
        sets.join();
        uses.join();
        return got;
    }
}
