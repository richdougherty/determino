package nz.rd.determino.interp.os;

/**
 * Loopback TCP as macOS has it, by the facts page mac-windows.md, section 2 (macOS 26.7, JDK 21 and 25).
 *
 * <p>After a reset every read is told "Connection reset" once the bytes that came before are read, also where the
 * peer's end of stream came first (rows "peer closes with a byte of ours unread", "CloseChannel" and "a read after
 * those failed writes"); a write is told "Broken pipe" from the first (rows "writes after the peer closed").
 *
 * <p>Left out: read at once and not 300 ms later, the reader got the reset or the end, either (first row). Here it is
 * always the reset.
 */
public final class MacTcp extends Loopback {
    public MacTcp(int queueSize) {
        super(queueSize);
    }

    @Override
    protected int connectionsAListenerHolds(int backlog) {
        return backlog; // row "backlog n": n connect
    }

    @Override
    protected String aConnectToAFullListener() {
        return null; // row "connects beyond it": wait for their timeout
    }

    @Override
    protected String nobodyListens() {
        return "Connection refused";
    }

    @Override
    protected Refused aReadAfterAReset(After a) {
        return new Refused("Connection reset", true);
    }

    @Override
    protected Refused aWriteAfterAReset(After a) {
        return new Refused("Broken pipe");
    }

    @Override
    protected boolean anAbortDropsWhatHadArrived() {
        return false; // row "closed with linger 0": the same as Linux
    }
}
