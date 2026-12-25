package probe.left;

import nz.rd.determino.guest.Search;

/** Two threads each read the clock: either may be the first to. */
public class ClockOrder {
    static final class T extends Thread {
        long at;

        @Override
        public void run() {
            at = System.nanoTime();
        }
    }

    public static Object run() throws Exception {
        T a = new T();
        T b = new T();
        a.start();
        b.start();
        Search.from();
        a.join();
        b.join();
        Search.until();
        return a.at < b.at ? "a first" : a.at > b.at ? "b first" : "at once";
    }
}
