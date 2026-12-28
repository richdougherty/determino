import com.sun.net.httpserver.HttpServer;
import java.net.InetSocketAddress;

/** A web server until it is told to end. */
public class Served {
    public static void main(String[] args) throws Exception {
        HttpServer s = HttpServer.create(new InetSocketAddress(0), 0);
        s.createContext("/", x -> {
            byte[] answer = (x.getRequestURI() + " " + x.getRequestBody().readAllBytes().length).getBytes();
            x.sendResponseHeaders(200, answer.length);
            x.getResponseBody().write(answer);
            x.close();
        });
        Runtime.getRuntime().addShutdownHook(new Thread(() -> System.out.println("ends")));
        s.start();
        System.out.println(s.getAddress().getPort());
    }
}
