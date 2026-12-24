package examples.net;

import java.net.InetSocketAddress;
import java.nio.ByteBuffer;
import java.nio.channels.AsynchronousChannelGroup;
import java.nio.channels.AsynchronousCloseException;
import java.nio.channels.AsynchronousFileChannel;
import java.nio.channels.AsynchronousServerSocketChannel;
import java.nio.channels.AsynchronousSocketChannel;
import java.nio.channels.CompletionHandler;
import java.nio.channels.InterruptedByTimeoutException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

/**
 * The JDK's asynchronous channels in a run: an echo server written with completion handlers, a client written with
 * futures; a read that times out, an accept the channel's close ends; a file read and written at positions.
 */
public final class AsyncChannels {
    private AsyncChannels() {}

    /**
     * Echoes, upper-cased, what each connection sends; handlers re-arm the accept and each read. {@code naive}: takes
     * one write's completion for the whole reply, though a write may complete having taken only part of it.
     */
    static AsynchronousServerSocketChannel echoServer(AsynchronousChannelGroup group, StringBuilder log, boolean naive) throws Exception {
        AsynchronousServerSocketChannel server = AsynchronousServerSocketChannel.open(group).bind(new InetSocketAddress(0));
        server.accept(null, new CompletionHandler<AsynchronousSocketChannel, Void>() {
            @Override
            public void completed(AsynchronousSocketChannel c, Void a) {
                server.accept(null, this);
                ByteBuffer buf = ByteBuffer.allocate(64);
                c.read(buf, buf, new CompletionHandler<Integer, ByteBuffer>() {
                    @Override
                    public void completed(Integer n, ByteBuffer b) {
                        if (n < 0) {
                            close(c);
                            return;
                        }
                        b.flip();
                        ByteBuffer reply = StandardCharsets.UTF_8.encode(StandardCharsets.UTF_8.decode(b).toString().toUpperCase());
                        b.clear();
                        CompletionHandler<Integer, ByteBuffer> reader = this;
                        // Write it all, however many writes that takes, then read again.
                        c.write(reply, reply, new CompletionHandler<Integer, ByteBuffer>() {
                            @Override
                            public void completed(Integer w, ByteBuffer r) {
                                if (r.hasRemaining() && !naive) {
                                    c.write(r, r, this);
                                } else {
                                    c.read(b, b, reader);
                                }
                            }

                            @Override
                            public void failed(Throwable t, ByteBuffer r) {
                                close(c);
                            }
                        });
                    }

                    @Override
                    public void failed(Throwable t, ByteBuffer b) {
                        close(c);
                    }
                });
            }

            @Override
            public void failed(Throwable t, Void a) {
                synchronized (log) {
                    log.append("accept ended: ").append(t.getClass().getSimpleName());
                }
            }
        });
        return server;
    }

    static void close(AsynchronousSocketChannel c) {
        try {
            c.close();
        } catch (java.io.IOException e) {
            // closing
        }
    }

    /** Sends {@code text} and reads until as many bytes have come back. */
    static String exchange(AsynchronousSocketChannel c, String text) throws Exception {
        ByteBuffer out = StandardCharsets.UTF_8.encode(text);
        while (out.hasRemaining()) {
            c.write(out).get();
        }
        ByteBuffer in = ByteBuffer.allocate(text.length());
        while (in.hasRemaining()) {
            if (c.read(in).get() < 0) {
                break;
            }
        }
        in.flip();
        return StandardCharsets.UTF_8.decode(in).toString();
    }

    /** Two clients, each two exchanges, against the echo server; then the server closes, ending its pending accept. */
    public static String echo(String groupKind) throws Exception {
        AsynchronousChannelGroup group = switch (groupKind) {
            case "default", "naive" -> null;
            case "executor" -> AsynchronousChannelGroup.withThreadPool(java.util.concurrent.Executors.newFixedThreadPool(2, r -> {
                Thread t = new Thread(r, "executor");
                t.setDaemon(true);
                return t;
            }));
            case "fixed" -> AsynchronousChannelGroup.withFixedThreadPool(2, r -> {
                Thread t = new Thread(r, "pool");
                t.setDaemon(true);
                return t;
            });
            default -> throw new IllegalArgumentException(groupKind);
        };
        StringBuilder log = new StringBuilder();
        AsynchronousServerSocketChannel server = echoServer(group, log, groupKind.equals("naive"));
        int port = ((InetSocketAddress) server.getLocalAddress()).getPort();
        StringBuilder result = new StringBuilder();
        for (String who : new String[] {"ann", "bob"}) {
            try (AsynchronousSocketChannel c = AsynchronousSocketChannel.open(group)) {
                c.connect(new InetSocketAddress("localhost", port)).get();
                result.append(exchange(c, who + " hello")).append(", ").append(exchange(c, who + " bye")).append("; ");
            }
        }
        server.close();
        for (int i = 0; i < 100; i++) {
            synchronized (log) {
                if (log.length() > 0) {
                    break;
                }
            }
            Thread.sleep(10);
        }
        return result + log.toString();
    }

    /** A read with a timeout nobody answers; then one the channel's close ends; then an operation on a closed channel. */
    public static String timeouts() throws Exception {
        AsynchronousServerSocketChannel server = AsynchronousServerSocketChannel.open().bind(new InetSocketAddress(0));
        Future<AsynchronousSocketChannel> accepted = server.accept();
        AsynchronousSocketChannel c = AsynchronousSocketChannel.open();
        c.connect(server.getLocalAddress()).get();
        AsynchronousSocketChannel other = accepted.get();
        String[] got = new String[1];
        long t0 = System.nanoTime();
        Object done = new Object();
        c.read(ByteBuffer.allocate(8), 250, TimeUnit.MILLISECONDS, null, new CompletionHandler<Integer, Void>() {
            @Override
            public void completed(Integer n, Void a) {
                synchronized (done) {
                    got[0] = "read " + n;
                    done.notifyAll();
                }
            }

            @Override
            public void failed(Throwable t, Void a) {
                synchronized (done) {
                    got[0] = t.getClass().getSimpleName() + " after " + (System.nanoTime() - t0) / 1_000_000 + " ms";
                    done.notifyAll();
                }
            }
        });
        synchronized (done) {
            while (got[0] == null) {
                done.wait();
            }
        }
        // The other end: a channel takes no more reads after one that timed out.
        Future<Integer> pending = other.read(ByteBuffer.allocate(8));
        other.close();
        String closed;
        try {
            closed = "read " + pending.get();
        } catch (ExecutionException e) {
            closed = e.getCause().getClass().getSimpleName();
        }
        String after;
        try {
            after = "read " + other.read(ByteBuffer.allocate(8)).get();
        } catch (ExecutionException e) {
            after = e.getCause().getClass().getSimpleName();
        }
        c.close();
        server.close();
        return got[0] + ", " + closed + ", " + after;
    }

    /** Two writes at positions, in flight together, then a read of the whole file. */
    public static String file() throws Exception {
        Path p = Path.of("/data/async.txt");
        java.nio.file.Files.createDirectories(p.getParent());
        try (AsynchronousFileChannel f = AsynchronousFileChannel.open(p, StandardOpenOption.CREATE, StandardOpenOption.READ, StandardOpenOption.WRITE)) {
            Future<Integer> a = f.write(ByteBuffer.wrap("hello ".getBytes(StandardCharsets.UTF_8)), 0);
            Future<Integer> b = f.write(ByteBuffer.wrap("world".getBytes(StandardCharsets.UTF_8)), 6);
            int written = a.get() + b.get();
            ByteBuffer in = ByteBuffer.allocate(32);
            int n = f.read(in, 0).get();
            return written + " written, read " + n + ": " + new String(in.array(), 0, n, StandardCharsets.UTF_8) + ", size " + f.size();
        }
    }

    static {
        // Referenced so a refusal names them, if any is left outside.
        Class<?> unused = InterruptedByTimeoutException.class;
        unused = AsynchronousCloseException.class;
    }
}
