import java.net.*;
import java.nio.ByteBuffer;
import java.nio.channels.*;
import java.util.Collections;

/** Groups of IPv6: joined, heard, blocked and left, and by which interface something goes out to them. */
public class GroupsOfSix {
    interface Part {
        Object run() throws Exception;
    }

    static void say(String name, Part p) {
        Object got;
        try {
            got = p.run();
        } catch (Exception e) {
            got = e;
        }
        System.out.println(name + ": " + got);
    }

    /** Ports that the system chose have no number here, nor does Java say an address of IPv6 in only one way. */
    static String who(SocketAddress a) {
        return a == null ? "nobody" : ((InetSocketAddress) a).getAddress().getHostAddress();
    }

    static String hears(DatagramChannel c) throws Exception {
        ByteBuffer b = ByteBuffer.allocate(9);
        for (int i = 0; i < 20; i++) {
            SocketAddress from = c.receive(b);
            if (from != null) return b.position() + " from " + who(from);
            Thread.sleep(5);
        }
        return "nothing";
    }

    static int speaks(DatagramChannel c, InetAddress to, int port) throws Exception {
        return c.send(ByteBuffer.wrap(new byte[] {1, 2, 3}), new InetSocketAddress(to, port));
    }

    public static void main(String[] args) throws Exception {
        NetworkInterface own = null, out = null;
        for (NetworkInterface n : Collections.list(NetworkInterface.getNetworkInterfaces())) {
            if (n.isLoopback()) own = n;
            else out = n;
        }
        NetworkInterface lo = own, eth = out;
        InetAddress group = InetAddress.getByName("ff02::1:5"), other = InetAddress.getByName("ff05::1:6");
        InetAddress four = InetAddress.getByName("230.1.2.3");
        DatagramChannel a = DatagramChannel.open(StandardProtocolFamily.INET6), b = DatagramChannel.open();
        a.bind(new InetSocketAddress(0)).configureBlocking(false);
        b.configureBlocking(false);
        int port = ((InetSocketAddress) a.getLocalAddress()).getPort();
        b.setOption(StandardSocketOptions.IP_MULTICAST_IF, eth);
        say("sent before", () -> speaks(b, group, port));
        say("before", () -> hears(a));
        MembershipKey key = a.join(group, eth);
        say("the same key", () -> a.join(group, eth) == key);
        say("sent", () -> speaks(b, group, port));
        say("joined", () -> hears(a));
        say("sent to another", () -> speaks(b, other, port));
        say("not joined", () -> hears(a));
        InetAddress sender = eth.inetAddresses().filter(i -> i instanceof Inet6Address && !i.isLinkLocalAddress()).findFirst().get();
        say("blocked", () -> key.block(sender) == key);
        say("sent", () -> speaks(b, group, port));
        say("from who is blocked", () -> hears(a));
        say("unblocked", () -> key.unblock(sender) == key);
        say("sent", () -> speaks(b, group, port));
        say("heard again", () -> hears(a));
        b.setOption(StandardSocketOptions.IP_MULTICAST_LOOP, false);
        say("sent, not for itself", () -> speaks(b, group, port));
        say("heard", () -> hears(a));
        b.setOption(StandardSocketOptions.IP_MULTICAST_LOOP, true);
        key.drop();
        say("sent", () -> speaks(b, group, port));
        say("dropped", () -> key.isValid() + " " + hears(a));
        MembershipKey only = a.join(other, eth, sender);
        say("sent", () -> speaks(b, other, port));
        say("from that sender", () -> hears(a));
        only.drop();
        say("by one of IPv4", () -> a.join(four, eth).isValid());
        say("sent", () -> speaks(b, four, port));
        say("heard", () -> hears(a));
        b.setOption(StandardSocketOptions.IP_MULTICAST_IF, lo);
        say("by the machine's own", () -> speaks(b, group, port));
        say("its name", () -> b.getOption(StandardSocketOptions.IP_MULTICAST_IF).equals(lo));
        try (MulticastSocket s = new MulticastSocket(0)) {
            InetSocketAddress g = new InetSocketAddress(group, 0);
            s.setSoTimeout(100);
            s.setNetworkInterface(eth);
            s.joinGroup(g, eth);
            say("joined twice", () -> { s.joinGroup(g, eth); return "fine"; });
            s.send(new DatagramPacket(new byte[4], 4, group, s.getLocalPort()));
            DatagramPacket p = new DatagramPacket(new byte[9], 9);
            say("a socket", () -> { s.receive(p); return p.getLength() + " from " + who(p.getSocketAddress()); });
            s.leaveGroup(g, eth);
            say("left twice", () -> { s.leaveGroup(g, eth); return "fine"; });
        }
    }
}
