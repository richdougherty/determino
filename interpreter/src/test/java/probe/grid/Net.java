package probe.grid;

import java.io.Closeable;
import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.SocketAddress;
import java.nio.ByteBuffer;
import java.nio.channels.ServerSocketChannel;
import java.nio.channels.SocketChannel;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * TCP on this host, by one thread: each call on a socket, a listener or a channel in each state it can be in (new,
 * bound, connected, half closed, its peer gone, closed), one line for each cell.
 *
 * <p>The conditions are from the javadoc of java.net.Socket and ServerSocket and java.nio.channels.SocketChannel and
 * ServerSocketChannel. Not here: what waits for another thread (see probe.net), and what goes by the machine that runs
 * it: other hosts, names, how much a connection holds; urgent data, which the machine has no model of.
 */
public class Net {
    private static final InetAddress HERE = InetAddress.getLoopbackAddress();

    private interface Call<T> {
        Object on(T it) throws Exception;
    }

    private static StringBuilder out;
    private static List<Closeable> opened;
    private static List<Integer> ports;

    private static <T extends Closeable> T keep(T it) {
        opened.add(it);
        return it;
    }

    private static int port(int port) {
        ports.add(port);
        return port;
    }

    private static <T> void line(String name, T it, Call<T> call) {
        String said;
        try {
            said = String.valueOf(call.on(it));
        } catch (Exception | Error e) {
            said = e.getClass().getName() + ": " + e.getMessage();
        }
        for (int i = 0; i < ports.size(); i++) {
            said = said.replace(":" + ports.get(i), ":port" + i).replace("port=" + ports.get(i), "port=port" + i);
        }
        out.append(name).append(" -> ").append(said.replaceAll("@[0-9a-f]+", "@").replaceAll("local(port=|/127.0.0.1:)[0-9]+", "local$1some").replaceAll("/127.0.0.1:[0-9]+", "/127.0.0.1:some")).append('\n');
    }

    private static void end() throws IOException {
        for (Closeable c : opened) {
            c.close();
        }
    }

    public static Object run(String part) throws Exception {
        out = new StringBuilder();
        switch (part) {
            case "sockets" -> sockets();
            case "listeners" -> listeners();
            case "channels" -> channels();
            case "addresses" -> addresses();
            default -> throw new IllegalArgumentException(part);
        }
        return out.toString();
    }

    private static Socket socket(String state) throws Exception {
        if (state.equals("new")) {
            return keep(new Socket());
        }
        if (state.equals("closed")) {
            Socket s = new Socket();
            s.close();
            return s;
        }
        if (state.equals("bound")) {
            Socket s = keep(new Socket());
            s.bind(new InetSocketAddress(HERE, 0));
            port(s.getLocalPort());
            return s;
        }
        ServerSocket listener = keep(new ServerSocket(0, 5, HERE));
        Socket s = keep(new Socket(HERE, port(listener.getLocalPort())));
        port(s.getLocalPort());
        Socket peer = keep(listener.accept());
        peer.getOutputStream().write("hello".getBytes());
        switch (state) {
            case "connected" -> { }
            case "input shut" -> s.shutdownInput();
            case "output shut" -> s.shutdownOutput();
            case "its peer's output shut" -> peer.shutdownOutput();
            case "its peer closed" -> peer.close();
            case "connected and closed" -> s.close();
            case "its input stream closed" -> s.getInputStream().close();
            default -> throw new IllegalArgumentException(state);
        }
        return s;
    }

    private static void sockets() throws Exception {
        Map<String, Call<Socket>> all = new LinkedHashMap<>();
        all.put("states", s -> s.isBound() + " " + s.isConnected() + " " + s.isClosed() + " " + s.isInputShutdown() + " " + s.isOutputShutdown());
        all.put("ports", s -> (s.getPort() > 0 ? "a port" : s.getPort()) + " " + (s.getLocalPort() > 0 ? "a port" : s.getLocalPort()));
        all.put("addresses", s -> s.getInetAddress() + " " + s.getLocalAddress() + " " + s.getRemoteSocketAddress() + " " + s.getLocalSocketAddress());
        all.put("toString", s -> s);
        all.put("available", s -> s.getInputStream().available());
        all.put("read", s -> {
            s.setSoTimeout(20);
            return (char) s.getInputStream().read() + " " + s.getInputStream().read(new byte[10]);
        });
        all.put("read to the end", s -> {
            s.setSoTimeout(20);
            return s.getInputStream().readAllBytes().length + " " + s.getInputStream().read();
        });
        all.put("read nothing", s -> s.getInputStream().read(new byte[0]));
        all.put("read out of bounds", s -> s.getInputStream().read(new byte[2], 1, 2));
        all.put("write", s -> {
            s.getOutputStream().write(1);
            return "written";
        });
        all.put("write nothing", s -> {
            s.getOutputStream().write(new byte[0]);
            return "written";
        });
        all.put("shutdownInput", s -> {
            s.shutdownInput();
            return s.getInputStream().read();
        });
        all.put("shutdownInput again", s -> {
            s.shutdownInput();
            s.shutdownInput();
            return "shut";
        });
        all.put("shutdownOutput", s -> {
            s.shutdownOutput();
            s.getOutputStream().write(1);
            return "written";
        });
        all.put("connect", s -> {
            s.connect(new InetSocketAddress(HERE, port(keep(new ServerSocket(0, 1, HERE)).getLocalPort())), 100);
            return s.isConnected();
        });
        all.put("connect where nobody listens", s -> {
            ServerSocket gone = new ServerSocket(0, 1, HERE);
            int p = port(gone.getLocalPort());
            gone.close();
            s.connect(new InetSocketAddress(HERE, p));
            return "connected";
        });
        all.put("connect to nothing", s -> {
            s.connect(null);
            return "connected";
        });
        all.put("connect, a wait below zero", s -> {
            s.connect(new InetSocketAddress(HERE, 1), -1);
            return "connected";
        });
        all.put("connect to an unresolved name", s -> {
            s.connect(InetSocketAddress.createUnresolved("example.invalid", 1));
            return "connected";
        });
        all.put("bind", s -> {
            s.bind(new InetSocketAddress(HERE, 0));
            return s.isBound();
        });
        all.put("bind to a taken port", s -> {
            s.bind(new InetSocketAddress(HERE, port(keep(new ServerSocket(0, 1, HERE)).getLocalPort())));
            return "bound";
        });
        all.put("setSoTimeout", s -> {
            s.setSoTimeout(7);
            return s.getSoTimeout();
        });
        all.put("setSoTimeout -1", s -> {
            s.setSoTimeout(-1);
            return "set";
        });
        all.put("setSoLinger", s -> {
            int was = s.getSoLinger();
            s.setSoLinger(true, 3);
            int is = s.getSoLinger();
            s.setSoLinger(false, 0);
            return was + " " + is + " " + s.getSoLinger();
        });
        all.put("setSoLinger -1", s -> {
            s.setSoLinger(true, -1);
            return "set";
        });
        all.put("setTcpNoDelay", s -> {
            s.setTcpNoDelay(true);
            return s.getTcpNoDelay();
        });
        all.put("setReceiveBufferSize 0", s -> {
            s.setReceiveBufferSize(0);
            return "set";
        });
        all.put("setTrafficClass 256", s -> {
            s.setTrafficClass(256);
            return "set";
        });
        all.put("close", s -> {
            s.close();
            s.close();
            return s.isClosed() + " " + s.isConnected() + " " + s.isBound();
        });
        all.put("getChannel", s -> s.getChannel());
        for (Map.Entry<String, Call<Socket>> e : all.entrySet()) {
            for (String state : new String[] {"new", "bound", "connected", "input shut", "output shut", "its peer's output shut", "its peer closed", "connected and closed", "its input stream closed", "closed"}) {
                opened = new ArrayList<>();
                ports = new ArrayList<>();
                line("Socket." + e.getKey() + ", " + state, socket(state), e.getValue());
                end();
            }
        }
    }

    private static void listeners() throws Exception {
        Map<String, Call<ServerSocket>> all = new LinkedHashMap<>();
        all.put("states", s -> s.isBound() + " " + s.isClosed() + " " + (s.getLocalPort() > 0 ? "a port" : s.getLocalPort()) + " " + s.getInetAddress() + " " + s.getLocalSocketAddress());
        all.put("toString", s -> s);
        all.put("accept", s -> {
            s.setSoTimeout(20);
            return s.accept().isConnected();
        });
        all.put("accept one", s -> {
            keep(new Socket(HERE, s.getLocalPort()));
            Socket a = keep(s.accept());
            return a.isConnected() + " " + a.isBound() + " " + (a.getLocalPort() == s.getLocalPort());
        });
        all.put("accept one that is gone", s -> {
            Socket c = new Socket(HERE, s.getLocalPort());
            c.getOutputStream().write(5);
            c.close();
            Socket a = keep(s.accept());
            return a.getInputStream().read() + " " + a.getInputStream().read();
        });
        all.put("bind", s -> {
            s.bind(new InetSocketAddress(HERE, 0));
            return s.isBound();
        });
        all.put("bind to a taken port", s -> {
            s.bind(new InetSocketAddress(HERE, port(keep(new ServerSocket(0, 1, HERE)).getLocalPort())));
            return "bound";
        });
        all.put("bind to a port that was closed", s -> {
            ServerSocket gone = new ServerSocket(0, 1, HERE);
            int p = port(gone.getLocalPort());
            gone.close();
            s.bind(new InetSocketAddress(HERE, p));
            return s.getLocalPort() == p;
        });
        all.put("setSoTimeout", s -> {
            s.setSoTimeout(7);
            return s.getSoTimeout();
        });
        all.put("setSoTimeout -1", s -> {
            s.setSoTimeout(-1);
            return "set";
        });
        all.put("getReuseAddress", s -> {
            boolean was = s.getReuseAddress();
            s.setReuseAddress(false);
            return was + " " + s.getReuseAddress();
        });
        all.put("close", s -> {
            s.close();
            s.close();
            return s.isClosed() + " " + s.isBound();
        });
        for (Map.Entry<String, Call<ServerSocket>> e : all.entrySet()) {
            for (String state : new String[] {"new", "bound", "closed", "bound and closed"}) {
                opened = new ArrayList<>();
                ports = new ArrayList<>();
                ServerSocket s = keep(state.contains("bound") ? new ServerSocket(0, 5, HERE) : new ServerSocket());
                if (s.isBound()) {
                    port(s.getLocalPort());
                }
                if (state.contains("closed")) {
                    s.close();
                }
                line("ServerSocket." + e.getKey() + ", " + state, s, e.getValue());
                end();
            }
        }
        opened = new ArrayList<>();
        ports = new ArrayList<>();
        line("a port too high", 65536, p -> new ServerSocket(p));
        line("a port below 0", -1, p -> new ServerSocket(p));
        line("a Socket to a port too high", 65536, p -> new Socket(HERE, p));
        line("a Socket where nobody listens", 1, p -> new Socket(HERE, p));
    }

    private static SocketChannel channel(String state) throws Exception {
        if (state.equals("new") || state.equals("closed")) {
            SocketChannel c = keep(SocketChannel.open());
            if (state.equals("closed")) {
                c.close();
            }
            return c;
        }
        ServerSocketChannel listener = keep(ServerSocketChannel.open());
        listener.bind(new InetSocketAddress(HERE, 0));
        SocketAddress at = listener.getLocalAddress();
        port(((InetSocketAddress) at).getPort());
        SocketChannel c = keep(SocketChannel.open(at));
        SocketChannel peer = keep(listener.accept());
        peer.write(ByteBuffer.wrap("hello".getBytes()));
        switch (state) {
            case "connected" -> { }
            case "input shut" -> c.shutdownInput();
            case "output shut" -> c.shutdownOutput();
            case "its peer closed" -> peer.close();
            case "connected and closed" -> c.close();
            default -> throw new IllegalArgumentException(state);
        }
        return c;
    }

    private static void channels() throws Exception {
        Map<String, Call<SocketChannel>> all = new LinkedHashMap<>();
        all.put("states", c -> c.isOpen() + " " + c.isConnected() + " " + c.isConnectionPending() + " " + c.isBlocking());
        all.put("addresses", c -> c.getLocalAddress() + " " + c.getRemoteAddress());
        all.put("toString", c -> c);
        all.put("read", c -> {
            ByteBuffer b = ByteBuffer.allocate(3);
            return c.read(b) + " " + b.position() + " " + c.read(ByteBuffer.allocate(9)) + " " + c.read(ByteBuffer.allocate(0));
        });
        all.put("read into several", c -> c.read(new ByteBuffer[] {ByteBuffer.allocate(0), ByteBuffer.allocate(9)}));
        all.put("write", c -> c.write(ByteBuffer.wrap(new byte[4])) + " " + c.write(ByteBuffer.allocate(0)));
        all.put("shutdownInput", c -> c.shutdownInput().read(ByteBuffer.allocate(9)));
        all.put("shutdownOutput", c -> c.shutdownOutput().write(ByteBuffer.allocate(9)));
        all.put("connect", c -> {
            ServerSocketChannel l = keep(ServerSocketChannel.open()).bind(new InetSocketAddress(HERE, 0));
            return c.connect(l.getLocalAddress()) + " " + c.isConnected();
        });
        all.put("connect where nobody listens", c -> {
            ServerSocketChannel l = ServerSocketChannel.open().bind(new InetSocketAddress(HERE, 0));
            SocketAddress at = l.getLocalAddress();
            l.close();
            return c.connect(at);
        });
        all.put("connect to an unresolved name", c -> c.connect(InetSocketAddress.createUnresolved("example.invalid", 1)));
        all.put("finishConnect", c -> c.finishConnect());
        all.put("bind", c -> c.bind(new InetSocketAddress(HERE, 0)).getLocalAddress() != null);
        all.put("socket", c -> c.socket().isConnected() + " " + c.socket().isClosed() + " " + (c.socket() == c.socket()) + " " + (c.socket().getChannel() == c));
        all.put("close", c -> {
            c.close();
            c.close();
            return c.isOpen() + " " + c.isConnected();
        });
        for (Map.Entry<String, Call<SocketChannel>> e : all.entrySet()) {
            for (String state : new String[] {"new", "connected", "input shut", "output shut", "its peer closed", "connected and closed", "closed"}) {
                opened = new ArrayList<>();
                ports = new ArrayList<>();
                line("SocketChannel." + e.getKey() + ", " + state, channel(state), e.getValue());
                end();
            }
        }
        for (String state : new String[] {"new", "bound", "closed"}) {
            Map<String, Call<ServerSocketChannel>> of = new LinkedHashMap<>();
            of.put("states", c -> c.isOpen() + " " + c.getLocalAddress() + " " + c);
            of.put("bind", c -> c.bind(new InetSocketAddress(HERE, 0)).isOpen());
            of.put("accept", c -> {
                keep(SocketChannel.open(c.getLocalAddress()));
                return keep(c.accept()).isConnected();
            });
            of.put("socket", c -> c.socket().isBound() + " " + c.socket().isClosed());
            for (Map.Entry<String, Call<ServerSocketChannel>> e : of.entrySet()) {
                opened = new ArrayList<>();
                ports = new ArrayList<>();
                ServerSocketChannel c = keep(ServerSocketChannel.open());
                if (state.equals("bound")) {
                    port(((InetSocketAddress) c.bind(new InetSocketAddress(HERE, 0)).getLocalAddress()).getPort());
                } else if (state.equals("closed")) {
                    c.close();
                }
                line("ServerSocketChannel." + e.getKey() + ", " + state, c, e.getValue());
                end();
            }
        }
    }

    private static void addresses() {
        ports = new ArrayList<>();
        for (String name : new String[] {"127.0.0.1", "0.0.0.0", "255.255.255.255", "10.1.2.3", "224.0.0.1", "169.254.1.1", "1.2.3", "1", "1.2.3.4.5", "256.1.1.1", "::1", "::", "fe80::1", "::ffff:1.2.3.4", "1::2::3", "localhost", "", " ", "a b"}) {
            line("getByName '" + name + "'", name, n -> {
                InetAddress a = InetAddress.getByName(n);
                return a.getClass().getSimpleName() + " " + a + " " + a.getHostAddress() + " " + a.isLoopbackAddress() + a.isAnyLocalAddress() + a.isLinkLocalAddress() + a.isSiteLocalAddress() + a.isMulticastAddress() + " " + a.hashCode();
            });
        }
        for (int length : new int[] {0, 3, 4, 5, 16}) {
            line("getByAddress of " + length, length, n -> InetAddress.getByAddress(new byte[n]));
        }
        line("getByAddress with a name", 4, n -> InetAddress.getByAddress("name", new byte[] {1, 2, 3, 4}) + " " + InetAddress.getByAddress("name", new byte[] {1, 2, 3, 4}).getHostName());
        line("equals", 4, n -> InetAddress.getByAddress("name", new byte[] {1, 2, 3, 4}).equals(InetAddress.getByAddress(new byte[] {1, 2, 3, 4})));
        line("loopback", 4, n -> InetAddress.getLoopbackAddress() + " " + InetAddress.getByName(null));
        for (int p : new int[] {-1, 0, 80, 65535, 65536}) {
            line("InetSocketAddress " + p, p, n -> new InetSocketAddress(HERE, n) + " " + new InetSocketAddress(HERE, n).hashCode());
        }
        line("InetSocketAddress of a port", 80, n -> new InetSocketAddress(n));
        line("unresolved", 80, n -> InetSocketAddress.createUnresolved("a", n) + " " + InetSocketAddress.createUnresolved("a", n).isUnresolved() + " " + InetSocketAddress.createUnresolved("a", n).equals(InetSocketAddress.createUnresolved("A", n)));
    }
}
