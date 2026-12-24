package examples.net;

import java.net.InetSocketAddress;
import java.nio.ByteBuffer;
import java.nio.channels.AsynchronousChannelGroup;
import java.nio.channels.AsynchronousServerSocketChannel;
import java.nio.channels.AsynchronousSocketChannel;
import java.nio.channels.CompletionHandler;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

/**
 * The asynchronous channels' timeouts at their longest ({@code Long.MAX_VALUE} days), once the clock has moved: each
 * should wait for what it waits for, not time out at once.
 */
public final class AsyncLongTimeouts {
    private AsyncLongTimeouts() {}

    public static String longTimeouts() throws Exception {
        AsynchronousChannelGroup group = AsynchronousChannelGroup.withFixedThreadPool(1, r -> {
            Thread t = new Thread(r, "pool");
            t.setDaemon(true);
            return t;
        });
        AsynchronousServerSocketChannel server = AsynchronousServerSocketChannel.open(group).bind(new InetSocketAddress(0));
        Thread.sleep(5); // The clock moves past its start.
        Future<AsynchronousSocketChannel> accepted = server.accept();
        AsynchronousSocketChannel client = AsynchronousSocketChannel.open(group);
        Thread connector = new Thread(() -> {
            try {
                Thread.sleep(5);
                client.connect(server.getLocalAddress()).get();
            } catch (Exception e) {
                throw new IllegalStateException(e);
            }
        });
        connector.start();
        StringBuilder out = new StringBuilder();
        AsynchronousSocketChannel other = accepted.get(Long.MAX_VALUE, TimeUnit.DAYS); // Future.get with a timeout.
        out.append("accepted ").append(other != null);
        connector.join();
        Object done = new Object();
        String[] got = new String[1];
        client.read(ByteBuffer.allocate(8), Long.MAX_VALUE, TimeUnit.DAYS, null, new CompletionHandler<Integer, Void>() {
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
                    got[0] = t.getClass().getSimpleName();
                    done.notifyAll();
                }
            }
        });
        Thread.sleep(5);
        other.write(ByteBuffer.wrap(new byte[] {1, 2, 3})).get();
        synchronized (done) {
            while (got[0] == null) {
                done.wait();
            }
        }
        out.append(", ").append(got[0]);
        group.shutdown();
        Thread closer = new Thread(() -> {
            try {
                Thread.sleep(5);
                client.close();
                other.close();
                server.close();
            } catch (Exception e) {
                throw new IllegalStateException(e);
            }
        });
        closer.start();
        out.append(", terminated ").append(group.awaitTermination(Long.MAX_VALUE, TimeUnit.DAYS));
        return out.toString();
    }
}
