package examples.net;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.channels.SelectionKey;
import java.nio.channels.Selector;
import java.nio.channels.ServerSocketChannel;
import java.nio.channels.SocketChannel;
import java.util.Map;
import java.util.concurrent.Callable;

/** Two threads that use one socket, or one channel, at once. */
public final class SharedSocket {
    private SharedSocket() {}

    /** One thread makes the first call of {@code pair} and another the second: what each gave. */
    public static String run(String pair) throws Exception {
        ServerSocketChannel server = ServerSocketChannel.open().bind(new InetSocketAddress("localhost", 0));
        InetSocketAddress at = (InetSocketAddress) server.getLocalAddress();
        Socket client = new Socket("localhost", at.getPort());
        Socket socket = server.accept().socket();
        client.getOutputStream().write(7);
        SocketChannel channel = SocketChannel.open(at);
        while (socket.getInputStream().available() == 0) {
            Thread.sleep(1);
        }
        Map<String, Callable<Object>> calls = Map.of(
                "read", () -> client.getInputStream().read(),
                "available", () -> socket.getInputStream().available(),
                "write", () -> {
                    client.getOutputStream().write(1);
                    return "";
                },
                "end output", () -> {
                    client.shutdownOutput();
                    return "";
                },
                "end input", () -> {
                    client.shutdownInput();
                    socket.shutdownInput();
                    return "";
                },
                "close", () -> {
                    client.close();
                    return "";
                },
                "set timeout", () -> {
                    client.setSoTimeout(5);
                    return "";
                },
                "timeout", client::getSoTimeout,
                "close channel", () -> {
                    channel.close();
                    return "";
                },
                "configure", () -> channel.configureBlocking(false).isBlocking());
        String[] names = pair.split(",");
        Object[] got = new Object[2];
        Thread[] threads = new Thread[2];
        for (int i = 0; i < 2; i++) {
            int n = i;
            threads[i] = new Thread(() -> {
                try {
                    got[n] = calls.get(names[n]).call();
                } catch (Exception e) {
                    got[n] = e.getClass().getSimpleName();
                }
            });
            threads[i].start();
        }
        for (Thread t : threads) {
            t.join();
        }
        return got[0] + "," + got[1];
    }

    /** A selecting thread may find a key before what is attached to it after the register is there. */
    public static String attachedLate() throws Exception {
        try (ServerSocketChannel server = ServerSocketChannel.open().bind(new InetSocketAddress("localhost", 0));
                Selector selector = Selector.open();
                SocketChannel client = SocketChannel.open(server.getLocalAddress())) {
            server.configureBlocking(false);
            Object[] found = {"none"};
            Thread selecting = new Thread(() -> {
                try {
                    while (selector.select() == 0) {}
                    found[0] = selector.selectedKeys().iterator().next().attachment();
                } catch (IOException e) {
                    found[0] = e;
                }
            });
            selecting.start();
            SelectionKey key = server.register(selector, SelectionKey.OP_ACCEPT);
            key.attach("handler");
            selector.wakeup();
            selecting.join();
            return "" + found[0];
        }
    }
}
