import java.net.*;
import java.net.http.*;

/** Asks a server of this machine with the JDK's own client. */
class Ask {
    static String get(int port, String path) throws Exception {
        try {
            var c = java.net.http.HttpClient.newBuilder().version(java.net.http.HttpClient.Version.HTTP_1_1).build();
            var r = c.send(HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path)).build(), HttpResponse.BodyHandlers.ofString());
            return r.statusCode() + " " + r.body().lines().findFirst().orElse("");
        } catch (Exception e) {
            return "" + e;
        }
    }
}
