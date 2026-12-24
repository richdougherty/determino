package examples.net;

import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.ByteBuffer;
import java.nio.channels.AsynchronousFileChannel;
import java.nio.channels.AsynchronousServerSocketChannel;
import java.nio.channels.AsynchronousSocketChannel;
import java.nio.channels.CompletionHandler;
import java.nio.channels.FileLock;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

/** What asynchronous channels refuse at the call, and what fails later through its future. */
public final class AsyncRefusals {
    private AsyncRefusals() {}

    private interface Call {
        Future<?> start() throws IOException;
    }

    /** How a call ends: "at once" with what it threw, or "later" with what its future failed with; else its result. */
    private static String ended(Call call) throws InterruptedException {
        try {
            return "" + call.start().get();
        } catch (ExecutionException e) {
            return "later " + e.getCause().getClass().getSimpleName();
        } catch (Exception e) {
            return "at once " + e.getClass().getSimpleName();
        }
    }

    public static String files() throws Exception {
        Path p = Files.createTempFile("async", ".txt");
        Files.writeString(p, "hello");
        try (AsynchronousFileChannel in = AsynchronousFileChannel.open(p, StandardOpenOption.READ);
                AsynchronousFileChannel out = AsynchronousFileChannel.open(p, StandardOpenOption.WRITE)) {
            String refused = "read " + ended(() -> out.read(ByteBuffer.allocate(8), 0))
                    + ", write " + ended(() -> in.write(ByteBuffer.allocate(8), 0))
                    + ", lock " + ended(in::lock);
            FileLock lock = out.lock().get();
            refused += ", again " + ended(out::lock);
            refused += ", by its channel " + (lock.acquiredBy() == out) + " " + lock.channel();
            lock.release();
            return refused;
        }
    }

    public static String sockets() throws Exception {
        try (AsynchronousServerSocketChannel server = AsynchronousServerSocketChannel.open()
                        .bind(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0));
                AsynchronousSocketChannel client = AsynchronousSocketChannel.open()) {
            String refused = "unresolved "
                    + ended(() -> client.connect(InetSocketAddress.createUnresolved("nowhere", 9)));
            Future<AsynchronousSocketChannel> accepted = server.accept();
            client.connect(server.getLocalAddress()).get();
            try (AsynchronousSocketChannel served = accepted.get()) {
                Object told = new Object();
                boolean[] done = new boolean[1];
                served.read(ByteBuffer.allocate(8), 50, TimeUnit.MILLISECONDS, null, new CompletionHandler<>() {
                    @Override
                    public void completed(Integer n, Object a) {}

                    @Override
                    public void failed(Throwable e, Object a) {
                        synchronized (told) {
                            done[0] = true;
                            told.notifyAll();
                        }
                    }
                });
                synchronized (told) {
                    while (!done[0]) {
                        told.wait();
                    }
                }
                refused += ", read after one timed out " + ended(() -> served.read(ByteBuffer.allocate(8)));
                Future<Integer> read = client.read(ByteBuffer.allocate(8));
                read.cancel(false);
                refused += ", after one cancelled " + ended(() -> client.read(ByteBuffer.allocate(8)));
                refused += ", write " + ended(() -> client.write(ByteBuffer.wrap(new byte[1])));
            }
            Future<AsynchronousSocketChannel> accept = server.accept();
            accept.cancel(false);
            return refused + ", accept after one cancelled " + ended(server::accept);
        }
    }
}
