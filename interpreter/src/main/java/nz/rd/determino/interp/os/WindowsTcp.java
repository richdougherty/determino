package nz.rd.determino.interp.os;

/**
 * Loopback TCP as Windows has it, by the facts page mac-windows.md, section 2 (Windows 11, Microsoft's JDK 21 and 25).
 *
 * <p>A close that leaves bytes unread looks to the peer's reads like an orderly end (rows "peer closes with a byte of
 * ours unread" and "CloseChannel"), but its writes fail from the first with Windows' own words, and a read after a
 * failed write is told the same (rows "writes after the peer closed", "a read after those failed writes"). A close
 * with linger 0 takes away what had arrived and was not read, and reads are told "Connection reset" (rows "closed
 * with linger 0", "reset before accept"). A listener holds as many connections as its backlog says, and a connect
 * beyond them is refused at once (rows "backlog n", "connects beyond it").
 *
 * <p>Our reading: a write after a close with linger 0 is told the same words as after any other reset (no row has it).
 */
public final class WindowsTcp extends Loopback {
    private static final String ABORTED = "An established connection was aborted by the software in your host machine";

    public WindowsTcp(int queueSize) {
        super(queueSize);
    }

    @Override
    protected int connectionsAListenerHolds(int backlog) {
        return backlog;
    }

    @Override
    protected String aConnectToAFullListener() {
        return "Connection refused: getsockopt";
    }

    @Override
    protected String nobodyListens() {
        return "Connection refused: connect";
    }

    @Override
    protected Refused aReadAfterAReset(After a) {
        if (a.reset().aborted()) {
            return new Refused("Connection reset", true);
        }
        return a.aWriteFailed() ? new Refused(ABORTED) : null;
    }

    @Override
    protected Refused aWriteAfterAReset(After a) {
        return new Refused(ABORTED);
    }

    @Override
    protected boolean anAbortDropsWhatHadArrived() {
        return true;
    }
}
