package examples.machine;

/**
 * Which lambda main makes depends on the schedule: one if the thread has run, another if it hasn't. In a search the
 * runs share their classes, so a later run can make its lambda after an earlier run made the other: its name must
 * not depend on that.
 */
public class LambdaOnOneBranch {
    static volatile boolean ran;

    public static void main(String[] args) throws Exception {
        Thread t = new Thread(() -> ran = true);
        t.start();
        boolean seen = ran;
        Runnable r;
        if (seen) {
            r = () -> {};
        } else {
            r = () -> {};
        }
        System.out.println("ran=" + seen + " " + r.getClass().getName());
        t.join();
    }
}
