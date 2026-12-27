import java.io.IOException;
import java.io.InputStream;
import java.net.*;
import java.nio.ByteBuffer;
import java.nio.channels.*;

/** How long a close waits, in tenths of a second, and what the other end gets, if that reads after so many milliseconds. */
public class Lingers {
    static void one(String what, int linger, int size, long readsAfter, boolean blocks) throws Exception {
        try (ServerSocketChannel server = ServerSocketChannel.open()) {
            server.setOption(StandardSocketOptions.SO_RCVBUF, 8192);
            server.bind(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0));
            SocketChannel closes = SocketChannel.open();
            closes.setOption(StandardSocketOptions.SO_SNDBUF, 400_000);
            closes.connect(server.getLocalAddress());
            SocketChannel reads = server.accept();
            reads.socket().setSoTimeout(3000);
            StringBuilder got = new StringBuilder();
            Thread reader = new Thread(() -> {
                int n = 0;
                try {
                    Thread.sleep(readsAfter);
                    InputStream in = reads.socket().getInputStream();
                    byte[] some = new byte[50_000];
                    for (int m; (m = in.read(some)) >= 0;) n += m;
                    got.append(n + " bytes and the end");
                } catch (IOException | InterruptedException e) {
                    got.append(n + " bytes and " + e);
                }
            });
            closes.write(ByteBuffer.allocate(size));
            if (linger >= 0) closes.setOption(StandardSocketOptions.SO_LINGER, linger);
            closes.configureBlocking(blocks);
            Thread.sleep(200);
            reader.start();
            long from = System.nanoTime();
            String how = "closed";
            try {
                closes.close();
            } catch (IOException e) {
                how = e.getMessage();
            }
            long tenths = (System.nanoTime() - from + 30_000_000) / 100_000_000;
            reader.join();
            reads.close();
            System.out.println(what + ": " + how + " after " + tenths + ", the other got " + got);
        }
    }

    public static void main(String[] args) throws Exception {
        one("no linger time", -1, 150_000, 300, true);
        one("all has been sent", 2, 100, 300, true);
        one("the other reads in time", 2, 150_000, 500, true);
        one("the other reads too late", 1, 150_000, 1500, true);
        one("a channel that doesn't block", 1, 150_000, 500, false);
    }
}
