package probe.left;

/**
 * A thread sets a property and then first uses a class of the JDK's whose initializer reads it. A JVM: always 2.
 * A search that initializes the JDK's classes before the first thread starts made the initializer read the property
 * before it was set, and answered 3 (the machine's processors less one), which no run has.
 */
public class EarlyReads {
    static int got;

    public static Object run() throws Exception {
        Thread t = new Thread(() -> {
            System.setProperty("java.util.concurrent.ForkJoinPool.common.parallelism", "2");
            got = java.util.concurrent.ForkJoinPool.getCommonPoolParallelism();
        });
        t.start();
        t.join();
        return got;
    }
}
