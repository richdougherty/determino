import java.util.concurrent.atomic.AtomicInteger;

/** A class of which there are versions. build.sh makes the others with sed. */
public class Kept extends Object {
    static int count = 7;
    static final AtomicInteger waiting = new AtomicInteger(), ended = new AtomicInteger();
    static volatile boolean goes;
    int own = 5;

    static String who() {
        return "old";
    }

    static String slow(Runnable r) {
        r.run();
        return "old, " + who();
    }

    static void waits() {
        waiting.incrementAndGet();
        while (!goes) {
            Thread.onSpinWait();
        }
        ended.incrementAndGet();
    }

    String it() {
        return "old " + own;
    }

    public String toString() {
        return secret() + count;
    }

    private String secret() {
        return "a secret of the old one's, ";
    }
}
