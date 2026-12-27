// flags: ; seconds: 120; arguments: usual | ipv4stack | ipv6first | system
import java.io.*; import java.net.*; import java.nio.ByteBuffer; import java.nio.channels.*; import java.util.*; import java.util.concurrent.*;
/** IPv4 and IPv6 side by side: which addresses a program is given, how they read as text, who is seen by whom, and what goes wrong in which words. */
public class Families {
    interface Question { Object ask() throws Exception; }

    public static void main(String[] a) throws Exception {
        // Read when the network classes are first used, which is after this.
        switch (a.length == 0 ? "usual" : a[0]) {
            case "ipv4stack" -> System.setProperty("java.net.preferIPv4Stack", "true");
            case "ipv6first" -> System.setProperty("java.net.preferIPv6Addresses", "true");
            case "system" -> System.setProperty("java.net.preferIPv6Addresses", "system");
            default -> { }
        }
        names();
        if (a.length == 0 || a[0].equals("usual")) texts();
        streams();
        datagrams();
        options();
        groups();
        System.exit(0);
    }

    static void names() throws Exception {
        System.out.println("# Names and interfaces");
        for (String name : new String[] {"localhost", "ip6-localhost", "", "0.0.0.0", "::", "::1"}) say("every address of \"" + name + "\"", () -> Arrays.toString(InetAddress.getAllByName(name)));
        say("getLoopbackAddress", InetAddress::getLoopbackAddress);
        say("the machine's own name", () -> { StringBuilder s = new StringBuilder(); for (InetAddress i : InetAddress.getAllByName(InetAddress.getLocalHost().getHostName())) s.append(kind(i)).append(i.isLinkLocalAddress() ? " link-local " : i.isLoopbackAddress() ? " loopback " : " "); return s; });
        say("new InetSocketAddress(80)", () -> new InetSocketAddress(80));
        for (NetworkInterface n : Collections.list(NetworkInterface.getNetworkInterfaces()))
            say("interface " + n.getName() + ", index " + n.getIndex(), () -> { StringBuilder s = new StringBuilder(n.isUp() ? "up" : "down").append(n.isLoopback() ? ", loopback" : "").append(n.supportsMulticast() ? ", multicast" : "");
                for (InterfaceAddress i : n.getInterfaceAddresses()) s.append("; ").append(i.getAddress()).append(" /").append(i.getNetworkPrefixLength()).append(i.getAddress() instanceof Inet6Address x ? " scope " + x.getScopeId() : ""); return s; });
    }

    static void texts() throws Exception {
        System.out.println("# Text");
        String known = Collections.list(NetworkInterface.getNetworkInterfaces()).get(0).getName();
        for (String t : new String[] {"::1", "[::1]", "0:0:0:0:0:0:0:1", "2001:DB8::A", "2001:db8:0:0:1:0:0:1", "::ffff:1.2.3.4", "::ffff:102:304", "::1.2.3.4", "fe80::1", "fe80::1%1", "fe80::1%0", "fe80::1%77", "fe80::1%" + known,
                "fe80::1%nosuch", "::1%1", "::ffff:1.2.3.4%1", "[fe80::1%1]", "ff02::1", "fec0::1", "[::1", "::1]", "[1.2.3.4]", "1::2::3", "12345::", ":::", "1:2:3:4:5:6:7", "::g", "[]"})
            say(t.replace(known, "<name>"), () -> { InetAddress i = InetAddress.getByName(t); return (kind(i) + " " + i + (i instanceof Inet6Address x ? ", scope " + x.getScopeId() + (x.getScopedInterface() == null ? "" : " by name") : "") + ", with a port " + new InetSocketAddress(i, 80)
                    + (i.isLinkLocalAddress() ? ", link-local" : "") + (i.isSiteLocalAddress() ? ", site-local" : "") + (i.isMulticastAddress() ? ", multicast" : "") + (i.isLoopbackAddress() ? ", loopback" : "")).replace(known, "<name>"); });
        say("fe80::1%1 equals fe80::1", () -> InetAddress.getByName("fe80::1%1").equals(InetAddress.getByName("fe80::1")));
        say("::ffff:1.2.3.4 equals 1.2.3.4", () -> InetAddress.getByName("::ffff:1.2.3.4").equals(InetAddress.getByName("1.2.3.4")));
        say("Inet6Address.getByAddress of a mapped address", () -> { byte[] b = new byte[16]; b[10] = b[11] = -1; b[12] = 127; b[15] = 1; return kind(InetAddress.getByAddress(b)) + ", and " + kind(Inet6Address.getByAddress(null, b, -1)) + " " + Inet6Address.getByAddress(null, b, -1); });
        say("the host of http://[::1]:80/", () -> URI.create("http://[::1]:80/").getHost() + ", " + URI.create("http://[::1]:80/").toURL().getHost());
    }

    static final ProtocolFamily[] FAMILIES = {null, StandardProtocolFamily.INET, StandardProtocolFamily.INET6};
    static String name(ProtocolFamily f) { return f == null ? "no family named" : f.toString(); }
    static SocketChannel stream(ProtocolFamily f) throws IOException { return f == null ? SocketChannel.open() : SocketChannel.open(f); }
    static DatagramChannel datagram(ProtocolFamily f) throws IOException { return f == null ? DatagramChannel.open() : DatagramChannel.open(f); }

    static void streams() throws Exception {
        System.out.println("# Streams");
        for (ProtocolFamily f : FAMILIES) for (String at : new String[] {null, "0.0.0.0", "::", "127.0.0.1", "::1"})
            say("a server channel, " + name(f) + ", bound to " + at, () -> {
                try (ServerSocketChannel l = f == null ? ServerSocketChannel.open() : ServerSocketChannel.open(f)) {
                    l.bind(at == null ? null : new InetSocketAddress(at, 0)); int port = l.socket().getLocalPort(); StringBuilder s = new StringBuilder("it is " + noPort(l.getLocalAddress()) + ", its socket " + l.socket().getInetAddress());
                    for (String to : new String[] {"127.0.0.1", "::1"}) s.append("; a client to ").append(to).append(": ").append(result(() -> {
                        try (Socket c = new Socket()) { c.connect(new InetSocketAddress(to, port), 1500);
                            try (SocketChannel o = l.accept()) { return "the client's ends " + c.getLocalAddress() + " and " + c.getInetAddress() + ", the server's " + noPort(o.getLocalAddress()) + " and " + noPort(o.getRemoteAddress()); } } }));
                    return s;
                }
            });
        say("new ServerSocket(0)", () -> { try (ServerSocket s = new ServerSocket(0)) { return s.getInetAddress() + ", " + s.toString().replaceAll("localport=\\d+", "localport=N"); } });
        int any; ServerSocket server = new ServerSocket(0); any = server.getLocalPort(); int none; try (ServerSocket s = new ServerSocket(0)) { none = s.getLocalPort(); }
        String[] places = {"0.0.0.0", "::", "127.0.0.1", "::1", "::ffff:127.0.0.1", "127.0.0.2", "::2", "2001:db8::1", "192.0.2.1", "fe80::1", "fe80::1%1", "ff02::1", "224.0.0.1"};
        for (String to : places) for (boolean listens : new boolean[] {true, false}) {
            say("Socket to " + to + (listens ? ", a port with a server" : ", a port without one"), () -> { try (Socket c = new Socket()) { c.connect(new InetSocketAddress(to, listens ? any : none), 1500); return "from " + c.getLocalAddress() + " to " + c.getInetAddress(); } });
            for (ProtocolFamily f : FAMILIES) say("    SocketChannel, " + name(f), () -> { try (SocketChannel c = stream(f)) { c.configureBlocking(false); long t = System.nanoTime(); boolean now = c.connect(new InetSocketAddress(to, listens ? any : none));
                while (!now && !c.finishConnect()) { if (System.nanoTime() - t > 1_500_000_000L) return "no answer in 1.5 s"; Thread.sleep(5); } return "from " + noPort(c.getLocalAddress()) + " to " + noPort(c.getRemoteAddress()); } });
        }
        for (String at : places) say("bound to " + at + ": Socket", () -> { try (Socket c = new Socket()) { c.bind(new InetSocketAddress(at, 0)); return c.getLocalAddress(); } });
        for (String[] p : new String[][] {{"127.0.0.1", "::1"}, {"::1", "127.0.0.1"}, {"0.0.0.0", "::1"}, {"::", "127.0.0.1"}})
            say("Socket bound to " + p[0] + ", connects to " + p[1], () -> { try (Socket c = new Socket()) { c.bind(new InetSocketAddress(p[0], 0)); c.connect(new InetSocketAddress(p[1], any), 1500); return "from " + c.getLocalAddress(); } });
    }

    static void datagrams() throws Exception {
        System.out.println("# Datagrams");
        for (ProtocolFamily f : FAMILIES) for (String at : new String[] {null, "0.0.0.0", "::", "127.0.0.1", "::1"}) say(name(f) + ", bound to " + at, () -> {
            try (DatagramChannel in = datagram(f)) {
                in.bind(at == null ? null : new InetSocketAddress(at, 0)); in.configureBlocking(false); StringBuilder s = new StringBuilder("it is " + noPort(in.getLocalAddress()));
                for (String to : new String[] {"127.0.0.1", "::1"}) s.append("; one to ").append(to).append(": ").append(result(() -> { try (DatagramChannel out = DatagramChannel.open()) {
                    out.send(ByteBuffer.allocate(1), new InetSocketAddress(to, ((InetSocketAddress) in.getLocalAddress()).getPort())); Thread.sleep(20); SocketAddress from = in.receive(ByteBuffer.allocate(9)); return from == null ? "nothing came" : "from " + noPort(from) + " (the sender is " + noPort(out.getLocalAddress()) + ")"; } }));
                return s;
            }
        });
        for (String[] p : new String[][] {{"127.0.0.1", "::1"}, {"::1", "127.0.0.1"}, {"127.0.0.1", "2001:db8::1"}, {"0.0.0.0", "2001:db8::1"}, {"0.0.0.0", "fe80::1"}, {"0.0.0.0", "192.0.2.1"}})
            say("bound to " + p[0] + ", sends to " + p[1], () -> { try (DatagramChannel c = datagram(null)) { c.bind(new InetSocketAddress(p[0], 0)); return c.send(ByteBuffer.allocate(1), new InetSocketAddress(p[1], 9)) + " byte"; } });
        for (String to : new String[] {"127.0.0.1", "::1"}) {
            say("connected to " + to + " where nobody is", () -> { try (DatagramChannel c = datagram(null)) { c.connect(new InetSocketAddress(to, 9)); c.write(ByteBuffer.allocate(1)); Thread.sleep(20); c.configureBlocking(false); return "from " + noPort(c.getLocalAddress()) + ", reads " + c.read(ByteBuffer.allocate(1)); } });
            for (int n : new int[] {65507, 65508, 65527, 65528}) say(n + " bytes to " + to, () -> { try (DatagramChannel c = datagram(null)) { c.setOption(StandardSocketOptions.SO_SNDBUF, 1 << 18); return c.send(ByteBuffer.allocate(n), new InetSocketAddress(to, 9)); } });
        }
    }

    static void options() throws Exception {
        System.out.println("# Options");
        for (ProtocolFamily f : FAMILIES) say(name(f), () -> { StringBuilder s = new StringBuilder(); try (SocketChannel c = stream(f); DatagramChannel d = datagram(f)) {
            for (NetworkChannel n : new NetworkChannel[] {c, d}) { s.append(n == c ? "stream: " : "; datagram: ");
                s.append("traffic class ").append(result(() -> n.getOption(StandardSocketOptions.IP_TOS))).append(", set to 8 ").append(result(() -> n.setOption(StandardSocketOptions.IP_TOS, 8).getOption(StandardSocketOptions.IP_TOS))); }
            s.append(", hops ").append(result(() -> d.getOption(StandardSocketOptions.IP_MULTICAST_TTL))).append(", set to 7 ").append(result(() -> d.setOption(StandardSocketOptions.IP_MULTICAST_TTL, 7).getOption(StandardSocketOptions.IP_MULTICAST_TTL)));
            s.append(", back to itself ").append(result(() -> d.getOption(StandardSocketOptions.IP_MULTICAST_LOOP))).append(", interface ").append(result(() -> d.getOption(StandardSocketOptions.IP_MULTICAST_IF))); } return s; });
    }

    /** Join a group at one interface, send to it out of the same one. */
    static void groups() throws Exception {
        System.out.println("# Groups");
        for (NetworkInterface n : Collections.list(NetworkInterface.getNetworkInterfaces())) {
            if (!n.isUp() || n.getInterfaceAddresses().isEmpty()) continue;
            for (ProtocolFamily f : FAMILIES) for (String group : new String[] {"239.1.2.3", "ff01::123", "ff02::123", "ff05::123", "127.0.0.1"}) say(n.getName() + ", " + name(f) + ", " + group, () -> {
                try (DatagramChannel in = datagram(f); DatagramChannel out = datagram(f)) {
                    in.setOption(StandardSocketOptions.SO_REUSEADDR, true).bind(new InetSocketAddress(0)); in.configureBlocking(false);
                    MembershipKey k = in.join(InetAddress.getByName(group), n); String to = result(() -> { out.setOption(StandardSocketOptions.IP_MULTICAST_IF, n);
                        out.send(ByteBuffer.allocate(1), new InetSocketAddress(group, ((InetSocketAddress) in.getLocalAddress()).getPort())); Thread.sleep(30); return "sent"; });
                    SocketAddress from = in.receive(ByteBuffer.allocate(9)); return "joined, " + to + ", " + (from == null ? "nothing came" : "came from " + noPort(from));
                }
            });
        }
    }

    static String kind(InetAddress i) { return i instanceof Inet4Address ? "IPv4" : "IPv6"; }
    static String noPort(SocketAddress a) { return a == null ? "null" : ((InetSocketAddress) a).getAddress() + (((InetSocketAddress) a).getPort() == 0 ? ", port 0" : ""); }

    static String result(Question q) {
        try { return String.valueOf(q.ask()); }
        catch (Throwable e) { Throwable c = e.getCause(); return e.getClass().getSimpleName() + (e.getMessage() == null ? "" : " (" + e.getMessage() + ")") + (c == null || c == e ? "" : " of " + c); }
    }

    static void say(String what, Question q) throws Exception {
        FutureTask<String> f = new FutureTask<>(() -> result(q)); Thread t = new Thread(f); t.setDaemon(true); t.start();
        String s; try { s = f.get(5, TimeUnit.SECONDS); } catch (TimeoutException e) { s = "is still waiting"; }
        System.out.println(what + ": " + s);
    }
}
