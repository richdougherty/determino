import java.net.InetAddress;
import java.net.ServerSocket;

/** Closes a connection whose other end goes on sending. */
public class Closes {
    public static void main(String[] args) throws Exception {
        try (var s = new ServerSocket(0, 5, InetAddress.getLoopbackAddress())) {
            System.out.println(s.getLocalPort());
            s.accept().close();
            System.out.println("closed");
            System.in.read();
        }
    }
}
