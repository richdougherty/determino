import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.NetworkInterface;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.SocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.ByteBuffer;
import java.nio.channels.DatagramChannel;
import java.util.concurrent.Callable;

/** Speaks to a web server on the port that is given, and with itself. */
public class Peers {
    static void tells(String what, Callable<Object> c) {
        try {
            System.out.println(what + ": " + c.call());
        } catch (Exception e) {
            System.out.println(what + ": " + e);
        }
    }

    public static void main(String[] args) throws Exception {
        int port = Integer.parseInt(args[0]);
        tells("plain", () -> {
            try (Socket s = new Socket("127.0.0.1", port)) {
                s.getOutputStream().write("GET /small HTTP/1.0\r\n\r\n".getBytes());
                return new String(s.getInputStream().readAllBytes()).lines().findFirst().get();
            }
        });
        tells("client", () -> {
            HttpRequest r = HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/large"))
                    .POST(HttpRequest.BodyPublishers.ofByteArray(new byte[300_000])).build();
            var a = HttpClient.newHttpClient().send(r, HttpResponse.BodyHandlers.ofByteArray());
            return a.statusCode() + " " + a.body().length;
        });
        tells("nobody there", () -> new Socket("127.0.0.1", 1));
        tells("no such name", () -> new Socket("nowhere.invalid", 1));
        tells("datagrams", () -> {
            DatagramChannel x = DatagramChannel.open().bind(new InetSocketAddress("127.0.0.1", 0));
            DatagramChannel y = DatagramChannel.open().connect(x.getLocalAddress());
            y.write(ByteBuffer.wrap("ping".getBytes()));
            ByteBuffer b = ByteBuffer.allocate(9);
            SocketAddress from = x.receive(b);
            return b.position() + " " + from.equals(y.getLocalAddress());
        });
        tells("itself", () -> {
            ServerSocket l = new ServerSocket(0);
            Thread.ofVirtual().start(() -> {
                try (Socket s = l.accept()) {
                    s.getOutputStream().write(s.getInputStream().read() + 1);
                } catch (IOException e) {
                    System.out.println(e);
                }
            });
            try (Socket s = new Socket("localhost", l.getLocalPort())) {
                s.getOutputStream().write(5);
                return s.getInputStream().read();
            }
        });
        tells("in use", () -> new ServerSocket(new ServerSocket(0).getLocalPort()));
        tells("again", () -> {
            ServerSocket l = new ServerSocket(0);
            l.close();
            new ServerSocket(l.getLocalPort()).close();
            return true;
        });
        tells("nobody comes", () -> {
            ServerSocket l = new ServerSocket(0);
            l.setSoTimeout(100);
            return l.accept();
        });
        tells("names", () -> InetAddress.getByName("127.0.0.1").getHostName() + " " + InetAddress.getLocalHost().getHostName());
        tells("interfaces", () -> NetworkInterface.networkInterfaces().anyMatch(i -> i.inetAddresses().anyMatch(a -> a.isLoopbackAddress())));
    }
}
