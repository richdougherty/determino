package nz.rd.determino;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.List;
import nz.rd.determino.run.Oracle;
import nz.rd.determino.run.Outcome;
import org.junit.jupiter.api.Test;

/**
 * The stand-ins' contracts ({@code examples.jdk/SocketContracts}, {@code FileContracts}): what the JDK documents
 * for a closed, unconnected or timed-out socket, channel or file stream, each printed by the probe as a compact
 * verdict and pinned at what the run prints. The same probe on a JVM prints the same, except where a JDK class's
 * name appears in it and for one JDK quirk ({@code DatagramChannel.receive} on a channel the same thread closed
 * throws AsynchronousCloseException there, ClosedChannelException here: both say closed).
 */
class StandInContractTest {
    record Probe(String name, Class<?> program, String expected) {}

    static Probe probe(String name, Class<?> program, String expected) {
        return new Probe(name, program, expected);
    }

    static final List<Probe> PROBES = List.of(
            probe("socket.closed", examples.jdk.SocketContracts.class, "closed=!SocketException|!SocketException|0|true|again|!SocketException|!SocketException|!SocketException|!SocketException|null|null|null"),
            probe("socket.unconnected", examples.jdk.SocketContracts.class, "unconnected=!SocketException|!SocketException|0|null|-1|!SocketException|!SocketException|!SocketException|ok|!IllegalArgumentException|!IllegalArgumentException|!IllegalArgumentException|!IllegalArgumentException|0"),
            probe("socket.streams", examples.jdk.SocketContracts.class, "streams=a|true|2|-1|!SocketException|!SocketException|false|true|ok|!SocketException"),
            probe("serverSocket.closed", examples.jdk.SocketContracts.class, "closed=!SocketException|49152|true|ok|!SocketException|!SocketException|null"),
            probe("serverSocket.timeout", examples.jdk.SocketContracts.class, "timeout=!SocketTimeoutException@true|0"),
            probe("serverSocket.bad", examples.jdk.SocketContracts.class, "bad=!BindException|!IllegalArgumentException|!IllegalArgumentException|!IllegalArgumentException|!IllegalArgumentException|ServerSocket[addr=localhost/127.0.0.1,localport=49153]|ServerSocket[addr=localhost/127.0.0.1,localport=49154]"),
            probe("datagram.contract", examples.jdk.SocketContracts.class, "datagram=!SocketTimeoutException@true|!SocketException|!SocketException|!IllegalArgumentException|!SocketException|ok|ok|null"),
            probe("socketChannel.nonblocking", examples.jdk.SocketContracts.class, "nb=0|2|2|0|false|true"),
            probe("socket.edges", examples.jdk.SocketContracts.class, "edges=!IllegalArgumentException|!IllegalArgumentException|!IllegalArgumentException|true|-1|!SocketException|!SocketException|!UnsupportedAddressTypeException"),
            probe("channels.options", examples.jdk.SocketContracts.class, "options=!UnsupportedOperationException|!UnsupportedOperationException|!UnsupportedOperationException|!IllegalArgumentException|65536|false|12345|65536|true|!ClosedChannelException|!ClosedChannelException"),
            probe("socketChannel.unconnected", examples.jdk.SocketContracts.class, "unconnected=!NotYetConnectedException|!NotYetConnectedException|false|null|!NotYetConnectedException|!SocketException|!ConnectException|!ClosedChannelException|!ClosedChannelException|!ClosedChannelException"),
            probe("socketChannel.timeout", examples.jdk.SocketContracts.class, "timeout=!SocketTimeoutException@true"),
            probe("selector.contract", examples.jdk.SocketContracts.class, "selector=0@true|1|1|0|DeterminoSelector|closed|false|!ClosedSelectorException"),
            probe("selector.closed", examples.jdk.SocketContracts.class, "closed=false|!ClosedSelectorException|!ClosedSelectorException|again"),
            probe("serverSocketChannel.contract", examples.jdk.SocketContracts.class, "unbound=!NotYetBoundException|ServerSocket[unbound]|-1|ServerSocketChannel[listening 0]|true|!AlreadyBoundException|null|ServerSocketChannel[listening 0]|4096|ok|!ClosedChannelException|false"),
            probe("datagramChannel.contract", examples.jdk.SocketContracts.class, "dc=true|null|true|true|false|!ClosedChannelException"),
            probe("async.contract", examples.jdk.SocketContracts.class, "async=1|0|1|closed|!ExecutionException|!TimeoutException|!NotYetConnectedException|null"),
            probe("fileInputStream", examples.jdk.FileContracts.class, "fis=h|4|-1|ok|!IOException|!IOException|!IOException|!IOException|!FileNotFoundException|!NullPointerException|!NullPointerException"),
            probe("fileInputStream2", examples.jdk.FileContracts.class, "fis2=6|2|6|6|0"),
            probe("fileOutputStream", examples.jdk.FileContracts.class, "fos=x|!IOException|FileChannel|!FileNotFoundException|FileOutputStream|!NullPointerException"),
            probe("readOnly", examples.jdk.FileContracts.class, "readonly=wrote|1|wrote"),
            probe("buffered", examples.jdk.FileContracts.class, "buffered=0|12|1|true|2|ok|true|x|ok"),
            probe("raf", examples.jdk.FileContracts.class, "raf=2|2|-1|104|3|1|9|!EOFException|!IOException|!IOException|!FileNotFoundException|!IllegalArgumentException"),
            probe("rafClosed", examples.jdk.FileContracts.class, "rafClosed=!IOException|!IOException|!IOException|ok|!IOException|!IOException|!IOException|!IOException"),
            probe("fileChannel", examples.jdk.FileContracts.class, "fc=4|2|2|-1|2|12|1|5|!IllegalArgumentException"),
            probe("fileChannelClosed", examples.jdk.FileContracts.class, "fcClosed=false|!ClosedChannelException|!ClosedChannelException|!ClosedChannelException|ok|!ClosedChannelException|!ClosedChannelException|!ClosedChannelException|!ClosedChannelException"),
            probe("byteStreams", examples.jdk.FileContracts.class, "bytes=1|2|-1|1|2|false|0|true|ok|!NullPointerException"),
            probe("printStreams", examples.jdk.FileContracts.class, "print=line|1,234,567|3.14|true|nullxy|true|false|appended|!NullPointerException")
    );

    @Test
    void everyContractHolds() {
        for (Probe p : PROBES) {
            Outcome o = Scenario.main(p.program(), p.name())
                    .memoryModel(MemoryModel.X86_64)
                    .edition(Edition.E2026_12_TYPICAL)
                    .run(Oracle.usual());
            assertEquals(Outcome.Kind.FINISHED, o.kind(), p.name() + ": " + o);
            assertEquals(p.expected(), o.label(), p.name());
        }
    }

    @Test
    void aMethodReferenceToAnInheritedMethodOfAJdkCopyRuns() {
        // javac names AbstractInterruptibleChannel.close in {@code channel::close}; the stub the rewriter makes for
        // the reference used to call that class with the copy as receiver, a VerifyError.
        Outcome o = Scenario.main(examples.jdk.ChannelMethodReference.class).run(Oracle.usual());
        assertEquals(Outcome.Kind.FINISHED, o.kind(), o.toString());
        assertEquals("refs=false|false|true|ABC", o.label());
    }

    @Test
    void aMethodReferenceToADefaultMethodOnAClassReceiverRuns() {
        // c::isEmpty, c a class implementing CharSequence: the stub calls the receiver's type, a class, so the call
        // must be INVOKEVIRTUAL (INVOKEINTERFACE on a class is an IncompatibleClassChangeError).
        Outcome o = Scenario.main(examples.jdk.DefaultMethodReference.class).run(Oracle.usual());
        assertEquals(Outcome.Kind.FINISHED, o.kind(), o.toString());
        assertEquals("empty=false|false|true", o.label());
    }

    /**
     * A socket over a SocketImpl of the program's own, and the JVM's one factory of them: the run's network has no
     * place for either, so the run says so by name (before, a subclass's constructor didn't link).
     */
    @Test
    void aSocketImplOfTheProgramsOwnIsRefusedByName() {
        for (String what : List.of("socket", "server", "datagram", "factory")) {
            Outcome o = nz.rd.determino.Scenario.main(examples.jdk.SocketImpls.class, what).run(Oracle.usual());
            assertEquals(Outcome.Kind.UNSUPPORTED, o.kind(), what + ": " + o.label());
            org.junit.jupiter.api.Assertions.assertTrue(
                    o.detail().contains(what.equals("factory") ? "setSocketImplFactory" : "Impl of the program's own"),
                    what + ": " + o.detail());
        }
    }

    /**
     * The socket channels' options as the JDK 21 and 25 channels give them on Linux, printed by the same program on
     * a JVM (the expected lines here): supported, read back when never set, and set again. Before, the stand-ins
     * supported 6, 2 and 4 of the JDK's 13, 8 and 11, and refused the rest (IP_TOS, SO_REUSEPORT, jdk.net's
     * TCP_KEEPIDLE ...), and a server channel's SO_REUSEADDR read false where the JDK's is true.
     */
    @Test
    void theChannelsOptionsAreTheJdks() {
        Outcome o = nz.rd.determino.Scenario.main(examples.jdk.ChannelOptionTable.class).run(Oracle.usual());
        assertEquals(
                List.of(
                        "socket {IP_TOS=0, SO_INCOMING_NAPI_ID=0, SO_KEEPALIVE=false, SO_LINGER=-1, SO_RCVBUF=(host's), SO_REUSEADDR=false, SO_REUSEPORT=false, SO_SNDBUF=(host's), TCP_KEEPCOUNT=9, TCP_KEEPIDLE=7200, TCP_KEEPINTERVAL=75, TCP_NODELAY=false, TCP_QUICKACK=true}",
                        "server {SO_INCOMING_NAPI_ID=0, SO_RCVBUF=(host's), SO_REUSEADDR=true, SO_REUSEPORT=false, TCP_KEEPCOUNT=9, TCP_KEEPIDLE=7200, TCP_KEEPINTERVAL=75, TCP_QUICKACK=true}",
                        "datagram {IP_DONTFRAGMENT=false, IP_MULTICAST_IF=null, IP_MULTICAST_LOOP=true, IP_MULTICAST_TTL=1, IP_TOS=0, SO_BROADCAST=false, SO_INCOMING_NAPI_ID=0, SO_RCVBUF=(host's), SO_REUSEADDR=false, SO_REUSEPORT=false, SO_SNDBUF=(host's)}"),
                o.output(),
                o.label());
    }
}
