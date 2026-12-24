package examples.trace;

import java.util.logging.Logger;
import nz.rd.determino.Guest;

/**
 * A late close, in miniature: a pool of one connection; request A uses it while a canceller, on its
 * own thread, decides to close A's connection; if A has already released it and B has acquired it,
 * the late close hits B's connection. Annotated with Guest.note, logs through java.util.logging, and
 * {@link Conn#close} is a probe target. Prints "B ok" or "B FAILED: closed under it".
 */
public class LateClose {
    static final Logger LOG = Logger.getLogger("pool");

    static final class Conn {
        volatile boolean closed;

        void close() {
            closed = true;
        }
    }

    static final class Pool {
        private Conn idle = new Conn();

        synchronized Conn acquire(String who) throws InterruptedException {
            while (idle == null) {
                wait();
            }
            Conn c = idle;
            idle = null;
            Guest.note("acquired {} by {}", c, who);
            return c;
        }

        synchronized void release(Conn c, String who) {
            Guest.note("released {} by {}", c, who);
            if (!c.closed) {
                idle = c;
            } else {
                idle = new Conn();
                LOG.info("replaced a closed connection");
            }
            notifyAll();
        }
    }

    public static void main(String[] args) throws Exception {
        Pool pool = new Pool();
        Conn[] aConn = new Conn[1];
        boolean[] aDone = {false};
        Thread a = new Thread(() -> {
            try {
                Conn c = pool.acquire("A");
                synchronized (aConn) {
                    aConn[0] = c;
                }
                Thread.yield(); // waiting for the response
                // A's response arrives and completes
                synchronized (aConn) {
                    aDone[0] = true;
                }
                pool.release(c, "A");
            } catch (InterruptedException e) {
                throw new RuntimeException(e);
            }
        }, "A");
        Thread cancel = new Thread(() -> {
            // A's caller gives up: it looks at A's connection, decides to close it (the bug: it
            // doesn't check, at the moment of closing, that A still owns it)
            Conn c;
            boolean done;
            synchronized (aConn) {
                c = aConn[0];
                done = aDone[0];
            }
            if (c != null && !done) {
                Guest.note("cancel closes {} for {}", c, "A");
                try {
                    Thread.sleep(1); // the close is queued, and runs a little later
                } catch (InterruptedException e) {
                    return;
                }
                c.close();
            }
        }, "cancel");
        a.start();
        cancel.start();
        a.join();
        Conn b = pool.acquire("B");
        Thread.yield();
        cancel.join();
        if (b.closed) {
            LOG.warning("B's connection was closed under it");
            System.out.println("B FAILED: closed under it");
        } else {
            System.out.println("B ok");
        }
        pool.release(b, "B");
    }
}
