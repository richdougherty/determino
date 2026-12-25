package probe.left;

import nz.rd.determino.guest.Search;

/** Two threads use a class for the first time: either may be the one that runs its initializer. */
public class InitBy {
    static final class T extends Thread {
        final int number;
        int seen;

        T(int number) {
            this.number = number;
        }

        @Override
        public void run() {
            seen = Lazy.by;
        }
    }

    static final class Lazy {
        static final int by = ((T) Thread.currentThread()).number;
    }

    public static Object run() throws Exception {
        T a = new T(1);
        T b = new T(2);
        a.start();
        b.start();
        Search.from();
        a.join();
        b.join();
        Search.until();
        return a.seen + "," + b.seen;
    }
}
