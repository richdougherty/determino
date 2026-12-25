package probe;

/**
 * A Thread whose run() is synchronized: it holds its own monitor while it runs, so it may wait on itself, and two
 * synchronized methods of one object exclude each other also when one is a thread's run and one is called by reflection.
 */
public class SyncRun {
    static class Waiter extends Thread {
        boolean told;
        String said = "";

        @Override
        public synchronized void run() {
            try {
                while (!told) {
                    wait();
                }
                said = "woken";
            } catch (InterruptedException | IllegalMonitorStateException e) {
                said = e.getClass().getSimpleName();
            }
        }

        synchronized void tell() {
            told = true;
            notifyAll();
        }

        public synchronized String holds() {
            return Thread.holdsLock(this) ? "held" : "not held";
        }
    }

    public static Object run() throws Exception {
        Waiter w = new Waiter();
        w.start();
        w.tell();
        w.join();
        Object byReflection = Waiter.class.getMethod("holds").invoke(w);
        return w.said + ", " + byReflection;
    }
}
