package examples.net;

import java.io.PipedInputStream;
import java.io.PipedOutputStream;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.StandardSocketOptions;
import java.nio.ByteBuffer;
import java.nio.channels.DatagramChannel;
import java.nio.channels.Pipe;
import java.nio.channels.SelectionKey;
import java.nio.channels.Selector;
import java.nio.channels.ServerSocketChannel;
import java.nio.channels.SocketChannel;

/**
 * Threads that each make a few calls on what they share: a connection of sockets and one of channels, servers, datagram
 * sockets, a pipe of each kind and a selector. No call waits for good. A program is a text: threads apart by {@code |}, calls
 * by a space.
 */
public class NetworkCalls {
    public static final String[] CALLS = {
        "write", "read", "available", "close", "closePeer", "shutdownOutput", "shutdownInput", "isClosed", "isConnected",
        "isOutputShutdown", "setTimeout", "setNoDelay", "getNoDelay", "channelWrite", "channelRead", "channelClose",
        "channelIsOpen", "channelShutdown", "channelOption", "connect", "accept", "serverClose", "bind", "channelConnect",
        "channelAccept", "send", "receive", "datagramClose", "channelSend", "channelReceive", "pipeWrite", "pipeRead",
        "pipeCloseSink", "pipeCloseSource", "pipedWrite", "pipedAvailable", "pipedRead", "pipedClose", "selectNow", "selectedKeys",
        "interestWrite", "interestRead", "cancel", "wakeup", "select", "resolve", "localPort", "remote"
    };

    static final int PORT = 7000;

    final ServerSocket server = new ServerSocket(PORT);
    final Socket near = new Socket("localhost", PORT);
    final Socket far = server.accept();
    final ServerSocketChannel channels = ServerSocketChannel.open();
    final SocketChannel nearChannel;
    final SocketChannel farChannel;
    final DatagramSocket datagrams = new DatagramSocket(PORT + 2);
    final DatagramChannel datagramChannel = DatagramChannel.open();
    final Pipe pipe = Pipe.open();
    final PipedInputStream pipedIn = new PipedInputStream();
    final PipedOutputStream pipedOut = new PipedOutputStream(pipedIn);
    final Selector selector = Selector.open();
    final SelectionKey key;

    NetworkCalls() throws Exception {
        server.setSoTimeout(5);
        near.setSoTimeout(5);
        far.setSoTimeout(5);
        channels.bind(new InetSocketAddress("localhost", PORT + 1));
        nearChannel = SocketChannel.open(new InetSocketAddress("localhost", PORT + 1));
        farChannel = channels.accept();
        channels.configureBlocking(false);
        nearChannel.configureBlocking(false);
        farChannel.configureBlocking(false);
        datagrams.setSoTimeout(5);
        datagramChannel.bind(new InetSocketAddress("localhost", PORT + 3));
        datagramChannel.configureBlocking(false);
        pipe.source().configureBlocking(false);
        pipe.sink().configureBlocking(false);
        key = farChannel.register(selector, SelectionKey.OP_READ);
        channels.register(selector, SelectionKey.OP_ACCEPT);
        pipe.source().register(selector, SelectionKey.OP_READ);
    }

    private static ByteBuffer bytes(int n) {
        return ByteBuffer.wrap(new byte[n]);
    }

    private Object call(String call) throws Exception {
        switch (call) {
            case "write" -> near.getOutputStream().write(new byte[] {1, 2});
            case "read" -> {
                return far.getInputStream().read();
            }
            case "available" -> {
                return far.getInputStream().available();
            }
            case "close" -> far.close();
            case "closePeer" -> near.close();
            case "shutdownOutput" -> near.shutdownOutput();
            case "shutdownInput" -> far.shutdownInput();
            case "isClosed" -> {
                return near.isClosed() + "" + far.isClosed();
            }
            case "isConnected" -> {
                return near.isConnected() + "" + far.isBound();
            }
            case "isOutputShutdown" -> {
                return near.isOutputShutdown() + "" + far.isInputShutdown();
            }
            case "setTimeout" -> far.setSoTimeout(9);
            case "setNoDelay" -> near.setTcpNoDelay(true);
            case "getNoDelay" -> {
                return near.getTcpNoDelay() + "" + far.getSoTimeout();
            }
            case "channelWrite" -> {
                return nearChannel.write(bytes(2));
            }
            case "channelRead" -> {
                return farChannel.read(bytes(1));
            }
            case "channelClose" -> nearChannel.close();
            case "channelIsOpen" -> {
                return nearChannel.isOpen() + "" + nearChannel.isConnected();
            }
            case "channelShutdown" -> nearChannel.shutdownOutput();
            case "channelOption" -> {
                boolean was = nearChannel.getOption(StandardSocketOptions.TCP_NODELAY);
                nearChannel.setOption(StandardSocketOptions.TCP_NODELAY, true);
                return was;
            }
            case "connect" -> {
                return new Socket("localhost", PORT).isConnected();
            }
            case "accept" -> {
                return server.accept().isConnected();
            }
            case "serverClose" -> server.close();
            case "bind" -> {
                return new ServerSocket(PORT).isBound();
            }
            case "channelConnect" -> {
                return SocketChannel.open(new InetSocketAddress("localhost", PORT + 1)).isConnected();
            }
            case "channelAccept" -> {
                return channels.accept() != null;
            }
            case "send" -> {
                try (DatagramSocket s = new DatagramSocket()) {
                    s.send(new DatagramPacket(new byte[3], 3, InetAddress.getByName("localhost"), PORT + 2));
                }
            }
            case "receive" -> datagrams.receive(new DatagramPacket(new byte[3], 3));
            case "datagramClose" -> datagrams.close();
            case "channelSend" -> {
                return datagramChannel.send(bytes(2), new InetSocketAddress("localhost", PORT + 3));
            }
            case "channelReceive" -> {
                return datagramChannel.receive(bytes(2)) != null;
            }
            case "pipeWrite" -> {
                return pipe.sink().write(bytes(2));
            }
            case "pipeRead" -> {
                return pipe.source().read(bytes(1));
            }
            case "pipeCloseSink" -> pipe.sink().close();
            case "pipeCloseSource" -> pipe.source().close();
            case "pipedWrite" -> pipedOut.write(1);
            case "pipedAvailable" -> {
                return pipedIn.available();
            }
            case "pipedRead" -> {
                return pipedIn.available() > 0 ? pipedIn.read() : -2;
            }
            case "pipedClose" -> pipedOut.close();
            case "selectNow" -> {
                return selector.selectNow();
            }
            case "selectedKeys" -> {
                synchronized (selector) {
                    int n = selector.selectNow();
                    int all = selector.selectedKeys().size();
                    selector.selectedKeys().clear();
                    return n + "/" + all + "/" + selector.keys().size();
                }
            }
            case "interestWrite" -> key.interestOps(SelectionKey.OP_WRITE);
            case "interestRead" -> {
                return key.interestOps() + "" + key.isValid();
            }
            case "cancel" -> key.cancel();
            case "wakeup" -> selector.wakeup();
            case "select" -> {
                return selector.select(5);
            }
            case "resolve" -> {
                return InetAddress.getByName("example.org").getHostAddress() + InetAddress.getByName("other.org").getHostAddress();
            }
            case "localPort" -> {
                return new DatagramSocket().getLocalPort() + "" + new ServerSocket(0).getLocalPort();
            }
            case "remote" -> {
                return near.getRemoteSocketAddress() + "" + nearChannel.getRemoteAddress();
            }
            default -> throw new IllegalArgumentException(call);
        }
        return "ok";
    }

    public static String run(String program) throws Exception {
        NetworkCalls shared = new NetworkCalls();
        String[] threads = program.split("\\|");
        Thread[] running = new Thread[threads.length];
        String[][] answers = new String[threads.length][];
        for (int i = 0; i < threads.length; i++) {
            String[] calls = threads[i].split(" ");
            String[] mine = answers[i] = new String[calls.length];
            running[i] = new Thread(() -> {
                for (int c = 0; c < calls.length; c++) {
                    try {
                        mine[c] = String.valueOf(shared.call(calls[c]));
                    } catch (Exception e) {
                        mine[c] = e.getClass().getSimpleName();
                    }
                }
            });
        }
        for (Thread t : running) {
            t.start();
        }
        for (Thread t : running) {
            t.join();
        }
        StringBuilder s = new StringBuilder();
        for (String[] a : answers) {
            s.append(String.join(",", a)).append(" | ");
        }
        return s.toString();
    }
}
