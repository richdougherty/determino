package nz.rd.determino.net;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.SocketException;
import java.net.SocketTimeoutException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import nz.rd.determino.net.FaultProxy.Direction;
import nz.rd.determino.net.FaultProxy.Framing;
import nz.rd.determino.net.FaultProxy.Verdict;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * {@link FaultProxy} in front of an echo server that speaks length-prefixed frames: each frame it reads (4-byte
 * length, then that many bytes) it writes back unchanged.
 */
@Tag("reproducer")
class FaultProxyTest {
    private ServerSocket echo;

    @BeforeEach
    void startEcho() throws IOException {
        echo = new ServerSocket(0, 50, InetAddress.getLoopbackAddress());
        Thread t = new Thread(() -> {
            while (!echo.isClosed()) {
                try {
                    Socket s = echo.accept();
                    Thread c = new Thread(() -> {
                        try (s; DataInputStream in = new DataInputStream(s.getInputStream());
                                DataOutputStream out = new DataOutputStream(s.getOutputStream())) {
                            for (;;) {
                                byte[] b = new byte[in.readInt()];
                                in.readFully(b);
                                out.writeInt(b.length);
                                out.write(b);
                                out.flush();
                            }
                        } catch (IOException e) {
                            // client gone
                        }
                    });
                    c.setDaemon(true);
                    c.start();
                } catch (IOException e) {
                    return;
                }
            }
        });
        t.setDaemon(true);
        t.start();
    }

    @AfterEach
    void stopEcho() throws IOException {
        echo.close();
    }

    private static Socket connect(FaultProxy p) throws IOException {
        Socket s = new Socket(InetAddress.getLoopbackAddress(), p.port());
        s.setSoTimeout(5000);
        return s;
    }

    private static void send(Socket s, String text) throws IOException {
        byte[] b = text.getBytes(StandardCharsets.UTF_8);
        DataOutputStream out = new DataOutputStream(s.getOutputStream());
        out.writeInt(b.length);
        out.write(b);
        out.flush();
    }

    private static String receive(Socket s) throws IOException {
        DataInputStream in = new DataInputStream(s.getInputStream());
        byte[] b = new byte[in.readInt()];
        in.readFully(b);
        return new String(b, StandardCharsets.UTF_8);
    }

    @Test
    void forwardsBothWaysAndCountsBytes() throws Exception {
        try (FaultProxy p = FaultProxy.start("127.0.0.1", echo.getLocalPort()); Socket s = connect(p)) {
            send(s, "hello");
            assertEquals("hello", receive(s));
            assertEquals(9, p.bytes(Direction.UP));
            assertEquals(9, p.bytes(Direction.DOWN));
            assertEquals(1, p.accepted());
        }
    }

    @Test
    void partitionHoldsBytesUntilHeal() throws Exception {
        try (FaultProxy p = FaultProxy.start("127.0.0.1", echo.getLocalPort()); Socket s = connect(p)) {
            send(s, "before");
            assertEquals("before", receive(s));
            p.partition(Direction.DOWN);
            send(s, "during");
            s.setSoTimeout(300);
            assertThrows(SocketTimeoutException.class, () -> receive(s));
            assertEquals(20, p.bytes(Direction.UP), "the request went up; only its answer is held");
            s.setSoTimeout(5000);
            p.heal();
            assertEquals("during", receive(s));
            assertEquals(List.of("connection 1 open", "partition [DOWN]", "heal"), p.log());
        }
    }

    /**
     * A partition that starts while the proxy's thread is already blocked in {@code read()} still holds what that
     * read returns.
     */
    @Test
    void partitionStartedDuringABlockedReadHoldsWhatItReads() throws Exception {
        try (FaultProxy p = FaultProxy.start("127.0.0.1", echo.getLocalPort()); Socket s = connect(p)) {
            send(s, "warm");
            assertEquals("warm", receive(s));
            Thread.sleep(100); // the proxy's UP thread is now blocked reading the client
            p.partition(Direction.UP);
            send(s, "late");
            Thread.sleep(300);
            assertEquals(8, p.bytes(Direction.UP), "nothing more went up during the partition");
            p.heal();
            assertEquals("late", receive(s));
        }
    }

    @Test
    void hookSeesEachFrameAndCanDropOne() throws Exception {
        List<String> seen = new CopyOnWriteArrayList<>();
        try (FaultProxy p = FaultProxy.start("127.0.0.1", echo.getLocalPort(), Framing.int32(6));
                Socket s = connect(p)) {
            p.onFrame(f -> {
                seen.add(f.direction() + " " + f.index() + " " + f.int32(0) + " "
                        + new String(f.header(), 4, f.header().length - 4, StandardCharsets.UTF_8));
                return f.direction() == Direction.UP && f.index() == 1 ? Verdict.DROP : Verdict.FORWARD;
            });
            send(s, "a");
            send(s, "dropped");
            send(s, "ccc");
            assertEquals("a", receive(s));
            assertEquals("ccc", receive(s));
            assertEquals(List.of("UP 0 1 a", "UP 1 7 dr", "UP 2 3 cc"),
                    seen.stream().filter(e -> e.startsWith("UP")).toList());
            assertEquals(List.of("DOWN 0 1 a", "DOWN 1 3 cc"),
                    seen.stream().filter(e -> e.startsWith("DOWN")).toList());
            assertEquals(1, p.dropped(Direction.UP));
        }
    }

    @Test
    void afterFrameRunsOnceTheFrameIsDelivered() throws Exception {
        CountDownLatch delivered = new CountDownLatch(1);
        try (FaultProxy p = FaultProxy.start("127.0.0.1", echo.getLocalPort(), Framing.int32(4));
                Socket s = connect(p)) {
            // Cut the client off the moment the first answer is delivered: the second answer waits.
            p.afterFrame(f -> {
                if (f.direction() == Direction.DOWN && f.index() == 0) {
                    p.partition(Direction.DOWN);
                    delivered.countDown();
                }
            });
            send(s, "one");
            send(s, "two");
            assertEquals("one", receive(s));
            assertTrue(delivered.await(5, TimeUnit.SECONDS));
            s.setSoTimeout(300);
            assertThrows(SocketTimeoutException.class, () -> receive(s));
            s.setSoTimeout(5000);
            p.heal();
            assertEquals("two", receive(s));
        }
    }

    @Test
    void dropAndResetClosesTheConnection() throws Exception {
        try (FaultProxy p = FaultProxy.start("127.0.0.1", echo.getLocalPort(), Framing.int32(4));
                Socket s = connect(p)) {
            p.onFrame(f -> f.direction() == Direction.DOWN ? Verdict.DROP_AND_RESET : Verdict.FORWARD);
            send(s, "x");
            assertThrows(IOException.class, () -> receive(s));
            assertTrue(p.log().contains("connection 1 DOWN frame 0 dropped, connection reset"), p.log().toString());
        }
    }

    @Test
    void resetAllEndsOpenConnectionsAndNewOnesStillWork() throws Exception {
        try (FaultProxy p = FaultProxy.start("127.0.0.1", echo.getLocalPort())) {
            Socket s = connect(p);
            send(s, "x");
            assertEquals("x", receive(s));
            p.resetAll();
            assertThrows(SocketException.class, () -> {
                for (int i = 0; i < 10; i++) {
                    send(s, "y");
                    receive(s);
                }
            });
            try (Socket s2 = connect(p)) {
                send(s2, "again");
                assertEquals("again", receive(s2));
            }
            assertEquals(2, p.accepted());
        }
    }

    @Test
    void delayHoldsEachChunk() throws Exception {
        try (FaultProxy p = FaultProxy.start("127.0.0.1", echo.getLocalPort()); Socket s = connect(p)) {
            p.delay(Direction.DOWN, Duration.ofMillis(200));
            long start = System.nanoTime();
            send(s, "slow");
            assertEquals("slow", receive(s));
            assertTrue(System.nanoTime() - start >= 190_000_000L);
        }
    }

    @Test
    void framingRejectsAHeaderShorterThanTheLength() {
        assertThrows(IllegalArgumentException.class, () -> new Framing(4, 2));
    }

    /** A proxy that can't listen where it was asked to leaves no socket open: the caller has nothing to close. */
    @Test
    void aProxyThatCannotListenLeavesNoSocketOpen() throws IOException {
        java.nio.file.Path open = java.nio.file.Path.of("/proc/self/fd");
        org.junit.jupiter.api.Assumptions.assumeTrue(java.nio.file.Files.isDirectory(open));
        java.net.InetSocketAddress taken =
                new java.net.InetSocketAddress(InetAddress.getLoopbackAddress(), echo.getLocalPort());
        int before = open.toFile().list().length;
        for (int i = 0; i < 300; i++) {
            assertThrows(java.net.BindException.class, () -> new FaultProxy(taken, taken, null));
        }
        int more = open.toFile().list().length - before;
        assertTrue(more < 100, more + " more files open after 300 proxies that never were");
    }

    /** A connection the proxy accepts just as it is closed is closed too, whichever comes first. */
    @Test
    void aConnectionAcceptedAsTheProxyClosesIsClosedToo() throws Exception {
        java.net.InetSocketAddress any = new java.net.InetSocketAddress(InetAddress.getLoopbackAddress(), 0);
        java.net.InetSocketAddress target =
                new java.net.InetSocketAddress(InetAddress.getLoopbackAddress(), echo.getLocalPort());
        for (int i = 0; i < 300; i++) {
            FaultProxy proxy = new FaultProxy(any, target, null);
            try (Socket client = new Socket(InetAddress.getLoopbackAddress(), proxy.port())) {
                java.util.concurrent.locks.LockSupport.parkNanos(i * 1_000L);
                proxy.close();
                client.setSoTimeout(5_000);
                try {
                    assertEquals(-1, client.getInputStream().read());
                } catch (SocketTimeoutException e) {
                    throw new AssertionError("still open 5 s after the proxy was closed (try " + i + ")", e);
                } catch (SocketException e) {
                    // Reset: closed before it was accepted.
                }
            }
        }
    }

    private static ServerSocket listen() throws IOException {
        return new ServerSocket(0, 50, InetAddress.getLoopbackAddress());
    }

    /** A FIN is a packet too: a server learned of a client's close through a partition, and could act on it. */
    @Test
    void aCloseWaitsForTheHealAsBytesDo() throws Exception {
        try (ServerSocket server = listen(); FaultProxy p = FaultProxy.start("127.0.0.1", server.getLocalPort())) {
            Socket client = connect(p);
            try (Socket s = server.accept()) {
                p.partition(Direction.UP);
                client.close();
                s.setSoTimeout(300);
                assertThrows(SocketTimeoutException.class, () -> s.getInputStream().read());
                p.heal();
                s.setSoTimeout(5000);
                assertEquals(-1, s.getInputStream().read());
            }
        }
    }

    /** A client that ends its request with a half-close (HTTP/1.0, netcat) still gets the reply. */
    @Test
    void aHalfCloseLeavesTheReplyItsWay() throws Exception {
        try (ServerSocket server = listen(); FaultProxy p = FaultProxy.start("127.0.0.1", server.getLocalPort());
                Socket client = connect(p); Socket s = server.accept()) {
            client.getOutputStream().write("request".getBytes(StandardCharsets.UTF_8));
            client.shutdownOutput();
            assertEquals("request", new String(s.getInputStream().readAllBytes(), StandardCharsets.UTF_8));
            Thread.sleep(100); // Time for a proxy that closes both ways to have done so.
            s.getOutputStream().write("reply".getBytes(StandardCharsets.UTF_8));
            s.close();
            assertEquals("reply", new String(client.getInputStream().readAllBytes(), StandardCharsets.UTF_8));
        }
    }

    /** A delay is a chunk's, as its javadoc says: with frames found, ten in a chunk once waited for eleven or more. */
    @Test
    void aDelayIsTheChunksNotEachFrames() throws Exception {
        try (FaultProxy p = FaultProxy.start("127.0.0.1", echo.getLocalPort(), Framing.int32(4)); Socket s = connect(p)) {
            p.delay(Direction.UP, Duration.ofMillis(300));
            java.io.ByteArrayOutputStream ten = new java.io.ByteArrayOutputStream();
            for (int i = 0; i < 10; i++) {
                ten.write(new byte[] {0, 0, 0, 1, 'x'});
            }
            long start = System.nanoTime();
            s.getOutputStream().write(ten.toByteArray());
            for (int i = 0; i < 10; i++) {
                assertEquals("x", receive(s));
            }
            long took = System.nanoTime() - start;
            assertTrue(took >= 290_000_000L && took < 2_000_000_000L, took / 1_000_000 + " ms");
        }
    }

    /** Closing the proxy ends what it held: it doesn't deliver it, as healing first did. */
    @Test
    void closingDeliversNothingThatWasHeld() throws Exception {
        for (int i = 0; i < 20; i++) {
            try (ServerSocket server = listen(); FaultProxy p = FaultProxy.start("127.0.0.1", server.getLocalPort());
                    Socket client = connect(p); Socket s = server.accept()) {
                s.setSoTimeout(5000);
                p.partition(Direction.UP);
                client.getOutputStream().write(1);
                Thread.sleep(20);
                p.close();
                int read;
                try {
                    read = s.getInputStream().read();
                } catch (SocketException e) {
                    read = -1;
                }
                assertEquals(-1, read);
            }
        }
    }

    @Test
    void aFrameHookWithNoFramingIsRefused() throws Exception {
        try (FaultProxy p = FaultProxy.start("127.0.0.1", echo.getLocalPort())) {
            assertThrows(IllegalStateException.class, () -> p.onFrame(f -> Verdict.DROP));
            assertThrows(IllegalStateException.class, () -> p.afterFrame(f -> {}));
            p.onFrame(null);
        }
    }
}
