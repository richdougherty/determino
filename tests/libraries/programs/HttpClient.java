import com.sun.net.httpserver.HttpServer;
import java.net.*;
import org.apache.hc.client5.http.classic.methods.*;
import org.apache.hc.client5.http.impl.classic.*;
import org.apache.hc.core5.http.io.entity.*;

public class HttpClient {
    static void say(String s) { System.out.println(s); }
    public static void main(String[] a) throws Exception {
        HttpServer s = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        s.createContext("/", x -> {
            byte[] b = (x.getRequestMethod() + " " + x.getRequestURI() + " " + new String(x.getRequestBody().readAllBytes())).getBytes();
            x.sendResponseHeaders(200, b.length);
            x.getResponseBody().write(b);
            x.close();
        });
        s.start();
        String at = "http://127.0.0.1:" + s.getAddress().getPort();
        try (CloseableHttpClient c = HttpClients.createDefault()) {
            for (int i = 0; i < 2; i++) say(c.execute(new HttpGet(at + "/g" + i), r -> r.getCode() + " " + EntityUtils.toString(r.getEntity())));
            HttpPost p = new HttpPost(at + "/p");
            p.setEntity(new StringEntity("sent"));
            say(c.execute(p, r -> r.getCode() + " " + EntityUtils.toString(r.getEntity())));
        }
        s.stop(0);
        System.exit(0);
    }
}
