import java.util.concurrent.CountDownLatch;

/** Races and updates of two threads: one does harm, one doesn't, one can't come about the other way round. */
public class Tills {
    static int left = 10;
    static int statistics;
    static String name;
    static boolean told;
    static final CountDownLatch opened = new CountDownLatch(1);

    static synchronized int left() {
        return left;
    }

    static synchronized void setLeft(int n) {
        left = n;
    }

    public static void main(String[] args) throws Exception {
        Thread ann = new Thread(() -> {
            setLeft(left() - 1);
            name = "till";
            statistics = 1;
            told = true;
            opened.countDown();
        }, "ann");
        Thread bob = new Thread(() -> {
            setLeft(left() - 1);
            // Runs late enough to find the name in a plain run.
            String n = name;
            statistics = 1;
            System.out.println(n == null ? "no name" : n.length());
        }, "bob");
        ann.start();
        bob.start();
        ann.join();
        bob.join();
        System.out.println(left());
    }
}
