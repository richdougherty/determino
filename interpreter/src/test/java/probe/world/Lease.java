package probe.world;

import nz.rd.determino.guest.Search;

/**
 * The paused lease holder. Ann takes a lease for ten seconds, checks that it is still hers, and works. Bob sleeps ten
 * seconds and takes the lease if it has run out. On a machine where a thread is never held up while time passes, Ann
 * has long finished; where Ann can be paused between her check and her work for as long as Bob sleeps (a world with
 * "timeouts": time passes though a thread could still go on), both are at work at once. The commonest fault of
 * leases in real systems, in one JVM.
 */
public class Lease {
    static final Object lease = new Object();
    static final Object work = new Object();
    static final long TEN_SECONDS = 10_000_000_000L;
    static int holder;
    static long expires;
    static int inside, most;

    static boolean take(int who) {
        synchronized (lease) {
            long now = System.nanoTime();
            if (holder == 0 || now >= expires) {
                holder = who;
                expires = now + TEN_SECONDS;
                return true;
            }
            return false;
        }
    }

    static boolean stillMine(int who) {
        synchronized (lease) {
            return holder == who && System.nanoTime() < expires;
        }
    }

    static void work() {
        synchronized (work) {
            inside++;
            most = Math.max(most, inside);
        }
        synchronized (work) {
            inside--;
        }
    }

    public static Object run() throws Exception {
        Thread ann = new Thread(() -> {
            if (take(1) && stillMine(1)) {
                work();
            }
        });
        Thread bob = new Thread(() -> {
            try {
                Thread.sleep(10_000);
            } catch (InterruptedException e) {
                return;
            }
            if (take(2)) {
                work();
            }
        });
        Search.from();
        ann.start();
        bob.start();
        ann.join();
        bob.join();
        Search.until();
        return most == 2 ? "both at work" : "one at a time";
    }
}
