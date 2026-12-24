package examples.reuse;

/**
 * A class whose initialiser blocks, part way through, until another thread lets it go, and that other thread then
 * needs the class: it must wait for the initialiser to finish, not run it a second time. Run with the initialiser
 * treated as a JDK copy's (unstepped: no step of its own, no switching inside but when it blocks).
 */
public class UnsteppedInitWait {
    static final Object LOCK = new Object();
    static boolean ready;
    static int made;

    static class Slow {
        static int seen;

        static {
            made++;
            synchronized (LOCK) {
                while (!ready) {
                    try {
                        LOCK.wait();
                    } catch (InterruptedException e) {
                        throw new RuntimeException(e);
                    }
                }
            }
            seen = made;
        }

        static int touch() {
            return seen;
        }
    }

    public static void main(String[] args) throws InterruptedException {
        int[] got = new int[1];
        Thread b = new Thread(() -> {
            synchronized (LOCK) {
                ready = true;
                LOCK.notifyAll();
            }
            got[0] = Slow.touch();
        });
        b.start();
        int mine = Slow.touch();
        b.join();
        System.out.println("made " + made + " seen " + mine + " " + got[0]);
    }
}
