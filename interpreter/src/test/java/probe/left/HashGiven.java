package probe.left;

import nz.rd.determino.guest.Search;

/**
 * One thread asks for the identity hash of an object of its own and then of a shared one; the other only for the
 * shared one's, and may find it given. Hashes come from one counter: the shared object has the earlier one only if
 * the second thread asked before the first thread's first asking.
 */
public class HashGiven {
    static final Object SHARED = new Object();

    static final class A extends Thread {
        final Object own = new Object();
        int ownHash;
        int sharedHash;

        @Override
        public void run() {
            ownHash = System.identityHashCode(own);
            sharedHash = System.identityHashCode(SHARED);
        }
    }

    static final class B extends Thread {
        @Override
        public void run() {
            System.identityHashCode(SHARED);
        }
    }

    public static Object run() throws Exception {
        A a = new A();
        B b = new B();
        a.start();
        b.start();
        Search.from();
        a.join();
        b.join();
        Search.until();
        return a.ownHash < a.sharedHash ? "its own is less" : "the shared one's is less";
    }
}
