import com.sun.net.httpserver.*;
import java.net.*;
import java.net.http.*;
import java.net.http.HttpClient;
import java.util.concurrent.*;

/** The JDK's own server and client over TLS, with a certificate that Bouncy Castle makes: two elliptic curves, 1.3 and 1.2. (An RSA key takes thousands of millions of steps to make.) */
public class HttpsMade {
    public static void main(String[] a) throws Exception {
        one(new Certificates("EC", 384, "SHA384withECDSA"), "TLSv1.3");
        one(new Certificates("EC", 256, "SHA256withECDSA"), "TLSv1.2");
        System.exit(0);
    }

    static void one(Certificates c, String version) throws Exception {
        System.out.println(c.certificate.getSubjectX500Principal() + " " + c.certificate.getSigAlgName());
        HttpsServer s = HttpsServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        s.setHttpsConfigurator(new HttpsConfigurator(c.context));
        ExecutorService e = Executors.newFixedThreadPool(2);
        s.setExecutor(e);
        s.createContext("/", x -> { byte[] b = ("got " + x.getRequestMethod() + " " + new String(x.getRequestBody().readAllBytes())).getBytes(); x.sendResponseHeaders(200, b.length); x.getResponseBody().write(b); x.close(); });
        s.start();
        var p = new javax.net.ssl.SSLParameters();
        p.setProtocols(new String[] {version});
        HttpClient h = HttpClient.newBuilder().sslContext(c.context).sslParameters(p).build();
        for (int i = 0; i < 2; i++) {
            var r = h.send(HttpRequest.newBuilder(URI.create("https://localhost:" + s.getAddress().getPort() + "/")).POST(HttpRequest.BodyPublishers.ofString("body " + i)).build(), HttpResponse.BodyHandlers.ofString());
            System.out.println(r.statusCode() + " " + r.body() + " " + r.sslSession().get().getProtocol());
        }
        s.stop(0);
        e.shutdown();
    }
}
