// flags: ; seconds: 60
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.MulticastSocket;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.SocketOption;
import java.net.StandardProtocolFamily;
import java.net.StandardSocketOptions;
import java.nio.channels.AsynchronousServerSocketChannel;
import java.nio.channels.AsynchronousSocketChannel;
import java.nio.channels.DatagramChannel;
import java.nio.channels.ServerSocketChannel;
import java.nio.channels.SocketChannel;
import java.util.Collection;
import java.util.TreeMap;

/** What every option of a socket is before anybody sets it: of a new one, a bound one, and both ends of a connection; and what the two sizes become when they are set. */
public class Fresh {
    interface Reads { Object of(SocketOption<?> o) throws Exception; }

    static void say(String what, Collection<SocketOption<?>> options, Reads r) {
        TreeMap<String, String> all = new TreeMap<>();
        for (SocketOption<?> o : options) {
            String v;
            try { v = String.valueOf(r.of(o)); } catch (Exception | Error e) { v = e.getClass().getSimpleName() + (e.getMessage() == null ? "" : " \"" + e.getMessage() + "\""); }
            all.put(o.name(), v);
        }
        System.out.println(what + ": " + all);
    }

    static void sizes(String what, Reads r, java.util.function.BiFunction<SocketOption<Integer>, Integer, Object> set) throws Exception {
        for (SocketOption<Integer> o : java.util.List.of(StandardSocketOptions.SO_RCVBUF, StandardSocketOptions.SO_SNDBUF)) {
            StringBuilder s = new StringBuilder(what + ", " + o.name() + " set to");
            for (int n : new int[] {0, 1, 1000, 5000, 65536, 100_000, 1_000_000, 10_000_000, 1 << 30}) {
                Object told = set.apply(o, n);
                s.append("  ").append(n).append(": ").append(told instanceof Exception e ? e.getClass().getSimpleName() + " \"" + e.getMessage() + "\", " + r.of(o) : r.of(o));
            }
            System.out.println(s);
        }
    }

    public static void main(String[] args) throws Exception {
        InetSocketAddress any = new InetSocketAddress(InetAddress.getLoopbackAddress(), 0);
        try (SocketChannel s = SocketChannel.open()) { say("SocketChannel, new", s.supportedOptions(), s::getOption); s.bind(any); say("SocketChannel, bound", s.supportedOptions(), s::getOption); }
        try (SocketChannel s = SocketChannel.open(StandardProtocolFamily.INET)) { say("SocketChannel of IPv4, new", s.supportedOptions(), s::getOption); }
        try (Socket s = new Socket()) { say("Socket, new", s.supportedOptions(), s::getOption); }
        try (AsynchronousSocketChannel s = AsynchronousSocketChannel.open()) { say("AsynchronousSocketChannel, new", s.supportedOptions(), s::getOption); }
        try (ServerSocketChannel l = ServerSocketChannel.open()) {
            say("ServerSocketChannel, new", l.supportedOptions(), l::getOption);
            l.bind(any); say("ServerSocketChannel, listening", l.supportedOptions(), l::getOption);
            try (SocketChannel a = SocketChannel.open(l.getLocalAddress()); SocketChannel b = l.accept()) {
                say("SocketChannel, connected", a.supportedOptions(), a::getOption); say("SocketChannel, accepted", b.supportedOptions(), b::getOption);
            }
        }
        try (ServerSocket l = new ServerSocket()) {
            say("ServerSocket, new", l.supportedOptions(), l::getOption);
            l.bind(any); say("ServerSocket, listening", l.supportedOptions(), l::getOption);
            try (Socket a = new Socket(l.getInetAddress(), l.getLocalPort()); Socket b = l.accept()) {
                say("Socket, connected", a.supportedOptions(), a::getOption); say("Socket, accepted", b.supportedOptions(), b::getOption);
            }
        }
        try (AsynchronousServerSocketChannel l = AsynchronousServerSocketChannel.open()) { say("AsynchronousServerSocketChannel, new", l.supportedOptions(), l::getOption); }
        try (DatagramChannel d = DatagramChannel.open()) { say("DatagramChannel, new", d.supportedOptions(), d::getOption); d.bind(any); say("DatagramChannel, bound", d.supportedOptions(), d::getOption); d.connect(d.getLocalAddress()); say("DatagramChannel, connected", d.supportedOptions(), d::getOption); }
        try (DatagramChannel d = DatagramChannel.open(StandardProtocolFamily.INET)) { say("DatagramChannel of IPv4, new", d.supportedOptions(), d::getOption); }
        try (DatagramSocket d = new DatagramSocket()) { say("DatagramSocket, new", d.supportedOptions(), d::getOption); }
        try (MulticastSocket d = new MulticastSocket()) { say("MulticastSocket, new", d.supportedOptions(), d::getOption); }
        try (SocketChannel s = SocketChannel.open()) { sizes("SocketChannel", s::getOption, (o, n) -> { try { s.setOption(o, n); return ""; } catch (Exception e) { return e; } }); }
        try (DatagramChannel d = DatagramChannel.open()) { sizes("DatagramChannel", d::getOption, (o, n) -> { try { d.setOption(o, n); return ""; } catch (Exception e) { return e; } }); }
    }
}
