import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.SocketAddress;
import java.nio.ByteBuffer;
import java.nio.channels.DatagramChannel;

/** A datagram to the machine itself is there when the send returns, and so is the answer that nobody has the port. */
public class AtOnce {
    static ByteBuffer of(String text) {
        return ByteBuffer.wrap(text.getBytes());
    }

    public static void main(String[] args) throws Exception {
        InetAddress loopback = InetAddress.getByName("127.0.0.1");
        SocketAddress nobody;
        try (DatagramChannel a = DatagramChannel.open(); DatagramChannel b = DatagramChannel.open()) {
            a.bind(new InetSocketAddress(loopback, 0));
            b.bind(new InetSocketAddress(loopback, 0));
            a.configureBlocking(false);
            ByteBuffer buf = ByteBuffer.allocate(16);
            System.out.println(a.receive(buf) == null ? "nothing yet" : "something");
            b.send(of("hello"), a.getLocalAddress());
            SocketAddress from = a.receive(buf);
            System.out.println(from == null ? "nothing yet" : (from.equals(b.getLocalAddress()) ? "from the other, " : "from whom? ") + buf.position() + " bytes");
            b.connect(a.getLocalAddress());
            b.write(of("again"));
            b.write(of("and again"));
            buf.clear();
            System.out.println(a.receive(buf) == null ? "nothing yet" : buf.position() + " bytes");
            buf.clear();
            System.out.println(a.receive(buf) == null ? "nothing yet" : buf.position() + " bytes");
            nobody = a.getLocalAddress();
        }
        try (DatagramChannel b = DatagramChannel.open()) {
            b.connect(nobody);
            System.out.println("sent " + b.write(of("anybody?")));
            try {
                System.out.println("sent " + b.write(of("anybody?")));
            } catch (Exception e) {
                System.out.println(e);
            }
        }
    }
}
