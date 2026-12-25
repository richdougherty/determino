package probe.left;

import nz.rd.determino.guest.Search;

/** Two threads each ask for a new object's identity hash: the machine gives them by a counter, whoever comes first. */
public class HashOrder {
    static final class T extends Thread {
        int hash;

        @Override
        public void run() {
            hash = System.identityHashCode(this);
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
        return a.hash < b.hash ? "a's is less" : "b's is less";
    }
}
