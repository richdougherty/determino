package examples.net;

import java.net.DatagramSocket;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.channels.DatagramChannel;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.channels.Pipe;
import java.nio.channels.SelectionKey;
import java.nio.channels.Selector;
import java.nio.channels.ServerSocketChannel;
import java.nio.channels.SocketChannel;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.concurrent.Callable;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLServerSocket;
import javax.net.ssl.SSLSocket;

/** One thread writes a field and then changes a socket, a channel or a pipe; another reads the field and then asks the socket. */
public final class Asks {
    private static int x;

    private Asks() {}

    private interface Change {
        void run() throws Exception;
    }

    private static String against(Change change, Callable<Object> ask) throws Exception {
        x = 0;
        Thread t = new Thread(() -> {
            x = 1;
            try {
                change.run();
            } catch (Exception e) {
                throw new IllegalStateException(e);
            }
        });
        t.start();
        int seen = x;
        Object said = ask.call();
        t.join();
        return seen + " " + said;
    }

    private static InetSocketAddress loopback(int port) {
        return new InetSocketAddress(InetAddress.getLoopbackAddress(), port);
    }

    private static SelectionKey key(DatagramChannel c) throws Exception {
        c.configureBlocking(false);
        return c.register(Selector.open(), SelectionKey.OP_READ);
    }

    public static String run(String what) throws Exception {
        ServerSocket server = new ServerSocket();
        ServerSocketChannel listening = ServerSocketChannel.open();
        Socket unconnected = new Socket();
        SocketChannel channel = SocketChannel.open();
        DatagramSocket datagram = new DatagramSocket();
        DatagramChannel datagrams = DatagramChannel.open();
        return switch (what) {
            case "channel isOpen" -> {
                server.bind(loopback(0));
                SocketChannel c = SocketChannel.open(server.getLocalSocketAddress());
                yield against(c::close, c::isOpen);
            }
            case "unconnected isOpen" -> against(channel::close, channel::isOpen);
            case "channel isConnected" -> {
                server.bind(loopback(0));
                yield against(() -> channel.connect(server.getLocalSocketAddress()), channel::isConnected);
            }
            case "channel isBlocking" -> against(() -> channel.configureBlocking(false), channel::isBlocking);
            case "channel isRegistered" -> {
                channel.configureBlocking(false);
                Selector s = Selector.open();
                yield against(() -> channel.register(s, 0), channel::isRegistered);
            }
            case "channel address" -> {
                server.bind(loopback(0));
                yield against(
                        () -> channel.connect(server.getLocalSocketAddress()), () -> channel.getRemoteAddress() != null);
            }
            case "view isClosed" -> against(channel::close, channel.socket()::isClosed);
            case "socket isClosed" -> {
                server.bind(loopback(0));
                Socket s = new Socket(server.getInetAddress(), server.getLocalPort());
                yield against(s::close, s::isClosed);
            }
            case "unconnected isClosed" -> against(unconnected::close, unconnected::isClosed);
            case "socket isConnected" -> {
                server.bind(loopback(0));
                yield against(() -> unconnected.connect(server.getLocalSocketAddress()), unconnected::isConnected);
            }
            case "socket isOutputShutdown" -> {
                server.bind(loopback(0));
                Socket s = new Socket(server.getInetAddress(), server.getLocalPort());
                yield against(s::shutdownOutput, s::isOutputShutdown);
            }
            case "socket timeout" -> against(() -> unconnected.setSoTimeout(5), unconnected::getSoTimeout);
            case "server isClosed" -> {
                server.bind(loopback(0));
                yield against(server::close, server::isClosed);
            }
            case "server port" -> against(() -> server.bind(loopback(77)), server::getLocalPort);
            case "listening isOpen" -> against(listening::close, listening::isOpen);
            case "listening address" -> against(() -> listening.bind(loopback(77)), () -> listening.getLocalAddress() != null);
            case "datagram isClosed" -> against(datagram::close, datagram::isClosed);
            case "datagram port" -> against(() -> datagram.connect(loopback(99)), datagram::getPort);
            case "datagram broadcast" -> against(() -> datagram.setBroadcast(false), datagram::getBroadcast);
            case "datagrams isConnected" -> against(() -> datagrams.connect(loopback(99)), datagrams::isConnected);
            case "pipe isOpen" -> {
                Pipe p = Pipe.open();
                yield against(p.sink()::close, p.sink()::isOpen);
            }
            case "selector isOpen" -> {
                Selector s = Selector.open();
                yield against(s::close, s::isOpen);
            }
            case "selector keys" -> {
                Selector s = Selector.open();
                channel.configureBlocking(false);
                yield against(() -> channel.register(s, 0), () -> s.keys().size());
            }
            case "key isValid" -> {
                SelectionKey k = key(datagrams);
                yield against(k::cancel, k::isValid);
            }
            case "key interest" -> {
                SelectionKey k = key(datagrams);
                yield against(() -> k.interestOps(SelectionKey.OP_WRITE), k::interestOps);
            }
            case "key interest, by the one that selects" -> {
                SelectionKey k = key(datagrams);
                yield against(
                        () -> {
                            k.selector().selectNow();
                            k.interestOps(SelectionKey.OP_WRITE);
                        },
                        k::interestOps);
            }
            case "file lock isValid" -> {
                FileChannel c = FileChannel.open(Path.of("f"), StandardOpenOption.CREATE, StandardOpenOption.WRITE);
                FileLock l = c.lock();
                yield against(l::release, l::isValid);
            }
            case "tls isClosed" -> {
                SSLSocket s = (SSLSocket) SSLContext.getDefault().getSocketFactory().createSocket();
                yield against(s::close, s::isClosed);
            }
            case "tls suites" -> {
                SSLSocket s = (SSLSocket) SSLContext.getDefault().getSocketFactory().createSocket();
                String[] one = {s.getSupportedCipherSuites()[0]};
                yield against(() -> s.setEnabledCipherSuites(one), () -> s.getEnabledCipherSuites().length == 1);
            }
            case "tls client auth" -> {
                SSLSocket s = (SSLSocket) SSLContext.getDefault().getSocketFactory().createSocket();
                yield against(() -> s.setNeedClientAuth(true), s::getNeedClientAuth);
            }
            case "tls server client auth" -> {
                SSLServerSocket s = (SSLServerSocket)
                        SSLContext.getDefault().getServerSocketFactory().createServerSocket();
                yield against(() -> s.setNeedClientAuth(true), s::getNeedClientAuth);
            }
            default -> throw new IllegalArgumentException(what);
        };
    }

    /** Two threads each add an interest of their own to one key, or take one away. */
    public static int interests(boolean add) throws Exception {
        SelectionKey k = key(DatagramChannel.open());
        k.interestOps(add ? 0 : SelectionKey.OP_READ | SelectionKey.OP_WRITE);
        Thread t = new Thread(() -> change(k, add, SelectionKey.OP_WRITE));
        t.start();
        change(k, add, SelectionKey.OP_READ);
        t.join();
        return k.interestOps();
    }

    private static void change(SelectionKey k, boolean add, int op) {
        if (add) {
            k.interestOpsOr(op);
        } else {
            k.interestOpsAnd(~op);
        }
    }

    /** Asks until the answer changes. */
    public static String until(String what) throws Exception {
        ServerSocket server = new ServerSocket(0, 5, InetAddress.getLoopbackAddress());
        Socket s = new Socket();
        SocketChannel c = SocketChannel.open(server.getLocalSocketAddress());
        Thread t = new Thread(() -> {
            try {
                if (what.equals("closed")) {
                    c.close();
                } else {
                    s.connect(server.getLocalSocketAddress());
                }
            } catch (Exception e) {
                throw new IllegalStateException(e);
            }
        });
        t.start();
        if (what.equals("closed")) {
            while (c.isOpen()) {}
        } else {
            while (!s.isConnected()) {
                Thread.onSpinWait();
            }
        }
        t.join();
        return what;
    }
}
