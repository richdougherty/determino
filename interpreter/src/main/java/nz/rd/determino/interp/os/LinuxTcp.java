package nz.rd.determino.interp.os;

/**
 * Loopback TCP as Linux has it, by the facts page linux-sockets.md (Linux 6.18, JDK 21; the kernel's code read in 6.8).
 *
 * <p>A reset is <b>told once</b> ("Writing after the peer has closed", from C): the first call after it, a read or a
 * write, is told "connection reset"; later writes are told "broken pipe" and later reads find the end. Where the
 * peer's end of stream came before the reset (as when java.net.Socket closes: it ends its output first), nothing is
 * told of a reset at all: writes are "broken pipe" from the first and reads find the end ("Closing", second bullet;
 * tcp_reset). That Java's Socket says "Connection reset" again at every read is the JDK's own doing, and is the
 * JDK's stepped code here.
 *
 * <p>Our reading: the words of a write that is the first to be told are the system's own for the error, "Connection
 * reset by peer"; the page has them from C and not from Java.
 */
public final class LinuxTcp extends Loopback {
    public LinuxTcp(int queueSize) {
        super(queueSize);
    }

    @Override
    protected int connectionsAListenerHolds(int backlog) {
        return backlog + 1; // "Connecting and accepting": a backlog of n lets n + 1 connect (sk_acceptq_is_full asks for more than n)
    }

    @Override
    protected String aConnectToAFullListener() {
        return null; // the same: no refusal, the connect waits
    }

    @Override
    protected String nobodyListens() {
        return "Connection refused";
    }

    @Override
    protected Refused aReadAfterAReset(After a) {
        return a.reset().endCameFirst() || a.toldBefore() ? null : new Refused("Connection reset", true);
    }

    @Override
    protected Refused aWriteAfterAReset(After a) {
        return new Refused(a.reset().endCameFirst() || a.toldBefore() ? "Broken pipe" : "Connection reset by peer");
    }

    @Override
    protected boolean anAbortDropsWhatHadArrived() {
        return false; // "Closing", linger 0 on loopback: all, then "Connection reset"
    }
}
