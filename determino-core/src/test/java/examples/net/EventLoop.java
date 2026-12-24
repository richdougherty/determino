package examples.net;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.ByteBuffer;
import java.nio.channels.SelectionKey;
import java.nio.channels.Selector;
import java.nio.channels.ServerSocketChannel;
import java.nio.channels.SocketChannel;
import java.nio.charset.StandardCharsets;
import java.util.Queue;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Netty's {@code NioEventLoop} in miniature: one thread selects, serves the channels that are
 * ready, then runs tasks other threads submitted. A task submitter wakes the selector only if
 * {@code wakenUp} wasn't already set, to save system calls. Getting the order of "clear the flag"
 * and "look at the task queue" wrong loses a wakeup: the loop sleeps in {@code select()} with a
 * task waiting (Netty had exactly this, more than once).
 */
public final class EventLoop {
    public enum Bug {
        NONE,
        /** The loop checks the queue, then clears {@code wakenUp}: a task in between isn't woken for. */
        CLEAR_AFTER_CHECK,
        /** Submitters never wake the selector: tasks wait for I/O to happen. */
        NO_WAKEUP,
        /**
         * A non-blocking write's return value ignored: TCP may take only part of it, and the rest
         * is silently lost (Netty keeps it in its {@code ChannelOutboundBuffer} and waits for
         * {@code OP_WRITE}).
         */
        IGNORE_PARTIAL_WRITE
    }

    private final Bug bug;
    private final Selector selector;
    private final Queue<Runnable> tasks = new ConcurrentLinkedQueue<>();
    private final AtomicBoolean wakenUp = new AtomicBoolean();
    private volatile boolean stopped;

    EventLoop(Bug bug) throws IOException {
        this.bug = bug;
        this.selector = Selector.open();
    }

    void execute(Runnable task) {
        tasks.add(task);
        if (bug != Bug.NO_WAKEUP && wakenUp.compareAndSet(false, true)) {
            selector.wakeup();
        }
    }

    void run() throws IOException {
        while (!stopped) {
            if (bug == Bug.CLEAR_AFTER_CHECK) {
                if (tasks.isEmpty()) {
                    wakenUp.set(false);
                    selector.select();
                }
            } else {
                wakenUp.set(false);
                if (tasks.isEmpty()) {
                    selector.select();
                }
            }
            for (SelectionKey key : selector.selectedKeys()) {
                ((Handler) key.attachment()).ready(key);
            }
            selector.selectedKeys().clear();
            Runnable task;
            while ((task = tasks.poll()) != null) {
                task.run();
            }
        }
        selector.close();
    }

    interface Handler {
        void ready(SelectionKey key) throws IOException;
    }

    /** Accepts connections and echoes what they send, upper-cased. */
    void serve(ServerSocketChannel server) throws IOException {
        server.configureBlocking(false);
        server.register(selector, SelectionKey.OP_ACCEPT, (Handler) key -> {
            SocketChannel ch = server.accept();
            if (ch == null) {
                return;
            }
            ch.configureBlocking(false);
            ByteBuffer buf = ByteBuffer.allocate(64);
            ByteBuffer[] unsent = {ByteBuffer.allocate(0)};
            ch.register(selector, SelectionKey.OP_READ, (Handler) k -> {
                if (k.isWritable()) {
                    ch.write(unsent[0]);
                    if (!unsent[0].hasRemaining()) {
                        k.interestOps(SelectionKey.OP_READ); // All sent: stop waiting for room.
                    }
                }
                if (!k.isReadable()) {
                    return;
                }
                buf.clear();
                int n = ch.read(buf);
                if (n < 0) {
                    k.cancel();
                    ch.close();
                    return;
                }
                buf.flip();
                String s = StandardCharsets.UTF_8.decode(buf).toString().toUpperCase();
                ByteBuffer reply = ByteBuffer.wrap(s.getBytes(StandardCharsets.UTF_8));
                if (bug == Bug.IGNORE_PARTIAL_WRITE) {
                    ch.write(reply);
                    return;
                }
                // Behind anything still unsent, then as much as the connection takes now.
                ByteBuffer all = ByteBuffer.allocate(unsent[0].remaining() + reply.remaining());
                all.put(unsent[0]).put(reply).flip();
                unsent[0] = all;
                ch.write(unsent[0]);
                if (unsent[0].hasRemaining()) {
                    k.interestOps(SelectionKey.OP_READ | SelectionKey.OP_WRITE);
                }
            });
        });
    }

    /**
     * A client sends "ping" and reads the echo; then main submits a task, and the task that stops
     * the loop.
     * A lost wakeup leaves the loop in select() for good: the sandbox reports the deadlock.
     */
    public static String scenario(String bug) throws Exception {
        EventLoop loop = new EventLoop(Bug.valueOf(bug));
        ServerSocketChannel server = ServerSocketChannel.open().bind(new InetSocketAddress(0));
        int port = ((InetSocketAddress) server.getLocalAddress()).getPort();
        loop.serve(server);
        Thread thread = new Thread(() -> {
            try {
                loop.run();
            } catch (IOException e) {
                throw new RuntimeException(e);
            }
        }, "event-loop");
        thread.start();
        String reply;
        try (SocketChannel client = SocketChannel.open(new InetSocketAddress("localhost", port))) {
            client.write(ByteBuffer.wrap("ping".getBytes(StandardCharsets.UTF_8)));
            ByteBuffer in = ByteBuffer.allocate(16);
            while (in.position() < 4 && client.read(in) >= 0) {
                // Until the whole reply is in.
            }
            in.flip();
            reply = StandardCharsets.UTF_8.decode(in).toString();
            // Two tasks while the connection is quiet: only wakeups get them run. The first
            // leaves wakenUp set, which is what the second's submitter sees.
            int[] ran = new int[1];
            loop.execute(() -> ran[0]++);
            loop.execute(() -> loop.stopped = true);
            thread.join();
        }
        server.close();
        return reply;
    }
}
