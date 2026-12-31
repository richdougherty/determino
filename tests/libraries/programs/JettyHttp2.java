import java.net.URI;
import java.net.http.*;
import java.net.http.HttpClient;
import org.eclipse.jetty.http2.server.HTTP2CServerConnectionFactory;
import org.eclipse.jetty.io.Content;
import org.eclipse.jetty.server.*;
import org.eclipse.jetty.util.Callback;

/** HTTP/2 without TLS: the JDK's client asks a Jetty to change over, then sends many requests on one connection. */
public class JettyHttp2 {
    public static void main(String[] a) throws Exception {
        Server s = new Server();
        HttpConfiguration f = new HttpConfiguration();
        ServerConnector c = new ServerConnector(s, new HttpConnectionFactory(f), new HTTP2CServerConnectionFactory(f));
        s.addConnector(c);
        s.setHandler(new Handler.Abstract() {
            @Override public boolean handle(Request q, Response r, Callback k) { Content.Sink.write(r, true, q.getConnectionMetaData().getHttpVersion() + " " + q.getHttpURI().getPath(), k); return true; }
        });
        s.start();
        HttpClient h = HttpClient.newBuilder().version(HttpClient.Version.HTTP_2).build();
        var first = h.send(HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + c.getLocalPort() + "/first")).build(), HttpResponse.BodyHandlers.ofString());
        System.out.println(first.version() + " " + first.body());
        var more = new java.util.ArrayList<java.util.concurrent.CompletableFuture<String>>();
        for (int i = 0; i < 5; i++) more.add(h.sendAsync(HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + c.getLocalPort() + "/" + i)).build(), HttpResponse.BodyHandlers.ofString()).thenApply(r -> r.version() + " " + r.body()));
        for (var m : more) System.out.println(m.get());
        s.stop();
        System.exit(0);
    }
}
