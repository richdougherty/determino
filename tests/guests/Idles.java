/** Does its work, by an interface, and then nothing; but another thread looks round every minute. */
public class Idles {
    interface Work {
        int does(int n);
    }

    static class Doubles implements Work {
        @Override
        public int does(int n) { return 2 * n; }
    }

    /** What it does it has from the class above. */
    static class DoublesToo extends Doubles {}

    static int rounds;

    public static void main(String[] args) throws InterruptedException {
        new Thread(() -> {
            try {
                while (true) {
                    Thread.sleep(60_000);
                    rounds++;
                }
            } catch (InterruptedException e) {
                throw new IllegalStateException(e);
            }
        }, "looks round").start();
        Work work = new DoublesToo();
        System.out.println(work.does(2));
        Object lock = new Object();
        synchronized (lock) {
            while (true) lock.wait();
        }
    }
}
