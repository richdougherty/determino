import java.net.*;
import java.nio.ByteBuffer;
import java.nio.channels.DatagramChannel;
import java.nio.channels.MembershipKey;
import java.nio.charset.StandardCharsets;
import java.util.Collections;

/** Datagrams to groups, by the machine's interface to itself. With an argument: who joins, waits for one and answers it. */
public class Rally {
    static DatagramSocket out;
    static int port;

    interface Does {
        Object it() throws Exception;
    }

    static void says(String what, Does does) {
        String said;
        try {
            said = String.valueOf(does.it());
        } catch (Exception e) {
            said = e.toString();
        }
        System.out.println(what + ": " + said);
    }

    static String get(DatagramSocket s) throws Exception {
        DatagramPacket p = new DatagramPacket(new byte[100], 100);
        s.setSoTimeout(200);
        try {
            s.receive(p);
        } catch (SocketTimeoutException e) {
            return "nothing";
        }
        return new String(p.getData(), 0, p.getLength()) + (p.getAddress().isLoopbackAddress() ? "" : " from outside");
    }

    static void send(String text, InetAddress to) throws Exception {
        byte[] b = text.getBytes(StandardCharsets.UTF_8);
        out.send(new DatagramPacket(b, b.length, to, port));
    }

    public static void main(String[] args) throws Exception {
        InetAddress one = InetAddress.getByName("230.1.2.3"), two = InetAddress.getByName("230.1.2.4");
        if (args.length > 0) {
            meets(args[0], one);
            return;
        }
        NetworkInterface own = null;
        for (NetworkInterface n : Collections.list(NetworkInterface.getNetworkInterfaces())) if (n.isLoopback()) own = n;
        NetworkInterface lo = own;
        InetAddress itself = InetAddress.getByName("127.0.0.1");
        MulticastSocket a = new MulticastSocket(0), b = new MulticastSocket(null);
        port = a.getLocalPort();
        SocketAddress first = new InetSocketAddress(one, 0), second = new InetSocketAddress(two, 0);
        says("two at one port", () -> {
            b.bind(new InetSocketAddress(port));
            return a.getReuseAddress();
        });
        says("options", () -> a.getTimeToLive() + " " + a.getOption(StandardSocketOptions.IP_MULTICAST_LOOP) + " "
                + a.getOption(StandardSocketOptions.IP_MULTICAST_IF));
        says("join", () -> {
            a.joinGroup(first, lo);
            return "joined";
        });
        says("again", () -> {
            a.joinGroup(first, lo);
            return "joined";
        });
        says("no group", () -> {
            a.joinGroup(new InetSocketAddress(itself, 0), lo);
            return "joined";
        });
        says("leave another", () -> {
            a.leaveGroup(second, lo);
            return "left";
        });
        out = new DatagramSocket();
        says("by the other interface", () -> {
            send("a", one);
            return get(a) + " " + get(b);
        });
        out.setOption(StandardSocketOptions.IP_MULTICAST_IF, lo);
        says("to who is in it", () -> {
            send("b", one);
            return get(a) + " " + get(b);
        });
        says("to another group", () -> {
            send("c", two);
            return get(a) + " " + get(b);
        });
        says("to both", () -> {
            b.joinGroup(first, lo);
            send("d", one);
            return get(a) + " " + get(b);
        });
        says("without hops", () -> {
            out.setOption(StandardSocketOptions.IP_MULTICAST_TTL, 0);
            send("e", one);
            return get(a) + " " + get(b);
        });
        says("after one has left", () -> {
            a.leaveGroup(first, lo);
            send("f", one);
            return get(a) + " " + get(b);
        });
        try (DatagramChannel c = DatagramChannel.open(StandardProtocolFamily.INET)) {
            c.setOption(StandardSocketOptions.SO_REUSEADDR, true).bind(new InetSocketAddress(port));
            c.configureBlocking(false);
            MembershipKey key = c.join(one, lo);
            says("a channel", () -> key.isValid() + " " + (key == c.join(one, lo)) + " " + heard(c, "g", one));
            says("without this sender", () -> {
                key.block(itself);
                return heard(c, "h", one);
            });
            says("with it again", () -> {
                key.unblock(itself);
                return heard(c, "i", one);
            });
            says("only from one, being in it for all", () -> c.join(one, lo, itself));
            key.drop();
            says("only from another", () -> {
                c.join(one, lo, InetAddress.getByName("127.0.0.2"));
                return heard(c, "j", one);
            });
            says("only from these", () -> {
                c.join(one, lo, itself);
                return heard(c, "k", one);
            });
        }
        try (DatagramChannel c = DatagramChannel.open(StandardProtocolFamily.INET)) {
            says("at the group's address", () -> {
                c.setOption(StandardSocketOptions.SO_REUSEADDR, true).bind(new InetSocketAddress(one, port));
                c.configureBlocking(false);
                c.join(one, lo);
                c.join(two, lo);
                return heard(c, "l", itself) + " " + heard(c, "m", two) + " " + heard(c, "n", one);
            });
        }
    }

    static String heard(DatagramChannel c, String text, InetAddress to) throws Exception {
        send(text, to);
        Thread.sleep(50);
        ByteBuffer b = ByteBuffer.allocate(9);
        return c.receive(b) == null ? "nothing" : new String(b.array(), 0, b.position());
    }

    /** By the interface to other machines: says its name to all, and what it hears until it has heard so many. */
    static void meets(String name, InetAddress group) throws Exception {
        try (MulticastSocket s = new MulticastSocket(4000)) {
            s.joinGroup(new InetSocketAddress(group, 0), null);
            if (name.startsWith("quiet")) s.setOption(StandardSocketOptions.IP_MULTICAST_LOOP, false);
            s.send(new DatagramPacket(name.getBytes(), name.length(), group, 4000));
            for (DatagramPacket p = new DatagramPacket(new byte[100], 100); ; p.setLength(100)) {
                s.receive(p);
                System.out.println(new String(p.getData(), 0, p.getLength()) + " from " + p.getAddress().getHostAddress());
            }
        }
    }
}
