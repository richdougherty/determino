import com.sun.net.httpserver.HttpServer;
import java.io.*;
import java.net.*;
import java.net.http.*;
import java.nio.ByteBuffer;
import java.nio.channels.*;

/** What stands upon sockets, at the address of IPv6 that a machine has for itself. */
public class OverSix {
    public static void main(String[] a) throws Exception {
        InetAddress own = InetAddress.getByName("::1");
        HttpServer server = HttpServer.create(new InetSocketAddress(own, 0), 0);
        server.createContext("/", e -> {
            byte[] says = ("asked by " + e.getRemoteAddress().getAddress()).getBytes();
            e.sendResponseHeaders(200, says.length);
            e.getResponseBody().write(says);
            e.close();
        });
        server.start();
        URI at = URI.create("http://[::1]:" + server.getAddress().getPort() + "/");
        try (HttpClient client = HttpClient.newHttpClient()) {
            System.out.println("HttpClient: " + client.send(HttpRequest.newBuilder(at).build(),
                    HttpResponse.BodyHandlers.ofString()).body());
        }
        try (InputStream in = at.toURL().openStream()) {
            System.out.println("URL: " + new String(in.readAllBytes()));
        }
        server.stop(0);

        try (var listens = AsynchronousServerSocketChannel.open().bind(new InetSocketAddress(own, 0));
                var calls = AsynchronousSocketChannel.open()) {
            var comes = listens.accept();
            calls.connect(listens.getLocalAddress()).get();
            try (var came = comes.get()) {
                calls.write(ByteBuffer.wrap(new byte[7])).get();
                System.out.println("asynchronous: " + came.read(ByteBuffer.allocate(9)).get() + " bytes from "
                        + ((InetSocketAddress) came.getRemoteAddress()).getAddress());
            }
        }
        try (DatagramSocket one = new DatagramSocket(0, own); DatagramSocket other = new DatagramSocket()) {
            other.send(new DatagramPacket(new byte[5], 5, own, one.getLocalPort()));
            DatagramPacket p = new DatagramPacket(new byte[9], 9);
            one.receive(p);
            System.out.println("a datagram: " + p.getLength() + " bytes from " + p.getAddress());
        }
        System.out.println("its name: " + InetAddress.getByAddress(own.getAddress()).getHostName());
        System.out.println("answers: " + own.isReachable(1000) + ", " + InetAddress.getByName("127.0.0.1").isReachable(1000)
                + ", " + InetAddress.getByName("2001:db8::1").isReachable(1000));
        System.out.println("its interface: " + (NetworkInterface.getByInetAddress(own).isLoopback() ? "loopback" : "another"));
        System.exit(0);
    }
}
