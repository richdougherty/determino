import java.io.IOException;
import java.net.*;
import java.nio.ByteBuffer;
import java.nio.channels.*;
import java.util.Arrays;

/** IPv4 and IPv6 side by side: names, who hears whom by which address, and what is said if it can't be. */
public class BothKinds {
    interface Question {
        Object ask() throws Exception;
    }

    static final ProtocolFamily[] FAMILIES = {null, StandardProtocolFamily.INET, StandardProtocolFamily.INET6};

    static String name(ProtocolFamily f) {
        return f == null ? "no family named" : f.toString();
    }

    static SocketChannel stream(ProtocolFamily f) throws IOException {
        return f == null ? SocketChannel.open() : SocketChannel.open(f);
    }

    static DatagramChannel datagram(ProtocolFamily f) throws IOException {
        return f == null ? DatagramChannel.open() : DatagramChannel.open(f);
    }

    public static void main(String[] a) throws Exception {
        if (a.length > 0) System.setProperty(a[0], a[1]);
        names();
        streams();
        datagrams();
        System.exit(0);
    }

    static void names() throws Exception {
        for (String name : new String[] {"localhost", "", "::", "::1"})
            say("every address of \"" + name + "\"", () -> Arrays.toString(InetAddress.getAllByName(name)));
        say("getLoopbackAddress", InetAddress::getLoopbackAddress);
        say("new InetSocketAddress(80)", () -> new InetSocketAddress(80));
        NetworkInterface own = NetworkInterface.getByInetAddress(InetAddress.getByName("127.0.0.1"));
        for (InterfaceAddress i : own.getInterfaceAddresses())
            System.out.println("its own interface: " + i.getAddress() + " /" + i.getNetworkPrefixLength());
    }

    static void streams() throws Exception {
        for (ProtocolFamily f : FAMILIES)
            for (String at : new String[] {null, "0.0.0.0", "::", "127.0.0.1", "::1"})
                say("a server channel, " + name(f) + ", bound to " + at, () -> serves(f, at));
        say("new ServerSocket(0)", () -> {
            try (ServerSocket s = new ServerSocket(0)) {
                return s.getInetAddress() + ", " + s.toString().replaceAll("localport=\\d+", "localport=N");
            }
        });
        int any = new ServerSocket(0).getLocalPort();
        int none;
        try (ServerSocket s = new ServerSocket(0)) {
            none = s.getLocalPort();
        }
        String[] places = {"::", "::1", "::ffff:127.0.0.1", "2001:db8::1", "ff02::1", "224.0.0.1"};
        for (String to : places)
            for (int port : new int[] {any, none}) {
                String which = port == any ? ", a port with a server" : ", a port without one";
                if (!to.equals("::")) say("Socket to " + to + which, () -> {
                    try (Socket c = new Socket()) {
                        c.connect(new InetSocketAddress(to, port), 1500);
                        return "from " + c.getLocalAddress() + " to " + c.getInetAddress();
                    }
                });
                for (ProtocolFamily f : FAMILIES) say("    SocketChannel, " + name(f), () -> {
                    try (SocketChannel c = stream(f)) {
                        c.configureBlocking(false);
                        c.connect(new InetSocketAddress(to, port));
                        while (!c.finishConnect()) Thread.sleep(5);
                        return "from " + noPort(c.getLocalAddress()) + " to " + noPort(c.getRemoteAddress());
                    }
                });
            }
        for (String at : places) say("bound to " + at + ": Socket", () -> {
            try (Socket c = new Socket()) {
                c.bind(new InetSocketAddress(at, 0));
                return c.getLocalAddress();
            }
        });
        String[][] pairs = {{"127.0.0.1", "::1"}, {"::1", "127.0.0.1"}, {"0.0.0.0", "::1"}, {"::", "127.0.0.1"}};
        for (String[] p : pairs) say("Socket bound to " + p[0] + ", connects to " + p[1], () -> {
            try (Socket c = new Socket()) {
                c.bind(new InetSocketAddress(p[0], 0));
                c.connect(new InetSocketAddress(p[1], any), 1500);
                return "from " + c.getLocalAddress();
            }
        });
    }

    static String serves(ProtocolFamily f, String at) throws Exception {
        try (ServerSocketChannel l = f == null ? ServerSocketChannel.open() : ServerSocketChannel.open(f)) {
            l.bind(at == null ? null : new InetSocketAddress(at, 0));
            int port = l.socket().getLocalPort();
            String s = "it is " + noPort(l.getLocalAddress()) + ", its socket " + l.socket().getInetAddress();
            for (String to : new String[] {"127.0.0.1", "::1"}) s += "; a client to " + to + ": " + result(() -> {
                try (Socket c = new Socket()) {
                    c.connect(new InetSocketAddress(to, port), 1500);
                    try (SocketChannel o = l.accept()) {
                        return "the client's ends " + c.getLocalAddress() + " and " + c.getInetAddress()
                                + ", the server's " + noPort(o.getLocalAddress()) + " and " + noPort(o.getRemoteAddress());
                    }
                }
            });
            return s;
        }
    }

    static void datagrams() throws Exception {
        for (ProtocolFamily f : FAMILIES)
            for (String at : new String[] {null, "::", "127.0.0.1", "::1"})
                say(name(f) + ", bound to " + at, () -> hears(f, at));
        String[][] pairs = {{"127.0.0.1", "::1"}, {"::1", "127.0.0.1"}, {"127.0.0.1", "2001:db8::1"}, {"0.0.0.0", "2001:db8::1"}};
        for (String[] p : pairs) say("bound to " + p[0] + ", sends to " + p[1], () -> {
            try (DatagramChannel c = datagram(null)) {
                c.bind(new InetSocketAddress(p[0], 0));
                return c.send(ByteBuffer.allocate(1), new InetSocketAddress(p[1], 9)) + " byte";
            }
        });
        for (String to : new String[] {"127.0.0.1", "::1"}) {
            say("connected to " + to + " where nobody is", () -> {
                try (DatagramChannel c = datagram(null)) {
                    c.connect(new InetSocketAddress(to, 9));
                    c.write(ByteBuffer.allocate(1));
                    Thread.sleep(20);
                    c.configureBlocking(false);
                    return "from " + noPort(c.getLocalAddress()) + ", reads " + c.read(ByteBuffer.allocate(1));
                }
            });
            for (int n : new int[] {65507, 65508, 65527, 65528}) say(n + " bytes to " + to, () -> {
                try (DatagramChannel c = datagram(null)) {
                    c.setOption(StandardSocketOptions.SO_SNDBUF, 1 << 18);
                    return c.send(ByteBuffer.allocate(n), new InetSocketAddress(to, 9));
                }
            });
        }
        for (ProtocolFamily f : FAMILIES) say(name(f), () -> {
            StringBuilder s = new StringBuilder();
            try (SocketChannel c = stream(f); DatagramChannel d = datagram(f)) {
                for (NetworkChannel n : new NetworkChannel[] {c, d}) {
                    s.append(n == c ? "stream: " : "; datagram: ");
                    s.append("traffic class ").append(n.getOption(StandardSocketOptions.IP_TOS)).append(", set to 8 ");
                    s.append(n.setOption(StandardSocketOptions.IP_TOS, 8).getOption(StandardSocketOptions.IP_TOS));
                }
                s.append(", hops ").append(d.getOption(StandardSocketOptions.IP_MULTICAST_TTL)).append(", set to 7 ");
                d.setOption(StandardSocketOptions.IP_MULTICAST_TTL, 7);
                s.append(d.getOption(StandardSocketOptions.IP_MULTICAST_TTL)).append(", back to itself ");
                s.append(d.getOption(StandardSocketOptions.IP_MULTICAST_LOOP)).append(", interface ");
                return s.append(d.getOption(StandardSocketOptions.IP_MULTICAST_IF));
            }
        });
    }

    static String hears(ProtocolFamily f, String at) throws Exception {
        try (DatagramChannel in = datagram(f)) {
            in.bind(at == null ? null : new InetSocketAddress(at, 0));
            in.configureBlocking(false);
            int port = ((InetSocketAddress) in.getLocalAddress()).getPort();
            String s = "it is " + noPort(in.getLocalAddress());
            for (String to : new String[] {"127.0.0.1", "::1"}) s += "; one to " + to + ": " + result(() -> {
                try (DatagramChannel out = DatagramChannel.open()) {
                    out.send(ByteBuffer.allocate(1), new InetSocketAddress(to, port));
                    Thread.sleep(20);
                    SocketAddress from = in.receive(ByteBuffer.allocate(9));
                    if (from == null) return "nothing came";
                    return "from " + noPort(from) + " (the sender is " + noPort(out.getLocalAddress()) + ")";
                }
            });
            return s;
        }
    }

    static String noPort(SocketAddress a) {
        return ((InetSocketAddress) a).getAddress().toString();
    }

    static String result(Question q) {
        try {
            return String.valueOf(q.ask());
        } catch (Exception e) {
            return e.getClass().getSimpleName() + (e.getMessage() == null ? "" : " (" + e.getMessage() + ")");
        }
    }

    static void say(String what, Question q) {
        System.out.println(what + ": " + result(q));
    }
}
