package examples.jdk;

import java.util.concurrent.CountDownLatch;

/**
 * Publishing through an *real* java.util.concurrent object: a plain field written before
 * a real CountDownLatch counts down, and read after observing the latch's (non-blocking) state.
 * On a real JVM the latch's AQS state gives the observing thread a happens-before edge, so the
 * read must see the write. The sandbox cannot see into the real latch, so whether the model
 * gives the edge depends on {@code globalJdkFences}: without it the reader may see a stale
 * value (a false bug against whatever library was being tested); with it
 * the edge is over-approximated and the write is always seen.
 */
public final class JdkSyncPublish {
    // written by the setter thread, read by the observer: plain on purpose
    int published = 0;

    public static String scenario(String mode) throws Exception {
        JdkSyncPublish p = new JdkSyncPublish();
        CountDownLatch done = new CountDownLatch(1);
        Thread setter = new Thread(() -> {
            p.published = 42;          // plain store
            done.countDown();          // the real latch: on a JVM, an AQS happens-before edge
        }, "setter");
        setter.start();
        while (done.getCount() > 0) {  // observe the latch without parking on it
            Thread.yield();
        }
        return mode.equals("read") ? String.valueOf(p.published) : "waited";
    }

    public static void main(String[] args) throws Exception {
        System.out.println(scenario(args.length > 0 ? args[0] : "read"));
    }
}
