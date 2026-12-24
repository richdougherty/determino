package examples.net;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.ByteBuffer;
import java.nio.channels.ClosedByInterruptException;
import java.nio.channels.DatagramChannel;
import java.nio.channels.FileChannel;
import java.nio.channels.Selector;
import java.nio.channels.ServerSocketChannel;
import java.nio.channels.SocketChannel;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.concurrent.atomic.AtomicReference;

/** Thread.interrupt and blocking I/O, as the JDK has it: selectors wake, interruptible channels close, streams don't. */
public final class Interrupts {
    private Interrupts() {}

    @FunctionalInterface
    interface Blocking {
        String run() throws Exception;
    }

    /** Runs {@code body} on a thread, interrupts it, joins it: what it returned or threw. */
    private static String interrupted(Blocking body) throws InterruptedException {
        AtomicReference<String> out = new AtomicReference<>("never ended");
        Thread t = new Thread(() -> {
            try {
                out.set(body.run() + " status=" + Thread.currentThread().isInterrupted());
            } catch (Exception e) {
                out.set(e.getClass().getSimpleName() + " status=" + Thread.currentThread().isInterrupted());
            }
        }, "blocked");
        t.start();
        t.interrupt();
        t.join();
        return out.get();
    }

    /** A thread in {@code select()}: an interrupt wakes it, as a wakeup would, and its status stays set. */
    public static String select() throws Exception {
        try (Selector s = Selector.open()) {
            return interrupted(() -> "selected " + s.select());
        }
    }

    /** A blocking {@code SocketChannel.read} that nothing will ever answer: closed, ClosedByInterruptException. */
    public static String channelRead() throws Exception {
        try (ServerSocketChannel server = ServerSocketChannel.open().bind(new InetSocketAddress("localhost", 0));
                SocketChannel c = SocketChannel.open(server.getLocalAddress())) {
            SocketChannel accepted = server.accept();
            String r = interrupted(() -> "read " + c.read(ByteBuffer.allocate(1)));
            return r + " open=" + c.isOpen() + (accepted != null ? "" : "");
        }
    }

    /** A blocking accept, with no client coming. */
    public static String channelAccept() throws Exception {
        try (ServerSocketChannel server = ServerSocketChannel.open().bind(new InetSocketAddress("localhost", 0))) {
            String r = interrupted(() -> "accepted " + server.accept());
            return r + " open=" + server.isOpen();
        }
    }

    /** A blocking datagram receive, with nothing sent. */
    public static String datagramReceive() throws Exception {
        try (DatagramChannel d = DatagramChannel.open().bind(new InetSocketAddress(0))) {
            String r = interrupted(() -> "received " + d.receive(ByteBuffer.allocate(4)));
            return r + " open=" + d.isOpen();
        }
    }

    /** An operation begun with the status already set: closed at once, even a file's, which never waits. */
    public static String alreadySet() throws Exception {
        Path p = Path.of("/tmp/f");
        try (FileChannel f = FileChannel.open(p, StandardOpenOption.CREATE, StandardOpenOption.WRITE)) {
            Thread.currentThread().interrupt();
            String r;
            try {
                f.write(ByteBuffer.wrap(new byte[] {1}));
                r = "wrote";
            } catch (ClosedByInterruptException e) {
                r = "ClosedByInterruptException";
            }
            return r + " open=" + f.isOpen() + " status=" + Thread.interrupted();
        }
    }

    /** A classic socket's stream isn't interruptible: the reader keeps waiting until the socket closes. */
    public static String streamRead() throws Exception {
        try (ServerSocket server = new ServerSocket(0); Socket c = new Socket("localhost", server.getLocalPort());
                Socket accepted = server.accept()) {
            AtomicReference<String> out = new AtomicReference<>("never ended");
            Thread t = new Thread(() -> {
                try {
                    out.set("read " + c.getInputStream().read() + " status=" + Thread.currentThread().isInterrupted());
                } catch (IOException e) {
                    out.set(e.getClass().getSimpleName());
                }
            }, "reader");
            t.start();
            t.interrupt();
            t.join(100);
            String during = t.isAlive() ? "still reading" : "ended";
            accepted.getOutputStream().write(7);
            t.join();
            return during + ", then " + out.get();
        }
    }
}
