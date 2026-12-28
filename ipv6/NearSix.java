import java.net.*;
import java.nio.ByteBuffer;
import java.nio.channels.*;
import java.util.*;

/** Two machines with IPv4 and IPv6: one runs "serves", the other asks it, by the name that is its argument. */
public class NearSix {
    interface Step { Object run() throws Exception; }

    static void say(String what, Step s) {
        String told;
        try {
            told = String.valueOf(s.run());
        } catch (Exception e) {
            told = e.toString();
        }
        System.out.println(what + ": " + told);
    }

    static InetAddress of(String name, Class<?> kind) throws Exception {
        for (InetAddress a : InetAddress.getAllByName(name)) if (kind.isInstance(a)) return a;
        throw new UnknownHostException(name);
    }

    static void serves() throws Exception {
        try (ServerSocket s = new ServerSocket(8000); DatagramSocket d = new DatagramSocket(8001)) {
            System.out.println("listens at " + s.getLocalSocketAddress());
            for (int i = 0; i < 3; i++) {
                try (Socket c = s.accept()) {
                    System.out.println("from " + c.getInetAddress().getHostAddress() + " to " + c.getLocalAddress().getHostAddress());
                    c.getOutputStream().write(c.getInetAddress().getAddress().length);
                }
            }
            for (int i = 0; i < 2; i++) {
                DatagramPacket p = new DatagramPacket(new byte[10], 10);
                d.receive(p);
                System.out.println("a datagram of " + p.getLength() + " from " + p.getAddress().getHostAddress());
                d.send(new DatagramPacket(new byte[] {7}, 1, p.getSocketAddress()));
            }
        }
    }

    public static void main(String[] args) throws Exception {
        if (args[0].equals("serves")) {
            serves();
            return;
        }
        String db = args[0];
        say("all of the name", () -> Arrays.toString(InetAddress.getAllByName(db)));
        say("the first", () -> InetAddress.getByName(db));
        say("own", () -> InetAddress.getLocalHost());
        InetAddress four = of(db, Inet4Address.class), six = of(db, Inet6Address.class);
        say("a stream by IPv6", () -> { try (Socket s = new Socket(six, 8000)) { return s.getInputStream().read() + " " + s.getLocalAddress().getHostAddress() + " " + s.getRemoteSocketAddress(); } });
        say("a stream by IPv4", () -> { try (Socket s = new Socket(four, 8000)) { return s.getInputStream().read() + " " + s.getLocalAddress().getHostAddress(); } });
        say("a channel", () -> { try (SocketChannel c = SocketChannel.open(new InetSocketAddress(six, 8000))) { ByteBuffer b = ByteBuffer.allocate(1); c.read(b); return b.get(0) + " " + ((InetSocketAddress) c.getLocalAddress()).getAddress().getHostAddress(); } });
        say("nobody listens", () -> new Socket(six, 8002));
        say("no way there", () -> new Socket(InetAddress.getByName("2001:db8::1"), 80));
        say("datagrams", () -> {
            try (DatagramSocket d = new DatagramSocket()) {
                String all = "";
                for (InetAddress to : List.of(six, four)) {
                    d.send(new DatagramPacket(new byte[5], 5, to, 8001));
                    DatagramPacket p = new DatagramPacket(new byte[10], 10);
                    d.receive(p);
                    all += p.getAddress().getHostAddress() + " ";
                }
                return all;
            }
        });
        say("no way for a datagram", () -> { try (DatagramSocket d = new DatagramSocket()) { d.send(new DatagramPacket(new byte[5], 5, InetAddress.getByName("2001:db8::1"), 80)); return "sent"; } });
        say("name of the address", () -> InetAddress.getByAddress(six.getAddress()).getCanonicalHostName());
        say("reachable", () -> six.isReachable(1000) + " " + four.isReachable(1000));
        NetworkInterface e = NetworkInterface.getByName("eth0");
        say("addresses", () -> { List<String> all = new ArrayList<>(); for (InetAddress a : Collections.list(e.getInetAddresses())) if (!a.isLinkLocalAddress()) all.add(a.getHostAddress()); return all; });
        say("prefixes", () -> { List<String> all = new ArrayList<>(); for (InterfaceAddress a : e.getInterfaceAddresses()) if (!a.getAddress().isLinkLocalAddress()) all.add(a.getNetworkPrefixLength() + " " + a.getBroadcast()); return all; });
        InetAddress mine = of(InetAddress.getLocalHost().getHostName(), Inet6Address.class);
        say("whose is it", () -> NetworkInterface.getByInetAddress(mine).getName() + " " + NetworkInterface.getByInetAddress(six));
        say("bound to it", () -> { try (ServerSocket s = new ServerSocket(0, 5, mine)) { return s.getInetAddress().getHostAddress(); } });
        say("bound to another's", () -> new ServerSocket(0, 5, six));
        say("mixed", () -> { try (Socket s = new Socket()) { s.bind(new InetSocketAddress(mine, 0)); s.connect(new InetSocketAddress(four, 8000)); return "connected"; } });
    }
}
