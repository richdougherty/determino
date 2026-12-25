package probe.left;

import nz.rd.determino.guest.Search;

/**
 * Two classes whose initializers use each other, first used by a thread each: with both initializers begun, each
 * thread waits for the other for ever. As InitDeadlock, but with no access of an initializer before it uses the other class.
 */
public class InitDeadlockAtOnce {
    static final class A {
        static int begun;
        static int v;

        static {
            v = B.begun + 1;
        }
    }

    static final class B {
        static int begun;
        static int v;

        static {
            v = A.begun + 1;
        }
    }

    public static Object run() throws Exception {
        Thread a = new Thread() {
            @Override
            public void run() {
                int v = A.v;
            }
        };
        Thread b = new Thread() {
            @Override
            public void run() {
                int v = B.v;
            }
        };
        a.start();
        b.start();
        Search.from();
        a.join();
        b.join();
        Search.until();
        return "ended";
    }
}
