package nz.rd.determino.interp.os;

/**
 * What a JVM asks of an operating system's network: stream sockets by descriptor. An implementation is one network
 * with its own rules ({@link Loopback} is the one there is, as each system has it); the natives only pass calls to it.
 */
public interface Network {
    /** Every socket, what is in flight, and the numbers to be given out next. */
    void state(nz.rd.determino.interp.Digest d);

    /** An operation the network refuses; the message is what a program would be told. */
    final class Refused extends Exception {
        /** The system's "connection reset" to a read: the one refusal the JDK's socket classes remember, and say again at every later read. */
        public final boolean connectionReset;

        public Refused(String message) {
            this(message, false);
        }

        public Refused(String message, boolean connectionReset) {
            super(message);
            this.connectionReset = connectionReset;
        }
    }

    /** The place of what every new socket, port and connection takes from: the next free number. */
    int NUMBERS = 0;

    /** What an operation on this descriptor touches, as a number: two operations with different numbers don't affect each other, except through {@link #NUMBERS}. */
    int place(int fd);

    /** A new socket: its descriptor. */
    int open();

    void bind(int fd, int port) throws Refused;

    /** Listens, holding as many connections for accept as the system makes of {@code backlog}. */
    void listen(int fd, int backlog) throws Refused;

    int portOf(int fd);

    boolean listens(int fd);

    /** False once it is closed. */
    boolean isOpen(int fd);

    int localPort(int fd) throws Refused;

    int peerPort(int fd) throws Refused;

    /** Whether a connect to the port would be answered now, with a connection or a refusal; if not, it waits. */
    boolean canConnect(int port);

    void connect(int fd, int port) throws Refused;

    boolean canAccept(int fd) throws Refused;

    /** The descriptor of the next completed connection; {@link #canAccept} first. */
    int accept(int fd) throws Refused;

    /** How many bytes a read could take now: 0 if it must wait, -1 at the end of the stream. */
    int readable(int fd) throws Refused;

    boolean readReady(int fd);

    boolean acceptReady(int fd);

    /** Takes {@code n} bytes, at most {@link #readable}. */
    byte[] read(int fd, int n) throws Refused;

    /** Queues the bytes for the peer, at most {@link #writable} of them. */
    void write(int fd, byte[] b) throws Refused;

    void shutdownOutput(int fd) throws Refused;

    void shutdownInput(int fd) throws Refused;

    void close(int fd);

    /** SO_LINGER, in seconds; -1 turns it off. With 0 a close is a reset. */
    void setLinger(int fd, int seconds) throws Refused;

    int linger(int fd) throws Refused;

    /** Remembers an option that has no effect here, for a program that asks for it again. */
    void setOption(int fd, String option, int value) throws Refused;

    /** The value an option was last given, or null. */
    Integer option(int fd, String option) throws Refused;

    /** How many bytes a write could put in the peer's queue now: 0 if it must wait for the peer to read. */
    int writable(int fd) throws Refused;

    /** Whether a writer would not wait. */
    boolean writeReady(int fd);

    /** Whether calls on the descriptor wait (the default) or come back at once with nothing done. */
    boolean waits(int fd);

    void setWaits(int fd, boolean waits);

    /** Whether the name is one of this host's own (the only host there is). */
    boolean knows(String hostName);

    /** How many connections there are that could be reset. */
    int connections();

    /** The {@code which}th connection (from 0) is reset. */
    void reset(int which);

    /** How much has been read from the open connections, as one number. */
    long taken();
}
